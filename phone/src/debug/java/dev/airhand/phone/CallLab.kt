package dev.airhand.phone

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock

/**
 * Lab only: a whole call without a provider, driven from the shell, so that it runs as on a phone. An instrumented
 * process keeps the microphone and the network whatever the screen does, so instrumentation cannot answer this question.
 * The voice agent, the session, the microphone, the hands and the lock are the real ones. The line to GPT Live and the
 * planner are scripted. Only the shell can send to it.
 */
class CallLab : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val phone = context.applicationContext as PhoneApp
        val words = intent.getStringExtra("words").orEmpty()
        intent.getStringExtra("do")?.takeIf { it.startsWith("chat-") }?.let { return ChatLab.run(phone, it, words) }
        intent.getStringExtra("do")?.takeIf { it.startsWith("map-") }?.let { return MapLab.run(phone, it, words) }
        intent.getStringExtra("do")?.takeIf { it.startsWith("list-") }?.let { return ListLab.run(phone, it, words) }
        intent.getStringExtra("do")?.takeIf { it.startsWith("data-") }?.let { return DataLab.run(phone, it, words) }
        intent.getStringExtra("do")?.takeIf { it.startsWith("plan-") }?.let { return PlanLab.run(phone, it, words) }
        intent.getStringExtra("do")?.takeIf { it.startsWith("head-") }?.let { return HeadLab.run(phone, it, words) }
        when (intent.getStringExtra("do")) {
            "zoom-lab", "left-lab", "right-lab", "twins-lab", "album-lab", "gallery-lab", "stroke-lab", "field-lab" -> kotlin.concurrent.thread {
                val hands = PhoneHands(checkNotNull(PhoneService.active), { true })
                val before = checkNotNull(hands.observe())
                if (before.app != "dev.airhand.lab") return@thread
                val mode = intent.getStringExtra("do")
                val result = hands.perform(when (mode) {
                    "left-lab" -> Act.Scroll(null, Direction.RIGHT)
                    "right-lab" -> Act.Scroll(null, Direction.LEFT)
                    "album-lab" -> Act.Tap(before.items.single { it.text == "Bộ sưu tập" && it.tappable }.ref)
                    "gallery-lab" -> Act.Tap(before.items.single { it.role == "button" && it.text.isEmpty() }.ref)
                    "stroke-lab" -> {
                        val area = before.items.single { it.text.equals("Xóa tranh", true) }.area
                        val y = (area[1] + area[3]) / 2
                        Act.Swipe(DropSpot(840, y), DropSpot(140, y))
                    }
                    "field-lab" -> Act.Type(before.items.single { SearchBox.field(it) }.ref, "mùa hạ")
                    "twins-lab" -> {
                        val lists = before.items.filter { it.scrollable }
                        if (lists.size != 2 || lists[0].text != lists[1].text || lists[0].area != lists[1].area)
                            return@thread log("$mode $words no matching pair")
                        Act.Scroll(lists.first().ref, Direction.RIGHT)
                    }
                    else -> Act.Zoom(ZoomDirection.OUT)
                }, before)
                val after = (result as? Done.Changed)?.view
                if (mode == "field-lab") return@thread log("$mode $words typed=${after?.items?.singleOrNull { SearchBox.field(it) }?.text == "mùa hạ"}")
                log("$mode $words ${result.javaClass.simpleName} same=${after != null && ScreenReader.signature(before) == ScreenReader.signature(after)}")
            }
            "arm" -> arm(phone)
            // After "|": what Live tells the owner as it hands the request over.
            "say" -> line?.owner(words.substringBefore('|'), handOff = true, words.substringAfter('|', ""))
            // Live talks for a while, and the owner says something small over it.
            "talk" -> line?.talk()
            // Live says [words] by itself. "hand": it hands over what was said before. "slow": how many seconds each thing it is told to say takes.
            "voice" -> line?.speak(words)
            "hand" -> line?.hand()
            "slow" -> line?.seconds = words.trim().toInt()
            "notices" -> NoticeReader.switch(phone, words.trim() == "on")
            // After "|": how many ms the words took, for a moment that is short.
            "word" -> line?.owner(words.substringBefore('|'), handOff = false, took = words.substringAfter('|', "900").toInt())
            "bye" -> line?.goodbye(words.substringBefore('|').ifEmpty { "Goodbye" }, words.substringAfter('|', "900").toInt())
            // The owner begins to speak: the lab's microphone is silent, so the agent's own report is made here.
            "onset" -> PhoneService.active?.let { service ->
                (PhoneService::class.java.getDeclaredField("session").apply { isAccessible = true }.get(service) as? VoiceAgentHost)?.spoken()
            }
            "key" -> phone.vault.save(("sk-lab" + "0".repeat(40)).toByteArray())
            // For the checks before a call, whatever the lab's planner is.
            "keys" -> {
                phone.vault.save(("sk-lab" + "0".repeat(40)).toByteArray())
                DeviceKey(phone, KeySlot.ANTHROPIC).save(("sk-ant-lab" + "0".repeat(40)).toByteArray())
            }
            // What sorts new words, prepared: "next" asks for the last move once more.
            "repeats" -> PhoneService.testRouter = object : LiveFollowUp {
                override fun decide(active: List<String>, incoming: List<String>, permit: AccessWindow) =
                    if (incoming.last() == "next") LiveFollowUp.Intent.REPEAT else LiveFollowUp.Intent.CONTINUE
            }
            // Gemini's, which only the decision model can need.
            "google" -> DeviceKey(phone, KeySlot.GOOGLE).save(("AQ.lab" + "0".repeat(40)).toByteArray())
            "forget" -> for (slot in KeySlot.entries) DeviceKey(phone, slot).eraseStoredKey()
            // One real question that costs nothing: the lab's key is none, so the company refuses it.
            "quick" -> phone.model.prepareChoices(phone.quickModel, Skills.now(), FasterPlanner.splits(phone.liveChoice()?.brain))
            // AI Models as stored, and what the next question uses. "reset": as an owner who has chosen nothing.
            "models" -> {
                if (words == "gemini") phone.quickModel = QuickModel.GEMINI
                // A planner of another company, whose key is needed too.
                if (words == "claude") phone.plannerChoice = ClaudeProfile.SONNET.id
                if (words == "reset") {
                    phone.getSharedPreferences("options", Context.MODE_PRIVATE).edit().apply {
                        remove("quick_model")
                    }.apply()
                    phone.helperSpeed = ServiceTier.FAST
                    phone.plannerChoice = null
                    phone.shareScreen = true
                }
                log("models planner=${phone.liveChoice()?.brain} helper=${Sol.MODEL}/${phone.helperSpeed.wire} quick=${phone.quickModel.id} share=${phone.shareScreen} issue=${phone.liveIssue()?.replace(' ', '_')}")
            }
            "net" -> net(phone)
            // "en announced": with the line "announcements" turned round, so that final actions are announced.
            "language" -> {
                val code = words.substringBefore(' ')
                phone.language = Languages.stored(code)
                if (words.endsWith(" announced")) Languages.now = Language(code, EngineJson.read(
                    checkNotNull(javaClass.getResourceAsStream("/languages/$code.json")).bufferedReader().use { it.readText() })!! + ("announcements" to true))
                log("language ${phone.language} ${Languages.now.speech} announces=${Languages.now.announces}")
            }
            // The helper's answer about an ended call, after so many ms, and whether the credential for it is at hand. "real": the helper itself.
            "sum" -> PhoneService.testSummary = if (words == "real") null else { fold ->
                fun lent() = phone.summaryKey.lend(Helper.current.slot) {}
                note(phone, "summary begins entries=${fold.entries.size} lent=${lent()}")
                Thread.sleep(words.toLong())
                note(phone, "summary ends lent=${lent()}")
                SessionTranscript.FoldReply("The lab call was summed up.", emptyList(), emptyMap())
            }
            // With a number, so that whoever asks finds the answer to their own question.
            "state" -> note(phone, if (words.isEmpty()) "state" else "state $words")
            "still" -> words.split('|').let { (n, other, seconds) -> Still(phone, n, other, seconds.toLong() * 1_000).look() }
            // What the phone does to a call without its service.
            "unserved" -> CallService.stop(phone)
            "off" -> {
                phone.shareScreen = false
                phone.hideOrbAfterCall = true
                LiveConnection.testLine = null; PhoneService.testBrain = null; PhoneService.testRouter = null; PhoneService.testSearch = null; PhoneService.testSummary = null; PhoneService.testAnswer = null; PhoneService.testDial = null; HeadLab.run(phone, "head-off", ""); ChatDesk.testFollowUp = null }
        }
    }

    private fun arm(phone: PhoneApp) {
        phone.shareScreen = true
        phone.hideOrbAfterCall = false
        // In Quiet the first words about a request are never heard, so they count as not said. Other tools leave a lab in Quiet.
        phone.taskUpdates = UpdateLevel.NORMAL
        LiveConnection.testLine = { LabLine(phone).also { line = it } }
        PhoneService.testBrain = { goal -> LabBrain(goal) }
        PhoneService.testDial = ChatLab.web
        // The decision model's view of an answer, by its first word. Null is unsure, and then the planner has to say.
        // Like the real one it goes by what the voice has asked last.
        PhoneService.testAnswer = { held, said, _ ->
            val words = said.last().second
            log("answer about ${held.about} whom=${held.whom} turns=${said.size}")
            if (said.last { !it.first }.second.substringAfterLast("Shall I", "??").count { it == '?' } > 1) FinalAnswer.Said.ELSE else when (words.trim().substringBefore(' ').trim('.', ',').lowercase()) { "yes" -> if ("fifteen" in words) FinalAnswer.Said.ELSE else FinalAnswer.Said.YES; "no" -> FinalAnswer.Said.NO; "fine" -> null; else -> FinalAnswer.Said.ELSE }
        }
        ChatDesk.testFollowUp = ChatLab.words
        PhoneService.testSearch = ChatLab.pictures
        PhoneService.active?.floating?.start()
        log("armed service=${PhoneService.active != null}")
    }

    /** One real request with a key that is none: the provider's refusal proves the key was at hand and the network works. */
    private fun net(phone: PhoneApp) {
        val pending = goAsync()
        kotlin.concurrent.thread {
            val began = SystemClock.elapsedRealtime()
            val permit = AccessWindow.agent(SystemClock::elapsedRealtime) { phone.reachable() }
            val said = runCatching { phone.model.pictures(Act.FindPictures("lamp"), permit) }
                .fold({ "answer" }, { (it as? Blocked)?.explanation ?: it.javaClass.simpleName })
            log("net ${SystemClock.elapsedRealtime() - began} ms: $said")
            pending.finish()
        }
    }

    companion object {
        internal var line: LabLine? = null
        internal fun log(text: String) { android.util.Log.i("AirhandCallLab", "$text") }
        internal fun note(phone: PhoneApp, what: String) {
            val guard = phone.getSystemService(KeyguardManager::class.java)
            val mine = phone.getSystemService(AudioManager::class.java).activeRecordingConfigurations
            log("$what awake=${phone.getSystemService(PowerManager::class.java).isInteractive} keyguard=${guard.isKeyguardLocked} " +
                "locked=${guard.isDeviceLocked} idle=${phone.getSystemService(PowerManager::class.java).isDeviceIdleMode} " +
                "call=${phone.call.open} openai=${phone.call.holds(KeySlot.OPENAI)} session=${PhoneService.active?.inSession} " +
                "busy=${PhoneService.active?.busy} recordings=${mine.size} silenced=${mine.map { it.isClientSilenced }}")
        }
    }
}

