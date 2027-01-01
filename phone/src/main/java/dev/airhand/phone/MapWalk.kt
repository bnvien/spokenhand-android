package dev.airhand.phone

/** All that can be done to an app while it is mapped. There is no other way from the run to the screen: no typing, no long press, no touch at a place, and no key but the one of [key]. */
internal interface MapHands {
    fun look(): MapSight
    /** From its first page. Whatever stood on top of its pages is closed. */
    fun open(): Boolean
    /** The control itself, by Android's own click, never a place on the screen. False: it is no longer there. Never one of a web page. */
    fun press(node: RawNode): Boolean
    /** Gives a control of a web page the focus, and presses nothing. A web page can drop Android's click without a word, so there it is [focus] and [key]. */
    fun focus(node: RawNode): Boolean
    /** Android's OK key, if this very control has the focus and its window is the one in use. [sent] is called right before. False: nothing was pressed. */
    fun key(node: RawNode, sent: () -> Unit): Boolean
    /** Takes the focus away again that [focus] gave, if it is still there. */
    fun unfocus()
    fun scroll(list: RawNode, down: Boolean): Boolean
    fun back(): Boolean
    /** Only in this app. */
    fun address(address: String): Boolean
    /** The page with a ring around [node], small. Null: none may be taken. */
    fun picture(node: RawNode): ByteArray?
    /** Two of [picture] beside each other, small, and the part around [node] larger. Null: it cannot be done. */
    fun compared(before: ByteArray, after: ByteArray, node: RawNode): List<ByteArray>?
    /** What the app treats as a final action anywhere else. */
    fun final(sight: MapSight, node: RawNode): Boolean
}

/** What the owner sees and can do meanwhile. */
internal interface MapStage {
    /** Ends the run by an exception once the owner stopped it, a call began, the phone was locked or Share screen went off. */
    fun check()
    fun screens(count: Int)
    /** The ring and "Next: …", while the second look is asked. */
    fun next(name: String, node: RawNode)
    /** Lab only: nothing but the first address of the older map and what follows from it. */
    val brief: Boolean get() = false
    /** Lab only: how many times longer a run may take, on an emulator that is slower than any phone. */
    val slow: Int get() = 1
    /** Lab only: what was decided and why, in the words of the page. */
    fun trace(line: () -> String) = Unit
    /** From here on something lies in the owner's basket, also if they end the run now. */
    fun filled() = Unit
    /** A press changed something, or nobody could say what it did. Told at once, for the run can end in any moment. */
    fun changed(what: MapSurprise) = Unit
    fun unsure(name: String) = Unit
    /** It was nothing after all. */
    fun harmless(name: String) = Unit
    /** What a page offered before anybody was asked, for the log: [MapSight.State], and how many controls were left out for which reason. Fixed words and counts. */
    fun offered(page: Int, state: MapSight.State, counts: Map<String, Int>) = Unit
    /** What came of a press, for the log: fixed words, counts and times. [change]: null where another page opened. [did]: null where nobody was asked, or nobody answered. */
    fun followed(kind: String, change: MapChange?, asked: Boolean, did: MapMind.Did?, ms: Long) = Unit
    /** The model's own words for it: only for the sealed record of the run. */
    fun reason(name: String, said: MapMind.After) = Unit
    /** Lab only: what was pressed, for whoever checks a run. */
    fun pressed(name: String) = Unit
    /** Neither ring nor name any more. */
    fun clear()
    /** The owner touched the app and has not said go on. */
    val paused: Boolean
    fun now(): Long
    fun sleep(ms: Long)
}

/** What the phone sees of a page that is still there after a press: is the control another one now, and how much else is. [gone]: it no longer stands where it was. */
internal class MapChange(val name: Boolean, val selected: Boolean, val checked: Boolean, val gone: Boolean, /** Words that came or went elsewhere on the page. */ val words: Int, /** What it was called and what stands at its place now, if [name]. */ val was: String = "", val now: String = "") {
    val any get() = name || selected || checked || gone || words > 0
    override fun toString() = "MapChange"
}

/** The control that ended a run, because it changed something. [why]: a few words of the model for the owner, never kept and in no log. */
internal class MapSurprise(val name: String, val why: String) { override fun toString() = "MapSurprise" }

/** The questions to the model. Each is asked by itself, without a memory of another. Null: no answer, or no more may be asked. */
internal interface MapMind {
    enum class Does { OPENS, CHANGES, BASKET, REACHES, UNSURE }
    /** What a look behind a control would teach. It orders what may be opened and never opens anything. */
    enum class Worth { NONE, LITTLE, SOME, MUCH }
    class Sorted(val does: Does, val worth: Worth = Worth.SOME)
    /** What a press did to a page that is still there. Only [CHANGED] ends a run. */
    enum class Did(val harmless: Boolean) { NOTHING(true), MOVED(true), REFRESHED(true), MARKED(true), OPENED(true), SLOW(true), CHANGED(false), UNCLEAR(false) }
    class After(val did: Did, val why: String)
    fun sort(controls: List<MapControl>): Map<MapControl, Sorted>?
    /** Runs while the control is shown. True only if the press leaves nothing. */
    fun look(picture: ByteArray, name: String): java.util.concurrent.Future<Boolean>
    /** The same for the one control that fills the basket: true only if it can buy, order, pay or send nothing at once. */
    fun basket(picture: ByteArray, name: String): java.util.concurrent.Future<Boolean>
    /** The pictures of [MapHands.compared]: what did the press on [name] do? */
    fun after(pictures: List<ByteArray>, name: String, kind: String, change: MapChange): java.util.concurrent.Future<After?>
    /** The questions kept for [basket] and what belongs to it may be asked now. */
    fun last() = Unit
    /** No question gets an answer any more, so there is nothing left to do. */
    val ended get() = false
    fun addresses(pages: List<MapPage>): List<Pair<MapAddress.Kind, String>>
}

/** A control that may be pressed, if everybody agrees. [entry]: one of several alike that show what the app holds, such as a product or a conversation. */
internal class MapControl(val node: RawNode, val name: String, val kind: String, val entry: Boolean, val tab: Boolean, private val group: String, /** [MapDoors.Tab.free], as it stands now. */ val free: Boolean = false, /** The heading it stands below. */ val head: String = "") {
    val id get() = node.id
    /** The same control on another look at the page. Of an entry: any of its kind. */
    val key = if (entry) "entry " + group else listOf(kind, node.id, name).joinToString(" ")
    /** An entry that carries the heading of what it leads to. The rest of a card may be alike and says nothing by itself. */
    val headed get() = entry && key.endsWith(HEAD)
    override fun toString() = "MapControl($kind)"

