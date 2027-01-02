package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** Review log values in their source file, including the callbacks that format voice and timing lines.
 * Never allow arbitrary tags, throwable arguments, or a general exception for a file or variable name. */
class LogPrivacyTest {
    private val sources = AppSource.files
    // [TimingLog] keeps a line beside the record of a call too, so what goes there is reviewed like what goes to Android's log.
    private val call = Regex("""\b(?:Timing)?Log\s*\.\s*(?:v|d|i|w|e|wtf|println)\s*\(""")
    /** The two calls that pass a reviewed line on. */
    private val passedOn = listOf("android.util.Log.i(tag, line)", "android.util.Log.w(tag, line)")
    private fun read(file: File) = if (file.name != "TimingLog.kt") file.readText() else passedOn.fold(file.readText()) { text, once ->
        assertEquals(once, 2, text.split(once).size)
        text.replace(once, "")
    }
    private val literalTag = Regex("""^\s*"Airhand[A-Za-z]*"\s*,""")
    // Each row is one reviewed set of interpolations, in order. Plain literal lines need no entry.
    private val fields = reviewed(
        "SessionRecorder" to listOf("steps.size|act.javaClass.simpleName|AgentWire.effect(decision)|decideMs",
            "steps.size|terminal|end", "rec.id|status"),
        "OpenAI" to listOf("SystemClock.elapsedRealtime() - start|it", "name|timing|speed?.wire ?: \"none\""),
        // The quick choices: times, a yes or no, a probability, and names from the app's own lists.
        "QuickChoice" to listOf("clock() - began|inTime|opened.joinToString(\"+\")|found?.move ?: if (window.active()) \"failed\" else \"ended\"|String.format(Locale.ROOT, \"%.2f\", found?.moveSure ?: 0.0)|model.name.lowercase()"),
        // While the owner speaks: counts of words and questions, times, and yes or no. Never a word that was heard, nor the app.
        "HeadStart" to listOf("n|clock() - s.askedAt|app != null|s.fits|stage.free()|named != null", "done|clock() - at|clock() - known|clock() - s.began|n|s.overVoice",
            "n|plain(s.words).size|clock() - known", "mine|s?.let { clock() - it.changed } ?: -1|s?.questions ?: 0|s?.overVoice == true", "s.app != null|s.questions"),
        // The ears: why they closed, from fixed words, how often they were open, how long SpokenHand spoke, counts of the sentences heard meanwhile, and Android's error number.
        "EarlyStart" to listOf("why|opened|spoke|start.overVoice|start.openedOver|start.ownWords", "line", "why", "error"),
        // Sizes, counts, times and an exception class name only: never transcript text.
        "ConversationSummary" to listOf("fold.entries.size|inputBytes|fold.previous?.carried?.size ?: 0",
            "clock() - began|applied|SessionTranscript.bytes(reply.narrative)|shown?.carried?.size ?: 0|reply.added.size|reply.corrected.size",
            "clock() - began|e.javaClass.simpleName|failures"),
        // Remembered conversations: closed reason and action codes, row and byte counts, times. Never words or hashes.
        "ConversationArchive" to listOf("opened.reason|opened.retry", "rows", "e.javaClass.simpleName", "it.javaClass.simpleName", "what|e.javaClass.simpleName",
            "ticks() - began|e.javaClass.simpleName", "ticks() - began|folded", "rows",
            "written|deleted|bytes|ticks() - began|summary != null", "rows",
            "words.size|result.sessions|result.entries|ticks() - began", "rows", "rows", "rows"),
        "AssistantService" to listOf("action|showFlags|service != null"),
        // Notifications: a fixed reply outcome code only, never a title, text, sender or app.
        "NoticeReader" to listOf("sent.code"),
        // The session cap: its length in minutes, a yes/no and a wait in milliseconds only.
        "SessionCap" to listOf("minutes", "minutes|running", "minutes|over"),
        // How many transcript entries a private request marked: a count only.
        "AgentContext" to listOf("marked"),
        // A named step: found or dropped, the way or the reason from a closed set, and milliseconds.
        // Why Memory refused to save or delete: a fixed word of MemoryRefusal.
        "AgentLoop" to listOf("(gone.why ?: MemoryRefusal.FAILED).wire", "(reply.why ?: MemoryRefusal.FAILED).wire"),
        // why: what ended a drawing, fixed words only. A saved one (yes or no, its size and the time).
        "PhoneService" to listOf("on", "kept.why", "used", "how", "counts", "why", "failed == null|page.size|SystemClock.elapsedRealtime() - began"),
        // What a typed message means for those that wait: one of five fixed names, two counts and a time.
        // A run that maps an app: one of five fixed questions, counts, times and fixed words for how it ended. Never the app or a label.
        "MapQuestions" to listOf("question|ms()|end|asked"),
        "MapPhone" to listOf("kind|ms", "kind|change.name|change.selected|change.checked|change.gone|change.words|asked|did?.name?.lowercase()|ms", "end|found.pages.size|sign.count|found.pressed|found.skipped.size|ask.asked|now() - began",
            // The keys are fixed words of [MapWalk.explore] for why a control was left out, each with a count.
            "page|state.name.lowercase()|it.key|it.value|counts.entries.joinToString(\" \") { \"\${it.key}=\${it.value}\" }", "sign.count|now() - began", "problem.javaClass.simpleName|sign.count|now() - began"),
        // Pictures from the web: counts, sizes, times and fixed words for why one did not come. Never an address or a word.
        "WebPictures" to listOf("shown.size|large|shown.sumOf { it.bytes.size }|clock() - began", "found.size|pages.size|clock() - began|it.key.name.lowercase()|it.value"),
        // The files of the chat: kinds, sizes, counts, times and fixed words for why. Never a name or a word.
        "FileDesk" to listOf("ref.kind.name|size|ref.count", "why.name|size|problem.javaClass.simpleName", "ref.kind.name|(it as? FileRefused)?.why ?: it.javaClass.simpleName",
            "ref.kind.name|ref.size|text.parts.size|text.parts.count { it.bare }|text.bytes", "(it as? FileRefused)?.why ?: it.javaClass.simpleName", "it.size|it.sumOf { p -> p.second.size }", "what|SystemClock.elapsedRealtime() - began"),
        "ChatDesk" to listOf("verdict.kind|open.size|verdict.of.size|SystemClock.elapsedRealtime() - began"),
        // What an open call holds: the kind of a failure only, never a key.
        "OpenCall" to listOf("it.javaClass.simpleName", "it.javaClass.simpleName"),
        // Export and import: whether it went well, times, how many rows, and a fixed word or an error's kind for why not. Never a name or a word of the file.
        "DataDesk" to listOf("problem == null|(System.nanoTime() - began) / 1_000_000|problem?.javaClass?.simpleName", "problem == null|(System.nanoTime() - began) / 1_000_000|(problem as? BadData)?.why ?: problem?.javaClass?.simpleName",
            "problem == null|count|(System.nanoTime() - began) / 1_000_000|problem?.javaClass?.simpleName"),
        // Lab only: four times yes or no.
        "PlanLab" to listOf("phone.subscription.signedIn|phone.onSubscription|phone.limitReached|phone.setupShowing"),
        // Lab only: scripted requests on lab screens.
        "CallLab" to listOf("text"),
        "CallService" to listOf("it.javaClass.simpleName"),
        "AndroidConversation" to listOf("at - partialAt|if (endedAt > 0) at - endedAt else -1"),
        // How long SpokenHand's finger waited for the way under its own icon: a time, yes, no or never, and whether the step was final.
        "LiveOverlay" to listOf("SystemClock.uptimeMillis() - began|told|final"),
        "LiveInk" to listOf("now - motion.started|motion.duration"),
        "LiveScreen" to listOf("total|windows.size|slow", "w.type|rootMs", "kind|copyMs|count - before|slowChild|nulls"),
        "PhoneHands" to listOf("durations", "lookMs|readMs|lookMs - readMs", "privateReason", "privateReason",
            "ready.view.frame?.let { SystemClock.uptimeMillis() - it.at } ?: -1",
            "shotStart - born|reads|end - shotStart|lastRead - started + end - shotStart|frame?.let { delivered - it.stamp.at } ?: -1|image?.size ?: 0|block?.name?.lowercase() ?: \"none\"",
            // A swipe from spot to spot: yes or no, its length in pixels and its time. Never where it was.
            "aside|touched|done|far.toInt()|ms",
            "act::class.simpleName|result::class.simpleName", "pause.paused",
            // Which check a closer look failed: a number.
            "check",
            // Why a spot was not compared: a number.
            "check",
            // Whether the picture around a spot was compared and held the touch: two yes or no, and a time.
            "current != null|held|SystemClock.uptimeMillis() - began",
            "if (stale) 1 else 0|planned?.let { SystemClock.uptimeMillis() - it.at } ?: -1|SystemClock.uptimeMillis() - lastRead",
            // A shortcut began on the page's text: times, and whether the page was clear, one of two fixed words.
            "shotStart - born|reads|end - shotStart|lastRead - started + end - shotStart|if (clear) \"clear\" else \"read\"",
            "view.app != fresh.app|view.dialog|fresh.dialog", "old.role|old.area|it.area", "old.role|old.area|fresh.items.size",
            "actStarted - born", "duration|accepted", "kind|waited", "placed", "attempt.down|attempt.travel|attempt.block?.name ?: \"NO_COMPLETION\"",
            "it", "arrived != null|launch.inFront|reads|lastSettleMs",
            // Which conditions of [LaunchCheck.miss] or [LaunchCheck.home] a read failed: eleven fixed words, pinned in LaunchCheckTest.reasonsAreFixedWords.
            "why", "SystemClock.uptimeMillis() - started|aborted",
            // Direct requests and controls: the control's fixed name, refusal codes, counts and yes/no only.
            "act.control.wire|ok", "act.control.wire|ok", "refusal.code|check|act.extras.size|act.screen", "refused.refusal.code|refused.check|request.extras.size|request.screen", "read.access.ordinal|read.notices.size", "done", "act.extras.size|act.screen|prepared.chooser|prepared.missing.isNotEmpty()",
            "!aborted|elapsed", "now - started|remaining", "SystemClock.uptimeMillis() - started|!aborted",
            // Whether a chosen option's other values came, and the wait.
            "it != null|SystemClock.uptimeMillis() - start",
            "area.take(2).joinToString(\",\")",
            // Whether a system panel over the place to touch closed, and the wait.
            "clear|SystemClock.uptimeMillis() - began",
            // Whether a control that was missing on a page still opening came back, and the wait.
            "back|SystemClock.uptimeMillis() - began",
            // A page read for its exact text: how it ended, two counts and a yes or no.
            "read.end|read.pieces.size|read.text.length|read.returned|read.loose",
            "followed", // a slider set to a value: whether it stands there
            // A sideways step: finger or action, a fixed word for why, a length in pixels and times.
            // All the way up or down: up, down, forward or backward, how many steps, how it ended as one of three fixed words, and a time.
            "way|steps|end|SystemClock.uptimeMillis() - started",
            "stands|told", // whether a page that reads otherwise after a scroll still stands where it stood, and whether its app said that it scrolled
            "used|why|if (finger) strokeLength else 0|if (finger) strokeMs else 0", "SystemClock.uptimeMillis() - lifted"),
        // Why a page has no picture: fixed words, Android's error number and counts, reviewed through pictureNote below.
        Allowed.PICTURES to listOf("what", "error"),
        // Which check dropped the pictures: a closed reason, a yes/no and counts only.
        "PictureGuard" to listOf("(reason ?: PictureBlock.UNKNOWN).name.lowercase()|windows.size|given", "ticket.given"),
        // A contact lookup: the number of matches only.
        "DirectHands" to listOf("people.size"),
        // The faster planner's line: a closed set of events, times, a picture's size and the names of the speed that answered and the one asked for only.
        // An unusable answer adds the name of its reason, from a closed set.
        // Which skills opened: names of the app's own files and who opened them.
        // why: what ended a connection: silence, refused, connection or answer. Fixed words only.
        "PlannerLine" to listOf("why", "event.name.lowercase()|ms|bytes|first|reason?.name?.lowercase()|served|wished|life|which",
            // Which of two lines is asked next, and who said so: fixed words.
            "if (line === search) \"search\" else \"steps\"|why", "fresh.joinToString(\"+\") { it.name }|by|ahead.way.name.lowercase()",
            // Conversation reset counts, then planner timing, token and search counts.
            "counts", "counts",
            // The map of an app: its name from the app's own files, and a yes or no.
            "map.name|map.shows(view)"),
        "TapDispatch" to listOf("method|reason|ok", "ok", "method|accepted"),
        // The chat: the kind of an error only, never a word or a key of an item.
        "ChatStore" to listOf("it.javaClass.simpleName", "it.javaClass.simpleName"),
        "TypingService" to listOf("it.javaClass.simpleName"),
        "PhoneApp" to listOf("it.javaClass.simpleName"),
        "PlannerSocket" to listOf("dialed|secured|at()"),
        // spoken_final: fixed event names with closed refusal, stop and failure codes plus numeric timings only.
        "SpokenFinal" to listOf("event", "characters", "at - start", "duration ?: -1", "source", "cause",
            "extra|extra == MAX_EXTRA_MS", "grace", "cause|it", "it|code"),
        // The model-voice warning: closed refusal codes, counts, stream times and yes/no only.
        // PhraseSession.state() builds its fields from counts and sample offsets, never the heard words.
        "ModelWarning" to listOf("words.length", "session.voiceStartedAt - asked",
            "session.recognizedAt - played|(end - session.firstIndex) * 1000 / rate", "now() - played",
            "session.state()", "reason", "reason|quiet|session.state()",
            // Early close: when silence was fed, after the request and on the fed stream.
            "now() - asked|session.cutStream * 1000 / rate"),
        // The recogniser fed the model's audio: callback kinds, part counts, word start times on the fed
        // stream, byte and time counters, closed failure causes. "it" forwards this file's own lines.
        "AndroidPhraseListener" to listOf(
            "kind|count|said|parts?.firstOrNull()?.timestampMillis ?: -1|parts?.lastOrNull()?.timestampMillis ?: -1|writtenBytes / BYTES_PER_MS",
            "SystemClock.elapsedRealtime() - started", "cause",
            "partials|partialText|segments|finals|parts|blank|untimed|queuedBytes / BYTES_PER_MS|writtenBytes / BYTES_PER_MS|waitedMs|firstResult",
            "next.name.lowercase()|cause", "state.name.lowercase()", "it",
            "count|samples.size * 1000L / VoiceSound.RATE|failure ?: \"none\"|ms", "failure ?: \"no_match\""),
        "AndroidVoiceAudio" to listOf("track.underrunCount",
            "action|reason|1000L * samples / rateHz|System.nanoTime() / 1_000_000|epoch|queued|written|head|1000L * head / rateHz|silenced|underruns"),
        "LiveVoiceAgent" to listOf("id", // generated quick counter
            "sent.text.toByteArray().size|sent.spoken|most", // how long a refused message was, never its words
            // note: clock values only, for the guard against earlier speech.
            "action|reason|1000L * samples / audio.rateHz|count|samples|startMs|lastMs|firstMicMs|micMs|detail|note",
            "action|reason|1000L * samples / audio.rateHz|samples|clockMs()|sentMs|captionEnd|replyAfter|discardedThrough|detail",
            "offset|state",
            "event.start|event.end|sentMs|blocked ?: if (guard != null) \"guard\" else if (stale) \"stale\" else if (quiet) \"pending\" else \"open\"",
            "by|reason|end|replyStart|sentMs|clockMs()", // refused goodbye: fixed names and clock values
            "event|clockMs()|sentMs", // a step begins or ends: a fixed word and clock values
            "clockMs()|sentMs", // the end asked for in a request: clock values only
            "if (done) \"new_words\" else \"unfinished\"|clockMs()|sentMs", "task != null|sentMs|clockMs()", // or in a goodbye
            // An answer waits, is dropped or withdrawn: clock values, and why it was dropped, new_request or goodbye.
            "clockMs()|sentMs", "reason|clockMs()|sentMs", "clockMs()|sentMs",
            "clockMs()|sentMs", // Live hears that its own hand-off started nothing: clock values only
            // A goodbye that waits: "sound" or "goodbye", why it was decided from a closed set, and clock values.
            "open.first|open.second|now + MAX_WAIT_MS|sentMs|now",
            "if (open == null) \"no_new_words\" else \"wait_limit\"|now - since|sentMs|now",
            "clockMs() - it|sentMs|clockMs()",
            "it.reason|now - it.at|now|sentMs", // reply start: fixed update reasons and clock values
            "interval|(interval - lastQueueMs).coerceAtLeast(0)|now|sentMs|state",
            // The owner speaks up and the voice ends: clock values, yes or no, and a reason from a closed set.
            "at|now|sentMs|task != null|atOnce()", "reason|begun.from|begun.limit|now|sentMs",
            "reason|from|end|end?.minus(from)|clockMs()|sentMs", "event.start|event.end|sentMs"),
        // A prepared line: the name of an event from a closed set, counts by day and times.
        "InstantConnect" to listOf("name|count", "if (line === prepared) \"prepared\" else if (prepared != null) \"beside\" else \"today\"|age|clock() - began", "counts"),
        "UseLearner" to listOf("it.javaClass.simpleName", "looks|again|new|words|worked|longest"), // what use brought to a map: counts and times, and the class of a failure
        "StartWatch" to listOf("ready|waited|passed()"), // the start of a call: a yes or no and times
        "LiveVoiceRtc" to listOf("offerMs|answerMs"), // how long the start of a call took
        "LiveVoiceTurns" to listOf("text", "text", // both private formatters are scanned below
            "caption.start|caption.end|now() - event.end", "caption.start|caption.end|caption.overlap|caption.control", "event.offset|consumedThrough|pending?.offset|it.start|it.end|it.control|" +
                "owner?.let { \"\${it.start}-\${it.end} control=\${it.control}\" }",
            "now() - it.end|event.offset|it.end", "caption.start|caption.end|event.offset",
            "now() - caption.end", "now() - caption.end|waited|why")
    )

