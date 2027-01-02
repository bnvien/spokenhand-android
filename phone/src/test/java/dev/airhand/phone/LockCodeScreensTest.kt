package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/**
 * Lock-code screens such as "Confirm your PIN" are no longer blocked by their titles.
 * They are read like any page, and the PIN, pattern or password field itself stays closed by its own properties.
 * Password managers, authenticators and the password-manager page stay blocked ([BlockedScreens]).
 */
class LockCodeScreensTest {
    private val lockTitles = listOf("Confirm your PIN", "Confirm your pattern", "Confirm your password", "Enter your PIN",
        "Re-enter your PIN", "Re-enter your password", "Choose a screen lock", "Verify it’s you", "Verify it's you")
    private val value = "482691"
    private fun label(text: String, top: Int) = RawNode("TextView", text = text, bounds = listOf(40, top, 900, top + 36))
    private fun field(top: Int = 400, id: String = "", hint: String = "", password: Boolean = false, text: String = value) =
        RawNode("EditText", id = id, text = if (password) "" else text, hint = hint, bounds = listOf(100, top, 900, top + 80),
            editable = true, password = password)
    private fun window(app: String, title: String, vararg kids: RawNode) =
        RawWindow("app", app, title, RawNode("FrameLayout", bounds = listOf(0, 0, 1000, 1000), children = kids.toList()), true, listOf(0, 0, 1000, 1000))
    private fun read(window: RawWindow) = ScreenReader.summarize(listOf(window), 1000, 1000, { "App" })

    private fun assertClosed(name: String, screen: RawWindow) {
        val (summary, reason) = read(screen)
        assertNull(name, reason)
        val view = checkNotNull(summary).view
        assertTrue(name, name in ScreenJson.view(view))
        assertFalse(name, value in ScreenJson.view(view))
        val secret = view.items.single { it.editable }
        assertTrue(name, secret.secret)
        assertEquals(name, "", secret.text + secret.hint)
        // A picture is black over the field and what stands beside it, and without that there is none.
        assertNull(name, PictureBlock.from(listOf(screen)))
        val black = Blackout.of(listOf(screen))
        assertTrue(name, black.secret && black.boxes.values.flatten().any { it[0] <= 0 && it[1] <= 360 && it[2] >= 1000 && it[3] >= 520 })
        assertEquals(name, PictureBlock.PRIVATE, view.pictureBlock)
        assertNotNull(name, CloserLook.refusal(view, Act.LookCloser(0, 0, 1000, 1000)))
        assertTrue(name, "private field" in checkNotNull(CloserLook.refusal(view, Act.LookCloser(100, 390, 900, 490))))
        assertEquals(name, FieldSwap.SECRET, FieldSwap.check(summary.sources[view.items.indexOf(secret)], "", "EditText", "", ""))
    }

    @Test fun lockCodeTitlesNoLongerBlockAndTheFlaggedFieldStaysClosed() {
        for (title in lockTitles) {
            assertFalse(title, BlockedScreens.screen(title))
            assertClosed(title, window("com.android.settings", title, label(title, 100), field(password = true)))
        }
    }

    @Test fun reviewRequiredPinIsStillPrivate() {
        val screen = window("fixture.account", "Access", field(hint = "Bank PIN (required)"))
        val view = checkNotNull(read(screen).first).view
        val pictures = listOf(screen)
        val visible = value in ScreenJson.view(view)
        val unmasked = PictureBlock.from(pictures) == null && Blackout.of(pictures).empty
        assertFalse("PIN in summary=$visible, capture unmasked=$unmasked", visible || unmasked)
    }

    /** Whatever stands around the word, and a pin on a map or a number that opens nothing is still an ordinary field. */
    @Test fun aFieldForAPinIsPrivateInAnyWordsAndOtherNumbersAreNot() {
        for (hint in listOf("Bank PIN (required)", "PIN *", "Card PIN", "Transaction PIN", "PIN for this device", "PIN (4 digits, required)", "pin required", "Your pin here"))
            assertClosed(hint, window("fixture.account", "Access", label(hint, 100), field(hint = hint)))
        for (id in listOf("pin_required", "pinEntryRequired")) assertClosed("Access", window("fixture.account", "Access", label("Access", 100), field(id = id)))
        for (hint in listOf("Drop a pin", "Name this pin", "Pin title", "Pin a place", "Shipping", "Amount (required)", "House number (required)", "Quantity", "Order number (required)")) {
            val view = checkNotNull(read(window("fixture.maps", "Places", field(hint = hint))).first).view
            assertTrue(hint, value in ScreenJson.view(view))
            assertNull(hint, view.pictureBlock)
        }
    }

