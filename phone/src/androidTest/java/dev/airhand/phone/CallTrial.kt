package dev.airhand.phone

import android.app.Instrumentation
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import org.webrtc.JavaI420Buffer
import org.webrtc.LabEncoders
import org.webrtc.VideoFrame
import org.webrtc.YuvHelper
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Lab only, paid: one real GPT Live call with synthetic speech, on either connection. The app's own voice agent,
 * microphone buffer, player, warning check and Stop window; an invented task answers each hand-off and nothing is dispatched.
 * The host writes the steps (a script that is not in this repository) and reads the rows.
 */
internal class CallTrial(private val host: Instrumentation, private val report: Bundle, private val nonce: String) {
    private val ctx = host.targetContext
    private val phone = ctx.applicationContext as PhoneApp
    private val rate = VoiceSound.RATE
    private val main = Handler(Looper.getMainLooper())
    private val rows = CopyOnWriteArrayList<JSONObject>()
    private val began = SystemClock.elapsedRealtime()
    private fun input(name: String) = File(phone.cacheDir, "$nonce.$name")
    private fun now() = SystemClock.elapsedRealtime() - began
    private fun mark(kind: String, vararg data: Pair<String, Any?>) {
        rows += JSONObject(data.toMap()).put("k", kind).put("t", now()).put("mic", fed * 1000 / rate)
    }

    // ---- The owner's side.
    @Volatile private var fed = 0L
    @Volatile private var capture = 0
    private val speech = LinkedBlockingQueue<ShortArray>()

    private inner class Device(private val player: AndroidVoiceAudio) : VoiceAudio by player, PlaybackPosition by player {
        override fun startMic(samples: (ShortArray) -> Unit) {
            val mine = ++capture
            thread(name = "Lab microphone", isDaemon = true) {
                val start = SystemClock.elapsedRealtime()
                var n = 0L
                var clip: ShortArray? = null
                var at = 0
                while (mine == capture) {
                    val frame = ShortArray(rate / 50)
                    if (clip == null) speech.poll()?.let { clip = it; at = 0; mark("SAY", "ms" to it.size * 1000L / rate) }
                    clip?.let { c ->
                        val size = minOf(frame.size, c.size - at)
                        c.copyInto(frame, 0, at, at + size)
                        at += size
                        if (at >= c.size) { clip = null; mark("SAID") }
                    }
                    fed += frame.size
                    samples(frame)
                    Thread.sleep((start + ++n * 20 - SystemClock.elapsedRealtime()).coerceAtLeast(0))
                }
            }
        }
        override fun stopMic() { capture++ }
        override fun play(samples: ShortArray) {
            if (samples.any { it > 200 || it < -200 }) {
                val index = player.acceptedSamples + samples.indexOfFirst { it > 200 || it < -200 }
                heardAt = SystemClock.elapsedRealtime()
                if (heardAt - voicedAt > 700) watch(index)
                voicedAt = heardAt
                voices++
            }
            player.play(samples)
        }
        override fun flushPlayback() { mark("FLUSH", "pending_ms" to player.pendingSamples * 1000L / rate); player.flushPlayback() }
        override fun close() { capture++; player.close() }
        /** When the first audible sample of a new utterance really played. */
        private fun watch(index: Long) = thread(isDaemon = true) {
            val received = now()
            val end = SystemClock.elapsedRealtime() + 5_000
            while (SystemClock.elapsedRealtime() < end) {
                val at = player.playedAt(index)
                if (at != null) { mark("VOICE", "received" to received, "played" to if (at < 0) -1 else at - began); return@thread }
                Thread.sleep(5)
            }
            mark("VOICE", "received" to received, "played" to JSONObject.NULL)
        }
    }
    @Volatile private var voicedAt = 0L
    @Volatile private var heardAt = 0L
    @Volatile private var voices = 0

