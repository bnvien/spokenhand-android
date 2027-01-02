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
        val search = field("Tìm")
        val chat = field("Tin nhắn")
        val landed = await(search, null, swapping(search, chat))
        val composer = ScreenItem(2, "field", hint = chat.name, id = "message_input", editable = true, focused = true)
        val view = ScreenView("lab", "Lab", listOf(composer))
        val result = type(search, landed, "kite") {
            if (SearchBox.typing(view, view, Act.Type(1, "kite", submit = true)) == null) FieldSwap.Found.No(FieldSwap.CHANGED)
            else FieldSwap.Found.At(it)
        }
        assertEquals(FieldSwap.Outcome.Refused(FieldSwap.CHANGED, true), result)
        assertTrue(writes.isEmpty() && enters.isEmpty())
    }

    @Test fun aReusedFieldKeepsItsClassIdAndName() {
        val was = RawNode("EditText", hint = "Tìm", editable = true, viewId = "test:id/box")
        assertNull(FieldSwap.check(was, was.viewId, was.role, was.hint, ""))
        assertEquals(FieldSwap.CHANGED, FieldSwap.check(was, was.viewId, was.role, was.hint, "", web = "searchBox"))
        assertEquals(FieldSwap.CHANGED, FieldSwap.check(was, "", was.role, was.hint, ""))
        assertEquals(FieldSwap.CHANGED, FieldSwap.check(was, was.viewId, "SearchView", was.hint, ""))
        assertEquals(FieldSwap.CHANGED, FieldSwap.check(was, was.viewId, was.role, "Tin nhắn", ""))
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

    @Test fun aFinalStepNeverFollowsFocus() {
        val box = field("box")
        val landed = await(box, null, swapping(box, field("editor")))
        val result = type(box, landed, "dawn", final = true) { error("no replacement") }
        assertEquals(FieldSwap.Outcome.Refused(FieldSwap.CHANGED, true), result)
        assertTrue(writes.isEmpty() && enters.isEmpty())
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
        val elsewhere = FakeField("other app", focused = true, app = "app.two")
        val box = field("box")
        assertEquals(FieldSwap.Target.Unclear, await(box, null) { box.visible = false; elsewhere.asField })
        // A planner reading the refusal is told what happened and what to do; it is not a question.
        assertFalse(FieldSwap.CHANGED.contains("?"))
        assertTrue(FieldSwap.CHANGED.contains("nothing was typed"))
    }

    @Test fun anUnconfirmedTypeIsAPlainResultForThePlannerAndNothingIsSubmitted() {
        val box = field("search")
        val unseen = FieldSwap.type(box, FieldSwap.Target.Chosen, resolve = { error("no move") }, submit = true, final = false, turned = { null },
            write = { writes += box.name; true }, seen = { false }, enter = { enters += box.name })
        // Not untouched: the text may be in a field, and the loop records it as typed.
        assertEquals(FieldSwap.Outcome.Refused(FieldSwap.UNCONFIRMED, untouched = false), unseen)
        assertTrue(enters.isEmpty())
        for (word in listOf("sent", "send", "message", "Repeat", "?")) assertFalse(word, FieldSwap.UNCONFIRMED.contains(word))
        assertTrue(FieldSwap.UNCONFIRMED.contains("nothing was submitted"))
        // A final step, such as a message, keeps the words about sending.
        val held = FieldSwap.type(box, FieldSwap.Target.Chosen, resolve = { error("no move") }, submit = true, final = true, turned = { null },
            write = { true }, seen = { false }, enter = { enters += box.name })
        assertEquals(FieldSwap.Outcome.Refused(Hands.TYPED, untouched = true), held)
        assertTrue(enters.isEmpty())
    }

    @Test fun aNameAloneProtectsTheEditorThatTakesFocus() {
        assertTrue(Languages.now.isEnglish)
        for (hint in listOf("Card number", "Mã xác minh", "Số thẻ")) for (value in listOf("", "orchid")) {
            val box = field("Search")
            val editor = field(hint) { text = value; secret = PrivateScreens.named(name) }
            val landed = await(box, null, swapping(box, editor))
            assertEquals(hint, FieldSwap.Outcome.Refused(FieldSwap.SECRET, true), type(box, landed, "iris"))
            assertEquals(value, editor.text)
            assertTrue(writes.isEmpty() && enters.isEmpty())
        }
    }

    @Test fun aSecretReplacementFieldIsRefused() {
        val standIn = field("box")
        val password = field("password") { secret = true }
        val landed = await(standIn, null, swapping(standIn, password))
        assertEquals(FieldSwap.Target.Secret, landed)
        assertEquals(FieldSwap.Outcome.Refused(FieldSwap.SECRET, untouched = true), type(standIn, landed, "hunter2"))
        assertTrue(writes.isEmpty())
    }
}
