package dev.airhand.phone

import android.app.Instrumentation
import android.os.Bundle
import android.os.SystemClock

/**
 * Notifications on the lab: reads the lab app's synthetic notifications through the real listener, replies to the
 * conversation through AgentExecutor's guard (real 1.5 s Stop window, the warning recorded instead of played),
 * marks it read, tries a late reply to the gone notification, and dismisses one. Reports codes and counts only.
 */
internal class NoticeProbe(private val host: Instrumentation, private val report: Bundle) {
    private val context get() = host.targetContext

    private fun check(name: String, ok: Boolean) {
        report.putString("check_$name", if (ok) "ok" else "FAILED")
        if (!ok) error("check $name failed")
    }

    private fun waitFor(ms: Long, ok: () -> Boolean): Boolean {
        val end = SystemClock.elapsedRealtime() + ms
        while (SystemClock.elapsedRealtime() < end) {
            if (ok()) return true
            SystemClock.sleep(100)
        }
        return ok()
    }

    private class Voice : Hands {
        override val finalGate: FinalGate = FinalGate(SystemClock::elapsedRealtime, ::drawn)
        private fun drawn(ticket: FinalGate.Ticket) = true.also { finalGate.stopFrame(ticket, true, SystemClock.elapsedRealtime()) }
        override fun apps() = emptyList<String>()
        override fun observe(): ScreenView? = null
        override fun perform(act: Act, view: ScreenView): Done = error("no screen action")
    }

    private fun send(desk: NoticeDesk, notice: Notices.Notice, text: String, heard: MutableList<String>): Pair<NoticeDesk.Reply, Long> {
        val executor = AgentExecutor(Voice(), AccessWindow.agent(SystemClock::elapsedRealtime) { true })
            .forRun("notice-probe-" + SystemClock.elapsedRealtime(), null)
        val reply = desk.reply(notice, text)
        val started = SystemClock.elapsedRealtime()
        val held = HeldStep.of(Decision(Act.ReplyNotice(notice.id, "", "", text), "Replying", Effect.COMMIT), reply.final.facts, ScreenView("lab", "Lab", emptyList()), notice.audience, "")
        heard += held.question
        executor.commitDirect(reply.final, listOf("Tell Ari I'm on my way"), held) { held }
        return reply to SystemClock.elapsedRealtime() - started
    }

    fun run() {
        NoticeReader.switch(context, true)
        val desk = NoticeReader.desk(context)
        check("ready", waitFor(20_000) { desk.read().access == Notices.Access.READY })
        // Whether this app can read the lock-screen settings the privacy rule uses (unreadable means the stricter rule).
        fun setting(name: String) = runCatching { android.provider.Settings.Secure.getInt(context.contentResolver, name).toString() }
            .getOrElse { "unreadable_" + it.javaClass.simpleName }
        report.putString("lock_show_setting", setting("lock_screen_show_notifications"))
        report.putString("lock_private_setting", setting("lock_screen_allow_private_notifications"))
        val lab = Notices.Query(app = "Task Lab")
        check("posted", waitFor(5_000) { desk.read(lab).notices.size >= 5 })
        val read = desk.read(lab)
        report.putInt("shown", read.notices.size)
        // Android adds an empty header of its own when it groups an app's notifications; Airhand still lists it.
        val written = read.notices.filter { it.title.isNotEmpty() || it.text.isNotEmpty() || it.messages.isNotEmpty() }
        val sent = written.filterNot { it.ongoing }
        check("three_sent_and_two_ongoing_behind_them", sent.size == 3 && written.drop(3).map { it.title }.toSet() == setOf("Lab upload", "Lab timer"))
        check("newest_first", sent.zipWithNext().all { (a, b) -> a.at >= b.at })
        val chat = read.notices.single { it.canReply }
        check("conversation", chat.conversation == "Ari Lane" && !chat.group)
        check("messages_in_order_with_sender", chat.messages.map { it.who to it.text } ==
            listOf("Ari Lane" to "Are you close?", "Ari Lane" to "Bring the blue bag"))
        check("mark_read_offered", chat.canMarkRead)
        val planner = Notices.forPlanner(read, System.currentTimeMillis())
        report.putInt("planner_chars", planner.length)
        check("how_far_and_how_long", " · ongoing · 62% done" in planner && Regex(" · ongoing · 1[45] min( \\d+ s)? left").containsMatchIn(planner))
        check("no_controls_or_system", desk.read(Notices.Query(limit = 30)).notices.none { it.identity.app in setOf("android", "com.android.systemui") && it.ongoing })
        check("code_withheld", read.notices.count { it.withheld } == 1 && !planner.contains("482913") &&
            planner.contains("Your Lab code is " + Notices.NUMBER_HIDDEN))
        check("filter_by_person", desk.read(Notices.Query(who = "Ari")).notices.map { it.id } == listOf(chat.id))

        val heard = mutableListOf<String>()
        val (reply, ms) = send(desk, chat, "On my way", heard)
        report.putString("reply_outcome", reply.outcome?.code ?: "none")
        report.putLong("reply_ms", ms)
        check("question_named_recipient_and_words", heard == listOf("Shall I send this to Ari Lane: “On my way”?"))
        check("stop_window_waited", ms >= 1_500)
        check("reply_shown_by_app", reply.outcome == Notices.Sent.SHOWN)
        val updated = desk.read(lab).notices.single { it.id == chat.id }
        check("update_keeps_id", updated.messages.lastOrNull()?.let { it.self && it.text == "On my way" } == true)

        check("mark_read", desk.markRead(chat.id) == "Marked as read.")
        check("read_clears", waitFor(5_000) { desk.read(lab).notices.none { it.id == chat.id } })
        val late = send(desk, chat, "Second reply", mutableListOf()).first
        report.putString("late_outcome", late.outcome?.code ?: "none")
        check("gone_nothing_sent", late.outcome == Notices.Sent.GONE)

        val mail = desk.read(lab).notices.single { it.title == "Team lunch" }
        check("mail_text", mail.text == "Moved to one o'clock in the small room")
        check("dismiss", desk.dismiss(mail.id) == "Dismissed.")
        check("dismiss_clears", waitFor(5_000) { desk.read(lab).notices.none { it.id == mail.id } })

        NoticeReader.switch(context, false)
        check("off_says_so", desk.read().access == Notices.Access.OFF)
    }
}
