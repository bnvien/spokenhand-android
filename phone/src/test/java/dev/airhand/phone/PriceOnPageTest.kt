package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/**
 * A price somewhere on the page alone makes no button final in an ordinary request. What says so itself stays final,
 * and so does a button that carries a price: in a store for apps "\$4.99" buys. Putting something into a basket is no purchase.
 */
class PriceOnPageTest {
    @get:Rule val pictures: org.junit.rules.TestRule = PicturesOn()
    private var time = 0L

    private fun item(ref: Int, text: String, role: String = "button", id: String = "id_$ref") = ScreenItem(ref, role, text, tappable = role != "text", area = listOf(0, ref * 60, 1000, ref * 60 + 50), id = id)
    private fun page(vararg items: ScreenItem, dialog: Boolean = false, name: String = "Shop") =
        ScreenView("lab", name, items.toList() + item(90, "Copper kettle", "text") + item(91, "\$58.00", "text"), image = "PIXELS-$name".toByteArray(), id = 1, window = name, dialog = dialog)
    private fun final(text: String, dialog: Boolean = false, id: String = "id_1") = AgentGate.looksFinal(page(item(1, text, id = id), dialog = dialog), Act.Tap(1))

    @Test fun whatOnlyStandsBesideAPriceIsNotFinal() {
        for (name in listOf("All Filters", "Room Type", "Sort by", "Show results", "Add to cart", "Añadir a la cesta", "Read reviews")) assertFalse(name, final(name))
    }

    @Test fun whatSaysSoItselfStaysFinal() {
        for (name in listOf("Buy", "Buy now", "Pay", "Place your order", "Order now", "Confirm", "Submit", "Continue", "Send", "Delete", "Call", "Post", "Subscribe", "Donate", "Checkout", "Purchase")) assertTrue(name, final(name))
        for (name in listOf("\$4.99", "Get it for \$4.99", "4,99 €", "Upgrade · \$20 a month")) assertTrue(name, final(name))
        assertTrue("by what its makers call it", final("Go", id = "place_order_button"))
    }

    @Test fun inADialogAllIsAsBefore() {
        assertTrue(final("OK", dialog = true))
        assertTrue(AgentGate.looksFinal(ScreenView("lab", "Shop", listOf(item(1, "OK")), id = 1, dialog = true), Act.Tap(1)))
        assertFalse(final("Cancel", dialog = true))
    }

    @Test fun anEntryWithItsPriceOpensAsBefore() {
        assertFalse(AgentGate.looksFinal(page(item(1, "Copper kettle · \$58.00", "row")), Act.Tap(1)))
    }

    /** Nobody looks over a move that the phone makes without the planner, so there a price on the page still keeps it from pressing. */
    @Test fun aMoveWithoutThePlannerPressesNothingUnknownBesideAPrice() {
        val tabs = listOf(item(1, "Deals", "tab").copy(area = listOf(0, 900, 500, 960)), item(2, "Home", "tab").copy(area = listOf(500, 900, 1000, 960), selected = true))
        fun view(vararg more: ScreenItem) = ScreenView("lab", "Shop", tabs + more, id = 1, window = "Shop")
        assertTrue(AgentGate.sure(view(), Act.Tap(1)))
        assertFalse(AgentGate.sure(view(item(9, "\$58.00", "text")), Act.Tap(1)))
        val next = item(3, "Next photo")
        assertTrue(AgentGate.sure(view(next), Act.Tap(3), known = true))
        // A rule that knows what the control does is enough beside a price, but not on what says itself that it buys.
        assertTrue(AgentGate.sure(view(next, item(9, "\$58.00", "text")), Act.Tap(3), known = true))
        assertFalse(AgentGate.sure(view(item(3, "\$4.99"), item(9, "\$58.00", "text")), Act.Tap(3), known = true))
        assertFalse(AgentGate.sure(view(item(3, "Buy now"), item(9, "\$58.00", "text")), Act.Tap(3), known = true))
    }

    // ---- What the owner was told

