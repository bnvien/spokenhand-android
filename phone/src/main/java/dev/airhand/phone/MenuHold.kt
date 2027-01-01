package dev.airhand.phone

/** A physical long press can hit a different control inside the named row.
 * Require an unambiguous centre on the fresh screen before touching it. */
internal object MenuHold {
    fun target(view: ScreenView, item: ScreenItem): List<Int>? {
        if (view.unreadable || item.secret || !item.enabled || item.area.size != 4) return null
        val (l, t, r, b) = item.area
        if (l >= r || t >= b) return null
        return item.area
    }
}
