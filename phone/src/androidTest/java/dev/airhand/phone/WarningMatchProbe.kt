package dev.airhand.phone

import android.os.Bundle
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Lab only. Feeds the voice model's warnings for invented contact names, recorded before and
 *  copied to files/warning-match (clips.json and the sound files), through the real on-device recogniser, with and
 *  without biasing, and the same phrases in the phone's own voice. Writes what was heard to files/warning-match. */
internal class WarningMatchProbe(private val host: PhoneProbe, private val report: Bundle, private val only: String?) {
    private val rate = 24_000

    private class Run(val words: MutableList<HeardWord> = mutableListOf(), val lines: MutableList<String> = mutableListOf(),
                      var failure: String? = null, val at: MutableList<Long> = mutableListOf())

    /** One recogniser session over [pcm]; [realTime] paces 100 ms chunks like a model streaming its reply. */
    private fun listen(pcm: ShortArray, bias: List<String>, realTime: Boolean, earlyFor: String? = null,
                       captions: List<Pair<Long, String>> = emptyList()): Pair<Run, Long> {
        val run = Run()
        val begin = SystemClock.elapsedRealtime()
        // With [earlyFor], the app's own early close for that warning decides what the recogniser is fed.
        val session = earlyFor?.let { PhraseSession(PhraseMatch.phrase(it), 0L, rate, SystemClock::elapsedRealtime) }
        val events = object : PhraseEvents {
            override fun words(words: List<HeardWord>) {
                synchronized(run) { run.words += words; run.at += SystemClock.elapsedRealtime() - begin }
                session?.words(words)
            }
            override fun failed(cause: String) = synchronized(run) { if (run.failure == null) run.failure = cause }
            override fun partial(text: String) { session?.partial(text) }
        }
        val listener = AndroidPhraseListener(host.targetContext, events, bias) { synchronized(run) {
            run.lines += (SystemClock.elapsedRealtime() - begin).toString() + " " + it } }
        session?.listener = listener
        var fedEnd = 0L
        var index = 0L
        fun feed(samples: ShortArray) {
            if (session == null) return listener.audio(samples)
            session.output(samples, index)
            index += samples.size
        }
        try {
            feed(ShortArray(rate * 3 / 10))
            var i = 0
            var said = 0
            while (i < pcm.size) {
                // The provider's transcript as it arrived, against the clip's packets.
                while (said < captions.size && captions[said].first <= i * 1000L / rate) session?.caption(captions[said++].second)
                feed(pcm.copyOfRange(i, minOf(pcm.size, i + rate / 10)))
                i += rate / 10
                if (realTime) Thread.sleep(100)
            }
            feed(ShortArray(rate * 3 / 2))
            fedEnd = SystemClock.elapsedRealtime() - begin
            val deadline = SystemClock.elapsedRealtime() + (if (realTime) 2_500 else 4_000)
            while (SystemClock.elapsedRealtime() < deadline && synchronized(run) { run.failure == null }) Thread.sleep(20)
        } finally { listener.close() }
        Thread.sleep(400)
        session?.let { synchronized(run) { run.lines += "cut_ms=" + it.cutStream * 1000 / rate; run.lines += it.state() } }
        return run to fedEnd
    }

    private fun json(run: Run, fedEnd: Long) = synchronized(run) {
        JSONObject().put("failure", run.failure ?: JSONObject.NULL).put("fed_end_ms", fedEnd)
            .put("words", JSONArray(run.words.map { JSONArray().put(it.text).put(it.formatted).put(it.startMs) }))
            .put("segment_at_ms", JSONArray(run.at)).put("lines", JSONArray(run.lines))
    }

