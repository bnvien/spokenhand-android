package dev.airhand.phone

/** Thousandths of the full display, in the same space as TapAt. */
internal data class DropSpot(val x: Int, val y: Int) {
    val region: String get() {
        val column = when { x < 333 -> "left"; x > 666 -> "right"; else -> "centre" }
        val row = when { y < 333 -> "upper"; y > 666 -> "lower"; else -> "middle" }
        return "$row $column"
    }
}

internal fun Act.DragDrop.describe(source: String, target: String) = when {
    spot != null -> "$source to empty space at ${spot.x},${spot.y}"
    else -> "$source onto $target"
}

internal object DragDrop {
    class Attempt {
        @Volatile var down = false
        @Volatile var pickup = false
        @Volatile var travel = false
        @Volatile var block: DropSurface.Block? = null
        fun refuse(reason: DropSurface.Block): Boolean {
            block = reason
            return false
        }
        fun failure() = when {
            !down -> Done.Refused(block?.reason ?: "The phone couldn’t start the gesture.", untouched = true)
            pickup && !travel -> Done.Refused("I started the drag but stopped before dropping it at the requested spot.")
            !travel -> Done.Refused("I started the hold but stopped before moving the item.")
            else -> Done.Refused("I started moving the item but couldn’t confirm where it landed.")
        }
    }

    // A hold can open a menu over an otherwise clear drop. Start the drag
    // inside the source, along the reviewed path, without approaching the drop.
    fun pickupPoint(x: Float, y: Float, toX: Float, toY: Float, box: DropSurface.Box,
                    slop: Int): Pair<Float, Float>? {
        val dx = toX - x
        val dy = toY - y
        val length = kotlin.math.hypot(dx, dy)
        if (slop <= 0 || length < slop * 4.5f || !box.contains(x.toInt(), y.toInt())) return null
        // A minimal move can leave a long-press menu open. Use as much of
        // the source as possible, still on the approved line. Stop short of
        // its edge, and never cover more than a third of the full path.
        fun edge(p: Float, delta: Float, low: Int, high: Int) = when {
            delta > 0 -> (high - 3 - p) / delta
            delta < 0 -> (low + 3 - p) / delta
            else -> Float.POSITIVE_INFINITY
        }
        val fraction = minOf(4f * slop / length, 1f / 3, edge(x, dx, box.l, box.r), edge(y, dy, box.t, box.b))
        if (fraction * length < slop * 1.5f) return null
        val px = x + dx * fraction
        val py = y + dy * fraction
        return if (box.contains(px.toInt(), py.toInt(), -2, -2)) px to py else null
    }

    // Some launchers animate the menu away after the pickup. Re-read only
    // a still-occupied point. A change of app, cancellation or incomplete
    // read ends the gesture immediately. Never infer clearance from time.
    fun recheckPickup(reason: DropSurface.Block?, elapsed: Long) =
        reason == DropSurface.Block.OCCUPIED && elapsed in 0 until 320L

    // Android can complete a stationary, continuing stroke as soon as DOWN is delivered.
    // Measure from dispatch. A later callback must not add a second long press.
    fun remainingHold(started: Long, now: Long, holdMs: Long): Long =
        (holdMs - (now - started).coerceAtLeast(0L)).coerceAtLeast(0L)

    data class Endpoint(val label: String, val x: Int, val y: Int)
    data class Plan(val from: Endpoint, val to: Endpoint, val spot: DropSpot? = null) {
        val notice get() = when {
            spot != null -> "Drag “${from.label}” to ${to.label}"
            else -> "Drag “${from.label}” onto “${to.label}”"
        }
    }

    /** Only what the gesture needs: two distinct points on the screen. Which item and where is the planner's choice,
     * and a drag it marks as a final action is reviewed before it runs. */
    fun plan(view: ScreenView, act: Act.DragDrop): Plan? {
        if (act.to == null && act.spot == null) return null
        fun endpoint(ref: Int): Endpoint? {
            val item = view.items.singleOrNull { it.ref == ref } ?: return null
            if (item.secret || item.area.size != 4) return null
            val (l, t, r, b) = item.area
            if (l >= r || t >= b) return null
            return Endpoint(item.text.trim().ifEmpty { item.role }.take(70), (l + r) / 2, (t + b) / 2)
        }
        val from = endpoint(act.from) ?: return null
        val to = if (act.spot != null) {
            val (x, y) = act.spot
            if (x !in 0..1000 || y !in 0..1000) return null
            Endpoint("empty space (${act.spot.region})", x, y)
        } else endpoint(act.to ?: return null) ?: return null
        if (from.x == to.x && from.y == to.y) return null
        return Plan(from, to, act.spot)
    }
}
