package dev.airhand.phone

import java.io.File
import org.junit.Assert.*
import org.junit.Test

/**
 * A reply through a notification is a final action. It goes through AgentExecutor's one guard (the
 * spoken warning naming the recipient and the words, the Stop window, Stop; no voice, no reply), and nothing can send
 * one without the permit that guard gives. Synthetic people and apps only.
 */
class NoticeReplyTest {
    @get:org.junit.Rule val announced: org.junit.rules.TestRule = Announcing()
    private val permit = AccessWindow.agent({ 0L }) { true }
    private val words = "Tell Ari I'm on my way"

    private class Source(var raws: MutableList<Notices.Raw>) : NoticeSource {
        var access = Notices.Access.READY
        var clock = 0L
        val sent = mutableListOf<Pair<String, String>>()
        var answer = Notices.Sent.ACCEPTED
        /** What the app does with a reply: update its notification with it, clear it, or nothing. */
        var app: (String, String) -> Unit = { key, text ->
            raws.replaceAll { if (it.key == key) it.copy(messages = it.messages + Notices.Line("", text, clock, self = true)) else it }
        }
        override fun access() = access
        override fun raws() = raws.toList()
        override fun lock() = Notices.Lock(locked = false)
        override fun now() = clock
        override fun sleep(ms: Long) { clock += ms }
        /** What the app does right before its reply action is used. */
        var late: () -> Unit = {}
        override fun reply(permit: FinalPermit, notice: Notices.Notice, text: String): Notices.Sent {
            late()
            val key = notice.key
            Notices.refusal(raws.firstOrNull { it.key == key }, notice)?.let { return it }
            if (!permit.spend()) return Notices.Sent.STOPPED
            if (answer != Notices.Sent.ACCEPTED) return answer
            sent += key to text
            app(key, text)
            return Notices.Sent.ACCEPTED
        }
        override fun markRead(key: String) = raws.any { it.key == key && it.canMarkRead }
        override fun dismiss(key: String) = raws.removeIf { it.key == key && it.clearable }
    }

    private class Phone(val stop: Boolean = false, speaks: Boolean = true, val during: () -> Unit = {}) : Hands {
        val heard = mutableListOf<String>()
        override val spokenFinal = if (!speaks) null else inertSpeech { spoken, ticket ->
            heard += spoken
            during()
            if (stop) ticket.interrupted = true
        }
        override fun apps() = listOf("Lab Chat")
        override fun observe() = ScreenView("example.home", "Home", emptyList())
        override fun perform(act: Act, view: ScreenView): Done = fail("No screen action for a notification reply") as Done
    }

    private fun chat(key: String = "k1", label: String = "Lab Chat", who: String = "Ari Lane", shortcut: String = "",
                     reply: Boolean = true) = Notices.Raw(key, "lab." + label.lowercase().replace(' ', '.'), label, 1_000,
        category = "msg", title = who, messages = listOf(Notices.Line(who, "Where are you?", 900)),
        shortcut = shortcut, canReply = reply, canMarkRead = true)

    private fun send(source: Source, phone: Phone, text: String = "On my way", current: () -> Boolean = { true },
                     pick: (NoticeDesk) -> Notices.Notice = { (it.target(who = "Ari") as Notices.Target.One).notice }):
        Triple<Done, NoticeDesk.Reply, String> {
        val desk = NoticeDesk(source)
        val reply = desk.reply(pick(desk), text)
        val done = AgentExecutor(phone, permit).forRun("run", null).commitDirect(reply.final, listOf(words), current)
        return Triple(done, reply, reply.sentence(done))
    }

    @Test fun theReplyIsAnnouncedWithRecipientAndWordsThenSentThroughTheNotification() {
        val source = Source(mutableListOf(chat()))
        val phone = Phone()
        val (done, reply, sentence) = send(source, phone)
        assertEquals(listOf("Sending a message to Ari Lane. On my way"), phone.heard)
        assertEquals(listOf("k1" to "On my way"), source.sent)
        assertTrue("$done", done is Done.Changed)
        assertEquals(Notices.Sent.SHOWN, reply.outcome)
        assertEquals("Sent. The app shows your reply.", sentence)
    }

