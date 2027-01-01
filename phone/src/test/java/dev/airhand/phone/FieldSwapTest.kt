package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** A Type whose field is replaced when focused ([FieldSwap]), with fake fields in place of Android's nodes. */
class FieldSwapTest {
    private class FakeField(val name: String, var editable: Boolean = true, var visible: Boolean = true,
                            var focused: Boolean = false, var secret: Boolean = false, val app: String = "app.one") {
        var present = true
        var text = ""
        val asField = object : FieldSwap.Field {
            override fun refresh() = present
            override val editable get() = this@FakeField.editable
            override val visible get() = this@FakeField.visible
            override val enabled get() = true
            override val focused get() = this@FakeField.focused
            override val secret get() = this@FakeField.secret
            override val app get() = this@FakeField.app
            override fun same(other: FieldSwap.Field) = other === this
        }
    }

    private var now = 0L
    private val writes = mutableListOf<String>()
    private val enters = mutableListOf<String>()
    private var turned: (FakeField) -> String? = { null }
    private val fields = mutableMapOf<FieldSwap.Field, FakeField>()
    private fun field(name: String, block: FakeField.() -> Unit = {}) = FakeField(name).apply(block).also { fields[it.asField] = it }

    /** The browser's new-tab box: once clicked it goes invisible and the address bar takes the input focus. */
    private fun swapping(standIn: FakeField, real: FakeField?, after: Int = 2): () -> FieldSwap.Field? {
        var calls = 0
        return {
            if (++calls >= after) { standIn.visible = false; real?.focused = true; real?.asField } else null
        }
    }

    private fun await(chosen: FakeField, before: FakeField?, input: () -> FieldSwap.Field?) =
        FieldSwap.await(chosen.asField, before?.asField, input, { now }, { now += it })

    private fun type(chosen: FakeField, landed: FieldSwap.Target, text: String, submit: Boolean = true, final: Boolean = false,
                     placed: (FakeField) -> FieldSwap.Found<FakeField> = { FieldSwap.Found.At(it) }) =
        FieldSwap.type(chosen, landed, resolve = { placed(fields.getValue(it)) }, submit = submit, final = final, turned = { turned(it) },
            write = { writes += it.name; it.text = text; true },
            seen = { it.text == text },
            enter = { enters += it.name })

    @Test fun aSearchCannotSubmitInTheChatComposerThatTookFocus() {
        val search = field("Search")
        val chat = field("Message")
        val before = ScreenView("app.one", "Chat", listOf(ScreenItem(1, "field", "", "Search", editable = true)))
        val composer = ScreenItem(2, "field", "", "Message", editable = true, id = "message_input")
        val after = before.copy(items = listOf(composer))
        val hands = object : Hands {
            override fun apps() = listOf("Chat")
            override fun observe() = before
            override fun perform(act: Act, view: ScreenView): Done {
                val action = act as Act.Type
                assertFalse(AgentGate.finalInPlan(before, action))
                assertTrue(AgentGate.finalInPlan(after, action.copy(ref = composer.ref)))
                val landed = await(search, null, swapping(search, chat))
                type(search, landed, action.text, submit = action.submit) {
                    val reason = FieldSwap.check(before, after, composer, action)
                    if (reason == null) FieldSwap.Found.At(it) else FieldSwap.Found.No(reason)
                }
                return Done.Changed(after)
            }
        }
        val step = checkNotNull(LineWire.decode("""{"steps":[{"note":"Searching","effect":"NONE","act":{"op":"Type","target":{"ref":1},"text":"kite","submit":true}}],"notes":""}""", before))
        val goal = "Search for kite"
        AgentExecutor(hands, AccessWindow.agent({ now }) { true }).forRun("run", null)
            .execute(goal, before, hands.apps(), step, listOf(goal))
        assertTrue("Writes $writes and Enter $enters", enters.isEmpty())
    }