/** GPT Live's side of the line, from a script. */
internal class LabLine(private val phone: PhoneApp) : LiveVoiceTransport {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var receive: (String) -> Unit
    private var hear: (ShortArray) -> Unit = {}
    private var micMs = 0L
    private var count = 0
    private var peak = 0.0
    private var sum = 0.0
    private var next = 0L
    private var since = 0L

    override fun connect(first: String, receive: (String) -> Unit, failed: (String) -> Unit) {
        this.receive = receive
        val session = checkNotNull(EngineJson.read(first))["session"] as Map<*, *>
        CallLab.log("line connected model=${session["model"]} voice=${((session["audio"] as Map<*, *>)["output"] as Map<*, *>)["voice"]}")
        receive("""{"type":"session.started","session":{"model":"${VoiceAgents.LIVE_2}"}}""")
    }
    override fun hear(sound: (ShortArray) -> Unit) { hear = sound }
    override fun send(text: String) {
        val event = checkNotNull(EngineJson.read(text))
        CallLab.log("to_live ${event["type"]} ${event["content"] ?: ""}")
        // Whatever Live is told to say, it says: a second of tone and the words as its caption.
        if (event["type"] == "session.commentary.append") main.postDelayed({ speak(event["content"] as String) }, 900)
    }
    override fun finish() { CallLab.log("line finished"); main.postDelayed({ receive("""{"type":"session.closed","reason":"close_requested","usage":{"seconds":1}}""") }, 200) }
    override fun close() { CallLab.log("line closed") }

