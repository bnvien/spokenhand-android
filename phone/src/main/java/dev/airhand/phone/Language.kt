package dev.airhand.phone

import java.text.Normalizer
import java.util.Locale

/**
 * A language the assistant can be used in: one file in resources/languages, called after its code. Everything the app needs to know of
 * a language stands there, so a new one is a new file and no new code. docs/languages.md says what each line is for.
 *
 * English is the language of the app's own patterns ([Goodbye], [SpokenStop], [Reflexes]). Another one is put into their words by
 * [plain], for comparing only. What was said is never passed on that way.
 */
internal class Language(val code: String, file: Map<String, Any?>) {
    private val texts = file
    private fun text(key: String) = (texts.getValue(key) as String).also { require(it.isNotBlank()) { "$code $key" } }
    /** One word or phrase each. Behind a "|" stand other spellings of the same. */
    private fun list(key: String) = (texts.getValue(key) as List<*>).map { it as String }

    /** In itself, as the list in Setup shows it, and in English, as the models read it. */
    val name = text("name")
    val english = text("english")
    /** For Android's recognition. */
    val speech = text("speech")
    /** The voice's fixed last words. Hearing them from it ends the call. */
    val signOff = text("sign_off")
    /** Whether the phone can say a final action first and hear a stop. If not, it asks the owner first ([HeldStep]). */
    val announces = texts.getValue("announcements") as Boolean

    val isEnglish = code == ENGLISH
    private fun shown(key: String) = list(key).map { it.substringBefore('|') }
    val stop = shown("stop")
    val goodbye = shown("goodbye")

    /** [signOff] as [Route.words] gives it, and where it ends a longer reply. */
    val signOffWords = Route.words(signOff)
    val signOffBehind by lazy {
        Regex("""[.!?…。！？।؟]["'”’»)\]]*\s+(""" + signOffWords.split(' ').joinToString("""[\s,]+""", transform = Regex::escape) + """)[\s.!。！]*$""", RegexOption.IGNORE_CASE)
    }

    private val words: Map<String, String> = if (isEnglish) emptyMap() else
        listOf("goodbye_with" to "", "stop_not" to "not", "stop" to "stop", "goodbye" to "bye").flatMap { (key, word) ->
            list(key).flatMap { it.split('|') }.map { key(it) to word } }.toMap()
    private fun key(words: String) = Normalizer.normalize(words, Normalizer.Form.NFKC).lowercase(Locale.ROOT)
    private val pattern by lazy {
        Regex("""(?<![\p{L}\p{M}\p{N}])(?:""" + words.keys.sortedByDescending { it.length }.joinToString("|", transform = Regex::escape) + """)(?![\p{L}\p{M}\p{N}])""")
    }

    /** [said] with this language's words for stop and goodbye as the English ones, and without what may stand beside a goodbye. */
    fun plain(said: String): String = if (isEnglish) said else
        pattern.replace(key(said).replace('。', '.')) { words.getValue(it.value) }.trimStart { !it.isLetterOrDigit() && it !in QUOTES }

    val passwordManagers = list("password_managers")
    private val secrets = list("secrets").flatMap { it.split('|') }.map(::key)
    /** Whether [said] names a secret in this language's words, also within a longer one. [MemoryConversation] knows the English ones itself. */
    fun namesSecret(said: String) = !isEnglish && namesField(said)
    fun namesField(name: String) = key(name).let { words -> secrets.any { it in words } }

    /** An instruction that is written for English, for this language. */
    fun told(text: String): String = if (isEnglish) text else text.replace("English", english).replace("'Bye for now.'", "'$signOff'")

    /** The planner's extra rules for this language. */
    private val rules = listOfNotNull(LANGUAGE.takeUnless { isEnglish }, LAST_TAP.takeUnless { announces })
    /** Behind the planner's rules, or nothing. */
    val line: String by lazy { rules.joinToString("") { "\n" + Instructions.text(it).replace("{language}", english) } }
    /** Whether [one] is in use, and how it reads then: for the page in Setup. */
    fun uses(one: Instruction) = one.name in rules || one.name != LANGUAGE && one.name != LAST_TAP
    fun read(one: Instruction) = if (Instruction.Reader.VOICE in one.readers) told(one.text) else one.text.replace("{language}", english)

    override fun toString() = code

    companion object {
        const val ENGLISH = "en"
        private const val LANGUAGE = "planner-language"
        private const val LAST_TAP = "planner-last-tap"
        /** They make a goodbye something that is only quoted. */
        private const val QUOTES = "\"'“”‘’«»`„"
    }
}

internal object Languages {
    private fun read(code: String) = Language(code, checkNotNull(EngineJson.read(
        checkNotNull(javaClass.getResourceAsStream("/languages/$code.json")) { code }.bufferedReader().use { it.readText() })))

    /** The build lists the files. English first, then by their own names. */
    val all: List<Language> by lazy { BuildConfig.LANGUAGES.split(' ').map(::read).sortedWith(compareBy({ !it.isEnglish }, { it.name })) }

    val english by lazy { read(Language.ENGLISH) }
    @Volatile private var chosen: Language? = null
    /** The one in use. Chosen in Setup, never during a call. */
    var now: Language
        get() = chosen ?: english
        set(value) { chosen = value }

    /** A language that is no longer there is English. */
    fun stored(code: String?) = if (code == null || code == Language.ENGLISH) english else all.find { it.code == code } ?: english
}