    /** The planner has not seen the field that took the focus. Enter there is a search, or it looks again. Without Enter nothing goes out. */
    @Test fun enterInAFieldThatTookTheFocusIsOnlyEverASearch() {
        val before = ScreenView("app.one", "Shop", listOf(ScreenItem(1, "field", "", "Search", editable = true)))
        fun check(item: ScreenItem, app: String = "app.one", submit: Boolean = true) =
            FieldSwap.check(before.copy(app = app), before.copy(app = app, items = listOf(item)), item, Act.Type(1, "kite", submit = submit))
        assertNull(check(ScreenItem(2, "field", "", "Search products", editable = true)))
        assertNull(check(ScreenItem(2, "field", "", "Search or type URL", editable = true, id = "url_bar", viewId = "com.android.chrome:id/url_bar"), "com.android.chrome"))
        val message = ScreenItem(2, "field", "", "Message", editable = true, id = "message_input")
        assertEquals(FieldSwap.CHANGED, check(message))
        assertNull(check(message, submit = false))
    }

    /** The same field, which is another one once it has the focus, or once it holds the words. */
    @Test fun aFieldThatTurnsIsAskedBeforeTheTextAndBeforeEnter() {
        val box = field("Search")
        turned = { FieldSwap.CHANGED }
        assertEquals(FieldSwap.Outcome.Refused(FieldSwap.CHANGED, untouched = true), type(box, FieldSwap.Target.Chosen, "kite"))
        assertTrue(writes.isEmpty() && enters.isEmpty())
        turned = { if (writes.isEmpty()) null else FieldSwap.CHANGED }
        assertEquals(FieldSwap.Outcome.Refused(FieldSwap.UNCONFIRMED, untouched = false), type(box, FieldSwap.Target.Chosen, "kite"))
        assertTrue(enters.isEmpty())
        writes.clear()
        type(box, FieldSwap.Target.Chosen, "kite", final = true)
        assertEquals("What was announced is not asked", listOf("Search"), enters)
    }

    @Test fun typesIntoTheFieldTheFocusMovedToVerifiesItAndSubmitsOnce() {
        val standIn = field("new-tab box")
        val bar = field("address bar")
        val landed = await(standIn, null, swapping(standIn, bar))
        assertEquals(FieldSwap.Target.Moved(bar.asField), landed)
        assertTrue("the move is seen within one poll", now <= 40)
        val url = "https://example.com/usage"
        assertEquals(FieldSwap.Outcome.Acted(true), type(standIn, landed, url))
        assertEquals(listOf("address bar"), writes)
        assertEquals(url, bar.text)
        assertEquals("", standIn.text)
        assertEquals(listOf("address bar"), enters)
    }

    @Test fun aStandInThatStaysVisibleStillHandsOverToTheFocusedField() {
        // The unfolded layout: the box stays on screen, editable and unfocused, and the address bar takes the input.
        val standIn = field("new-tab box")
        val bar = field("address bar")
        val landed = await(standIn, null) { bar.focused = true; bar.asField }
        assertEquals(FieldSwap.Target.Moved(bar.asField), landed)
        assertTrue(standIn.visible)
    }

    @Test fun anOrdinaryFieldThatTakesTheFocusIsTypedInto() {
        val box = field("name")
        val landed = await(box, null) { box.focused = true; box.asField }
        assertEquals(FieldSwap.Target.Chosen, landed)
        assertEquals(0L, now)
        assertEquals(FieldSwap.Outcome.Acted(true), type(box, landed, "Oak", submit = false))
        assertEquals(listOf("name"), writes)
        assertTrue(enters.isEmpty())
    }

    @Test fun focusThatStaysWhereItWasLeavesTheChosenField() {
        val box = field("name")
        val other = field("other") { focused = true }
        val landed = await(box, other) { other.asField }
        assertEquals(FieldSwap.Target.Chosen, landed)
        assertEquals("waited out the focus limit", FieldSwap.FOCUS_WAIT, now)
    }

