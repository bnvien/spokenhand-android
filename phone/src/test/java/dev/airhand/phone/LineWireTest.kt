package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.security.MessageDigest

/** The faster planner's contract: what a question carries, how a named control is found, and what one answer may do. */
class LineWireTest {
    @get:Rule val pictures: org.junit.rules.TestRule = PicturesOn()
    private val profile = OpenAiProfile.SOL_LOW_ULTRAFAST

    private fun item(ref: Int, role: String, text: String, top: Int, editable: Boolean = false, hint: String = "") =
        ScreenItem(ref, role, text, hint, tappable = true, editable = editable, area = listOf(0, top, 1000, top + 80), id = "id_$ref")
    private val form = ScreenView("lab", "Lab Planner", listOf(item(1, "field", "", 100, true, "Title"), item(2, "field", "", 200, true, "Day"),
        item(3, "button", "Save event", 300)), image = "PIXELS".toByteArray(), id = 1, window = "w1", thread = ThreadText(emptyList(), 0))
    private val shop = ScreenView("lab", "Lab Shop", listOf(item(1, "row", "Red kettle · price 41", 100), item(2, "row", "Blue kettle", 200),
        item(3, "button", "Buy", 300), item(4, "button", "Buy", 500)), image = "PIXELS".toByteArray(), id = 1)

    private fun step(act: String, effect: String = "NONE") = """{"note":"Working","effect":"$effect","act":$act}"""
    private fun number(ref: Int, op: String = "Tap", more: String = "", effect: String = "NONE") = step("""{"op":"$op","target":{"ref":$ref}$more}""", effect)
    private fun type(ref: Int, text: String) = number(ref, "Type", ""","text":"$text","submit":false""")
    private fun tap(label: String, role: String = "button", x: Int = -1, y: Int = -1, effect: String = "NONE") =
        step("""{"op":"Tap","target":{"label":"$label","role":"$role","x":$x,"y":$y}}""", effect)
    private fun open(app: String) = step("""{"op":"OpenApp","text":"$app"}""")
    private fun finish(text: String, evidence: String) = step("""{"op":"Finish","text":"$text","evidence":"$evidence","announce":true}""")
    private fun answer(vararg steps: String) = """{"steps":[${steps.joinToString(",")}],"notes":""}"""
    private fun act(text: String, view: ScreenView = form) = checkNotNull(LineWire.decode(text, view))
    private fun words(view: ScreenView, fresh: List<Turn> = emptyList()) = checkNotNull(EngineJson.read(LineWire.next(null, view, fresh)))

    /** The rules were measured in the lab when they were written, and most changes since in small paid rounds (tools/talk_lab.py, tools/skills_measure.py). What only some
     * requests need stands in the skills ([SkillsTest]). Not measured: that Finish and Ask are in English again. Measure again before changing them. */
    @Test fun theRulesAreTheOnesThatWereMeasured() {
        val measured = LineWire.instructions
        val hash = MessageDigest.getInstance("SHA-256").digest(measured.toByteArray()).joinToString("") { "%02x".format(it) }
        assertEquals("34544752517cbde5cba96ade401e7c877ae707e7c2d3fdfb47efafc44d2c3747", hash)
    }

    @Test fun aQuestionCarriesTheShippedFormOfTheScreenAndIsNeverStored() {
        val secret = form.copy(items = form.items + ScreenItem(4, "field", editable = true, secret = true, area = listOf(0, 400, 1000, 480)))
        val said = words(secret)
        assertEquals(EngineJson.read(ScreenJson.view(secret)), said["screen"])
        // As the phone's reader hands it over: a secret field is a marker, with no words of its own.
        assertEquals(setOf("ref", "role", "secret", "area", "edit"), (((said["screen"] as Map<*, *>)["items"] as List<*>).last() as Map<*, *>).keys)
        assertTrue("may not be pictured" in said["picture"] as String)
        assertFalse("picture" in words(form))
        for (body in listOf(LineWire.ahead(profile, null, null, set = Skills.now()), LineWire.ahead(profile, form.picture!! to "image/jpeg", "resp_1", set = Skills.now()),
            LineWire.question(profile, form, "x", form.picture, set = Skills.now()), LineWire.question(profile, form, "x", null, "resp_1", set = Skills.now()))) {
            assertEquals(false, body["store"])
            assertEquals("gpt-6.2-sol", body["model"])
            assertEquals("ultrafast", body["service_tier"])
        }
    }

