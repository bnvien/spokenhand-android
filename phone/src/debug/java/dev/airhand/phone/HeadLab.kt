package dev.airhand.phone

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Lab only, free: invented speech in the microphone of a call, with a prepared answer of the decision model and of the planner, through [CallLab].
 * Everything between them is the real thing: the microphone's thread, the recognizer, the session, the hands. */
internal object HeadLab {
    private val main = Handler(Looper.getMainLooper())
    private const val RATE = 24_000
    private const val PATH_MS = 300
    @Volatile private var app = ""
    @Volatile private var thinks = 1_500L
    /** On the clock of the phone: when the last word of the speech had been said. */
    @Volatile private var lastWord = 0L
    /** When GPT Live handed the request over, 0 for not yet. */
    @Volatile private var handed = 0L
    private var questions = 0
    private var over = 0
    @Volatile private var speeches = 0
    /** SpokenHand's own words, how much softer than the owner they come back into the microphone, in dB, and how long before the owner they begin. */
    private class Echo(val softer: Double, val lead: Int, val words: String)
    private var echo: Echo? = null

    fun run(phone: PhoneApp, what: String, words: String) {
        when (what) {
            // The app of the request | what the words must hold until it is certain, nothing for never | how long the planner thinks
            "head-plan" -> words.split('|').let { (name, certain, ms) ->
                app = name
                thinks = ms.toLong()
                questions = 0
                PhoneService.testBrain = { HeadBrain() }
                PhoneService.testEarly = { body, _ -> answer(body, certain) }
                CallLab.log("head planned")
            }
            // The file in files/head-start | how long after the last word GPT Live hands over, below 0 for never | the request
            "head-speak" -> words.split('|').let { (file, late, request) -> speak(File(phone.filesDir, "head-start/$file.pcm").readBytes(), late.toLong(), request) }
            // The same with the phone's own voice, without a file.
            "head-say" -> words.split('|').let { (late, request) ->
                fun owner(own: ByteArray?) = if (request.isEmpty()) speak(ByteArray(0), -1, "", own) else LabSpeech.speak(phone, request, RATE) { speak(it, late.toLong(), request, own) }
                echo?.let { LabSpeech.speak(phone, it.words, RATE, ::owner) } ?: owner(null)
            }
            // With the next speech SpokenHand says these words, and the microphone hears them too: how many dB softer | ms before the owner | the words
            "head-echo" -> echo = words.split('|').let { (softer, lead, own) -> Echo(softer.toDouble(), lead.toInt(), own) }
            // SpokenHand says one sentence of 2.4 s, a tone that the microphone does not hear, and then sends silence for as many seconds: at once, or as the next speech begins.
            "head-talk" -> CallLab.line?.talk(1, words.toInt())
            "head-over" -> over = words.toInt()
            // As a tap on the floating icon.
            "head-call" -> PhoneService.active?.startSession()
            "head-deaf" -> EarlyEars.testDeaf = words == "on"
            "head-off" -> { echo = null; EarlyEars.testDeaf = false; AndroidVoiceAudio.testSound = null; PhoneService.testEarly = null }
        }
    }

    private fun answer(body: Map<String, Any?>, certain: String): Map<String, Any?> {
        questions++
        Thread.sleep(200)
        val said = EngineJson.write(checkNotNull(body["input"])).lowercase()
        val sure = certain.isNotEmpty() && certain.lowercase() in said
        val reply = mapOf("type" to "choice", "choice" to if (sure) "open $app" else "none", "confidence" to 0.95)
        CallLab.log("head question n=$questions sure=$sure about=$said")
        return mapOf("answers" to if (body["model"] == QuickModel.LUNA.id) listOf(reply + ("name" to "app")) else mapOf("app" to reply))
    }

    private fun samples(b: ByteArray) = ShortArray(b.size / 2).also { ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(it) }

    /** [own]: what SpokenHand says meanwhile, as sound. */
    private fun speak(pcm: ByteArray, late: Long, request: String, own: ByteArray? = null) {
        val back = own?.let(::samples)
        val softer = echo?.takeIf { own != null }?.let { Math.pow(10.0, -it.softer / 20) } ?: 0.0
        val sound = ShortArray(if (own != null && pcm.isNotEmpty()) RATE / 1000 * checkNotNull(echo).lead else 0) + samples(pcm)
        val end = sound.indexOfLast { it > 300 || it < -300 }
        val room = java.util.Random(1)
        var at = 0
        // The way from the player to the microphone.
        fun heard(n: Int) = back?.getOrNull(n - RATE * PATH_MS / 1000)?.let { (it * softer).toInt() } ?: 0
        lastWord = 0
        handed = 0
        AndroidVoiceAudio.testSound = { n ->
            ShortArray(n) { ((if (at + it < sound.size) sound[at + it].toInt() else 0) + heard(at + it) + room.nextInt(41) - 20).coerceIn(-32_768, 32_767).toShort() }.also {
                if (at <= end && at + n > end) {
                    val now = SystemClock.elapsedRealtime()
                    lastWord = now
                    CallLab.log("head last_word")
                    if (late >= 0) main.postDelayed({ CallLab.log("head handed_over ms=${SystemClock.elapsedRealtime() - now}"); handed = SystemClock.elapsedRealtime(); CallLab.line?.owner(request, handOff = true) }, late)
                }
                at += n
            }
        }
        if (over > 0) { val silence = over; over = 0; main.post { CallLab.line?.talk(1, silence) } }
        echo?.let { e -> if (back != null) main.post { CallLab.line?.say(e.words, back) } }
        echo = null
        val began = SystemClock.elapsedRealtime()
        val mine = ++speeches
        val length = end * 1000L / RATE
        // When the app was in front and when the request was over, counted from the last word.
        kotlin.concurrent.thread(isDaemon = true) {
            fun ms() = SystemClock.elapsedRealtime() - (if (lastWord > 0) lastWord else began + length)
            var front = PhoneService.active?.frontTitle()
            var busy = false
            // A request that is over is watched for 4 s more: long enough for a second opening. Without a request nothing says that it is over, so the 15 s stand.
            var ended = Long.MAX_VALUE
            while (mine == speeches && SystemClock.elapsedRealtime() - began < length + 15_000 && SystemClock.elapsedRealtime() - 4_000 < ended) {
                val now = PhoneService.active ?: break
                now.frontTitle().let { if (it != front) { front = it; CallLab.log("head front=${it.replace(' ', '_')} ms=${ms()}") } }
                if (now.busy != busy) { busy = !busy; ended = if (!busy && handed > 0) SystemClock.elapsedRealtime() else Long.MAX_VALUE; CallLab.log("head request=${if (busy) "begins" else "over"} ms=${ms()} front=${front?.replace(' ', '_')}") }
                Thread.sleep(10)
            }
            if (mine == speeches) CallLab.log("head watched questions=$questions")
        }
    }

    /** Opens the app if it is not in front, and is done once it is. */
    private class HeadBrain : Brain {
        override val info = ClaudeProfile.SONNET.describe(Part.BRAIN)
        private var n = 0
        override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>, permit: AccessWindow, run: String): Decision {
            n++
            CallLab.log("planner #$n app=${view.appName.replace(' ', '_')} told=${view.early.isNotEmpty()} steps=${history.size}")
            Thread.sleep(thinks)
            return if (view.appName == app) Decision(Act.Finish("It is there.", ""), "Done") else Decision(Act.OpenApp(app), "Opening $app")
        }
    }
}