    /** Rows for one file are joined, so a place in [Allowed] can move without a change here. */
    private fun reviewed(vararg rows: Pair<String, List<String>>) = rows.groupBy({ it.first }, { it.second }).mapValues { it.value.flatten() }

    // A nonliteral argument must match one of these exact reviewed calls, once in its own file.
    private val passthrough = mapOf(
        "SpokenFinal" to listOf("frames.sumOf { it.size } * 1000L / ticket.backlogRate", "(now() - it)",
            "if (cause == \"\") ticket.stopLate?.let { \"\" }.orEmpty() else \"\"", "(reason?.let { code -> \"\" } ?: \"\")"),
        "PhoneApp" to listOf("it"), // WebPictures' log callback, reviewed through its helper below
        "WebPictures" to listOf("reasons.entries.sortedBy { it.key }.joinToString(\"\") { \"\" }.ifEmpty { \"\" }"),
        "SessionRecorder" to listOf("it"),
        "PhoneHands" to listOf("tapTrace",
            "fresh.items.filter { it.role == old.role && it.text == old.text }.take(8).joinToString { it.area.toString() + it.axis }"),
        "PhoneService" to listOf("outcome"), // AgentLoop.onActionFinish, fixed reasons only
        "FloatingVoice" to listOf("blocked.joinToString().ifEmpty { \"\" }"),
        "FileDesk" to List(6) { "\"\", began" }, // the time a reading began, reviewed through its helper below
        "MapPhone" to listOf("line"), // MapRun's own lines, reviewed through its helper below
        "LiveVoiceAgent" to listOf("it", "line"),
        "ConversationSummary" to listOf("it"),
        "ConversationArchive" to listOf("it"),
        "AgentLoop" to listOf("it"), // onMemoryLog, reviewed through its helper below
        "SessionCap" to listOf("it") // SessionLimit's log callback, reviewed through its helper below
    )
    private val helpers = mapOf(Allowed.PICTURES to "pictureNote", "WebPictures" to "log", "MapPhone" to "log", "FileDesk" to "note", "PictureGuard" to "note", "ModelWarning" to "timing", "AndroidPhraseListener" to "timing", "ConversationSummary" to "log", "ConversationArchive" to "log", "HeadStart" to "log", "EarlyStart" to "log", "SessionCap" to "log", "AgentLoop" to "onMemoryLog", "SessionRecorder" to "diagnostic", "LiveVoiceAgent" to "trace|decision", "LiveVoiceTurns" to "note|timing",
        "SpokenFinal" to "timing", "TapDispatch" to "log",
        "LiveScreen" to "slow\\.append")