    @Test fun dataWithoutAPictureSaysWhy() {
        val missed = words(form.copy(image = null, imageBlock = PictureBlock.UNKNOWN))
        assertTrue((missed["picture"] as String).startsWith("Not here yet"))
        assertFalse("seen" in missed["screen"] as Map<*, *>)
        val closed = words(form.copy(imageBlock = PictureBlock.PRIVATE))
        assertTrue("may not be pictured" in closed["picture"] as String)
        assertEquals(3, ((closed["screen"] as Map<*, *>)["items"] as List<*>).size)
    }

    @Test fun aCrowdedScreenIsCutToItsRoom() {
        val long = form.copy(items = List(120) { item(it + 1, "row", "Row $it " + "word ".repeat(80), it * 8) })
        val screen = LineWire.screen(long)
        assertTrue(EngineJson.write(screen).toByteArray().size <= LineWire.ROOM)
        val items = screen["items"] as List<*>
        assertTrue(items.size >= 40)
        assertEquals(1, (items.first() as Map<*, *>)["ref"])
        assertEquals(120, (items.last() as Map<*, *>)["ref"])
        assertEquals(true, (items.first() as Map<*, *>)["truncated"])
    }

    @Test fun thePhonesOwnReportReachesThePlannerWhole() {
        val swipe = "Swiped sideways, but the readable text is the same. Check the picture: if nothing moved, say so or try another way."
        val said = words(form, listOf(Turn(Decision(Act.Scroll(1, Direction.LEFT), "Swiping"), swipe),
            Turn(Decision(Act.Ask("Which one?"), "Asking"), "The owner replied: the blue one."),
            Turn(Decision(Act.Type(1, "Book club"), "Typing"), "Screen changed. Check the result.")))
        assertEquals(listOf("Swiping: $swipe", "Asking: The owner replied: the blue one.",
            "Typing (typed “Book club”): Screen changed. Check the result."), said["results"])
    }

    @Test fun aMoveCanCarryAnUnspokenEndingWithoutEvidence() {
        val move = """{"op":"Scroll","target":null,"direction":"RIGHT"}"""
        fun end(evidence: String = "", announce: Boolean = false) =
            step("""{"op":"Finish","text":"Next photo","evidence":"$evidence","announce":$announce,"again":["next","weiter"]}""")
        val both = LineWire.decode(answer(step(move), end()), form)
        assertEquals(Act.Finish("Next photo", "", announce = false, again = listOf("next", "weiter")), both.following.single().act)
        // So can the home screen and an app: the phone tells by itself whether they are in front.
        val home = step("""{"op":"Home"}""")
        for (first in listOf(home, open("Lab Shop"))) assertEquals("", (LineWire.decode(answer(first, end()), form).following.single().act as Act.Finish).evidence)
        // After any other step the ending is taken too, and the loop has the planner look before it counts (FasterPlannerLoopTest).
        for (other in listOf(step("""{"op":"Back"}"""), step("""{"op":"Wait"}"""), step("""{"op":"OpenSettings","page":"display"}"""), step("""{"op":"Tap","target":{"ref":3}}""")))
            assertEquals("", (LineWire.decode(answer(home, other, end()), form).following.last().act as Act.Finish).evidence)
        // Alone it answers a question, or tells what the planner has just seen.
        for (spoken in listOf(true, false)) for (none in listOf("", " ", "x".repeat(401), "a\u202eb"))
            assertEquals("", (LineWire.decode(answer(end(none, spoken)), form).act as Act.Finish).evidence)
        // A spoken one right after such a step is taken, and the loop has the planner look before it counts (StepAndEndingTest).
        for (first in listOf(step(move), home, open("Lab Shop"))) assertTrue((LineWire.decode(answer(first, end(announce = true)), form).following.single().act as Act.Finish).announce)
    }

