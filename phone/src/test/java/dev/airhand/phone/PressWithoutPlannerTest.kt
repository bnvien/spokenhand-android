package dev.airhand.phone

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Controls and rows whose words ask for more than opening something are never pressed for a request no planner has seen
 * ([AgentGate.sure]). The labels come from the reviews of names that look like actions. */
class PressWithoutPlannerTest {
    private fun area(i: Int) = listOf(0, 100 + 100 * i, 1000, 190 + 100 * i)
    private fun page(role: String, label: String, hint: String = "", id: String = "") = ScreenView("com.google.android.apps.messaging", "Messages", listOf(
        ScreenItem(1, "heading", "Messages", area = area(0)),
        ScreenItem(2, "row", "Sam Carter · Lunch tomorrow?", tappable = true, id = "swipeableContainer", area = area(1)),
        ScreenItem(3, role, label, hint, tappable = true, id = id, area = area(6))))
    private fun sure(view: ScreenView) = AgentGate.sure(view, Act.Tap(3))

    @Test fun aWordOfActionKeepsTheButtonForThePlanner() {
        for (label in listOf("Delete", "Delete All", "Archive", "Call", "Block", "Block Number", "Clear History", "Mark All Read", "Move To Trash",
                "Xoá Tất Cả", "Borrar Todo", "Eliminar Chat", "删除对话", "삭제", "Delete-Mary Jane", "Delete de Lima", "Gọi Lan", "Lan Thanh Toán",
                "Đặt Hàng Nhanh", "Llamar Ana", "Ana Pagar", "王小明 Send"))
            for (role in listOf("button", "row")) assertFalse("$role $label", sure(page(role, label)))
        assertFalse(sure(page("button", "Ari Lane", hint = "Double tap to delete")))
        assertFalse(sure(page("button", "王小明", id = "delete_button")))
        // The same page and place, with a name that only opens something.
        assertTrue(sure(page("button", "More options")))
    }
}
