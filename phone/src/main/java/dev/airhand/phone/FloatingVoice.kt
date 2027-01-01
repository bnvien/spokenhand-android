package dev.airhand.phone

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper
import dev.airhand.Guides
import dev.airhand.screenAvailable

/** An unlocked, idle shortcut. A tap starts the live session. */
internal class FloatingVoice(private val service: PhoneService) {
    private val guide = Guides(service, R.drawable.mark, service.getString(R.string.orb))
    private val main = Handler(Looper.getMainLooper())
    private val phone get() = service.application as PhoneApp
    var enabled = false
        private set

    // Memory alone loses the button when Android restarts the service. Start, the assistant shortcut, Hide and Stop change this.
    private val options by lazy { service.getSharedPreferences("floating", Context.MODE_PRIVATE) }
    private fun remember(on: Boolean) = options.edit().putBoolean("on", on).apply()

    private val wake = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_USER_PRESENT || intent.action == Intent.ACTION_SCREEN_ON) {
                refresh()
                main.postDelayed({ refresh() }, 420)
            }
        }
    }

    fun start(): Boolean {
        if (enabled) return true
        if (!service.screenAvailable() || service !== PhoneService.active || service.busy) return false
        return try {
            service.registerReceiver(wake, IntentFilter(Intent.ACTION_USER_PRESENT).apply {
                addAction(Intent.ACTION_SCREEN_ON)
            }, Context.RECEIVER_NOT_EXPORTED)
            enabled = true
            guide.showOrb(R.drawable.setup_cancel, ::hideOrb) { activate() }
            remember(true)
            refresh()
            true
        } catch (_: RuntimeException) {
            stop()
            false
        }
    }

    // Hide only the idle shortcut. A pending answer or other work must not be cancelled.
    private fun hideOrb() {
        if (!available()) return
        remember(false)
        enabled = false
        runCatching { service.unregisterReceiver(wake) }
        guide.close()
    }

    /** A call hung up and the owner chose to hide the button then. Like Hide; Start in Setup brings it back. */
    fun hideAfterCall() {
        if (!enabled) return
        remember(false)
        enabled = false
        runCatching { service.unregisterReceiver(wake) }
        guide.close()
    }

    fun stop() {
        // Stop Airhand and removing a key end a live session and its microphone too.
        service.endSession()
        // A service that is going away is not the person's choice. PhoneService clears active first.
        if (service === PhoneService.active) remember(false)
        main.removeCallbacksAndMessages(null)
        if (enabled) runCatching { service.unregisterReceiver(wake) }
        enabled = false
        guide.close()
        if (service.busy) service.cancel()
        refresh()
        phone.beQuiet()
    }

    fun lock() {
        guide.setOrbVisible(false)
        phone.beQuiet()
    }

    private fun available() = enabled && idle()

    fun drawIdleIcon(draw: Boolean) = guide.drawOrb(draw)

    private fun idle() = service === PhoneService.active && !phone.setupShowing &&
        !service.busy && !service.inSession && service.screenAvailable()

    fun refresh() {
        // The first window change after a restart brings the button back. The microphone stays off.
        if (!enabled && service === PhoneService.active && options.getBoolean("on", false)) {
            start()
            return
        }
        if (!enabled) return
        val visible = available()
        guide.setOrbVisible(visible)
        if (visible) guide.fitOrb()
    }

    /** A power hold brings back a hidden shortcut and goes directly into the session. */
    internal fun startLive() {
        // Holding the power button must always start the assistant. The open Setup
        // page gives way; each skipped hold says why in the log.
        service.stopMap()
        val blocked = blockers()
        android.util.Log.i("Airhand", "Power hold: " + blocked.joinToString().ifEmpty { "starting" })
        if (blocked == listOf("setup open")) {
            if (start() && phone.leaveForCall(service)) return
            android.util.Log.i("Airhand", "Power hold: Setup did not close")
            return
        }
        if (blocked.isNotEmpty()) return
        if (start()) activate(fromAssistant = true) else android.util.Log.i("Airhand", "Power hold: the orb did not start")
    }

    private fun blockers() = buildList {
        if (service !== PhoneService.active) add("not the active service")
        if (phone.setupShowing) add("setup open")
        if (service.busy) add("task running")
        if (service.inSession) add("in session")
        if (!service.screenAvailable()) add("screen locked")
    }

    private fun activate(fromAssistant: Boolean = false) {
        // An answer still being said ends before anything opens the microphone.
        phone.beQuiet()
        if ((!fromAssistant && !enabled) || !idle()) return
        service.startSession()
    }
}
