package dev.airhand.phone

/**
 * Plain JSON for screen summaries and recorded trees, without Android types so tests and the Brain can
 * share it. [view] is the compact form a model reads: defaults are left out.
 */
internal object ScreenJson {
    fun quote(s: String): String = buildString {
        append('"')
        for (c in s) when (c) {
            '"' -> append("\\\"")
            '\\' -> append("\\\\")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            else -> if (c < ' ') append("\\u%04x".format(c.code)) else append(c)
        }
        append('"')
    }

    private fun obj(fields: List<Pair<String, String>>) =
        fields.joinToString(",", "{", "}") { (k, v) -> quote(k) + ":" + v }

    fun item(i: ScreenItem): String = obj(buildList {
        add("ref" to i.ref.toString())
        add("role" to quote(i.role))
        if (i.text.isNotEmpty()) add("text" to quote(i.text))
        if (i.hint.isNotEmpty()) add("hint" to quote(i.hint))
        if (i.tappable) add("tap" to "true")
        if (i.editable) add("edit" to "true")
        if (i.scrollable) add("scroll" to "true")
        if (i.axis.isNotEmpty()) add("axis" to quote(i.axis))
        i.checked?.let { add("checked" to it.toString()) }
        if (i.selected) add("selected" to "true")
        if (!i.enabled) add("enabled" to "false")
        if (i.id.isNotEmpty()) add("id" to quote(i.id))
        if (i.value.isNotEmpty()) add("value" to quote(i.value))
        if (i.settable) add("set" to "true")
        if (i.secret) add("secret" to "true")
        if (i.truncated) add("truncated" to "true")
        i.within?.let { add("in" to it.toString()) }
        add("area" to i.area.joinToString(",", "[", "]"))
    })

    fun view(v: ScreenView): String = obj(buildList {
        add("app" to quote(v.app))
        add("appName" to quote(v.appName))
        if (v.keyboard) add("keyboard" to "true")
        if (v.dialog) add("dialog" to "true")
        if (v.partial) add("partial" to "true")
        when {
            v.dark -> Unit // Its only item says it all.
            !Pictures.allowed && ScreenPicture.littleText(v) -> add("seen" to quote(Pictures.TEXT_ONLY))
            PrivateScreens.told(v) -> add("seen" to quote(PictureBlock.PRIVATE.note))
            Pictures.allowed && v.pictureBlock != null -> add("seen" to quote((v.pictureBlock ?: PictureBlock.UNKNOWN).note))
        }
        if (v.panes.isNotEmpty()) add("split" to split(v.panes))
        if (v.app == OwnPages.APP && !v.unreadable) add("page" to quote(OwnPages.CHAT))
        // The planner is told which words stop short of what the screen holds.
        add("items" to v.items.joinToString(",", "[", "]") { item(if (it.ref in v.cut) it.copy(truncated = true) else it) })
    })

    /** Which app is on which side and which one is active; the other side's text, read-only. */
    fun split(panes: List<Pane>): String = obj(listOf(
        "note" to quote(Panes.NOTE),
        "sides" to panes.joinToString(",", "[", "]") { p -> obj(buildList {
            add("side" to quote(p.side))
            add("app" to quote(p.appName))
            add("active" to p.active.toString())
            if (!p.readable) add("readable" to "false")
            add("area" to p.area.joinToString(",", "[", "]"))
            if (p.text.isNotEmpty()) add("text" to p.text.joinToString(",", "[", "]") { quote(it) })
        }) }))

    fun node(n: RawNode): String = obj(buildList {
        add("role" to quote(n.role))
        if (n.id.isNotEmpty()) add("id" to quote(n.id))
        if (n.text.isNotEmpty()) add("text" to quote(n.text))
        if (n.desc.isNotEmpty()) add("desc" to quote(n.desc))
        if (n.hint.isNotEmpty()) add("hint" to quote(n.hint))
        add("bounds" to n.bounds.joinToString(",", "[", "]"))
        for ((k, v) in listOf("visible" to n.visible, "enabled" to n.enabled))
            if (!v) add(k to "false")
        for ((k, v) in listOf("clickable" to n.clickable, "longClickable" to n.longClickable,
                "editable" to n.editable, "scrollable" to n.scrollable, "checkable" to n.checkable,
                "checked" to n.checked, "selected" to n.selected, "focused" to n.focused,
                "password" to n.password, "heading" to n.heading, "secret" to n.secret)) if (v) add(k to "true")
        n.scrollActions?.let { set -> add("scrollActions" to set.sorted().joinToString(",", "[", "]") { quote(it) }) }
        n.collection?.let { (rows, columns) -> add("collection" to "[$rows,$columns]") }
        if (n.children.isNotEmpty()) add("children" to n.children.joinToString(",", "[", "]") { node(it) })
    })

