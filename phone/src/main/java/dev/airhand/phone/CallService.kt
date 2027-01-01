package dev.airhand.phone

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder

/**
 * Runs exactly as long as a voice call is open, and does nothing itself. With only its accessibility service Airhand
 * counts as a background app while the phone sleeps: measured on the Android 17 lab on December 23, 2026, Android then
 * ignores the call's wake lock in deep sleep, so the call would stand still. A foreground service keeps the wake lock and the
 * network, and its microphone type is Android's own rule for recording without a visible window. (On the lab the
 * microphone was not silenced without it either.) It starts while the call opens on the unlocked screen.
 *
 * Android demands a notification for it. No button on the lock screen, a spoken goodbye ends a
 * locked call. So it is one plain line, and Airhand does not ask to be allowed to show it: without that permission
 * Android lists the call only among its active apps.
 */
class CallService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, id: Int): Int {
        // The call can be over by now.
        if (!(application as PhoneApp).call.open) stopSelf() else runCatching {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL, "Call", NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) })
            startForeground(ID, Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.notice).setContentTitle("$APP_NAME call")
                .setOngoing(true).setLocalOnly(true).setVisibility(Notification.VISIBILITY_SECRET).build(),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        }.onFailure {
            // Such as no microphone permission. The call says that itself.
            TimingLog.w("AirhandVoice", "Call service refused ${it.javaClass.simpleName}")
            stopSelf()
        }
        // A call never comes back by itself.
        return START_NOT_STICKY
    }

    companion object {
        private const val CHANNEL = "call"
        private const val ID = 1

        /** While the screen is on and unlocked, from the tap that opens the call. An ordinary start: startForegroundService ends the
         * app when the service is refused, or stopped before it has shown its line. */
        fun start(context: Context) { context.startService(Intent(context, CallService::class.java)) }
        fun stop(context: Context) { context.stopService(Intent(context, CallService::class.java)) }
    }
}
