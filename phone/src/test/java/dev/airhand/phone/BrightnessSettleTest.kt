package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

class BrightnessSettleTest {
    // Lab2 after Settings > Display > Brightness level. The only item can be pointed at, not tapped.
    private val display = listOf(0, 0, 2208, 1840)
    private val box = listOf(0, 74, 2208, 327)
    private val thumb = listOf(42, 131, 2166, 269)
    private fun read(bounds: List<Int> = box, root: List<Int> = bounds, slider: List<Int> = thumb,
                     app: String = "com.android.systemui", id: Int = 17, focus: Boolean = true,
                     label: String = "Display brightness", role: String = "SeekBar"): PhoneHands.Look {
        val node = RawNode(role, desc = label, bounds = slider)
        val window = RawWindow("app", app, "", RawNode("FrameLayout", bounds = root, children = listOf(node)),
            focused = focus, bounds = bounds, id = id)
        val windows = listOf(window)
        val summary = checkNotNull(ScreenReader.summarize(windows, 2208, 1840, { "System UI" }).first)
        return PhoneHands.Look(summary, emptyMap(), windows)
    }

    private fun ready(previous: PhoneHands.Look?, now: PhoneHands.Look, quiet: Long = 700L): Boolean {
        val view = now.summary.view
        val still = previous != null && ScreenReader.signature(previous.summary.view) == ScreenReader.signature(view)
        return PhoneHands.settledAt(quiet + 171, 171, true, false, still, view, box, display) ||
            still && PhoneHands.brightnessReady(previous, now, display, quiet)
    }

    @Test fun quietBrightnessPopupCanBeReadBeforeTheDeadlineWithoutAllowingATap() {
        val first = read()
        val view = first.summary.view
        assertEquals("slider", view.items.single().role)
        assertTrue(view.dialog)
        assertTrue(PhoneHands.starting(view))
        assertFalse(ready(null, first))
        assertFalse(ready(first, read(), 599))
        assertTrue(ready(first, read(), 600))
    }

    @Test fun motionFocusAndWindowChangesStillWait() {
        val first = read()
        val shifted = listOf(0, 77, 2208, 330)
        for (other in listOf(read(bounds = shifted), read(root = shifted), read(id = 18), read(focus = false),
                read(slider = listOf(42, 150, 2166, 288)))) {
            assertFalse(ready(first, other))
            assertFalse(ready(other, first))
        }
    }

    @Test fun evenMotionThatRoundsToTheSameScreenCoordinatesStillWaits() {
        val first = read()
        val shifted = read(slider = listOf(43, 131, 2166, 269))
        assertEquals(first.summary.view.items, shifted.summary.view.items)
        assertFalse(ready(first, shifted))
    }

    @Test fun aMissingWindowOrIncompleteScreenCannotTakeTheShortcut() {
        val current = read()
        val view = current.summary.view
        assertFalse(PhoneHands.brightnessReady(current, current, null, 700))
        assertFalse(PhoneHands.brightnessReady(current, PhoneHands.Look(current.summary, emptyMap()), display, 700))
        for (changed in listOf(view.copy(secret = true), view.copy(partial = true), view.copy(cut = setOf(1)),
                view.copy(dialog = false), view.copy(items = view.items + ScreenItem(2, "button", "OK", tappable = true)))) {
            val other = PhoneHands.Look(Summary(changed, current.summary.sources), emptyMap(), current.windows)
            assertFalse(PhoneHands.brightnessReady(other, other, display, 700))
        }
    }

    @Test fun aRepeatedScaledFrameOrOtherStartingWindowIsNotTheBrightnessPopup() {
        for (look in listOf(read(bounds = listOf(55, 74, 2153, 327)), read(bounds = listOf(0, -10, 2208, 327)),
                read(app = "other"), read(label = "Volume"), read(role = "TextView"), read(focus = false))) {
            assertFalse(ready(look, look))
        }
    }
}
