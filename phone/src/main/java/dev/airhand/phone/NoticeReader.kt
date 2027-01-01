package dev.airhand.phone

import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Parcelable
import android.os.SystemClock
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log

/**
 * Read notifications. Off until the owner turns on Setup's "Read notifications" and grants Android's
 * notification access to this component. It keeps nothing: every read asks the system for what is in the shade now.
 * Its logs carry counts and fixed codes only, never a title, text, sender or app.
 */
class NoticeReader : NotificationListenerService() {
    override fun onListenerConnected() {
        if (!switchedOn(this)) {
            requestUnbind()
            return
        }
        connected = this
        Log.i("AirhandNotices", "notices connected")
    }

    override fun onListenerDisconnected() {
        if (connected === this) connected = null
        lostAt = SystemClock.uptimeMillis()
        Log.i("AirhandNotices", "notices disconnected")
    }

    override fun onDestroy() {
        if (connected === this) connected = null
        super.onDestroy()
    }

    companion object {
        @Volatile private var connected: NoticeReader? = null
        @Volatile private var lostAt = 0L
        private const val SWITCH = "read_notifications"

        internal fun component(context: Context) = ComponentName(context, NoticeReader::class.java)

        private fun options(context: Context) = context.getSharedPreferences("options", Context.MODE_PRIVATE)

        /** Setup's "Read notifications" switch. Off by default. */
        internal fun switchedOn(context: Context) = options(context).getBoolean(SWITCH, false)

        internal fun switch(context: Context, on: Boolean) {
            // commit(): a switch turned off must stay off even if the process ends right after.
            options(context).edit().putBoolean(SWITCH, on).commit()
            if (on) {
                if (granted(context)) runCatching { requestRebind(component(context)) }
            } else {
                Notices.forgetIds()
                connected?.let { runCatching { it.requestUnbind() } }
                connected = null
            }
        }

        internal fun granted(context: Context) = runCatching {
            context.getSystemService(NotificationManager::class.java).isNotificationListenerAccessGranted(component(context))
        }.getOrDefault(false)

        /** The switch and the grant only, with no rebind and no wait: what the planner is told before it plans. */
        internal fun standing(context: Context): Notices.Access = when {
            !switchedOn(context) -> Notices.Access.OFF
            !granted(context) -> Notices.Access.NOT_GRANTED
            else -> Notices.Access.READY
        }

        /** [wait]: off the main thread, wait (bounded) for Android to rebind a listener that a process restart dropped. */
        internal fun access(context: Context, wait: Boolean = false): Notices.Access = when {
            !switchedOn(context) -> Notices.Access.OFF
            !granted(context) -> Notices.Access.NOT_GRANTED
            connected == null -> {
                runCatching { requestRebind(component(context)) }
                val now = SystemClock.uptimeMillis()
                val deadline = if (wait) rebindDeadline(now, android.os.Process.getStartUptimeMillis(), lostAt) else now
                while (connected == null && SystemClock.uptimeMillis() < deadline && !Thread.currentThread().isInterrupted)
                    SystemClock.sleep(REBIND_POLL)
                if (connected == null) Notices.Access.DISCONNECTED else Notices.Access.READY
            }
            else -> Notices.Access.READY
        }

        /**
         * When a read or reply stops waiting for the reader. Android rebinds a listener whose process died 10 s after
         * the binding died, and requestRebind does not bring that forward (lab 5586, Dec 21: died 12:11:00.579, rebound
         * 12:11:10.581, a read at 12:11:09.5 found it still disconnected). So within [REBIND_WINDOW] of this process
         * starting, or of the last disconnection, wait out the rest of it; otherwise give a rebind request [REBIND_WAIT].
         * Never longer than [REBIND_WINDOW] from now.
         */
        internal fun rebindDeadline(now: Long, started: Long, lost: Long): Long =
            maxOf(now + REBIND_WAIT, maxOf(started, lost) + REBIND_WINDOW).coerceAtMost(now + REBIND_WINDOW)

        internal const val REBIND_WINDOW = 11_000L
        private const val REBIND_WAIT = 2_000L
        private const val REBIND_POLL = 100L

        /** Android's own page for this one permission, with the general list as a fallback. */
        internal fun settingsIntent(context: Context): Intent =
            Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, component(context).flattenToString())

