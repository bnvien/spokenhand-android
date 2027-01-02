package dev.airhand.lab

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Person
import android.app.RemoteInput
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import java.io.File

/**
 * Debug only, for the notification probe: synthetic notifications a test can read and reply to. Shell only
 * (the poster needs DUMP). Replies and mark-as-read are written to this app's files, never to a log.
 */
class NoticePoster : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val manager = context.getSystemService(NotificationManager::class.java)
        when (intent.action) {
            POST -> {
                club = intent.getBooleanExtra("club", false)
                manager.createNotificationChannel(NotificationChannel(CHANNEL, "Lab notices", NotificationManager.IMPORTANCE_DEFAULT))
                File(context.filesDir, REPLIES).delete()
                manager.notify(MAIL, builder(context).setContentTitle("Team lunch")
                    .setStyle(Notification.BigTextStyle().bigText("Moved to one o'clock in the small room"))
                    .setContentText("Moved to one o'clock").setWhen(System.currentTimeMillis() - 120_000).build())
                manager.notify(CODE, builder(context).setContentTitle("Lab sign-in")
                    .setContentText("Your Lab code is 482913. Don't share it.").setWhen(System.currentTimeMillis() - 60_000).build())
                manager.notify(UPLOAD, builder(context).setContentTitle("Lab upload").setContentText("Uploading 3 files")
                    .setOngoing(true).setCategory(Notification.CATEGORY_PROGRESS).setProgress(50, 31, false).build())
                manager.notify(TIMER, builder(context).setContentTitle("Lab timer").setOngoing(true).setUsesChronometer(true)
                    .setChronometerCountDown(true).setWhen(System.currentTimeMillis() + 900_000).build())
                chat(context, emptyList())
            }
            CLEAR -> {
                manager.cancelAll()
                File(context.filesDir, REPLIES).delete()
            }
        }
    }

    companion object {
        const val POST = "dev.airhand.lab.POST_NOTICES"
        const val CLEAR = "dev.airhand.lab.CLEAR_NOTICES"
        const val CHANNEL = "lab_notices"
        const val REPLIES = "notice-replies.txt"
        const val CHAT = 31
        const val MAIL = 32
        const val CODE = 33
        const val UPLOAD = 34
        const val TIMER = 35
        const val KEY = "reply"

        /** The conversation is a group, and somebody else wrote in it last. */
        private var club = false

        private fun builder(context: Context) = Notification.Builder(context, CHANNEL).setSmallIcon(R.drawable.check)

        /** The conversation, with the owner's earlier replies shown under it as a messaging app does. */
        fun chat(context: Context, replies: List<String>) {
            val me = Person.Builder().setName("Me").setKey("me").build()
            val ari = Person.Builder().setName("Ari Lane").setKey("ari").build()
            val start = System.currentTimeMillis() - 30_000
            val style = Notification.MessagingStyle(me)
                .addMessage("Are you close?", start, ari)
                .addMessage("Bring the blue bag", start + 10_000, if (club) Person.Builder().setName("Nell Ford").setKey("nell").build() else ari)
            if (club) style.setConversationTitle("Chess club").setGroupConversation(true)
            replies.forEachIndexed { i, text -> style.addMessage(text, System.currentTimeMillis() + i, null as Person?) }
            fun broadcast(code: Int, action: String, mutable: Boolean) = PendingIntent.getBroadcast(context, code,
                Intent(context, NoticeReplies::class.java).setAction(action),
                PendingIntent.FLAG_UPDATE_CURRENT or if (mutable) PendingIntent.FLAG_MUTABLE else PendingIntent.FLAG_IMMUTABLE)
            val reply = Notification.Action.Builder(null, "Reply", broadcast(1, NoticeReplies.REPLY, true))
                .addRemoteInput(RemoteInput.Builder(KEY).setLabel("Reply").build())
                .setSemanticAction(Notification.Action.SEMANTIC_ACTION_REPLY).build()
            val read = Notification.Action.Builder(null, "Mark as read", broadcast(2, NoticeReplies.READ, false))
                .setSemanticAction(Notification.Action.SEMANTIC_ACTION_MARK_AS_READ).build()
            context.getSystemService(NotificationManager::class.java).notify(CHAT,
                builder(context).setStyle(style).setCategory(Notification.CATEGORY_MESSAGE)
                    .setContentTitle("Ari Lane").setContentText("Bring the blue bag")
                    .addAction(reply).addAction(read).setOnlyAlertOnce(true).build())
        }
    }
}

/** Not exported: reached only through the notification's own actions. */
class NoticeReplies : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val file = File(context.filesDir, NoticePoster.REPLIES)
        when (intent.action) {
            REPLY -> {
                val text = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(NoticePoster.KEY)?.toString() ?: return
                val source = RemoteInput.getResultsSource(intent)
                file.appendText("reply\t$source\t$text\n")
                val replies = file.readLines().filter { it.startsWith("reply\t") }.map { it.substringAfterLast('\t') }
                NoticePoster.chat(context, replies)
            }
            READ -> {
                file.appendText("read\n")
                context.getSystemService(NotificationManager::class.java).cancel(NoticePoster.CHAT)
            }
        }
    }

    companion object {
        const val REPLY = "dev.airhand.lab.NOTICE_REPLY"
        const val READ = "dev.airhand.lab.NOTICE_READ"
    }
}