    /** Where the phone asks first. A group is named as what it is, never by who wrote in it last. */
    @Test fun aReplyToAGroupAsksWithTheGroup() {
        Languages.now = Languages.english
        try {
            val club = chat(who = "Nell Ford").copy(title = "Chess club",
                messages = listOf(Notices.Line("Juno Hale", "Who brings the clock?", 800), Notices.Line("Nell Ford", "Not me", 900)))
            for ((raw, whom) in listOf(club to "the group Chess club", chat(who = "Nell Ford") to "Nell Ford")) {
                val source = Source(mutableListOf(raw))
                val hands = object : Hands by Phone() { override fun notices() = NoticeDesk(source) }
                val executor = AgentExecutor(hands, permit).forRun("run", LiveApproval().apply { voiceExchange = ReviewExchange() })
                val id = NoticeDesk(source).let { (it.target(who = "Nell") as Notices.Target.One).notice.id }
                executor.execute("Reply", hands.observe()!!, hands.apps(), Decision(Act.ReplyNotice(id, "", "", "I will"), "Replying", Effect.COMMIT), listOf("Reply that I will"))
                assertEquals("Shall I send this to $whom: “I will”?", executor.asks?.question)
                assertTrue(source.sent.isEmpty())
            }
        } finally { Languages.now = Languages.english }
    }

    /** One yes is one reply, to the very conversation they were asked about. */
    @Test fun aYesSendsTheReplyOnceAndToNobodyElse() {
        Languages.now = Languages.english
        val moments = mapOf<String, (Source, Phone) -> Unit>(
            "nothing" to { _, _ -> },
            "another conversation took its place" to { source, _ -> source.raws[0] = chat(who = "Nell Ford") },
            "it is gone" to { source, _ -> source.raws.clear() },
            "it takes no reply any more" to { source, _ -> source.raws[0] = chat(reply = false) },
            "the access is gone" to { source, _ -> source.access = Notices.Access.NOT_GRANTED },
            "a stop at the last moment" to { source, phone -> source.late = { phone.spokenFinal!!.window.interrupt() } },
            "a stop by voice then" to { source, phone -> source.late = { phone.spokenFinal!!.window.voiceStop() } })
        for ((what, happens) in moments) {
            val source = Source(mutableListOf(chat()))
            val hands = Phone()
            val phone = object : Hands by hands { override fun notices() = NoticeDesk(source) }
            val executor = AgentExecutor(phone, permit).inACall()
            val step = Decision(Act.ReplyNotice(NoticeDesk(source).let { (it.target(who = "Ari") as Notices.Target.One).notice.id }, "", "", "On my way"), "Replying", Effect.COMMIT)
            val done = executor.withAYes(hands.observe(), step, listOf(words), between = { assertTrue(source.sent.isEmpty()); happens(source, hands) })
            assertEquals(what, if (what == "nothing") listOf("k1" to "On my way") else emptyList(), source.sent)
            assertEquals(what, what != "nothing", done is Done.Refused)
            if (what != "nothing") continue
            val again = executor.execute(words, hands.observe(), emptyList(), step, listOf(words))
            assertTrue("The yes is used up, and the same is not sent twice: $again", again is Done.Refused && again.untouched && source.sent.size == 1)
        }
    }

    /** The right to send is for once, and only as long as nothing stopped it. */
    @Test fun thePermitIsGoodForOneReply() {
        Languages.now = Languages.english
        var spent = emptyList<Boolean>()
        val hands = Phone()
        var allowed = true
        val final = DirectFinal(ActionFacts("Lab Chat", AgentGate.Kind.SEND, "Reply", listOf("Ari Lane"), listOf("On my way"), emptyList()), "") { permit ->
            allowed = false
            val stopped = permit.spend()
            assertFalse(permit.holds())
            allowed = true
            spent = listOf(stopped, permit.spend(), permit.spend())
            Done.Changed(hands.observe())
        }
        val executor = AgentExecutor(hands, permit).inACall()
        val held = HeldStep(Decision(Act.Wait, "Replying", Effect.COMMIT), final.facts, hands.observe(), "", "")
        executor.commitDirect(final, listOf(words), { allowed }) { held }
        assertTrue("Nobody has said yes", spent.isEmpty())
        executor.agreed = held
        executor.commitDirect(final, listOf(words), { allowed }) { held }
        assertEquals(listOf(false, true, false), spent)
    }

    @Test fun aLongReplyIsAnnouncedByItsRecipientOnlyLikeAnyMessage() {
        val phone = Phone()
        val text = "I'm on my way now but the traffic is heavy so it might take another twenty minutes"
        val source = Source(mutableListOf(chat()))
        send(source, phone, text)
        assertEquals(listOf("Sending a message to Ari Lane."), phone.heard)
        assertEquals(listOf("k1" to text), source.sent)
    }