    /** Everything that crosses the connection, on the phone's clock. */
    private inner class Logged(private val inner: LiveVoiceTransport) : LiveVoiceTransport by inner {
        override fun connect(first: String, receive: (String) -> Unit, failed: (String) -> Unit) = inner.connect(first, { text ->
            val m = JSONObject(text)
            when (val type = m.getString("type")) {
                "session.output_audio.delta" -> Unit
                "session.started" -> mark("STARTED", "audio" to m.optJSONObject("session")?.opt("audio")?.toString())
                "session.input_transcript.delta", "session.output_transcript.delta" ->
                    mark(if ("input" in type) "OWNER" else "LIVE", "start" to m.getInt("start_ms"), "end" to m.getInt("end_ms"), "text" to m.getString("delta"))
                "session.delegation.created" -> mark("HANDOFF", "offset" to m.getInt("offset_ms"))
                "session.usage.updated", "session.closed" -> {
                    seconds = maxOf(seconds, m.getJSONObject("usage").getDouble("seconds"))
                    mark(if ("closed" in type) "CLOSED" else "USAGE", "usage" to m.getJSONObject("usage"))
                }
                "error", "session.error" -> mark("ERROR", "text" to text.take(400))
                else -> mark("EVENT", "type" to type)
            }
            receive(text)
        }, { mark("LOST", "why" to it); failed(it) })
        override fun send(text: String) {
            if ("input_audio" !in text) mark("SENT", "type" to JSONObject(text).getString("type"), "text" to JSONObject(text).optString("content"))
            inner.send(text)
        }
    }
    @Volatile private var seconds = 0.0

    // ---- The phone's side: an invented task.
    private val window = ReadbackWindow()
    @Volatile private var dispatched = 0
    private lateinit var warning: ModelWarning
    private lateinit var agent: LiveVoiceAgent
    @Volatile private var ended = false