    fun windows(list: List<RawWindow>, width: Int, height: Int): String = obj(listOf(
        "width" to width.toString(), "height" to height.toString(),
        "windows" to list.joinToString(",", "[", "]") { w -> obj(buildList {
            add("kind" to quote(w.kind)); add("app" to quote(w.app)); add("title" to quote(w.title))
            if (w.focused) add("focused" to "true")
            add("bounds" to w.bounds.joinToString(",", "[", "]"))
            w.root?.let { add("root" to node(it)) }
        }) }
    ))

    // Reading

    fun parse(text: String, strict: Boolean = false): Any? =
        Reader(text, strict).run { value().also { space(); check(at == text.length) } }

    private val number = Regex("""-?(?:0|[1-9][0-9]*)(?:\.[0-9]+)?(?:[eE][+-]?[0-9]+)?""")
    private class Reader(val s: String, val strict: Boolean) {
        var at = 0
        fun space() { while (at < s.length && (if (strict) s[at] in " \t\r\n" else s[at].isWhitespace())) at++ }
        private fun literal(word: String) {
            if (strict) check(s.startsWith(word, at))
            at += word.length
        }
        fun value(): Any? {
            space()
            return when (val c = s[at]) {
                '{' -> {
                    at++; val m = LinkedHashMap<String, Any?>(); space()
                    if (s[at] == '}') { at++; return m }
                    while (true) {
                        space(); val k = string(); space(); check(s[at++] == ':')
                        if (strict) check(k !in m)
                        m[k] = value(); space()
                        if (s[at++] == '}') return m
                        if (strict) check(s[at - 1] == ',')
                    }
                    @Suppress("UNREACHABLE_CODE") m
                }
                '[' -> {
                    at++; val l = mutableListOf<Any?>(); space()
                    if (s[at] == ']') { at++; return l }
                    while (true) {
                        l += value(); space()
                        if (s[at++] == ']') return l
                        if (strict) check(s[at - 1] == ',')
                    }
                    @Suppress("UNREACHABLE_CODE") l
                }
                '"' -> string()
                't' -> { literal("true"); true }
                'f' -> { literal("false"); false }
                'n' -> { literal("null"); null }
                else -> {
                    val start = at
                    while (at < s.length && (s[at].isDigit() || s[at] in "-+.eE")) at++
                    check(at > start) { "Bad JSON at $c" }
                    s.substring(start, at).let {
                        if (strict) check(number.matches(it))
                        if ('.' in it || 'e' in it || 'E' in it) it.toDouble().also { n -> if (strict) check(n.isFinite()) }
                        else it.toLong()
                    }
                }
            }
        }
        fun string(): String {
            check(s[at++] == '"')
            val out = StringBuilder()
            while (true) {
                val c = s[at++]
                when (c) {
                    '"' -> return out.toString().also { if (strict) it.encodeToByteArray(throwOnInvalidSequence = true) }
                    '\\' -> when (val e = s[at++]) {
                        'n' -> out.append('\n'); 't' -> out.append('\t'); 'r' -> out.append('\r')
                        'b' -> out.append('\b'); 'f' -> out.append('\u000c')
                        'u' -> {
                            val hex = s.substring(at, at + 4)
                            if (strict) check(hex.all { it in "0123456789abcdefABCDEF" })
                            out.append(hex.toInt(16).toChar()); at += 4
                        }
                        else -> { if (strict) check(e in "\"\\/"); out.append(e) }
                    }
                    else -> { if (strict) check(c >= ' '); out.append(c) }
                }
            }
        }
    }
}