    /** After a call, a message or another final action the ending names what proves it, as before. */
    @Test fun afterAFinalActionAnEndingKeepsItsStrictForm() {
        fun why(text: String) = (runCatching { LineWire.decode(text, form, final = true) }.exceptionOrNull() as? LineWire.Unusable)?.reason
        assertEquals(LineWire.Reason.EVIDENCE_EMPTY, why(answer(finish("Sent", ""))))
        assertEquals(LineWire.Reason.EVIDENCE_LONG, why(answer(finish("Sent", "x".repeat(401)))))
        assertEquals(LineWire.Reason.EVIDENCE_CHARACTERS, why(answer(finish("Sent", "a\u202eb"))))
        assertEquals(LineWire.Reason.TEXT_LONG, why(answer(finish("x".repeat(401), "Sent"))))
        assertNull(why(answer(finish("Sent", "Sent"))))
        // The home screen after it is the phone's own check, as after any other step.
        assertNull(why(answer(step("""{"op":"Home"}"""), finish("Sent", ""))))
    }

    /** Every operation of the shared contract has a form here. TapWhen is a described step here. */
    @Test fun everySharedOperationHasAForm() {
        fun forms(schema: Map<*, *>): Map<String, List<Set<String>>> {
            return actForms(schema).flatMap { raw ->
                val fields = raw["properties"] as Map<*, *>
                ((fields["op"] as Map<*, *>)["enum"] as List<*>).map { it as String to
                    fields.keys.map { key -> if (key == "ref") "target" else key as String }.toSet() }
            }.groupBy({ it.first }, { it.second })
        }
        val shipped = forms(checkNotNull(EngineJson.read(java.io.File("../tools/old_planner/airhand-step-memory.json").readText()))["schema"] as Map<*, *>)
        val line = forms(LineWire.schema)
        assertEquals(setOf("TapWhen"), shipped.keys - line.keys)
        assertEquals(setOf("ShowAnswer", "Forget", "SeePhoto", "PutInChat", "FindPictures", "ShowPictures", "ReadFile", "ReadText", "CopyReading", "Paste", "Swipe", "Draw"), line.keys - shipped.keys)
        // A save also says its kind, whether the camera's picture goes with it and what it replaces. A Finish can show a photo.
        // And say which words would ask for its move once more. And end the call.
        val more = mapOf("Remember" to setOf("term", "picture", "replaces"), "Finish" to setOf("photo", "again", "end_call"))
        // The phone takes the text of a copy itself, so the planner names where it stands and never writes it.
        assertEquals(setOf(setOf("op", "target", "from", "to"), setOf("op", "file", "part", "from", "to")), line.getValue("Copy").toSet())
        for ((op, shapes) in shipped - "TapWhen" - "Copy") assertEquals(op, shapes.toSet(), line.getValue(op).map { it - more[op].orEmpty() }.toSet())
    }

    /** Ending the call is the last step of a request. Nothing but a Finish can carry it, and nothing can follow it. */
    @Test fun onlyAFinishCanEndTheCallAndOnlyAsTheLastStep() {
        val end = step("""{"op":"Finish","text":"Done","evidence":"Home","announce":false,"end_call":true}""")
        assertTrue((act(answer(end)).act as Act.Finish).endCall)
        assertTrue((act(answer(step("""{"op":"Home"}"""), end)).following.single().act as Act.Finish).endCall)
        assertFalse((act(answer(finish("Done", "Home"))).act as Act.Finish).endCall)
        for (bad in listOf(answer(end, step("""{"op":"Home"}""")), answer(step("""{"op":"Home","end_call":true}""")),
            answer(step("""{"op":"Ask","text":"Which one?","end_call":true}""")), answer(step("""{"op":"GiveUp","text":"No","end_call":true}""")),
            answer(end.replace("true}", "\"yes\"}"))))
            assertThrows(LineWire.Unusable::class.java) { act(bad) }
    }