    private class Scan(val s: String, var i: Int) {
        val holes = mutableListOf<String>()
        val code = StringBuilder()
        fun string() {
            check(!s.startsWith("\"\"\"", i)) { "Use a plain string in a log statement" }
            i++
            while (s[i] != '"') when {
                s[i] == '\\' -> i += 2
                s[i] == '$' && s[i + 1] == '{' -> { i += 2; val start = i; until('}', null); holes += s.substring(start, i).trim(); i++ }
                s[i] == '$' && (s[i + 1].isLetter() || s[i + 1] == '_') -> {
                    val start = ++i
                    while (s[i].isLetterOrDigit() || s[i] == '_') i++
                    holes += s.substring(start, i)
                }
                else -> i++
            }
            i++
        }
        fun until(close: Char, record: StringBuilder?) {
            var depth = 0
            while (true) {
                val c = s[i]
                when {
                    c == '"' -> { string(); record?.append("\"\""); continue }
                    c == '\'' -> { val end = s.indexOf('\'', i + 2); record?.append(s, i, end + 1); i = end + 1; continue }
                    c in "({[" -> depth++
                    c in ")}]" -> { if (depth == 0 && c == close) return; depth-- }
                }
                record?.append(c)
                i++
            }
        }
    }

    private fun verify(file: String, text: String): Int {
        val allowed = fields[file].orEmpty().toMutableList()
        val raw = passthrough[file].orEmpty().toMutableList()
        fun review(start: Int, tagged: Boolean) {
            if (tagged) assertTrue("Use a fixed log tag in $file", literalTag.containsMatchIn(text.substring(start)))
            val scan = Scan(text, start)
            scan.until(')', scan.code)
            val values = scan.holes.joinToString("|")
            assertTrue("$file: unreviewed log values $values", values.isEmpty() || allowed.remove(values))
            val code = if (tagged) scan.code.toString().substringAfter(",") else scan.code.toString()
            val rest = code.trim().replace(Regex("""\s+"""), " ").removePrefix("\"\" + ")
            assertTrue("$file: unreviewed log argument $rest",
                rest.split(" + ").all { it == "\"\"" } || raw.remove(rest))
        }
        val calls = call.findAll(text).toList()
        calls.forEach { review(it.range.last + 1, true) }
        helpers[file]?.let { names ->
            Regex("""(?<!fun )\b(?:$names)\s*\(""").findAll(text).forEach { review(it.range.last + 1, false) }
        }
        return calls.size
    }

