package dev.airhand.phone

/** Field-level credential detection and messages for private pages.
 */
internal object PrivateScreens {
    /** All that a model learns. */
    const val NOTE = "This page asks for private details. $APP_NAME does not read or fill it. Go Back, go Home or open another app."
    /** What the person sees. */
    const val TOLD = "This page asks for a password or code. $APP_NAME stopped reading it."

    /** The same for a page where a field holds something that cannot be placed. */
    const val UNPLACED_NOTE = "A field on this page holds something private to the person. $APP_NAME does not read or fill this page. Go Back, go Home or open another app."
    const val UNPLACED_TOLD = "A field on this page holds text $APP_NAME can't place, so it stopped reading it."

    /** Stands in for the page. Nothing in it comes from the page. */
    fun view(app: String, appName: String, id: Long = 0, unplaced: Boolean = false) = ScreenView(app, appName, listOf(ScreenItem(1, "text", if (unplaced) UNPLACED_NOTE else NOTE)),
        partial = true, id = id, unreadable = true, secret = true)

    /** The planner sees the private-page notice or an explicit reason the picture is missing. */
    fun told(view: ScreenView) = view.unreadable && view.secret || Pictures.allowed && view.pictureBlock == PictureBlock.PRIVATE

    /** What the person is told about this page, or null when it can be read. */
    fun notice(view: ScreenView): FeedbackKind? = if (!view.unreadable || !view.secret) null
        else if (view.items.singleOrNull()?.text == UNPLACED_NOTE) FeedbackKind.UNPLACED_PAGE else FeedbackKind.PRIVATE_PAGE

    /** Without direction marks and zero-width characters, and with plain spaces, so that no test is fooled by them. */
    fun tidy(words: String) = buildString(words.length) { for (c in words) when (c.category) {
        CharCategory.FORMAT -> Unit
        CharCategory.SPACE_SEPARATOR -> append(' ')
        else -> append(c)
    } }

    // ---- The field's own words

    private const val CODE = """(?:(?:one time|onetime|verification|verify|security|authentication|authenticator|auth|login|sign in|sms|two factor|2 factor|2 step|backup|recovery) (?:code|password|passcode|pin)|(?:2 ?fa|mfa|tfa|two factor|2 factor|two step|2 step)(?: (?:code|pin|token|input|field))?)"""
    private const val CARD = """(?:(?:credit |debit |payment )?card (?:number|no)|credit card|debit card|cc number|cvv|cvc)"""
    private const val NAMES = """(?:password|passwd|pwd|passcode|pass code|passphrase|otp|totp|$CODE|$CARD)"""
    private const val LEAD = """(?:(?:please|enter|type|input|confirm|re enter|reenter|retype|repeat|create|choose|set|verify|your|the|a|an|new|old|current|existing|app|login|account|user|device|bank|atm|sim|mobile|edit text|edit|text|txt|et|input|field|m|wi fi|wifi|network|screen lock|\d+ digit|four digit|six digit|email|google|samsung) )*"""
    private const val TAIL = "again|here|below|required|optional|needed|is required|to continue"
    private val own = Regex("""\b$NAMES\b|\bcard expir\w*|\bmm yy\b""")
    // "Pin" is also a place on a map and something to keep at the top.
    private val pin = Regex("""^$LEAD(?:pin)(?: (?:code|number|digits?|entry|input|field|edit|edit text|text|box|view|\d+|$TAIL))*$|\bpin (?:code|number|entry)\b|\benter (?:your |the )?pin\b""")
    /** In capitals it is the number and never the place on a map: "Card PIN", "PIN for this device". */
    private val capitalPin = Regex("""\bPIN\b""")
    /** "The code we sent you", "6-digit code". */
    private val sent = Regex("""\bcode (?:that )?(?:we|was|has been|you (?:got|received|were)|sent|texted|e ?mailed|from (?:the |your )?(?:sms|text|e ?mail|app|authenticator))\b|\b(?:\d+|four|five|six|seven|eight) digit (?:\w+ )?(?:code|pin|number)\b""")

    /** otp1, pin_2, verificationCode1 and "Card-Number" as plain words. */
    private fun plain(words: String) = Route.words(words.replace(Regex("([a-z])([A-Z])"), "$1 $2").replace(Regex("([A-Z]{2,})([A-Z][a-z]{2,})"), "$1 $2")
        .replace(Regex("([A-Za-z])(\\d)"), "$1 $2").replace(Regex("(\\d)([A-Za-z])"), "$1 $2").replace(Regex("[_./-]"), " "))

    /** The ID, hint or description of a field names a credential. */
    fun named(vararg words: String?) = words.any { raw -> !raw.isNullOrBlank() && tidy(raw).let { clean ->
        val plain = plain(clean)
        val left = ordinary(plain)
        capitalPin.containsMatchIn(clean) || own.containsMatchIn(left) || pin.containsMatchIn(left) ||
            sent.containsMatchIn(left) && !harmless.containsMatchIn(left) ||
            Languages.all.any { it.namesField(if (it.isEnglish && left != plain) left else clean) }
    } }

    private const val HELD = "loyalty|library|gift|membership|member|customer"
    private const val COUNT = """(?:\d+|four|five|six|seven|eight) digits? """
    /** Numbers that pay for nothing and open nothing: "Loyalty card number", "8 digit order number", "10 digit mobile number". */
    private val ordinaryNumber = Regex("""\b(?:(?:$COUNT)?(?:$HELD) card (?:number|no)|$COUNT(?:order|loyalty|library|membership|member|(?:mobile|cell|cellular|contact|tele)? ?phone|mobile|cell) number)\b""")
    /** With one of these beside it the field may ask for more than that number, so its words count whole. */
    private val doubtful = Regex("""\b(?:pins?|codes?|cvv|cvc|otp|pass\w*|security|secret|credit|debit|payment|pay|bank\w*|atm|visa|mastercard|amex|expir\w*)\b""")

    /** The words without the name of an ordinary number. What is left counts as ever. */
    private fun ordinary(words: String) = ordinaryNumber.replace(words, " ").let { rest ->
        if (rest == words || doubtful.containsMatchIn(rest)) words else rest.trim() }

    private const val HARMLESS = "promo|promotion|coupon|discount|gift|voucher|referral|invite|zip|postal|post|country|area|product|bar|qr|tracking|booking|meeting|room|door|source"
    private val harmless = Regex("""\b(?:$HARMLESS)\b""")
}
