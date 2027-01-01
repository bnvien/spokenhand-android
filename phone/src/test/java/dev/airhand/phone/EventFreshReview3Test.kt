package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** A timing hint may add foreign, but must preserve the name even on a foreign view. */
class EventFreshReview3Test {
    private val lab = "dev.airhand.lab"
    private val single = "com.google.android.apps.messaging"
    private val chat = AppNames.Entry("Lab Chat", lab, "$lab.ChatActivity")
    private val mail = AppNames.Entry("Lab Mail", lab, "$lab.MailActivity")
    private val messages = AppNames.Entry("Messages", single, "$single.Main")
    private val names = AppNames.names(listOf(chat, mail, messages)) { it }
    private val full = listOf(0, 0, 1000, 2000)
    private val at = 5_000L

    private fun window(id: Int, title: String = "", app: String = lab, focused: Boolean = false,
                       box: List<Int> = full, kind: String = "app", readable: Boolean = true) =
        RawWindow(kind, app, title, if (readable) RawNode("Button", text = "Open", bounds = box, clickable = true)
            else null, focused, box, id = id)

    private val front = window(3, focused = true, kind = "dialog")
    private val overMail = listOf(front, window(1, mail.label))
    private val overChat = listOf(front, window(1, chat.label))

    private fun label(app: String, activity: AppNames.Entry?) =
        AppNames.shown(names, app, activity?.takeIf { it.packageName == app }?.activity)
            ?: if (app == lab) "Task Lab" else if (app == single) "Messages" else app

    // Without the inputs about time.
    private fun baseline(stack: List<RawWindow>, shown: (String) -> String) =
        ScreenReader.summarizeWindow(stack, 1000, 2000, names, shown).first!!.view

    private fun read(stack: List<RawWindow>, event: Pair<String, Long>?, added: Long?, shown: (String) -> String) =
        ScreenReader.summarizeWindow(stack, 1000, 2000, names, shown, event = event,
            appeared = { if (it.id == 3) added else 900L }).first!!.view

    private fun stacks(): List<List<RawWindow>> {
        val base = window(1, mail.label, focused = true)
        val top = listOf(0, 0, 1000, 990)
        val bottom = listOf(0, 1010, 1000, 2000)
        val left = listOf(0, 0, 500, 2000)
        val right = listOf(500, 0, 1000, 2000)
        val other = window(2, messages.label, single)
        return buildList {
            add(overMail)
            add(overChat)
            add(listOf(front))
            add(listOf(front, other, window(1, chat.label)))
            add(listOf(front, window(2), window(1, mail.label)))
            add(listOf(front, window(2, readable = false), window(1, chat.label)))
            add(listOf(window(3, focused = true)))
            add(listOf(window(3, focused = true), window(1, chat.label, kind = "dialog")))
            add(listOf(window(3, app = single, focused = true, kind = "dialog"), other))
            add(listOf(window(3, app = "unknown", focused = true)))
            add(listOf(window(3, app = "", focused = true)))
            add(listOf(window(3, kind = "dialog"), base))
            add(listOf(window(3), window(1, chat.label)))
            add(listOf(window(2, readable = false, kind = "dialog"), window(3, focused = true)))
            for (title in listOf(mail.label, chat.label, "Delete?", " Lab Chat ", messages.label)) {
                add(listOf(window(3, title, focused = true), window(1, mail.label)))
                add(listOf(window(3, title, focused = true, kind = "dialog"), window(1, mail.label)))
            }
            for ((a, b) in listOf(top to bottom, left to right)) {
                add(listOf(window(3, focused = true, box = a, kind = "dialog"), window(1, mail.label, box = b)))
                add(listOf(window(3, box = a, kind = "dialog"), window(1, mail.label, focused = true, box = b)))
                add(listOf(window(3, focused = true, box = a), window(2, mail.label, box = b), window(1, chat.label, box = a)))
            }
            for (height in listOf(599, 600, 601, 1999)) {
                val box = listOf(0, 0, 1000, height)
                add(listOf(window(3, box = box, focused = true, kind = "dialog"), window(1, chat.label)))
                add(listOf(window(3, box = box, kind = "dialog"), base))
                add(listOf(window(3, chat.label, box = box, kind = "dialog"), base))
                add(listOf(window(3, app = single, box = box, kind = "dialog"), base))
            }
        }
    }

    @Test fun fixedEventsNeverRenameOrClearForeign() {
        val ages = listOf(-1000L, -1L, 0L, 1L, 299L, 300L, 301L, 999L, 1000L, 1001L, 1100L, 3000L)
        var checks = 0
        var added = 0
        var alreadyForeign = 0
        for ((index, stack) in stacks().withIndex()) for (activity in listOf(chat, mail, messages, null)) {
            val shown = { app: String -> label(app, activity) }
            val old = baseline(stack, shown)
            fun compare(eventAt: Long?, windowAt: Long?) {
                val event = if (activity == null || eventAt == null) null else activity.packageName to eventAt
                val now = read(stack, event, windowAt, shown)
                checks++
                if (old.foreign) alreadyForeign++ else if (now.foreign) added++
                if (old.app != now.app || old.appName != now.appName || old.foreign && !now.foreign ||
                    ((event == null || eventAt == 0L || windowAt == null || windowAt == 0L) && old.foreign != now.foreign))
                    fail("stack=$index activity=$activity event=$eventAt window=$windowAt " +
                        "${old.appName}/${old.foreign} -> ${now.appName}/${now.foreign}")
            }
            if (activity != null) for (age in ages) compare(at - age, at)
            for (eventAt in listOf(null, 0L, 1000L)) for (windowAt in listOf(null, 0L, at)) compare(eventAt, windowAt)
        }
        assertTrue(added > 0 && alreadyForeign > 0)
        println("$checks comparisons, $alreadyForeign already foreign, $added newly foreign")
    }

    @Test fun bothChangedExpectationsKeepTheEventNameAndHandOver() {
        for ((stack, activity) in listOf(overMail to chat, overChat to mail)) {
            val shown = { app: String -> label(app, activity) }
            val old = baseline(stack, shown)
            assertEquals(activity.label, old.appName)
            assertFalse(old.foreign)
            for (age in listOf(300L, 301L, 1000L, 1001L, 1100L, 4000L)) {
                val now = read(stack, lab to at - age, at, shown)
                assertEquals(old.appName, now.appName)
                assertEquals(age > 300L, now.foreign)
                if (now.foreign) assertFalse(PostDelete.lab(now))
            }
        }
    }

    @Test fun anActivityEventBetweenTwoNameLookupsMustNotRenameTheSameRead() {
        // PhoneHands.shown consults front() each time. The service can publish another
        // activity on the main thread while the agent thread summarizes these windows.
        fun changingLabel(): (String) -> String {
            var activity = chat
            return { app -> label(app, activity).also { activity = mail } }
        }
        val old = baseline(overMail, changingLabel())
        val now = read(overMail, lab to at - 1100, at, changingLabel())
        assertEquals("Lab Chat", old.appName)
        assertTrue(now.foreign)
        assertEquals(old.appName, now.appName)
    }
}
