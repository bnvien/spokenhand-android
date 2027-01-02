package dev.airhand.phone

import android.graphics.Rect
import android.text.InputType
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import java.util.IdentityHashMap

/** Copies the live accessibility windows into recorded nodes, keeping a link back to each live node. */
internal class LiveScreen(private val ownPackage: String, private val privateInput: Boolean = false,
                          /** For the exact text of a long page: more time, more nodes and what tells its parts apart. */
                          private val long: Boolean = false,
                          /** Also what the app calls its controls and what its fields ask for. */
                          private val detail: Boolean = long,
                          /** For a run that is in no hurry: a large web page is read to its end. */
                          private val patient: Boolean = false) {
    private val most = if (long) 20_000 else 2_500
    val nodes = IdentityHashMap<RawNode, AccessibilityNodeInfo>()
    private var count = 0
    // A long product page took 8 to 17 s to read, item by item, and Stop and the next request
    // waited behind it. A bounded read keeps the available words, but an incomplete tree cannot authorize pixels.
    private var budgetEnd = 0L

    fun read(windows: List<AccessibilityWindowInfo>, width: Int, height: Int): List<RawWindow> {
        budgetEnd = android.os.SystemClock.uptimeMillis() + if (patient) PATIENT_BUDGET_MS else if (long) LONG_BUDGET_MS else READ_BUDGET_MS
        val readStart = android.os.SystemClock.uptimeMillis()
        val slow = StringBuilder()
        val roots = windows.map { w ->
            val rootStart = android.os.SystemClock.uptimeMillis()
            w.root.also {
                val rootMs = android.os.SystemClock.uptimeMillis() - rootStart
                if (rootMs > 300) slow.append(" root(${w.type})=${rootMs}ms")
            }
        }
        val shapes = windows.mapIndexed { i, w ->
            Shape(w.type, Rect().also(w::getBoundsInScreen).let { listOf(it.left, it.top, it.right, it.bottom) },
                roots[i] != null, roots[i]?.packageName?.toString().orEmpty(), w.isFocused || w.isActive, OwnPages.readable(roots[i]))
        }
        val plan = classify(shapes, width, height, ownPackage)
        val copied = windows.mapIndexed { i, w ->
            val root = roots[i]
            val app = shapes[i].app
            val (kind, focused) = plan[i]
            val keep = kind == "app" || kind == "dialog"
            val copyStart = android.os.SystemClock.uptimeMillis()
            val before = count
            val copy = when {
                keep -> root?.let { copy(it, 0) }
                root == null -> RawNode("window", unread = true)
                else -> privacyMarker(root, 0)
            }
            val copyMs = android.os.SystemClock.uptimeMillis() - copyStart
            if (copyMs > 300) slow.append(" copy($kind)=${copyMs}ms nodes=${count - before} slowChild=${slowChild}ms nulls=$nulls")
            // Only when a part is missing: ask Android where the input focus is, and see whether that was read.
            val lost = keep && copy != null && copy.holdsUnread && root?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                ?.let { focus -> focus.isEditable && nodes.values.none { it == focus } } == true
            // The active flag alone (a touch, an announcement) does not make a passing panel the window in use.
            val passing = kind == "dialog" && PassingPanel.passing(w.type == AccessibilityWindowInfo.TYPE_SYSTEM, w.isFocused,
                shapes[i].bounds, copy, width, height)
            RawWindow(kind, app, w.title?.toString().orEmpty(), copy, focused && !passing, shapes[i].bounds, lost, w.id, passing)
        }.also {
            val total = android.os.SystemClock.uptimeMillis() - readStart
            if (total > 500) android.util.Log.i("AirhandRead", "slow read ${total}ms windows=${windows.size}$slow")
        }
        // Setup came while the chat was read. Nothing of that reading is used.
        if (shapes.any { it.open } && OwnPages.closed) { nodes.clear(); count = 0; checked = 0; return read(windows, width, height) }
        return copied
    }

    // Only the privacy result of non-app windows is retained. Never copy keyboard or overlay text.
    private var checked = 0
    private val clearMarker = RawNode("window")
    private fun privacyMarker(n: AccessibilityNodeInfo, depth: Int): RawNode {
        if (depth > 45 || ++checked > most || android.os.SystemClock.uptimeMillis() > budgetEnd)
            return RawNode("window", unread = true)
        if (ownSecret(n)) return RawNode("window", secret = true)
        for (i in 0 until n.childCount) {
            val child = child(n, i) ?: return RawNode("window", unread = true)
            if (floating(n) && privateLabel(child)) return RawNode("window", secret = true)
            val marker = privacyMarker(child, depth + 1)
            if (marker.mayHoldSecret) return marker
        }
        return clearMarker
    }

    private var slowChild = 0L
    private var nulls = 0

    /** One child, timed. Past the budget a missing child is not asked for twice. */
    private fun child(n: AccessibilityNodeInfo, i: Int): AccessibilityNodeInfo? {
        val t = android.os.SystemClock.uptimeMillis()
        val got = n.getChild(i) ?: if (android.os.SystemClock.uptimeMillis() > budgetEnd) null else n.getChild(i)
        val ms = android.os.SystemClock.uptimeMillis() - t
        if (ms > slowChild) slowChild = ms
        if (got == null) nulls++
        return got
    }

    companion object {
        const val READ_BUDGET_MS = 1_500L
        const val LONG_BUDGET_MS = 6_000L
        const val PATIENT_BUDGET_MS = 15_000L
        /** What a web page calls a node, in the browser's own words. */
        const val WEB_ROLE = "AccessibilityNodeInfo.chromeRole"
        /** A role in the app's own words, where androidx puts it. */
        const val CALLED = "AccessibilityNodeInfo.roleDescription"
        private const val WEB_PLACE = "AccessibilityNodeInfo.unclipped"

        /** One window as Android lists it, front to back: its type, bounds, whether it has content, owner and focus. */
        data class Shape(val type: Int, val bounds: List<Int>, val root: Boolean, val app: String, val focused: Boolean,
                         /** A window of Airhand's own that may be read like any app's ([OwnPages]). */
                         val open: Boolean = false)

        /**
         * The kind of each window ("app", "dialog", "keyboard", "overlay" or "system") and whether it holds the focus.
         *
         * The planner is given what a person can see and use in front, whatever draws it.
         * Application windows are read as before: the last large one is the app, the others are dialogs, and two side by
         * side are a split screen ([Panes]). A window the system draws in front of the app (the volume panel, the power
         * menu, the shade, quick settings, a system dialog) is read like an app's own dialog. Not read: Airhand's own
         * windows except the chat ([OwnPages]), the keyboard, thin bars along a whole edge of the screen ([edgeBar]: status, navigation and task bars),
         * windows without content and windows behind the app. A window in front that covers most of the screen is the page
         * in front and holds the focus; the app behind it is then read only for what must never be missed. By type and
         * shape alone, never by app or package name.
         */
        fun classify(shapes: List<Shape>, width: Int, height: Int, ownPackage: String): List<Pair<String, Boolean>> {
            val screen = width.toLong() * height
            fun area(s: Shape) = (s.bounds[2] - s.bounds[0]).toLong() * (s.bounds[3] - s.bounds[1])
            val apps = shapes.indices.filter { shapes[it].type == AccessibilityWindowInfo.TYPE_APPLICATION }
            // Windows arrive front to back. The last large app window is the app itself.
            // On a split screen both sides are apps, each the whole page of its own app ([Panes]).
            val split = Panes.split(apps.map { shapes[it].bounds }, width, height)?.let { (a, b) -> setOf(apps[a], apps[b]) }
            val base = apps.lastOrNull { area(shapes[it]) >= screen * 0.6 } ?: apps.lastOrNull()
            val front = base ?: shapes.size
            fun own(s: Shape) = s.app == ownPackage && !s.open || s.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY
            val surfaces = (0 until front).filter { i ->
                val s = shapes[i]
                s.root && !own(s) && s.type != AccessibilityWindowInfo.TYPE_APPLICATION &&
                    s.type != AccessibilityWindowInfo.TYPE_INPUT_METHOD && s.type != AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER &&
                    s.type != AccessibilityWindowInfo.TYPE_MAGNIFICATION_OVERLAY && !edgeBar(s.bounds, width, height)
            }.toSet()
            val page = surfaces.filter { area(shapes[it]) >= screen * 0.6 }.minOrNull()
            return shapes.mapIndexed { i, s ->
                val kind = when {
                    own(s) -> "overlay"
                    s.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD -> "keyboard"
                    i == page -> "app"
                    i in surfaces -> "dialog"
                    s.type == AccessibilityWindowInfo.TYPE_APPLICATION ->
                        if (page == null && (split?.contains(i) ?: (i == base))) "app" else "dialog"
                    else -> "system"
                }
                kind to (if (page != null) i == page else s.focused)
            }
        }

        /**
         * Screen furniture along an edge, by shape alone, never by name: a bar along a whole edge (status, navigation and
         * task bars: at most a tenth of the screen deep and nine tenths of the edge long), or a sliver against an edge at
         * most a twentieth of the screen deep, such as an edge-panel handle. A panel at an edge, such as the volume panel,
         * is deeper than that and is read.
         */
        fun edgeBar(b: List<Int>, width: Int, height: Int): Boolean {
            val (l, t, r, bottom) = b
            val w = (r - l).toLong(); val h = (bottom - t).toLong()
            if (w <= 0 || h <= 0) return true
            val top = t <= 0 || bottom >= height
            val side = l <= 0 || r >= width
            val across = top && h * 10 <= height && (w * 10 >= width * 9L || h * 20 <= height)
            val down = side && w * 10 <= width && (h * 10 >= height * 9L || w * 20 <= width)
            return across || down
        }

        private fun floating(n: AccessibilityNodeInfo) = n.isEditable && n.hintText.isNullOrEmpty() && n.contentDescription.isNullOrEmpty()
        private fun privateLabel(n: AccessibilityNodeInfo) = n.isVisibleToUser && !n.isEditable && !n.isClickable && !ownSecret(n) &&
            PrivateScreens.named(n.text?.toString(), n.contentDescription?.toString())
        fun secret(n: AccessibilityNodeInfo) = ownSecret(n) || floating(n) && (0 until n.childCount).any { n.getChild(it)?.let(::privateLabel) == true }

        /** Decided from the field alone: its password flag, input type, own hint, ID and description. Never from nearby text. */
        private fun ownSecret(n: AccessibilityNodeInfo): Boolean {
            if (n.isPassword || passwordType(n.inputType)) return true
            // A field that is switched off or shows its value can stop saying that it is one. Its class still does.
            if (!n.isEditable && !RawNode.fieldRole.containsMatchIn(n.className?.toString()?.substringAfterLast('.').orEmpty())) return false
            return PrivateScreens.named(n.hintText?.toString(), n.viewIdResourceName?.substringAfterLast('/'), n.contentDescription?.toString())
        }

        /** A range's level: its percent of the way from the least to the most, with the raw numbers when they are not percents. */
        fun level(type: Int, min: Float, max: Float, current: Float): String {
            if (max <= min || current.isNaN()) return ""
            val percent = Math.round((current.coerceIn(min, max) - min) * 100 / (max - min))
            if (type == AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_PERCENT) return "$percent%"
            fun n(x: Float) = if (x == Math.round(x).toFloat()) Math.round(x).toString() else "%.1f".format(java.util.Locale.ROOT, x)
            return "$percent% (${n(current)} of ${n(min)} to ${n(max)})"
        }

        /** What an ordinary look leaves out, from what Android gave along with it: nothing is asked anew. */
        fun detailed(n: RawNode): RawNode {
            val live = n.key as? AccessibilityNodeInfo
            return n.with(live?.extras?.getCharSequence(WEB_ROLE)?.toString() ?: n.web, live?.extras?.getCharSequence(CALLED)?.toString() ?: n.called, n.asks || live != null && personal(live.inputType), n.children.map(::detailed))
        }

        /** The app offers Android's own action for setting a range value, and says between which values. */
        fun settable(n: AccessibilityNodeInfo) = n.isEnabled && n.rangeInfo?.let { it.max > it.min } == true &&
            n.actionList.any { it.id == AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id }

        /** A field that Android's own description says is for an e-mail address, a phone number, a name or an address. */
        fun personal(type: Int): Boolean = when (type and InputType.TYPE_MASK_CLASS) {
            InputType.TYPE_CLASS_PHONE -> true
            InputType.TYPE_CLASS_TEXT -> type and InputType.TYPE_MASK_VARIATION in setOf(InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS, InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS,
                InputType.TYPE_TEXT_VARIATION_PERSON_NAME, InputType.TYPE_TEXT_VARIATION_POSTAL_ADDRESS)
            else -> false
        }

        fun passwordType(type: Int): Boolean {
            val variation = type and InputType.TYPE_MASK_VARIATION
            return when (type and InputType.TYPE_MASK_CLASS) {
                InputType.TYPE_CLASS_TEXT -> variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                    variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
                    variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
                InputType.TYPE_CLASS_NUMBER -> variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
                else -> false
            }
        }
    }


    private val scrollNames: Map<Int, String> = mapOf(
        AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD.id to "forward",
        AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD.id to "backward",
        AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP.id to "up",
        AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN.id to "down",
        AccessibilityNodeInfo.AccessibilityAction.ACTION_PAGE_LEFT.id to "page-left",
        AccessibilityNodeInfo.AccessibilityAction.ACTION_PAGE_RIGHT.id to "page-right",
        AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_LEFT.id to "left",
        AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_RIGHT.id to "right")

    @Suppress("DEPRECATION")
    private fun copy(n: AccessibilityNodeInfo, depth: Int): RawNode {
        count++
        val r = Rect().also(n::getBoundsInScreen)
        var secret = ownSecret(n) || privateInput && n.isFocused && n.isEditable
        // Nothing under a secret field is copied. It could repeat the value.
        val stop = depth > (if (long) 90 else 45) || count > most
        // A time limit, depth limit or missing child leaves an unread subtree.
        val late = android.os.SystemClock.uptimeMillis() > budgetEnd
        val found = if (secret || stop || late) emptyList() else buildList {
            for (i in 0 until n.childCount) {
                if (android.os.SystemClock.uptimeMillis() > budgetEnd) break
                child(n, i)?.let(::add)
            }
        }
        if (!secret && floating(n) && found.any(::privateLabel)) secret = true
        val children = if (secret) emptyList() else found.map { copy(it, depth + 1) }
        val unread = !secret && found.size != n.childCount
        // A node around a secret field can repeat its value, so its own words are dropped here too.
        val silent = secret || unread || children.any { it.silent }
        val web = if (detail || n.isEditable) n.extras?.getCharSequence(WEB_ROLE)?.toString().orEmpty() else ""
        fun kept(words: CharSequence?) = words?.toString().orEmpty().takeIf { !silent || BlockedScreens.screen(it) }.orEmpty()
        val actions = n.actionList
        val scrollable = n.isScrollable || actions.any { scrollNames[it.id]?.startsWith("page-") == true }
        return RawNode(
            role = n.className?.toString()?.substringAfterLast('.').orEmpty(),
            id = n.viewIdResourceName?.substringAfterLast('/').orEmpty(),
            viewId = n.viewIdResourceName.orEmpty(),
            // The field marker needs no value, even to check whether it is empty.
            text = if (secret) "" else kept(n.text),
            muted = !secret && silent && !n.text.isNullOrBlank(),
            // Some apps put the value in the description. Only the fixed title of a credential screen stays, to block it.
            desc = if (secret) "" else kept(n.contentDescription),
            hint = if (secret) "" else kept(n.hintText),
            bounds = listOf(r.left, r.top, r.right, r.bottom), visible = n.isVisibleToUser, enabled = n.isEnabled,
            clickable = n.isClickable, longClickable = n.isLongClickable, editable = n.isEditable,
            scrollable = scrollable, checkable = n.isCheckable, checked = n.isChecked, selected = n.isSelected,
            focused = n.isFocused, password = n.isPassword, heading = n.isHeading, children = children,
            secret = secret, unread = unread, showingHint = n.isShowingHintText, key = n,
            scrollActions = if (scrollable) actions.mapNotNull { scrollNames[it.id] }.toSet() else null,
            // Standard actions use old bit flags or Android's resource package (1). Apps use their own resource ids.
            rowAction = actions.any { it.id == AccessibilityNodeInfo.ACTION_DISMISS || it.id ushr 24 > 1 },
            collection = if (!n.isScrollable) null else n.collectionInfo?.let { it.rowCount to it.columnCount },
            value = if (secret) "" else n.rangeInfo?.let { level(it.type, it.min, it.max, it.current) }.orEmpty(),
            settable = !secret && settable(n),
            row = if (long) n.collectionItemInfo?.rowIndex ?: -1 else -1,
            asks = detail && personal(n.inputType),
            called = if (detail) n.extras?.getCharSequence(CALLED)?.toString().orEmpty() else "",
            web = web, place = if (!detail || web.isEmpty()) emptyList() else listOf("Left", "Top", "Right", "Bottom").map { n.extras.getInt(WEB_PLACE + it, Int.MIN_VALUE) }.takeIf { Int.MIN_VALUE !in it }.orEmpty()
        ).also { nodes[it] = n }
    }
}