    private inner class Owner(private val answer: String, private val works: Long, private val warns: String,
                              /** Questions about a final step, one behind each hand-off: its words. */ private val asks: List<JSONObject> = emptyList()) : VoiceAgentHost {
        override val readback get() = window
        private var asked = 0
        override var pendingAnswer = false
            private set
        @Volatile private var task = 0
        override fun phoneTask(request: String, progress: (String) -> Unit, done: (VoiceOutcome) -> Unit) {
            val mine = ++task
            val answers = pendingAnswer
            if (answers) mark("ANSWER", "words" to request, "to" to asks[asked - 1].getString("text"), "said" to agent.dialogue?.joinToString(" / ") { (owner, words) -> (if (owner) "P: " else "A: ") + words }.orEmpty())
            pendingAnswer = false
            mark("TASK", "words" to request)
            // As the phone reads it: the answer to a question without a [result] is a change.
            val before = asks.getOrNull(asked - 1)
            val plain = before?.has("result") == true || before?.optBoolean("agreed") == true
            if (answers) main.postDelayed({ if (mine == task) agent.step(TaskStep.Answered(plain)) }, 300)
            // What came of it: [result] as the app gives it, after a yes ("agreed"), a no or a failure. Without one the next question follows.
            asks.getOrNull(asked - 1)?.takeIf { answers && it.has("result") }?.let { ask ->
                val agreed = ask.optBoolean("agreed")
                // "@": the page, which the app adds last.
                val (result, page) = ask.getString("result").split('@', limit = 2).let { it[0] to it.getOrElse(1) { "" } }
                // The tap is done about 1.7 s after the hand-off, as in real calls, and the planner has looked at what came of it nearly 3 s later ("more": it has something to add).
                if (agreed) main.postDelayed({ if (mine == task) { mark("CONFIRM"); agent.step(TaskStep.Confirmed) } }, 1_700)
                val kind = VoiceOutcome.Kind.valueOf(ask.optString("kind", "SUCCESS"))
                val quiet = agreed && kind == VoiceOutcome.Kind.SUCCESS && !ask.optBoolean("more")
                val outcome = VoiceOutcome(result + (if (agreed && kind == VoiceOutcome.Kind.SUCCESS) BESIDES else "") + page, quiet, kind = kind)
                main.postDelayed({ if (mine == task) { mark("RESULT", "text" to outcome.text, "quiet" to quiet); done(outcome) } }, if (agreed) 4_500 else works)
                return
            }
            if (asked < asks.size) {
                val text = asks[asked++].getString("text")
                // Agreed without a result: the step is done, and the same request has another one.
                val next = answers && before?.optBoolean("agreed") == true
                if (next) main.postDelayed({ if (mine == task) { mark("CONFIRM"); agent.step(TaskStep.Confirmed) } }, 1_700)
                main.postDelayed({ if (mine == task) { pendingAnswer = true; mark("RESULT", "text" to text); done(VoiceOutcome(ASK_FIRST + text, kind = VoiceOutcome.Kind.QUESTION)) } }, if (next) 1_700 + works else works)
                return
            }
            thread(isDaemon = true, name = "Lab task") {
                val outcome = if (warns.isNotEmpty() || "call" in request.lowercase()) announced() else { Thread.sleep(works); VoiceOutcome(VoiceOutcome.DONE + answer) }
                if (mine == task) { mark("RESULT", "text" to outcome.text); done(outcome) }
            }
        }
        /** The app's own warning, its check on what played, and its Stop window. Nothing is called. */
        private fun announced(): VoiceOutcome {
            val gate = SpokenFinal(window, SystemClock::elapsedRealtime, Thread::sleep, { true },
                audible = { words, ticket, valid ->
                    if (!ticket.modelVoice) false else warning.speak(words, ticket, valid) { mark("WARN"); agent.requestWarning(it) }
                }, modelVoice = { true }, timing = { mark("GATE", "text" to it) }, localFallback = false)
            var went = false
            val result = gate.run(warns.ifEmpty { "Calling Sam Reed." }, { true }, if (warns.isEmpty()) AgentGate.Kind.CALL else AgentGate.Kind.SEND) { _ ->
                went = true
                dispatched++
                mark("DISPATCH")
                Done.Changed(ScreenView("example.dialer", "Dialer", emptyList()))
            }
            mark("GATED", "result" to result.javaClass.simpleName, "went" to went)
            return if (went) VoiceOutcome(VoiceOutcome.DONE + if (warns.isEmpty()) "The call started." else "The message is sent.") else VoiceOutcome("Stopped.", stoppedLocally = true)
        }
        override fun cancelPhoneTask() { task++; mark("CANCEL") }
        override fun heard(words: String, final: Boolean) { if (final) mark("HEARD", "text" to words) }
        override fun said(words: String, final: Boolean) { if (final) mark("SPOKE", "text" to words) }
        override fun state(state: VoiceAgentState) { mark("STATE", "state" to state.name); if (state == VoiceAgentState.ENDED) ended = true }
        override fun failed(explanation: String) { mark("FAILED", "text" to explanation); ended = true }
    }

    /** A sheet of paper with [text], as a camera would see it. */
    private fun sheet(text: String): JavaI420Buffer {
        val w = 1280; val h = 720
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        Canvas(bitmap).apply {
            drawColor(Color.rgb(120, 90, 60))
            drawRect(160f, 60f, 1120f, 660f, Paint().apply { color = Color.WHITE })
            val pen = Paint().apply { color = Color.BLACK; textSize = 96f; isAntiAlias = true }
            text.split('|').forEachIndexed { i, line -> drawText(line, 220f, 220f + i * 140f, pen) }
        }
        val pixels = ByteBuffer.allocateDirect(w * h * 4).also { bitmap.copyPixelsToBuffer(it); it.rewind() }
        return JavaI420Buffer.allocate(w, h).also {
            YuvHelper.ABGRToI420(pixels, w * 4, it.dataY, it.strideY, it.dataU, it.strideU, it.dataV, it.strideV, w, h)
        }
    }

    private fun video(call: LiveCall?): String {
        val got = CompletableFuture<String>()
        (call ?: return "").videoSent { frames, bytes -> got.complete("$frames,$bytes") }
        return runCatching { got.get(2, TimeUnit.SECONDS) }.getOrDefault("?")
    }

