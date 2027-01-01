package dev.airhand.phone

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Bundle
import android.os.SystemClock
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService
import dev.airhand.screenAvailable

/** Android keeps the selected assistant bound. Opt out before the first gesture, not in onShow. */
class AssistantService : VoiceInteractionService() {
    override fun onReady() {
        super.onReady()
        // A late ready callback can race the owner switching assistants.
        try { setDisabledShowContext(AssistantButton.NO_CONTEXT) } catch (_: SecurityException) { return }
    }

    companion object {
        internal fun selected(context: Context) =
            isActiveService(context, ComponentName(context, AssistantService::class.java))
    }
}

class AssistantSessions : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?): VoiceInteractionSession {
        if (BuildConfig.DEBUG) testSession?.let { return it(this) }
        return AssistantSession(this)
    }

    companion object {
        /** Instrumentation counts unexpected payloads in a test subclass. No Bundle crosses this hook. */
        @Volatile internal var testSession: ((Context) -> AssistantSession)? = null
    }
}

/** A windowless bridge. The real session, privacy checks, warmup and Stop all belong to PhoneService. */
internal open class AssistantSession(context: Context,
    private val saved: (KeySlot) -> Boolean = context::providerReady
) : VoiceInteractionSession(context) {
    override fun onPrepareShow(args: Bundle?, showFlags: Int) = setUiEnabled(false)

    // Do not call the framework's default handler, which unpacks AssistState. Ignore even unsolicited data.
    override fun onHandleAssist(state: AssistState) = Unit
    override fun onHandleScreenshot(screenshot: Bitmap?) = Unit

    override fun onShow(args: Bundle?, showFlags: Int) {
        try {
            val service = PhoneService.active
            // After an app update Android can bind the assistant without calling onReady, so the
            // opt-out was never set and every hold was ignored. Set it here too; assist content is ignored anyway.
            val disabled = try {
                if (disabledShowContext and AssistantButton.NO_CONTEXT != AssistantButton.NO_CONTEXT)
                    setDisabledShowContext(AssistantButton.NO_CONTEXT)
                AssistantButton.NO_CONTEXT
            } catch (_: SecurityException) { return }
            val action = button.press(SystemClock.elapsedRealtime(), context.screenAvailable(),
                service?.inSession == true, disabled, showFlags)
            android.util.Log.i("Airhand", "Assistant hold: $action flags=$showFlags service=${service != null}")
            when (action) {
                AssistantButton.Action.IGNORE -> return
                AssistantButton.Action.END -> service?.endSession()
                AssistantButton.Action.START -> {
                    val phone = context.applicationContext as PhoneApp
                    phone.liveIssue(saved)?.let { android.util.Log.i("Airhand", "Assistant hold: setup issue") }
                    if (service == null) android.util.Log.i("Airhand", "Assistant hold: Airhand controls are off")
                    if (phone.liveIssue(saved) != null) {
                        if (phone.screenAvailable()) context.startActivity(Intent(context, ChatActivity::class.java)
                            .setAction(CHECK_SETUP).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP))
                    } else service?.floating?.startLive()
                }
            }
        } finally {
            // Release Android's assistant immediately so another hold can stop Airhand.
            hide()
        }
    }

    companion object {
        private val button = AssistantButton()
        internal const val CHECK_SETUP = "dev.airhand.phone.CHECK_LIVE_SETUP"
    }
}

internal fun Context.providerReady(slot: KeySlot) = DeviceKey(this, slot).configured

internal fun PhoneApp.liveIssue(saved: (KeySlot) -> Boolean = ::providerReady): String? =
    liveSetupIssue(PhoneService.active != null,
        checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED,
        engineChoice, shareScreen, plannerChoice, saved)