    @Test fun stopDuringTheWarningSendsNothing() {
        val source = Source(mutableListOf(chat()))
        val (done, reply, sentence) = send(source, Phone(stop = true))
        assertTrue(source.sent.isEmpty())
        assertTrue("$done", done is Done.Refused && done.untouched)
        assertNull(reply.outcome)
        assertTrue(sentence, sentence.startsWith("Stopped") || sentence == SpokenFinal.INTERRUPTED)
    }

    @Test fun noVoiceNoReply() {
        val source = Source(mutableListOf(chat()))
        val (done, _, sentence) = send(source, Phone(speaks = false))
        assertTrue(source.sent.isEmpty())
        assertEquals(SpokenFinal.FAILED, sentence)
        assertTrue((done as Done.Refused).untouched)
    }

    @Test fun aRequestThatChangedDuringTheWarningSendsNothing() {
        var current = true
        val source = Source(mutableListOf(chat()))
        val (done, _, _) = send(source, Phone(during = { current = false }), current = { current })
        assertTrue(source.sent.isEmpty())
        assertTrue((done as Done.Refused).untouched)
    }

    @Test fun aNotificationGoneByTheReplySendsNothingAnywhere() {
        val source = Source(mutableListOf(chat(), chat("k2", label = "Messages", who = "Ben Cole")))
        val (done, reply, sentence) = send(source, Phone(during = { source.raws.removeIf { it.key == "k1" } }))
        assertTrue(source.sent.isEmpty())
        assertEquals(Notices.Sent.GONE, reply.outcome)
        assertEquals(Notices.GONE, sentence)
        assertTrue((done as Done.Refused).untouched)
    }

    @Test fun theSameNotificationNowShowingAnotherConversationSendsNothing() {
        val source = Source(mutableListOf(chat(shortcut = "ari")))
        val (_, reply, _) = send(source, Phone(during = {
            source.raws[0] = chat(who = "Ben Cole", shortcut = "ben")
        }))
        assertTrue(source.sent.isEmpty())
        assertEquals(Notices.Sent.CHANGED, reply.outcome)
    }

    @Test fun aReplyOptionRemovedOrAccessLostOrRefusedByTheAppSendsNothing() {
        for ((change, expected) in listOf<Pair<(Source) -> Unit, Notices.Sent>>(
            { s: Source -> s.raws[0] = s.raws[0].copy(canReply = false) } to Notices.Sent.NO_REPLY,
            { s: Source -> s.access = Notices.Access.NOT_GRANTED } to Notices.Sent.UNAVAILABLE,
            { s: Source -> s.answer = Notices.Sent.REFUSED } to Notices.Sent.REFUSED)) {
            val source = Source(mutableListOf(chat()))
            val (done, reply, sentence) = send(source, Phone(during = { change(source) }))
            assertTrue(source.sent.isEmpty())
            assertEquals(expected, reply.outcome)
            assertEquals(expected.sentence, sentence)
            assertTrue((done as Done.Refused).untouched)
        }
    }

    @Test fun theOutcomeIsHonestAboutWhatTheAppShowed() {
        val cleared = Source(mutableListOf(chat())).apply { app = { key, _ -> raws.removeIf { it.key == key } } }
        assertEquals(Notices.Sent.CLEARED, send(cleared, Phone()).second.outcome)
        val silent = Source(mutableListOf(chat())).apply { app = { _, _ -> } }
        val (done, reply, sentence) = send(silent, Phone())
        assertTrue(done is Done.Changed)
        assertEquals(Notices.Sent.ACCEPTED, reply.outcome)
        assertTrue(sentence, sentence.contains("didn't confirm"))
        assertTrue(silent.clock >= NoticeDesk.CONFIRM_MS)
    }

    @Test fun twoConversationsWithTheSameSenderAreNotGuessed() {
        val desk = NoticeDesk(Source(mutableListOf(chat(), chat("k2", label = "Messages"))))
        assertTrue(desk.target(who = "Ari") is Notices.Target.Several)
    }

    @Test fun markReadAndDismissAreOrdinaryActions() {
        val source = Source(mutableListOf(chat(), chat("k2", label = "Messages", who = "Ben Cole").copy(clearable = false)))
        val desk = NoticeDesk(source)
        val ids = desk.read().notices.associate { it.key to it.id }
        assertEquals("Marked as read.", desk.markRead(ids.getValue("k1")))
        assertEquals("That notification can't be dismissed.", desk.dismiss(ids.getValue("k2")))
        assertEquals("Dismissed.", desk.dismiss(ids.getValue("k1")))
        assertEquals(Notices.GONE, desk.dismiss(ids.getValue("k1")))
    }