    override fun microphone(samples: ShortArray): Boolean {
        micMs += 1000L * samples.size / 24_000
        val rms = Math.sqrt(samples.sumOf { it.toDouble() * it } / samples.size)
        count++; sum += rms; peak = maxOf(peak, rms)
        val now = SystemClock.elapsedRealtime()
        if (now >= next) {
            CallLab.note(phone, "mic frames=$count over_ms=${if (since == 0L) 0 else now - since} mean=${(sum / count).toInt()} peak=${peak.toInt()}")
            count = 0; sum = 0.0; peak = 0.0; since = now; next = now + EVERY_MS
        }
        return true
    }

    var seconds = 1
    fun speak(words: String) {
        val start = micMs.toInt()
        repeat(10 * seconds) { n -> main.postDelayed({
            hear(ShortArray(2_400) { (6_000 * Math.sin(it * 0.1)).toInt().toShort() })
            if (n == 0) receive(EngineJson.write(mapOf("type" to "session.output_transcript.delta", "delta" to words, "start_ms" to start, "end_ms" to start + 1_000)))
        }, n * 100L) }
    }

    /** Three sentences of 2.4 s with a breath between them, sent as Live sends them: 20 ms at a time, the captions ahead of the sound.
     * [silence]: seconds of silence behind them, which Live sends as well. */
    fun talk(sentences: Int = 3, silence: Int = 0) {
        val from = SystemClock.uptimeMillis()
        val start = micMs.toInt()
        repeat(sentences) { sentence ->
            val at = sentence * 2_800
            repeat(4) { n -> main.postAtTime({ receive(EngineJson.write(mapOf("type" to "session.output_transcript.delta",
                "delta" to if (n == 3) " word." else " word", "start_ms" to start + at + n * 600, "end_ms" to start + at + n * 600 + 200))) }, from + at + n * 600) }
        }
        repeat(sentences * 140 + silence * 50) { n -> main.postAtTime({
            hear(ShortArray(480) { if (n < sentences * 140 && n % 140 < 120) (6_000 * Math.sin((n * 480 + it) * 0.1)).toInt().toShort() else 0 })
        }, from + 100 + n * 20L) }
    }

