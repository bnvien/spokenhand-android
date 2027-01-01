package dev.airhand.phone

/** About phone can show device identifiers beside completely public settings. They are marked on this phone, never hidden. */
internal object DeviceIdentifiers {
    private const val IDENTIFIER = """imei(?: sv)?|meid|serial (?:number|no)|(?:mobile |cell )?phone number|mobile number|(?:wi fi|wifi)(?: mac)? address|bluetooth(?: mac)? address|mac address|iccid|eid"""
    private val names = Regex("""\b($IDENTIFIER)\b""")
    private val slot = Regex("""\b(?:imei|meid|sim|slot) ?([12])\b""")
    private val labelEnd = Regex("""(?:(?:sim|slot|sim slot) )?[12]?""")
    private val request = Regex("""^(?:please )?(?:(?:what(?: is| s)|where(?: is| s)|show(?: me)?|find|tell me|read(?: me)?|point to|locate) )?(?:(?:my|the|this|phone|device|s) )*($IDENTIFIER)(?: (?:sim |slot )?([12]))?(?: please)?$""")

    fun settingsPackage(app: String) = app == "com.android.settings" || app == "com.samsung.android.settings" ||
        app == "com.sec.android.app.settings"

    fun settings(app: String) = settingsPackage(app) || app.equals("settings", true)

    private fun kind(words: String) = when {
        words.startsWith("imei") -> "IMEI"
        words.startsWith("serial") -> "serial number"
        words.endsWith("number") -> "phone number"
        words.startsWith("wi") -> "Wi-Fi MAC address"
        words.startsWith("bluetooth") -> "Bluetooth address"
        words == "mac address" -> "MAC address"
        else -> words.uppercase()
    }

    fun requested(words: String): String? {
        val found = request.matchEntire(normalized(words)) ?: return null
        return kind(found.groupValues[1]) + found.groupValues[2].let { if (it.isEmpty()) "" else " $it" }
    }

    fun marks(view: ScreenView, requested: String): List<Pointed> {
        if (!settings(view.app) || view.secret || view.partial || view.dialog || view.unreadable) return emptyList()
        return view.items.mapNotNull { item ->
            val label = item.deviceLabel ?: return@mapNotNull null
            if (label == requested || label.startsWith("$requested ")) Pointed(item, label) else null
        }.takeIf { it.size <= Pointing.MOST }.orEmpty()
    }

    private val splitId = Regex("""([a-z])([A-Z])""")
    private val numbered = Regex("""(imei|meid|sim|iccid)([12])\b""")
    private fun normalized(s: String) = Route.words(PrivateScreens.tidy(s)).replace(numbered, "$1 $2")

    private val mac = Regex("""[0-9a-fA-F]{2}(?:[:-][0-9a-fA-F]{2}){5}""")
    /** An ISO date, such as a security update, with an optional time. Times alone already keep their colons. */
    private val isoDate = Regex("""(?:19|20)\d{2}-(?:0[1-9]|1[0-2])-(?:0[1-9]|[12]\d|3[01])(?:[ T](?:[01]\d|2[0-3]):[0-5]\d(?::[0-5]\d)?)?""")

    /** A scrolled row may leave only a number or a hardware address. Check whole
     * label parts so build strings, storage units and alphanumeric device names survive. */
    private fun standalone(text: String) = PrivateScreens.tidy(text).split('·', '\n').any { part ->
        val s = part.trim()
        mac.matches(s) || !isoDate.matches(s) && s.count(Char::isDigit) >= 7 && s.all {
            it.isDigit() || it.isWhitespace() || it.category == CharCategory.DASH_PUNCTUATION || it in "+()"
        }
    }

    fun sensitiveTitle(title: String) = names.containsMatchIn(normalized(title)) || standalone(title)

