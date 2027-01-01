package dev.airhand.phone

/** Research is available to supported planners. */
internal object ResearchWire {
    fun create(planner: String, record: ResearchRecord?, onKept: (String) -> Unit = {}, search: ResearchTransport): PhoneResearch? {
        if (LineProfile.find(planner) == null) return null
        return PhoneResearch(record, search, onKept)
    }
}