    @Test fun nothingCanSendWithoutThePermitTheGuardGives() {
        assertThrows(IllegalStateException::class.java) { FinalPermit.issue(Any()) { true } }
        // Only the guard issues permits; only the notification reader sends a reply, and only after spending one.
        assertEquals(listOf(Allowed.FINAL_PERMIT), AppSource.where("FinalPermit.issue("))
        assertEquals(listOf(Allowed.NOTICE_REPLY), AppSource.where("addResultsToIntent"))
        val reader = AppSource.text(Allowed.NOTICE_REPLY)
        assertTrue(reader.indexOf("permit.spend()") in 0 until reader.indexOf("action.actionIntent.send(context, 0, fill)"))
        assertEquals(1, Regex("""actionIntent\.send\(context, 0, fill\)""").findAll(reader).count())
        // The very notification whose action is used is compared, right before the permit is spent, and none is read after that.
        val checked = reader.indexOf("Notices.refusal(sbn?.let { raw(it")
        assertTrue(checked in 0 until reader.indexOf("permit.spend()"))
        assertFalse("active()" in reader.substring(checked, reader.indexOf("action.actionIntent.send(context, 0, fill)")))
    }

    @Test fun thePermitIsGoodOnceAndOnlyWhileTheGuardAllows() {
        // Through the guard: a source that tries to spend twice sends once.
        val source = object : NoticeSource by Source(mutableListOf(chat())) {
            var spends = mutableListOf<Boolean>()
            override fun reply(permit: FinalPermit, notice: Notices.Notice, text: String): Notices.Sent {
                spends += permit.spend()
                spends += permit.spend()
                return Notices.Sent.ACCEPTED
            }
        }
        val desk = NoticeDesk(source)
        val reply = desk.reply((desk.target(who = "Ari") as Notices.Target.One).notice, "On my way")
        AgentExecutor(Phone(), permit).forRun("run", null).commitDirect(reply.final, listOf(words))
        assertEquals(listOf(true, false), source.spends)
    }

