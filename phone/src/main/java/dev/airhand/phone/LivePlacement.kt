package dev.airhand.phone

import kotlin.math.abs

/** Where the overlay's parts go. Pure geometry in screen pixels. */
internal object LivePlacement {
    const val EDGE_DP = 8

    /** Check the actual disc, including during an inset change before placement catches up. */
    fun stopClear(disc: Box?, display: Box, keyboard: Box?, imeBottom: Int): Boolean =
        disc != null && !disc.empty && disc in display && disc.bottom <= display.bottom - imeBottom &&
            (keyboard == null || disc.overlap(keyboard) == 0L)

    /** Anchor by the icon. Do not reuse a location under the keyboard or in the lower half of the screen. */
    fun iconPanel(room: Box, remembered: Box?, screenMiddle: Int, width: Int, height: Int, iconLeft: Int, iconTop: Int): Box {
        val orb = remembered?.takeIf { it.centerY <= screenMiddle && it in room }
        val left = if (orb != null) orb.left - iconLeft else ((room.left + room.right - width) / 2).coerceAtLeast(room.left)
        val top = if (orb != null) orb.top - iconTop else room.top
        return Box(left, top, left + width, top + height)
    }

    /** Words where a call's captions begin: centred, [gap] below the place of the icon, which is [icon] wide and high. */
    fun underIcon(room: Box, remembered: Box?, screenMiddle: Int, icon: Int, gap: Int, width: Int, height: Int): Box {
        val at = iconPanel(room, remembered, screenMiddle, icon, icon, 0, 0)
        val left = (at.centerX - width / 2).coerceIn(room.left, maxOf(room.left, room.right - width))
        return Box(left, at.bottom + gap, left + width, at.bottom + gap + height)
    }

    /**
     * The spot for the pill nearest to where the person left it that covers nothing in use.
     * If everything is in use, the spot that covers the least.
     */
    fun pill(width: Int, height: Int, homeX: Float, homeY: Float, free: Box, avoid: List<Box>, gap: Int): Box {
        val roomX = (free.width - width).coerceAtLeast(0)
        val roomY = (free.height - height).coerceAtLeast(0)
        val x = free.left + (roomX * homeX.coerceIn(0f, 1f)).toInt()
        val y = free.top + (roomY * homeY.coerceIn(0f, 1f)).toInt()
        val xs = listOf(x, free.left, free.left + roomX) + avoid.flatMap { listOf(it.left - gap - width, it.right + gap) }
        val ys = listOf(y, free.top, free.top + roomY) + avoid.flatMap { listOf(it.top - gap - height, it.bottom + gap) }
        return xs.flatMap { left -> ys.map { top -> left to top } }
            .filter { (left, top) -> left in free.left..free.left + roomX && top in free.top..free.top + roomY }
            .map { (left, top) -> Box(left, top, left + width, top + height) }
            .minWith(compareBy<Box> { spot -> avoid.sumOf { spot.overlap(it) } }
                // A short vertical move is calmer than a jump to the side.
                .thenBy { abs(it.top - y) + 2L * abs(it.left - x) })
    }

    /** The room above the keyboard. A keyboard that leaves less than [least] above it is ignored. */
    fun aboveKeys(area: Box, keys: Box?, edge: Int, least: Int): Box {
        if (keys == null) return area
        return if (keys.top - edge > area.top + least && keys.top < area.bottom) area.copy(bottom = keys.top - edge) else area
    }

    /** Whether the camera's small picture, or the words beside it, would cover something the owner must see. */
    fun hides(picture: Box, words: Box?, targets: List<Box>) =
        targets.any { it.overlap(picture) > 0 || words != null && it.overlap(words) > 0 }

    /**
     * Another place for the camera's small picture than [usual], under the icon: it covers
     * neither [targets], what Airhand is about to press, nor [words], the icon with its words. It stays at [now] while
     * that is free. Else the left or right edge, the one farther from the target, as near to its usual height as it can.
     */
    fun picture(usual: Box, now: Box?, free: Box, targets: List<Box>, words: Box, gap: Int): Box {
        val used = targets + words
        fun clear(spot: Box) = spot in free && used.none { spot.overlap(it) > 0 }
        if (now != null && now.width == usual.width && now.height == usual.height && clear(now)) return now
        val lowest = maxOf(free.top, free.bottom - usual.height)
        val tops = (listOf(usual.top, free.top, lowest) + used.flatMap { listOf(it.bottom + gap, it.top - gap - usual.height) })
            .filter { it in free.top..lowest }
        val left = free.left
        val right = maxOf(left, free.right - usual.width)
        val sides = if ((targets.firstOrNull()?.centerX ?: 0) < free.centerX) listOf(right, left) else listOf(left, right)
        fun at(x: Int) = tops.map { Box(x, it, x + usual.width, it + usual.height) }
        val near = compareBy<Box> { abs(it.top - usual.top) }
        val edges = sides.flatMap(::at)
        val middle = at(usual.left.coerceIn(left, right))
        return edges.filter(::clear).minWithOrNull(near) ?: middle.filter(::clear).minWithOrNull(near)
            // No free place at all: the target counts most.
            ?: (edges + middle).minBy { spot -> 4 * targets.sumOf { spot.overlap(it) } + spot.overlap(words) }
    }

