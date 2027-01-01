package dev.airhand.phone

// Screens recorded as JSON (src/test/resources/screens), read back for the tests.

@Suppress("UNCHECKED_CAST")
internal fun ScreenJson.readWindows(text: String): Triple<List<RawWindow>, Int, Int> {
    val o = parse(text) as Map<String, Any?>
    fun ints(v: Any?) = (v as List<Any?>).map { (it as Number).toInt() }
    fun node(m: Map<String, Any?>): RawNode {
        fun b(k: String, d: Boolean = false) = m[k] as? Boolean ?: d
        fun s(k: String) = m[k] as? String ?: ""
        return RawNode(s("role"), s("id"), s("text"), s("desc"), s("hint"), ints(m["bounds"]),
            b("visible", true), b("enabled", true), b("clickable"), b("longClickable"), b("editable"),
            b("scrollable"), b("checkable"), b("checked"), b("selected"), b("focused"), b("password"),
            b("heading"), (m["children"] as? List<Any?>).orEmpty().map { node(it as Map<String, Any?>) },
            b("secret", b("password")), scrollActions = (m["scrollActions"] as? List<*>)?.map { it as String }?.toSet(),
            collection = (m["collection"] as? List<*>)?.map { (it as Number).toInt() }?.let { it[0] to it[1] })
    }
    val windows = (o["windows"] as List<Any?>).map { it as Map<String, Any?> }.map { w ->
        RawWindow(w["kind"] as String, w["app"] as String, w["title"] as? String ?: "",
            (w["root"] as? Map<String, Any?>)?.let(::node), w["focused"] as? Boolean ?: false, ints(w["bounds"]))
    }
    return Triple(windows, (o["width"] as Number).toInt(), (o["height"] as Number).toInt())
}

@Suppress("UNCHECKED_CAST")
internal fun ScreenJson.readView(text: String): ScreenView {
    val o = parse(text) as Map<String, Any?>
    val items = (o["items"] as List<Any?>).map { it as Map<String, Any?> }.map { m ->
        ScreenItem((m["ref"] as Number).toInt(), m["role"] as String, m["text"] as? String ?: "",
            m["hint"] as? String ?: "", m["tap"] == true, m["edit"] == true, m["scroll"] == true,
            m["checked"] as? Boolean, m["selected"] == true, m["enabled"] != false,
            (m["area"] as List<Any?>).map { (it as Number).toInt() }, m["id"] as? String ?: "", m["secret"] == true, m["truncated"] == true,
            within = (m["in"] as? Number)?.toInt(),
            axis = m["axis"] as? String ?: "")
    }
    return ScreenView(o["app"] as String, o["appName"] as String, items, o["keyboard"] == true,
        null, o["partial"] == true, 0, o["dialog"] == true)
}
