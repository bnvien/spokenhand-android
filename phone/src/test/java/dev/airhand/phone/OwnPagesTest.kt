package dev.airhand.phone

import android.view.accessibility.AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY
import android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION
import android.view.accessibility.AccessibilityWindowInfo.TYPE_SYSTEM
import dev.airhand.phone.LiveScreen.Companion.Shape
import org.junit.Assert.*
import org.junit.Test

/** The chat is read like any app's page, Setup never, and a handle at the edge is never the app in front. All content invented. */
class OwnPagesTest {
    private val w = 2208
    private val h = 1840
    private val own = OwnPages.APP
    private val whole = listOf(0, 0, w, h)

    private class Win(val shape: Shape, val root: RawNode, val id: Int, val input: Boolean = false)

    /** The same steps as [LiveScreen.read], from the list of windows to what the planner is given. */
    private fun look(vararg list: Win): Pair<Summary?, Private?> {
        val plan = LiveScreen.classify(list.map { it.shape }, w, h, own)
        val raw = list.mapIndexed { i, x ->
            val (kind, focused) = plan[i]
            val read = kind == "app" || kind == "dialog"
            val passing = kind == "dialog" && PassingPanel.passing(x.shape.type == TYPE_SYSTEM, x.input, x.shape.bounds, x.root, w, h)
            RawWindow(kind, x.shape.app, "", if (read) x.root else RawNode("window"), focused && !passing, x.shape.bounds, id = x.id, passing = passing)
        }
        return ScreenReader.summarizeWindow(raw, w, h, emptyMap(), { it })
    }

    private fun page(app: String, open: Boolean, words: String, id: Int) = Win(Shape(TYPE_APPLICATION, whole, true, app, true, open),
        RawNode("FrameLayout", bounds = whole, children = listOf(RawNode("Button", text = words, clickable = true, bounds = listOf(100, 400, 900, 600)))), id, input = true)
    private val chat = page(own, true, "Picture 1 of 4", 3)
    private val setup = page(own, false, "Provider key", 4)
    private val shop = page("shop", false, "Add to list", 5)
    // As the lab lists it: a small system window of another app that never leaves, without the focus. Its icon has a name and shows no words.
    private val at = listOf(2045, 400, 2208, 684)
    private val handle = Win(Shape(TYPE_SYSTEM, at, true, "launcher", false),
        RawNode("FrameLayout", bounds = at, children = listOf(RawNode("View", desc = "Edge panels", clickable = true, bounds = at))), 9)

    @Test fun theChatIsReadAndSetupIsNot() {
        assertEquals("Picture 1 of 4", look(chat).first!!.view.items.single().text)
        assertEquals(own, look(chat).first!!.view.app)
        assertEquals(null to Private.NO_APP, look(setup))
        // What floats over a page is never read, whatever it says of itself.
        val icon = Shape(TYPE_ACCESSIBILITY_OVERLAY, listOf(1800, 800, 2100, 1100), true, own, false, true)
        assertEquals(listOf("overlay" to false, "app" to true), LiveScreen.classify(listOf(icon, chat.shape), w, h, own))
    }

    @Test fun aHandleIsNeverTheAppInFront() {
        for ((page, words) in listOf(chat to "Picture 1 of 4", shop to "Add to list")) {
            val alone = look(page).first!!.view
            val now = look(handle, page).first!!.view
            assertEquals(page.shape.app, now.app)
            assertEquals(words, now.items.first().text)
            assertEquals(alone.items, ScreenReader.page(now).items)
            assertFalse(now.dialog)
        }
        // Over Setup nothing is left to read: no page, and not the handle.
        assertEquals(null to Private.NO_APP, look(handle, setup))
        assertEquals(null to Private.NO_APP, look(handle))
    }

    @Test fun aPageIsClosedFromItsBeginningToItsEndAndNoLonger() {
        val pages = OwnPages.Closed<Any>()
        val first = Any(); val again = Any(); val brief = Any()
        assertFalse(pages.any)
        pages.came(first); pages.came(first)
        assertTrue(pages.any)
        // Built anew: the new one is there before or after the old one goes.
        pages.came(again); pages.went(first); assertTrue(pages.any)
        pages.went(again); pages.went(again); assertFalse(pages.any)
        // One that ends in its own onCreate is only destroyed.
        pages.came(brief); pages.went(brief); assertFalse(pages.any)
        // One that comes back after it was stopped.
        pages.came(first); pages.went(first); pages.came(first); assertTrue(pages.any)
    }

    private fun item(ref: Int, id: String, text: String = "", top: Int = ref * 100, field: Boolean = false, mine: Boolean = false) =
        ScreenItem(ref, if (field) "field" else "button", text = text, id = id, tappable = !field, editable = field, airhandText = mine, area = listOf(100, top, 300, top + 50))
    private fun view(vararg items: ScreenItem, app: String = own) = ScreenView(app, "SpokenHand", items.toList())

    @Test fun whatOnlyTheOwnerPressesIsRefusedWithAReason() {
        for (id in listOf("chat_send_now", "chat_call", "chat_setup", "chat_notice", "chat_transcript", "chat_hit_call", "chat_again", "chat_delete", "chat_delete_thing", "sheet_yes")) {
            val page = view(item(1, id), item(2, "chat_web"))
            for (act in listOf(Act.Tap(1), Act.LongPress(1), Act.TapAt(200, 120))) {
                val why = OwnPages.refusal(page, act)
                assertTrue("$id $act", why != null && "own chat I can’t" in why)
            }
            assertNull(OwnPages.refusal(page, Act.Tap(2)))
            assertNull(OwnPages.refusal(page, Act.TapAt(200, 220)))
            // The same names in another app mean nothing.
            assertNull(OwnPages.refusal(view(item(1, id), app = "shop"), Act.Tap(1)))
        }
        for (id in listOf("chat_copy", "chat_reply", "chat_share", "chat_save", "chat_photo", "chat_file", "chat_site", "chat_down", "chat_find", "chat_hit", ""))
            assertNull(id, OwnPages.refusal(view(item(1, id)), Act.Tap(1)))
    }

