package dev.airhand.phone

/** The two images share a single capture. Only [view] travels the usual observation path. */
internal class CloserLook(val view: ScreenView, val area: Act.LookCloser, private val crop: ByteArray) {
    val bytes: ByteArray? get() = crop.takeIf { matches(view) }
    val label get() = "Closer look at [${area.left},${area.top},${area.right},${area.bottom}] in screen thousandths. " +
        "Use the full screen for coordinates."

    /** Only append to the matching current overview, never to a review or movement comparison. */
    fun parts(image: ByteArray?, prior: ByteArray?, tier: ServiceTier?, schema: String, mime: String): List<Map<String, String>> {
        require(prior == null && tier != null && schema == "android_step" && image != null &&
            view.samePicture(image) && matches(view))
        require(mime == "image/" + AgentBudget.CLOSER_FORMAT.lowercase())
        val url = "data:$mime;base64," + java.util.Base64.getEncoder().encodeToString(crop)
        return listOf(mapOf("type" to "input_text", "text" to label),
            mapOf("type" to "input_image", "detail" to AgentBudget.CLOSER_DETAIL, "image_url" to url))
    }

    fun inputTokens(width: Int, height: Int): Int {
        require(width in 1..AgentBudget.CLOSER_EDGE && height in 1..AgentBudget.CLOSER_EDGE)
        val count = patches(width, height)
        require(count <= AgentBudget.CLOSER_PATCHES)
        // The short region label fits within the same 2,000 token protocol allowance.
        return tokens(count)
    }

    /** The crop's cost in tokens, from its own size. */
    fun tokens(bytes: ByteArray): Int {
        val info = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, info)
        return inputTokens(info.outWidth, info.outHeight)
    }

    fun matches(current: ScreenView): Boolean {
        val overview = current.picture ?: return false
        return view.samePicture(overview) && current.frame === view.frame &&
            samePage(view, current) && refusal(current, area) == null
    }

    data class Crop(val x: Int, val y: Int, val width: Int, val height: Int)

    companion object {
        const val LIMIT = "No more closer looks. Answer with what you have. Never guess unreadable text."
        const val UNAVAILABLE_REASON = "unavailable. The screen changed, is private or cannot be captured."
        const val UNAVAILABLE = "Closer look $UNAVAILABLE_REASON"
        const val ATTACHED = "Closer look attached."
        const val GONE = "The closer look is not in this question. Use what your notes say, or look closer again if you still need it."

        /** [taken]: [view] came with its picture. A reading before one is taken cannot say what is painted black in it. */
        fun refusal(view: ScreenView, area: Act.LookCloser, name: String = "Closer look", taken: Boolean = true): String? {
            for (item in view.items) if (item.secret) {
                val box = item.area
                // The field is black in every picture. An area that is mostly the field shows nothing else.
                if (box.size != 4 || 2L * maxOf(0, minOf(area.right, box[2]) - maxOf(area.left, box[0])) * maxOf(0, minOf(area.bottom, box[3]) - maxOf(area.top, box[1])) >=
                    (area.right - area.left).toLong() * (area.bottom - area.top)) return "$name refused. This area contains a private field."
            }
            if (taken && !view.blackened) return "$name refused. This screen contains a private field."
            if (!Pictures.allowed || (if (taken) view.pictureBlock else view.captureBlock) != null || view.identifiers || BlockedScreens.app(view.app))
                return "$name $UNAVAILABLE_REASON"
            return null
        }

        // A secret can be behind a dialog, in a different pane, or past the summary's item limit.
        fun safe(windows: List<RawWindow>) = PictureBlock.from(windows) == null && windows.none(DeviceIdentifiers::visible)

        fun samePage(a: ScreenView, b: ScreenView) = a.window.isNotBlank() && a.window == b.window &&
            a.panes == b.panes && a.cut == b.cut && a.beyond == b.beyond && AgentExecutor.sameScreen(a, b)

        /** The page that was looked at, though something on it may have moved or counted on: a map that plays, a film, a clock. Enough for a closer
         * look, which presses nothing and comes with a whole picture and the page's words of the same moment. */
        fun samePlace(a: ScreenView, b: ScreenView) = a.window.isNotBlank() && a.panes == b.panes && PreciseScroll.samePage(a, b)

        // Round outward so a tiny box and the last row or column survive on either Fold screen.
        fun crop(area: Act.LookCloser, width: Int, height: Int): Crop {
            require(width > 0 && height > 0)
            val x = area.left * width / 1000
            val y = area.top * height / 1000
            return Crop(x, y, (area.right * width + 999) / 1000 - x, (area.bottom * height + 999) / 1000 - y)
        }

        fun patches(w: Int, h: Int) = ((w + 31) / 32) * ((h + 31) / 32)
        fun tokens(patches: Int) = (patches * 6 + 4) / 5

        /** Largest proportional fit, accounting for partial patches on both edges. */
        fun size(width: Int, height: Int): Pair<Int, Int> {
            val edge = maxOf(width, height)
            fun scaled(n: Int) = maxOf(1, (width.toLong() * n / edge).toInt()) to
                maxOf(1, (height.toLong() * n / edge).toInt())
            var hi = minOf(edge, AgentBudget.CLOSER_EDGE)
            if (hi == edge && patches(width, height) <= AgentBudget.CLOSER_PATCHES) return width to height
            var lo = 1
            while (lo < hi) {
                val mid = (lo + hi + 1) / 2
                val (w, h) = scaled(mid)
                if (patches(w, h) <= AgentBudget.CLOSER_PATCHES) lo = mid else hi = mid - 1
            }
            return scaled(lo)
        }
    }
}