    companion object {
        /** Entries of so many kinds are opened as examples on one page. */
        private const val KINDS = 2
        /** The first may be an advertisement or something nobody can tell. */
        private const val TRIES = 3
        private const val HEAD = "/heading"
        /** One of several to choose from, such as a colour. In a web page it does not always say that it can be ticked. */
        private fun choice(n: RawNode) = listOf(n.role, n.web).any { it.contains("radio", true) || it.contains("switch", true) || it.contains("checkbox", true) }
        private fun heads(n: RawNode) = ScreenReader.walk(n).any { it.heading || it.web == "heading" }

        /** Where the entries of a web page are links with headings, all else is only a part of a card, or a list with the cards and their headings in it. */
        fun telling(all: List<MapControl>) = if (all.any { it.headed && it.kind == "link" }) all.filter { !it.entry || it.headed && it.kind == "link" } else all

        /** [every]: not only some examples of the largest kinds of entries. What of a page could be pressed. Left out for good: what can be ticked or typed into, sliders, and what has no name. */
        fun of(sight: MapSight, labels: MapLabels, tabWords: Set<String>, every: Boolean = false, /** Hears for each control that is left out here why, in a fixed word. */ out: (String) -> Unit = {}): List<MapControl> {
            val root = sight.root ?: return emptyList()
            val tabs = MapDoors.tabs(sight, tabWords)
            val found = mutableListOf<MapControl>()
            var head = ""
            fun walk(n: RawNode, around: List<Int>?) {
                if (n.secret) return
                if (n.visible && n.heading) head = n.text.ifEmpty { n.desc }
                val tab = tabs.firstOrNull { it.node === n }
                val inside = ScreenReader.walk(n).drop(1).filter { it.visible }.toList()
                // A web page often makes a link, its heading and its words one after another pressable at the same place: that is one control.
                if (n.visible && n.bounds != around && n.enabled && n.clickable && !n.field && !n.settable && !n.checkable && !choice(n) && !n.mayHoldSecret && n.bounds.size == 4 && !n.scrollable &&
                    inside.none { (it.checkable || it.field || it.settable) && !it.clickable }) {
                    val name = MapLabels.name(n)
                    val all = ScreenReader.walk(n).filter { it.visible && (it === n || !it.clickable) && !it.silent }.flatMap { listOf(it.text, it.desc) }.map(AppOwnWords::plain).filter { it.isNotEmpty() }.distinct().joinToString(" · ")
                    // A row or a picture is the app's own only by the app's own text. A plain word on it may be anybody's name.
                    val own = if (n.role.contains("Button") || n.web == "button") labels.passes(name, n.web.isNotEmpty()) else labels.own(name)
                    // The app's own Back or Close leads nowhere new.
                    val closes = tab == null && (AgentGate.closes(ScreenItem(1, "button", name, tappable = true, id = n.id)) || "back" in Route.words(n.id.replace('_', ' ')).split(' '))
                    if (!MapLabels.readable(name)) out("unnamed") else if (closes) out("closes") else found += MapControl(n, all.take(ScreenReader.MAX_LABEL), when {
                        tab != null -> "tab"
                        n.web == "link" -> "link"
                        n.role.contains("Image") -> "icon"
                        n.role.contains("Button") || n.web == "button" -> "button"
                        else -> "entry"
                    }, entry = tab == null && !own, tab = tab != null,
                        group = listOf(n.role, n.web, n.id, n.bounds[0], n.bounds[2] - n.bounds[0]).joinToString("/") + if (heads(n)) HEAD else "", head = head)
                } else if (n.visible && n.clickable) out("unfit")
                n.children.forEach { walk(it, if (n.clickable) n.bounds else around) }
            }
            walk(root, null)
            // A button whose name may not stand in the map would lead to a page that nobody could find again.
            val named = found.filter { (!it.entry || it.kind == "entry" || it.kind == "link").also { fits -> if (!fits) out("not_own") } }
            // To find one again whatever else has come onto the page, such as another advertisement.
            if (every) return named
            val kinds = named.filter { it.entry }.groupBy { it.key }.values.filter { it.size > 1 || it.first().key.endsWith(HEAD) }
                // What carries a heading leads to the thing itself. Then the larger one.
                .sortedWith(compareBy<List<MapControl>>({ !it.first().key.endsWith(HEAD) }).thenByDescending { same -> same.sumOf { c -> (c.node.bounds[2] - c.node.bounds[0]).toLong() * (c.node.bounds[3] - c.node.bounds[1]) } }).take(KINDS).flatMap { it.distinctBy(MapControl::name).take(TRIES) }.toSet()
            return named.filter { (!it.entry || it in kinds).also { fits -> if (!fits) out("single") } }.distinctBy { if (it.entry) it.key + it.name else it.key }
        }
    }
}