    /** Settings' own lock-code field is "password_entry"; a PIN field can also say so only in its hint. */
    @Test fun aLockCodeFieldThePlatformDoesNotFlagIsClosedByItsOwnIdOrHint() {
        for (unflagged in listOf(field(id = "password_entry"), field(id = "pinEntry"), field(hint = "PIN"), field(hint = "Enter your PIN"),
            field(hint = "Password"), field(hint = "Enter your password")))
            for (title in lockTitles) assertClosed(title, window("com.android.settings", title, label(title, 100), unflagged))
    }

    /** A pattern is drawn on a grid, not typed into a field, so there is no value to read. The page is read. */
    @Test fun aPatternPageIsReadLikeAnyPage() {
        val grid = RawNode("LockPatternView", id = "lockPattern", bounds = listOf(100, 400, 900, 900), clickable = true)
        val (summary, reason) = read(window("com.android.settings", "Confirm your pattern", label("Confirm your pattern", 100), grid))
        assertNull(reason)
        assertTrue("Confirm your pattern" in ScreenJson.view(checkNotNull(summary).view))
    }

    @Test fun passwordManagersAuthenticatorsAndThePasswordManagerPageStayBlocked() {
        for (title in listOf("Password Manager", "Google Password Manager"))
            assertEquals(title, Private.BLOCKED, read(window("com.android.settings", title, label(title, 100))).second)
        for (app in BlockedScreens.apps)
            assertEquals(app, Private.BLOCKED, read(window(app, "Vault", label("Vault", 100))).second)
    }

    private fun box(role: String, vararg kids: RawNode, click: Boolean = false, scroll: Boolean = false, text: String = "", desc: String = "", heading: Boolean = false, top: Int = 200, visible: Boolean = true) =
        RawNode(role, text = text, desc = desc, bounds = listOf(0, top, 1000, top + 80), clickable = click, scrollable = scroll, heading = heading, children = kids.toList(), visible = visible)

    /** A way to the password manager is not the password manager. */
    @Test fun aRowThatLeadsToThePasswordManagerLeavesItsPageOpen() {
        val name = "Google Password Manager"
        for ((what, row) in listOf(
            "a row" to box("LinearLayout", label(name, 200), click = true),
            "a button" to box("Button", text = name, click = true),
            "an icon" to box("ImageButton", desc = "Password Manager", click = true),
            "a line in a list" to box("RecyclerView", box("LinearLayout", label(name, 200)), box("LinearLayout", label("Payment methods", 300)), scroll = true),
            "a message" to box("ListView", label("Password Manager", 200), scroll = true))) {
            val page = window("com.android.chrome", "Settings", label("Settings", 40), row, label("Privacy and security", 600))
            val (summary, reason) = read(page)
            assertNull(what, reason)
            assertNull(what, PictureBlock.from(listOf(page)))
            assertTrue(what, "Password Manager" in ScreenJson.view(checkNotNull(summary).view))
        }
    }

    @Test fun thePageItselfStaysClosedByItsTitleOrHeading() {
        val name = "Google Password Manager"
        for ((what, page) in listOf(
            "window title" to window("com.android.chrome", name, label("Checkup", 200)),
            "line at the top" to window("com.google.android.gms", "", box("Toolbar", box("ImageButton", desc = "Navigate up", click = true), label(name, 60)),
                box("RecyclerView", label("shop.example", 300), label("bank.example", 400), scroll = true)),
            "name of the bar" to window("com.google.android.gms", "", box("ViewGroup", desc = name), box("RecyclerView", label("shop.example", 300), scroll = true)),
            "heading on a web page" to window("com.android.chrome", "Chrome", box("WebView", box("View", text = "Password Manager", heading = true), label("shop.example", 300), scroll = true)))) {
            assertEquals(what, Private.BLOCKED, read(page).second)
            assertEquals(what, PictureBlock.PRIVATE, PictureBlock.from(listOf(page)))
        }
        // The exact text of a page is read further than what is in sight.
        val scrolled = box("WebView", box("View", text = "Password Manager", heading = true, visible = false), label("shop.example", 300), scroll = true)
        assertFalse(ScreenReader.blockedPage(scrolled))
        assertTrue(ScreenReader.blockedPage(scrolled, hidden = true))
    }

