package dev.airhand.phone

import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.SystemClock
import android.provider.ContactsContract
import android.provider.Settings
import android.view.KeyEvent

/**
 * Android side of direct requests and system controls. Resolves the planner's request, refuses what the
 * form or the resolved app makes unsafe, and starts only exported activities that need no permission Airhand lacks.
 * It never names a component, never grants access to a file, and logs fixed codes and counts only.
 */
internal class DirectHands(private val context: Context,
                           /** Password stores and authenticators. Another answer only in the lab, which has none installed. */
                           private val closed: (String) -> Boolean = BlockedScreens::app,
                           private val packageOf: (String) -> String?) {
    sealed interface Ready
    /** [target] is the package that answers, or "" when Android's chooser does. */
    /** [missing]: the app the planner named when it could not take the request and another app answers instead. */
    class Prepared(val intent: Intent, val handler: String, val chooser: Boolean, val target: String = "",
                   val missing: String = "") : Ready
    /** [check]: a fixed code for which resolution check refused, for the log. */
    class Refused(val refusal: DirectRequest.Refusal, val check: String = "form") : Ready

    private val pm get() = context.packageManager

    private fun granted(permission: String) = context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    private fun label(pkg: String) = runCatching { pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() }.getOrDefault(pkg)

    private fun installed(pkg: String) = runCatching { pm.getPackageInfo(pkg, 0); true }.getOrDefault(false)

    fun intent(request: Act.Request): Intent {
        val intent = Intent(request.action)
        val data = request.uri.takeIf { it.isNotEmpty() }?.let(Uri::parse)
        when {
            data != null && request.mime.isNotEmpty() -> intent.setDataAndType(data, request.mime)
            data != null -> intent.data = data
            request.mime.isNotEmpty() -> intent.type = request.mime
        }
        for (extra in request.extras) when (val value = DirectRequest.typed(extra)) {
            is String -> intent.putExtra(extra.key, value)
            is Int -> intent.putExtra(extra.key, value)
            is Long -> intent.putExtra(extra.key, value)
            is Boolean -> intent.putExtra(extra.key, value)
            is Array<*> -> intent.putExtra(extra.key, value.map { it as String }.toTypedArray())
            is ArrayList<*> -> intent.putIntegerArrayListExtra(extra.key, ArrayList(value.map { it as Int }))
        }
        return intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    /** Form, safety and resolution, before anything goes out. */
    fun prepare(request: Act.Request): Ready {
        DirectRequest.refusal(request, context.packageName)?.let { return Refused(it) }
        val intent = runCatching { intent(request) }.getOrNull() ?: return Refused(DirectRequest.Refusal.REJECTED)
        val named = request.app.takeIf { it.isNotEmpty() }?.let { packageOf(it) ?: it.takeIf(::installed) }
        if (named == context.packageName) return Refused(DirectRequest.Refusal.SELF)
        if (DirectRequest.isCall(request) && !granted(android.Manifest.permission.CALL_PHONE))
            return Refused(DirectRequest.Refusal.CALL_PERMISSION, "call_grant")
        val resolved = DirectRequest.resolve(request.app.isNotEmpty(), named) { pkg ->
            intent.setPackage(pkg)
            pm.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
                .map { it.activityInfo }.filter { it.packageName != context.packageName }
        }
        intent.setPackage(if (resolved.inNamed) named else null)
        val found = resolved.found
        if (found.isEmpty()) return Refused(DirectRequest.Refusal.NO_APP, resolved.check)
        val missing = if (request.app.isNotEmpty() && !resolved.inNamed) request.app else ""
        fun taker(it: android.content.pm.ActivityInfo) = DirectRequest.Taker(it.packageName, it.name)
        val takers = DirectRequest.takers(found.map(::taker), closed, pm.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.let(::taker),
            usable = found.filter { it.exported && (it.permission == null || granted(it.permission)) }.map(::taker))
            ?: return Refused(DirectRequest.Refusal.CREDENTIAL, "credential")
        if (takers.usable.isEmpty()) return Refused(
            if (found.any { it.permission == "com.android.alarm.permission.SET_ALARM" }) DirectRequest.Refusal.ALARM_PERMISSION
            else DirectRequest.Refusal.PROTECTED, "protected")
        val out = when {
            takers.shut.isEmpty() -> intent
            !takers.chooser -> intent.setPackage(takers.target)
            else -> Intent.createChooser(intent, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, takers.shut.map { ComponentName(it.app, it.activity) }.toTypedArray())
        }
        return Prepared(out, if (takers.chooser) "" else label(takers.target), takers.chooser, takers.target, missing)
    }

    /** On the main thread. Null when Android took the request. */
    fun start(prepared: Prepared): DirectRequest.Refusal? = try {
        context.startActivity(prepared.intent)
        null
    } catch (_: ActivityNotFoundException) {
        DirectRequest.Refusal.NO_APP
    } catch (_: SecurityException) {
        DirectRequest.Refusal.PROTECTED
    } catch (_: RuntimeException) {
        DirectRequest.Refusal.REJECTED
    }

    // ---- System controls

    private fun stream(control: SystemControl) = when (control) {
        SystemControl.MEDIA_VOLUME -> AudioManager.STREAM_MUSIC
        SystemControl.RING_VOLUME -> AudioManager.STREAM_RING
        SystemControl.ALARM_VOLUME -> AudioManager.STREAM_ALARM
        SystemControl.CALL_VOLUME -> AudioManager.STREAM_VOICE_CALL
        SystemControl.NOTIFICATION_VOLUME -> AudioManager.STREAM_NOTIFICATION
        else -> null
    }

    /** Carries out a control on the main thread and reads the result back. Null text means it could not be done. */
    /** [done]: as asked, in [words]. [made]: something was set, also when it reads otherwise or is not heard. */
    data class Set(val done: Boolean, val words: String, val made: Boolean = done)

    fun control(act: Act.Control): Set {
        val audio = context.getSystemService(AudioManager::class.java)
        stream(act.control)?.let { s ->
            val max = audio.getStreamMaxVolume(s)
            val min = audio.getStreamMinVolume(s)
            val now = audio.getStreamVolume(s)
            val target = VolumeLevel.target(act.value, now, min, max)
            val capped = s == AudioManager.STREAM_MUSIC && target > now && mediaCapped()
            try { audio.setStreamVolume(s, target, AudioManager.FLAG_SHOW_UI) } catch (_: SecurityException) {
                return Set(false, "Android did not allow that change (Do Not Disturb may be on). Nothing changed. " + DirectRequest.FALLBACK)
            }
            val after = audio.getStreamVolume(s)
            val name = act.control.wire.substringBefore('_').replaceFirstChar(Char::uppercase) + " volume"
            return VolumeLevel.outcome(name, act.value, now, target, after, max).let { (done, words) ->
                if (done && capped) Set(false, VolumeLevel.unheard(words), made = true) else Set(done, words, made = done || after != now) }
        }
        if (act.control == SystemControl.FLASHLIGHT) {
            val cameras = context.getSystemService(CameraManager::class.java)
            val id = runCatching {
                cameras.cameraIdList.firstOrNull { cameras.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true }
            }.getOrNull() ?: return Set(false, "This phone has no flashlight $APP_NAME can reach. Nothing changed.")
            val on = act.value == "on"
            return runCatching { cameras.setTorchMode(id, on) }.fold(
                { Set(true, if (on) "The flashlight is on." else "The flashlight is off.") },
                { Set(false, "The flashlight is busy (the camera may be in use). Nothing changed.") })
        }
        val code = when (act.value) {
            "play" -> KeyEvent.KEYCODE_MEDIA_PLAY
            "pause" -> KeyEvent.KEYCODE_MEDIA_PAUSE
            "play_pause" -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
            "next" -> KeyEvent.KEYCODE_MEDIA_NEXT
            "previous" -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
            else -> KeyEvent.KEYCODE_MEDIA_STOP
        }
        val time = SystemClock.uptimeMillis()
        val down = KeyEvent(time, time, KeyEvent.ACTION_DOWN, code, 0)
        audio.dispatchMediaKeyEvent(down)
        audio.dispatchMediaKeyEvent(KeyEvent.changeAction(down, KeyEvent.ACTION_UP))
        return Set(true, "Sent ${act.value.replace('_', '/')} to the media player.")
    }

    val setsBrightness get() = Settings.System.canWrite(context)

    /** Sets the screen's brightness and says what was read back; null when Android did not let it be set. With Android's automatic
     * brightness on, it is where that goes on from, as after the owner's own move of the slider. */
    fun brightness(value: String): Set? {
        if (!setsBrightness) return null
        val resolver = context.contentResolver
        fun now() = Settings.System.getInt(resolver, Settings.System.SCREEN_BRIGHTNESS)
        return runCatching {
            val before = now()
            val target = Brightness.target(value, before) ?: return null
            if (!Settings.System.putInt(resolver, Settings.System.SCREEN_BRIGHTNESS, target)) return null
            val after = now()
            // Android keeps few steps for dark levels, so what was asked for is said as it was asked.
            if (after == target) Set(true, "The brightness is now ${VolumeLevel.percent(value) ?: Brightness.percent(after)}%; it was ${Brightness.percent(before)}%.")
            else Set(false, "The brightness is now ${Brightness.percent(after)}%, which is not what was asked. Android did not take the value.", made = after != before)
        }.getOrNull()
    }

    /** Where the volumes stand, in percent. */
    fun volumes(): List<Pair<SystemControl, Int>> = runCatching {
        val audio = context.getSystemService(AudioManager::class.java)
        SystemControl.entries.mapNotNull { c -> stream(c)?.let { c to VolumeLevel.percentOf(audio.getStreamVolume(it), audio.getStreamMaxVolume(it)) } }
    }.getOrDefault(emptyList())

    /** Whether the media volume stands so high beside the call volume that Android already holds the sound of apps back ([VolumeLevel.capped]). */
    fun mediaCapped(): Boolean = runCatching {
        val audio = context.getSystemService(AudioManager::class.java)
        val music = AudioManager.STREAM_MUSIC
        val media = android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_MEDIA).build()
        val device = audio.getAudioDevicesForAttributes(media).firstOrNull()?.type ?: android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
        VolumeLevel.capped(audio.getStreamVolumeDb(music, audio.getStreamVolume(music), device),
            audio.getStreamVolumeDb(music, audio.getStreamMaxVolume(music), device))
    }.getOrDefault(false)

    /** After a media key, whether anything plays. Read off the main thread. */
    fun playing(): Boolean {
        val audio = context.getSystemService(AudioManager::class.java)
        if (VoiceVolume.track?.playState != android.media.AudioTrack.PLAYSTATE_PLAYING) return audio.isMusicActive
        // In earbuds SpokenHand's own voice is media too.
        val others = audio.activePlaybackConfigurations.map { it.audioAttributes } - VoiceVolume.MEDIA
        return audio.isMusicActive && others.any { it.volumeControlStream == AudioManager.STREAM_MUSIC }
    }

    // ---- Contacts

    /** A saved contact's name for a number, from Contacts only, or null. */
    fun nameFor(number: String): String? {
        if (!granted(android.Manifest.permission.READ_CONTACTS)) return null
        val uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number))
        return runCatching {
            context.contentResolver.query(uri, arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME), null, null, null)?.use { c ->
                val names = buildSet { while (c.moveToNext()) c.getString(0)?.trim()?.takeIf { it.isNotEmpty() }?.let(::add) }
                names.singleOrNull()
            }
        }.getOrNull()
    }

    /** Contacts whose name matches, with their numbers and emails, in a few words for the planner. */
    fun find(name: String, view: ScreenView): Done.Unchanged {
        if (!granted(android.Manifest.permission.READ_CONTACTS))
            return Done.Unchanged(view, "$APP_NAME may not read contacts (Setup, Contacts). Search Contacts on screen.")
        val resolver = context.contentResolver
        val people = runCatching {
            resolver.query(Uri.withAppendedPath(ContactsContract.Contacts.CONTENT_FILTER_URI, Uri.encode(name)),
                arrayOf(ContactsContract.Contacts._ID, ContactsContract.Contacts.DISPLAY_NAME), null, null,
                ContactsContract.Contacts.DISPLAY_NAME)?.use { c ->
                buildList { while (c.moveToNext() && size < MOST_PEOPLE + 1) add(c.getLong(0) to (c.getString(1) ?: "")) }
            }
        }.getOrNull() ?: return Done.Unchanged(view, "Contacts could not be read. Search Contacts on screen.")
        TimingLog.i("AirhandHands", "FindContact matches=${people.size}")
        if (people.isEmpty()) return Done.Unchanged(view, "No contact matches “$name”. Try another spelling or search Contacts on screen.")
        fun rows(uri: Uri, column: String, typeColumn: String, labels: (Int) -> Int, id: Long): List<ContactDetails.Entry> = runCatching {
            resolver.query(uri, arrayOf(column, typeColumn), "${ContactsContract.Data.CONTACT_ID}=?", arrayOf(id.toString()), null)?.use { c ->
                buildList {
                    while (c.moveToNext()) {
                        val value = c.getString(0)?.trim().orEmpty()
                        if (value.isEmpty()) continue
                        add(ContactDetails.Entry(context.getString(labels(c.getInt(1))).lowercase(), value))
                    }
                }
            }
        }.getOrNull().orEmpty()
        var match: ContactDetails.Match? = null
        val shown = people.take(MOST_PEOPLE).map { (id, person) ->
            val numbers = rows(ContactsContract.CommonDataKinds.Phone.CONTENT_URI, ContactsContract.CommonDataKinds.Phone.NUMBER,
                ContactsContract.CommonDataKinds.Phone.TYPE, ContactsContract.CommonDataKinds.Phone::getTypeLabelResource, id)
            match = ContactDetails.match(name, people.size, person, numbers)
            val emails = rows(ContactsContract.CommonDataKinds.Email.CONTENT_URI, ContactsContract.CommonDataKinds.Email.ADDRESS,
                ContactsContract.CommonDataKinds.Email.TYPE, ContactsContract.CommonDataKinds.Email::getTypeLabelResource, id)
            val details = (ContactDetails.lines(numbers, "number", "numbers") +
                ContactDetails.lines(emails.map { it.copy(kind = "email") }, "email", "emails")).ifEmpty { listOf("no number or email") }
            "$person: ${details.joinToString(", ")}"
        }
        val more = if (people.size > MOST_PEOPLE) " More match; use a fuller name." else ""
        val report = "${people.size.coerceAtMost(MOST_PEOPLE)} found. " + shown.joinToString(". ") + "." + more
        return Done.Unchanged(view, report, contact = match)
    }

    companion object {
        const val MOST_PEOPLE = 4
    }
}
