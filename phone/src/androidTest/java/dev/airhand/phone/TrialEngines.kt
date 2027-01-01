package dev.airhand.phone

import org.json.JSONArray
import org.json.JSONObject

/** Test-only typed adapter. The combined exchange is driven by text, never audio.
 * Use registered factories for the planner, including when speech engines are unavailable. */
internal object TrialEngines {
    val commit get() = BuildConfig.COMMIT
    fun choices() = Engines.choices() + EngineChoice("scripted", "scripted", null, null, "scripted")
    fun choice(id: String) = choices().single { it.id == id }
    fun info(part: Part, id: String) = if (id == "scripted")
        EngineInfo(part, id, "Scripted Settings", Runs.PHONE) else Engines.info(part, id)
    fun brain(id: String, phone: PhoneApp): Brain {
        check(phone.shareScreen && phone.vault.configured && TrialMeter.active != null)
        return Engines.brain(id, phone)
    }
    private fun claude(id: String) = ClaudeProfile.find(id)
    /** True when the planner needs the Anthropic key. */
    fun anthropic(id: String) = claude(id) != null
    fun model(id: String): String = if (id == "scripted") id else claude(id)?.model
        ?: OpenAiProfile.entries.single { it.id == id }.model
    private fun profile(id: String) = LineProfile.find(id)
    fun holdCents(id: String) = profile(id)?.let(TrialMeter::holdCents) ?: 0
    /** For the Mac, which has the ledger: US dollars per million tokens at the engine's own speed. */
    fun price(id: String): JSONObject {
        val profile = profile(id) ?: return JSONObject().put("unit", "none").put("holdCents", 0)
        val (price, times) = TrialMeter.price(profile.model) to TrialMeter.times(profile.speed)
        return JSONObject().put("unit", "token").put("holdCents", TrialMeter.holdCents(profile))
            .put("inputPerMillion", price.input * times / 100.0).put("cachedPerMillion", price.input * times / 2_000.0).put("outputPerMillion", price.output * times / 100.0)
    }
}

private fun EngineInfo.json(): JSONObject {
    return JSONObject().put("part", part.name.lowercase()).put("id", id).put("name", name)
        .put("where", runs.name.lowercase()).put("provider", provider).put("sends", JSONArray(sends.map { it.name.lowercase() }))
        .put("needsKey", needsKey).put("price", TrialEngines.price(id))
}

internal fun configurations() = JSONArray(TrialEngines.choices().map { choice ->
    val engines = JSONArray()
    val result = JSONObject().put("id", choice.id).put("commit", TrialEngines.commit)
    for ((part, id) in listOf(Part.EARS to choice.ears, Part.VOICE to choice.voice,
        Part.CONVERSATION to choice.conversation, Part.BRAIN to choice.brain)) {
        result.put(part.name.lowercase(), id ?: JSONObject.NULL)
        if (id != null) engines.put(TrialEngines.info(part, id).json())
    }
    result.put("engines", engines)
}).toString()
