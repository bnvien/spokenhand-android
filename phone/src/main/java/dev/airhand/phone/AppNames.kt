package dev.airhand.phone

/** Finds an installed app by the name a person says, including close matches. */
internal object AppNames {
    private fun words(s: String) = s.lowercase().replace("&", " and ").replace(Regex("[^\\p{L}\\p{N} ]"), " ")
        .split(' ').filter { it.isNotBlank() && it != "app" && it != "the" && it != "google" }

    private fun key(s: String) = words(s).joinToString(" ")

    /** A name without its spaces: "spoken hand" and "SpokenHand", "you tube" and "YouTube" are the same name. */
    fun joined(s: String) = Route.words(s).replace(" ", "")

    /** This app among [installed], when [said] is its name, a former one or the assistant's. An app that is really called that comes first. */
    fun own(said: String, installed: List<String>): String? =
        OwnName.LABEL.takeIf { OwnName.means(said) && it in installed && installed.none { app -> Route.words(app) == Route.words(said) ||
            app != it && OwnName.onlyGiven(said) && (key(app) == key(said) || joined(app) == joined(said)) } }

    /** Something on the page has the name that was said, such as an album: then the name need not mean this app. On the home
     * screen it is the icon. */
    fun onPage(said: String, view: ScreenView) = !view.app.contains("launcher", true) &&
        view.items.any { it.tappable && !it.secret && joined(it.text.substringBefore(" · ")) == joined(said) ||
            // A page that speaks of chats, as a messenger does, may be the one that is meant.
            OwnName.chat(said) && !it.secret && Route.words(it.text).split(' ').any { word -> word == "chat" || word == "chats" } }

