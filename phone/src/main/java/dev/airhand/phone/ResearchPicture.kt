package dev.airhand.phone

/** Only a selection travels with a decision. A null area requests the ordinary overview. */
internal data class ResearchPicture(val area: Act.LookCloser? = null) {
    val detail get() = if (area == null) AgentBudget.IMAGE_DETAIL else AgentBudget.CLOSER_DETAIL
    val mime get() = "image/" + (if (area == null) AgentBudget.IMAGE_FORMAT else AgentBudget.CLOSER_FORMAT).lowercase()
    val maxBytes get() = if (area == null) AgentBudget.IMAGE_BYTES else AgentBudget.CLOSER_BYTES

    fun refusal(view: ScreenView): String? {
        if (!ResearchSettings.deepResearcher.model.images) return "The Deep Researcher cannot accept pictures."
        // Messages that rest on a file or a saved detail are never a researcher's, and a picture could show one.
        if (view.app == OwnPages.APP || view.panes.any { it.app == OwnPages.APP }) return "No picture of the owner's chat goes to a researcher."
        CloserLook.refusal(view, area ?: SCREEN, "Research picture")?.let { return it }
        return if (view.picture == null) UNAVAILABLE else null
    }

    /** A requested attachment cannot silently turn into a search without its evidence. */
    class Unavailable : Exception()

    class Attachment(private val image: ByteArray, private val ticket: PictureGuard.Ticket) {
        fun check() {
            if (!ticket.check(excludeIdentifiers = true, excludeChat = true)) throw Unavailable()
        }

        fun bytes(): ByteArray {
            check()
            return image
        }
    }

    fun capture(hands: Hands, view: ScreenView): Attachment? {
        val source: ScreenView
        val bytes = if (area == null) {
            val fresh = hands.researchScreen(view) ?: return null
            if (!CloserLook.samePage(view, fresh) || refusal(fresh) != null) return null
            source = fresh
            fresh.picture
        } else {
            val crop = hands.closerLook(view, area) ?: return null
            if (crop.area != area || !CloserLook.samePage(view, crop.view) || !crop.matches(crop.view)) return null
            source = crop.view
            crop.bytes
        }
        val ticket = source.frame?.ticket ?: return null
        return bytes?.takeIf { it.size in 1..maxBytes }?.let { Attachment(it, ticket) }
    }

    companion object {
        val SCREEN = Act.LookCloser(0, 0, 1000, 1000)
        const val UNAVAILABLE = "Research picture ${CloserLook.UNAVAILABLE_REASON}"

        fun parse(value: Any): ResearchPicture? = when (value) {
            "none" -> null
            "screen" -> ResearchPicture()
            is Map<*, *> -> {
                require(value.keys == setOf("left", "top", "right", "bottom"))
                fun point(key: String) = requireNotNull(value[key] as? Int)
                ResearchPicture(Act.LookCloser(point("left"), point("top"), point("right"), point("bottom")))
            }
            else -> throw IllegalArgumentException()
        }
    }
}
