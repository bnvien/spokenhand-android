package dev.airhand.phone

import dev.airhand.phone.ShortcutSilence.Check
import dev.airhand.phone.ShortcutSilence.Why

/** What the owner said before a pause, which nobody has acted on or answered. What it means for the words after it, the models decide. */
internal data class SaidBefore(val words: String, val seconds: Int)

/** Live provides two independent fragment streams and a delegation offset, without final turns or task text. */
internal class LiveVoiceTurns(
    private val later: (Long, () -> Unit) -> Unit,
    private val heard: (String, Boolean) -> Unit,
    private val said: (String, Boolean) -> Unit,
    private val request: (String, String) -> Unit,
    private val cancel: () -> Unit,
    private val clarify: (String) -> Unit,
    /** A whole Shortcut runs from the transcript at once; [adopt] links Live's later hand-off to it. */
    private val quick: (String) -> Unit = {},
    private val adopt: (String) -> Unit = {},
    /** Milliseconds of microphone audio sent so far, on Live's own clock. */
    private val now: () -> Long = { -1L },
    private val duplicate: (String) -> Unit = {},
    private val newSpeech: (LiveVoiceWire.Words) -> Unit = {},
    private val matching: () -> Unit = {},
    private val farewell: (Int) -> Unit = {},
    private val activeTask: () -> Boolean = { false },
    private val phoneTurn: () -> Long? = { null },
    private val ownerWords: () -> Unit = {},
    private val replyBegan: (Int, Boolean) -> Unit = { _, _ -> },
    private val overlapsPlayback: (Int, Int) -> Boolean = { _, _ -> false },
    /** The phone's own voice said a goodbye there. */
    private val goodbyeAloud: () -> Boolean = { true },
    /** What counts as a stop while a final action's warning or Stop window is open ([ReadbackWindow.hearsStop]); null
     *  outside it, where only the bare word does. */
    private val stopWindow: () -> ((String) -> Boolean)? = { null },
    private val overlapping: (String, Boolean) -> Unit = heard,
    private val guarded: () -> Boolean = { false },
    private val resume: (String?, Int, Int) -> Unit = { _, _, _ -> },
    // A rejected guarded caption cannot borrow an unrelated task's late Stop claim.
    private val handoff: (String, String, String, Int) -> Long? = { id, text, _, _ ->
        request(id, text)
        phoneTurn()
    },
    /** No task, planner question or warning. Otherwise the voice can be reading out a goodbye, so one that it has just said is not the owner's. */
    private val idle: () -> Boolean = { false },
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000 },
    private val shortcutSilence: () -> ShortcutSilence? = { null },
    private val speaking: () -> Boolean = { false },
    /** Why a goodbye did not end the call, and when it ended. Never the words. */
    private val refused: (String, Int) -> Unit = { _, _ -> },
    /** Where the sound of the voice that was last heard ends, on Live's clock. -1: not known. */
    private val voiceEnd: () -> Long = { -1L }
) {
    private class Caption(val start: Int, val emit: (String, Boolean) -> Unit) {
        /** Where the sentence began that it goes on with, and how long the pause before it was. */
        var begun = start
        var pause = 0
        /** What is open of the parts it goes on with. */
        var open = ""
        var text = ""
        var hasWords = false
        /** Where the first spoken fragment began; punctuation can come before it. */
        var spokenFrom = -1
        var signOff = false
        /** Where each fragment of Live's begins, in [text] and on its clock. */
        val starts = mutableListOf<Pair<Int, Int>>()
        var end = start
        var final = false
        var control = false
        /** How much of [text] came before the Stop window opened: a request with "stop" in it is no stop. */
        var beforeWindow = 0
        var overlap = false
        var continuation = false
        /** What the owner said just before in the same turn, kept to check a goodbye after [earlier] is cleared. */
        var lead = ""
        /** The reply the owner heard before these words. */
        var after: Caption? = null
        /** The words a quick Shortcut ran on, or null. */
        var fired: String? = null
        var firedTurn: Long? = null
        /** Without the words a Shortcut has already run on: a goodbye behind them is one. */
        val rest get() = fired?.trim()?.takeIf { text.trim().startsWith(it) }?.let { behind(text.trim(), it) } ?: text

        // Live appends punctuation separately, sometimes after the shortcut has already acted.
        // Only ignore formatting after the exact fired prefix. Keep every added word for Live.
        fun sameShortcut(): Boolean {
            val prefix = fired ?: return false
            val more = text.drop(prefix.length)
            return text.startsWith(prefix) && (more.all { it.isWhitespace() || it == '.' || it == '!' } || OwnName.only(more))
        }

        fun finish() {
            if (final) return
            final = true
            if (text.isNotBlank()) emit(text.trim(), true)
        }
    }

    private var owner: Caption? = null
    private var model: Caption? = null
    private var muted: Caption? = null
    private var replyStarted = -1L
    /** The latest reply, also after it was interrupted or settled. */
    private var reply: Caption? = null

    // Audio may arrive well before the first output caption. Record the mic
    // position once per reply, never move it forward on each audio packet.
    fun playbackStarted() {
        replyStarted = maxOf(replyStarted, now())
    }

    // A suppressed reply must never appear in the conversation or split the
    // owner's request. Only its whole, settled caption can be a control.
    fun mutedWords(event: LiveVoiceWire.Words, settled: (Int, String) -> Unit) {
        val previous = muted
        if (previous == null && event.delta.isBlank()) return
        if (previous != null && event.start - previous.end > GAP_MS) {
            previous.finish()
            return
        }
        val caption = previous ?: Caption(event.start) { text, _ -> settled(event.start, text) }.also { muted = it }
        caption.end = event.end
        val text = caption.text + event.delta
        caption.text = text
        later(GAP_MS) {
            if (!closed && muted === caption && caption.text == text) caption.finish()
        }
    }

    val mutedStart get() = muted?.start
    // Only this existing control can still matter across a delivered outcome.
    val possibleMutedSignOff get() = muted?.let { LiveVoiceWire.SIGN_OFF.startsWith(Route.words(it.text)) } == true
    fun discardMuted() { muted = null }

    /** Where the captions of the reply end so far. */
    val replyEnd get() = model?.end
    val replyText get() = model?.text.orEmpty()
    /** Words of Live's that begin at [start] go on with its reply. */
    fun replyGoesOn(start: Int) = model?.let { !it.final && start - it.end <= GAP_MS } == true

    /** The rest of a sentence the owner spoke over: shown with it, never as a new reply, so it leaves their request alone. */
    fun finishSentence(event: LiveVoiceWire.Words) {
        val caption = model?.takeUnless { it.final } ?: return
        caption.text += event.delta
        caption.end = maxOf(caption.end, event.end)
        caption.emit(caption.text.trim(), false)
    }

    /** What the voice said is over, and heard. Its next words are another reply. */
    fun endReply() {
        model?.finish()
        model = null
        spokenOver = false
    }

    // Drop a scheduled final caption when the speaker has been interrupted.
    fun discardReply(): Int? {
        // A caption can settle while several seconds of its audio are still queued.
        // An interruption still needs that offset to reject late continuations.
        val end = model?.end
        model?.final = true
        model = null
        return end
    }

    val pendingSignOff get() = model?.let { !it.final && it.signOff } == true

    fun finishSignOff() {
        if (!closed && pendingSignOff) model?.finish()
    }

    private val seen = mutableSetOf<String>()
    private var pending: LiveVoiceWire.Delegate? = null
    val unsettledInput get() = pending != null || owner?.let { !it.final && it.text.isNotBlank() } == true
    private var consumedThrough = -1
    private var lastInputEnd = -1
    /** The same without pieces that hold no word. Only a late Stop is measured by it. */
    private var lastWordEnd = -1
    private var brakeTurn: Long? = null
    /** The assistant's name, or its beginning, as the first late words: what follows it decides. */
    private var lateName = ""
    /** The owner spoke over a reply that still goes on. A gap in its captions makes no new reply of it, which would
     *  split what the owner is saying. */
    var spokenOver = false
    /** The words given to [newSpeech] are a stop. */
    var braking = false
        private set
    /** The owner's last words ask to stop or cancel and nothing else, by whatever name: that is no goodbye. */
    var stopping = false
        private set
    /** Those words. The end of a name can come when Live's reply has begun, which starts a new caption. */
    private var stopWords = ""
    private var stopEnd = 0
    private var lastMatched: Int? = null
    private var onset = -1L
    private var lastSpeechStart = -1

    // Compare audio offsets, not the order in which the two streams settle.
    fun speechAfter(start: Int) = onset > start || lastSpeechStart > start

    // For a goodbye, sound and words count apart: sound alone may be noise, and more goodbye is no objection.
    private var latest: Caption? = null
    private var otherWords = -1

    /** A goodbye in one breath with a stop is one whatever was said before. */
    private fun closes(caption: Caption) = Goodbye.closes(if (caption.control) caption.text else "${caption.lead} ${caption.rest}")

    /** The owner's latest turn is, so far, only a goodbye. */
    val closing get() = latest?.let(::closes) == true

    /** The owner began to say something after [start] that is more than a goodbye. */
    fun newWordsAfter(start: Int) = otherWords > start || latest?.let { it.spokenFrom > start && !closes(it) } == true

    /** Where the owner's latest words end. */
    val heardThrough get() = lastInputEnd

    /** The latest reply, begun after [start], ends in the sign-off, also behind a result. */
    fun signedOffAfter(start: Int) = reply?.let { it.start > start &&
        " ${Route.words(it.text)}".endsWith(" ${LiveVoiceWire.SIGN_OFF}") } == true

    /** Where the sign-off begins that ends the reply just settled, behind what else it says. */
    val signOffBehind get() = model?.let { said -> LiveVoiceWire.signOffBehind(said.text)?.let { at -> said.starts.last { it.first <= at }.second } }

    /** The owner said something between the reply before this one and [start] that was not handed over, and nothing newer of theirs is open. */
    fun spokeBefore(start: Int) = pending == null && lastInputEnd <= start + REPLY_OVERLAP_MS &&
        latest?.let { !it.overlap && it.spokenFrom < start && it.end > maxOf(consumedThrough, model?.after?.end ?: -1) } == true

    /** The owner began a goodbye after [start]. Until it settles it can still become a request. */
    fun goodbyeAfter(start: Int) = closing && latest!!.spokenFrom > start

    /** Sound after [start] that the owner's goodbye does not explain. Its words may still come, or it was noise. */
    fun soundAfter(start: Int) = onset > maxOf(start, latest?.takeIf(::closes)?.end ?: -1)

    /** A fresh microphone onset may be a real request whose caption was lost. */
    fun speechAt(offset: Long) { onset = offset }
    private val earlier = mutableListOf<String>()
    private var lastRequest: String? = null
    private var closed = false
    private var quickCaption: Caption? = null

    private fun continuing(caption: Caption) = guarded() &&
        !caption.overlap && !overlapsPlayback(caption.start, caption.end) &&
        !caption.continuation && earlier.isEmpty() && SpokenResume.command(caption.text)

    // The delegation can run ahead of its caption. Only the first separate input
    // in that gap can brake the matched task. Never reopen the request itself.
    private fun allowLateBrake(text: String, turn: Long?) {
        val last = text.lastOrNull() ?: return
        if (lastWordEnd < consumedThrough && (last.isLetterOrDigit() || last in ".!?") &&
            !QUOTE_START.containsMatchIn(text)) { brakeTurn = turn; lateName = "" }
    }

    /** A goodbye behind the request that arrives when the request is already handed over. */
    private var lateWords = ""
    private fun lateGoodbye(event: LiveVoiceWire.Words) {
        if (closed || event.start < lastWordEnd || overlapsPlayback(event.start, event.end) && goodbyeAloud()) return
        lateWords += event.delta
        val words = lateWords
        later(GAP_MS) {
            if (closed || lateWords != words) return@later
            lateWords = ""
            if (Goodbye.closes(words.dropWhile { it.isWhitespace() || it in ".,!?" })) farewell(event.start)
        }
    }

    private fun lateInput(event: LiveVoiceWire.Words) {
        lateGoodbye(event)
        val turn = brakeTurn ?: return
        if (event.delta.all { it.isWhitespace() || it in ".!?" }) return // Also the full stop of the request itself.
        // Ignore replays, but an opening quote can arrive as punctuation at the caption edge.
        if (event.end < lastWordEnd || event.end == lastWordEnd && !QUOTE_START.containsMatchIn(event.delta)) return
        val late = lateName + event.delta
        fun stops(words: String) = words.trim().trimEnd('.', '!').lowercase() in BRAKE
        val stop = stops(late) || Goodbye.stops(late) || brake(late) && OwnName.bare(late).any { stops(it.rest) }
        if (!stop && !closed && event.start > lastWordEnd && OwnName.begins(late)) { lateName = late; return }
        brakeTurn = null
        if (closed || event.start <= lastWordEnd || event.end <= event.start ||
            !stop && stopWindow()?.invoke(event.delta) != true ||
            !activeTask() || phoneTurn() != turn) return
        ownerWords()
        braking = true
        stopping = true
        stopWords = late
        stopEnd = event.end
        newSpeech(event)
        waiting.clear()
        cancel()
    }

    /** The one place for words that nobody has acted on or answered, each with its beginning and end on Live's clock. The next hand-over takes them along,
     * once. From then on they belong to that request. */
    private val waiting = mutableListOf<Triple<String, Int, Int>>()
    /** What began until then is over. */
    private var over = -1L
    /** Those that go with the hand-over that is being made. */
    var along = emptyList<SaidBefore>()
        private set

    /** The owner has typed: what they had said until then is over. */
    fun end() {
        waiting.clear()
        over = maxOf(now(), lastInputEnd.toLong())
    }

    /** What is open of [c] and the parts before it: no Shortcut that ran, and not the voice itself. */
    private fun open(c: Caption): String = if (c.control || c.begun <= over || c.begun < replyStarted || closes(c)) "" else
        "${c.open} ${c.rest.trim().takeUnless { c.overlap || heardVoice(c) || it.none(Char::isLetterOrDigit) || OwnName.only(it) }.orEmpty()}".trim()

    /** The microphone took up the voice: [c] began while it could be heard, or right behind it, and says nothing but words of its, in their order. One word
     * alone can be an answer. */
    private fun heardVoice(c: Caption): Boolean {
        val words = Route.words(c.text).split(' ')
        return words.size > 1 && listOfNotNull(c.after, reply).any { voice ->
            val said = Route.words(voice.text).split(' ').iterator()
            c.start <= (voiceEnd().takeIf { it >= 0 } ?: voice.end.toLong()) + ECHO_MS && words.all { word -> said.asSequence().any { it == word } }
        }
    }

    /** The owner begins anew at [start], too long after [last] to be joined to it here. A hand-over that is open can still mean [last] if it came in time. */
    private fun keep(last: Caption, start: Int) {
        if (last.control || closes(last)) waiting.clear()
        else if (start - last.end > MAX_AGE_MS && pending?.let { it.offset - last.end <= MAX_AGE_MS } != true)
            open(last).takeIf { it.isNotEmpty() }?.let { waiting += Triple(it.take(MAX_REQUEST), last.begun, last.end) }
    }

    private fun old(at: Int) { waiting.removeAll { (_, begin, end) -> begin < replyStarted || at - end > WAITING_MS } }

    private fun take(caption: Caption) {
        along = waiting.map { (words, _, end) -> SaidBefore(words, (caption.begun - end) / 1_000) }
        waiting.clear()
    }

    /** Words are open that came before those of this moment. Live's words come late, and the phone's recognizer knows only the newest sentence. */
    val wordsOpen: Boolean get() {
        old(now().toInt())
        return waiting.isNotEmpty() || owner?.let { (now() - it.end in HeadStart.OVER_MS..WAITING_MS || it.pause > HeadStart.OVER_MS) && open(it).isNotEmpty() } == true
    }

    fun words(piece: LiveVoiceWire.Words, busy: Boolean) {
        if (piece.delta.isEmpty()) return
        val blank = piece.owner && piece.delta.isBlank()
        // Live can send a piece without a word long after the last one. Behind "Continue" more may follow it, a "?" for instance, and a stopped
        // message must not go out for a question. So there the wait begins again. It counts as said right behind the word then.
        val event = owner?.takeIf { blank && !it.final && piece.start - it.end > GAP_MS && continuing(it) }
            ?.let { LiveVoiceWire.Words(true, piece.delta, it.end, it.end) } ?: piece
        if (event.owner) {
            if (event.end <= consumedThrough) return lateInput(event)
            lastInputEnd = maxOf(lastInputEnd, event.end)
            if (!blank) {
                brakeTurn = null
                lastWordEnd = maxOf(lastWordEnd, event.end)
            }
        }
        val spoken = event.delta.any(Char::isLetterOrDigit)
        if (event.owner && spoken) ownerWords()
        var caption = if (event.owner) owner else model
        // A reply can overlap the final word of the question it answered.
        // Compare starts, even when that word arrived after the reply.
        val answered = event.owner && caption != null && caption.start < replyStarted &&
            event.start >= replyStarted && spoken
        val overlap = event.owner && overlapsPlayback(event.start, event.end)
        if (caption == null || event.start - caption.end > GAP_MS || caption.final || answered ||
            caption.overlap && !overlap && guarded() && event.start - caption.end >= 200) {
            // Live can send a piece without a word long after the last one, and hand the request over only then. As a caption of its
            // own it would stand in the place of the words. How old those are still counts from their own end.
            if (blank) return
            caption?.finish()
            // Join genuine pauses, but never append a missed hand-off to a
            // request after a long gap or an intervening assistant response.
            if (!event.owner && spokenOver) Unit
            else if (!event.owner) {
                // Bind once. A late fragment (even punctuation) must never rebind
                // an old reply to a correction that arrived in the meantime.
                replyBegan(event.start, owner?.let { !it.overlap && !it.continuation && it.end <= event.start &&
                    !overlapsPlayback(it.start, it.end) && it.hasWords } == true)
                replyStarted = maxOf(replyStarted, event.start.toLong())
                earlier.clear()
            } else if (caption != null) {
                if (caption.control || caption.overlap || event.start - caption.end > MAX_AGE_MS || answered || caption.start <= over) {
                    keep(caption, event.start)
                    earlier.clear()
                    quickCaption = null
                } else if (caption.text.isNotBlank()) {
                    // Keep the beginning, including any constraints. One character over
                    // the phone's request limit is enough to detect overflow at hand-off.
                    val remaining = MAX_REQUEST + 1 - earlier.sumOf { it.length + 1 }
                    if (remaining > 0) earlier += caption.text.trim().take(remaining)
                }
            }
            // A reply that starts inside the owner's turn clears [earlier], but does not split what was said.
            val lead = caption?.takeIf { event.owner && !it.overlap && !it.control &&
                event.start - it.end <= if (answered) GAP_MS else MAX_AGE_MS.toLong() }
                ?.let { "${it.lead} ${it.rest.trim()}".trim().take(MAX_REQUEST) }.orEmpty()
            val last = caption.takeIf { event.owner && earlier.isNotEmpty() }
            caption = Caption(event.start, if (overlap) overlapping else if (event.owner) heard else said)
            if (last != null) { caption.open = open(last); caption.begun = last.begun; caption.pause = event.start - last.end }
            if (event.owner) old(caption.begun)
            caption.continuation = earlier.isNotEmpty()
            caption.lead = lead
            // The reply began in the owner's pause, and they went on with their sentence: the request is all of it, not its last words.
            if (answered && lead.isNotEmpty() && !guarded()) { earlier += lead; caption.open = lead }
            caption.after = reply
            if (event.owner) owner = caption else { model = caption; reply = caption }
        }
        val text = caption.text + event.delta
        caption.text = text
        caption.end = event.end
        if (event.owner) {
            // A suffix of the same utterance may overlap the reply. Use the
            // first spoken fragment, not punctuation or the last word. A new
            // microphone onset still wins even before the caption splits.
            if (spoken && !caption.hasWords) {
                caption.hasWords = true
                caption.spokenFrom = event.start
                latest?.takeIf { !closes(it) }?.let { otherWords = maxOf(otherWords, it.spokenFrom) }
                latest = caption
                lastSpeechStart = maxOf(lastSpeechStart, event.start)
            }
            // Deliver overlapping transcripts and honour Stop. Sound from the speaker
            // cannot become a command, even when its caption or handoff arrives late.
            if (overlap) caption.overlap = true
            // Only a standalone brake cancels immediately. A farewell must settle first.
            val said = if (stopping && spoken && caption.text == event.delta && event.start - stopEnd <= GAP_MS) stopWords + event.delta else ""
            val goesOn = said.isNotEmpty() && (brake(said) || naming(said))
            val alreadyStopped = caption.control || goesOn
            val hears = stopWindow()
            if (hears == null) caption.beforeWindow = text.length
            // Punctuation that arrives after the window has closed does not make a stop a request again.
            if (spoken || !caption.control)
                caption.control = brake(text) || Goodbye.stops(text) || hears?.invoke(text.substring(caption.beforeWindow)) == true || goesOn || alreadyStopped && naming(text)
            // A late suffix may extend past the start of our answer without
            // being a new interruption. Always honor an explicit brake.
            braking = caption.control
            // "Stop listening" goes on after the word, and is a goodbye.
            if (spoken) {
                stopping = goesOn || caption.control && (SpokenStop.last(text) || naming(text, whole = false))
                stopWords = if (goesOn) said else text
                stopEnd = event.end
            }
            if (pending == null && spoken && (caption.control || event.start >= replyStarted))
                newSpeech(event)
            if (caption.control) waiting.clear()
            if (caption.control && !alreadyStopped) cancel()
            pending?.let { settle(it) }
            // Only idle shortcuts can fire early. A short fragment during work can belong to a longer revision.
            if (!activeTask() && !caption.control && !caption.overlap && caption.fired == null && pending == null && earlier.isEmpty() &&
                waiting.isEmpty() && Reflexes.quick(text.trim())) {
                timing("transcript ${caption.start}-${caption.end} is a Shortcut, ${now() - event.end} ms after the words")
                waitForQuiet(caption, text, spoken)
            }
        } else {
            caption.starts += text.length - event.delta.length to event.start
            caption.signOff = Route.words(text) == LiveVoiceWire.SIGN_OFF
        }
        if (!closed && text.isNotBlank()) caption.emit(text.trim(), false)
        later(GAP_MS) {
            if (closed || caption.text != text || caption.final) return@later
            caption.finish()
            // Whether Live gave any owner words at all, e.g. after the planner's question. Offsets only.
            if (event.owner) note("owner caption ${caption.start}-${caption.end} overlap=${caption.overlap} control=${caption.control}")
            // Live has no final input event. Wait out the full caption gap even if a
            // delegation raced ahead. This consumes the caption once, with or without it.
            if (event.owner && owner === caption && continuing(caption)) {
                val handoff = pending?.takeIf { it.offset >= caption.start }
                pending = null
                consumedThrough = maxOf(consumedThrough, caption.end)
                owner = null
                quickCaption = null
                resume(handoff?.id, caption.start, caption.end)
                return@later
            }
            // Live can return just the tail of its sign-off. Never infer consent from that
            // fragment, a quoted phrase, or the last part of a longer request.
            if (!event.owner) return@later
            val bare = !caption.overlap && owner === caption && pending == null && !caption.continuation &&
                (idle() || !echoes(caption)) && (FAREWELL.matches(text.trim()) || OwnName.bare(text).any { FAREWELL.matches(it.rest.trim()) })
            val refusal = if (bare) null else notClosing(caption) ?: "question".takeIf { asked(caption) }
            if (refusal == null) farewell(caption.end)
            else if (Goodbye.mentioned(text)) refused(refusal, caption.end)
        }
    }

    /** Why the owner's turn is not a goodbye that may end the call, or null when it is one. */
    private fun notClosing(caption: Caption): String? = when {
        ownVoice(caption) -> "own_voice"
        owner !== caption || pending != null -> "hand_off"
        !closes(caption) -> "not_only_a_goodbye"
        else -> null
    }

    /** Behind a stop that was taken it is the owner's in any case. */
    private fun ownVoice(caption: Caption) = !caption.control &&
        ((caption.overlap || overlapsPlayback(caption.start, caption.end)) && goodbyeAloud() || echoes(caption))

    // The assistant can read out a message that ends in thanks and a goodbye.
    private fun echoes(caption: Caption): Boolean {
        val words = Route.words(caption.text)
        return listOfNotNull(caption.after, reply).any { " ${Route.words(it.text)} ".contains(" $words ") }
    }

    // After a question the same words can be its answer. Live's own sign-off, even clipped, settles that.
    private fun asked(caption: Caption) = caption.after?.text?.trim()?.endsWith("?") == true &&
        reply?.let { it !== caption.after && LiveVoiceWire.isSignOff(it.text) && answers(it.start, caption) } != true

    private fun answers(replyStart: Int, caption: Caption) = replyStart > caption.start &&
        replyStart - caption.end in -REPLY_OVERLAP_MS..MAX_AGE_MS

    /** The owner's latest words have settled as a goodbye, and the reply that began at [replyStart] answers them. */
    fun goodbyeBefore(replyStart: Int) = owner?.let {
        it.final && answers(replyStart, it) && notClosing(it) == null
    } == true

    fun created(event: LiveVoiceWire.Delegate, taskActive: Boolean = false, answering: Boolean = false) {
        note("delegation offset=${event.offset} consumed=$consumedThrough pending=${pending?.offset} " +
            "owner=${owner?.let { "${it.start}-${it.end} control=${it.control}" }}")
        if (!seen.add(event.id) || event.offset <= consumedThrough) return note("delegation dropped: seen or already consumed")
        if (event.offset <= (pending?.offset ?: -1)) return note("delegation dropped: older than pending")
        owner?.let { timing("Live hand-off ${now() - it.end} ms after the last word (offset ${event.offset}, words end ${it.end})") }
        quickCaption?.let { c ->
            // The same words, nothing added: this hand-off is the Shortcut already running.
            if (owner === c && c.sameShortcut() && event.offset >= c.start && event.offset - c.end <= MAX_AGE_MS) {
                quickCaption = null
                consumedThrough = maxOf(c.end, event.offset)
                lastMatched = consumedThrough
                owner = null
                c.finish()
                earlier.clear()
                note("delegation is the Shortcut already running")
                adopt(event.id)
                allowLateBrake(c.text.trim(), c.firedTurn)
                return
            }
        }
        pending = event
        if (owner != null) settle(event)
        // A transcript can arrive after delegation. Never substitute the assistant's words or a previous task.
        later(GAP_MS) {
            if (pending === event) {
                if (owner?.let(::continuing) == true) return@later
                // Live sometimes delegates again during or just after a task. Give a late
                // transcript the normal grace period, then close only this empty hand-off.
                // Never advance the speech watermark past words we haven't received.
                // Use the state when this hand-off arrived. The task can finish inside
                // the grace period. An onset alone during a task is also common with
                // playback. Any new caption, including a late correction, wins above.
                // Without a sound of a voice since the last request there is nothing to repeat, however long ago that was.
                val silent = onset <= (lastMatched ?: -1) || onset > event.offset
                if (owner == null && earlier.isEmpty() && (taskActive || silent)) {
                    pending = null
                    note("duplicate delegation without new words")
                    duplicate(event.id)
                    return@later
                }
                note("delegation unmatched after 1.2 s: asking to repeat")
                pending = null
                // Retire only the fragment we just asked the owner to repeat. A newer
                // caption may already be waiting for a different hand-off.
                val missed = owner
                if (missed == null || missed.end <= event.offset) {
                    owner = null
                    earlier.clear()
                    quickCaption = null
                    missed?.finish()
                }
                // While the planner's question is open, never retire words not yet received: a caption that comes
                // late can still answer it through the next hand-off.
                consumedThrough = if (answering) maxOf(consumedThrough, lastInputEnd) else event.offset
                brakeTurn = null
                clarify(event.id)
            }
        }
    }

    private fun settle(event: LiveVoiceWire.Delegate) {
        val caption = owner ?: return
        if (caption.start <= event.offset && event.offset - caption.end in -GAP_MS..MAX_AGE_MS &&
            caption.text.isNotBlank()) matching()
        if (continuing(caption)) return
        val captured = caption.text
        // If Live delegated in the middle of a media phrase, keep listening through its
        // usual late-caption window instead of sending a fragment to the planner.
        if (Reflexes.incompletePlayback(captured)) return
        // Words that are already a whole Shortcut need no wait for more.
        // An exact last fragment ("swipe left") may be part of a longer request ("could you ...").
        later(if (!activeTask() && earlier.isEmpty() && caption.end <= event.offset && Reflexes.quick(captured.trim())) 0 else 250) {
            if (pending !== event || owner !== caption || caption.text != captured) return@later
            if (caption.start > event.offset || event.offset - caption.end > MAX_AGE_MS ||
                caption.end - event.offset > GAP_MS || captured.isBlank())
                return@later note("caption ${caption.start}-${caption.end} does not fit offset ${event.offset}")
            pending = null
            owner = null
            consumedThrough = maxOf(caption.end, event.offset)
            lastMatched = consumedThrough
            caption.finish()
            take(caption)
            val whole = (earlier + captured.trim()).joinToString(" ").trim()
            // "Swipe left" can acquire "wards" or "once" after firing. Only adopt a settled,
            // equivalent whole command from that caption. Targets and corrections still go to Live.
            val prior = quickCaption
            quickCaption = null
            // Behind a pause the words after a Shortcut that ran are a request of their own. That it ran, and what came of it, stands in the conversation.
            val ran = prior?.takeIf { it !== caption && earlier.firstOrNull() == it.text.trim() }?.fired?.trim()
            val asked = if (ran == null) whole else behind(whole, ran).ifEmpty { whole }
            val fired = prior?.takeIf { it === caption || earlier.firstOrNull() == it.text.trim() }
                ?.takeIf { event.offset >= it.start && event.offset - it.end <= MAX_AGE_MS }?.fired?.trim()
            earlier.clear()
            // Neither is handed to the phone as a request, but a goodbye in it ends the call.
            if (!closed && (caption.control || caption.overlap) && closes(caption) && !ownVoice(caption)) farewell(caption.end)
            if (caption.overlap) {
                if (!closed && !caption.control) duplicate(event.id)
                return@later
            }
            if (whole.length > MAX_REQUEST) {
                // A suffix alone can have the opposite meaning from the request.
                if (!closed && !caption.control) clarify(event.id)
                return@later
            }
            if (!closed && fired != null && whole.startsWith(fired) &&
                (ShortcutIntent.classify(whole)?.let { it == ShortcutIntent.classify(fired) } == true ||
                    Reflexes.settledMediaPause(whole)?.let { it == Reflexes.mediaPause(fired) } == true)) {
                adopt(event.id)
                allowLateBrake(whole, prior?.firedTurn)
                return@later
            }
            // Only a goodbye behind a Shortcut that already runs or ran: it is not run again.
            val bye = fired?.takeIf { !closed && !caption.control && whole.startsWith(it) }?.let { behind(whole, it) }
            if (bye != null && Goodbye.closes(bye)) {
                adopt(event.id)
                handoff(event.id, bye, bye, caption.end)
                return@later
            }
            // Live's hand-off carries no request of its own, so "and again" or "no, I meant Notes"
            // reached the phone alone. Give the phone the previous request too; it decides what the words mean.
            // One line: the phone refuses a request with a line break ("Give one short request"), as every Live follow-up was.
            // Only a follow-up gets it ("and again", "no, I meant Notes"). A whole command such as "scroll down" stays
            // plain, so the phone can run it at once without the planner.
            val follows = followUp.containsMatchIn(Route.words(asked))
            // The running agent already owns the earlier request. Pass only the newly heard words.
            val told = lastRequest?.takeIf { follows && !activeTask() }
                ?.let { "$asked${LocalMoves.EARLIER}$it)" } ?: asked
            if (caption.control) note("caption is a control word, no task")
            if (!closed && !caption.control) {
                timing("start path=live ${now() - caption.end} ms after the last word")
                val turn = handoff(event.id, told, asked, caption.end)
                allowLateBrake(asked, turn)
                // "And again" then "one more time": keep pointing at the request that said what to do.
                // A fresh "Open Store" supersedes even a much longer older instruction.
                if (!follows || lastRequest == null || asked.split(' ').size > 3) lastRequest = asked
            }
        }
    }

    /** Only Live starts a Shortcut. If the evidence changes while waiting, keep Live's original deadline. */
    private fun waitForQuiet(caption: Caption, text: String, spoken: Boolean) {
        val start = clockMs()
        fun waited() = clockMs() - start
        fun current() = !closed && !activeTask() && owner === caption && caption.text == text && caption.fired == null && pending == null
        fun check() = when {
            !spoken || caption.continuation || caption.lead.isNotEmpty() -> Check(Why.CONTINUATION)
            !idle() -> Check(Why.BUSY)
            speaking() -> Check(Why.ECHO)
            onset > caption.end -> Check(Why.SOUND)
            else -> shortcutSilence()?.check(Route.words(text), caption.spokenFrom, caption.end) ?: Check(Why.OFF)
        }
        val first = check()
        later((QUICK_MS - first.quiet).coerceAtLeast(0)) {
            if (!current()) return@later
            if (first.quiet == 0L) return@later fire(caption, waited(), first.why)
            val last = check()
            if (last.quiet >= QUICK_MS) return@later fire(caption, waited(), Why.AGREED)
            val why = if (last.why == Why.AGREED) Why.CHANGED else last.why
            later((QUICK_MS - waited()).coerceAtLeast(0)) {
                if (current()) fire(caption, waited(), why)
            }
        }
    }

    private fun fire(caption: Caption, waited: Long, why: Why) {
        val words = caption.text.trim()
        caption.fired = caption.text
        quickCaption = caption
        timing("start path=quick ${now() - caption.end} ms after the last word wait_ms=$waited why=$why")
        quick(words)
        caption.firedTurn = phoneTurn()
        // A fired shortcut is already a complete instruction, however short.
        lastRequest = words
    }

    // The time from the owner's last word to each stage, on Live's audio clock.
    private fun timing(text: String) { runCatching { TimingLog.i("AirhandTiming", "Live: $text") } }

    // Live said "On it." and no task started. Say why in the log.
    private fun note(text: String) { runCatching { TimingLog.i("AirhandVoice", "Live turns: $text") } }

    fun close() {
        closed = true
        discardMuted()
        pending = null
        quickCaption = null
        earlier.clear()
        owner?.finish()
        model?.finish()
        owner = null
        model = null
        reply = null
    }

    companion object {
        private const val MAX_REQUEST = ChatScreen.MOST
        const val GAP_MS = 1_200L
        fun brake(text: String) = SpokenStop.alone(text)
        private fun behind(text: String, fired: String) = text.drop(fired.length).trimStart(' ', '.', ',', '!')
        /** A stop stays a single stop when the name that follows it arrives in pieces. */
        private fun naming(text: String, whole: Boolean = true): Boolean {
            val words = Route.words(text).split(' ')
            val stop = words.indexOfLast { it in BRAKE }
            return stop >= 0 && stop < words.lastIndex && (!whole || brake(words.take(stop + 1).joinToString(" "))) &&
                OwnName.begins(words.drop(stop + 1).joinToString(" "))
        }
        private val BRAKE = setOf("stop", "cancel")
        private val QUOTE_START = Regex("""["`\p{Pi}]|(?:^|[^\p{L}\p{N}])['’]""")
        private val FAREWELL = Regex(
            """(?:(?:ok(?:ay)?|all right|alright|thanks|thank you)[,.! ]+)?(?:please +)?(?:good ?bye|bye(?: for now)?|hang up)(?:,? +please)?[.! ]*""",
            RegexOption.IGNORE_CASE
        )
        private val followUp = Regex("""(?:^|\b)(?:again|one more|once more|another|same|instead|meant|that one|the other|keep going|more)\b|^(?:no|nope|actually|and|also|not|then|don t|dont|do not|but|just)\b""")
        private const val MAX_AGE_MS = 5_000
        /** Older words than these belong to nothing any more. */
        private const val WAITING_MS = 60_000
        /** So soon behind the voice its own sound still comes in. */
        private const val ECHO_MS = 500
        /** Live can begin its sign-off over the end of the owner's goodbye. */
        private const val REPLY_OVERLAP_MS = 600
        /** How long a Shortcut's words must hold still before it runs. */
        private const val QUICK_MS = 300L
    }
}
