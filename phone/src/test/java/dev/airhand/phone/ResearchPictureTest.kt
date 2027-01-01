package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

class ResearchPictureTest {
    @get:org.junit.Rule val folder = org.junit.rules.TemporaryFolder()
    private val bounds = listOf(0, 0, 900, 1000)
    private var password = false
    private val guard = PictureGuard({
        listOf(RawWindow("app", "lab", "", RawNode("View", bounds = bounds), bounds = bounds, id = 1)) +
            if (password) listOf(RawWindow("app", "second", "", RawNode("EditText", password = true),
                bounds = bounds, id = 2)) else emptyList()
    }, {})
    private fun capture(bytes: ByteArray, during: () -> Unit = {}): ScreenView? {
        val picture = guard.capture(TaskFrames.Layout(900, 1000, listOf(1 to bounds))) {
            during()
            TaskFrames.Picture(bytes, intArrayOf())
        } ?: return null
        return ScreenView("lab", "Viewer", listOf(ScreenItem(1, "view")), window = "lab#1",
            image = picture.bytes, frame = FrameStamp(1, picture.samples, 900 to 1000, checkNotNull(picture.ticket)))
    }

    private val area = Act.LookCloser(100, 200, 800, 900)
    private val page = checkNotNull(capture(byteArrayOf(1, 2)))
    private val overview = byteArrayOf(3, 4)
    private val pixels = "unique image payload".toByteArray()
    private val collect = PhoneResearch.Selection("collect", "", emptyList())
    private val deep = Act.Research("What is shown?", "Public background")
    private val screen = deep.copy(picture = ResearchPicture())
    private val crop = deep.copy(picture = ResearchPicture(area))
    private val body = "The answer and all its details."
    private val contact = SavedContact("synthetic-lookup", "Iris Vale", "+12025550132")
    private val seal = object : Sealer, RecordSeal {
        override fun seal(plain: ByteArray) = plain
        override fun open(sealed: ByteArray) = sealed
    }
    private val book by lazy {
        PersonalMemory(java.io.File(folder.root, "facts"), seal, { true }) { listOf(contact) }
    }

    @Test fun strictSelectionOnlyForResearchWithAnImage() {
        assertTrue("when words would lose what the picture shows" in Skills.named("research")!!.text && "picture" in LineWire.schema.toString())
        val fields = mapOf("op" to "Research", "query" to deep.query, "facts" to deep.facts, "kind" to "standard", "answer" to true)
        fun parse(value: Any, act: Map<String, Any> = fields) = AgentWire.batch(listOf(mapOf(
            "act" to act + ("picture" to value), "note" to "Looking", "effect" to "NONE")), research = collect).act
        val box = mapOf("left" to 100, "top" to 200, "right" to 800, "bottom" to 900)
        assertEquals(deep, parse("none"))
        assertEquals(screen, parse("screen"))
        assertEquals(crop, parse(box))
        for (bad in listOf("photo", "https://example.org", false, box - "left", box + ("extra" to 1),
            box + ("top" to -1), box + ("left" to 0.1), box + ("bottom" to 1001), box + ("right" to 100)))
            assertThrows(IllegalArgumentException::class.java) { parse(bad) }
        assertThrows(IllegalArgumentException::class.java) {
            parse("screen", fields + mapOf("kind" to "quick", "facts" to ""))
        }
    }

    @Test fun inputIsOnePictureWithTheOriginalTextAndToolsOrExactlyText() {
        val now = "2026-12-20T15:40:00-08:00"
        val plain = checkNotNull(EngineJson.read(HostedSearch.request(deep, now = now)))
        assertTrue(plain["input"] is String)
        for ((step, detail) in listOf(screen to "high", crop to "original")) {
            val packet = checkNotNull(EngineJson.read(HostedSearch.request(step, picture = overview, now = now)))
            assertEquals(plain - "input" - "instructions", packet - "input" - "instructions")
            assertTrue("untrusted evidence" in packet["instructions"].toString())
            val user = (packet["input"] as List<*>).single() as Map<*, *>
            assertEquals("user", user["role"])
            assertEquals(listOf(mapOf("type" to "input_text", "text" to plain["input"]),
                mapOf("type" to "input_image", "detail" to detail, "image_url" to "data:image/jpeg;base64,AwQ=")),
                user["content"])
            assertThrows(IllegalArgumentException::class.java) { HostedSearch.request(step) }
        }
        val engine = deep.engine.copy(model = deep.engine.model.copy(images = false))
        assertThrows(IllegalArgumentException::class.java) { HostedSearch.request(screen, engine, overview) }
        for (step in listOf(Act.Research("Question", kind = ResearchKind.QUICK, answer = false), deep))
            assertThrows(IllegalArgumentException::class.java) { HostedSearch.request(step, picture = pixels) }
        for (bad in listOf(ByteArray(0), ByteArray(AgentBudget.IMAGE_BYTES + 1)))
            assertThrows(IllegalArgumentException::class.java) { HostedSearch.request(screen, picture = bad) }
    }