    @Test fun ambiguousFocusTypesNothingAndTellsThePlannerToLookAgain() {
        // The box vanished and no field took the input focus: nothing is typed, and the next step can type once.
        val standIn = field("new-tab box")
        val gone = await(standIn, null) { standIn.present = false; null }
        assertEquals(FieldSwap.Target.Unclear, gone)
        assertEquals(FieldSwap.FOCUS_WAIT, now)
        val refused = type(standIn, gone, "https://example.com/")
        assertEquals(FieldSwap.Outcome.Refused(FieldSwap.CHANGED, untouched = true), refused)
        assertTrue(writes.isEmpty())
        assertTrue(enters.isEmpty())
        // Another app took the input focus: not the field this app opened.
        val elsewhere = field("other app") { focused = true }.let { FakeField("other app", focused = true, app = "app.two") }
        fields[elsewhere.asField] = elsewhere
        val box = field("box")
        assertEquals(FieldSwap.Target.Unclear, await(box, null) { box.visible = false; elsewhere.asField })
        // The field the focus moved to is not on the fresh screen as one editable item.
        val bar = field("address bar")
        val unplaced = type(box, FieldSwap.Target.Moved(bar.asField), "x") { FieldSwap.Found.No(FieldSwap.CHANGED) }
        assertEquals(FieldSwap.Outcome.Refused(FieldSwap.CHANGED, untouched = true), unplaced)
        assertTrue(writes.isEmpty())
        // A planner reading the refusal is told what happened and what to do; it is not a question.
        assertFalse(FieldSwap.CHANGED.contains("?"))
        assertTrue(FieldSwap.CHANGED.contains("nothing was typed"))
    }

    @Test fun anUnconfirmedTypeIsAPlainResultForThePlannerAndNothingIsSubmitted() {
        val box = field("search")
        val unseen = FieldSwap.type(box, FieldSwap.Target.Chosen, resolve = { error("not moved") }, submit = true, final = false, turned = { null },
            write = { writes += it.name; true }, seen = { false }, enter = { enters += it.name })
        // Not untouched: the text may be in a field, and the loop records it as typed.
        assertEquals(FieldSwap.Outcome.Refused(FieldSwap.UNCONFIRMED, untouched = false), unseen)
        assertTrue(enters.isEmpty())
        for (word in listOf("sent", "send", "message", "Repeat", "?")) assertFalse(word, FieldSwap.UNCONFIRMED.contains(word))
        assertTrue(FieldSwap.UNCONFIRMED.contains("nothing was submitted"))
        // A final step, such as a message, keeps the words about sending.
        val held = FieldSwap.type(box, FieldSwap.Target.Chosen, resolve = { error("not moved") }, submit = true, final = true, turned = { null },
            write = { true }, seen = { false }, enter = { enters += it.name })
        assertEquals(FieldSwap.Outcome.Refused(Hands.TYPED, untouched = true), held)
        assertTrue(enters.isEmpty())
    }

    @Test fun aSecretReplacementFieldIsRefused() {
        val standIn = field("box")
        val password = field("password") { secret = true }
        val landed = await(standIn, null, swapping(standIn, password))
        assertEquals(FieldSwap.Target.Secret, landed)
        assertEquals(FieldSwap.Outcome.Refused(FieldSwap.SECRET, untouched = true), type(standIn, landed, "hunter2"))
        assertTrue(writes.isEmpty())
        // The screen's own secret rules apply to the moved field as they do to the chosen one.
        val before = ScreenView("app.one", "App", listOf(ScreenItem(1, "field", "", "Search", editable = true)))
        val code = ScreenItem(2, "field", "", "Verification code", editable = true, secret = true)
        val plain = ScreenItem(2, "field", "", "Search or type", editable = true)
        assertEquals(FieldSwap.SECRET, FieldSwap.check(before, before.copy(items = listOf(code)), code, null))
        assertEquals(FieldSwap.SECRET, FieldSwap.check(before, before.copy(items = listOf(plain), secret = true), plain, null))
        assertNull(FieldSwap.check(before, before.copy(items = listOf(plain)), plain, null))
        assertEquals(FieldSwap.CHANGED, FieldSwap.check(before, before.copy(app = "app.two", items = listOf(plain)), plain, null))
        assertEquals(FieldSwap.CHANGED, FieldSwap.check(before, before.copy(items = listOf(plain)), null, null))
        assertEquals(FieldSwap.CHANGED, FieldSwap.check(before, before.copy(items = listOf(plain.copy(editable = false))), plain.copy(editable = false), null))
    }
}
