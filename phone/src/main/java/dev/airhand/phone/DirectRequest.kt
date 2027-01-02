package dev.airhand.phone

/**
 * Direct requests and system controls (routes 1 and 2). On a computer an assistant runs a command instead of
 * moving the mouse; on the phone the planner writes an Android request itself (an intent: action, data address,
 * optional app, typed extras, and whether it expects a screen) and the phone checks its form and safety, sends it and
 * reports honestly what happened. The phone keeps no list of apps, links or phrases: the planner knows them.
 *
 * Pure checks only. Android dispatch is in [DirectHands].
 */
internal object DirectRequest {
    /** The typed extras a request may carry. Never a file or another parcel. */
    enum class Kind(val wire: String) { TEXT("text"), NUMBER("int"), LONG("long"), FLAG("bool"), TEXTS("texts"), NUMBERS("ints");
        companion object { fun of(wire: String) = entries.singleOrNull { it.wire == wire } }
    }

    const val CONTACT = "tel:contact"
    const val MOST_EXTRAS = 12
    private const val MOST_URI = 2000
    private const val MOST_VALUE = 2000
    private const val MOST_TOTAL = 6000

    /** A full Android name such as an intent action or an extra key: dotted words, no spaces. */
    private val NAME = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+")
    /** A short extra key some apps use, such as "query" or "sms_body". */
    private val SHORT_KEY = Regex("[A-Za-z][A-Za-z0-9_]{0,40}")
    private val MIME = Regex("[a-z]+/[a-z0-9.+*-]+")
    private val SCHEME = Regex("[a-zA-Z][a-zA-Z0-9+.-]*")
    private const val MOST_APP = 100

    /** Shape only, from the planner's fields. Returns null when the request is malformed. */
    fun form(action: String, uri: String, app: String, mime: String, extras: List<Act.Request.Extra>, screen: Boolean): Act.Request? {
        if (action.length > 200 || !NAME.matches(action)) return null
        if (uri.equals(CONTACT, ignoreCase = true)) return null
        if (uri.length > MOST_URI || uri.any { it.isISOControl() || it.isWhitespace() && it != ' ' }) return null
        if (uri.isNotEmpty() && scheme(uri) == null) return null
        if (mime.isNotEmpty() && (mime.length > 100 || !MIME.matches(mime))) return null
        if (extras.size > MOST_EXTRAS || extras.distinctBy { it.key }.size != extras.size) return null
        var total = uri.length
        for (extra in extras) {
            if (extra.key.length > 200 || !(NAME.matches(extra.key) || SHORT_KEY.matches(extra.key))) return null
            if (extra.value.length > MOST_VALUE || extra.value.any { it.isISOControl() && it != '\n' }) return null
            if (Kind.of(extra.type) == null || typed(extra) == null) return null
            total += extra.value.length
        }
        if (total > MOST_TOTAL) return null
        // A launcher name can hold anything: "Clock (Samsung)", "Yahoo!", "Domino’s", "Lab Town: World". It is only looked up
        // among the installed apps, so an odd one is no reason to throw the planner's whole answer away.
        return Act.Request(action, uri, app.filterNot(Char::isISOControl).trim().take(MOST_APP), mime, extras, screen)
    }

    /** The same launcher name, whichever apostrophe the planner wrote. */
    fun sameApp(a: String, b: String) = a.replace('\u2019', '\'').equals(b.replace('\u2019', '\''), ignoreCase = true)

    fun scheme(uri: String): String? = uri.substringBefore(':', "").takeIf { uri.contains(':') && SCHEME.matches(it) }?.lowercase()

    /** The value an extra stands for, or null when it does not read as its type. */
    fun typed(extra: Act.Request.Extra): Any? {
        val v = extra.value.trim()
        fun list() = v.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        return when (Kind.of(extra.type)) {
            Kind.TEXT -> extra.value
            Kind.NUMBER -> v.toIntOrNull()
            Kind.LONG -> v.toLongOrNull()
            Kind.FLAG -> when (v) { "true" -> true; "false" -> false; else -> null }
            Kind.TEXTS -> list().takeIf { it.isNotEmpty() }?.toTypedArray()
            Kind.NUMBERS -> list().map { it.toIntOrNull() ?: return null }.takeIf { it.isNotEmpty() }?.let(::ArrayList)
            null -> null
        }
    }

    private const val CALL = "android.intent.action.CALL"
    /** Addresses that name a person to reach: a number or an email address. */
    private val PERSON_SCHEMES = setOf("tel", "sms", "smsto", "mms", "mmsto", "mailto", "voicemail")
    private val ADDRESS = Regex("""(?i)(?:^|[._])(?:phone|number|email|address|recipient|to|cc|bcc)$""")

