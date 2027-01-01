package dev.airhand.phone

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import android.view.View

/**
 * What stands between the owner and the first request: the keys the chosen models need, and the permissions without which nothing
 * works. Only this counts them. The bubble on the chat's Setup button and the two lines in Setup all ask here, so their numbers agree.
 */
internal data class Missing(val keys: List<KeySlot>, val grants: List<Grant>) {
    val count get() = keys.size + grants.size
    /** How the key of [slot] stands in Setup, one rule for every company: needed as soon as a chosen model is theirs. */
    fun stands(slot: KeySlot, saved: Boolean) = if (saved) KeyState.SAVED else if (slot in keys) KeyState.MISSING else KeyState.OPTIONAL
    /** Below AI Models in Setup. Empty: no line. */
    val keyLine get() = when (keys.size) { 0 -> ""; 1 -> "1 API key missing"; else -> "${keys.size} API keys missing" }
    /** Below Permissions in Setup. An optional one that is off is nobody's concern there. */
    val grantLine get() = when (grants.size) { 0 -> ""; 1 -> "${grants.single().title} missing"; else -> "${grants.size} needed permissions missing" }
    /** What a screen reader says with the Setup button. */
    val spoken get() = when (count) { 0 -> null; 1 -> "1 thing missing"; else -> "$count things missing" }

    companion object {
        /** [quick]: its key is missing too, although a call works without it. */
        fun of(slots: List<KeySlot>, quick: QuickModel, saved: (KeySlot) -> Boolean, allowed: (Grant) -> Boolean) =
            Missing((slots + quick.slot).distinct().filterNot(saved), Grant.entries.filter { it.needed && !allowed(it) })
    }
}

internal enum class KeyState(val word: String) { SAVED("Saved"), MISSING("Missing"), OPTIONAL("Optional") }

internal fun PhoneApp.missing() = Missing.of(EngineCopy.slots(liveChoice()), quickModel, ::providerReady, ::allowed)

/** Allowed, and turned on where the app has a switch of its own for it. */
internal fun PhoneApp.allowed(grant: Grant): Boolean = when (grant) {
    Grant.CONTROLS -> Controls.on(PhoneService.active != null, Controls.goneFor()) { Controls.switchedOn(this) }
    Grant.MICROPHONE, Grant.CAMERA, Grant.CONTACTS, Grant.PHONE_CALLS -> checkSelfPermission(checkNotNull(grant.permission)) == PackageManager.PERMISSION_GRANTED
    Grant.NOTIFICATIONS -> ChatNotice.allowed(this)
    Grant.BRIGHTNESS -> Settings.System.canWrite(this)
    Grant.MEDIA -> PlaybackAccess.enabled(this)
    Grant.ASSISTANT -> AssistantService.selected(this)
    Grant.READ_NOTIFICATIONS -> NoticeReader.switchedOn(this) && NoticeReader.granted(this)
    Grant.SCREEN -> shareScreen
}

/**
 * Whether SpokenHand controls count as allowed. After an update or a restart Android has them switched on and binds the service a moment
 * later. For that moment its own switch is believed. After it only the service counts, because Android can also leave it unbound.
 */
internal object Controls {
    const val PATIENCE_MS = 10_000L
    /** When the service was last taken away, by the clock that also runs while the phone sleeps. Null: there was none since the app's start. */
    @Volatile private var gone: Long? = null
    fun left() { gone = SystemClock.elapsedRealtime() }
    fun goneFor() = SystemClock.elapsedRealtime() - (gone ?: Process.getStartElapsedRealtime())

    fun on(bound: Boolean, goneFor: Long, switchedOn: () -> Boolean) = bound || goneFor < PATIENCE_MS && switchedOn()
    /** After so long the answer can be another one without anything else happening. Null: it cannot. */
    fun lookAgain(bound: Boolean, goneFor: Long) = (PATIENCE_MS - goneFor).takeIf { !bound && it > 0 }

    fun switchedOn(context: Context) = Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
        .split(':').any { ComponentName.unflattenFromString(it) == ComponentName(context, PhoneService::class.java) }
}

/**
 * The number on the edge of the Setup button. It is drawn and has no text: the planner reads the texts of a page, and this one is for
 * the owner alone. A screen reader hears it as the button's state. A touch on it goes to the button below.
 */
internal class CountBubble(context: Context, private val around: Int) : View(context) {
    private val dp = resources.displayMetrics.density
    /** Grows with the owner's letters, as far as the button's icon stays free. */
    private val round = dp * (HIGH * resources.configuration.fontScale).coerceIn(HIGH, HIGHEST)
    /** With the ring in the page's colour that parts it from the button. */
    val side = (round + 2 * dp * RING + .5f).toInt()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textSize = round * .6f
    }

    var count = 0
        set(value) {
            if (field == value) return
            field = value
            visibility = if (value == 0) GONE else VISIBLE
            invalidate()
        }

    init {
        visibility = GONE
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onDraw(canvas: Canvas) {
        val middle = side / 2f
        canvas.drawCircle(middle, middle, middle, paint.apply { color = around })
        canvas.drawCircle(middle, middle, round / 2, paint.apply { color = ScreenTone.BUBBLE })
        canvas.drawText("$count", middle, middle - (paint.ascent() + paint.descent()) / 2, paint.apply { color = ScreenTone.ON_BUBBLE })
    }

    private companion object {
        const val HIGH = 22f
        const val HIGHEST = 26f
        const val RING = 2
    }
}
