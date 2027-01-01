package dev.airhand.phone

/**
 * Whether an open call can use the phone's screen. Off: the screen is dark, or the phone is locked, also with a lit
 * screen. [changed] hears every change once. A sleep counts even when the screen is back at once, so nothing decided before
 * it is used after it.
 *
 * Not every device says that it was unlocked (the foldable lab doesn't), and a folded phone can lock without going dark.
 * So [check] looks at the state itself, at every sign the service gets, and once a second while the screen is lit but locked.
 */
internal class CallScreen(private val available: () -> Boolean, private val lit: () -> Boolean,
                          private val later: (Long, () -> Unit) -> Unit, private val changed: (Boolean) -> Unit) : AutoCloseable {
    @Volatile var on = true
        private set
    private var looking = false
    private var closed = false

    /** The screen went dark. */
    fun dark() {
        if (closed) return
        set(false)
        look()
    }

    fun check() {
        if (closed) return
        set(available())
        if (!on) look()
    }

    private fun set(now: Boolean) {
        if (now == on) return
        on = now
        changed(now)
    }

    private fun look() {
        // A dark screen says itself when it is lit again.
        if (looking || !lit()) return
        looking = true
        later(AGAIN_MS) {
            looking = false
            if (!on) check()
        }
    }

    override fun close() { closed = true }

    companion object {
        const val AGAIN_MS = 1_000L

        /** Said once, when a task was using the screen. */
        const val STOPPED = "I stopped because the screen went off."
        /** The same with an announced action that had not gone out. */
        const val HELD = "I stopped because the screen went off. The final step was not taken."
        /** The phone's own last word when a planner keeps asking for what cannot be done. */
        const val REFUSED = "I can’t do that while the screen is off or locked. Ask me again after unlocking."

        /** All a planner learns of a phone that is dark or locked. It stands where the screen would. */
        val NOTE by lazy { Instructions.text("screen-off") }
        /** The answer to a step that was planned without the screen. */
        const val NOT_DONE = "Not done: this was planned while the phone's screen was off or locked. Read screen for how it is now."

        /** The answer to a step of a task that had used the screen when it went away, and went on only for its lookup. */
        const val PARKED = "Not done: the screen went off in the middle of this task, so the phone does nothing more for it by itself. " +
            "Finish with what you found, and say that the owner can ask again for the rest."

        fun view(id: Long = 0) = ScreenView("", "", listOf(ScreenItem(1, "text", NOTE)), id = id, imageBlock = PictureBlock.PRIVATE, dark = true)

        /** The only steps that need nothing of the phone. A lookup with a picture is refused where the picture is taken. */
        fun allows(act: Act) = act is Act.Finish && act.photo.isEmpty() || act is Act.Ask && act.relation == null || act is Act.GiveUp || act is Act.Lookup ||
            act is Act.PutInChat || act is Act.ShowPictures

        // For the voice model.
        val VOICE_OFF by lazy { Instructions.text("voice-screen-off") }
        const val VOICE_ON = "The phone is unlocked and its screen can be used again. Delegate everything as before. Don't announce this change."
    }
}

/**
 * After a spoken "forget" the conversation still holds what was deleted, so a new one takes its place. The voice says the result
 * first, and a request that began meanwhile, or what the owner is saying, is finished. In a call that means a new call, which needs the unlocked screen: on a
 * dark or locked phone it waits for that, or for the end of the call.
 */
internal class Afresh(private val uptime: () -> Long, private val later: (Long, () -> Unit) -> Unit, private val current: () -> Boolean,
                      private val inCall: () -> Boolean, private val busy: () -> Boolean, private val usable: () -> Boolean,
                      private val reset: () -> Unit) {
    private var since = uptime()
    private var spoke = false

    fun look() {
        if (!current()) return
        val now = uptime()
        if (busy()) spoke = true
        if (busy() || !usable()) since = now
        if (inCall() && (now - since < (if (spoke) 1_000 else 4_000) || !usable())) return later(200, ::look)
        reset()
    }
}

/**
 * The hands of a request made in a call. While [lit] is false they see only [CallScreen.view] and refuse every act for certain,
 * whoever asks. A step planned without the screen is refused also once the screen is back: it is planned again from a fresh look.
 */
internal class CallHands(private val real: Hands, private val lit: () -> Boolean) : Hands by real {
    private var views = 0L
    private fun dark() = CallScreen.view(--views)
    private fun <T> seen(look: () -> T): T? = if (lit()) look() else null
    private fun done(view: ScreenView, act: () -> Done): Done = when {
        !lit() -> Done.Refused(CallScreen.REFUSED, untouched = true)
        view.dark -> Done.Refused(CallScreen.NOT_DONE, untouched = true)
        else -> act()
    }

    override fun observe() = if (lit()) real.observe() ?: if (lit()) null else dark() else dark()
    override fun observe(begins: (ReadPage) -> Boolean) = if (lit()) real.observe { lit() && begins(it) } ?: if (lit()) null else dark() else dark()
    override fun move(move: ReadPage.Move, page: ReadPage) = if (lit()) real.move(move, page) else Moved.NOT
    override fun quickLook() = if (lit()) real.quickLook() ?: if (lit()) null else dark() else dark()
    override fun opened(name: String) = seen { real.opened(name) }
    override fun atHome() = seen { real.atHome() }
    override fun current(view: ScreenView) = lit() && !view.dark && real.current(view)
    override fun awaitRest(after: ScreenView) = seen { real.awaitRest(after) }
    override fun closerLook(view: ScreenView, area: Act.LookCloser) = seen { real.closerLook(view, area) }
    override fun readText(act: Act.ReadText, view: ScreenView) = seen { real.readText(act, view) }
    override fun researchScreen(view: ScreenView) = seen { real.researchScreen(view) }
    override fun contactName(number: String) = seen { real.contactName(number) }
    override fun notices() = seen { real.notices() }
    override val setsBrightness get() = lit() && real.setsBrightness
    override val availableNow get() = if (lit()) real.availableNow else ""
    override fun requestRefusal(request: Act.Request) = if (lit()) real.requestRefusal(request) else CallScreen.REFUSED
    override fun openPersonalChat(contact: SavedContact, current: () -> Boolean) = seen { real.openPersonalChat(contact, current) }

    override fun perform(act: Act, view: ScreenView) = done(view) { real.perform(act, view) }
    override fun perform(act: Act, view: ScreenView, more: Boolean) = done(view) { real.perform(act, view, more) }
    override fun performOpenOnly(act: Act.OpenApp, view: ScreenView) = done(view) { real.performOpenOnly(act, view) }
    override fun performPersonalType(act: Act.Type, view: ScreenView, current: (ScreenView) -> Boolean) =
        done(view) { real.performPersonalType(act, view, current) }
    override fun performRoutine(act: Act, view: ScreenView) = done(view) { real.performRoutine(act, view) }
    override fun performFinal(act: Act, view: ScreenView, announcement: AnnouncedAction?, current: () -> Boolean) =
        done(view) { real.performFinal(act, view, announcement) { lit() && current() } }
}
