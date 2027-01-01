package dev.airhand.phone

/** What the Android side does for [NoticeDesk]. [NoticeReader] is the real one; tests use their own. */
internal interface NoticeSource {
    fun access(): Notices.Access
    /** The system's current notifications, read now. Nothing is cached. */
    fun raws(): List<Notices.Raw>
    fun lock(): Notices.Lock
    fun now(): Long
    fun sleep(ms: Long)
    /** Sends [text] through the notification's own reply action, if it still reaches the announced kind of audience ([Notices.refusal]): checked on the
     * very one whose action is used. Spends [permit] at the last moment before sending; returns [Notices.Sent.ACCEPTED] once the app's reply action
     * took it, or why nothing was sent. */
    fun reply(permit: FinalPermit, notice: Notices.Notice, text: String): Notices.Sent
    /** The notification's own mark-as-read action. False when it has none or it failed. */
    fun markRead(key: String): Boolean
    /** Removes a notification the owner could swipe away. False when it cannot be dismissed. */
    fun dismiss(key: String): Boolean
}

/**
 * Notifications for the planner. Reading, mark as read and dismiss are ordinary actions. A reply is a
 * final action: [reply] only describes it; it is sent by [AgentExecutor.commitDirect], which gives the one permit
 * after the spoken warning and the Stop window.
 */
internal class NoticeDesk(private val source: NoticeSource) {
    fun read(query: Notices.Query = Notices.Query()): Notices.Result =
        Notices.read(source.access(), source.raws(), source.lock(), query)

    /** By an id from an earlier read, or by words naming the person or conversation (and the app, if given). */
    fun target(id: String = "", who: String = "", app: String = ""): Notices.Target =
        Notices.target(read(Notices.Query(limit = 30)), id, who, app)

    /** A reply on its way through the guard; [outcome] is set once it was sent or refused at the notification. */
    class Reply(val final: DirectFinal, val notice: Notices.Notice) {
        @Volatile var outcome: Notices.Sent? = null
            internal set

        /** What to tell the owner after [AgentExecutor.commitDirect] returned [done]. */
        fun sentence(done: Done): String = outcome?.sentence ?: (done as? Done.Refused)?.reason ?: Notices.Sent.ACCEPTED.sentence
    }

    fun reply(notice: Notices.Notice, text: String): Reply {
        val words = text.trim()
        val facts = ActionFacts(app = notice.appLabel, kind = AgentGate.Kind.SEND, control = "Reply",
            recipientOrItem = listOf(notice.conversation.ifEmpty { notice.title }), content = listOf(words),
            amount = emptyList(), group = notice.group, rowId = notice.id)
        val warning = SpokenFinal.sendWords(notice.audience, words)
        lateinit var reply: Reply
        reply = Reply(DirectFinal(facts, warning) { permit -> send(reply, permit, notice, words) }, notice)
        return reply
    }

    private fun send(reply: Reply, permit: FinalPermit, notice: Notices.Notice, text: String): Done {
        fun refused(sent: Notices.Sent): Done {
            reply.outcome = sent
            return Done.Refused(sent.sentence, untouched = true)
        }
        if (text.isEmpty()) return refused(Notices.Sent.STOPPED)
        if (source.access() != Notices.Access.READY) return refused(Notices.Sent.UNAVAILABLE)
        // The notification as it is now: the same key can carry another conversation by the time of the reply.
        val before = source.raws().firstOrNull { it.key == notice.key } ?: return refused(Notices.Sent.GONE)
        if (Notices.identity(before) != notice.identity) return refused(Notices.Sent.CHANGED)
        if (!before.canReply) return refused(Notices.Sent.NO_REPLY)
        val sent = source.reply(permit, notice, text)
        if (!sent.dispatched) return refused(sent)
        reply.outcome = sent
        // The app shows that it took the reply by updating or clearing its notification, usually within a second.
        val deadline = source.now() + CONFIRM_MS
        while (source.now() < deadline) {
            source.sleep(POLL_MS)
            val after = runCatching { source.raws().firstOrNull { it.key == before.key } }.getOrElse { break }
            val seen = Notices.confirmation(before, after, text)
            if (seen != Notices.Sent.ACCEPTED) {
                reply.outcome = seen
                break
            }
        }
        return Done.Changed(ScreenView("", notice.appLabel, emptyList()))
    }

    fun markRead(id: String): String {
        val notice = read(Notices.Query(limit = 30)).notices.firstOrNull { it.id == id } ?: return Notices.GONE
        if (!notice.canMarkRead) return "That notification has no mark-as-read option."
        return if (source.markRead(notice.key)) "Marked as read." else "The app didn't take the mark-as-read."
    }

    fun dismiss(id: String): String {
        val notice = read(Notices.Query(limit = 30)).notices.firstOrNull { it.id == id } ?: return Notices.GONE
        if (!notice.canDismiss) return "That notification can't be dismissed."
        return if (source.dismiss(notice.key)) "Dismissed." else "I couldn't dismiss it."
    }

    companion object {
        const val CONFIRM_MS = 3_000L
        const val POLL_MS = 150L
    }
}
