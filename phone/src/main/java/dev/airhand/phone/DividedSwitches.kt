package dev.airhand.phone

/**
 * One UI and other Settings pages split a row in two: the row opens a page and a separate switch beside it,
 * with no label of its own, turns the feature on or off. Without a label the switch would be dropped and the
 * row would show no state. Each such switch takes the title of the row it sits in, so it reads "Bluetooth" with
 * its own state, and a toggle or a mark goes to the switch, not the row.
 */
internal object DividedSwitches {
    private const val CLOCK = "com.sec.android.app.clockpackage"

    private fun RawNode.toggle() = checkable && clickable && enabled &&
        (role.contains("Switch") || role.contains("Toggle") || role.contains("CheckBox"))

    private fun RawNode.unlabeled() = text.isBlank() && desc.isBlank() && children.none { ScreenReader.walk(it).any { n -> n.text.isNotBlank() || n.desc.isNotBlank() } }

    /**
     * The row's title, only when its container holds exactly one text title and that title is level with the switch.
     * Lines with a title id are the titles when there are any; otherwise every line is. Anything else leaves the
     * switch unlabelled.
     */
    private fun title(container: RawNode, toggle: RawNode, visible: (RawNode) -> Boolean): String? {
        fun level(n: RawNode) = n.bounds.size == 4 && toggle.bounds.size == 4 &&
            n.bounds[1] < toggle.bounds[3] && n.bounds[3] > toggle.bounds[1]
        val lines = ScreenReader.walk(container).filter { it !== toggle && !it.checkable && visible(it) && it.text.isNotBlank() }.toList()
        val titled = lines.filter { it.id.endsWith("/title") || it.id == "title" }
        val only = (titled.ifEmpty { lines }).singleOrNull()?.takeIf(::level) ?: return null
        return only.text.trim().takeIf { it.length in 1..60 && it.any(Char::isLetter) && '\n' !in it }
    }

    fun titles(window: RawWindow, visible: (RawNode) -> Boolean): Map<RawNode, String> {
        val root = window.root ?: return emptyMap()
        if (window.app == CLOCK) return emptyMap() // AlarmRows pairs alarm switches with their times.
        val parents = java.util.IdentityHashMap<RawNode, RawNode>()
        for (node in ScreenReader.walk(root)) for (child in node.children) parents[child] = node
        val result = java.util.IdentityHashMap<RawNode, String>()
        for (toggle in ScreenReader.walk(root)) {
            if (!toggle.toggle() || !toggle.unlabeled() || !visible(toggle)) continue
            // The row is the switch's parent, or its grandparent when the parent only wraps the switch.
            var container = parents[toggle]
            if (container != null && container.children.count { it.visible } == 1) container = parents[container]
            if (container == null || ScreenReader.listing(container)) continue
            // A row holds one switch. Two switches side by side cannot be told apart by a title.
            if (ScreenReader.walk(container).count { it.toggle() } != 1) continue
            title(container, toggle, visible)?.let { result[toggle] = it }
        }
        return result
    }
}