/** A page that was seen. [ways]: how it was reached, each as the map says it. */
internal class MapPage(val number: Int, val example: Boolean) {
    val ways = LinkedHashSet<String>()
    val labels = LinkedHashMap<String, MapLabel>()
    /** Names on it that may not leave it, though the app was built with them: they may be somebody's. */
    val held = HashSet<String>()
    private val lists = HashMap<String, MapLists.Entries>()
    /** What [MapLabels.read] saw on one screen of it. A list can show only further down whose it is, and then takes back what stood here. */
    fun take(seen: Pair<List<MapLabel>, Map<String, MapLists.Entries>>) {
        fun foreign(all: Map<String, MapLists.Entries>) = all.filterValues { !it.own }.keys
        val now = foreign(seen.second)
        seen.second.forEach { (key, some) -> lists[key] = some + lists[key] }
        val (may, not) = seen.first.partition { !it.held && it.list !in now }
        held += not.map { it.text }
        for (label in may) if (labels[label.text].let { it == null || it.list != null && label.list == null }) labels[label.text] = label
        // A list that was somebody's on one screen is so on all.
        shut += now + foreign(lists)
        labels.values.filter { it.list in shut }.forEach { labels -= it.text; held += it.text }
        held -= labels.keys
    }
    private val shut = HashSet<String>()
    /** It was read down to its end, and nothing on it was still coming or could not be read. Only then is a name that is missing gone. */
    var whole = false
    var calm = true
    /** What was pressed to get here is somebody's, such as a note. */
    var opened = example
    /** Every name on it, as it stands there. Never leaves the phone: only for looking whether an older map still holds. */
    val raw = HashSet<String>()
    /** A control's name, and the page it leads to. */
    val leads = LinkedHashMap<String, MapPage>()
    /** The app's own names on its first screen, and all that stood there. */
    var top = emptySet<String>()
    var first = emptySet<String>()
    /** Entries on the screens below the first. In a shop those on the first are often all advertisements. */
    val below = LinkedHashMap<String, MapControl>()
    /** The page it was first opened from. */
    var opener: MapPage? = null
    var panel = false
    /** The first page of the app, or that of a tab. */
    var main = false
    /** Its fields and its bars, if it has a field that is no search: see [MapSight.frame]. */
    var fields = emptyList<String>()
    var frame = emptySet<String>()
    /** Of an example: the page whose entry it is. */
    var from: MapPage? = null
    var entry: MapControl? = null
    /** The tab that is selected on it. Pages of different tabs with little on them are never the same. */
    var tab = ""
    fun alike(names: Set<String>, tab: String, common: Set<String>): Boolean {
        val (now, was) = (names - common) to (raw - common)
        // An address opens below whatever tab was used last. With so much on it a page is known by that alone.
        if (tab != this.tab && minOf(now.size, was.size) < MUCH) return false
        if (now.isEmpty() || was.isEmpty()) return tab.isNotEmpty() && now.isEmpty() && was.isEmpty()
        val same = now.count { it in was }
        return same * 100 >= minOf(now.size, was.size) * 80 && (same >= 2 || now.size == 1 && tab.isNotEmpty())
    }
    override fun toString() = "MapPage($number)"
    private companion object { const val MUCH = 12 }
}

/** What a run found. [surprise]: a control did more than show something, and the run ended there. */
internal class MapFound(val pages: List<MapPage>, val tabs: List<String>, val tried: Set<String>, val end: String, val surprise: MapSurprise?, val pressed: Int, val skipped: Set<String>,
                        /** The example product was put into the basket, and is still there. */ val basket: Boolean = false,
                        /** Controls of which nobody could say what they did. */ val unsure: Set<String> = emptySet()) { override fun toString() = "MapFound(${pages.size})" }

/**
 * Goes through one app, slowly and in the owner's sight, and only to look. The phone steers. A control is pressed only if all of these
 * agree: the phone's own hard lines, a model that sorted the page's controls, a second question with the picture, and the owner, who can pause
 * or end the run. On the page of an entry, such as a product or a conversation, nothing is pressed at all. Where a press leaves its page standing and
 * something on it differs, a model compares two pictures. It can end the run, and never open anything: see [close].
 */