    /** Scores saved recogniser results with the shipped matcher ([PhraseMatch.verify]) and the provider's captions:
     *  verified per clip, and false accepts against every other name and against near-miss names. */
    private fun score(dir: File, results: JSONArray, clips: JSONArray, settings: MatchSettings, variant: String = "model_plain"): JSONObject {
        val byFile = (0 until clips.length()).associate { clips.getJSONObject(it).let { c -> c.getString("file") to c } }
        val rows = (0 until results.length()).map { results.getJSONObject(it) }
        val names = rows.map { it.getString("text") }
        val counts = linkedMapOf<String, Int>()
        fun count(key: String, n: Int = 1) { counts[key] = (counts[key] ?: 0) + n }
        val out = JSONArray()
        for ((i, row) in rows.withIndex()) {
            val clip = byFile[row.getString("file")] ?: continue
            if (!clip.optBoolean("voice", true)) { count("no_voice"); continue }
            val words = row.getJSONObject(variant).getJSONArray("words")
            val heard = (0 until words.length()).map { words.getJSONArray(it).let { w -> HeardWord(w.getString(0), w.getLong(2), w.getString(1)) } }
            val tr = clip.getJSONArray("transcript")
            val caption = (0 until tr.length()).joinToString("") { tr.getJSONArray(it).getString(1) }
            fun verdict(text: String, cap: String): PhraseMatch.Verdict? {
                val phrase = PhraseMatch.phrase(text)
                val wanted = WantedWarning.of(phrase)
                val named = SoundMatch.captionNames(wanted, SoundMatch.tokens(cap, folded = false))
                return PhraseMatch.verify(wanted, heard, named, settings)
            }
            count("n")
            val t0 = System.nanoTime()
            PhraseMatch.verify(WantedWarning.of(PhraseMatch.phrase(names[i])), heard, true, settings)
            count("verify_us", ((System.nanoTime() - t0) / 1000).toInt())
            val own = PhraseMatch.verify(WantedWarning.of(PhraseMatch.phrase(names[i])), heard, false, settings)
            val v = verdict(names[i], caption)
            count("verified_" + (v?.code ?: "none"))
            if (own != null) count("own_only")
            if (PhraseMatch.find(PhraseMatch.tokens(PhraseMatch.phrase(names[i])), heard) != null) count("word_for_word")
            val kind = names[i].substringBefore(' ')
            for ((j, other) in names.withIndex()) {
                if (j == i || other.substringBefore(' ') != kind || WantedWarning.of(PhraseMatch.phrase(other)).recipient ==
                    WantedWarning.of(PhraseMatch.phrase(names[i])).recipient) continue
                count("other_pairs")
                if (verdict(other, caption) != null) count("other_accepted")
                // The transcript names the other contact while the audio named this one: does the sound check catch it?
                if (verdict(other, PhraseMatch.phrase(other)) != null) count("divergence_missed")
            }
            for (near in nearMiss(names[i])) {
                count("near_pairs")
                if (verdict(near, caption) != null) count("near_accepted")
                if (PhraseMatch.verify(WantedWarning.of(PhraseMatch.phrase(near)), heard, false, settings) != null) count("near_accepted_own")
            }
            out.put(JSONObject().put("text", names[i]).put("verdict", v?.code ?: JSONObject.NULL).put("own", own?.code ?: JSONObject.NULL))
        }
        return JSONObject().put("counts", JSONObject(counts as Map<*, *>)).put("rows", out)
    }

    /** Another contact a careless model could name instead: one consonant changed, another surname, another first name. */
    private fun nearMiss(text: String): List<String> {
        val lead = SpokenFinal.LEADS.firstOrNull { text.startsWith(it) } ?: return emptyList()
        val rest = text.substring(lead.length)
        val name = if (lead == SpokenFinal.SENDING_TO) rest.substringBefore(". ") else rest.trimEnd('.')
        val tail = rest.substring(name.length)
        val toks = name.split(' ')
        val out = mutableListOf<String>()
        val consonants = "bdgklmnprstv"
        val first = toks[0].toCharArray()
        for (idx in first.indices) {
            val lo = SoundMatch.fold(first[idx].toString()).firstOrNull() ?: continue
            if (lo !in consonants) continue
            val swap = (consonants.drop(consonants.indexOf(lo) + 3) + consonants).first { c ->
                listOf("bp", "dt", "gk", "sz", "fv", "mn", "jzs", "lr").none { lo in it && c in it } && c != lo }
            first[idx] = if (first[idx].isUpperCase()) swap.uppercaseChar() else swap
            out += lead + (listOf(String(first)) + toks.drop(1)).joinToString(" ") + tail
            break
        }
        if (toks.size > 1) {
            out += lead + (toks.dropLast(1) + "Lan").joinToString(" ") + tail
            out += lead + (listOf("Minh") + toks.drop(1)).joinToString(" ") + tail
        }
        return out
    }

