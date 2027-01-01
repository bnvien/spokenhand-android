package dev.airhand.phone

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import android.provider.ContactsContract
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import android.view.accessibility.AccessibilityWindowInfo
import java.io.ByteArrayOutputStream

/**
 * The hands of a run that maps an app. They are not [PhoneHands] and hold none: what is not here cannot be done. A press is Android's
 * click on one control, or on a web page the focus and Android's OK key, and it is refused if the control can be ticked or typed into, whatever anybody decided before.
 */
internal class MapTouch(private val service: AccessibilityService, private val app: String, private val activity: String, private val size: () -> Pair<Int, Int>,
                        /** The page as a picture, through the same rules as in any request. Null: none may be taken. */
                        private val photo: () -> ByteArray?) : MapHands {
    companion object {
        /** True: a price somewhere on a page does not make every button on it final; [MapCards] holds what belongs to one.
         * False: the line of ordinary requests, which leaves the filters and products of a shop closed. Nothing else depends on it. */
        const val SHOPS = true
        private const val PICTURES = 3

        /** Both pages beside each other, and below in a second picture what stands around the ring, larger. Less than half of what two whole pictures cost. */
        fun compared(before: ByteArray, after: ByteArray, box: List<Int>, w: Int, h: Int): List<ByteArray>? = runCatching {
            val pages = listOf(before, after).map { checkNotNull(BitmapFactory.decodeByteArray(it, 0, it.size)) }
            val (width, height) = pages[0].width to pages[0].height
            check(pages[1].width == width && pages[1].height == height)
            fun x(at: Int) = (at.toLong() * width / w).toInt()
            fun y(at: Int) = (at.toLong() * height / h).toInt()
            val part = android.graphics.Rect((x(box[0]) - width / 8).coerceIn(0, width - 1), (y(box[1]) - height / 16).coerceIn(0, height - 1), (x(box[2]) + width / 8).coerceIn(1, width), (y(box[3]) + height / 16).coerceIn(1, height))
            check(part.width() > 0 && part.height() > 0)
            listOf(halves(pages, android.graphics.Rect(0, 0, width, height), WHOLE), halves(pages, part, PART))
        }.getOrNull()

        private const val WHOLE = 300_000
        private const val PART = 200_000
        private const val CAPTION = 26

        /** [from] of both, in halves of at most [most] pixels each: beside each other, or one below the other if it is wide. */
        private fun halves(pages: List<Bitmap>, from: android.graphics.Rect, most: Int): ByteArray {
            val scale = minOf(1.0, Math.sqrt(most.toDouble() / (from.width().toLong() * from.height()))).toFloat()
            val w = maxOf(1, (from.width() * scale).toInt()); val h = maxOf(1, (from.height() * scale).toInt())
            val wide = w > h * 3 / 2
            val sheet = Bitmap.createBitmap(if (wide) w else w * 2 + 12, if (wide) (h + CAPTION) * 2 else h + CAPTION, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(sheet).apply { drawColor(Color.WHITE) }
            val pen = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply { color = Color.BLACK; textSize = 20f }
            pages.forEachIndexed { n, page ->
                val left = if (wide) 0 else n * (w + 12); val top = if (wide) n * (h + CAPTION) else 0
                canvas.drawText(if (n == 0) "BEFORE" else "AFTER", left + 4f, top + 20f, pen)
                canvas.drawBitmap(page, from, android.graphics.Rect(left, top + CAPTION, left + w, top + CAPTION + h), pen)
            }
            return ByteArrayOutputStream().also { sheet.compress(Bitmap.CompressFormat.JPEG, 80, it) }.toByteArray()
        }
    }

    private var nodes: Map<RawNode, AccessibilityNodeInfo> = emptyMap()
    @Volatile var acted = 0L
        private set

    override fun look(): MapSight {
        val (w, h) = size()
        val privateInput = LiveScreen.passwordType(service.inputMethod?.currentInputEditorInfo?.inputType ?: 0)
        // The whole page: what is missing at its end are often the tabs, and a page read in part looks like another one.
        val live = LiveScreen(service.packageName, privateInput, long = true, patient = true)
        val windows = live.read(service.windows, w, h)
        nodes = live.nodes
        return MapSight(windows, w, h)
    }

    private fun act(step: () -> Boolean): Boolean { acted = android.os.SystemClock.uptimeMillis(); return runCatching(step).getOrDefault(false).also { acted = android.os.SystemClock.uptimeMillis() } }

    override fun open() = act {
        service.startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setComponent(ComponentName(app, activity))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        true
    }

    /** It is still there, and nothing to tick or to type into. */
    private fun fits(live: AccessibilityNodeInfo) = live.refresh() && live.packageName == app && live.isVisibleToUser && live.isEnabled && live.isClickable && !live.isCheckable && !live.isEditable && !live.isPassword
    private fun web(live: AccessibilityNodeInfo) = live.extras?.containsKey(LiveScreen.WEB_ROLE) == true

    override fun press(node: RawNode): Boolean {
        val live = nodes[node] ?: return false
        return act { fits(live) && !web(live) && live.performAction(AccessibilityNodeInfo.ACTION_CLICK) }
    }

    private var focused: AccessibilityNodeInfo? = null
    override fun focus(node: RawNode): Boolean {
        val live = nodes[node] ?: return false
        return act { fits(live) && web(live) && (live.isFocused || live.performAction(AccessibilityNodeInfo.ACTION_FOCUS).also { if (it) focused = live }) }
            // What a web page changes does not always tell: the next look reads all of it anew.
            .also { if (service.isCacheEnabled) service.clearCache() }
    }

    override fun key(node: RawNode, sent: () -> Unit): Boolean {
        val live = nodes[node] ?: return false
        return act {
            fits(live) && web(live) && live.isFocused && service.windows.singleOrNull { it.isFocused }?.let { it.id == live.windowId && it.type == AccessibilityWindowInfo.TYPE_APPLICATION } == true &&
                run {
                    sent()
                    // Writing down what comes next can take a moment.
                    live.refresh() && live.isFocused && service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_DPAD_CENTER)
                }
        }
    }

    override fun unfocus() {
        val live = focused ?: return
        focused = null
        act { live.refresh() && live.isFocused && live.performAction(AccessibilityNodeInfo.ACTION_CLEAR_FOCUS) }
    }

    override fun scroll(list: RawNode, down: Boolean): Boolean {
        val live = nodes[list] ?: return false
        return act {
            val offered = live.actionList.map { it.id }
            val way = (if (down) listOf(AccessibilityAction.ACTION_SCROLL_DOWN, AccessibilityAction.ACTION_SCROLL_FORWARD) else listOf(AccessibilityAction.ACTION_SCROLL_UP, AccessibilityAction.ACTION_SCROLL_BACKWARD)).firstOrNull { it.id in offered }
            way != null && live.packageName == app && live.performAction(way.id)
        }
    }

    override fun back() = act { service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK) }

    override fun address(address: String) = act {
        val view = Intent(Intent.ACTION_VIEW, Uri.parse(address)).addCategory(Intent.CATEGORY_BROWSABLE).setPackage(app).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (service.packageManager.resolveActivity(view, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName != app) return@act false
        service.startActivity(view)
        true
    }

    /** As the app sees it anywhere else. A control that its reading of the page does not list counts as final. */
    override fun final(sight: MapSight, node: RawNode): Boolean {
        val summary = ScreenReader.summarize(sight.windows, sight.width, sight.height, { it }).first ?: return true
        val at = summary.sources.indexOfFirst { it === node }
        val press = Act.Tap(summary.view.items.getOrNull(at)?.ref ?: return true)
        return if (SHOPS) AgentGate.namesFinal(summary.view, press) else AgentGate.looksFinal(summary.view, press)
    }

    override fun compared(before: ByteArray, after: ByteArray, node: RawNode) = size().let { (w, h) -> compared(before, after, node.bounds, w, h) }

    /** On a large page the check that nothing private stands on it can take too long. Then it is asked again, and without a picture nothing is pressed. */
    override fun picture(node: RawNode): ByteArray? = (0 until PICTURES).firstNotNullOfOrNull { n -> if (n > 0) Thread.sleep(400); photo() }?.let { bytes ->
        runCatching {
            val page = BitmapFactory.decodeByteArray(bytes, 0, bytes.size).copy(Bitmap.Config.ARGB_8888, true)
            val (w, h) = size()
            val (l, t, r, b) = node.bounds
            val x = page.width.toFloat() / w; val y = page.height.toFloat() / h
            val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 4f; color = Color.rgb(194, 24, 91) }
            Canvas(page).drawRoundRect((l * x - 5).coerceAtLeast(2f), (t * y - 5).coerceAtLeast(2f), (r * x + 5).coerceAtMost(page.width - 2f), (b * y + 5).coerceAtMost(page.height - 2f), 10f, 10f, pen)
            ByteArrayOutputStream().also { page.compress(Bitmap.CompressFormat.JPEG, 75, it) }.toByteArray()
        }.getOrNull()
    }
}

