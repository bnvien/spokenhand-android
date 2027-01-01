package dev.airhand.phone

/** What a provider's model can do. Unknown tools stay off. */
internal data class SearchModel(val id: String,
                                val web: Boolean = false, val multiple: Boolean = false, val shell: Boolean = false,
                                val images: Boolean = false, val title: String = id, val slot: KeySlot = KeySlot.OPENAI,
                                /** What it is sold at, the fastest first. */
                                val speeds: List<ServiceTier> = listOf(ServiceTier.DEFAULT),
                                /** The most tokens a deep and a light answer may have. */
                                val deep: Int = 8_192, val light: Int = Sol.MAX_OUTPUT) {
    companion object {
        val SOL = SearchModel(Sol.MODEL, web = true, multiple = true, shell = true, images = true,
            title = OpenAiProfile.SOL_LOW.title, speeds = ServiceTier.entries)
        /** What it thinks counts as output, and pages it opens are read again with each step. */
        val OPUS = SearchModel(ClaudeProfile.OPUS.model, web = true, multiple = true, shell = true, images = true,
            title = ClaudeProfile.OPUS.title, slot = KeySlot.ANTHROPIC, deep = 32_000, light = 16_000)
    }
}

/** A model at a speed, as Setup has it for a [Job]. */
internal data class ModelChoice(val model: SearchModel, val speed: ServiceTier)

/**
 * Who works for the planner. Setup offers [models], the first one preselected. To offer another, add it to the list: its line in
 * [SearchModel] says all that differs.
 */
internal enum class Job(val key: String, val models: List<SearchModel>, private val first: ServiceTier) {
    /** Looks things up, for deep and for quick questions. */
    RESEARCHER("researcher", listOf(SearchModel.SOL, SearchModel.OPUS), ServiceTier.ULTRAFAST),
    /** Finds pictures, sums up conversations and sorts what is added to a task. */
    HELPER("helper", listOf(SearchModel.SOL), ServiceTier.FAST);

    /** What was stored, or what an owner who has chosen nothing gets. Each model keeps a speed of its own. */
    fun choice(model: String?, speed: (SearchModel) -> String?): ModelChoice {
        val chosen = models.find { it.id == model } ?: models.first()
        return ModelChoice(chosen, chosen.speeds.find { it.wire == speed(chosen) } ?: chosen.speeds.find { it >= first } ?: chosen.speeds.last())
    }
    val preselected get() = choice(null) { null }
}

internal enum class ResearchKind(val wire: String, val rules: String) {
    QUICK("quick", LightResearcher.RULES), STANDARD("standard", DeepResearcher.RULES), THOROUGH("thorough", DeepResearcher.RULES);

    val engine get() = ResearchSettings.engine(this)
    companion object {
        fun parse(value: Any?) = requireNotNull(entries.find { it.wire == value })
    }
}

/** The researcher and the helper, whichever model plans. */
internal object ResearchSettings {
    const val DEFAULT_EFFORT = "medium"
    val efforts = listOf("low", "medium", "high")
    const val HELPER_EFFORT = "low"
    @Volatile var researcher = Job.RESEARCHER.preselected
        private set
    @Volatile var helper = Job.HELPER.preselected
        private set
    /** Only a test sets another one, to keep a paid round small. */
    @Volatile var deepResearcher = deep(researcher, DEFAULT_EFFORT)
    @Volatile var lightResearcher = light(researcher, DEFAULT_EFFORT)
        private set
    /** The search for pictures is the helper's. */
    @Volatile var pictures = light(helper)
        private set

    /** Setup's choice, from the next question on. */
    fun use(researcher: ModelChoice, helper: ModelChoice, effort: String = DEFAULT_EFFORT) {
        this.researcher = researcher
        this.helper = helper
        deepResearcher = deep(researcher, effort)
        lightResearcher = light(researcher, effort)
        pictures = light(helper)
    }