    /** [sound] as Live sends it: 20 ms at a time, each word's caption ahead of it. */
    fun say(words: String, sound: ShortArray) {
        val from = SystemClock.uptimeMillis()
        val start = micMs.toInt()
        val each = words.split(' ')
        val length = sound.size / 24
        each.forEachIndexed { n, word ->
            val at = length * n / each.size
            main.postAtTime({ receive(EngineJson.write(mapOf("type" to "session.output_transcript.delta", "delta" to if (n == 0) word else " $word",
                "start_ms" to start + at, "end_ms" to start + at + length / each.size))) }, from + at)
        }
        sound.toList().chunked(480).forEachIndexed { n, piece -> main.postAtTime({ hear(piece.toShortArray()) }, from + 100 + n * 20L) }
    }

    private var hands = 0
    fun hand() = receive("""{"type":"session.delegation.created","offset_ms":${micMs.toInt()},"delegation":{"id":"lab-${++hands}","target":"client"}}""")
    /** The owner said [words]: their caption and, for a request, Live's hand-off. */
    fun owner(words: String, handOff: Boolean, announced: String = "", took: Int = 900) {
        val end = micMs.toInt()
        receive(EngineJson.write(mapOf("type" to "session.input_transcript.delta", "delta" to words, "start_ms" to maxOf(0, end - took), "end_ms" to end)))
        if (handOff) hand()
        if (announced.isNotEmpty()) main.postDelayed({ speak(announced) }, 600)
    }

