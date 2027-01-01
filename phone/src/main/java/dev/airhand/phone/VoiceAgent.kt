package dev.airhand.phone

/**
 * A live speech-to-speech model that talks with the owner and hands phone work to Airhand's agent
 * (a natural conversation comes first; Android speech is only a fallback).
 * Each model is one class behind this interface, so that another one can take its place.
 */
internal interface VoiceAgent : AutoCloseable {
    /** One of [VoiceAgents.ids]. */
    val id: String
    /** Connect, open the microphone and start talking. Events go to [host] on the main thread. */
    fun start(host: VoiceAgentHost)
    /** A picture search, separate from ordinary on-screen progress. */
    fun sourceChange(note: String) = Unit
    /** The running task's newest step, already cleared for speech ([SpokenStep]). The agent decides whether to say it. */
    fun step(step: TaskStep) = Unit
    /** What the phone shows and the planner does and found ([PhoneNow]), so that the model knows it. Silent. */
    fun known(facts: PhoneNow.Facts) = Unit
    /** Whether the phone's screen can be used, so the model announces nothing the phone can't do now. Silent. */
    fun screen(on: Boolean) = Unit
    val unsettledInput: Boolean get() = false
    /** The owner said something before the words of this moment that nobody has acted on or answered. */
    val wordsOpen: Boolean get() = false
    /** The owner typed something, so what they had said before is over. */
    fun typed() = Unit
    /** The owner is speaking or was a moment ago, or their goodbye has not ended the call yet. */
    val ownersTurn: Boolean get() = unsettledInput
    /** A typed replacement or Stop can arrive without a voice transcript. */
    fun cancelOutcomeRetry() = Unit
    /** The owner tapped stop: end the session, stop playback and close the microphone. */
    override fun close()
    /** True when this model can speak the pre-action warning in the owner's selected voice. */
    val speaksWarnings: Boolean get() = false
    /** Ask the model to say the exact warning [words] now. Never waits for speech. Proof that it
     *  played comes only from [ModelWarning]; false when the model cannot be asked. */
    fun requestWarning(words: String): Boolean = false
    /** Android verified a Stop before dispatch. Pass the fact on without blocking cancellation. */
    fun confirmStopped(kind: AgentGate.Kind) = Unit
}

/** A pre-action warning in the voice model's own voice, checked on the phone. */
internal interface ModelVoiceWarning {
    /** This phone's recogniser can tie the model's warning to playback. */
    val verifiable: Boolean
    fun speak(words: String, ticket: ReadbackWindow.Ticket, valid: () -> Boolean): Boolean
}

/** What a [VoiceAgent] can ask of Airhand. Implemented by the live session; faked in unit tests. */
internal interface VoiceAgentHost {
    /** Evidence from the phone's recognizer while it listens alongside Live. */
    val shortcutSilence: ShortcutSilence? get() = null
    /** The owner began to speak. With the faster planner on, the screen may go ahead of the words. */
    fun spoken() = Unit
    /** Only the current local final announcement. Also checked on capture and receive threads. */
    val readback: ReadbackWindow? get() = null
    /**
     * Run one phone task with Airhand's existing agent (planner plus PhoneHands) and call [done] once with a
     * short plain outcome the model can speak, such as "Sent See you soon to Sam." [progress] carries short
     * notes while it works. Only one task runs at a time. A revision can keep it active.
     */
    fun phoneTask(request: String, progress: (String) -> Unit, done: (outcome: VoiceOutcome) -> Unit)
    /** What goes along with the words that are handed over next. */
    fun saidBefore(words: List<SaidBefore>) = Unit
    fun ownerTask(request: String, input: String, progress: (String) -> Unit, done: (VoiceOutcome) -> Unit) =
        phoneTask(request, progress, done)
    fun continueSpoken(start: Long, end: Long, done: (VoiceOutcome) -> Unit) = Unit
    fun overlapping(words: String, final: Boolean) = heard(words, final)
    /** Accept new words into the running task and give its result to the latest delegation. */
    fun revisePhoneTask(words: String, done: (VoiceOutcome) -> Unit): Boolean = false
    /** The task's question still owns the next reply after its spoken update. */
    val pendingAnswer: Boolean get() = false
    /** Hosts that can replace work independently of the agent expose the current turn, or null once done. */
    val activePhoneTurn: Long? get() = 0L
    fun cancelPhoneTask()
    /** The owner said stop or ended the call by voice, whether or not a task runs. What was begun while they spoke is over ([HeadStart.stop]). */
    fun ownerStopped() = Unit
    /** A voice brake still cancels all work. Only the interrupted announcement can report the outcome. */
    fun stopByVoice() = cancelPhoneTask()
    /** The owner's words, for the bubble under the icon and the session record. */
    fun heard(words: String, final: Boolean)
    /** The model's spoken words (its transcript), for the bubble and the session record. */
    /** Transport boundaries, independent of how many words happen to match. */
    fun beginReply() = Unit
    fun cutReply() = Unit
    fun said(words: String, final: Boolean)
    fun state(state: VoiceAgentState)
    /** The session cannot go on, such as no key or a dropped connection that did not come back. */
    fun failed(explanation: String)
    /** For the record of a call: seconds of audio in and out, and tokens when the service reports them. */
    fun used(audioInSeconds: Double = 0.0, audioOutSeconds: Double = 0.0, inputTokens: Long = 0, outputTokens: Long = 0) = Unit
}