        internal fun desk(context: Context) = NoticeDesk(Source(context.applicationContext))

        private fun replyAction(n: Notification): Notification.Action? {
            val replies = n.actions.orEmpty().filter { action ->
                !action.isContextual && action.actionIntent != null &&
                    action.remoteInputs.orEmpty().any { it.allowFreeFormInput }
            }
            return replies.firstOrNull { it.semanticAction == Notification.Action.SEMANTIC_ACTION_REPLY } ?: replies.firstOrNull()
        }

        private fun markReadAction(n: Notification) = n.actions.orEmpty().firstOrNull {
            it.semanticAction == Notification.Action.SEMANTIC_ACTION_MARK_AS_READ && it.actionIntent != null
        }
    }

    private class Source(private val context: Context) : NoticeSource {
        private val labels = HashMap<String, String>()

        private fun reader() = connected

        override fun access() = access(context, wait = true)
        override fun now() = System.currentTimeMillis()
        override fun sleep(ms: Long) = SystemClock.sleep(ms)

        private fun label(app: String): String = synchronized(labels) {
            labels.getOrPut(app) {
                runCatching {
                    val pm = context.packageManager
                    pm.getApplicationLabel(pm.getApplicationInfo(app, 0)).toString()
                }.getOrNull()?.takeIf { it.isNotBlank() } ?: "an app"
            }
        }

        private fun CharSequence?.plain() = this?.toString().orEmpty()

        private fun raw(sbn: StatusBarNotification, ranking: NotificationListenerService.RankingMap?): Notices.Raw {
            val n = sbn.notification
            val extras = n.extras ?: Bundle()
            val rank = NotificationListenerService.Ranking().takeIf { ranking?.getRanking(sbn.key, it) == true }
            val user = runCatching { extras.getParcelable(Notification.EXTRA_MESSAGING_PERSON, android.app.Person::class.java) }.getOrNull()
            val messages = runCatching {
                Notification.MessagingStyle.Message.getMessagesFromBundleArray(
                    extras.getParcelableArray(Notification.EXTRA_MESSAGES, Parcelable::class.java))
            }.getOrNull().orEmpty().map { m ->
                val sender = m.senderPerson
                val self = sender == null || user != null && sender.name.plain() == user.name.plain() && sender.key == user.key
                Notices.Line(sender?.name.plain(), m.text.plain(), m.timestamp, self)
            }
            @Suppress("DEPRECATION")
            val history = runCatching { extras.getCharSequenceArray(Notification.EXTRA_REMOTE_INPUT_HISTORY) }
                .getOrNull().orEmpty().map { it.plain() }.reversed()
            val override = rank?.lockscreenVisibilityOverride ?: Notices.NO_OVERRIDE
            return Notices.Raw(
                key = sbn.key, app = sbn.packageName, appLabel = label(sbn.packageName), postedAt = sbn.postTime,
                ongoing = n.flags and Notification.FLAG_ONGOING_EVENT != 0,
                foreground = n.flags and Notification.FLAG_FOREGROUND_SERVICE != 0,
                summary = n.flags and Notification.FLAG_GROUP_SUMMARY != 0,
                groupKey = if (n.group != null) sbn.groupKey.orEmpty() else "",
                category = n.category, template = extras.getString(Notification.EXTRA_TEMPLATE),
                visibility = n.visibility,
                lockOverride = if (override == NotificationListenerService.Ranking.VISIBILITY_NO_OVERRIDE) Notices.NO_OVERRIDE else override,
                title = extras.getCharSequence(Notification.EXTRA_TITLE).plain(),
                text = extras.getCharSequence(Notification.EXTRA_TEXT).plain(),
                bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT).plain(),
                lines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES).orEmpty().map { it.plain() },
                conversationTitle = extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE).plain(),
                groupConversation = extras.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION),
                messages = messages, replies = history, suspended = rank?.isSuspended == true,
                shortcut = n.shortcutId ?: rank?.conversationShortcutInfo?.id.orEmpty(),
                canReply = replyAction(n) != null, canMarkRead = markReadAction(n) != null,
                clearable = sbn.isClearable, percent = percent(extras),
                until = if (extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER) && extras.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN)) n.`when` else 0L, own = sbn.packageName == context.packageName)
        }

        private fun percent(extras: Bundle): Int {
            val most = extras.getInt(Notification.EXTRA_PROGRESS_MAX)
            if (most <= 0 || extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE)) return -1
            return (extras.getInt(Notification.EXTRA_PROGRESS).toLong() * 100 / most).toInt().coerceIn(0, 100)
        }

        private fun active(): List<StatusBarNotification> = reader()?.activeNotifications.orEmpty().toList()

        override fun raws(): List<Notices.Raw> {
            val reader = reader() ?: return emptyList()
            val ranking = runCatching { reader.currentRanking }.getOrNull()
            val all = runCatching { active() }.getOrDefault(emptyList())
            return all.map { raw(it, ranking) }
        }

        // Android hides private notifications on the lock screen unless the owner allows them. These settings are read
        // by name; when one cannot be read, the stricter choice applies.
        override fun lock(): Notices.Lock {
            val locked = runCatching { context.getSystemService(KeyguardManager::class.java).isKeyguardLocked }.getOrDefault(true)
            fun setting(name: String) = runCatching { Settings.Secure.getInt(context.contentResolver, name) }.getOrNull()
            return Notices.Lock(locked, showOnLockScreen = setting("lock_screen_show_notifications") != 0,
                showPrivate = setting("lock_screen_allow_private_notifications") == 1)
        }

        override fun reply(permit: FinalPermit, notice: Notices.Notice, text: String): Notices.Sent {
            val reader = reader()
            val sbn = runCatching { active().firstOrNull { it.key == notice.key } }.getOrNull()
            // The app can put another conversation under the same key at any moment, so this very one is asked for its audience.
            val refusal = Notices.refusal(sbn?.let { raw(it, runCatching { reader?.currentRanking }.getOrNull()) }, notice)
            val sent = when {
                reader == null -> Notices.Sent.UNAVAILABLE
                refusal != null || sbn == null -> refusal ?: Notices.Sent.GONE
                else -> {
                    val action = replyAction(sbn.notification)
                    val input = action?.remoteInputs.orEmpty().firstOrNull { it.allowFreeFormInput }
                    if (action == null || input == null) Notices.Sent.NO_REPLY
                    else {
                        val fill = Intent().addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
                        RemoteInput.addResultsToIntent(arrayOf(input), fill, Bundle().apply { putCharSequence(input.resultKey, text) })
                        RemoteInput.setResultsSource(fill, RemoteInput.SOURCE_FREE_FORM_INPUT)
                        // The permit is spent only here: after the warning, the Stop window and these checks.
                        if (!permit.spend()) Notices.Sent.STOPPED
                        else try {
                            action.actionIntent.send(context, 0, fill)
                            Notices.Sent.ACCEPTED
                        } catch (_: PendingIntent.CanceledException) {
                            Notices.Sent.REFUSED
                        }
                    }
                }
            }
            Log.i("AirhandNotices", "notices reply outcome=${sent.code}")
            return sent
        }

        override fun markRead(key: String): Boolean {
            val sbn = runCatching { active().firstOrNull { it.key == key } }.getOrNull() ?: return false
            val action = markReadAction(sbn.notification) ?: return false
            return runCatching { action.actionIntent.send(context, 0, Intent()) }.isSuccess
        }

        override fun dismiss(key: String): Boolean {
            val reader = reader() ?: return false
            val sbn = runCatching { active().firstOrNull { it.key == key } }.getOrNull() ?: return false
            if (!sbn.isClearable) return false
            return runCatching { reader.cancelNotification(key) }.isSuccess
        }
    }
}