    /** Keep each read and a fresh attempt within the same allowance as the whole answer. */
    fun engine(kind: ResearchKind): SearchEngine {
        if (kind == ResearchKind.QUICK) return lightResearcher
        val base = deepResearcher
        if (kind == ResearchKind.STANDARD) return base
        val most = minOf(110_000L, base.timeoutMs + 10_000L)
        return base.copy(maxCalls = 6, timeoutMs = most, readMs = most.toInt(), againMs = most)
    }

    private fun deep(by: ModelChoice, effort: String): SearchEngine {
        // Regular speed has taken 58 seconds. Keep the old ceilings even at Low.
        val level = efforts.indexOf(effort)
        val most = if (by.speed == ServiceTier.DEFAULT) 90_000L + level * 5_000L else 60_000L + level * 10_000L
        return SearchEngine(by.model, effort, by.speed, "medium", 3, true, by.model.deep, 1200, most, most.toInt(),
            progress = "Thinking through your question.", progressIntervalMs = 5_000L, againMs = most)
    }

    private fun light(by: ModelChoice, effort: String? = null): SearchEngine {
        // No progress before a quick answer, so stay below the voice's stall clock. Pictures keep their own read limit.
        val most = if (effort == null) 25_000L else 25_000L + efforts.indexOf(effort) * 2_000L
        return SearchEngine(by.model, effort ?: HELPER_EFFORT, by.speed, "low", 1, false,
            by.model.light, 400, most, if (effort == null) 18_000 else most.toInt(), progress = null)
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
    /** One short call of the helper ([ResearchSettings.helper], whose model it takes). A null model turns summaries off; the ceiling still applies. */
    data class Summariser(val model: String?, val effort: String, val maxOutput: Int)

    // Measured December 21, 2026 (gpt-6.2-sol, medium, standard tier; a script that is not in this repository): a dense two-person
    // conversation is about 690 bytes and 180 tokens a minute; 60 minutes (41 KB, 10,700 tokens) added no latency
    // beyond run-to-run noise, and a repeated block is read from cache. So the verbatim part is generous, about 23
    // minutes (4,100 tokens), and the ceiling, used only while no summary is ready, keeps the block inside its room
    // ([AgentBudget.CONVERSATION_BYTES]) with JSON escaping.
    val BUDGET = Budget(verbatimBytes = 16_000, keepAfterFoldBytes = 8_000, ceilingBytes = 28_000,
        ceilingCutToBytes = 20_000, retryGrowthBytes = 2_000, narrativeChars = 1_200, carriedItemChars = 200,
        summaryBytes = 6_000, recentBytes = 2_000)
    val SUMMARISER = Summariser(SearchModel.SOL.id, ResearchSettings.HELPER_EFFORT, 1_500)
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
        /** Of a saved full research answer whose words matched. */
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

internal data class SearchEngine(val model: SearchModel, val effort: String, val tier: ServiceTier,
                                 val context: String, val maxCalls: Int, val code: Boolean, val output: Int,
                                 val queryLimit: Int, val timeoutMs: Long, val readMs: Int,
                                 /** null uses the planner's note, otherwise report this activity at dispatch. */
                                 val progress: String?,
                                 val progressIntervalMs: Long = 0L,
                                 /** After a lost connection the second try gets at least this long, also past [timeoutMs]:
                                  * finished research took 18 to 41 s. 0: what is left. */
                                 val againMs: Long = 0L) {
    val web get() = model.web
    val shell get() = code && model.shell
    val calls get() = if (web && !model.multiple) 1 else maxCalls
    val capabilities get() = buildList {
        if (!web) add("no_web") else if (calls < maxCalls) add("single_search")
        if (code && !shell) add("no_shell")
    }.joinToString("_").ifEmpty { "ok" }
    val restrictions get() = buildString {
        if (!web) append("\nNo web access. Disclose any facts you cannot verify.")
        if (calls < maxCalls) append("\nOnly one tool call is available. State any coverage gap.")
        if (!shell) append("\nCode execution is unavailable. Show your method and flag unchecked calculations.")
    }

    /** A busy speed gives way to the next slower one this model has. */
    fun slower(): SearchEngine? = model.speeds.find { it > tier }?.let { copy(tier = it) }
}
