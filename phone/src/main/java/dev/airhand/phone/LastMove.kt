package dev.airhand.phone

/**
 * The one harmless move an earlier request of this session asked for, so that a plain repeat of it ("next", "again", in any
 * language) runs without the planner. Only a scroll, a swipe or a zoom that the planner marked as harmless and that was its
 * request's only step is kept, and anything else the phone does forgets it. No phrase stands here: the planner names a few with
 * its ending, in the owner's language, and [LiveFollowUp] sorts all others. Words sorted a repeat count again for the same move
 * on the same page.
 */
internal class LastMove {
    /** [run]: the run that made it last. [quiet]: its request ended with the move, with nothing to say. */
    class Kept(val act: Act, val words: List<String>, val run: String, val quiet: Boolean) {
        /** For the check of the words. Holds nothing from the screen. */
        val say get() = when (act) {
            is Act.Scroll -> "Scroll ${act.direction}"
            is Act.ScrollBy -> "Scroll ${act.direction}"
            is Act.Zoom -> "Zoom ${act.direction}"
            else -> ""
        }
    }

    /** [list]: what was moved, as it was before; null for the whole page. [page]: the screen after the move. Only compared here: it may be a page
     * that nobody has vouched for ([ReadPage]). */
    private class Made(val move: Kept, val list: ScreenItem?, val page: ScreenView)

    private var kept: Made? = null
    private var earlier: Made? = null
    private val repeats = mutableSetOf<String>()

    @Synchronized fun get() = kept?.move
    /** The colour grid of the page after it, for [ZoomGesture.changed]. */
    val shown: FrameStamp? @Synchronized get() = kept?.page?.frame

    /** Before anything else is done on the screen. */
    @Synchronized fun starting() { kept?.let { earlier = it }; kept = null }

    /** [act] ran on [view] and left [after]. */
    @Synchronized fun made(act: Act, view: ScreenView, after: ScreenView, words: List<String>, run: String, quiet: Boolean, again: Boolean) {
        val last = kept ?: earlier
        kept = null
        val ref = (act as? Act.Scroll)?.ref
        val list = ref?.let { r -> view.items.firstOrNull { it.ref == r } }
        if (act !is Act.Scroll && act !is Act.ScrollBy && act !is Act.Zoom || ref != null && (list == null || !list.scrollable || list.secret)) return
        if (!together(view, after)) return
        val same = last != null && last.move.act.unnumbered() == act.unnumbered() && together(last.page, after) &&
            (last.list == null) == (list == null) && (list == null || sameList(checkNotNull(last.list), list))
        if (!same) repeats.clear()
        kept = Made(Kept(act, if (again && last != null) last.move.words else words, run, quiet), list, after.copy(image = null))
    }

    /** The request of [run] ended. [quiet]: without anything to say. [again]: what the planner said would ask for it once more. */
    @Synchronized fun ended(run: String, quiet: Boolean, again: List<String> = emptyList()) {
        val made = kept?.takeIf { it.move.run == run } ?: return
        kept = Made(Kept(made.move.act, made.move.words, run, quiet), made.list, made.page)
        if (quiet) again.forEach(::keep)
    }

    private fun plain(words: String) = words.lowercase().filter { it.isLetterOrDigit() || it == ' ' }.trim()
    @Synchronized fun keep(words: String) { plain(words).takeIf { it.isNotEmpty() }?.let(repeats::add) }
    @Synchronized fun known(words: String) = kept != null && plain(words) in repeats

    /** The same move on [now], or null when this is not surely the page it was made on. */
    @Synchronized fun on(now: ScreenView): Act? {
        val made = kept ?: return null
        if (!together(made.page, now) || made.page.keyboard != now.keyboard) return null
        val before = labels(made.page)
        val labels = labels(now)
        if (labels.count { it in before } * 3 < labels.size * 2 || labels.isEmpty() && ScreenReader.page(now).items.size != ScreenReader.page(made.page).items.size) return null
        val list = made.list ?: return made.move.act
        val found = now.items.singleOrNull { it.scrollable && it.enabled && !it.secret && sameList(list, it) } ?: return null
        return (made.move.act as Act.Scroll).copy(ref = found.ref)
    }