    /**
     * A request whose form by itself acts on another person is a final action whatever the planner marked: the call
     * action, and a request that expects no screen and names someone to reach. A screen that opens pre-filled (a dial
     * pad, a draft) leaves the send or call to a later tap, which is final as today.
     */
    fun actsOnPerson(request: Act.Request): Boolean =
        request.action == CALL || !request.screen &&
            (scheme(request.uri) in PERSON_SCHEMES || request.extras.any { ADDRESS.containsMatchIn(it.key) })

    /** True for the call action: the question names who is called, read by the phone from the number. */
    fun isCall(request: Act.Request) = request.action == CALL

    /** The number a tel: address names, digits and a leading plus only. What is dialled after a pause, such as an extension, is no part of
     * it: Contacts does not know it, and the question would name its digits instead of the number's. An address
     * with * or # anywhere is a code and no number: it can change a setting of the line, and the question would name whatever digits it holds. */
    fun number(request: Act.Request): String? {
        if (scheme(request.uri) != "tel") return null
        val address = decoded(request.uri.substringAfter(':'))
        if (address.any { it in "*#" }) return null
        val raw = address.substringBefore('?').split(PAUSE, 2).first()
        val digits = raw.filter { it.isDigit() || it == '+' }
        return digits.takeIf { it.count(Char::isDigit) in 2..20 && digits.lastIndexOf('+') <= 0 }
    }

    /** Fixed refusal codes, for the log, and the plain reason the planner reads. */
    enum class Refusal(val reason: String) {
        FILE("It would hand another app a file. Nothing was sent."),
        CONTENT("Content addresses only open or add something; they never go with a send or share. Nothing was sent."),
        COMPONENT("Requests that name an app's inner screen or another request are not allowed. Nothing was sent."),
        SECRET("It carries or opens a password, code or card. $APP_NAME never does. Nothing was sent."),
        CREDENTIAL("It opens a password or credential screen. $APP_NAME never does. Nothing was sent."),
        SELF("$APP_NAME does not send requests to itself."),
        NO_APP("No app on this phone handles that request. Nothing was opened."),
        APP_MISSING("That app is not installed or not available. Nothing was opened."),
        PROTECTED("That screen is protected and $APP_NAME may not open it. Nothing was opened."),
        CALL_PERMISSION("$APP_NAME may not place calls directly (Setup, Phone calls). Nothing was dialled. Open the dial pad with the number instead; the owner taps Call."),
        ALARM_PERMISSION("$APP_NAME may not set alarms directly. Nothing was set."),
        REJECTED("Android refused the request. Nothing was opened."),
        STOPPED("The request changed or was stopped before it went out. Nothing was sent.");

        val code get() = name.lowercase()
    }

    /** What a planner reads after a refused or failed request: go on by tapping. */
    fun refused(refusal: Refusal) = refusal.reason + " " + FALLBACK
    const val FALLBACK = "Do it on screen instead."

    /** Schemes that hand over a file or name another request or an inner component, never sent. */
    private val NEVER = mapOf("file" to Refusal.FILE, "intent" to Refusal.COMPONENT, "android-app" to Refusal.COMPONENT,
        "javascript" to Refusal.COMPONENT)
    /** Actions that only show or add something may carry a content address; anything that sends or shares may not. */
    private val OPENING = Regex("""\.(VIEW|EDIT|INSERT|INSERT_OR_EDIT)$""")

    /** Safety by form, before anything is resolved. Null when the request may go on. */
    fun refusal(request: Act.Request, ownPackage: String): Refusal? {
        val scheme = scheme(request.uri)
        NEVER[scheme]?.let { return it }
        if (scheme == "content" && !OPENING.containsMatchIn(request.action)) return Refusal.CONTENT
        val carried = request.extras.mapNotNull { carriedScheme(it.value.trim()) }
        if (carried.any(NEVER::containsKey)) return Refusal.FILE
        if ("content" in carried) return Refusal.CONTENT
        if (secret(request)) return Refusal.SECRET
        if (request.app.equals(ownPackage, ignoreCase = true)) return Refusal.SELF
        return null
    }

    /** The scheme of an extra that is an address. "File: the blue one" and "Content: two pages" only begin like one: a file or
     * content address goes on with a slash. */
    private fun carriedScheme(value: String) = scheme(value)?.takeUnless {
        (it == "file" || it == "content") && !value.substringAfter(':').startsWith("/") }