    /** Upper-case letters and digits, 8 to 14 long, with both, standing alone: how device serials look. */
    private val serialToken = Regex("""(?<![A-Za-z0-9])(?=[A-Z0-9]*[A-Z])(?=[A-Z0-9]*\d)[A-Z0-9]{8,14}(?![A-Za-z0-9])""")
    /** Titles and captions that only a device information page shows. */
    private val deviceInfo = Regex("""^(?:about phone|about tablet|about device|software information|status information|status|build number|baseband version|kernel version|model number|serial number|hardware version|android version|one ui version|service provider software version)$""")
    /** The only rows of a device information page the voice is told by itself: public versions and the model. */
    private val allowed = setOf("android version", "one ui version", "model name", "model number", "security patch level",
        "android security patch level", "baseband version", "build number", "kernel version")
    /** Rows that lead to the other device information pages, with no value of their own. */
    private val pages = setOf("about phone", "about tablet", "about device", "software information", "status information",
        "status", "battery information", "legal information", "hardware information")

    /** A device information page, by its own title: the window title or a raw heading line, before cleaning, outside
     * any list and any control. Rows that lead to other pages, such as About phone on Settings home, never count. */
    fun deviceInfoPage(window: RawWindow): Boolean = settings(window.app) &&
        (sequenceOf(window.title) + window.root?.let(::headings).orEmpty())
            .any { text -> text.split('·', '\n', '\r').any { deviceInfo.matches(Route.words(it)) } }

    private fun headings(root: RawNode): Sequence<String> = sequence {
        suspend fun SequenceScope<String>.go(n: RawNode) {
            if (ScreenReader.listing(n) || n.clickable || n.longClickable) return
            if (n.visible) { yield(n.text); yield(n.desc) }
            for (child in n.children) go(child)
        }
        go(root)
    }

    /** A dialog can leave the underlying Settings screen visible in a picture. */
    fun visible(window: RawWindow): Boolean = settings(window.app) && (sensitiveTitle(window.title) || deviceInfoPage(window) ||
        window.root?.let { root -> ScreenReader.walk(root).any { n -> n.visible &&
            (sensitiveTitle(n.text) || sensitiveTitle(n.desc) || sensitiveTitle(n.hint) ||
                sensitiveTitle(splitId.replace(n.id, "$1 $2"))) } } == true)

    /**
     * Marks what may hold an identifier of the phone, and changes nothing else: the planner reads and uses the rows of About phone
     * like any other (no other privacy carve-out). Two uses are left. A request for one
     * identifier alone is answered by pointing at its row ([marks]), and the voice, which is told of the page in front without having
     * asked, is not told these rows.
     */
    fun mark(found: MutableList<Pair<ScreenItem, RawNode>>, cut: Map<RawNode, String>, start: Int, window: RawWindow? = null) {
        val page = window != null && deviceInfoPage(window)
        var separateValue = false
        var allowedValue = false
        for (i in start until found.size) {
            val (item, node) = found[i]
            if (item.secret) continue
            val full = cut[node] ?: item.text
            val words = normalized(full)
            val id = splitId.replace(node.id, "$1 $2")
            val meta = normalized("$id ${node.hint} ${item.rowInfo?.text.orEmpty()}")
            val caption = names.find(words)
            val name = caption ?: names.find(meta)
            // A complete row already includes the value. Only a standalone caption is followed by its value.
            val plain = item.role == "text" && !item.tappable
            val value = separateValue && plain && words !in setOf("software information", "android version", "one ui version", "about phone")
            separateValue = caption != null && !item.editable && labelEnd.matches(words.substring(caption.range.last + 1).trim())
            val label = name?.takeIf { !item.editable && !item.scrollable && item.rowInfo?.popup != true }
                ?.let { kind(it.value) + (slot.find("$words $meta")?.let { match -> " " + match.groupValues[1] } ?: "") }
            // Samsung puts the serial number inside other values, so on such a page only what is known to be harmless is told.
            val parts = full.split('·', '\n').map(String::trim).filter(String::isNotEmpty)
            val known = Route.words(parts.firstOrNull().orEmpty())
            val harmless = !page || full.isBlank() || allowedValue && plain || known in allowed || known in pages && parts.size == 1 ||
                (item.role == "button" || item.role == "tab") && full.length <= 30 && full.none(Char::isDigit)
            allowedValue = known in allowed && parts.size == 1
            val unspoken = name != null || value || standalone(full) || standalone(node.hint) || !harmless || page && serialToken.containsMatchIn(full)
            if (label != null || unspoken) found[i] = item.copy(deviceLabel = label, unspoken = unspoken) to node
        }
    }
}