    /** Where the owner put the camera's small picture, as shares of the free space, so it fits any screen. */
    data class Share(val x: Float, val y: Float)

    fun share(spot: Box, area: Box): Share {
        fun part(at: Int, room: Int) = if (room > 0) (at / room.toFloat()).coerceIn(0f, 1f) else 0f
        return Share(part(spot.left - area.left, area.width - spot.width), part(spot.top - area.top, area.height - spot.height))
    }

    /** The owner's place on this screen: from the whole [area], brought into what is [free] now, clear of the icon's [row]. */
    fun own(place: Share, width: Int, height: Int, area: Box, free: Box, row: Box, gap: Int): Box {
        val x = area.left + ((area.width - width).coerceAtLeast(0) * place.x.coerceIn(0f, 1f) + .5f).toInt()
        val y = area.top + ((area.height - height).coerceAtLeast(0) * place.y.coerceIn(0f, 1f) + .5f).toInt()
        return dragged(Box(x, y, x + width, y + height), free, row, gap)
    }

    /** The nearest place to [spot] that is whole on the screen and clear of the icon's [row]. */
    fun dragged(spot: Box, free: Box, row: Box, gap: Int): Box {
        val right = maxOf(free.left, free.right - spot.width)
        val low = maxOf(free.top, free.bottom - spot.height)
        fun at(x: Int, y: Int) = Box(x, y, x + spot.width, y + spot.height)
        val x = spot.left.coerceIn(free.left, right)
        val y = spot.top.coerceIn(free.top, low)
        val keep = row.grow(gap)
        if (at(x, y).overlap(keep) == 0L) return at(x, y)
        return listOf(at(x, keep.bottom), at(x, keep.top - spot.height), at(keep.left - spot.width, y), at(keep.right, y))
            .filter { it.left in free.left..right && it.top in free.top..low }
            .minByOrNull { abs(it.left - spot.left) + abs(it.top - spot.top) }
            // Too little room beside the icon: as low as it goes.
            ?: at(x, low)
    }

    /**
     * Where the small picture stands instead of the owner's place [home], or null while it can be there. It leaves
     * [targets], what Airhand is about to press or points out, and [words], a warning's or an open panel's, in view. Between
     * presses that follow each other it stays where it stepped to. [panel] is the icon with its words.
     */
    fun aside(home: Box, now: Box?, free: Box, targets: List<Box>, words: Box?, panel: Box, gap: Int): Box? {
        val hidden = hides(home, null, targets + listOfNotNull(words))
        val stays = now != null && now.width == home.width && now.height == home.height && now in free &&
            !hides(now, null, targets + panel)
        return when {
            stays && (hidden || targets.isNotEmpty()) -> now
            hidden -> picture(home, null, free, targets, panel, gap)
            else -> null
        }
    }

    /** The part of a target that a finger uses. A whole page cannot be kept clear, its middle can. */
    fun touched(aim: Aim, free: Box, finger: Int): Box {
        val a = aim.area
        if (aim.touch.dy != 0) return Box(a.centerX - finger, a.top + a.height * 15 / 100,
            a.centerX + finger, a.bottom - a.height * 15 / 100)
        if (aim.touch.dx != 0) return Box(a.left + a.width * 15 / 100, a.centerY - finger,
            a.right - a.width * 15 / 100, a.centerY + finger)
        val large = a.width.toLong() * a.height > free.width.toLong() * free.height * 35 / 100
        return if (large || a.empty) Box(a.centerX - finger, a.centerY - finger, a.centerX + finger, a.centerY + finger) else a
    }

    /** The area a drawn outline or circle takes up, including its line. */
    fun outline(mark: Mark, unit: Float): Box {
        val a = mark.area
        val x = if (mark.circle) a.width * .06f + 8 * unit else 6 * unit
        val y = if (mark.circle) a.height * .16f + 8 * unit else 6 * unit
        return Box((a.left - x).toInt(), (a.top - y).toInt(), (a.right + x).toInt(), (a.bottom + y).toInt())
    }
}