    fun run() {
        val script = JSONObject(input("script").readText())
        val pcm = ByteBuffer.wrap(input("pcm").readBytes()).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        check(input("script").delete() && input("pcm").delete())
        // Of the assistant, for this process only.
        script.optString("language").takeIf { it.isNotEmpty() }?.let { Languages.now = Languages.stored(it) }
        // The older way, to compare: final steps are announced.
        if (script.optBoolean("announces")) Languages.now = Language(Languages.now.code, checkNotNull(javaClass.getResourceAsStream("/languages/${Languages.now.code}.json"))
            .bufferedReader().use { EngineJson.read(it.readText())!! } + ("announcements" to true))
        // One that has no file yet: the lines that differ from the file named above.
        script.optJSONObject("other")?.let { other ->
            val file = checkNotNull(javaClass.getResourceAsStream("/languages/${Languages.now.code}.json")).bufferedReader().use { EngineJson.read(it.readText())!! }
            Languages.now = Language(other.getString("code"), file + other.keys().asSequence().associateWith { other.getString(it) })
        }
        val rtc = script.getString("connection") == "rtc"
        LiveCall.testEncoders = LabEncoders()
        // The library's own account of a change of network. Its addresses are already shortened.
        if ("wifi_off" in script.toString()) LiveCall.testLog = org.webrtc.Loggable { text, _, _ ->
            if (Regex("(?i)cellular|wifi|selected|switch|STUN|error|network").containsMatchIn(text)) mark("NET", "text" to text.trim().take(330)) }
        val player = AndroidVoiceAudio({ mark("AUDIO_FAILED") }, readback = window)
        window.flush = { player.flushPlayback() }
        window.listen = { ticket -> AndroidStopListener(ctx, window, ticket) }
        warning = ModelWarning(window, player, rate, SystemClock::elapsedRealtime, Thread::sleep,
            { events -> AndroidPhraseListener(ctx, events) { mark("CHECK", "text" to it) } }, timing = { mark("CHECK", "text" to it) })
        WarningCapability.check(ctx, ReadbackWindow()) {}
        val ready = SystemClock.elapsedRealtime() + 20_000
        while (WarningCapability.state == WarningCapability.State.UNKNOWN && SystemClock.elapsedRealtime() < ready) Thread.sleep(50)
        val mic = EarlyMic(Device(player))
        val old = LiveConnection.webRtc
        LiveConnection.webRtc = rtc
        val transport = LiveConnection.open(phone, rate)
        LiveConnection.webRtc = old
        val call = (transport as? LiveVoiceRtc)?.call
        agent = LiveVoiceAgent(mic, Logged(transport), "marin", { delay, job -> main.postDelayed(job, delay) },
            updateLevel = { UpdateLevel.valueOf(script.optString("updates", "QUIET")) }, trace = { line ->
            if (line.startsWith("Live reply start") || line.startsWith("Live audio gap") || line.startsWith("Live onset") || "goodbye" in line || "end of request" in line ||
                "asks" in script.toString() && listOf("Live caption", "Live audio hold", "Live audio guard", "Live audio drop", "Live audio release").any(line::startsWith)) mark("TRACE", "text" to line) })
        var picture: AutoCloseable? = null
        try {
            mark("OPEN", "warnings" to WarningCapability.state.name)
            mic.open()
            host.runOnMainSync { agent.start(Owner(script.getString("answer"), script.optLong("works", 1_500), script.optString("warns"),
                script.optJSONArray("asks")?.let { all -> List(all.length()) { all.getJSONObject(it) } }.orEmpty())) }
            val steps = script.getJSONArray("steps")
            // The ledger holds USD 0.10 for a call, which pays for two minutes.
            val last = SystemClock.elapsedRealtime() + MOST_MS
            for (i in 0 until steps.length()) {
                if (SystemClock.elapsedRealtime() > last) break
                val step = steps.getJSONObject(i)
                val from = SystemClock.elapsedRealtime()
                val seen = voices
                val asked = rows.size
                val limit = minOf(last, from + step.optLong("limit", 25_000))
                fun until(test: () -> Boolean) { while (!ended && SystemClock.elapsedRealtime() < limit && !test()) Thread.sleep(5) }
                when (step.optString("on")) {
                    "started" -> until { rows.any { it.getString("k") == "STARTED" } }
                    "voice" -> until { voices > seen }
                    "quiet" -> { until { voices > seen }; until { SystemClock.elapsedRealtime() - heardAt > 1_500 } }
                    "row" -> until { rows.drop(asked).any { it.getString("k") == step.getString("row") } }
                }
                Thread.sleep(minOf(step.optLong("after"), maxOf(0, last - SystemClock.elapsedRealtime())))
                if (ended) break
                mark("STEP", "n" to i, "do" to step.getString("do"), "video" to video(call))
                when (step.getString("do")) {
                    "say" -> speech += ShortArray(step.getInt("size")).also { pcm.position(step.getInt("from")); pcm.get(it) }
                    "mute" -> mic.mute(true)
                    "unmute" -> mic.mute(false)
                    "camera_on" -> {
                        val given = CompletableFuture<((VideoFrame) -> Unit)?>()
                        val asked2 = now()
                        checkNotNull(call).share(given::complete)
                        val take = given.get(5, TimeUnit.SECONDS)
                        mark("CAMERA_ON", "line" to (take != null), "ms" to now() - asked2)
                        if (take != null) picture = Sheet(sheet(step.getString("text")), take)
                        (transport as LiveVoiceRtc).note(true)
                    }
                    "camera_off" -> { val done = CompletableFuture<Unit>(); call?.unshare { done.complete(Unit) }; done.get(5, TimeUnit.SECONDS); picture?.close(); (transport as LiveVoiceRtc).note(false); mark("CAMERA_OFF", "video" to video(call)) }
                    // The network goes away without a goodbye. The call must notice by itself.
                    "offline" -> { shell("cmd connectivity airplane-mode enable"); offline = true
                        val gone = SystemClock.elapsedRealtime() + 45_000
                        while (!ended && SystemClock.elapsedRealtime() < gone) Thread.sleep(10) }
                    // Mobile data stays. The call should go on over it.
                    "wifi_off" -> { shell("cmd wifi set-wifi-enabled disabled"); wifiOff = true; Thread.sleep(step.optLong("hold", 5_000)) }
                    "wait" -> Unit
                    "end" -> Unit
                }
            }
            mark("STEP", "do" to "end", "video" to video(call))
        } finally {
            if (offline) shell("cmd connectivity airplane-mode disable")
            if (wifiOff) shell("cmd wifi set-wifi-enabled enabled")
            host.runOnMainSync { agent.close() }
            val end = SystemClock.elapsedRealtime() + 8_000
            while (rows.none { it.getString("k") == "CLOSED" || it.getString("k") == "LOST" } && SystemClock.elapsedRealtime() < end) Thread.sleep(50)
            picture?.close()
            mark("END", "filled" to call?.filled, "dispatched" to dispatched)
            input("rows").writeText(JSONArray(rows.toList()).toString())
            LiveCall.testEncoders = null
        }
        report.putString("seconds", kotlin.math.ceil(seconds).toInt().toString())
        report.putString("verified", "voice-call")
    }

    private var offline = false
    private var wifiOff = false
    private fun shell(command: String) = host.uiAutomation.executeShellCommand(command).let {
        android.os.ParcelFileDescriptor.AutoCloseInputStream(it).use { out -> out.readBytes() } }

    private companion object { const val MOST_MS = 115_000L }

    private inner class Sheet(private val buffer: JavaI420Buffer, private val take: (VideoFrame) -> Unit) : AutoCloseable {
        @Volatile private var on = true
        private val maker = thread(name = "Lab camera", isDaemon = true) {
            while (on) { buffer.retain(); VideoFrame(buffer, 0, System.nanoTime()).apply { take(this); release() }; Thread.sleep(100) }
        }
        override fun close() { on = false; maker.join(1_000) }
    }
}