    @Test fun everyLogValueIsARolePositionCountOrTime() {
        assertTrue(sources.sumOf { verify(it.nameWithoutExtension, read(it)) } >= 10)
    }

    /** What a call is looked into by is kept with the call, so none of these lines goes to Android's log alone, and no other line is kept. */
    @Test fun theLinesAboutTimesAreKeptAndNoOthers() {
        val timing = Regex("""\bTimingLog\s*\.\s*[iw]\s*\(\s*"(\w+)"""")
        val alone = Regex("""\bLog\s*\.\s*\w+\s*\(\s*"Airhand(?:Run|Voice|Hands|Timing)"""")
        assertEquals(emptyList<String>(), sources.filter { alone.containsMatchIn(it.readText()) }.map { it.name })
        assertEquals(setOf("AirhandRun", "AirhandVoice", "AirhandHands", "AirhandTiming"),
            sources.flatMap { file -> timing.findAll(file.readText()).map { it.groupValues[1] } }.toSet())
        // A list is filled by [TimingLog] and by nobody else.
        assertEquals(listOf("TimingLog.kt"), sources.filter { "times.add(" in it.readText() }.map { it.name })
        for (leak in listOf("TimingLog.i(\"AirhandRun\", \"\$target\")", "TimingLog.w(tag, \"done\")", "TimingLog.i(\"AirhandRun\", outcome)\nTimingLog.i(\"AirhandRun\", outcome)"))
            assertThrows(AssertionError::class.java) { verify("PhoneService", leak) }
    }

    private val copy = """context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(APP_NAME, text))"""
    private val other = Regex("""printStackTrace|getStackTraceString|System\s*\.\s*(?:out|err)|\bprint(?:ln)?\s*\(|import\s+android\.util\.Log(?:\s+as\b|\.)|ClipboardManager|setPrimaryClip|\.notify(?:AsPackage)?\s*\(|Log\s*::""")
    /** Copy in a bubble's menu, and a notification that says that an answer is there, without a word of it. */
    private val chat = mapOf(
        "ChatActivity" to listOf("import android.content.ClipboardManager",
            """getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(APP_NAME, words))"""),
        "TypingService" to listOf("""desk.notify(ID, Notification.Builder(phone, CHANNEL).setSmallIcon(R.drawable.notice).setContentTitle(if (failed) "Your question has no answer yet" else "Your answer is ready") .setContentIntent(open(phone)).setAutoCancel(true).build())"""))
    private fun unexpected(file: String, text: String): Boolean {
        val compact = text.replace(Regex("""\s+"""), " ")
        val reviewed = if (file == Allowed.CLIPBOARD) listOf("import android.content.ClipboardManager", copy) else chat[file].orEmpty()
        return other.containsMatchIn(reviewed.fold(compact) { rest, once -> rest.replaceFirst(once, "") })
    }

    @Test fun noOtherWayToPrint() {
        assertEquals(emptyList<String>(), sources.filter { unexpected(it.nameWithoutExtension, it.readText()) }.map { it.name })
        assertTrue(AppSource.text(Allowed.CLIPBOARD).replace(Regex("""\s+"""), " ")
            .contains(copy.replace(Regex("""\s+"""), " ")))
        assertFalse(unexpected(Allowed.CLIPBOARD, copy))
        for (leak in listOf(copy, "clipboard.setPrimaryClip(data)", "println(words)", "e.printStackTrace()",
                "System.err.print(words)", "Log.getStackTraceString(e)"))
            assertTrue(leak, unexpected(Allowed.CLIPBOARD, copy + leak))
        assertTrue(unexpected("Other", copy))
    }

    @Test fun theScanCatchesText() {
        // Inject a leak into each real call, including callbacks that forward a single formatted value.
        var checked = 0
        for (file in sources) {
            val text = read(file)
            for (match in call.findAll(text)) {
                val start = match.range.last + 1
                val end = Scan(text, start).apply { until(')', null) }.i
                val statement = text.substring(match.range.first, end)
                assertThrows(AssertionError::class.java) { verify(file.nameWithoutExtension, statement + " + privateWords)") }
                checked++
            }
        }
        assertTrue(checked >= 10)
        for (line in listOf("Log.i(\"AirhandRun\", \"\$target\")", "Log.i(\"AirhandRun\", \"\${old.text.take(30)}\")",
                "Log.w(\"AirhandVoice\", \"error\", e)", "Log.w(\"AirhandVoice\", \"\${e.message}\")",
                "Log.i(\"AirhandRun\", outcome)\nLog.i(\"AirhandRun\", outcome)"))
            assertThrows(AssertionError::class.java) { verify("PhoneService", line) }
        assertThrows(AssertionError::class.java) { verify("LiveVoiceTurns", "note(\"\${event.id}\")") }
    }

    @Test fun runEventsKeepTheOperationAndTimingWithoutOwnerScreenOrResultText() {
        val trace = mutableListOf<String>()
        val seal = object : RecordSeal {
            override fun seal(plain: ByteArray) = error("not used")
            override fun open(sealed: ByteArray) = error("not used")
        }
        val recorder = SessionRecorder(File("."), seal, { true }, "test", elapsed = { 41L },
            background = {}, diagnostic = { trace += it })
        val canary = "Synthetic Person 5550101"
        val rec = recorder.begin(emptyMap(), canary)!!
        val screen = ScreenView(canary, canary, listOf(ScreenItem(1, "button", canary)))
        rec.step(Decision(Act.Tap(1), canary), screen, 23L)
        rec.result(canary)
        rec.step(Decision(Act.Finish(canary, canary), canary), screen, 17L)
        recorder.close(rec, canary, canary)
        assertTrue(trace.toString(), trace.none { "Synthetic" in it || "5550101" in it })
        assertEquals(5, trace.size)
        assertTrue(trace.first().startsWith("step 1 Tap ") && trace.first().endsWith("decide=23ms"))
        assertEquals("result 1 terminal=false at_ms=0", trace[1])
        assertEquals("result 2 terminal=true at_ms=0", trace[3])
        assertEquals("end ${rec.id} state=UNKNOWN", trace.last())
        assertTrue(canary in EngineJson.write(rec.json()))
    }

    @Test fun privateTextCannotBeALogTagOrShutdownToast() {
        assertFalse(literalTag.containsMatchIn("words, \"done\""))
        assertFalse(literalTag.containsMatchIn("\"Airhand\$words\", \"done\""))
        val shutdown = AppSource.text("PhoneService").substringAfter("override fun onDestroy()")
            .substringBefore("super.onDestroy()")
        assertTrue("stopAgent()" in shutdown)
        assertFalse("Toast" in shutdown)
    }

    @Test fun testHooksCannotReturnCallbacksInPersonalBuilds() {
        for (hook in listOf("testSource", "testEvents", "testBrain", "testAllow", "testBeforeFinal", "testAtFinalCheck",
            "testProblem", "testCall", "testLink", "testFollowUp", "observer")) {
            val declarations = sources.flatMap { it.readLines().zipWithNext() }.filter { "var $hook:" in it.first && "@Volatile" in it.first }
            assertEquals(hook, "get() = if (BuildConfig.DEBUG) field else null", declarations.single().second.trim())
        }
    }

    @Test fun setupDescribesContextAndSpeech() {
        val setup = AppSource.text("SettingsActivity")
        assertTrue("R.string.share_screen_detail_pictures" in setup)
        assertTrue("OpenAI receives the sound of the call, the results of tasks and the first lines on your screen." in setup)
    }
}