    private val QUERY_NAME = Regex("""[?&;]([^=&;#]+)=""")
    /** Words that name a password, code or card in an action, key or parameter name, as for a field's own name. */
    private fun named(name: String) = PrivateScreens.named(name)

    /** The request carries or targets a password, one-time code or payment card. */
    fun secret(request: Act.Request): Boolean {
        val names = listOf(request.action) + request.extras.map { it.key } +
            QUERY_NAME.findAll(request.uri).map { decoded(it.groupValues[1]) }
        if (names.any(::named)) return true
        // A number-typed extra is a time, an id or an amount: one calendar time in ten passes the card check by chance.
        // An address as it is written, and as the app that gets it reads it: there %20 and + are spaces.
        val values = listOf(request.uri, decoded(request.uri.replace('+', ' ')).replace(CONTROL, " ")).flatMap(::addressWords) +
            request.extras.filter { Kind.of(it.type) !in NUMERIC }.flatMap { listOf(it.value, PrivateScreens.tidy(decoded(it.value)).replace(JOINED, " ")) }
        return values.any { cardNumber(PrivateScreens.tidy(it).replace(GAP, " ")) }
    }

    private val ESCAPES = Regex("(?:%[0-9a-fA-F]{2})+")
    private val GAP = Regex(" +")
    /** A plus right between digits, as a link in a text has it for a space. The plus of a phone number stands behind a space. */
    private val JOINED = Regex("(?<=\\d)\\++(?=\\d)")
    private val CONTROL = Regex("\\p{Cntrl}")

    /** [text] with its escapes read, also those written as escapes themselves. A percent sign that begins none stays, as in "50% off". */
    private fun decoded(text: String): String {
        var now = text
        repeat(3) { now = ESCAPES.replace(now) { it.value.split('%').drop(1).map { hex -> hex.toInt(16).toByte() }.toByteArray().toString(Charsets.UTF_8) } }
        return now
    }

    private val DIALLED = setOf("tel", "voicemail")
    private val TEXTED = setOf("sms", "smsto", "mms", "mmsto")
    /** No phone number in the world has more digits. */
    private const val LONGEST_NUMBER = 15
    private val PAUSE = Regex("[,;pwPW]")

    /** The parts of an address that could hold a card. A phone number is none, whatever its digits; what is dialled after a pause,
     *  and the words of a message, are looked at. */
    private fun addressWords(uri: String): List<String> {
        val scheme = scheme(uri)
        if (scheme !in DIALLED && scheme !in TEXTED) return listOf(uri)
        val numbers = uri.substringAfter(':').substringBefore('?')
        fun long(part: String) = part.count(Char::isDigit) > LONGEST_NUMBER
        return listOf(uri.substringAfter('?', "")) + if (scheme in TEXTED) numbers.split(',', ';').filter(::long)
            else numbers.split(PAUSE, 2).let { listOfNotNull(it[0].takeIf(::long), it.getOrNull(1)) }
    }

    private val NUMERIC = setOf(Kind.NUMBER, Kind.LONG, Kind.NUMBERS, Kind.FLAG)
    private val DIGIT_RUN = Regex("""\d+(?:[ -]\d+)*""")
    /** How the numbers of the payment cards in use begin, and how many digits they have. */
    private val CARDS = listOf(
        Regex("""4(?:\d{12}|\d{15}|\d{18})"""), // Visa
        Regex("""(?:5[1-5]\d\d|222[1-9]|22[3-9]\d|2[3-6]\d\d|27[01]\d|2720)\d{12}"""), // Mastercard
        Regex("""3[47]\d{13}"""), // American Express
        Regex("""3(?:0[0-5]|09|[689]\d)\d{11,16}"""), // Diners Club
        Regex("""35\d{14,17}"""), // JCB
        Regex("""6(?:011|4[4-9]\d|5\d\d)\d{12,15}"""), // Discover
        Regex("""(?:62|8[12])\d{14,17}"""), // UnionPay, RuPay
        Regex("""(?:50|5[6-8]|6[0379])\d{11,17}"""), // Maestro, Verve, RuPay
        Regex("""(?:220[0-4]|9792)\d{12}""")) // Mir, Troy
    /** A payment card's number: it begins like one, has the right length and passes the check digit. Digits written in groups count
     *  from any group to any other, so an expiry date behind it hides nothing. */
    fun cardNumber(text: String) = DIGIT_RUN.findAll(text).any { m ->
        val groups = m.value.split(' ', '-')
        groups.indices.any { from ->
            var digits = ""
            groups.drop(from).takeWhile { digits.length + it.length <= 19 && run { digits += it; true } }
                .indices.any { count -> groups.subList(from, from + count + 1).joinToString("").let { d -> CARDS.any { it.matches(d) } && luhn(d) } }
        }
    }