    private fun distance(a: String, b: String): Int {
        val row = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            var diagonal = row[0]
            row[0] = i
            for (j in 1..b.length) {
                val above = row[j]
                row[j] = minOf(row[j] + 1, row[j - 1] + 1, diagonal + if (a[i - 1] == b[j - 1]) 0 else 1)
                diagonal = above
            }
        }
        return row[b.length]
    }

    /** The exact entry point for a name, normally a launcher icon. */
    data class Entry(val label: String, val packageName: String, val activity: String, val info: Boolean = false)

    /**
     * The names a person can say, each opening one exact activity. Two icons with the same label
     * are listed with a detail that tells them apart: the app's own name, else the activity's short name.
     */
    fun names(entries: List<Entry>, appLabel: (String) -> String): Map<String, Entry> {
        val out = LinkedHashMap<String, Entry>()
        val groups = entries.distinct().groupBy { Route.words(it.label) }
        val reserved = groups.keys
        for ((_, same) in groups) {
            val label = same.first().label.trim()
            if (same.size == 1) { out[label] = same.single(); continue }
            fun detail(e: Entry): String {
                val manufacturer = when (e.packageName) {
                    "com.sec.android.app.clockpackage", "com.samsung.android.messaging" -> "Samsung"
                    "com.google.android.deskclock", "com.google.android.apps.messaging" -> "Google"
                    else -> null
                }
                if (manufacturer != null) return manufacturer
                val app = appLabel(e.packageName)
                return if (app != label && same.count { appLabel(it.packageName) == app } == 1) app
                    else e.activity.substringAfterLast('.')
            }
            val details = same.associateWith(::detail)
            for ((entry, detail) in details) {
                // Two packages can both use MainActivity, and even the app labels may be identical.
                val unique = details.values.count { it.equals(detail, ignoreCase = true) } == 1
                val suffix = if (unique && detail.isNotBlank()) detail else entry.packageName
                var name = "$label ($suffix)"
                var index = 1
                while (Route.words(name) in reserved || name in out) name = "$label ($suffix ${++index})"
                out[name] = entry
            }
        }
        return out
    }

    data class Choice(val options: List<String>, val selected: String?) {
        val question get() = "Which app do you mean, ${options.joinToString(" or ")}?"
    }

    /** Only an explicit distinction in the owner's words selects a duplicate launcher.
     * The name supplied by the planner identifies the set, never the owner's choice.
     * The owner's choice is kept for the rest of the session in [kept] and used for a later fresh request,
     * never for a correction, which must not fall back to an earlier choice. */
    fun choice(name: String, installed: List<String>, owner: List<String>, kept: SessionActions? = null): Choice? {
        fun base(s: String) = Route.words(s.substringBeforeLast(" ("))
        fun detail(s: String) = Route.words(s.substringAfterLast(" ("))
        val asked = Route.words(name).removePrefix("the ").removePrefix("my ").removeSuffix(" app")
        val variants = installed.filter { it.endsWith(')') && " (" in it }
        val root = variants.firstOrNull {
            asked == base(it) || asked == Route.words(it) || asked == "${detail(it)} ${base(it)}"
        }?.let(::base) ?: return null
        val options = variants.filter { base(it) == root }
        if (options.size < 2) return null
        // An unresolved correction must not fall back to a previous choice.
        val line = Route.words(owner.lastOrNull().orEmpty()).removeSuffix(" please")
        val said = options.singleOrNull { option ->
            val detail = detail(option)
            // Do not extract a launcher choice from an arbitrary sentence or a dictated message.
            val direct = Reflexes.requestedApp(line) ?: line.removePrefix("the ").removeSuffix(" one")
            direct == detail || direct == "$root $detail" || direct == "$detail $root"
        }
        if (said != null) kept?.keepApp(root, said)
        // The kept choice is never used when the owner's words name another option, such as "in Google Clock".
        val words = " $line "
        val named = options.filter { " ${detail(it)} " in words }
        val selected = said ?: kept?.keptApp(root)?.takeIf { owner.size == 1 && it in options && named.all { n -> n == it } }
        return Choice(options, selected)
    }

    /** True when the step names the whole set, such as Clock, rather than one of its apps. */
    private fun bare(name: String, choice: Choice) = choice.options.none { it.equals(name, true) }

    /** A step in an app with duplicate launchers goes to the one the owner chose: a page opens in it, a bare name
     * or an indistinguishable launcher icon opens it by its full name. A short name such as "Folio" for "Folio Notes"
     * must identify a single app. Leave the step unchanged otherwise. */
    fun chosen(act: Act, installed: List<String>, owner: List<String>, kept: SessionActions? = null, view: ScreenView? = null): Act {
        if (act is Act.OpenSettings && act.app == null && act.page.app != "Settings") {
            val selected = choice(act.page.app, installed, owner, kept)?.selected ?: return act
            return act.copy(app = selected)
        }
        if (act is Act.OpenApp) {
            own(act.name, installed)?.let { return Act.OpenApp(it) }
            val found = choice(act.name, installed, owner, kept)
                ?: return if (installed.any { it.equals(act.name, true) }) act else match(act.name, installed, strict = true)?.let { Act.OpenApp(it) } ?: act
            return if (found.selected != null && bare(act.name, found)) Act.OpenApp(found.selected) else act
        }
        if (act is Act.Tap && view != null && view.app.contains("launcher", true)) {
            val icon = view.items.singleOrNull { it.ref == act.ref } ?: return act
            return choice(icon.text, installed, owner, kept)?.selected?.let { Act.OpenApp(it) } ?: act
        }
        return act
    }

    /**
     * A window-state event can still name the previous activity after switching icons in one package.
     * Prefer the focused window's exact launcher title from the same read as its controls.
     */
    fun shown(names: Map<String, Entry>, packageName: String, activity: String?, title: String? = null): String? {
        titled(names, packageName, title)?.let { return it }
        if (activity == null) return null
        return names.entries.firstOrNull { it.value.packageName == packageName && it.value.activity == activity }?.key
    }

    /**
     * A window can only identify one of its own package's launcher icons. Ignore arbitrary or ambiguous titles.
     */
    fun titled(names: Map<String, Entry>, packageName: String, title: String?): String? {
        val wanted = title?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return names.entries.filter { it.value.packageName == packageName && (it.key == wanted || it.value.label.trim() == wanted) }
            .singleOrNull()?.key
    }

    /** Match a complete namespace and launcher label, e.g. "Google Maps" for Maps.
     * Never drop arbitrary leading words, infer the app from a substring or select a duplicate. */
    fun qualified(name: String, launchers: Map<String, Entry>): String? {
        val words = Route.words(name).removePrefix("my ")
        if (' ' !in words || launchers.keys.any { Route.words(it) == words }) return null
        return launchers.entries.singleOrNull { (_, entry) ->
            val parts = entry.packageName.split('.')
            parts.size >= 3 && parts.first() in setOf("com", "net", "org", "io") &&
                parts[1].length >= 2 && words == Route.words(parts[1] + " " + entry.label)
        }?.key
    }

    /** The one best installed name, or null when none is close or two are equally close. [strict]: when no planner has chosen the
     * name, so more words than the app has, or more than one wrong letter in five or more, are no match. */
    fun match(said: String, installed: List<String>, strict: Boolean = false): String? {
        choice(said, installed, listOf(said))?.let { return it.selected }
        val wanted = key(said)
        if (wanted.isEmpty()) return null
        fun unique(found: List<String>) = found.distinct().singleOrNull()
        installed.filter { it.equals(said.trim(), ignoreCase = true) }.let { if (it.isNotEmpty()) return unique(it) }
        installed.filter { key(it) == wanted }.let { if (it.isNotEmpty()) return unique(it) }
        own(said, installed)?.let { return it }
        installed.filter { joined(it) == joined(said) }.let { if (it.isNotEmpty()) return unique(it) }
        // "Clock" matches "Clock", "Chrome" matches "Chrome Beta" only when nothing else does.
        installed.filter { key(it).split(' ').containsAll(wanted.split(' ')) }.let { if (it.isNotEmpty()) return unique(it) }
        if (strict) return unique(installed.filter { app -> key(app).let { minOf(it.length, wanted.length) >= 5 && distance(it, wanted) <= 1 } })
        installed.filter { wanted.split(' ').containsAll(key(it).split(' ')) && key(it).isNotEmpty() }
            .let { if (it.isNotEmpty()) return unique(it) }
        val scored = installed.map { it to distance(key(it), wanted) }
            .filter { (name, d) -> d <= maxOf(1, minOf(key(name).length, wanted.length) / 4) }
        val best = scored.minOfOrNull { it.second } ?: return null
        return unique(scored.filter { it.second == best }.map { it.first })
    }
}
