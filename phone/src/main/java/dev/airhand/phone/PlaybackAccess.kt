package dev.airhand.phone

import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.service.notification.NotificationListenerService

/** Android authorizes active-session lookup through this component. All notification
 * categories are disabled in the manifest. No notification callbacks or content reads. */
class PlaybackAccess : NotificationListenerService() {
    companion object {
        private fun component(context: Context) = ComponentName(context, PlaybackAccess::class.java)

        internal fun enabled(context: Context) = runCatching {
            context.getSystemService(NotificationManager::class.java).isNotificationListenerAccessGranted(component(context))
        }.getOrDefault(false)

        internal fun sessions(context: Context, app: String): List<ForegroundPlayer.Session> {
            val manager = context.getSystemService(MediaSessionManager::class.java)
            return manager.getActiveSessions(component(context)).filter { it.packageName == app }.map(::Player)
        }
    }

    private class Player(val controller: MediaController) : ForegroundPlayer.Session {
        override val app get() = controller.packageName
        override val token get() = controller.sessionToken
        override fun state(): ForegroundPlayer.State? {
            if (controller.playbackInfo?.playbackType != MediaController.PlaybackInfo.PLAYBACK_TYPE_LOCAL) return null
            val status = controller.playbackState ?: return null
            val paused = when (status.state) {
                PlaybackState.STATE_PLAYING -> false
                PlaybackState.STATE_PAUSED -> true
                else -> return null
            }
            val action = if (paused) PlaybackState.ACTION_PLAY else PlaybackState.ACTION_PAUSE
            return ForegroundPlayer.State(paused, status.actions and action != 0L)
        }

        override fun send(pause: Boolean) {
            if (pause) controller.transportControls.pause() else controller.transportControls.play()
        }
    }
}