    private fun luhn(digits: String): Boolean {
        var sum = 0
        digits.reversed().forEachIndexed { i, c ->
            var d = c - '0'
            if (i % 2 == 1) { d *= 2; if (d > 9) d -= 9 }
            sum += d
        }
        return sum % 10 == 0
    }

    /** What the planner reads after a request went out. [opened] is the app now in front, by its shown name. */
    /** What the resolution found, and a fixed code for which check decided it (logged; never the request itself). */
    class Resolved<T>(val found: List<T>, val inNamed: Boolean, val check: String)

    /**
     * Which apps answer a request. Try the named app first, then any handler if the app is absent or cannot help.
     * For example, Android's call service can handle a call even if the Phone app cannot.
     * [named] is the installed package for the app the planner named, or null when it named none or it is missing.
     */
    fun <T> resolve(nameGiven: Boolean, named: String?, query: (pkg: String?) -> List<T>): Resolved<T> {
        if (named != null) query(named).takeIf { it.isNotEmpty() }?.let { return Resolved(it, true, "named") }
        val check = when {
            !nameGiven -> "any"
            named == null -> "named_missing"
            else -> "named_cannot"
        }
        return Resolved(query(null), false, check)
    }

    /** One screen that can take a request. */
    data class Taker(val app: String, val activity: String)

    /** Who takes it: [target], or the person's choice when [chooser] is set. [shut] never does. Android knows nothing of that, so
     *  with one in [shut] the request goes out for [target] alone or with a choice that leaves [shut] out. */
    class Takers(val usable: List<Taker>, val shut: List<Taker>, val chooser: Boolean, val target: String)

    /** A password store or authenticator ([closed]) never receives a request. Beside others it is taken out of the choice; when no
     *  other app answers, null. [chosen] is what Android would open by itself. */
    fun takers(found: List<Taker>, closed: (String) -> Boolean, chosen: Taker?, usable: List<Taker>): Takers? {
        val (shut, open) = found.partition { closed(it.app) }
        if (open.isEmpty()) return null
        val able = usable - shut.toSet()
        // Android's own chooser answers when several apps can and none is the default.
        val chooser = able.map { it.app }.distinct().size > 1 && chosen !in able
        val target = if (chooser || able.isEmpty()) "" else (chosen?.takeIf { c -> able.any { it.app == c.app } } ?: able.first()).app
        return Takers(able, shut, chooser, target)
    }

    /** Said before the result when the named app could not take the request and another answered it. */
    fun fellBack(app: String) = "$app could not take that request; Android sent it to the app that can. "

    /** [changed]: the app that took it was in front already, and its page has changed. */
    fun delivered(screen: Boolean, opened: String?, handler: String, chooser: Boolean, changed: Boolean = false): String = when {
        chooser -> "Android is asking which app to use. Choose one on screen."
        opened != null && screen -> "Opened $opened directly. This is its screen now; check it."
        opened != null -> "Sent to $handler; $opened is now in front. Check the screen."
        screen && changed -> "Sent to $handler, and its page has changed. This is its screen now; check it."
        screen -> "Sent to $handler, but no new screen opened. Check the screen or do it on screen."
        else -> "Sent to $handler without opening a screen."
    }
}

/** System controls that have no request form. */
internal enum class SystemControl(val wire: String) {
    MEDIA_VOLUME("media_volume"), RING_VOLUME("ring_volume"), ALARM_VOLUME("alarm_volume"),
    CALL_VOLUME("call_volume"), NOTIFICATION_VOLUME("notification_volume"),
    FLASHLIGHT("flashlight"), MEDIA("media");

    val volume get() = wire.endsWith("_volume")

    /** The value is checked by its control: up, down, mute, max, a percentage or points up or down; on or off; a media key. */
    fun accepts(value: String): Boolean = when {
        volume -> value in VOLUME_WORDS || VolumeLevel.points(value) != null || VolumeLevel.percent(value) != null
        this == FLASHLIGHT -> value == "on" || value == "off"
        else -> value in MEDIA_KEYS
    }

    companion object {
        val VOLUME_WORDS = setOf("up", "down", "mute", "max")
        val MEDIA_KEYS = setOf("play", "pause", "play_pause", "next", "previous", "stop")
        fun of(wire: String) = entries.singleOrNull { it.wire == wire }
    }
}