internal enum class VoiceAgentState { CONNECTING, LISTENING, TALKING, WORKING, ENDED }

/** The sound the phone's parts exchange: 16-bit mono PCM. */
internal object VoiceSound {
    const val RATE = 24_000
    /** Whether a piece of the model's sound can be heard. GPT Live goes on sending silence after its words. */
    fun audible(samples: ShortArray) = samples.any { it !in -200..200 }
}

/** Microphone in and speaker out, 16-bit mono PCM at [rateHz]. Android's version echo-cancels; tests use a fake. */
internal interface VoiceAudio : AutoCloseable {
    val rateHz: Int
    fun startMic(samples: (ShortArray) -> Unit)
    fun stopMic()
    fun play(samples: ShortArray)
    /** Drop queued playback at once, when the owner talks over the model. */
    fun flushPlayback()
}

/** The voice models. Each has its own class; Setup needs a choice again once there are two. */
internal object VoiceAgents {
    // The only voice model. Another one gets its own class and its line here.
    const val LIVE_2 = "gpt-live-1.2"
    val ids = listOf(LIVE_2)
    fun live(id: String) = id == LIVE_2
    const val DEFAULT_VOICE = "marin"

    // https://developers.openai.com/api/reference/resources/live/methods/create/
    private val liveVoices = listOf(
        "aabha", "alloy", "ash", "bailin", "ballad", "beacon", "bossa", "brise", "calandria", "cedar",
        "cinder", "compas", "coral", "delta", "destello", "echo", "flitz", "gleam", "halo", "harema",
        "hornero", "juni", "lino", "luciernaga", "marin", "meridian", "nader", "nira", "noeul", "nuri",
        "orkun", "pearl", "quartz", "ripple", "sage", "sandeul", "senda", "shida", "shimmer", "sillage",
        "stone", "tanyang", "tempo", "verse", "vesper", "willow", "yaz", "yomna"
    )

    fun voices(model: String) = if (live(model)) liveVoices else emptyList()

    /** The model an earlier version stored. One that is gone, or none at all, is the one there is. */
    fun stored(id: String?): String = id?.takeIf { it in ids } ?: LIVE_2
    /** The voice stored for [model], if it still has it. */
    fun storedVoice(model: String, voice: String?): String = voice?.takeIf { it in voices(model) } ?: DEFAULT_VOICE

    fun name(id: String) = when (id) { LIVE_2 -> "GPT Live 1.2"; else -> id }
    fun create(id: String, phone: PhoneApp, audio: VoiceAudio, camera: CallCamera? = null): VoiceAgent = when (id) {
        LIVE_2 -> LiveVoiceAgent(phone, audio, id, camera)
        else -> error("Unknown voice model $id")
    }
}