internal class MapWalk(private val app: String, private val texts: Set<String>, private val labels: MapLabels, private val tabWords: Set<String>, private val hosts: Set<String>,
                       private val hands: MapHands, private val stage: MapStage, private val mind: MapMind,
                       /** Entries call at a press in the phone's own Phone app. */
                       private val calls: Boolean, skipped: Set<String> = emptySet(), private val before: List<String> = emptyList(),
                       /** Apps in which Back is never pressed: SpokenHand itself and the home screen. */
                       private val apart: Set<String> = emptySet()) {
    private class Enough(val why: String, val surprise: MapSurprise? = null) : Exception()
    private val pages = mutableListOf<MapPage>()
    private val pressed = HashSet<String>()
    /** Not pressed any more in this run, whatever a model says: see [close]. */
    private val shut = HashSet<String>()
    private val skips = skipped.toMutableSet()
    private val tabs = LinkedHashSet<String>()
    private val tried = LinkedHashSet<String>()
    private val unsure = LinkedHashSet<String>()
    private var screens = 0
    private var presses = 0
    private var ours = ""
    private var began = 0L
    private var over = false
    private var filled = false
    /** What was pressed last. Null after an address. */
    private var last: MapControl? = null
    /** The app whose window that brought to the front, if it is somebody else's. */
    private var strange: String? = null
    /** The app stands at its start: nothing was pressed since it was opened anew. */
    private var begun = false
    /** The main page that was just seen: nothing was pressed, opened or closed since. */
    private var at: MapPage? = null

    fun run(): MapFound {
        began = stage.now()
        var end = try { all(); Enough("done") } catch (enough: Enough) { enough }
        // The very last thing, so that nothing else is pressed once something is in the basket. It has a little room of its own.
        if (end.surprise == null && !mind.ended) try { over = true; mind.last(); basket() } catch (enough: Enough) { if (enough.surprise != null) end = enough }
        stage.clear()
        return MapFound(pages, tabs.toList(), tried, end.why, end.surprise, presses, skips, filled, unsure)
    }

    private fun all() {
        if (!start()) throw Enough("not_open")
        val first = visit(false, null, main = true) ?: throw Enough("not_readable")
        if (stage.brief) { before.firstOrNull { MapAddress.fits(it, hosts) }?.let(::address); return }
        explore(first, 1)
        // What an older map found worth an address comes first.
        for (address in before.filter { MapAddress.fits(it, hosts) }) address(address)
        if (state(settle()) != MapSight.State.READY) start()
        for (tab in tabs.toList()) {
            val door = door(tab)
            if (door == null || door.selected) continue
            val from = pages.first()
            val one = control(door)
            // The page may still have moved.
            if (!approach(one) && (unwanted(one) || !approach(doors(settle()).firstOrNull { it.label == tab && !it.selected }?.let(::control) ?: continue))) continue
            visit(false, "“$tab” on", main = true)?.let { page -> if (page !== from) from.leads.putIfAbsent(tab, page) else page.ways.clear(); explore(page, 1) }
        }
        if (hosts.isNotEmpty()) for (address in MapAddress.chosen(mind.addresses(pages), hosts, before)) address(address)
    }

    private fun address(address: String) {
        limits()
        // A start that Android refuses says nothing of the page.
        if (!goTo(address)) return
        tried += address
        visit(false, address)?.let { explore(it, 1) }
        if (state(settle()) != MapSight.State.READY) start()
    }

    private fun limits() {
        stage.check()
        if (mind.ended) throw Enough("refused")
        if (screens >= SCREENS + if (over) 10 else 0) throw Enough("screens")
        if (stage.now() - began >= (TIME_MS + if (over) 90_000 else 0) * stage.slow) throw Enough("time")
    }

    // ---- Looking

    /**
     * Open the app afresh so that a restored page, sheet or window from another app cannot be mistaken for the first page.
     * [enough]: a page with which that is not needed.
     */
    private fun start(enough: (MapSight) -> Boolean = { true }): Boolean {
        val first = pages.isEmpty()
        if (!first) {
            var now = settle()
            if (covered(now) && leave(now)) now = settle()
            val state = state(now)
            if (state == MapSight.State.READY && enough(now) || begun && state != MapSight.State.OUTSIDE && !covered(now)) return true
        }
        at = null
        rest()
        if (hands.open()) {
            val from = stage.now()
            while (stage.now() - from < OPEN_MS) {
                val now = settle()
                if (state(now) != MapSight.State.OUTSIDE) {
                    begun = true
                    if (!first && covered(now) && leave(now)) begun = true
                    return true
                }
                // Not even that closes it.
                if (!first && covered(now) && stage.now() - from >= COVERED_MS) break
            }
        }
        // Without the app there is nothing more to look at.
        return if (first) false else throw Enough("left")
    }

    /** The tabs that may be pressed. One that looks like a final action, such as Send or Delete, never is, whatever the app calls it: its page still names it. */
    private fun doors(sight: MapSight) = MapDoors.tabs(sight, tabWords).filter { !hands.final(sight, it.node) }

    /** The tab [name], after a start of the app if it is not in sight. */
    private fun door(name: String): MapDoors.Tab? {
        fun of(sight: MapSight) = doors(sight).firstOrNull { it.label == name }
        return of(settle()) ?: if (start { of(it) != null }) of(settle()) else null
    }

    private fun goTo(address: String): Boolean {
        ours = if (MapAddress.searches(address)) MapAddress.WORD else ""
        last = null
        strange = null
        begun = false
        at = null
        rest()
        return hands.address(MapAddress.fill(address)).also { if (it) screenChanged() }
    }

    /** Something stands on the app's page: a menu or sheet of its own, or somebody else's window. */
    private fun covered(sight: MapSight) = when (state(sight)) {
        MapSight.State.PANEL -> pages.firstOrNull()?.panel != true
        MapSight.State.QUESTION -> true
        MapSight.State.OUTSIDE -> sight.over.let { it != null && it != app && it !in apart }
        else -> false
    }

    /** One Back: on a page of this app, on a question that stands on it, or on the window that our own press opened. Nowhere else. */
    private fun leave(sight: MapSight): Boolean {
        if (rest()) return leave(settle())
        val over = sight.over ?: return false
        if (over in apart || over != app && over != strange && state(sight) != MapSight.State.QUESTION) return false
        strange = null
        begun = false
        at = null
        hands.back()
        screenChanged()
        return true
    }

    /** After a touch of the owner nothing on the screen moves until they go on, and that time does not count. True: it was so, and the page may be another one. */
    private fun rest(): Boolean {
        if (!stage.paused) return false
        val from = stage.now()
        while (stage.paused) { stage.check(); stage.sleep(100) }
        began += stage.now() - from
        return true
    }

    private fun screenChanged() { stage.sleep(400); limits() }

    /** Once the page stands still and something is on it, at most [SETTLE_MS]. */
    private fun settle(): MapSight {
        val until = stage.now() + SETTLE_MS
        var last = hands.look()
        var still = stage.now()
        while (true) {
            stage.sleep(250)
            stage.check()
            val now = hands.look()
            if (now.sign() != last.sign()) still = stage.now()
            // The bars of a web page stand long before the rest. A page of the app's own with little on it is simply short.
            else if (now.full() || !now.web() && stage.now() - still >= SHORT_MS) return now
            if (stage.now() >= until) return now
            last = now
        }
    }

    private fun names(sight: MapSight): Set<String> = sight.root?.let { r -> ScreenReader.walk(r).filter { it.visible && !it.silent && !it.field }.flatMap { listOf(it.text, it.desc) }.map(AppOwnWords::plain).filter { it.isNotEmpty() }.toSet() }.orEmpty()

    /** Reads the page that is open, down to its end or for some screens. [entry]: an entry was just opened, and nothing else pressed. Null: nothing may be read there, and it was left again. */
    private fun visit(example: Boolean, way: String?, entry: Boolean = false, main: Boolean = false, /** See [MapPage.opened]. */ opened: Boolean = example): MapPage? {
        var sight = settle()
        val state = sight.state(app, texts, ours, entry)
        stage.trace { "visit way=$way state=$state names=${names(sight).size}" }
        // Somebody else's window: nothing on it is read or pressed, and what opened it is not pressed again.
        if ((state == MapSight.State.OUTSIDE || state == MapSight.State.QUESTION) && covered(sight)) { strange = sight.over; last?.let { shut += mark(it) } }
        if (state != MapSight.State.READY && state != MapSight.State.PANEL && state != MapSight.State.FORM) return null
        val names = names(sight)
        val known = pages.firstOrNull { same(it, sight) && it.panel == (state == MapSight.State.PANEL) } ?: if (state == MapSight.State.PANEL) null else pages.firstOrNull { alike(it, sight) }
        val page = known ?: MapPage(pages.size + 1, example).also { pages += it; it.opened = opened; it.panel = state == MapSight.State.PANEL; it.tab = tab(sight) }
        way?.let { page.ways += it }
        if (main) { page.main = true; at = page }
        if (known != null) return page
        page.fields = sight.others()
        page.frame = sight.frame(MapDoors.tabs(sight, tabWords).map { it.node })
        count()
        note(page, sight, below = false)
        page.top = labels.read(sight, false).first.map { it.text }.toSet()
        page.first = names
        if (!page.panel) doors(sight).takeIf { !example }?.forEach { tabs += it.label }
        val top = names
        var moved = 0
        while (moved < DEEP) {
            val list = MapDoors.list(sight) ?: run { page.whole = true; null } ?: break
            val sign = sight.sign()
            rest()
            if (!hands.scroll(list, down = true)) { page.whole = true; break }
            screenChanged()
            sight = settle()
            // A web page that is still loading takes the first one and does nothing.
            if (sight.sign() == sign) { stage.sleep(1_000); rest(); if (!hands.scroll(MapDoors.list(sight) ?: break, down = true)) break; screenChanged(); sight = settle() }
            if (sight.state(app, texts, ours, entry) != state) break
            if (sight.sign() == sign) { page.whole = true; break }
            moved++
            count()
            note(page, sight, below = true)
            val cards = cards(sight)
            if (!example) for (one in MapControl.of(sight, labels, tabWords)) if (one.entry && page.below.values.count { it.headed == one.headed } < BELOW && !hands.final(sight, one.node) && cards?.holds(one.node) == false) page.below.putIfAbsent(one.name, one)
        }
        page.whole = page.whole && page.calm
        up(top, moved)
        return page
    }

    /** Back to where [top] was seen. A page can go up in smaller steps than down, and its bars come and go. */
    private fun up(top: Set<String>, moved: Int) {
        if (moved == 0) return
        var last = 0
        repeat(moved * 4 + 2) {
            val now = settle()
            // All of it, for what is missing first is the topmost. Where something changes by itself the page's own end decides.
            if (names(now).containsAll(top) || now.sign() == last) return
            last = now.sign()
            val list = MapDoors.list(now) ?: return
            rest()
            if (!hands.scroll(list, down = false)) return
            stage.sleep(300)
        }
    }

    private fun tab(sight: MapSight) = MapDoors.tabs(sight, tabWords).firstOrNull { it.selected }?.label.orEmpty()
    private fun same(page: MapPage, sight: MapSight) = page.alike(names(sight), tab(sight), MapDoors.tabs(sight, tabWords).map { it.label }.toSet() + tabs)

    /** What a shop offers on its first page changes from minute to minute. Its own controls do not. */
    private fun alike(page: MapPage, sight: MapSight): Boolean {
        val under = tab(sight)
        if (under.isEmpty() || page.tab != under || page.panel) return false
        val own = labels.read(sight, false).first.map { it.text }.toSet()
        return own.size >= 4 && own.count { it in page.top } * 100 >= maxOf(own.size, page.top.size) * 80
    }

    /**
     * A feed on the main [page] can change while the message field stays put. Check that the same fields are present.
     * If anything was pressed since the last look, the bars must also match.
     */
    private fun stands(page: MapPage, sight: MapSight): Boolean {
        if (!page.main || page.fields.isEmpty() || sight.others() != page.fields) return false
        if (page === at) return true
        val frame = sight.frame(MapDoors.tabs(sight, tabWords).map { it.node })
        return tab(sight) == page.tab && frame.size >= 2 && frame.count { it in page.frame } * 100 >= maxOf(frame.size, page.frame.size) * 80
    }

    /** [page] is open, and can be used. [sure]: another page with the same bars may be open instead, as a conversation is in a chat app. */
    private fun here(page: MapPage, sight: MapSight, sure: Boolean = false) = state(sight) == MapSight.State.READY && (same(page, sight) || alike(page, sight) || !sure && stands(page, sight))

    private fun count() { screens++; stage.screens(screens); limits() }
    private fun note(page: MapPage, sight: MapSight, below: Boolean) {
        page.raw += names(sight)
        if (sight.comes()) page.calm = false
        page.take(labels.read(sight, below, page.example, page.opened))
    }

    // ---- Going on

    /**
     * An empty message field on the opening page or a tab ([MapPage.main], [stands]) allows mapping to continue.
     * Stop if [sight] asks for a person, password or payment, or contains typed words.
     */
    private fun state(sight: MapSight, example: Boolean = false) = sight.state(app, texts, ours, example).let { state ->
        if (state == MapSight.State.FORM && main(sight)) MapSight.State.READY else state
    }
    private fun main(sight: MapSight) = pages.any { it.main && (same(it, sight) || alike(it, sight) || stands(it, sight)) }
    private fun cards(sight: MapSight) = sight.root?.let { MapCards(it, main(sight)) }

    /** In an app that can call or write to somebody: a row, or anything in a list, whatever it is called. */
    private fun person(sight: MapSight, one: MapControl) = calls && !one.tab && (one.entry || one.kind == "entry" ||
        MapLists(checkNotNull(sight.root), MapDoors.tabs(sight, tabWords).map { it.node }.toSet()) { true }.of.keys.any { row -> ScreenReader.walk(row).any { it === one.node } })

    /** The phone's own line, before anybody is asked and once more before the press. */
    private fun held(sight: MapSight, node: RawNode) = hands.final(sight, node) || cards(sight)?.holds(node) != false

    private fun control(tab: MapDoors.Tab) = MapControl(tab.node, tab.label, "tab", entry = false, tab = true, group = "", free = tab.free)

    /**
     * Presses what may be pressed on [page], which is open, and comes back each time. True: only by Back, so that one more leads to where [page] was
     * opened. After any other way back it could lead out of the app.
     */
    private fun explore(page: MapPage, depth: Int): Boolean {
        // The page of an entry is where one buys, sends, calls and follows. A menu is read as it stands.
        if (page.example || page.panel || depth > DEPTH) return true
        val sight = settle()
        // A page of its own that only looks like a main one stays a form.
        val state = if (page.main) state(sight) else sight.state(app, texts, ours)
        stage.trace { "explore page=${page.number} depth=$depth state=$state tab=${tab(sight)} all=" + MapControl.of(sight, labels, tabWords).joinToString("; ") { c -> c.kind + (if (c.entry) "*" else "") + " " + c.name.take(30) + (if (hands.final(sight, c.node)) " FINAL" else "") + if (held(sight, c.node)) " HELD" else "" } }
        val counts = sortedMapOf<String, Int>()
        fun left(why: String) { counts.merge(why, 1, Int::plus) }
        if (state != MapSight.State.READY) { sight.fields().let { (all, other) -> counts["fields"] = all; counts["no_search"] = other }; stage.offered(page.number, state, counts); return true }
        sight.fields().let { (all, other) -> if (other > 0) { counts["fields"] = all; counts["no_search"] = other } }
        val cards = cards(sight)
        val here = MapControl.of(sight, labels, tabWords, out = ::left).filter {
            val why = if (it.tab) "tab" else if (it.key in pressed || it.key in skips || closed(it)) "done" else if (person(sight, it)) "person" else if (hands.final(sight, it.node)) "final" else if (cards?.holds(it.node) != false) "price" else null
            why?.let(::left)
            why == null
        }
        counts["offered"] = here.size
        stage.offered(page.number, state, counts)
        // Those further down are only put to the question here. Before a press each is found again on the page.
        val could = MapControl.telling(here + page.below.values.filter { one -> here.none { it.name == one.name } && one.key !in pressed && one.key !in skips && !closed(one) && !calls })
        if (could.isEmpty()) return true
        var straight = true
        val sorted = could.chunked(MOST_SORTED).mapNotNull { limits(); mind.sort(it) }.fold(emptyMap<MapControl, MapMind.Sorted>()) { all, some -> all + some }
        // Each once in a run, wherever it stands.
        for (one in ordered(could.filter { sorted[it]?.does == MapMind.Does.OPENS }) { sorted.getValue(it).worth }) {
            limits()
            if (one.key in pressed) continue
            // It changed by itself or something came over it. Nothing was opened that Back could close.
            if (!here(page, settle())) { if (!reach(page)) return false; straight = false }
            val fresh = find(page) { it.key == one.key && it.name == one.name } ?: continue
            if (!approach(fresh)) continue
            val name = MapLabels.name(fresh.node).substringBefore(", ").substringBefore(". ")
            val ways = page.ways.toSet()
            val next = visit(fresh.entry, if (fresh.entry) "an entry on" else "“$name” on", entry = fresh.entry, opened = fresh.entry || page.labels.keys.none { it == name || it == MapLabels.name(fresh.node) })
            // It opened nothing, so it is no way to this page either.
            if (next === page) page.ways.retainAll(ways)
            // Back leads here only from what was opened here, and only if it is still in front.
            var behind = next == null || next !== page && next !== page.opener && next !== pages.first()
            // A way back is no way on, whatever it is called.
            if (next != null && next !== page && next === page.opener) next.ways -= "“$name” on"
            else if (next != null && next !== page) {
                if (next.opener == null && next.number != 1) next.opener = page
                if (fresh.entry) { next.from = next.from ?: page; next.entry = next.entry ?: fresh; scout() } else page.leads.putIfAbsent(name, next)
                if (!explore(next, depth + 1)) behind = false
            }
            // Some pages do not go back to where they came from. One with an address or a tab can be opened anew.
            if (!again(page, behind)) { if (!reach(page)) return false; straight = false }
        }
        return straight
    }

    /**
     * Once in a run the example goes into the basket, to learn what comes after it. The phone's own names for buying,
     * a price on the button and dialogs hold as ever, the question beside the picture is a stricter one, and nothing in the basket is touched.
     */
    private fun basket() {
        val wanted = button ?: return
        val example = pages.firstOrNull { it.example && it.entry != null } ?: return
        if (!reach(example.from ?: return)) return
        val entry = checkNotNull(example.entry)
        val way = find(checkNotNull(example.from)) { it.key == entry.key && it.name == entry.name } ?: return
        if (!approach(way)) return
        val title = MapLabels.name(way.node).take(TITLE)
        val fresh = down(example = true) { now -> MapControl.of(now, labels, tabWords).firstOrNull { it.key == wanted } } ?: return
        if (!approach(fresh, basket = true)) return
        val name = MapLabels.name(fresh.node).substringBefore(", ").substringBefore(". ")
        visit(true, "“$name” on")?.let { if (it !== example) example.leads.putIfAbsent(name, it) }
        // Where it lies now: a tab's page that shows it is the basket. It is read once more, as it looks with something in it.
        for (tab in tabs.toList()) {
            val door = door(tab)
            if (door == null || !door.selected && !approach(control(door))) continue
            val there = settle()
            if (state(there) != MapSight.State.READY || title.length < 6 || names(there).none { it.contains(title, ignoreCase = true) }) continue
            pages.firstOrNull { it.tab == tab && !it.example && !it.panel }?.let { count(); note(it, there, below = false) }
        }
    }

    /** Looks for the one that fills the basket while the example is open. It is pressed at the end, if at all. */
    private fun scout() {
        if (button != null || scouted) return
        scouted = true
        var moved = 0
        val top = names(settle())
        val could = LinkedHashMap<String, MapControl>()
        down({ moved = it }, example = true) { sight ->
            MapControl.of(sight, labels, tabWords).filter { !it.tab && !it.entry && it.key !in skips && !hands.final(sight, it.node) }.forEach { could.putIfAbsent(it.key, it) }
            null
        }
        // All of the page in one or two questions.
        for (some in could.values.toList().chunked(MOST_SORTED).take(2)) {
            button = mind.sort(some)?.entries?.firstOrNull { it.value.does == MapMind.Does.BASKET }?.key?.key
            if (button != null) break
        }
        up(top, moved)
    }
    private var button: String? = null
    private var scouted = false

    /** Down the page that is open until [find] has it, which on the page of a product can be far. */
    private fun down(moved: (Int) -> Unit = {}, example: Boolean = false, find: (MapSight) -> MapControl?): MapControl? {
        for (n in 0..FAR) {
            limits()
            val sight = settle()
            if (state(sight, example) != MapSight.State.READY) return null
            find(sight)?.let { return it }
            val list = MapDoors.list(sight) ?: return null
            rest()
            if (n == FAR || !hands.scroll(list, down = true)) return null
            moved(n + 1)
            screenChanged()
            if (hands.look().sign() == sight.sign()) return null
        }
        return null
    }

    /** To a page that was seen, the short way: by its address, its tab or the start of the app. */
    private fun reach(page: MapPage): Boolean {
        stage.trace { "reach page=${page.number} from=${hands.look().let { state(it).name + " " + tab(it) }}" }
        page.ways.firstOrNull { it.startsWith("https://") }?.let { address ->
            if (goTo(address) && here(page, settle())) return true
        }
        // The start of the app cannot lead to a page without a tab.
        if (page.tab.isEmpty() && page !== pages.first()) return false
        fun door(sight: MapSight) = doors(sight).firstOrNull { it.label == page.tab && !it.selected }
        if (!start { here(page, it) || door(it) != null }) return false
        val sight = settle()
        if (here(page, sight)) return true
        return approach(control(door(sight) ?: return false)) && here(page, settle())
    }

    /** On the screen that is open, or from the top of [page] down. */
    private fun find(page: MapPage, one: (MapControl) -> Boolean): MapControl? {
        MapControl.of(settle(), labels, tabWords, every = true).firstOrNull(one)?.let { return it }
        up(page.first, DEEP)
        return down { sight -> MapControl.of(sight, labels, tabWords, every = true).firstOrNull(one) }
    }

    /** As the model finds them worth a look, at most [EACH], and one example of each kind of entry. */
    private fun ordered(open: List<MapControl>, worth: (MapControl) -> MapMind.Worth): List<MapControl> {
        val best = open.filter { worth(it) != MapMind.Worth.NONE }.sortedByDescending(worth).distinctBy { it.key }
        return if (stage.brief) best.filter { it.entry }.take(1) else best.take(EACH)
    }

    /** [page] is in front, or is after one Back. That is pressed only if what is open was opened there: [behind]. False: the way is lost. */
    private fun again(page: MapPage, behind: Boolean): Boolean {
        hands.unfocus()
        val now = settle()
        return here(page, now, sure = behind) || behind && leave(now) && here(page, settle())
    }

    /** Shows what comes next, has it looked at once more, and presses it if nobody and nothing speaks against it. */
    private fun approach(first: MapControl, basket: Boolean = false): Boolean {
        check(!filled || first.tab) { "Something is in the basket" }
        /** As it was shown and asked about last. */
        var one = first
        if (closed(one) || unwanted(one)) return false
        // The page as it is before the press, for the question after it.
        var before: ByteArray? = null
        fun ask(now: MapControl) = hands.picture(now.node)?.let { before = it; val name = if (now.tab) MapLabels.name(now.node) else now.name; if (basket) mind.basket(it, name) else mind.look(it, name) }
        // The basket's button stands beside the price of the thing it is for. All else the phone holds holds for it too.
        fun stops(sight: MapSight, node: RawNode) = if (basket) filled || hands.final(sight, node) else held(sight, node)
        // The very control that was shown, at its place and word for word as Android gives it: a yes holds for that one alone and for this press.
        fun whole(n: RawNode) = ScreenReader.walk(n).map { listOf(it.role, it.id, it.called, it.web, it.text, it.desc, it.bounds) }.toList()
        var scrolled = false
        var changes = 0
        // Null: a free tab, which leads somewhere by what it is. It has to be one still when it is pressed.
        var second = if (one.free) null else ask(one) ?: return false.also { stage.trace { "no picture for ${one.name.take(30)}" } }
        while (true) {
            // Also of a control that never stands still.
            limits()
            stage.next(MapLabels.name(one.node).substringBefore(", ").substringBefore(". "), one.node)
            val shown = stage.now()
            var held = false
            // Only as long as the second look takes. There is no pause of its own before a press.
            while (true) {
                stage.check()
                if (stage.paused) { held = true; break }
                if (second == null || second.isDone || stage.now() - shown >= ANSWER_MS) break
                stage.sleep(50)
            }
            if (held) {
                stage.clear()
                rest()
            }
            // The same control on the same page, or nothing is touched. After a pause it is shown and asked about anew.
            fun on(sight: MapSight) = (if (state(sight, example = basket) != MapSight.State.READY) null
                else if (one.tab) doors(sight).firstOrNull { it.label == first.name && !it.selected }?.let(::control)
                else MapControl.of(sight, labels, tabWords, every = true).firstOrNull { it.key == one.key && it.name == one.name && !person(sight, it) })?.takeIf { one.tab || !stops(sight, it.node) }
            // Under another heading a card is another one by now, with the same button on it.
            fun changed(now: MapControl) = whole(now.node) != whole(one.node) || now.head != one.head || second == null && !now.free
            val sight = settle()
            val now = on(sight)
            // Another one can stand there by now, which the owner skipped once or which was closed.
            if (now == null || closed(now) || unwanted(now)) { stage.clear(); second?.cancel(true); return false }
            if (held || changed(now)) {
                one = now
                second?.cancel(true)
                // One that is another each time is given up. Each time costs a question.
                if (!held && ++changes > CHANGES) { stage.clear(); return false }
                second = if (now.free) null else ask(now) ?: return false
                continue
            }
            val clear = second.let { it == null || it.isDone && !it.isCancelled && runCatching { it.get() }.getOrDefault(false) }
            if (!clear || stage.paused) { stage.clear(); second?.cancel(true); if (!clear) { pressed += one.key; if (one.tab) shut += mark(one) }; return false }
            limits()
            stage.clear()
            val same = now.node
            pressed += listOf(first.key, one.key)
            last = one
            strange = null
            begun = false
            at = null
            // Counted before it happens: whatever comes of it, there is no second one.
            fun counted() { presses++; stage.pressed(one.name); if (basket) { filled = true; stage.filled(); stage.check() } }
            if (same.web.isEmpty()) { counted(); if (!hands.press(same)) return false }
            else {
                // One way for each control, never the other after it: a late click would then be a second press. Once it has the focus, all that is asked above is asked of a new look.
                val from = stage.now()
                val fresh = if (hands.focus(same)) { stage.sleep(FOCUS_MS); stage.check(); hands.look() } else null
                val there = fresh?.let(::on)?.takeIf { !stage.paused }
                stage.trace { "focus ${one.name.take(30)}: ${same.bounds} ${fresh?.state(app, texts, ours, example = basket)} ${there?.node?.bounds}" }
                // The page brought it into full view, as pages do for the focus: once, it is shown and asked about anew at its new place, where it has the focus already.
                if (there != null && (closed(there) || unwanted(there))) { hands.unfocus(); return false }
                val moved = there != null && changed(there)
                if (there != null && moved && !scrolled) {
                    scrolled = true
                    one = there
                    second = if (there.free) null else ask(there)
                    if (there.free || second != null) continue
                }
                if (there == null || moved || !hands.key(there.node, ::counted)) {
                    hands.unfocus()
                    stage.followed(one.kind, MapChange(false, false, false, false, 0), false, null, stage.now() - from)
                    return false
                }
            }
            // The look after a press goes to its end, whatever the clock says: the owner has to hear what it changed.
            if (!basket && second != null) { stage.sleep(400); stage.check(); followed(one, same, sight, before); limits() }
            else screenChanged()
            return true
        }
    }

    /** Another page, a menu, or somebody else's window. Without the control's own words: on a page with little on it their change alone would make it look like another page. */
    private fun left(old: MapSight, mine: Set<String>, now: MapSight): Boolean {
        if (state(now) != MapSight.State.READY) return true
        val was = names(old) - mine
        return names(now).let { are -> was.count { it in are } } * 100 < was.size * 80
    }

    private fun at(place: RawNode, sight: MapSight) = sight.root?.let { r -> ScreenReader.walk(r).filter { it.visible && it.bounds == place.bounds && it.role == place.role }.toList() }.orEmpty()
    private fun said(n: RawNode?) = n?.let { ScreenReader.walk(it).flatMap { one -> listOf(one.text, one.desc) }.map(AppOwnWords::plain).filter { one -> one.isNotEmpty() }.toSet() }.orEmpty()

    private fun change(place: RawNode, old: MapSight, now: MapSight): MapChange {
        // In a web page a control and what is around it can stand at the very same place: the same one of them.
        val still = at(place, now).let { it.getOrNull(at(place, old).indexOfFirst { one -> one === place }) ?: it.firstOrNull() }
        val (was, are) = names(old) - said(place) to names(now) - said(place) - said(still)
        val name = still != null && MapLabels.name(still) != MapLabels.name(place)
        return MapChange(name, still != null && still.selected != place.selected, still != null && still.checked != place.checked, still == null, (are - was).size + (was - names(now)).size, if (name) MapLabels.name(place) else "", if (name) MapLabels.name(checkNotNull(still)) else "")
    }

    /**
     * After a press. Another page needs no question. If the page is still there after [LATE_MS] and something on it differs, a model says from two
     * pictures what the press did. If it changed something, the run ends. If that is not clear, or nobody answers, the owner reads it at the end.
     */
    private fun followed(one: MapControl, place: RawNode, old: MapSight, before: ByteArray?) {
        val from = stage.now()
        val mine = said(place)
        /** Until the page gives way. True: it is still there. */
        fun stays(): Boolean {
            val until = stage.now() + LATE_MS * stage.slow
            // A page can be gone for a moment and back, before what the press opens is there.
            while (!left(old, mine, hands.look()) || !left(old, mine, settle())) { if (stage.now() >= until) return true; stage.sleep(250); stage.check() }
            return false
        }
        fun tell(change: MapChange?, asked: Boolean = false, did: MapMind.Did? = null) = stage.followed(one.kind, change, asked, did, stage.now() - from)
        if (!stays()) return tell(null)
        val now = settle()
        val change = change(place, old, now)
        if (!change.any) return tell(change)
        val open = shut.toSet()
        close(one, old, now)
        // Whoever stops the run while the model looks has to hear of it too.
        val name = MapLabels.name(one.node).substringBefore(", ").take(40)
        stage.unsure(name)
        val after = hands.picture(place)
        // It came while the picture was taken.
        if (left(old, mine, hands.look())) { stage.harmless(name); return tell(null) }
        val asked = if (before != null && after != null) hands.compared(before, after, place)?.let { mind.after(it, one.name, one.kind, change) } else null
        while (asked != null && !asked.isDone) { stage.check(); stage.sleep(50) }
        val said = asked?.let { runCatching { it.get() }.getOrNull() }
        tell(change, asked != null, said?.did)
        said?.let { stage.reason(one.name, it) }
        if (said?.did == MapMind.Did.CHANGED) throw Enough("surprise", MapSurprise(name, said.why).also(stage::changed))
        if (said?.did?.harmless == true) stage.harmless(name) else unsure += name
        if (said?.did == MapMind.Did.SLOW) stays()
        // It was a tab after all, of a page that has much in common with the one before.
        if (one.tab) { if (said?.did?.harmless == true) shut.retainAll(open); return }
        // It is still the page it was, whatever of it reads otherwise now. If more of it is there, that is read as well.
        pages.firstOrNull { same(it, old) && !it.panel }?.let { if (said?.did == MapMind.Did.OPENED) note(it, now, below = false) else it.raw += names(now) }
    }

    /**
     * A press left its page standing and something on it is different. Whatever a model makes of that, the same control is not pressed twice: neither
     * it nor what has its id, also under a new name or with another number on it, nor anything that is on the page only since then.
     */
    private fun close(one: MapControl, old: MapSight, now: MapSight) {
        fun all(sight: MapSight) = MapControl.of(sight, labels, tabWords, every = true).filter { !it.tab }.map(::mark)
        shut += mark(one)
        if (one.id.isNotEmpty()) shut += ID + one.id
        shut += all(now) - all(old).toSet()
    }
    /** Skipped by the owner when this app was mapped before, until 4.20.6. A tab is known by its name: its id can come later than its words. */
    private fun unwanted(one: MapControl) = one.key in skips || one.tab && skips.any { it.startsWith("tab ") && it.removePrefix("tab ").substringAfter(' ') == one.name }
    private fun closed(one: MapControl) = mark(one) in shut || !one.tab && one.id.isNotEmpty() && ID + one.id in shut
    /** By its name alone: a web page can give its controls other ids each time, and the number of likes on a button is not its name. */
    private fun mark(one: MapControl) = if (one.tab) "tab " + one.name else if (one.entry) one.key else "name " + one.name.filterNot(Char::isDigit).trim()

    companion object {
        const val SCREENS = 90
        const val TIME_MS = 12 * 60_000L
        /** The longest the second look may take. */
        const val ANSWER_MS = 12_000L
        /** What a page does by itself when a control gets the focus has begun by then. */
        const val FOCUS_MS = 300L
        /** Pages from a main page on. */
        const val DEPTH = 3
        /** Screens of one page beyond the first. */
        const val DEEP = 3
        const val EACH = 8
        private const val BELOW = 6
        private const val FAR = 6
        /** So much of the example's name has to stand on a page that shows it. */
        private const val TITLE = 24
        /** So many controls go into one question. */
        const val MOST_SORTED = 20
        /** So long a page may take to come after a press before the one that is still there is compared. */
        const val LATE_MS = 5_000L
        private const val CHANGES = 3
        private const val ID = "id "
        private const val SETTLE_MS = 8_000L
        private const val SHORT_MS = 1_000L
        private const val OPEN_MS = 10_000L
        /** So long a window of somebody else may stand on the app once it was opened anew. */
        private const val COVERED_MS = 2_000L
    }
}