    @Test fun whatThePlannerCallsFinalIsStillAnnounced() {
        for ((name, kind) in listOf("Buy now" to AgentGate.Kind.BUY, "Send" to AgentGate.Kind.SEND, "Call" to AgentGate.Kind.CALL, "Add to cart" to AgentGate.Kind.OTHER)) {
            val step = Decision(Act.Tap(1), "Doing it", Effect.COMMIT)
            val facts = AgentGate.finalAction(page(item(1, name)), emptyList(), step)
            assertNotNull(name, facts)
            assertEquals(name, kind, facts!!.kind)
            assertTrue(name, AgentGate.classify(page(item(1, name)), emptyList(), step) is AgentGate.Check.Review)
        }
    }

    // ---- In the loop: an answer that plans over pages it has not seen

    private inner class Shop : Hands {
        var screen = "Home"
        var id = 0L
        val pressed = mutableListOf<String>()
        override fun apps() = listOf("Shop")
        override fun observe(): ScreenView = when (screen) {
            "Home" -> ScreenView("home", "Home", listOf(item(1, "Home", "text")), image = byteArrayOf(1), id = ++id, window = "Home")
            "Shop" -> page(item(1, "Filters"), item(2, "Add to cart"), item(3, "Buy now"), item(4, "\$4.99")).copy(id = ++id)
            else -> ScreenView("lab", "Shop", listOf(item(1, "Done: $screen", "text")), image = byteArrayOf(2), id = ++id, window = screen)
        }
        override fun perform(act: Act, view: ScreenView): Done {
            if (act is Act.OpenApp) screen = "Shop"
            if (act is Act.Tap) view.items.first { it.ref == act.ref }.text.let { pressed += it; screen = it }
            return Done.Changed(observe())
        }
    }
    private fun run(label: String, effect: String): Pair<Shop, Int> {
        fun step(act: String, effect: String = "NONE") = """{"note":"Working","effect":"$effect","act":$act}"""
        val tap = step("""{"op":"Tap","target":{"label":${ScreenJson.quote(label)},"role":"button","x":-1,"y":-1}}""", effect)
        val answers = listOf("""{"steps":[${step("""{"op":"OpenApp","text":"Shop"}""")},$tap,${step("""{"op":"Finish","text":"Done","evidence":"Done: ${label.replace("\"", "")}","announce":true}""")}],"notes":""}""",
            """{"steps":[${step("""{"op":"Finish","text":"Asked again","evidence":"Copper kettle","announce":true}""")}],"notes":""}""")
        val shop = Shop(); var asked = 0
        val brain = object : Brain {
            override val info = EngineInfo(Part.BRAIN, "fake", "Fake", runs = Runs.PHONE)
            override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>, permit: AccessWindow, run: String) = next(goal, view, history, apps, permit, run, BrainProgress.Silent)
            override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>, permit: AccessWindow, run: String, progress: BrainProgress): Decision {
                val reply = answers[asked++]
                StepStream(progress, view, apps).let { s -> reply.chunked(7).forEach(s::feed) }
                return checkNotNull(LineWire.decode(reply, view))
            }
        }
        AgentLoop(brain, shop, AccessWindow.agent({ time }) { true }).start("Do it in the shop", "run")
        return shop to asked
    }

    @Test fun plannedAheadTheFiltersAndTheBasketRunWithoutANewQuestion() {
        for (name in listOf("Filters", "Add to cart")) {
            val (shop, asked) = run(name, if (name == "Filters") "NONE" else "CHANGE")
            assertEquals(name, listOf(name), shop.pressed)
            assertEquals(name, 1, asked)
        }
    }

    @Test fun whatBuysIsNeverPressedOnAPageThePlannerHasNotSeen() {
        for (name in listOf("Buy now", "\$4.99")) for (effect in listOf("NONE", "CHANGE")) {
            val (shop, asked) = run(name, effect)
            assertEquals("$name $effect", emptyList<String>(), shop.pressed)
            assertEquals("the planner is asked again", 2, asked)
        }
    }

    @Test fun aStepMarkedFinalRunsOnlyOnTheScreenItWasPlannedOn() {
        // An answer that plans one ahead is refused as a whole, or stops before it. Nothing is pressed either way.
        for (name in listOf("Buy now", "Add to cart", "Filters")) assertEquals(name, emptyList<String>(), runCatching { run(name, "COMMIT").first.pressed }.getOrDefault(emptyList()))
    }
}
