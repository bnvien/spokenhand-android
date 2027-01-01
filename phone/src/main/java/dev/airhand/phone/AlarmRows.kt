package dev.airhand.phone

/** A Fold can lay out two columns of alarms. Coordinates or screen order alone do
 * not say which alarm a switch controls. Keep the association from the app's tree. */
internal object AlarmRows {
    private const val SAMSUNG = "com.sec.android.app.clockpackage"
    private val time = Regex("""(?<!\d)(?:[01]?\d|2[0-3]):[0-5]\d(?!\d)(?:\s*[ap]m\b)?""", RegexOption.IGNORE_CASE)
    private val period = Regex("""[ap]m""", RegexOption.IGNORE_CASE)
    private val alarm = Regex("""\balarms?\b""")

    private fun RawNode.toggle() = checkable && (role.contains("Switch") || role.contains("Toggle") ||
        id.contains("alarm_switch") || id.contains("onoff"))

    /** Only one time and one switch in the same list entry. A missing or
     * ambiguous time never borrows a neighbour's state, even on a clipped row. */
    fun times(window: RawWindow, visible: (RawNode) -> Boolean): Map<RawNode, String> {
        if (window.app != SAMSUNG || window.kind != "app") return emptyMap()
        val root = window.root ?: return emptyMap()
        val result = mutableMapOf<RawNode, String>()
        val alarmPage = ScreenReader.walk(root).any { node ->
            visible(node) && (node.heading || node.selected) && Route.words(node.text) in setOf("alarm", "alarms")
        }
        fun inspect(row: RawNode, alarmList: Boolean) {
            if (row.silent || ScreenReader.listing(row)) return
            val nodes = ScreenReader.walk(row).filter { !it.field && visible(it) }.toList()
            if (nodes.any(ScreenReader::listing)) return
            val toggle = nodes.singleOrNull { it.toggle() } ?: return
            if (time.containsMatchIn(toggle.text) || time.containsMatchIn(toggle.desc)) return
            val parts = nodes.flatMap { listOf(it.text, it.desc) }.map { PrivateScreens.tidy(it).trim() }
            if (!alarmList && nodes.none { "alarm" in it.id.lowercase() } &&
                parts.none { alarm.containsMatchIn(Route.words(it)) }) return
            val value = parts.flatMap { time.findAll(it).map { match -> match.value } }.distinct().singleOrNull() ?: return
            val periods = parts.filter(period::matches).map { it.uppercase() }.distinct()
            if (periods.size > 1) return
            result[toggle] = if (periods.isEmpty() || period.containsMatchIn(value)) value else "$value ${periods.single()}"
        }
        for (node in ScreenReader.walk(root)) {
            if (ScreenReader.listing(node)) {
                val alarmList = alarmPage || "alarm" in node.id.lowercase()
                for (row in node.children) inspect(row, alarmList)
            } else if (node.id.contains("alarm_row") || node.id.contains("alarm_item")) inspect(node, true)
        }
        return result
    }
}