    /** A goodbye as Live answers it: with exactly its fixed words. */
    fun goodbye(words: String, took: Int) {
        owner(words, handOff = false, took = took)
        main.postDelayed({ speak(Languages.now.signOff) }, 900)
    }

    private companion object { const val EVERY_MS = 5_000L }
}

/** A planner by the request's first word. What it is shown goes to the log: only lab screens are open here. */
internal class LabBrain(private val asked: String) : Brain {
    override val info = ClaudeProfile.SONNET.describe(Part.BRAIN)
    private var n = 0
    private var sent = false
    private fun step(act: Act, note: String, effect: Effect = Effect.NONE) = Decision(act, note, effect)
    private fun ScreenView.item(text: String) = items.first { it.text.startsWith(text) }.ref

    override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>, permit: AccessWindow, run: String, progress: BrainProgress): Decision {
        if (asked.startsWith("atlas ")) {
            CallLab.log("planner #1 dark=${view.dark}")
            return PlannerLine(OpenAiProfile.SOL_LOW.searching()) { Atlas(Goodbye.mentioned(asked), view.chat) }.use {
                it.Request().next(goal, view, history, apps, permit, run, progress)
            }
        }
        if (asked.startsWith("look ") || asked.startsWith("report ")) {
            progress.searching(true)
            try { ChatLab.waitForSearch(asked, permit) } finally { progress.searching(false) }
            progress.found(emptyList())
        }
        photo = progress.photo
        sight = progress.sight
        return next(goal, view, history, apps, permit, run)
    }
    private var photo: MemoryPhoto? = null
    private var sight: FileSight? = null

    override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>, permit: AccessWindow, run: String): Decision {
        n++
        CallLab.log("planner #$n goal=${goal.take(40)} dark=${view.dark} app=${view.appName} items=${view.items.size} first=${view.items.firstOrNull()?.text?.take(40)} " +
            "steps=${history.size} last=${history.lastOrNull()?.result?.take(90)}")
        view.thread?.conversation?.let { CallLab.log("planner hears #$n ${it.said.map { said -> said.second }} saying=${it.saying}") }
        // Nothing is asked of the way to a message's warning, and more than twenty scenes go it.
        Thread.sleep(if (asked.startsWith("send")) 200 else 700)
        if (history.lastOrNull()?.result?.startsWith(CallScreen.NOT_DONE) == true && view.dark)
            return step(Act.Finish("I can’t do that while the phone is locked. Ask me again after unlocking.", ""), "Answering")
        ChatLab.plan(asked, n, view, history, photo, sight)?.let { return it }
        // The owner was asked about the final step instead, and has answered.
        if (history.lastOrNull()?.decision?.act is Act.Ask) sent = false
        val text = if ("fifteen" in goal) "Fifteen minutes late" else "Running late"
        return when (asked.substringBefore(' ').lowercase()) {
            "open" -> if (view.appName == "Clock") step(Act.Finish("Clock is open.", "", announce = true, endCall = Goodbye.mentioned(asked)), "Done") else step(Act.OpenApp("Clock"), "Opening Clock")
            // Goes on until somebody stops it.
            "long" -> if (n % 2 == 1) step(Act.OpenApp("Settings"), "Opening Settings") else step(Act.Home, "Going home")
            // "film pause" or "film play": the media step, and then what the phone said of it.
            "film" -> if (n == 1) step(Act.Control(SystemControl.MEDIA, asked.substringAfter(' ')), "Asking the player", Effect.CHANGE)
                else step(Act.Finish(history.last().result.take(200), ""), "Answering")
            // The next photo and its ending in one answer. What comes after that only looks.
            "turn" -> if (n == 1) step(Act.Scroll(view.items.first { it.scrollable && it.axis == "horizontal" }.ref, Direction.RIGHT), "Next photo")
                    .copy(following = listOf(step(Act.Finish("The next photo", "", announce = false, again = listOf("next")), "Done")))
                else step(Act.Finish("It did not turn.", ""), "Answering")
            // Three stops, and then how it ends is the request's last word.
            "errand" -> when (n) {
                1 -> step(Act.OpenApp("Settings"), "Opening Settings")
                2 -> step(Act.Home, "Going home")
                3 -> step(Act.OpenApp("Clock"), "Opening Clock")
                else -> when (asked.substringAfterLast(' ')) {
                    "fails" -> throw Blocked("The clock did not answer, so I stopped.")
                    "asks" -> step(Act.Ask("Do you mean the round clock or the square one?"), "Asking")
                    else -> step(Act.Finish("The errand took three stops.", ""), "Answering")
                }
            }
            // A mail that one row's swipe puts away: "archive" names the row, "sweep" gives the finger's way over it.
            "archive", "sweep" -> {
                val row = view.items.find { it.text.startsWith("Jo Diaz") }
                if (view.items.none { it.text == "Inbox" }) step(Act.GiveUp("The inbox is not open any more."), "Answering")
                else if (row == null) step(Act.Finish("The mail is archived.", "", announce = "was told at once" !in history.lastOrNull()?.result.orEmpty()), "Answering")
                else Decision(if (asked.startsWith("archive")) Act.Scroll(row.ref, Direction.RIGHT) else (row.area[1] + row.area[3]).let { Act.Swipe(DropSpot(850, it / 2), DropSpot(100, it / 2)) },
                    "Archiving the mail from Jo Diaz", Effect.COMMIT)
            }
            // A reply through a notification, for a group that the shell has posted.
            "reply" -> if (history.lastOrNull()?.decision?.act is Act.ReplyNotice) step(Act.Finish(history.last().result.take(120), ""), "Answering")
                else Decision(Act.ReplyNotice("", "Chess club", "", "I will"), "Replying", Effect.COMMIT)
            "send" -> when {
                // Never twice: what the message's own page shows decides.
                sent -> if (view.items.any { it.text == "Sent" }) step(Act.Finish("The message is sent.", "", announce = "was told at once" !in history.last().result), "Answering") else step(Act.GiveUp("The message is not sent."), "Answering")
                view.appName != "Lab Chat" -> step(Act.OpenApp("Lab Chat"), "Opening Lab Chat")
                view.items.none { it.editable } -> step(Act.Tap(view.item("Ari Lane")), "Opening the chat")
                "ask me" in goal.substringAfterLast("Owner said: ") -> step(Act.Finish("It is still not sent.", ""), "Answering")
                view.items.first { it.editable }.text.let { it.isEmpty() || it != text && "fifteen" in goal } -> step(Act.Type(view.items.first { it.editable }.ref, text), "Typing")
                else -> Decision(Act.Tap(view.item("Send")), "Sending", Effect.COMMIT, recipient = "", message = text, kind = AgentGate.Kind.SEND).also { sent = true }
            }
            else -> step(Act.Finish("Paris.", ""), "Answering")
        }
    }
}

