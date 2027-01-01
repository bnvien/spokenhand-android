package dev.airhand.phone

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Bundle
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URL
import java.net.URLStreamHandler
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection

/**
 * Stands in for the provider's HTTPS address, in this test process only. The shipped planner builds, sends and reads
 * its calls as always, but nothing reaches a network. The key is made up, and is erased afterwards.
 */
internal object FarEnd {
    class Call(val method: String, val url: String, val headers: Map<String, String>, val body: ByteArray)
    /** [stalls]: nothing more comes after [body], and the connection stays open until it is ended here. */
    class Reply(val status: Int, val body: String, val stalls: Boolean = false)

    fun <T> standIn(phone: PhoneApp, answer: (Call) -> Reply, work: () -> T): T {
        check(!phone.vault.configured) { "A key is in place" }
        // Once in a process: a second call fails, so nothing can put the real address back.
        URL.setURLStreamHandlerFactory { protocol ->
            if (protocol != "https") null else object : URLStreamHandler() {
                override fun openConnection(url: URL) = TrialMeter.around(connection(url, answer))
            }
        }
        phone.vault.save(("sk-" + "lab-".repeat(8)).toByteArray())
        return try { work() } finally {
            phone.vault.eraseStoredKey()
            check(!phone.vault.configured)
        }
    }

    private fun connection(url: URL, answer: (Call) -> Reply) = object : HttpsURLConnection(url) {
        private val body = ByteArrayOutputStream()
        private val headers = sortedMapOf<String, String>()
        private val reply by lazy { answer(Call(requestMethod, url.toString(), headers, body.toByteArray())) }
        override fun setRequestProperty(key: String, value: String) { headers[key] = value }
        override fun getOutputStream() = body
        override fun getResponseCode() = reply.status
        private val ended = java.util.concurrent.CountDownLatch(1)
        override fun getInputStream(): java.io.InputStream = if (!reply.stalls) reply.body.byteInputStream() else java.io.SequenceInputStream(reply.body.byteInputStream(),
            object : java.io.InputStream() { override fun read(): Int { ended.await(); throw java.io.IOException("Closed") } })
        override fun getErrorStream() = reply.body.byteInputStream()
        override fun connect() = Unit
        override fun disconnect() = ended.countDown()
        override fun usingProxy() = false
        override fun getCipherSuite() = error("Stand-in")
        override fun getLocalCertificates() = null
        override fun getServerCertificates() = error("Stand-in")
    }

    /** A finished answer to [request], streamed when it asked for that. */
    fun said(request: JSONObject, text: String): Reply {
        val response = JSONObject().put("id", "resp_lab").put("status", "completed").put("model", request.getString("model"))
            .put("service_tier", request.optString("service_tier", "default")).put("reasoning", request.optJSONObject("reasoning"))
            .put("usage", JSONObject().put("input_tokens", 1).put("output_tokens", 1)
                .put("input_tokens_details", JSONObject().put("cached_tokens", 0).put("cache_write_tokens", 0)))
            .put("output", JSONArray().put(JSONObject().put("type", "message").put("content",
                JSONArray().put(JSONObject().put("type", "output_text").put("text", text)))))
        if (!request.optBoolean("stream")) return Reply(200, response.toString())
        val events = text.chunked(40).map { JSONObject().put("type", "response.output_text.delta").put("delta", it) } +
            JSONObject().put("type", "response.completed").put("response", response)
        return Reply(200, events.joinToString("") { "data: $it\n\n" })
    }
}

/**
 * Free: every byte the shipped planner and the shipped voice socket would send for fixed input. The same file runs in a build
 * of main as this branch found it, and the two results are compared as files. Only the clock in the request is put to a fixed text.
 */
