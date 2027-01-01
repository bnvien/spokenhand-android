package dev.airhand.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Which message a Reply button answers, from the accessibility tree alone. */
class RowOwnerTest {
    private fun view(vararg nodes: RawNode): ScreenView {
        val root = RawNode("FrameLayout", children = nodes.toList(), bounds = listOf(0, 0, 1000, 1000))
        val window = RawWindow("app", "lab.mail", "Lab Mail", root, true, root.bounds)
        return checkNotNull(ScreenReader.summarize(listOf(window), 1000, 1000, { "Lab Mail" }).first).view
    }

    private fun entry(top: Int, sender: String, buttonLeft: Int) = RawNode("LinearLayout", bounds = listOf(0, top, 1000, top + 200),
        children = listOf(
            RawNode("TextView", text = sender, bounds = listOf(0, top, 600, top + 100)),
            RawNode("Button", text = "Reply", clickable = true, bounds = listOf(buttonLeft, top + 100, buttonLeft + 200, top + 200))))

    @Test fun replyButtonsSayWhichEntryTheyBelongTo() {
        // The second entry's button sits further left, so position alone would pair them the other way round.
        val list = RawNode("RecyclerView", scrollable = true, bounds = listOf(0, 100, 1000, 900),
            children = listOf(entry(100, "Tess Park · Team lunch", 700), entry(400, "Mai Tran · Keys", 50)))
        val screen = view(list)
        val tess = screen.items.single { it.text.startsWith("Tess") }
        val mai = screen.items.single { it.text.startsWith("Mai") }
        val replies = screen.items.filter { it.text == "Reply" }.sortedBy { it.area[1] }
        assertEquals(listOf(tess.ref, mai.ref), replies.map { it.within })
        assertNull(tess.within)
        val json = ScreenJson.view(screen)
        assertEquals(true, json.contains("\"text\":\"Reply\",\"tap\":true,\"in\":${tess.ref},"))
        assertEquals(replies.map { it.within }, ScreenJson.readView(json).items.filter { it.text == "Reply" }.sortedBy { it.area[1] }.map { it.within })
    }

    @Test fun aControlInsideATappableRowBelongsToThatRow() {
        val row = RawNode("LinearLayout", clickable = true, bounds = listOf(0, 100, 1000, 300), children = listOf(
            RawNode("TextView", text = "Wi-Fi alarm", bounds = listOf(0, 100, 600, 300)),
            RawNode("Switch", checkable = true, clickable = true, bounds = listOf(800, 150, 950, 250))))
        val screen = view(RawNode("RecyclerView", scrollable = true, bounds = listOf(0, 0, 1000, 900), children = listOf(row,
            RawNode("TextView", text = "Footer", bounds = listOf(0, 400, 1000, 500)))))
        val owner = screen.items.single { it.role == "row" }
        assertEquals(owner.ref, screen.items.single { it.role == "switch" }.within)
        // A tappable dialog holding its own buttons is not a list row.
        val dialog = view(RawNode("LinearLayout", clickable = true, bounds = listOf(0, 100, 1000, 600), children = listOf(
            RawNode("TextView", text = "Allow access?", bounds = listOf(0, 100, 1000, 300)),
            RawNode("Button", text = "Allow", clickable = true, bounds = listOf(0, 400, 1000, 500)))))
        assertNull(dialog.items.single { it.text == "Allow" }.within)
    }
}