    @Test fun reviewManagerHeadingInsideClickableWebViewStaysClosed() {
        val page = window("com.android.chrome", "Chrome", RawNode("WebView",
            bounds = listOf(0, 100, 1000, 1000), clickable = true, scrollable = true,
            children = listOf(box("View", text = "Password Manager", heading = true), label("garden.example", 300))))
        val listed = read(page).first?.let { "garden.example" in ScreenJson.view(it.view) } == true
        val pictured = PictureBlock.from(listOf(page)) == null
        assertFalse("Manager in summary=$listed, picture allowed=$pictured", listed || pictured)
    }

    /** Some apps make the whole page take a tap, to put the keyboard away. A link, a card or the only row of a menu is still a way there. */
    @Test fun aPageThatTakesATapIsStillThePageAndALinkIsStillALink() {
        val name = "Google Password Manager"
        fun page(size: Int, vararg kids: RawNode) = window("com.google.android.gms", "", RawNode("ViewGroup", bounds = listOf(0, 0, 1000, size), clickable = true, children = kids.toList()))
        val back = box("ImageButton", desc = "Navigate up", click = true, top = 20)
        val whole = page(1000, back, label(name, 60), box("RecyclerView", label("garden.example", 300), scroll = true))
        assertEquals(Private.BLOCKED, read(whole).second)
        assertEquals(PictureBlock.PRIVATE, PictureBlock.from(listOf(whole)))
        for ((what, open) in listOf(
            "a search result" to window("com.android.chrome", "Chrome", box("WebView", box("View", box("View", text = name, heading = true), click = true), label("garden.example", 400), scroll = true)),
            "a card with a button" to page(300, label(name, 60), box("Button", text = "Open", click = true)),
            "the only row of a menu" to page(1000, label(name, 60)))) {
            val (summary, reason) = read(open)
            assertNull(what, reason)
            assertNull(what, PictureBlock.from(listOf(open)))
            assertTrue(what, name in ScreenJson.view(checkNotNull(summary).view))
        }
    }

    /** Nothing of a closed page is told, only that it is one, and that it can be left. */
    @Test fun aClosedPageCanBeLeft() {
        val view = PrivateScreens.view("com.x8bit.bitwarden", "Vault app")
        assertTrue(view.unreadable && view.secret)
        assertEquals(PrivateScreens.NOTE, view.items.single().text)
        assertEquals(FeedbackKind.PRIVATE_PAGE, PrivateScreens.notice(view))
        assertNull(view.picture)
        assertEquals(PhoneNow.HIDDEN, PhoneNow.of(view).brief)
        val maps = ScreenView("maps", "Maps", listOf(ScreenItem(1, "text", "Nearby")))
        for (act in listOf(Act.Home, Act.Back, Act.OpenApp("Maps"))) {
            val done = mutableListOf<Act>()
            val asked = mutableListOf<String>()
            val hands = object : Hands {
                var now = view
                override fun apps() = listOf("Maps")
                override fun observe() = now
                override fun perform(act: Act, view: ScreenView): Done { done += act; now = maps; return Done.Changed(now) }
            }
            val brain = object : Brain {
                override val info = EngineInfo(Part.BRAIN, "fake", "Test", Runs.PHONE)
                override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>, permit: AccessWindow, run: String): Decision {
                    asked += ScreenJson.view(view)
                    return if (view.secret) Decision(act, "Leaving") else Decision(Act.GiveUp("Done"), "Done")
                }
            }
            val result = AgentLoop(brain, hands, AccessWindow.agent({ 1L }) { true }).start("Show me what is nearby", "run")
            assertEquals("$act ${result.summary}", listOf(act), done)
            assertTrue(PrivateScreens.NOTE in asked.first())
        }
        // The hands themselves touch nothing there: only a step that needs no page goes on without one.
        AppSource.once("unreadable?.takeIf { navigation && !finalStep }?.let(::unreadableLook)")
    }

    @Test fun aClosedPageAndroidHidesCanBeLeftToo() {
        fun hidden(title: String, app: String = "", kind: String = "app", focused: Boolean = true) = RawWindow(kind, app, title, null, focused, id = 7)
        val vault = "com.x8bit.bitwarden"
        assertEquals(HiddenWindow.Page(vault, closed = true), HiddenWindow.closed(hidden("My vault"), vault))
        assertEquals("", HiddenWindow.closed(hidden("Password Manager"), "com.android.settings")?.title)
        assertNull(HiddenWindow.ordinary(hidden("My vault"), vault))
        for (other in listOf(hidden("My vault", kind = "dialog"), hidden("My vault", focused = false), hidden("My vault", "com.example.other")))
            assertNull(HiddenWindow.closed(other, vault))
        assertNull(HiddenWindow.closed(hidden("Internet"), "com.android.settings"))
        assertNull(HiddenWindow.closed(hidden("My vault"), null))
    }
}
