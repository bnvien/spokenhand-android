package dev.airhand.phone

/** Only a single local player of the visible app. Never toggle, launch another
 * app, switch sessions mid-command or repeat an unconfirmed transport request. Null: nothing was sent, so others may try. */
internal object ForegroundPlayer {
    data class State(val paused: Boolean, val supportsChange: Boolean)
    interface Session {
        val app: String
        val token: Any
        fun state(): State?
        fun send(pause: Boolean)
    }

    fun run(before: ScreenView, pause: Boolean, look: () -> ScreenView?, sessions: () -> List<Session>,
            dispatch: (() -> Boolean) -> Boolean, active: () -> Boolean, wait: (Long) -> Unit): String? {
        fun player() = sessions().singleOrNull { it.app == before.app }
        val target = try {
            if (!active() || !Playback.hidden(before)) return null
            val token = player()?.token ?: return null
            val fresh = look() ?: return null
            if (!Playback.hidden(fresh) || !PreciseScroll.samePage(before, fresh)) return null
            player()?.takeIf { it.token == token } ?: return null
        } catch (_: RuntimeException) { return null }
        return when (tell(target, pause, already = true, dispatch, active, wait)) {
            true -> VoiceOutcome.DONE + if (pause) "Paused." else "Playing."
            false -> "I couldn’t confirm the playback change."
            null -> null
        }
    }

    /** The planner's pause or play for the only player of the [app] in front: what it did. Null: nothing was sent, and the media key goes out. */
    fun step(act: Act.Control, app: String, sessions: () -> List<Session>, dispatch: (() -> Boolean) -> Boolean, active: () -> Boolean, wait: (Long) -> Unit): String? {
        val pause = when (act.value) { "pause" -> true; "play" -> false; else -> return null }
        val target = runCatching { sessions().singleOrNull { it.app == app } }.getOrNull() ?: return null
        // If this player is paused already, what sounds is another one, and the key reaches that.
        return when (tell(target, pause, already = if (pause) null else true, dispatch, active, wait)) {
            true -> if (pause) PAUSED else PLAYING
            false -> UNSURE
            null -> null
        }
    }
    const val PAUSED = "The player in this app is paused now."
    const val PLAYING = "The player in this app is playing now."
    const val UNSURE = "Sent to the player in this app, but it has not confirmed it. Check the picture."

    /** Sends it once and waits until the session says so, which a web page's does late. True: it does. False: sent, but not confirmed.
     * Null: nothing was sent. [already]: the answer when it stood so before. */
    fun tell(target: Session, pause: Boolean, already: Boolean?, dispatch: (() -> Boolean) -> Boolean, active: () -> Boolean, wait: (Long) -> Unit): Boolean? {
        var sent = false
        try {
            val accepted = dispatch {
                val state = target.state()
                when {
                    !active() || state == null -> false
                    state.paused == pause -> true
                    !state.supportsChange -> false
                    else -> {
                        sent = true
                        target.send(pause)
                        true
                    }
                }
            }
            if (!accepted) return if (sent) false else null
            if (!sent) return already
            // Some apps remove paused sessions from the active list immediately.
            // Check only the controller we used, never another media key recipient.
            repeat(LOOKS) {
                if (!active()) return false
                if (target.state()?.paused == pause) return true
                if (it < LOOKS - 1) wait(80)
            }
        } catch (_: RuntimeException) {
            // Access may be revoked or the player may exit between any two calls.
            if (!sent) return null
        }
        return false
    }
    /** 1.5 seconds. */
    private const val LOOKS = 20
}
