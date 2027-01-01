package dev.airhand.phone

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.IBinder

/**
 * Runs exactly as long as a typed message is being answered, so that a researched answer arrives also when the app was left
 * or the screen went off. It starts while the chat is in front and does nothing itself.
 *
 * Its type is Android's "short service", which needs no further permission and may last three minutes. After that the answer
 * goes on without it, with the wake lock alone. Android shows the line of such a service only after ten seconds, so an
 * ordinary answer never shows one. It has a silent channel of its own.
 *
 * It also runs while the browser asks the owner for the ChatGPT sign-in. Without it Android freezes the app as soon as they fetch a code
 * from another app, and the browser's page then waits for nothing.
 */
class TypingService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, id: Int): Int {
        // The answer can be there by now.
        val phone = application as PhoneApp
        val signing = phone.subscription.asking && !phone.typing.open
        if (!phone.typing.open && !signing) stopSelf() else runCatching {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL, "Working on an answer", NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) })
            startForeground(ID, Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.notice).setContentTitle(if (signing) "Signing in to ChatGPT" else "Working on your answer")
                .apply { if (!signing) setContentIntent(ChatNotice.open(this@TypingService)) }.setOngoing(true).setLocalOnly(true).setVisibility(Notification.VISIBILITY_SECRET).build(),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE)
        }.onFailure {
            TimingLog.w("AirhandRun", "Typing service refused ${it.javaClass.simpleName}")
            stopSelf()
        }
        return START_NOT_STICKY
    }

    /** Three minutes are over. Android ends the app if the service stays. */
    override fun onTimeout(startId: Int) = stopSelf()

    companion object {
        private const val CHANNEL = "typing"
        private const val ID = 2
        fun start(context: Context) { context.startService(Intent(context, TypingService::class.java)) }
        fun stop(context: Context) { context.stopService(Intent(context, TypingService::class.java)) }
    }
}

/** "Your answer is ready", without a word of it, and only while the chat is not in front. */
internal object ChatNotice {
    private const val CHANNEL = "answers"
    private const val ID = 3

    /** Brings back the chat page that is open, with what is typed there. It goes by the icon's name: by its own, Android would close
     * a page that was opened from the home screen and start a new one. */
    fun page(context: Context): Intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        .setClassName(context, "dev.airhand.phone.SetupActivity")
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)

    fun open(context: Context): PendingIntent = PendingIntent.getActivity(context, 0, page(context), PendingIntent.FLAG_IMMUTABLE)

    fun allowed(context: Context) = context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    /** [failed]: there is something to try again instead of an answer. */
    fun ready(phone: PhoneApp, failed: Boolean = false) {
        if (phone.chatInFront || !allowed(phone)) return
        val desk = phone.getSystemService(NotificationManager::class.java)
        desk.createNotificationChannel(NotificationChannel(CHANNEL, "Answers", NotificationManager.IMPORTANCE_DEFAULT))
        desk.notify(ID, Notification.Builder(phone, CHANNEL).setSmallIcon(R.drawable.notice).setContentTitle(if (failed) "Your question has no answer yet" else "Your answer is ready")
            .setContentIntent(open(phone)).setAutoCancel(true).build())
    }

    fun clear(context: Context) = context.getSystemService(NotificationManager::class.java).cancel(ID)
}
