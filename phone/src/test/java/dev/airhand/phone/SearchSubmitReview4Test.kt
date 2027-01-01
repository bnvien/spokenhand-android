package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** Submitting a search: qualified Chrome bar, own window only, busy pages. */
class SearchSubmitReview4Test {
    private fun area(i: Int) = listOf(60, 80 + 90 * i, 940, 150 + 90 * i)

    private fun f(i: Int, hint: String, id: String = "", viewId: String = "") =
        ScreenItem(i, "field", "", hint, tappable = true, editable = true, id = id, viewId = viewId, area = area(i))
    private fun view(app: String, vararg items: ScreenItem) = ScreenView(app, "Page", items.toList(), keyboard = true)
    private val chrome = "com.android.chrome"

    // The new fields stay local: not in the screen JSON the Brain reads.
    @Test fun newFieldsNeverReachTheModel() {
        val item = f(1, "Search", "url_bar", "com.android.chrome:id/url_bar").copy(overlay = true)
        val v = view(chrome, item).copy(foreign = true)
        val json = ScreenJson.view(v)
        for (word in listOf("com.android.chrome:id", "viewId", "overlay", "foreign")) assertFalse(word, word in json)
    }
}
