package dev.airhand.phone

/** The helper finds pictures, sums up conversations and sorts follow-ups. */
internal data class Helper(val speed: ServiceTier = ServiceTier.FAST, val slot: KeySlot = KeySlot.OPENAI) {
    companion object {
        const val EFFORT = "low"
        const val SPEED_KEY = "helper_speed_" + Sol.MODEL
        @Volatile var current = Helper()

        fun chosen(speed: String?, subscription: Boolean) = Helper(
            ServiceTier.entries.find { it.wire == speed } ?: ServiceTier.FAST,
            if (subscription) KeySlot.CHATGPT else KeySlot.OPENAI)

        fun obsolete(key: String) = key.startsWith("researcher_") || key == "helper_model"
    }
}

/**
 * The session transcript's budgets and its summariser, as data in one place. Trying another budget is a change here.
 */
internal object ConversationSettings {
    data class Budget(
        /** Recent conversation sent word for word, in bytes of rendered entries. Past it a summary is started. */
        val verbatimBytes: Int,
        /** What stays word for word after a fold. */
        val keepAfterFoldBytes: Int,
        /** Hard ceiling of the verbatim part in a call when no summary is ready. The rest stays on the phone. */
        val ceilingBytes: Int,
        /** Above the ceiling the call drops this far at once, so its start stays the same for several calls. */
        val ceilingCutToBytes: Int,
        /** After a failed summary, the growth that allows the next try. */
        val retryGrowthBytes: Int,
        val narrativeChars: Int,
        val carriedItemChars: Int,
        /** The summary's room in a call. Past it the oldest carried items stay on the phone, not in the call. */
        val summaryBytes: Int,
        /**
         * Newest entries kept after the cached part of the block. A cache breakpoint only matches the same prefix up to
         * it, so the cached part grows in steps of this size instead of with every entry (measured December 21, 2026).
         */
        val recentBytes: Int = 2_000
    )
    /** One short call of the helper ([Helper.current], whose model it takes). A null model turns summaries off; the ceiling still applies. */
    data class Summariser(val model: String?, val effort: String, val maxOutput: Int)

    // Measured December 21, 2026 (gpt-6.2-sol, medium, standard tier; a script that is not in this repository): a dense two-person
    // conversation is about 690 bytes and 180 tokens a minute; 60 minutes (41 KB, 10,700 tokens) added no latency
    // beyond run-to-run noise, and a repeated block is read from cache. So the verbatim part is generous, about 23
    // minutes (4,100 tokens), and the ceiling, used only while no summary is ready, keeps the block inside its room
    // ([AgentBudget.CONVERSATION_BYTES]) with JSON escaping.
    val BUDGET = Budget(verbatimBytes = 16_000, keepAfterFoldBytes = 8_000, ceilingBytes = 28_000,
        ceilingCutToBytes = 20_000, retryGrowthBytes = 2_000, narrativeChars = 1_200, carriedItemChars = 200,
        summaryBytes = 6_000, recentBytes = 2_000)
    val SUMMARISER = Summariser(Sol.MODEL, Helper.EFFORT, 1_500)
    @Volatile var budget = BUDGET
    @Volatile var summariser = SUMMARISER
}

/**
 * Remembered conversations, as data in one place: what a recall returns, how often a running
 * conversation is saved, and the retention limit (off by default: everything is kept until the owner deletes it).
 */
internal object MemorySettings {
    data class Recall(
        /** Sessions returned, best first. */
        val sessions: Int = 3,
        /** Best-matching entries per session, each with [context] entries either side. */
        val entriesPerSession: Int = 3,
        val context: Int = 1,
        /** The whole untrusted_memory block, in bytes as sent. */
        val totalBytes: Int = 6_000,
        val entryChars: Int = 500,
        /** Of a saved full answer whose words matched. */
        val answerChars: Int = 1_200,
        /** Newest matching entries scored per lookup. */
        val candidates: Int = 2_000,
        /** Recalls one request may make. */
        val perRequest: Int = 2,
        val maxWords: Int = 12
    )
    data class Saving(val intervalMs: Long = 60_000L)
    /** Null keeps everything. */
    data class Retention(val keepDays: Int? = null, val keepSessions: Int? = null)

    @Volatile var recall = Recall()
    @Volatile var saving = Saving()
    @Volatile var retention = Retention()
}