    @Test fun savedPeopleAndMemoryKeepTheirForms() {
        val send = act(answer(step("""{"op":"Tap","target":{"ref":3},"fact":"f2","text_message":true}""", "COMMIT")))
        assertEquals(Act.Tap(3) to Effect.COMMIT, send.act to send.effect)
        assertEquals("f2", send.cite?.fact)
        assertEquals("f1", act(answer(step("""{"op":"Type","target":{"ref":1},"text":"Hi","submit":false,"fact":"f1","text_message":true}"""))).cite?.fact)
        assertEquals(Act.Ask("Who is it?", "sister"), act(answer(step("""{"op":"Ask","text":"Who is it?","relation":"sister"}"""))).act)
        val save = answer(step("""{"op":"Remember","kind":"note","value":"Likes tea","request":"remember I like tea"}""", "CHANGE"))
        val shipped = AgentWire.parse(mapOf("note" to "Working", "effect" to "CHANGE",
            "act" to mapOf("op" to "Remember", "kind" to "note", "value" to "Likes tea", "request" to "remember I like tea")))
        assertEquals(shipped.act, act(save).act)
        // Alone: behind another step it is left out and asked for again.
        assertTrue(act(answer(open("Lab Shop"), step("""{"op":"Remember","kind":"note","value":"Likes tea","request":"remember I like tea"}""", "CHANGE"))).following.isEmpty())
    }

    private fun why(text: String, view: ScreenView = form) = (runCatching { LineWire.decode(text, view) }.exceptionOrNull() as? LineWire.Unusable)?.reason

    @Test fun onlyAnAvailableAnswerCanBeShownAndTheOldStepIsRejected() {
        assertEquals(LineWire.Reason.FORM, why(answer(step("""{"op":"Research","query":"Compare","facts":"","picture":"none","kind":"quick","answer":true}"""))))
        val show = answer(step("""{"op":"ShowAnswer"}"""))
        assertTrue(act(show, form.copy(web = mapOf("answer_available" to true))).showAnswer)
        assertEquals(LineWire.Reason.ANSWER, why(show))
    }

    @Test fun aSpotIsTappedOnlyOnThePictureThatWasSeen() {
        val spot = step("""{"op":"TapAt","x":500,"y":700}""")
        assertEquals(Act.TapAt(500, 700), act(answer(spot, open("Lab Shop"))).act)
        val final = act(answer(step("""{"op":"TapAt","x":500,"y":700,"recipient":"","message":""}""", "COMMIT")))
        assertEquals(Act.TapAt(500, 700) to Effect.COMMIT, final.act to final.effect)
        assertEquals(LineWire.Reason.BATCH, flaw(answer(open("Lab Shop"), spot)))
        assertEquals(LineWire.Reason.SPOT, why(answer(spot), form.copy(image = null)))
        assertEquals(LineWire.Reason.SPOT, why(answer(spot), form.copy(imageBlock = PictureBlock.PRIVATE)))
    }

    private fun read(text: String) = LineWire.answer(text, form, true, false, Skills.all.toSet(), 0, SkillSet.NONE)
    private fun flaw(text: String) = read(text).flaw

    /** A flaw in a later step costs that step and what stands behind it, not those before. */
    @Test fun soundStepsBeforeAFlawAreKept() {
        val long = step("""{"op":"LongPress","target":{"label":"Lamp","role":"row","x":-1,"y":-1}}""")
        for ((what, all, kept, why) in listOf(
            listOf("an empty text", answer(open("Lab Shop"), step("""{"op":"Home"}"""), finish(" ", "b")), 2, LineWire.Reason.TEXT_EMPTY),
            listOf("a character that is not allowed", answer(open("Lab Shop"), finish("a\u202eb", "b")), 1, LineWire.Reason.TEXT_CHARACTERS),
            listOf("a hold in the middle", answer(open("Lab Shop"), long, finish("Done", "b")), 1, LineWire.Reason.BATCH),
            listOf("an unknown step", answer(open("Lab Shop"), step("""{"op":"HandOver"}"""), finish("Done", "b")), 1, LineWire.Reason.FORM),
            listOf("a final step in a plan", answer(open("Lab Shop"), step("""{"op":"Tap","target":{"label":"Send","role":"button","x":-1,"y":-1}}""", "COMMIT")), 1, LineWire.Reason.BATCH))) {
            val read = read(all as String)
            val decision = checkNotNull(read.decision)
            assertEquals(what as String, kept, 1 + decision.following.size)
            assertEquals(what, why, read.flaw)
            assertTrue(what, decision.following.none { it.act is Act.Finish || it.effect == Effect.COMMIT })
            assertTrue(read.told, "Of your last answer only the first" in read.told!! && "were left out" in read.told!! && "No step of it ran" !in read.told!!)
        }
        assertNull(read(answer(open("Lab Shop"), finish("Done", "b"))).told)
    }

