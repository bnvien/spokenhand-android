package dev.airhand.phone

import dev.airhand.screenAvailable

/**
 * The one planner, for OpenAI's and Anthropic's models, for spoken and typed requests. A voice session gets its [PlannerLine] when it opens and
 * sends the screen ahead of the request. A typed request gets one when it is made; an unused line closes by itself.
 */
internal object FasterPlanner {
    @Volatile private var line: PlannerLine? = null
    @Volatile private var planner: String? = null
    /** The skills a voice session has ahead, from its beginning to its end. */
    @Volatile private var session: SkillSet? = null

    /** Instrumented lab only: prepared answers in place of the provider's connection, or something around it. */
    @Volatile internal var testLink: ((() -> ModelLink) -> ModelLink)? = null
        get() = if (BuildConfig.DEBUG) field else null

    val on get() = line != null
    /** For tests: what the open line has ahead. */
    internal val holds get() = line?.holds
    val connected get() = line?.isOpen == true
    fun serves(brain: String) = LineProfile.find(brain) != null

    /** A voice session opened: get its line ready. */
    @Synchronized fun opened(phone: PhoneApp, brain: String) {
        ended()
        session = Skills.now()
        if (!serves(brain)) return
        line(phone, brain)
        ahead(phone) { line, permit -> line.open(permit) }
    }

    /** The planner for one request, or for several after each other. */
    fun brain(phone: PhoneApp, brain: String): Brain = line(phone, brain).Request()

    @Synchronized private fun line(phone: PhoneApp, brain: String): PlannerLine {
        line?.let {
            speed(it, brain)
            if (planner == brain && fits(it, brain)) return it
        }
        // Another model is another line, in the same session.
        close()
        val profile = checkNotNull(LineProfile.find(brain)) { "Not a planner" }
        planner = brain
        return make(phone, profile, phone::reachable) { session ?: Skills.now() }.also { line = it }
    }

    private fun make(phone: PhoneApp, profile: LineProfile, reach: () -> Boolean, sets: () -> SkillSet = Skills::now) =
        ChatGpt.running(profile).let { own ->
            fun line(one: LineProfile, search: PlannerLine?) = PlannerLine(one, sets = sets, search = search) { connect(phone, one, reach) }
            line(own, own.searching()?.let { line(it, null) })
        }

    /** This planner has a second connection for the web, as it is set up now. */
    fun splits(brain: String?) = LineProfile.find(brain)?.let(ChatGpt::running)?.searching() != null

    /** [line] runs on what the owner has chosen for this planner: the key or the subscription. */
    fun fits(line: PlannerLine, brain: String) = line.provider === LineProfile.find(brain)?.let(ChatGpt::running)?.provider

    private fun connect(phone: PhoneApp, profile: LineProfile, reach: () -> Boolean): ModelLink {
        fun permit() = AccessWindow.agent(android.os.SystemClock::elapsedRealtime, reach)
        fun real() = when (profile.provider.slot) {
            KeySlot.OPENAI -> PlannerSocket(phone.vault, permit())
            KeySlot.ANTHROPIC -> ClaudeLink({ window -> stored(phone, window) }, ::permit)
            KeySlot.CHATGPT -> PlannerSocket(phone.vault, permit(), plan = phone.subscription.plan)
            KeySlot.GOOGLE -> error("No planner of Google")
        }
        return testLink?.invoke(::real) ?: real()
    }

    /** A connection for one question that is none of the planner's. The regular lines never see it. */
    fun link(phone: PhoneApp, profile: LineProfile): ModelLink = connect(phone, profile, phone::screenOn)

    /** A line of its own for the chat, so that a typed message and a call never wait for each other. Its owner closes it. */
    fun apart(phone: PhoneApp, brain: String, reach: () -> Boolean): PlannerLine =
        make(phone, checkNotNull(LineProfile.find(brain)) { "Not a planner" }, reach)

    private fun stored(phone: PhoneApp, permit: AccessWindow): String? {
        val key = DeviceKey(phone, KeySlot.ANTHROPIC)
        var value: String? = null
        if (key.configured) key.authorize(permit) { value = String(it, Charsets.US_ASCII) }
        return value
    }

    /** The speed can change while a session is open, on the same line. */
    private fun speed(line: PlannerLine, brain: String?) {
        val next = LineProfile.find(brain) ?: return
        if (next.id == planner || !Engines.sameModel(planner ?: return, next.id)) return
        line.speed(ChatGpt.running(next))
        planner = next.id
    }

    /** The owner started to speak with [view] in front. */
    fun show(phone: PhoneApp, view: ScreenView) {
        line?.let { speed(it, phone.liveChoice()?.brain) }
        ahead(phone) { line, permit -> line.show(view, permit) }
    }

    private fun ahead(phone: PhoneApp, work: (PlannerLine, AccessWindow) -> Unit) {
        val line = line ?: return
        if (!phone.shareScreen) return
        val permit = AccessWindow.agent(android.os.SystemClock::elapsedRealtime) {
            phone.shareScreen && this.line === line && phone.screenAvailable()
        }
        background { try { work(line, permit) } finally { permit.close() } }
    }

    /** A request ended. The next one starts from the rules again. */
    fun finished() { line?.let { background(it::finished) } }

    /** A key was removed or replaced in Setup, which waits for no answer. */
    fun keyChanged(slot: KeySlot) { line?.let { background { it.keyChanged(slot) } } }

    @Synchronized fun ended() {
        close()
        session = null
    }

    private fun close() {
        line?.close()
        line = null
        planner = null
    }

    private fun background(work: () -> Unit) { kotlin.concurrent.thread(isDaemon = true, name = "airhand-line") { work() } }
}