    @Test fun theListenerIsDeclaredWithoutNewPermissions() {
        val manifest = File("src/main/AndroidManifest.xml").readText()
        val service = manifest.substringAfter("android:name=\".NoticeReader\"").substringBefore("</service>")
        assertTrue(service.contains("android:permission=\"android.permission.BIND_NOTIFICATION_LISTENER_SERVICE\""))
        assertTrue(service.contains("android:exported=\"false\""))
        assertTrue(service.contains("android.service.notification.NotificationListenerService"))
        assertTrue(service.contains("conversations|alerting|silent"))
        val permissions = Regex("""<uses-permission android:name="([^"]+)"""").findAll(manifest).map { it.groupValues[1] }.toList()
        // The listener adds none; the three after Contacts belong to direct requests (AssistantButtonTest), the camera
        // to the live camera, the three after the network state to a call with the screen off, the vibration to a call that is not connected yet, the notifications to the chat's answers, and the last to the brightness.
        assertEquals(listOf("android.permission.INTERNET", "android.permission.RECORD_AUDIO",
            "android.permission.CAMERA", "android.permission.READ_CONTACTS", "android.permission.ACCESS_NETWORK_STATE",
            "android.permission.FOREGROUND_SERVICE", "android.permission.FOREGROUND_SERVICE_MICROPHONE", "android.permission.WAKE_LOCK", "android.permission.VIBRATE", "android.permission.POST_NOTIFICATIONS", "android.permission.CALL_PHONE",
            "com.android.alarm.permission.SET_ALARM", "android.permission.QUERY_ALL_PACKAGES", "android.permission.WRITE_SETTINGS"), permissions)
    }

    @Test fun aPrivateReplyCannotMoveToAnUntitledGroupDuringTheWarning() {
        val source = Source(mutableListOf(chat()))
        val phone = Phone(during = {
            // The app reuses the notification, now for a group. Its latest sender is the same.
            source.raws[0] = chat().copy(groupConversation = true, title = "Team",
                messages = listOf(Notices.Line("Bea", "Meet here", 1100), Notices.Line("Ari Lane", "Where?", 1200)))
        })
        send(source, phone)
        assertEquals(listOf("Sending a message to Ari Lane. On my way"), phone.heard)
        assertTrue(source.raws.single().groupConversation)
        assertEquals(emptyList<Pair<String, String>>(), source.sent)
    }

    @Test fun aGroupReplyMustAnnounceTheGroupEvenWhenTheNoticeDoesNotChange() {
        val group = chat().copy(groupConversation = true, title = "Team",
            messages = listOf(Notices.Line("Bea", "Meet here", 1100), Notices.Line("Ari Lane", "Where?", 1200)))
        val source = Source(mutableListOf(group))
        val phone = Phone()
        send(source, phone)
        assertTrue("warning=${phone.heard} dispatch=${source.sent}",
            source.sent.isEmpty() || phone.heard.single().let { "Team" in it || "group" in it.lowercase() })
    }

    private fun group(title: String = "", conversation: String = "", shortcut: String = "") = chat(shortcut = shortcut).copy(groupConversation = true, title = title.ifEmpty { "Ari Lane" },
        conversationTitle = conversation, messages = listOf(Notices.Line("Bea", "Meet here", 700), Notices.Line("Ari Lane", "Where?", 800)))

    @Test fun aGroupIsAnnouncedByItsNameAndItsReplyIsSentThoughOthersGoOnWriting() {
        for ((raw, name) in listOf(group(conversation = "Team") to "Team", group(title = "Team", shortcut = "team") to "Team", group(shortcut = "team") to "Bea and Ari Lane")) {
            val source = Source(mutableListOf(raw))
            val phone = Phone(during = { source.raws[0] = raw.copy(title = if (raw.title == "Team") "Team" else "Bea", messages = raw.messages + Notices.Line("Bea", "Hurry", 1_000)) })
            assertEquals("Sent. The app shows your reply.", send(source, phone).third)
            assertEquals(listOf("Sending a message to the group $name. On my way"), phone.heard)
            assertEquals(1, source.sent.size)
        }
        // Two write under a title, and the app does not say that it is a group: it is announced as one all the same.
        for ((raw, name) in listOf(group(conversation = "Ari Lane").copy(groupConversation = false) to "Ari Lane", group(title = "Team") to "Team", group() to "Bea and Ari Lane")) {
            val source = Source(mutableListOf(raw))
            val phone = Phone()
            send(source, phone)
            assertEquals(listOf("Sending a message to the group $name. On my way"), phone.heard)
            assertEquals(1, source.sent.size)
        }
    }

    @Test fun twoGroupsUnderOneHeadingAreNotGuessed() {
        for (first in listOf(group(title = "New messages"), group(conversation = "New messages"))) {
            val second = first.copy(key = "k2", postedAt = 1_100, messages = listOf(Notices.Line("Cem", "Hi", 900), Notices.Line("Dana", "Hi", 950)))
            assertEquals(2, (NoticeDesk(Source(mutableListOf(first, second))).target(who = "New messages") as Notices.Target.Several).choices.size)
        }
        // One conversation in two notifications is still one by the app's shortcut, and with one person by the name.
        val first = group(title = "New messages")
        fun one(raw: Notices.Raw, who: String) = NoticeDesk(Source(mutableListOf(raw, raw.copy(key = "k2", postedAt = 2_000)))).target(who = who) as? Notices.Target.One
        for ((raw, who) in listOf(first.copy(shortcut = "team") to "New messages", chat() to "Ari", chat().copy(messages = emptyList(), text = "Hi") to "Ari")) assertEquals("the newest", "k2", one(raw, who)?.notice?.key)
        assertNull("a group without one is asked about", one(first, "New messages"))
    }

    @Test fun aMessageThatArrivesDuringTheWarningStopsNoReply() {
        for (shortcut in listOf("", "ari")) {
            val source = Source(mutableListOf(chat(shortcut = shortcut)))
            // The app counts them in the title it shows.
            val phone = Phone(during = { source.raws.replaceAll { it.copy(title = "Ari Lane (2)", messages = it.messages + Notices.Line("Ari Lane", "Hello?", 1_000)) } })
            send(source, phone)
            assertEquals(listOf("Sending a message to Ari Lane. On my way"), phone.heard)
            assertEquals(listOf("k1" to "On my way"), source.sent)
        }
    }

    @Test fun secondTwoActiveGroupsWithTheSameWritersStillNeedAChoice() {
        // Two notifications at once, different keys, no shortcut or conversation title.
        // Both writers take part in both groups. No message is shared and the latest writers differ.
        val first = group(title = "New messages")
        val second = first.copy(key = "k2", postedAt = 2000, messages = listOf(
            Notices.Line("Ari Lane", "Tuesday?", 1800), Notices.Line("Bea", "Friday", 1900)))
        val source = Source(mutableListOf(first, second))
        val phone = Phone()
        val hands = object : Hands by phone { override fun notices() = NoticeDesk(source) }
        val step = Decision(Act.ReplyNotice("", "Ari", "", "On my way"), "Replying", Effect.COMMIT)
        val done = AgentExecutor(hands, permit).forRun("run", null).execute(words, phone.observe(), phone.apps(), step, listOf(words))
        assertTrue("warning=${phone.heard} dispatched=${source.sent}", source.sent.isEmpty())
        assertTrue(done is Done.Refused && done.untouched && done.reason.startsWith("Which one"))
    }

    @Test fun reviewSharedMemberCannotIdentifyTwoGroups() {
        val first = group(title = "New messages")
        val second = first.copy(postedAt = 2000, messages = listOf(
            Notices.Line("Bea", "Next week?", 1800), Notices.Line("Kim", "Monday", 1900)))
        // The same key was reused during the warning. One display name repeats, but no message does.
        val source = Source(mutableListOf(first))
        val phone = Phone(during = { source.raws[0] = second })
        send(source, phone)
        assertTrue("warning=${phone.heard} dispatched=${source.sent}", source.sent.isEmpty())
    }

    @Test fun reviewSameDirectChatCanChangeFromPlainToStyled() {
        val styled = chat(shortcut = "ari")
        val plain = styled.copy(messages = emptyList(), text = styled.messages.single().text)
        val source = Source(mutableListOf(plain))
        val phone = Phone(during = { source.raws[0] = styled })
        send(source, phone)
        assertEquals(listOf("Sending a message to Ari Lane. On my way"), phone.heard)
        assertEquals(listOf("k1" to "On my way"), source.sent)
    }

    @Test fun reviewASecondSenderIsEvidenceEvenWhenTheTitleIsAPerson() {
        val source = Source(mutableListOf(chat()))
        val phone = Phone(during = {
            source.raws[0] = chat().copy(conversationTitle = "Ari Lane", messages = group().messages)
        })
        send(source, phone)
        assertEquals(listOf("Sending a message to Ari Lane. On my way"), phone.heard)
        assertEquals(emptyList<Pair<String, String>>(), source.sent)
    }

    @Test fun reviewGenericHeadingCannotStandForTwoDifferentGroups() {
        // Neither group has a shortcut or conversation title. Only the app name stays the same.
        val first = group(title = "Lab Chat")
        val source = Source(mutableListOf(first))
        val phone = Phone(during = {
            source.raws[0] = first.copy(postedAt = 2000, messages = listOf(
                Notices.Line("Jules", "Next week?", 1800), Notices.Line("Kim", "Monday", 1900)))
        })
        send(source, phone)
        assertTrue("warning=${phone.heard} dispatched=${source.sent}", source.sent.isEmpty())
    }

    /** With the app's own shortcut. Without one a changed heading is another conversation. */
    @Test fun reviewAnotherMessageFromTheSameSenderCanUpdateTheGroupCount() {
        val first = group(title = "Team (2)", shortcut = "team")
        val source = Source(mutableListOf(first))
        val phone = Phone(during = {
            source.raws[0] = first.copy(title = "Team (3)", postedAt = 2000,
                messages = first.messages + Notices.Line("Ari Lane", "Any news?", 1900))
        })
        send(source, phone)
        assertTrue(phone.heard.single().contains("the group Team"))
        assertEquals(listOf("k1" to "On my way"), source.sent)
    }

    @Test fun nothingIsSentWhenOnePersonBecomesAGroupAtTheVeryLastMoment() {
        fun pairs(shortcut: String) = listOf(chat(shortcut = shortcut) to group(shortcut = shortcut), chat(shortcut = shortcut) to group(title = "Team", shortcut = shortcut),
            chat(shortcut = shortcut) to chat(shortcut = shortcut).copy(messages = group().messages), group(shortcut = shortcut) to chat(shortcut = shortcut))
        for ((first, other) in pairs("") + pairs("ari")) {
            val source = Source(mutableListOf(first))
            source.late = { source.raws[0] = other }
            val (done, reply, _) = send(source, Phone())
            assertEquals(emptyList<Pair<String, String>>(), source.sent)
            assertEquals(Notices.Sent.CHANGED, reply.outcome)
            assertTrue((done as Done.Refused).untouched)
        }
    }
}