    companion object {
        /** Words longer than this say more than "once more". */
        const val MOST = 40
        /** How far an area may be off, in thousandths of the screen. */
        private const val OFF = 30

        fun repeatable(step: Decision) = step.effect == Effect.NONE &&
            // "Again" at the end of a page has nothing to repeat, and "a bit more" does not mean the whole way.
            (step.act is Act.Scroll && !step.act.far || step.act is Act.ScrollBy || step.act is Act.Zoom)

        private fun Act.unnumbered() = if (this is Act.Scroll) copy(ref = null) else this
        private fun together(a: ScreenView, b: ScreenView) = a.app == b.app && a.window == b.window && a.dialog == b.dialog &&
            a.otherInFront == b.otherInFront && !b.unreadable && !b.secret
        private fun near(a: List<Int>, b: List<Int>) = a.size == b.size && a.indices.all { kotlin.math.abs(a[it] - b[it]) <= OFF }
        private fun sameList(a: ScreenItem, b: ScreenItem) = a.role == b.role && a.id == b.id && a.axis == b.axis && near(a.area, b.area)
        private fun labels(view: ScreenView) = view.items.filter { !it.scrollable && !it.passing }.map { it.text }.filter { it.isNotBlank() }.toSet()

        private const val PHOTO = "photos?|pictures?|pics?|images?|videos?|clips?|reels?"
        private val photo = Regex("\\b(?:$PHOTO)\\b")
        private val shot = Regex("^(?:$PHOTO)\\b")
        /** Whether any of [words], of the owner or of the planner for its step, are about a photo or a video. */
        fun photo(words: List<String>) = words.any { photo.containsMatchIn(Route.words(it)) }

        /**
         * Whether [act], planned together with its ending, left the page as it was meant: something new is there. Where a photo or a video
         * fills the place, before or after the move, or [asked] for one, it also has to stand in the middle and not between two. When the
         * texts cannot tell, the answer is no and the planner gets the picture.
         */
        fun whole(act: Act, before: ScreenView, now: ScreenView, asked: Boolean = false): Boolean {
            if (!together(before, now)) return false
            // What a system panel over the page shows is nothing new on it.
            val view = ScreenReader.page(before)
            val after = ScreenReader.page(now)
            val direction = when (act) { is Act.Scroll -> act.direction; is Act.ScrollBy -> act.direction; else -> return false }
            val sideways = direction == Direction.LEFT || direction == Direction.RIGHT
            val old = labels(view)
            if (labels(after).all { it in old }) return false
            fun size(a: List<Int>) = (a[2] - a[0]).toLong() * (a[3] - a[1])
            val named = (act as? Act.Scroll)?.ref?.let { ref -> view.items.firstOrNull { it.ref == ref } ?: return false }
            val lists = after.items.filter { it.scrollable && it.area.size == 4 }
            val box = when {
                named != null -> (lists.singleOrNull { sameList(named, it) } ?: return false).area
                sideways -> (lists.filter { it.axis == "horizontal" }.maxByOrNull { size(it.area) } ?: return false).area
                else -> listOf(0, 0, 1000, 1000)
            }
            val (left, top, right, bottom) = box
            fun filling(page: ScreenView) = page.items.filter { !it.scrollable && !it.secret && it.area.size == 4 && it.text.isNotBlank() &&
                it.area[0] >= left - 5 && it.area[1] >= top - 5 && it.area[2] <= right + 5 && it.area[3] <= bottom + 5 &&
                (it.area[2] - it.area[0]) * 2 >= right - left && (it.area[3] - it.area[1]) * 2 >= bottom - top }.maxByOrNull { size(it.area) }
            // In a feed, a row of cards or a page of text it may stop anywhere.
            fun viewer(page: ScreenView) = filling(page)?.let { item -> (item.role == "image" || shot.containsMatchIn(Route.words(item.text))) &&
                (item.area[2] - item.area[0]) * 4 >= (right - left) * 3 && (item.area[3] - item.area[1]) * 4 >= (bottom - top) * 3 } == true
            if (!asked && !viewer(view) && !viewer(after)) return true
            val filling = filling(after) ?: return !sideways
            // The next photo may have shown at the edge before, so it only has to be another one than stood there.
            val another = filling(view)?.let { it.text != filling.text } ?: (filling.text !in old)
            val (l, t, r, b) = filling.area
            return another && if (sideways) kotlin.math.abs(l + r - left - right) * 50 <= (right - left) * 3
                else kotlin.math.abs(t + b - top - bottom) * 50 <= (bottom - top) * 3
        }
    }
}
