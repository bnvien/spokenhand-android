package dev.airhand.phone

import java.io.File
import org.junit.Assert.*
import org.junit.Test

/** A page where credentials are entered is not read at all. Ordinary pages stay open. */
class PrivateScreensTest {
    private val value = "zq4498"
    private fun node(role: String = "LinearLayout", text: String = "", desc: String = "", hint: String = "", id: String = "", box: List<Int> = listOf(40, 250, 900, 290),
                     kids: List<RawNode> = emptyList(), clickable: Boolean = false, editable: Boolean = role == "EditText", secret: Boolean = false, password: Boolean = false,
                     scroll: Boolean = false, unread: Boolean = false, focused: Boolean = false, visible: Boolean = true, enabled: Boolean = true) =
        RawNode(role, id, text, desc, hint, box, visible = visible, enabled = enabled, clickable = clickable, editable = editable, scrollable = scroll,
            focused = focused, password = password, children = kids, secret = secret || password, unread = unread)
    private fun label(text: String, top: Int = 100, left: Int = 40, right: Int = 900, clickable: Boolean = false) =
        node("TextView", text, box = listOf(left, top, right, top + 36), clickable = clickable)
    private fun field(text: String = value, hint: String = "", id: String = "", desc: String = "", top: Int = 280, left: Int = 100, right: Int = 900, editable: Boolean = true,
                      secret: Boolean = false, password: Boolean = false, focused: Boolean = false, visible: Boolean = true) =
        node("EditText", text, desc, hint, id, listOf(left, top, right, top + 80), editable = editable, secret = secret, password = password, focused = focused, visible = visible)
    private fun window(vararg kids: RawNode, kind: String = "app", focused: Boolean = true, box: List<Int> = listOf(0, 0, 1000, 1000), title: String = "", lost: Boolean = false) =
        RawWindow(kind, "a", title, node("FrameLayout", box = box, kids = kids.toList()), focused, box, lost)
    private val keyboard = RawWindow("keyboard", "k", "", null)
    private fun read(vararg windows: RawWindow) = ScreenReader.summarize(windows.toList(), 1000, 1000, { "App" })

    private fun open(name: String, vararg windows: RawWindow): ScreenView {
        val (summary, reason) = read(*windows)
        assertNull(name, reason)
        return checkNotNull(summary).view
    }

    private fun privateFields(check: (String, RawWindow) -> Unit) {
        assertTrue(Languages.now.isEnglish)
        for (name in listOf("Verification code", "Card number", "Mã xác minh", "Số thẻ", "Mật khẩu", "Mã xác nhận"))
            for (text in listOf("", value)) for (box in listOf(field(text, hint = name), field(text, desc = name), field(text, id = name)))
                check(name, window(label("Apricot"), box))
    }

    @Test fun aPrivateNameHidesTheFieldInEitherLanguage() = privateFields { name, page ->
        val view = open(name, page)
        val box = view.items.single { it.editable }
        assertTrue(name, box.secret && box.text.isEmpty() && box.hint.isEmpty())
        assertFalse(name, value in ScreenJson.view(view))
        assertTrue("Apricot" in ScreenJson.view(view))
    }

    @Test fun aPrivateNameCoversTheFieldInThePicture() = privateFields { name, page ->
        val mask = Blackout.of(listOf(page))
        assertTrue(name, mask.secret)
        assertEquals(name, listOf(listOf(0, 240, 1000, 400)), mask.boxes[page.id])
    }

    @Test fun typeRefusesAPrivateNameInEitherLanguage() = privateFields { name, page ->
        val view = open(name, page)
        val edit = Act.Type(view.items.single { it.editable }.ref, "peach")
        assertTrue(name, AgentGate.classify(view, emptyList(), Decision(edit, "Fill")) is AgentGate.Check.HandOver)
    }

    @Test fun anEditorsOwnFloatingLabelCountsToo() {
        for (name in listOf("Password", "Số thẻ")) for (text in listOf("", value)) {
            val box = node("EditText", text, kids = listOf(label(name, 250)))
            val page = window(label("Pear"), box)
            assertTrue(name, open(name, page).items.single { it.editable }.secret)
            assertTrue(name, Blackout.of(listOf(page)).secret)
        }
        val button = label("Show password", 250, clickable = true)
        assertFalse(node("EditText", value, kids = listOf(button)).secret)
        assertFalse(node("EditText", "Password", hint = "Find", kids = listOf(label("Password"))).secret)
    }

    @Test fun otherCodesAndNumbersRemainOrdinary() {
        for (name in listOf("Mã giảm giá", "Mã bưu chính", "Số nhà", "Số điện thoại", "Tên đăng nhập", "Ngày hết hạn",
                "Loyalty-card number", "Gift card number", "Promo code")) {
            val page = window(label("Mã xác minh"), field(value, name))
            assertTrue(name, value in ScreenJson.view(open(name, page)))
            assertTrue(name, Blackout.of(listOf(page)).empty)
        }
        for (name in listOf("Mã OTP", "Mã CVC", "CVV/CVC", "Ngày hết hạn thẻ", "Ngày hết hạn của thẻ",
                "MÃ XA\u0301C MINH", "Số\u00a0thẻ", "Khóa API", "API key", "Gift card number / Mã xác nhận"))
            assertTrue(name, PrivateScreens.named(name))
    }

    @Test fun thePasswordManagerTitleClosesThePageButItsLinkDoesNot() {
        val title = "Trình quản lý mật khẩu của Google"
        assertEquals(Private.BLOCKED, read(window(label(title))).second)
        open(title, window(label(title, clickable = true)))
    }