internal class ControlBytes(private val phone: PhoneApp, private val report: Bundle, private val nonce: String) {
    private val out = ByteArrayOutputStream()
    private var calls = 0
    private val clock = Regex("""\\"now\\":\\"[^\\"]*\\"""")
    private var next: (JSONObject) -> FarEnd.Reply = { error("No answer") }

    private fun put(name: String, text: String) { out.write("--- $name\n$text\n".toByteArray()) }

    private fun answer(call: FarEnd.Call): FarEnd.Reply {
        if (call.method == "HEAD") return FarEnd.Reply(405, "")
        val body = call.body.toString(Charsets.UTF_8)
        check(clock.findAll(body).count() == 1) { "No clock" }
        put("call ${++calls}", "${call.method} ${call.url}\n" + call.headers.entries.joinToString("\n") { "${it.key}: ${it.value}" } +
            "\n" + clock.replace(body) { "NOW" })
        return next(JSONObject(body))
    }

    private fun picture(name: String): ByteArray {
        val bitmap = Bitmap.createBitmap(450, 1000, Bitmap.Config.ARGB_8888)
        Canvas(bitmap).apply {
            drawColor(Color.WHITE)
            drawText(name, 40f, 300f, Paint().apply { textSize = 40f; color = Color.BLACK })
        }
        return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 80, it) }.toByteArray()
    }

    private fun item(ref: Int, role: String, text: String, top: Int, editable: Boolean = false, hint: String = "") =
        ScreenItem(ref, role, text, hint, tappable = !editable, editable = editable, area = listOf(0, top, 1000, top + 80), id = "id_$ref")

    /** Two made-up apps, the same at every run. */
    private inner class World : Hands {
        var screen = "Home"
        var draft = ""
        private var id = 0L
        override fun apps() = listOf("Lab Shop", "Lab Notes", "Calendar", "Clock")
        override fun observe() = ScreenView(if (screen == "Home") "lab.home" else "lab.app", screen, when (screen) {
            "Home" -> listOf(item(1, "text", "Monday", 0))
            "Lab Shop" -> listOf(item(1, "row", "Red kettle", 100), item(2, "row", "Blue kettle", 200))
            "Kettle" -> listOf(item(1, "text", "34 credits \"with\" a caf\u00e9 cup", 100), item(2, "button", "Back", 300))
            else -> listOf(item(1, "field", draft, 100, editable = true, hint = "Note"), item(2, "button", "Save", 300))
        }, image = picture(screen), id = ++id, window = "w")
        override fun perform(act: Act, view: ScreenView): Done {
            val before = screen to draft
            when {
                act is Act.OpenApp -> screen = act.name
                screen == "Lab Shop" && act == Act.Tap(1) -> screen = "Kettle"
                screen == "Lab Shop" && act is Act.Tap -> return Done.Refused("That control moved or changed. Look again.", untouched = true)
                act is Act.Type -> draft = act.text
            }
            return if (before == screen to draft) Done.Unchanged(observe()) else Done.Changed(observe())
        }
    }

    private fun steps(vararg acts: String) = """{"steps":[${acts.joinToString(",") { """{"note":"Working","effect":"NONE","act":$it}""" }}],"notes":"34 credits"}"""

    fun run() {
        val pictures = Pictures.allowed
        val medium = PlannerLine.medium
        Pictures.allowed = true
        PlannerLine.medium = false
        try {
            FarEnd.standIn(phone, ::answer) { requests() }
        } finally {
            Pictures.allowed = pictures
            PlannerLine.medium = medium
        }
        for (eagerness in listOf("low", "medium", "high")) put("live $eagerness", LiveVoiceWire(24_000).start(eagerness = eagerness))
        put("live memory", LiveVoiceWire(24_000).start(VoiceAgents.DEFAULT_VOICE, "\nThe owner likes tea.", "low"))
        put("live audio", LiveVoiceWire(24_000).audio(ShortArray(480) { (it * 7).toShort() }).toString())
        File(phone.cacheDir, "$nonce.bytes").writeBytes(out.toByteArray())
        report.putString("calls", calls.toString())
        report.putString("size", out.size().toString())
        report.putString("sha", MessageDigest.getInstance("SHA-256").digest(out.toByteArray()).joinToString("") { "%02x".format(it) })
    }

    private fun requests() {
        val brain = Engines.brain("openai-sol-low-ultrafast", phone)
        val wait = steps("""{"op":"Wait"}""")
        val home = World().observe()
        val apps = World().apps()
        fun ask(name: String, view: ScreenView, history: List<Turn> = emptyList(), goal: String = "Note the kettle price in Lab Notes", to: Brain = brain) {
            put(name, "")
            val permit = AccessWindow.agent(SystemClock::elapsedRealtime) { true }
            try { to.next(goal, view, history, apps, permit, "bytes-$name") } finally { permit.close() }
        }
        next = { FarEnd.said(it, wait) }
        ask("plain", home)
        ask("no picture", home.copy(image = null))
        ask("keyboard and dialog", home.copy(keyboard = true, dialog = true, partial = true, systemLocales = "en-US,es-MX", unavailable = "Calls"))
        ask("history", home, listOf(Act.OpenApp("Lab Shop"), Act.Tap(1), Act.Type(1, "34 credits"), Act.Scroll(null, Direction.DOWN), Act.Back)
            .map { Turn(Decision(it, "Working", notes = "red is 34"), "Screen changed. Check the result.") })
        ask("session", home.copy(thread = ThreadText(listOf("[\"Owner asked for the time\"]"), 0,
            SessionTranscript.Block("Owner: What time is it?\nAirhand: Ten.", 0, 38, 2, 0))))
        val use = MemoryConversation(phone.personalMemory).context("Send the note")
        put("memory", if (use == null) "off" else "on")
        if (use != null) ask("with memory", home, goal = "Send the note", to = MemoryBrain(brain, use))
        // The first tier is full, so the next one is asked.
        var refused = false
        next = { if (refused) FarEnd.said(it, wait) else { refused = true; FarEnd.Reply(503, """{"error":{"code":"server_is_overloaded"}}""") } }
        ask("next tier", home)
        // The whole loop, with streamed answers, a refused step and history in the phone's own words.
        val answers = ArrayDeque(listOf(steps("""{"op":"OpenApp","text":"Lab Shop"}"""), steps("""{"op":"Tap","ref":2}"""), steps("""{"op":"Tap","ref":1}"""),
            steps("""{"op":"OpenApp","text":"Lab Notes"}"""), steps("""{"op":"Type","ref":1,"text":"34 credits","submit":false}"""),
            steps("""{"op":"Finish","text":"Noted","evidence":"34 credits","announce":true}""")))
        next = { FarEnd.said(it, answers.removeFirstOrNull() ?: steps("""{"op":"GiveUp","text":"No more"}""")) }
        put("loop", "")
        val world = World()
        val result = AgentLoop(brain, world, AccessWindow.agent(SystemClock::elapsedRealtime) { true }).start("Note the red kettle's price in Lab Notes", "bytes-loop")
        put("loop end", "${result.state} ${world.screen} ${world.draft} left ${answers.size}")
        report.putString("loop", "${result.state} left ${answers.size}")
    }
}