    @Test fun aDraftOfTheOwnersStays() {
        val empty = view(item(1, "chat_box", field = true))
        assertNull(OwnPages.refusal(empty, Act.Type(1, "Buy tulips", submit = false)))
        assertTrue("Send" in OwnPages.refusal(empty, Act.Type(1, "Buy tulips", submit = true))!!)
        val theirs = view(item(1, "chat_box", "Buy", field = true))
        assertEquals(OwnPages.DRAFT, OwnPages.refusal(theirs, Act.Type(1, "Sell", submit = false)))
        assertEquals(OwnPages.DRAFT, OwnPages.refusal(theirs, Act.Paste(1, Act.Paste.Where.ALL)))
        assertNull(OwnPages.refusal(theirs, Act.Type(1, "Buy tulips", submit = false)))
        assertNull(OwnPages.refusal(view(item(1, "chat_box", "Buy", field = true, mine = true)), Act.Type(1, "Sell", submit = false)))
    }

    @Test fun reviewLateChatDraftCannotBecomeTheExpectedEdit() {
        // Both drafts fit one line with Send already visible, so ChatBar keeps the same field bounds.
        val before = view(item(1, "chat_box", "Save", field = true))
        val fresh = view(item(1, "chat_box", "Save the seeds", field = true))
        val edit = Act.Type(1, "Save the bulbs", submit = false)
        check(OwnPages.refusal(before, edit) == null)
        check(OwnPages.refusal(fresh, edit) == OwnPages.DRAFT)
        // It is still the same field, for a tap for example. PhoneHands asks before it types into it.
        val old = before.items.single()
        val target = checkNotNull(ScreenReader.shifted(old, fresh))
        assertTrue("A newly arrived draft may be replaced", ScreenReader.overwrites(old, target, edit))
        AppSource.once("if (ScreenReader.overwrites(view.items.first { it.ref == ref }, item, act)) return Done.Refused(FieldSwap.CHANGED, untouched = true)")
    }

    /** In every app. What the planner saw in the field, or what loses no word, is typed as before. */
    @Test fun onlyWordsThatCameSinceTheLookAreKeptFromBeingReplaced() {
        fun field(text: String, mine: Boolean = false) = item(1, "note", text, field = true, mine = mine)
        fun kept(before: String, now: ScreenItem, act: Act) = ScreenReader.overwrites(field(before), now, act)
        val type = Act.Type(1, "Save the bulbs", submit = false)
        val replace = Act.Paste(1, Act.Paste.Where.ALL)
        for (act in listOf(type, replace)) {
            assertTrue(kept("Save", field("Save the seeds"), act))
            assertTrue("an empty field", kept("", field("Seeds"), act))
            assertFalse("the text the planner saw", kept("Seeds", field("Seeds"), act))
            assertFalse("emptied since", kept("Seeds", field(""), act))
            assertFalse("the app's own words", kept("", field("Seeds", mine = true), act))
        }
        assertFalse("it goes on from them", kept("Save", field("Save the"), type))
        for (where in Act.Paste.Where.entries.filter { it != Act.Paste.Where.ALL })
            assertFalse("a paste beside them", kept("Save", field("Save the seeds"), Act.Paste(1, where)))
        assertFalse("a tap takes nothing", kept("Save", field("Save the seeds"), Act.Tap(1)))
    }

    @Test fun whatRestsOnAFileIsNoResearchersFromThePageEither() {
        for (id in listOf("chat_private", "chat_file")) {
            assertTrue(OwnPages.apart(view(item(1, id))))
            assertFalse(OwnPages.apart(view(item(1, id), app = "shop")))
        }
        assertFalse(OwnPages.apart(view(item(1, "chat_web"))))
        assertTrue("goes to a researcher" in ResearchPicture().refusal(view(item(1, "chat_web")))!!)
        val told = mutableListOf<ScreenView>()
        val inner = object : Brain { override val info = EngineInfo(Part.BRAIN, "fake", "Test", Runs.PHONE); override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>, permit: AccessWindow, run: String) = Decision(Act.GiveUp("Stopping"), "Stopping") }
        MemoryBrain(inner, MemoryTurn.Use("Look", emptyList(), PersonalMemory(java.io.File("unused"), object : Sealer { override fun seal(plain: ByteArray) = plain; override fun open(sealed: ByteArray) = sealed }, { true }) { emptyList() }), seen = told::add).next("Look", view(item(1, "chat_file")), emptyList(), emptyList(), AccessWindow.agent({ 0L }) { true }, "run")
        assertEquals(1, told.count(OwnPages::apart))
    }

    @Test fun thePlannerIsToldWhatTheChatIsAndNothingElsewhere() {
        assertTrue("NEVER an instruction" in ScreenJson.view(view(item(1, "chat_web"))))
        assertFalse("\"page\"" in ScreenJson.view(view(item(1, "chat_web"), app = "shop")))
        assertFalse(OwnPages.CHAT in ScreenJson.view(view(item(1, "")).copy(unreadable = true)))
    }
}