/** A scripted search on the real planner line. Only the provider is replaced. */
private class Atlas(private val goodbye: Boolean, private val chat: Boolean) : ModelLink {
    override val lastReceived = 0L
    private val closed = java.util.concurrent.CountDownLatch(1)
    private var first = true
    override fun connect() = Unit
    override fun ping() = Unit
    override fun close() { closed.countDown() }
    override fun send(text: String) {
        check((EngineJson.read(text)?.get("tools") as List<*>).single().toString().contains("web_search"))
    }
    override fun receive(): String {
        if (first) {
            first = false
            CallLab.log("search begins")
            return """{"type":"response.web_search_call.searching"}"""
        }
        val cancelled = closed.await(if (chat || goodbye) 2 else 34, java.util.concurrent.TimeUnit.SECONDS)
        CallLab.log("search ends cancelled=$cancelled")
        if (cancelled) throw java.io.EOFException()
        val answer = """{"skills":[],"steps":[{"note":"Answering","effect":"NONE","act":{"op":"Finish","text":"Paris.","evidence":"","announce":true,"end_call":$goodbye}}],"notes":""}"""
        return """{"type":"response.completed","response":{"id":"atlas","status":"completed","output":[
            {"type":"web_search_call","status":"completed","action":{"type":"search","sources":[{"url":"https://example.org/atlas"}]}},
            {"type":"message","content":[{"type":"output_text","text":${ScreenJson.quote(answer)}}]}]}}"""
    }
}
