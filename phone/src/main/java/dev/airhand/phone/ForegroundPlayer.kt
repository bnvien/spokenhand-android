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
        val done = VoiceOutcome.DONE + if (pause) "Paused." else "Playing."
        val unknown = "I couldn’t confirm the playback change."
        var sent = false
        fun player() = sessions().singleOrNull { it.app == before.app }
        try {
            if (!active() || !Playback.hidden(before)) return null
            val token = player()?.token ?: return null
            val fresh = look() ?: return null
            if (!Playback.hidden(fresh) || !PreciseScroll.samePage(before, fresh)) return null
            val target = player()?.takeIf { it.token == token } ?: return null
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
            if (!accepted) return if (sent) unknown else null
            if (!sent) return done
            // Some apps remove paused sessions from the active list immediately.
            // Check only the controller we used, never another media key recipient.
            repeat(6) {
                if (!active()) return unknown
                if (target.state()?.paused == pause) return done
                if (it < 5) wait(80)
            }
        } catch (_: RuntimeException) {
            // Access may be revoked or the player may exit between any two calls.
            if (!sent) return null
        }
        return unknown
    }
}