/** What the phone knows of an app and of its owner before it goes through one. */
internal object MapFacts {
    /** What the phone's language calls a tab: Android's own word, and those that the usual building blocks bring into an app. */
    fun tabWords(context: Context, app: String): Set<String> = runCatching {
        val from = context.createPackageContext(app, 0).resources
        @Suppress("DiscouragedApi")
        listOf("item_view_role_description", "tab").mapNotNull { name -> from.getIdentifier(name, "string", app).takeIf { it != 0 }?.let { runCatching { from.getString(it) }.getOrNull() } }.toSet()
    }.getOrDefault(emptySet()) + "Tab"

    /** Words of the names in Contacts and of the owner's own, for a name on a web page. Empty without the permission for Contacts. */
    fun people(context: Context): Set<String> {
        if (context.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return emptySet()
        val names = HashSet<String>()
        for (uri in listOf(ContactsContract.Contacts.CONTENT_URI, ContactsContract.Profile.CONTENT_URI)) runCatching {
            context.contentResolver.query(uri, arrayOf(ContactsContract.Contacts.DISPLAY_NAME), null, null, null)?.use { while (it.moveToNext()) it.getString(0)?.let(names::add) }
        }
        return MapLabels.words(names)
    }

    /** SpokenHand itself and the home screen: a run never presses Back there. */
    fun apart(context: Context): Set<String> = setOfNotNull(context.packageName,
        context.packageManager.resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName)

    /** An app that offers to dial or to write to somebody: there a press on a person can call, or open what they wrote. */
    fun calls(context: Context, app: String) = listOf(Intent(Intent.ACTION_DIAL, Uri.parse("tel:")), Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:")), Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:")))
        .any { ask -> context.packageManager.queryIntentActivities(ask, 0).any { it.activityInfo.packageName == app } }

    /** As [AppVersion] has it. Empty: the app is not there. */
    fun version(context: Context, app: String): String = runCatching { context.packageManager.getPackageInfo(app, 0).let { "${it.versionName.orEmpty().filter { c -> c.isLetterOrDigit() || c in ".-" }.take(40)} #${it.longVersionCode}" } }.getOrDefault("")
}

