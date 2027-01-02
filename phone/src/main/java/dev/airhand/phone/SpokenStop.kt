package dev.airhand.phone

import java.text.Normalizer

/** What counts as a spoken stop: the bare word ([LiveVoiceTurns.brake]). The voice model reads every longer sentence. */
internal object SpokenStop {
    private val STOPS = setOf("stop", "cancel")
    private val NEGATORS = setOf("not", "never", "dont", "cannot", "cant", "wont", "wouldnt", "shouldnt", "didnt", "doesnt", "without")

    private val apostrophes = Regex("['\u2019`]")
    private val separators = Regex("""[^\p{L}\p{N}]+""")
    private fun words(text: String) = Normalizer.normalize(Languages.now.plain(text), Normalizer.Form.NFKC).lowercase()
        .replace(apostrophes, "").split(separators).filter { it.isNotEmpty() }

    /** The bare word, also with the assistant's name before or behind it. A name such as "Never" is no name in "Never stop". */
    fun alone(heard: String) = bare(heard) || named(heard).any(::bare)
    private fun bare(heard: String) = Route.words(Languages.now.plain(heard)) in STOPS
    private fun named(heard: String) = if (words(OwnName.given).lastOrNull() in NEGATORS) emptyList() else OwnName.bare(heard).map { it.rest }

    /** Nothing follows the stop: the sentence asks for no more than that. */
    fun last(heard: String) = words(heard).lastOrNull() in STOPS || named(heard).any { words(it).lastOrNull() in STOPS }
}