    @Test fun nothingIsKeptOfAnAnswerThatCannotDoWithoutItsEnd() {
        val mark = step("""{"op":"Point","target":{"ref":1},"label":"Here"}""")
        val sendFirst = step("""{"op":"Tap","target":{"ref":1},"recipient":"Sam","message":"Hi"}""", "COMMIT")
        for ((what, text) in listOf("no sound first step" to answer(finish(" ", "b"), open("Lab Shop")), "a final step first" to answer(sendFirst, open("Lab Shop")),
            "an ending first" to answer(finish("a", "b"), open("Lab Shop")), "marks without their words" to answer(mark, finish(" ", "b"))))
            assertNotNull(what, why(text))
    }

    @Test fun anUnusableAnswerHasAReason() {
        assertEquals(LineWire.Reason.JSON, why("""{"steps":[{"note":"""))
        assertEquals(LineWire.Reason.FORM, why("{}"))
        assertEquals(LineWire.Reason.TEXT_LONG, why(answer(finish("a".repeat(1_001), "b"))))
        assertEquals("A long result is kept whole", "a".repeat(1_000), (act(answer(finish("a".repeat(1_000), "b"))).act as Act.Finish).summary)
        assertEquals(LineWire.Reason.TEXT_EMPTY, why(answer(finish(" ", "b"))))
        assertEquals(LineWire.Reason.TEXT_CHARACTERS, why(answer(finish("a\u202eb", "b"))))
        fun ask(text: String) = answer(step("""{"op":"Ask","text":"$text"}"""))
        assertEquals("A question is never cut", LineWire.Reason.TEXT_LONG, why(ask("a".repeat(401))))
        fun pictures(query: String) = answer(step("""{"op":"FindPictures","query":"$query","several":false}"""))
        assertEquals(listOf(LineWire.Reason.QUERY_EMPTY, LineWire.Reason.QUERY_LONG, LineWire.Reason.QUERY_CHARACTERS),
            listOf("", "a".repeat(401), "a\u202eb").map { why(pictures(it)) })
        // What the planner hears names the field and the fault, in fixed words.
        assertTrue("evidence was empty" in LineWire.Reason.EVIDENCE_EMPTY.told && "text of a step was too long" in LineWire.Reason.TEXT_LONG.told)
        assertEquals(LineWire.Reason.BATCH, why(answer(finish("a", "b"), open("Lab Shop"))))
        assertEquals(LineWire.Reason.FORM, why(answer(step("""{"op":"HandOver"}"""))))
    }

    @Test fun anEndingWithNothingToSayNeedsNoText() {
        fun end(text: String, more: String, note: String = "The photo is open") = """{"note":"$note","effect":"NONE","act":{"op":"Finish","text":"$text","evidence":"","photo":"","again":[],$more}}"""
        fun read(step: String) = act(answer(step)).act as Act.Finish
        val quiet = read(end("", """"announce":false,"end_call":false"""))
        assertEquals("The photo is open" to false, quiet.summary to quiet.announce)
        // The call says goodbye itself. The note is no answer, so it is not spoken.
        val bye = read(end(" ", """"announce":true,"end_call":true"""))
        assertEquals(Triple("The photo is open", false, true), Triple(bye.summary, bye.announce, bye.endCall))
        assertEquals("Done.", read(end("", """"announce":false,"end_call":false""", "")).summary)
        // It ends a batch too.
        assertEquals(1, act(answer(open("Lab Shop"), end("", """"announce":false,"end_call":false"""))).following.size)
        // What it does say is kept as it was.
        val said = read(end("Here it is", """"announce":true,"end_call":true"""))
        assertEquals("Here it is" to true, said.summary to said.announce)
        // An answer that is owed, a reply in the chat and the result of a final action still need their words.
        assertEquals(LineWire.Reason.TEXT_EMPTY, why(answer(end("", """"announce":true,"end_call":false"""))))
        val silent = answer(end("", """"announce":false,"end_call":false"""))
        assertEquals(LineWire.Reason.TEXT_EMPTY, why(silent, form.copy(chat = true)))
        assertEquals(LineWire.Reason.TEXT_EMPTY, (runCatching { LineWire.decode(silent, form, final = true) }.exceptionOrNull() as LineWire.Unusable).reason)
    }

