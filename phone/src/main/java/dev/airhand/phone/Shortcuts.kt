package dev.airhand.phone

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

/**
 * Keep the shortcuts that act without the planner, list them in Settings, let the owner turn
 * each one off and add their own phrases for actions the phone already knows. A shortcut turned off sends that kind
 * of request to the planner. Settings › Shortcuts is the only writer; nothing here comes from a model.
 */
internal object Shortcuts {
    enum class Kind(val title: String, val words: String, val does: String) {
        SCROLL("Scroll and swipe", "“scroll up/down/left/right”, “swipe …”, “next”, “more”, with “again” or “more”",
            "One page drag. Swipe moves the finger the way you say; scroll shows what is further that way."),
        BACK_HOME("Back and Home", "“go back”, “take me back”, “go home”, “go to the home screen”",
            "Presses Back or Home."),
        OPEN_APP("Open an app", "“open/launch/start/go to/switch to <app>”", "Opens the app by its name."),
        MEDIA("Play and pause", "“pause/play/stop/resume the video/music/song”", "Uses a visible playback control in the current app."),
        TABS_PHOTOS("Next tab or photo", "“next/previous tab”, “next/previous photo”", "Taps the next or previous one."),
        TAP_NAME("Tap by name", "“tap/press/show/select <name>” after “okay” or “great”",
            "Taps a tab with that name, or a button such as Menu, Search or More options. The planner taps everything else.")
    }

    /** What an owner shortcut does: one of the phone's own actions. The words are what the built-in matchers read. */
    enum class Action(val title: String, val words: String) {
        BACK("Go back", "go back"),
        HOME("Go home", "go to the home screen"),
        SCROLL_DOWN("Scroll down", "scroll down"),
        SCROLL_UP("Scroll up", "scroll up"),
        PAUSE("Pause what is playing", "pause the video"),
        PLAY("Play what is paused", "play the video"),
        OPEN_APP("Open an app", "open ")
    }

    data class Custom(val phrase: String, val action: Action, val app: String = "") {
        val words get() = if (action == Action.OPEN_APP) action.words + app else action.words
        val description get() = if (action == Action.OPEN_APP) "Open $app" else action.title
    }

    @Volatile var off: Set<Kind> = emptySet()
        private set
    @Volatile var custom: List<Custom> = emptyList()
        private set
    private var store: SharedPreferences? = null

    fun load(preferences: SharedPreferences) {
        store = preferences
        off = preferences.getStringSet(OFF, emptySet()).orEmpty().mapNotNull { name -> Kind.entries.find { it.name == name } }.toSet()
        custom = runCatching {
            val list = JSONArray(preferences.getString(CUSTOM, "[]"))
            (0 until list.length()).mapNotNull { i ->
                val item = list.getJSONObject(i)
                val action = Action.entries.find { it.name == item.optString("action") } ?: return@mapNotNull null
                Custom(item.optString("phrase"), action, item.optString("app")).takeIf { it.phrase.isNotBlank() }
            }
        }.getOrDefault(emptyList())
    }

    /** Whether the fixed words of [kind] run by themselves. They are English: in another language the decision model recognizes the same wishes,
     * and a switch in Setup holds for those too ([off]). The owner's own phrases work in every language. */
    fun on(kind: Kind) = kind !in off && Languages.now.isEnglish

    fun set(kind: Kind, enabled: Boolean) {
        off = if (enabled) off - kind else off + kind
        store?.edit()?.putStringSet(OFF, off.map { it.name }.toSet())?.apply()
    }

    /** Null when added; otherwise why not. */
    fun add(phrase: String, action: Action, app: String = ""): String? {
        refusal(phrase, action, app)?.let { return it }
        save(custom + Custom(phrase.trim(), action, app.trim()))
        return null
    }

    fun has(phrase: String) = key(phrase).let { key -> custom.any { key(it.phrase) == key } }

    /** Why the owner cannot have this shortcut, or null. */
    fun refusal(phrase: String, action: Action, app: String): String? {
        val key = key(phrase)
        if (key.isEmpty()) return "Type the words you’ll say."
        if (key in BRAKE || SpokenStop.alone(phrase)) return "“$key” always stops $APP_NAME."
        if (action == Action.OPEN_APP && app.isBlank()) return "Type the app’s name."
        if (has(phrase)) return "You already have a shortcut for “${phrase.trim()}”."
        return null
    }

    /** What an import brings, past the same checks. Returns what was added. */
    fun bring(items: List<Custom>): List<Custom> {
        val before = custom
        val all = items.fold(before) { list, it -> if (refusal(it.phrase, it.action, it.app) != null || list.drop(before.size).any { other -> key(other.phrase) == key(it.phrase) }) list else list + it.copy(phrase = it.phrase.trim(), app = it.app.trim()) }
        if (all.size > before.size) save(all)
        return all.drop(before.size)
    }

    fun remove(item: Custom) = remove(listOf(item))
    fun remove(items: List<Custom>) = save(custom - items.toSet())

    private fun save(list: List<Custom>) {
        custom = list
        store?.edit()?.putString(CUSTOM, JSONArray(list.map {
            JSONObject().put("phrase", it.phrase).put("action", it.action.name).put("app", it.app)
        }).toString())?.apply()
    }

    /**
     * The words a built-in matcher should read, and whether they came from an owner shortcut. An owner shortcut
     * works even when its kind of built-in shortcut is turned off.
     */
    fun expand(words: String): Pair<String, Boolean> {
        if (custom.isEmpty()) return words to false
        val keys = (listOf(words) + OwnName.bare(words).map { it.rest }).map(::key)
        return keys.firstNotNullOfOrNull { key -> custom.firstOrNull { key(it.phrase) == key } }?.let { it.words to true } ?: (words to false)
    }

    // Live sometimes inserts a space before the period in "Nice work . Now ...".
    // Only peel complete acknowledgements at the start of settled speech. Leave the command,
    // including its punctuation, intact for its own matcher. Never use this on a partial caption.
    private val intro = Regex(
        """^(?:(?:good job|great job|nice work|well done|great|thanks|thank you|alright|all right|okay|ok)""" +
            """(?: *[,.!] *| +)){1,3}(?:(?:uh+m*|um+|now)(?: *[,.!] *| +)){0,2}""",
        RegexOption.IGNORE_CASE)

    fun afterIntro(said: String): String {
        if (said.length !in 1..90 || hasCustomPrefix(said)) return said
        val text = said.trimStart(' ')
        val prefix = intro.find(text) ?: return said
        val rest = text.drop(prefix.value.length)
        // A partial custom command must not turn into a different built-in action.
        if (rest.isBlank() || hasCustomPrefix(rest) && !expand(rest).second) return said
        return rest
    }

    /** A custom phrase may already have fired on an earlier fragment of the same Live caption. */
    fun hasCustomPrefix(words: String): Boolean {
        if (custom.isEmpty()) return false
        return (listOf(words) + OwnName.bare(words).map { it.rest }).any { said ->
            val raw = Route.words(said)
            val plain = raw.removePrefix("please ")
            custom.any {
                val phrase = key(it.phrase)
                raw.startsWith(phrase) || plain.startsWith(phrase)
            }
        }
    }

    private fun key(words: String) = Route.words(words).removePrefix("please ").removeSuffix(" please").trim()

    private val BRAKE = setOf("stop", "cancel")
    private const val OFF = "shortcuts_off"
    private const val CUSTOM = "shortcuts_custom"
}
