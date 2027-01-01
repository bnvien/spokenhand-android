package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** An app that forbids pictures, such as a bank's: its items go to the planner without one, and nothing of it to the voice. */
class ForbiddenPictureTest {
    private val bank = ScreenView("fixture.bank", "Lab Bank", listOf(ScreenItem(1, "heading", "Everyday account"), ScreenItem(2, "text", "Balance 412 credits"),
        ScreenItem(3, "field", "", hint = "Password", editable = true, secret = true), ScreenItem(4, "button", "Next", tappable = true, area = listOf(0, 800, 300, 900))),
        window = "fixture.bank#7", unshown = true, imageBlock = PictureBlock.REFUSED)
    private val open = bank.copy(items = bank.items.filter { !it.secret })
    private val shop = ScreenView("fixture.shop", "Lab Shop", listOf(ScreenItem(1, "heading", "Kettles")), window = "fixture.shop#8")

    @Test fun thePlannerWorksWithTheItems() {
        val asked = mutableListOf<ScreenView>()
        val acts = mutableListOf<Act>()
        val hands = object : Hands {
            override fun apps() = listOf("Lab Bank")
            override fun observe() = open
            override fun perform(act: Act, view: ScreenView): Done { acts += act; return Done.Changed(open.copy(items = open.items + ScreenItem(9, "text", "More"))) }
        }
        val brain = object : Brain {
            override val info = EngineInfo(Part.BRAIN, "fake", "Fake", runs = Runs.PHONE)
            override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>, permit: AccessWindow, run: String): Decision {
                asked += view
                return if (asked.size == 1) Decision(Act.Tap(4), "Looking") else Decision(Act.Finish("412 credits.", ""), "Done")
            }
        }
        val result = AgentLoop(brain, hands, AccessWindow.agent({ 0L }) { true }).start("What is my balance in Lab Bank", "one")
        assertEquals(AgentState.FINISH, result.state)
        assertEquals(listOf<Act>(Act.Tap(4)), acts)
        assertTrue(asked.all { it.picture == null })
        val said = LineWire.opening("x", "now", asked.first(), emptyList(), emptyList())
        assertTrue(said, "Balance 412 credits" in said && PictureBlock.REFUSED.note in said && "None: this page may not be pictured." in said)
    }

    @Test fun noPictureComesFromAnywhereElse() {
        val area = Act.LookCloser(0, 0, 500, 500)
        assertNotNull(CloserLook.refusal(open, area))
        assertNotNull(ResearchPicture.SCREEN.let { CloserLook.refusal(open, it) })
        val drawn = open.copy(image = byteArrayOf(1, 2, 3))
        assertNull("Not even one that is there by mistake", drawn.picture)
        assertNull(drawn.comparable())
    }

    @Test fun theVoiceIsToldNothingOfItByItself() {
        // When a call opens and when the owner begins to speak.
        for (view in listOf(open, open.copy(unshown = false), open.copy(imageBlock = null), open.copy(imageBlock = PictureBlock.UNKNOWN)))
            PhoneNow.of(view).let { assertEquals(listOf(null, PhoneNow.HIDDEN, null), listOf(it.about, it.brief, it.more)) }
        // While a task runs, also after a light look, whose view has no picture and no word about one.
        val told = mutableListOf<PhoneNow.Facts>()
        val log = object : WorkLog {
            override fun noted(facts: String) = Unit
            override fun seen(view: ScreenView) = Unit
            override fun gathering(app: String) = true
            override fun failed(way: String) = Unit
        }
        val now = PhoneNow(log, { false }) { told += it }
        now.seen(shop)
        now.seen(open.copy(imageBlock = null))
        now.noted("The balance is 412 credits")
        now.doing("Checking the account")
        now.seen(open)
        assertEquals(PhoneNow.HIDDEN, told.last().brief)
        assertTrue(told.none { all -> listOfNotNull(all.about, all.brief, all.more).any { "412" in it || "Everyday" in it || "Lab Bank" in it } })
        // A page that may be pictured is told as before, and nothing of the other comes along.
        now.seen(shop)
        assertTrue("Kettles" in told.last().brief && "412" !in told.last().brief)
    }

    @Test fun aWindowCountsAsOpenOnlyOnceAndroidGaveAPictureOfIt() {
        val proof = WindowProof()
        assertFalse(proof.open(listOf(1)))
        assertFalse(proof.open(emptyList()))
        proof.given(1)
        proof.refused(2)
        assertTrue(proof.open(listOf(1)))
        assertFalse("Beside it on a split screen", proof.open(listOf(1, 2)))
        // An app can forbid it later, and allow it again.
        proof.refused(1)
        assertFalse(proof.open(listOf(1)))
        proof.given(1)
        assertTrue(proof.open(listOf(1)))
        for (id in 100..300) proof.given(id)
        assertFalse(proof.open(listOf(1)))
    }

    /** After the join with the pictures in which a private field is painted black: neither opens the other. */
    @Test fun aPrivateFieldOnSuchAPageStaysUnreadAndNoBlackPictureTakesItsPlace() {
        val black = FrameStamp(1, intArrayOf(1), black = listOf(listOf(0, 0, 1000, 1000)))
        val fields = bank.copy(items = bank.items.map { if (it.secret) it.copy(area = listOf(0, 400, 1000, 480)) else it }, image = byteArrayOf(1, 2, 3), frame = black)
        assertTrue("The field itself would be covered", fields.blackened)
        assertNull(fields.picture)
        assertNull(fields.comparable())
        assertEquals(PictureBlock.REFUSED, fields.pictureBlock)
        for (taken in listOf(true, false)) assertNotNull(CloserLook.refusal(fields, Act.LookCloser(0, 500, 500, 900), taken = taken))
        assertNotNull(ResearchPicture().refusal(fields))
        assertEquals(PhoneNow.HIDDEN, PhoneNow.of(fields).brief)
        val said = LineWire.opening("x", "now", fields, emptyList(), emptyList())
        assertTrue(said, PictureBlock.REFUSED.note in said && "Balance 412 credits" in said)
        assertTrue(fields.items.single { it.secret }.text.isEmpty())
        // Android's own word on a window counts for the pixels of the whole display too, where such a window is only black.
        val proof = WindowProof()
        assertFalse(proof.forbids(7))
        proof.refused(7)
        assertTrue(proof.forbids(7))
        proof.given(7)
        assertFalse(proof.forbids(7))
        assertTrue(AppSource.text("PagePictures").substringAfter("displayShot(window.displayId)").isNotEmpty() &&
            AppSource.text("PagePictures").substringBefore("displayShot(window.displayId)").contains("if (live.any { proof.forbids(it.id) }) { canvasBitmap.recycle(); return refused() }"))
    }

    @Test fun passwordManagersAndPrivateFieldsStayClosed() {
        assertTrue(BlockedScreens.app("com.x8bit.bitwarden") && BlockedScreens.app("com.google.android.apps.authenticator2"))
        assertFalse(BlockedScreens.app(bank.app))
        val said = LineWire.opening("x", "now", bank.copy(items = bank.items.map { if (it.secret) it.copy(text = "") else it }), emptyList(), emptyList())
        assertTrue("\"secret\"" in said || "secret" in said)
        assertEquals(AgentGate.Check.HandOver(AgentGate.HANDOVER), AgentGate.classify(bank, emptyList(), Decision(Act.Type(3, "abc"), "Typing")))
    }
}