/**
 * A touch can pause mapping while a question is in flight. Keep "Paused" and Continue visible until the user resumes,
 * even if the answer arrives on the other thread.
 */
internal class MapSign(private val line: (Int) -> String, private val show: (LiveEvent) -> Unit) {
    @Volatile var paused = false
        private set
    var count = 0
        private set

    @Synchronized fun plain() { if (!paused) { show(LiveEvent.Marks(emptyList())); show(LiveEvent.Mapping(line(count))) } }
    @Synchronized fun screens(count: Int) { this.count = count; if (!paused) show(LiveEvent.Mapping(line(count))) }
    @Synchronized fun next(name: String, place: Box) {
        if (paused) return
        show(LiveEvent.Marks(listOf(Mark(place, id = "map", calm = true))))
        show(LiveEvent.Mapping("Next: ${name.take(40)}"))
    }
    @Synchronized fun pause() {
        if (paused) return
        paused = true
        show(LiveEvent.Marks(emptyList()))
        show(LiveEvent.Mapping("Paused", LiveView.Offer.CONTINUE))
    }
    @Synchronized fun goOn() { paused = false; show(LiveEvent.Mapping(line(count))) }
}

/** One app in the owner's sight. A run of several has a new one for each, so that nothing of one app is left for the next. */
internal class MapRun(private val service: PhoneService, val choice: MapPages.Choice, private val old: AppMap?, private val questions: (MapQuestionsNeeds) -> MapQuestions,
                      private val allowed: () -> Boolean, private val photo: () -> ByteArray?, private val size: () -> Pair<Int, Int>, show: (LiveEvent) -> Unit,
                      /** The sealed record of this run. Null while logs are off. */
                      private val record: Recording?,
                      /** What stands under the icon, by the number of screens. */
                      line: (Int) -> String) : MapStage {
    class MapQuestionsNeeds(val known: Set<String>, val hosts: Set<String>, val allowed: () -> Boolean)
    private class Stopped : RuntimeException()
    @Volatile private var stopped = false
    private val sign = MapSign(line, show)
    @Volatile private var mind: MapQuestions? = null
    @Volatile private var hands: MapTouch? = null
    /** How it ended, as the log has it. */
    @Volatile var end = "stopped"
        private set

    /** The AI answers nothing any more, for the next app neither. */
    val refused get() = mind?.ended == true
    /** From any thread. Nothing more is touched, asked or kept. */
    fun stop() { stopped = true; mind?.close() }
    /** The owner's finger on the app. */
    fun touched() { if (!stopped && now() > (hands?.acted ?: 0L) + 300) sign.pause() }
    fun goOn() = sign.goOn()

    /** What it found, or null after a stop. */
    fun run(): NewMap? {
        val app = choice.entry.packageName
        val began = now()
        try {
            sign.plain()
            val texts = AppOwnWords.texts(service, app)
            val known = MapFacts.people(service)
            val tabs = MapFacts.tabWords(service, app)
            val hosts = AppOwnWords.hosts(service, app)
            val touch = MapTouch(service, app, choice.entry.activity, size, photo).also { hands = it }
            val ask = questions(MapQuestionsNeeds(known, hosts) { !stopped && allowed() }).also { mind = it }
            val found = MapWalk(app, texts, MapLabels(texts, known, tabs, AppOwnWords.built(service, app)), tabs, hosts, touch, this, ask, MapFacts.calls(service, app), old?.own?.skipped.orEmpty(), old?.pages?.pages.orEmpty().map { it.address }.filter { it.isNotEmpty() }, MapFacts.apart(service)).run()
            check()
            val names = ask.names(found.pages)
            check()
            // One page and nothing pressed is no map. The lines above say why.
            val nothing = found.pages.isEmpty() || found.pressed == 0 && found.pages.size == 1
            val map = if (nothing || ask.ended) null else MapMerge.ran(old?.pages, choice.label, choice.app, choice.entry.label, found, names, MapFacts.version(service, app), System.currentTimeMillis())?.copy(turn = turn)
            end = if (found.pressed == 0 && found.pages.size == 1) "nothing" else found.end
            log("Map run end=$end pages=${found.pages.size} screens=${sign.count} presses=${found.pressed} skipped=${found.skipped.size} asked=${ask.asked} ms=${now() - began}")
            return NewMap.of(choice, map, found.takeUnless { ask.ended }, told(), id, ask.refusal)
        } catch (_: Stopped) {
            log("Map run end=stopped screens=${sign.count} ms=${now() - began}")
            return null
        } catch (problem: Exception) {
            end = "failed"
            log("Map run end=failed kind=${problem.javaClass.simpleName} screens=${sign.count} ms=${now() - began}")
            return if (stopped) null else NewMap.of(choice, null, null, told(), id, mind?.refusal)
        } finally { mind?.close() }
    }

    override fun check() { if (stopped || !allowed()) { stopped = true; mind?.close(); throw Stopped() } }
    override fun screens(count: Int) = sign.screens(count)
    override fun next(name: String, node: RawNode) {
        sign.next(name, Box(node.bounds[0], node.bounds[1], node.bounds[2], node.bounds[3]))
    }
    /** It ended by itself, and what it found is shown. */
    @Volatile var over = false
    @Volatile var basket = false
        private set
    private var surprise: MapSurprise? = null
    private val unsure = LinkedHashSet<String>()
    private val id = System.currentTimeMillis()
    private val maps = (service.application as PhoneApp).maps
    /** Before the first look: a map that the owner deletes from here on stays away. */
    private val turn = maps.turn(choice.app)
    private fun told() = MapPages.notes(surprise, unsure, basket)
    /** What the owner has to know is kept as it happens: the run can be stopped, or the app ended, in any moment after it. */
    @Volatile var left = false
        private set
    private fun tell() { left = told().isNotEmpty(); runCatching { maps.ran(choice.app, null, MapNote(choice.app, choice.label, told(), id)) } }
    override fun filled() { basket = true; tell() }
    override fun changed(what: MapSurprise) { surprise = what; unsure -= what.name; tell() }
    override fun unsure(name: String) { unsure += name; tell() }
    override fun harmless(name: String) { unsure -= name; tell() }
    override val slow get() = service.testMapSlow ?: 1
    override val brief get() = service.testMapBrief
    override fun trace(line: () -> String) { service.testMapTrace?.invoke(line()) }
    override fun pressed(name: String) { service.testMapPressed?.invoke(name) }
    override fun offered(page: Int, state: MapSight.State, counts: Map<String, Int>) =
        log("Map page=$page state=${state.name.lowercase()} ${counts.entries.joinToString(" ") { "${it.key}=${it.value}" }}")
    override fun followed(kind: String, change: MapChange?, asked: Boolean, did: MapMind.Did?, ms: Long) {
        if (change == null) log("Map press kind=$kind page=new ms=$ms")
        else log("Map press kind=$kind page=same name=${change.name} selected=${change.selected} checked=${change.checked} gone=${change.gone} words=${change.words} asked=$asked said=${did?.name?.lowercase()} ms=$ms")
    }
    override fun reason(name: String, said: MapMind.After) { record?.event("map_press", "${said.did.name.lowercase()}: ${name.take(100)}: ${said.why}") }
    override fun clear() = sign.plain()
    override val paused get() = sign.paused
    override fun now() = android.os.SystemClock.uptimeMillis()
    override fun sleep(ms: Long) = Thread.sleep(ms)
    /** Counts, times and fixed words. Never which app, and nothing of its pages. */
    private fun log(line: String) { TimingLog.i("AirhandTiming", line) }
}
