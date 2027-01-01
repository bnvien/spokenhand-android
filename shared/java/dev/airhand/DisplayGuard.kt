package dev.airhand

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.PowerManager

/** A visible swipe screen also blocks UI work, even without a PIN. */
internal fun Context.screenAvailable(): Boolean {
    val lock = getSystemService(KeyguardManager::class.java)
    return getSystemService(PowerManager::class.java).isInteractive &&
        !lock.isKeyguardLocked && !lock.isDeviceLocked
}

/** Polling alone misses a sleep/wake between two observations. Listen for that boundary too. */
internal class DisplayGuard(private val context: Context, private val stop: () -> Unit) : AutoCloseable {
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_SCREEN_OFF) stop()
        }
    }

    init {
        context.registerReceiver(receiver, IntentFilter(Intent.ACTION_SCREEN_OFF), Context.RECEIVER_NOT_EXPORTED)
    }

    override fun close() = context.unregisterReceiver(receiver)
}