    @Test fun aNewConversationHearsEveryFinalActionAndTheNewestSteps() {
        val turns = List(60) { Turn(Decision(Act.Wait, "Step $it", if (it == 0) Effect.COMMIT else Effect.NONE), "Done $it " + "x".repeat(300)) }
        val said = checkNotNull(EngineJson.read(LineWire.opening("Go", "now", form, turns, emptyList())))["results"] as List<*>
        assertTrue("already under way" in said[0] as String && "13 earlier steps" in said[1] as String)
        assertTrue((said[2] as String).startsWith("Step 0: Done 0") && (said[3] as String).startsWith("Step 14:"))
        assertTrue((said.last() as String).startsWith("Step 59: ") && said.size == 2 + 1 + 40 + 6)
    }

    @Test fun sidewaysAndRowSwipesAreExpressed() {
        val list = form.copy(items = form.items + item(4, "list", "", 400).copy(scrollable = true))
        assertEquals(Act.Scroll(4, Direction.LEFT), act(answer(number(4, "Scroll", ""","direction":"LEFT"""")), list).act)
        val row = act(answer(number(4, "Scroll", ""","direction":"RIGHT"""", "COMMIT")), list)
        assertEquals(Act.Scroll(4, Direction.RIGHT) to Effect.COMMIT, row.act to row.effect)
    }

    @Test fun aNumberCountsOnTheScreenItCameWith() {
        assertEquals(Act.Tap(3), act(answer(number(3))).act)
        assertTrue(act(answer(number(9))).act is Act.Later)
        assertEquals(Act.Tap(3), act(answer(tap("Save event"))).act)
    }

    @Test fun aLaterNumberNeedsThatScreenToBeStillThere() {
        val later = act(answer(type(1, "Book club"), type(2, "Thursday"))).following.single().act as Act.Later
        fun found(view: ScreenView) = DescribedTargets.resolve(view, later.step)
        fun why(view: ScreenView) = (found(view) as DescribedTargets.Result.Miss).why
        // The first field is filled, the keyboard covers the button, and everything has moved and been counted anew.
        val typed = form.copy(id = 2, keyboard = true, items = listOf(item(5, "field", "Book club", 40, true, "Title").copy(id = "id_1"),
            item(6, "field", "", 140, true, "Day").copy(id = "id_2")))
        assertEquals(Act.Type(6, "Thursday", false), (found(typed) as DescribedTargets.Result.Found).decision.act)
        val old = DescribedTargets.Why.OLD_NUMBER
        assertEquals(old, why(typed.copy(window = "w2")))
        assertEquals(old, why(typed.copy(dialog = true)))
        assertEquals(old, why(typed.copy(items = typed.items + item(7, "row", "Something new", 500))))
        assertEquals(old, why(typed.copy(items = typed.items.take(1))))
        assertEquals(old, why(typed.copy(items = typed.items + typed.items[1].copy(ref = 7, area = listOf(0, 600, 1000, 680)))))
    }

    @Test fun twoControlsWithOneLabelNeedAPointAndNeverAGuess() {
        assertEquals(Act.Tap(3), act(answer(tap("Buy", x = 500, y = 340)), shop).act)
        assertEquals(Act.Tap(4), act(answer(tap("Buy", x = 500, y = 540)), shop).act)
        assertTrue(act(answer(tap("Buy")), shop).act is Act.Later)
        // A point alone never stands in for a label that is somewhere else or nowhere.
        assertTrue(act(answer(tap("Sell", x = 500, y = 340)), shop).act is Act.Later)
        assertEquals(Act.Tap(1), act(answer(tap("Red kettle", "row")), shop).act)
    }

    @Test fun protectedAndPrivateControlsAreNeverMatched() {
        val secret = ScreenView("a", "App", listOf(item(1, "field", "", 100, true, "PIN").copy(secret = true)))
        assertTrue(act(answer(step("""{"op":"Type","target":{"label":"PIN","role":"field","x":-1,"y":-1},"text":"1234","submit":false}""")), secret).act is Act.Later)
        assertTrue(act(answer(tap("Blue kettle", "row")), shop.copy(secret = true)).act is Act.Later)
    }

    /** Each kind is a final step like any other and differs in what it is called. A final step without one is the general one. */
    @Test fun aFinalStepSaysItsKindInItsEffect() {
        val kinds = mapOf("COMMIT_SEND" to AgentGate.Kind.SEND, "COMMIT_CALL" to AgentGate.Kind.CALL, "COMMIT_BUY" to AgentGate.Kind.BUY,
            "COMMIT_POST" to AgentGate.Kind.POST, "COMMIT_DELETE" to AgentGate.Kind.DELETE, "COMMIT" to AgentGate.Kind.OTHER)
        val offered = ((((LineWire.schema["properties"] as Map<*, *>)["steps"] as Map<*, *>)["items"] as Map<*, *>)["properties"] as Map<*, *>)["effect"] as Map<*, *>
        assertEquals(setOf("NONE", "CHANGE") + kinds.keys, (offered["enum"] as List<*>).toSet())
        for ((said, kind) in kinds) {
            val here = act(answer(tap("Blue kettle", "row", effect = said)), shop)
            assertEquals(said, Effect.COMMIT to kind, here.effect to here.kind)
            assertEquals(said, AgentWire.effect(here))
            assertTrue(said, LineWire.decode(answer(open("Lab Shop"), tap("Buy", effect = said)), shop).following.isEmpty())
            val plain = AgentWire.parse(mapOf("note" to "Going on", "effect" to said, "act" to mapOf("op" to "Tap", "ref" to 1)))
            assertEquals(said, Effect.COMMIT to kind, plain.effect to plain.kind)
            val outer = act(answer(tap("Sell", effect = said)), shop)
            assertEquals(said, AgentWire.effect(outer))
            val later = outer.act as Act.Later
            assertEquals(said, Effect.COMMIT to kind, later.step.plainDecision().let { it.effect to it.kind })
        }
        for (bad in listOf("COMMIT_REPLACE", "COMMIT_", "CHANGE_SEND")) assertEquals(bad, LineWire.Reason.FORM, why(answer(tap("Buy", effect = bad))))
    }

    @Test fun aFinalActionComesAloneAlsoWhenThePhoneMakesItFinal() {
        val call = """{"op":"Request","action":"android.intent.action.CALL","uri":"tel:5550100","app":"","mime":"","extras":[],"screen":false}"""
        val alone = act(answer(step(call)))
        assertEquals(Effect.COMMIT, alone.effect)
        // Behind another step it is left out, and so is what stands behind a step that goes alone. The planner is asked again.
        for (more in listOf(answer(tap("Blue kettle", "row"), tap("Buy", effect = "COMMIT")), answer(open("Lab Shop"), step(call)),
            answer(step("""{"op":"LookCloser","left":0,"top":0,"right":9,"bottom":9}"""), open("Lab Shop")),
            answer(step("""{"op":"Recall","words":["a"],"from":"","to":""}"""), open("Lab Shop"))))
            assertTrue(more, LineWire.decode(more, shop).let { it.following.isEmpty() && it.effect != Effect.COMMIT })
        for (bad in listOf(answer(step(call), open("Lab Shop")), answer(step("""{"op":"Tap","ref":2}""")),
            answer(finish("a", "b"), open("Lab Shop")), answer(*Array(5) { open("Lab Shop") })))
            assertTrue(bad, runCatching { LineWire.decode(bad, shop) }.isFailure)
    }
}