    fun run() {
        val ctx = host.targetContext
        val dir = File(ctx.filesDir, "warning-match")
        if (only?.startsWith("score") == true) {
            // "score", "score:0.5:0.8", "score_cut" (results of the model_cut variant, in results-cut.json).
            val cut = only.startsWith("score_cut")
            val witness = only.substringAfter(if (cut) "score_cut" else "score", "").removePrefix(":").split(":").filter { it.isNotEmpty() }.map { it.toDouble() }
            val settings = if (witness.size == 2) MatchSettings(witnessSpanLimit = witness[0], witnessWordLimit = witness[1]) else MatchSettings()
            val scored = score(dir, JSONArray(File(dir, if (cut) "results-cut.json" else "results.json").readText()),
                JSONArray(File(dir, "clips.json").readText()), settings, if (cut) "model_cut" else "model_plain")
            File(dir, if (cut) "score-cut.json" else "score.json").writeText(scored.toString())
            report.putString("warning_match_score", scored.getJSONObject("counts").toString())
            return
        }
        val clips = JSONArray(File(dir, "clips.json").readText())
        val variants = (only?.substringBefore("@") ?: "model_plain,model_bias,tts_plain,tts_bias").split(",").toSet()
        val out = JSONArray()
        val from = only?.substringAfter("@", "")?.toIntOrNull() ?: 0
        for (k in from until clips.length()) {
            val clip = clips.getJSONObject(k)
            val text = clip.getString("text")
            val phrase = PhraseMatch.phrase(text)
            val bias = listOf(phrase)
            val row = JSONObject().put("file", clip.getString("file")).put("text", text)
            val bytes = File(dir, clip.getString("file")).readBytes()
            val model = ShortArray(bytes.size / 2).also { ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(it) }
            if ("model_plain" in variants) listen(model, emptyList(), true).let { row.put("model_plain", json(it.first, it.second)) }
            if ("model_cut" in variants) {
                val tr = clip.getJSONArray("transcript")
                val first = clip.getJSONArray("packets").getJSONArray(0).getLong(0)
                val captions = (0 until tr.length()).map { tr.getJSONArray(it) }.map { (it.getLong(0) - first) to it.getString(1) }
                listen(model, emptyList(), true, earlyFor = text, captions = captions).let { row.put("model_cut", json(it.first, it.second)) }
            }
            if ("model_bias" in variants) listen(model, bias, true).let { row.put("model_bias", json(it.first, it.second)) }
            if (variants.any { it.startsWith("tts") }) {
                val t0 = SystemClock.elapsedRealtime()
                val tts = WarningCapability.synthesize(ctx, phrase + ".")
                row.put("tts_synth_ms", SystemClock.elapsedRealtime() - t0).put("tts_audio_ms", (tts?.size ?: 0) * 1000L / rate)
                if (tts != null) {
                    if ("tts_plain" in variants) listen(tts, emptyList(), false).let { row.put("tts_plain", json(it.first, it.second)) }
                    if ("tts_bias" in variants) listen(tts, bias, false).let { row.put("tts_bias", json(it.first, it.second)) }
                }
            }
            out.put(row)
            File(dir, if (variants == setOf("model_cut")) "results-cut.json" else "results.json").writeText(out.toString())
        }
        report.putString("warning_match", "clips=" + out.length())
    }
}