    @Test fun ordinaryPagesStayOpen() {
        fun bubbles(vararg texts: String) = node("RecyclerView", box = listOf(0, 100, 1000, 770), scroll = true,
            kids = texts.mapIndexed { i, text -> node(kids = listOf(label(text, 770 - (texts.size - i) * 50, clickable = i % 2 == 0)), box = listOf(0, 770 - (texts.size - i) * 50, 1000, 820 - (texts.size - i) * 50)) })
        for (last in listOf("The door code is 4826", "Password", "PIN", "My password is $value", "Enter the code 4826", "Show password", "Verification code", "Your verification code is 482691")) {
            assertTrue(last, last in ScreenJson.view(open(last, window(label("Robin Cole", 30), bubbles("Hi", last), field("", "Message", top = 780)))))
            open("$last, composer without a name", window(label("Robin Cole", 30), bubbles("Hi", last), field("", top = 780)))
            open("$last, no list", window(label("Robin Cole", 30), label(last, 740), field("", "Text message", top = 780)))
        }
        for (row in listOf("Passwords & accounts", "Passwords, passkeys & accounts", "Make passwords visible", "Screen lock · PIN", "Fingerprint, PIN, password", "Change password"))
            open(row, window(field("", "Search settings", top = 40), label("Passwords & accounts", 130), label(row, 180, clickable = true)))
        open("no field", window(label("Password"), label("Show password", 200)))
        open("contact", window(*listOf("First name", "Last name", "Company", "Phone", "Email", "Notes", "Address", "ZIP code").flatMapIndexed { i, name -> listOf(label(name, 50 + i * 110), field("", name, top = 90 + i * 110)) }.toTypedArray()))
        open("contact labels only", window(*listOf("First name", "Phone", "Postal code", "Country code").flatMapIndexed { i, name -> listOf(label(name, 50 + i * 130), field("", top = 90 + i * 130)) }.toTypedArray()))
        open("search", window(field("password reset", "Search", id = "search_box"), label("Password reset help", 400), label("What is a PIN?", 440)))
        for (other in listOf("Enter promo code", "Gift card code", "Booking code", "Code", "Subject", "Pin a place", "Expires")) open(other, window(label(other), field("")))
        for (hint in listOf("Message", "Search maps", "Name this pin", "Pinned notes", "Opinion", "Title", "Add a note", "Shipping", "Discount code", "Expiry")) open(hint, window(label("Welcome"), field("", hint)))
        open("note", window(field("Password", "Title", top = 100), field("Wi-Fi password: $value", "Note", top = 300)))
        open("mail", window(label("Password", 300), field("", "Reply", top = 380)))
        open("address bar", window(field("example.com/login", "Search or type web address", id = "url_bar", top = 30), label("Password help", 130)))
    }

    // A card number that pays for nothing.
    @Test fun aNumberThatPaysForNothingIsAnOrdinaryField() {
        for (name in listOf("Loyalty card number", "Library card number", "Gift card number", "giftCardNumber", "membership_card_number", "Customer card no", "Member card number",
                "Enter your loyalty card number", "16-digit gift card number", "10-digit mobile number", "10 digit phone number", "8 digit order number", "Enter 10 digit cell phone number",
                "9 digit membership number")) {
            assertFalse(name, PrivateScreens.named(name))
            assertTrue(name, "4826" in ScreenJson.view(open(name, window(label("Welcome"), field("4826", name)))))
        }
    }

    @Test fun cardsCodesAndPasswordsStayClosed() {
        for (name in listOf("Card number", "Credit card number", "Debit card number", "Payment card number", "cardNumber", "card_no", "CC number", "CVV", "CVC", "MM/YY", "Card expiry",
                "Security code", "One-time code", "6-digit code", "6 digit number", "4 digit PIN", "Enter the 6-digit number we sent", "6-digit mobile code", "Password", "PIN", "otp1",
                "Loyalty or credit card number", "Gift card number or credit card number", "Gift card number and PIN", "Gift card security code", "Customer card number (debit)",
                "Bank customer card number", "Loyalty card password", "Store card number", "Rewards card number", "OTP sent to your 10-digit mobile number",
                "6-digit code sent to your 10 digit mobile number", "10 digit number"))
            assertTrue(name, PrivateScreens.named(name))
        // One closed name is enough, whatever the others say.
        assertTrue(PrivateScreens.named("Gift card number", "credit_card_number"))
    }

    @Test fun recordedScreensStayOpen() {
        var read = 0
        for (file in File("src/test/resources/screens").listFiles()!!.filter { it.name.endsWith(".windows.json") }) {
            val (windows, width, height) = ScreenJson.readWindows(file.readText())
            val reason = ScreenReader.summarize(windows, width, height, { "App" }).second
            if (reason == null) read++ else assertEquals(file.name, Private.BLOCKED, reason)
        }
        assertTrue(read > 15)
    }

    @Test fun aPartThatWasNotReadSilencesWhatIsAroundIt() {
        val missing = node(desc = "value $value", unread = true)
        val view = open("missing", window(node(desc = "outer $value", text = value, kids = listOf(missing, label("Sibling", 400)), clickable = true), label("Visible", 500)))
        assertTrue(view.partial)
        assertFalse(value in view.toString() + ScreenJson.view(view))
        assertTrue("Visible" in ScreenJson.view(view))
        // Someone can type, and nothing that was read has the focus.
        assertTrue(open("typing unseen", window(missing, label("Welcome")), keyboard).partial)
        assertTrue(open("focus unseen", window(missing, label("Welcome"), lost = true)).partial)
        open("typing seen", window(missing, field("", "Message", focused = true)), keyboard)
    }
}