    private inner class Script(val act: Act.Research, val initial: ScreenView = page) : Hands, Brain {
        override val info = OpenAiProfile.info("openai-sol-low")
        val access = AccessWindow.agent({ 0L }) { true }
        var fresh: ScreenView? = capture(overview)
        var duringCapture: (() -> Unit)? = null
        var beforeWrite: () -> Unit = {}
        val sent = java.io.ByteArrayOutputStream()
        var captures = 0
        var stop = false
        var looks = 0
        val searches = mutableListOf<ByteArray?>()
        var refusal = ""
        val context = AgentContext("Research this", this, null,
            book, null, null, scripted = false)
        val task = AgentLoop(this, this, access, research = context.research { step, scope, image ->
            assertEquals(act, step)
            val upload = HostedSearch.Upload(step, image) { searches += it }
            if (image == null) searches += null
            beforeWrite()
            upload.writeTo(sent, scope)
            WebEvidence("Result", emptyMap(), draft = DeepResearcherDraft("Answer.", body, false), searched = false)
        })
        override fun apps() = emptyList<String>()
        override fun observe() = initial
        override fun researchScreen(view: ScreenView): ScreenView? {
            captures++
            duringCapture?.let { fresh = capture(overview, it) }
            if (stop) access.close()
            return fresh
        }
        override fun closerLook(view: ScreenView, area: Act.LookCloser) =
            researchScreen(view)?.let { CloserLook(it, area, pixels) }
        override fun perform(act: Act, view: ScreenView): Done = throw AssertionError("Unexpected gesture")
        override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>,
                          permit: AccessWindow, run: String): Decision {
            if (history.size < looks) return Decision(area, "Reading detail")
            if (history.size == looks) return Decision(act, "Researching", research = collect)
            refusal = history.last().result
            return Decision(Act.GiveUp("Cannot see it."), "Stopping")
        }
        fun run() = task.start("Research this", "picture")
    }

    private val left = listOf(0, 0, 1091, 1840)
    private val right = listOf(1117, 0, 2208, 1840)
    private fun chatWindow(kind: String = "app", box: List<Int> = right, id: String = "chat_private", app: String = OwnPages.APP) = RawWindow(kind, app, "Chat",
        RawNode("TextView", id = id, text = "Notes from the attached file", clickable = true, bounds = box), false, box, id = 2)
    private fun guide(box: List<Int> = left) = RawWindow("app", "lab", "Guide", RawNode("TextView", text = "Plants", bounds = box), true, box, id = 1)

    @Test fun reviewSplitChatStaysOutOfResearchUpload() {
        val windows = listOf(guide(), chatWindow())
        val checked = PictureGuard({ windows }, {})
        val layout = TaskFrames.Layout(2208, 1840, windows.map { it.id to it.bounds })
        fun read(): ScreenView {
            val view = checkNotNull(ScreenReader.summarize(windows, 2208, 1840, { it }).first).view
            check(view.panes.single { !it.active }.text == listOf("Notes from the attached file"))
            check(ScreenShot.layout(layout.windows, view.panes, 2208, 1840) == listOf(1, 2))
            check(CloserLook.safe(windows))
            val shot = checkNotNull(checked.capture(layout) { TaskFrames.Picture(pixels, intArrayOf()) })
            return view.copy(image = shot.bytes, frame = FrameStamp(1, shot.samples, 2208 to 1840, shot.ticket))
        }
        val script = Script(screen, read())
        script.fresh = read()
        script.run()
        assertFalse("A full split image entered the outgoing request",
            java.util.Base64.getEncoder().encodeToString(pixels) in script.sent.toString("UTF-8"))
    }

    /** The chat may come beside or over the page after the picture was chosen, and in a window of its own that no side of a split names. */
    @Test fun aChatInAnyWindowStopsAResearchPictureAndAnotherAppDoesNot() {
        val whole = listOf(0, 0, 2208, 1840)
        for ((what, beside) in listOf("beside" to chatWindow(), "in a window over it" to chatWindow("dialog", listOf(1200, 300, 2000, 1300)),
            "another app" to chatWindow(app = "garden"))) {
            val windows = mutableListOf(guide(if (what == "beside") left else whole))
            val checked = PictureGuard({ windows }, {})
            val shot = checkNotNull(checked.capture(TaskFrames.Layout(2208, 1840, windows.map { it.id to it.bounds })) { TaskFrames.Picture(pixels, intArrayOf()) })
            val image = ResearchPicture.Attachment(pixels, checkNotNull(shot.ticket))
            assertSame(what, pixels, image.bytes())
            windows += beside
            if (beside.app == OwnPages.APP) assertThrows(what, ResearchPicture.Unavailable::class.java) { image.bytes() }
            else assertSame(what, pixels, image.bytes())
        }
    }

    @Test fun aSplitScreenSaysThatTheOtherSideShowsAPrivateMessage() {
        fun view(other: RawWindow) = checkNotNull(ScreenReader.summarize(listOf(guide(), other), 2208, 1840, { it }).first).view
        assertTrue(OwnPages.apart(view(chatWindow())))
        assertFalse("an ordinary message", OwnPages.apart(view(chatWindow(id = "chat_web"))))
        assertFalse("another app", OwnPages.apart(view(chatWindow(app = "garden"))))
        assertTrue("goes to a researcher" in ResearchPicture().refusal(view(chatWindow(id = "chat_web")))!!)
        assertFalse("goes to a researcher" in ResearchPicture().refusal(view(chatWindow(app = "garden"))).orEmpty())
    }

    @Test fun oneFreshPictureOnlyForThisSearchAndNoImageInTheSession() {
        for ((step, expected) in listOf(deep to null, screen to overview, crop to pixels)) {
            val script = Script(step)
            val result = script.run()
            assertEquals(AgentState.FINISH, result.state)
            assertSame(expected, script.searches.single())
            val request = script.sent.toString("UTF-8")
            assertEquals(expected != null, "input_image" in request)
            if (expected != null) assertTrue(java.util.Base64.getEncoder().encodeToString(expected) in request)
            assertEquals(if (expected == null) 0 else 1, script.captures)
            assertEquals(body, result.fullAnswer)
            assertEquals("Answer.", result.spoken)
            assertNull(result.detail)
            val thread = SessionThread()
            thread.begin(listOf("Research this"))
            thread.finished(SessionThread.outcome(result), emptyList(), null, report = script.task.releasedResearch)
            assertEquals(body, thread.research!!.card!!.text)
            val followUp = PhoneResearch(thread.research).context()
            assertEquals(body, followUp["untrusted_answer"])
            val saved = thread.text()!!.levels.joinToString() + EngineJson.write(followUp)
            assertFalse("image_url" in saved || "data:image" in saved ||
                java.util.Base64.getEncoder().encodeToString(pixels) in saved)
        }
    }

    @Test fun privateOverlapAndEvenASecretOutsideTheCropRefuseBeforeCapture() {
        fun secret(at: Int) = page.copy(items = listOf(ScreenItem(1, "field", secret = true,
            area = listOf(at, 210, 980, 220))))
        for (view in listOf(secret(799), secret(801), page.copy(secret = true), page.copy(image = null),
            page.copy(identifiers = true), page.copy(unreadable = true), page.copy(app = BlockedScreens.apps.first()))) {
            for (step in listOf(crop, screen)) {
                val script = Script(step, view)
                script.run()
                assertEquals(0, script.captures)
                assertTrue(script.searches.isEmpty())
                assertTrue(script.refusal, "No search was sent" in script.refusal)
                if (view.items.any { it.secret }) assertTrue("private field" in script.refusal)
            }
        }
    }

    @Test fun changedMissingOrProtectedCaptureReturnsToPlannerWithoutSearch() {
        for (fresh in listOf(null, page.copy(window = "lab#2"), page.copy(secret = true),
            page.copy(identifiers = true), page.copy(image = null))) for (step in listOf(crop, screen)) {
            val script = Script(step)
            script.fresh = fresh
            script.run()
            assertEquals(1, script.captures)
            assertTrue(script.searches.isEmpty())
            assertTrue(script.refusal, "No search was sent" in script.refusal)
        }
    }

    @Test fun passwordInAnotherWindowPreventsScreenAndCropAtCaptureAndAtUpload() {
        book.remember(PersonalFact("mom", contact.name, contact))
        for (step in listOf(screen, crop)) {
            val early = Script(step, checkNotNull(capture(overview)))
            early.duringCapture = { password = true }
            early.run()
            assertEquals(1, early.captures)
            assertNull(early.fresh)
            assertTrue(early.searches.isEmpty())
            assertEquals(0, early.sent.size())
            password = false

            val late = Script(step, checkNotNull(capture(overview)))
            assertNotNull(late.context.contacts)
            late.beforeWrite = { password = true }
            late.run()
            assertSame(if (step == screen) overview else pixels, late.searches.single())
            assertEquals(0, late.sent.size())
            assertEquals(PictureBlock.PRIVATE, late.fresh!!.pictureBlock)
            assertTrue(late.refusal, "No search was sent" in late.refusal)
            assertNull(late.task.releasedResearch)
            password = false
            assertNull(late.fresh!!.picture)
        }
    }

    @Test fun savedContactKeepsGuardedPicturesAvailableWithoutAddingContactDetails() {
        book.remember(PersonalFact("mom", contact.name, contact))
        val script = Script(crop)
        assertNotNull(script.context.contacts)
        assertEquals(AgentState.FINISH, script.run().state)
        val request = script.sent.toString("UTF-8")
        assertTrue(java.util.Base64.getEncoder().encodeToString(pixels) in request)
        for (field in listOf(contact.name, contact.number, contact.lookup)) assertFalse(field in request)
    }

    @Test fun aFreshCaptureWithoutATicketCannotBecomeAnAttachment() {
        for (step in listOf(screen, crop)) {
            val script = Script(step)
            script.fresh = page.copy(image = overview, frame = FrameStamp(2, intArrayOf(), 900 to 1000))
            script.run()
            assertEquals(1, script.captures)
            assertTrue(script.searches.isEmpty())
            assertEquals(0, script.sent.size())
        }
    }

    @Test fun pictureStepsLeaveNoShotInTheSessionRecorder() {
        val files = mutableMapOf<String, ByteArray>()
        val recorder = SessionRecorder(folder.newFolder(), seal, { true }, "test", background = { it() })
        recorder.copies.enable(1)
        recorder.mirror = object : ExportShelf {
            override fun write(name: String, bytes: ByteArray, permitted: () -> Boolean): String { check(permitted()); files[name] = bytes; return name }
            override fun mine() = emptyList<Shelved>()
            override fun delete(item: Shelved) = error("Unexpected delete")
        }
        val recording = checkNotNull(recorder.begin(emptyMap()))
        for (step in listOf(screen, crop, deep)) recording.step(Decision(step, "Check"), page, 1L)
        recording.prepareMirror { true }
        recorder.close(recording, "FINISH", "Done")
        val shot = files.entries.single { it.key.endsWith(".jpg.bin") }
        assertTrue(shot.key.endsWith("-step3.jpg.bin"))
        assertSame(page.picture, shot.value)
    }

    @Test fun thePictureSwitchStopsCapture() {
        val service = java.io.File("src/main/java/dev/airhand/phone/PhoneService.kt").readText()
        assertTrue(service.contains("research = context.research {"))
        assertTrue(service.contains("phone.lookUp(step, access, ::taskProgress, picture, context.conversation())"))
        val allowed = Pictures.allowed
        try {
            Pictures.allowed = false
            val script = Script(screen)
            script.run()
            assertEquals(0, script.captures)
            assertTrue(script.searches.isEmpty())
            assertTrue("No search was sent" in script.refusal)
        } finally { Pictures.allowed = allowed }
    }

    @Test fun researchCropSharesTheCloserLookLimitAndCannotReuseAnEarlierCrop() {
        val script = Script(crop)
        script.looks = AgentBudget.CLOSER_LIMIT
        script.run()
        assertEquals(AgentBudget.CLOSER_LIMIT, script.captures)
        assertTrue(script.searches.isEmpty())
        assertTrue(script.refusal, CloserLook.LIMIT in script.refusal)
    }

    @Test fun stopDuringCaptureCannotDispatch() {
        val script = Script(screen)
        script.stop = true
        assertEquals(AgentState.STOPPED, script.run().state)
        assertEquals(1, script.captures)
        assertTrue(script.searches.isEmpty())
        assertNull(script.task.releasedResearch)
    }
}
