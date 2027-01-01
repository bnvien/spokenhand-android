package dev.airhand.phone

/** What belongs to one request of a call: the saved people it uses, its words so far and its one final action at a time. */
internal class LiveApproval {
    @Volatile var personal: MemoryTurn.Use? = null

    @Volatile var controls = SessionActions.ControlReview()
        private set

    @Volatile var voiceExchange: ReviewExchange? = null

    /** What goes along with the words that are being handed over. Whoever takes those words takes it too. */
    @Volatile var before = emptyList<SaidBefore>()
    @Synchronized fun take() = before.also { before = emptyList() }

    @Synchronized fun input(words: String, typed: Boolean, followUp: Boolean) {
        if (!followUp) clear()
    }

    @Synchronized fun clear() {
        voiceExchange = null
        before = emptyList()
        personal = null
        controls = SessionActions.ControlReview()
    }
}

/** All calls are on the main thread. The service owns observations, execution and the overlay. */
internal interface SessionHost {
    /** The owner began to speak, with no request running. Does nothing unless the faster planner is on. */
    fun spoken() = Unit
    /** For what is done while the owner is still speaking. Null: nothing is. */
    val early: HeadStart.Stage? get() = null
    fun show(event: LiveEvent)
    fun begin(words: String): Boolean
    fun beginSpoken(retry: SpokenResume.Retry): Boolean = false
    fun liveFollowUp(words: String): Boolean = false
    fun answer(words: String): Boolean
    val pendingAnswer: Boolean get() = false
    /** Whether the waiting run can take [words]. Otherwise they start a new request. */
    fun canAnswer(words: String): Boolean = true
    /** Read the screen now and keep the reading for a request that may follow. Nothing leaves the phone. */
    fun ready() = Unit
    val approval: LiveApproval
    /** The owner is speaking or has the screen: the task stands still for them. */
    val waitingForOwner: Boolean get() = false
    fun stopTask()
    fun advance(turn: Long, run: String) = Unit
    fun execute(turn: Long, decision: Decision, ownerWords: List<String>, callback: (Done) -> Unit)
    fun look(callback: (ScreenView?) -> Unit)
    /** Null: this app has no player of its own that could take it, and nothing was sent. */
    fun hiddenPlayback(turn: Long, pause: Boolean, callback: (String?) -> Unit) = callback(null)
    fun ended()
}
