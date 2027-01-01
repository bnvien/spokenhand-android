package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

class ScrollActionsRecordingTest {
    @Test fun theScrollForwardFlagSurvivesARecording() {
        val (windows, width, height) = OneUi.windows("oneui-clock-alarms")
        for (flag in listOf(setOf("backward", "forward"), emptySet(), null)) {
            val written = ScreenJson.windows(windows.map { it.scrolls(flag) }, width, height)
            val list = ScreenJson.readWindows(written).first.mapNotNull { it.root }.flatMap { ScreenReader.walk(it).toList() }
                .first { it.id.endsWith("alarm_list") }
            assertEquals(flag, list.scrollActions)
        }
    }
}

/** Sets the scroll actions each scrolling list offers; null when the capture does not say. */
private fun RawWindow.scrolls(more: Set<String>?): RawWindow {
    fun copy(n: RawNode): RawNode = RawNode(n.role, n.id, n.text, n.desc, n.hint, n.bounds, n.visible, n.enabled, n.clickable,
        n.longClickable, n.editable, n.scrollable, n.checkable, n.checked, n.selected, n.focused, n.password, n.heading,
        n.children.map(::copy), scrollActions = if (n.scrollable) more else null)
    return RawWindow(kind, app, title, root?.let(::copy), focused, bounds, inputUnread, id)
}
