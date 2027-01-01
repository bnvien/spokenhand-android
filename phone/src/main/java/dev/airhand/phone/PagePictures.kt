package dev.airhand.phone

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.SystemClock
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit

/**
 * Takes the pictures of the page in front: chooses the windows, asks Android for their pixels and handles its refusals.
 * This is the only place in the app that may capture. Every picture goes through [PictureGuard], which reads the windows
 * again before and after it, so no password page, locked phone or blocked app is pictured. [PhoneHands] decides when to
 * look and what a picture means for the step. Nothing is written to storage.
 */
internal class PagePictures(
    private val service: AccessibilityService, private val available: () -> Boolean, continuousFrames: Boolean,
    /** Where Airhand's own camera picture is on the screen, or null. It is never part of a picture of the page. */
    private val ownPicture: () -> Box?,
    private val size: () -> Pair<Int, Int>,
    /** The keyboard is typing into a password field. */
    private val privateInput: () -> Boolean,
    /** For a run that is in no hurry: the check of the whole page may take as long as a large one needs. Nothing about it is less strict. */
    private val patient: Boolean = false,
    /** When a window last came, went or changed as a whole. */
    private val windowAt: () -> Long = { 0L },
    /** When the screen last changed, from the hands' events. */
    private val changedAt: () -> Long
) {
    private val lastEvent get() = changedAt()

    val frames = TaskFrames(continuousFrames, { Pictures.allowed && available() }, ::pace,
        { lastEvent + TaskFrames.STILL - SystemClock.uptimeMillis() }, capture = ::screenshot)
    val pictures = PictureGuard(::pictureWindows, frames::clear, ::pictureNote, changedAt, SystemClock::uptimeMillis)
    private fun pictureNote(what: String) { TimingLog.i("AirhandTiming", "Page picture $what") }

    /** Milliseconds until Android takes the next picture of this layout. */
    fun pace(layout: TaskFrames.Layout) = shotPace.left(layout.counted())
    private fun TaskFrames.Layout.counted() = windows.map { it.first } + ShotPace.DISPLAY

    /** The producer, the planner and the recorder can all run after the original tree read.
     * Null when an event arrived during each of a few reads, and none of them saw anything private or unread. On a page that never rests
     * every read is disturbed, so there [PictureGuard.restless] says whether they are enough. */
    private fun pictureWindows() = PictureGuard.reading(windowAt, ::pictureRead) ?: null.also { pictureNote("unsteady") }

    private fun pictureRead(): Pair<List<RawWindow>, Boolean> {
        val none = emptyList<RawWindow>() to true
        if (!available() || service.isCacheEnabled && !service.clearCache()) return none
        val event = lastEvent
        val (w, h) = size()
        if (privateInput()) return none
        val windows = LiveScreen(service.packageName, long = patient, patient = patient).read(service.windows, w, h)
        if (!available() || privateInput() || size() != (w to h)) return none
        return windows to (lastEvent == event)
    }

    /**
     * The app windows only, so Airhand's own button and strip stay out of it. One app filling the display is its own
     * picture. Otherwise, as on a split screen, a dialog over the app or an app scaled down on the cover display, each
     * shown window is drawn where it is on a canvas the shape of the display ([ScreenShot.layout]), so the picture,
     * the items' areas and a TapAt all use the same thousandths of the screen.
     */
    fun layout(look: PhoneHands.Look): TaskFrames.Layout? {
        val (w, h) = size()
        val read = look.windows.filter { (it.kind == "app" || it.kind == "dialog") && it.root != null }
            .map { it.id to it.bounds }
        val ids = ScreenShot.layout(read, look.summary.view.panes, w, h)
        return if (ids.isEmpty()) null else TaskFrames.Layout(w, h, read.filter { it.first in ids })
    }

    fun encodeCrop(bitmap: Bitmap, area: Act.LookCloser): ByteArray? {
        val (x, y, w, h) = CloserLook.crop(area, bitmap.width, bitmap.height)
        val crop = Bitmap.createBitmap(bitmap, x, y, w, h)
        val (width, height) = CloserLook.size(w, h)
        val output = if (width == w && height == h) crop else Bitmap.createScaledBitmap(crop, width, height, true)
        return try {
            val bytes = ByteArrayOutputStream()
            val format = Bitmap.CompressFormat.valueOf(AgentBudget.CLOSER_FORMAT)
            if (output.compress(format, AgentBudget.CLOSER_QUALITY, bytes) &&
                bytes.size() in 1..AgentBudget.CLOSER_BYTES) bytes.toByteArray() else null
        } finally {
            if (output !== crop) output.recycle()
            if (crop !== bitmap) crop.recycle()
        }
    }

    private fun screenshot(layout: TaskFrames.Layout): TaskFrames.Picture? = screenshot(layout, null)

    fun screenshot(layout: TaskFrames.Layout, native: ((Bitmap) -> Unit)?): TaskFrames.Picture? =
        pictures.capture(layout) { black -> captureWindows(layout, black, native) }

    /** Paints what may not be seen over the pixels, before they are made smaller, cut or kept. [left], [top]: where the canvas begins. */
    private fun blacken(canvas: android.graphics.Canvas, boxes: List<List<Int>>, left: Int = 0, top: Int = 0, scale: Float = 1f) {
        val black = android.graphics.Paint().apply { color = android.graphics.Color.BLACK }
        for ((l, t, r, b) in boxes) canvas.drawRect(kotlin.math.floor((l - left) * scale), kotlin.math.floor((t - top) * scale),
            kotlin.math.ceil((r - left) * scale), kotlin.math.ceil((b - top) * scale), black)
    }

    /** Set when Android refused a picture of a protected window, for the next look's note. */
    @Volatile var refusedWindow = false

    private fun captureWindows(layout: TaskFrames.Layout, black: Blackout, native: ((Bitmap) -> Unit)?): TaskFrames.Picture? {
        val (w, h, windows) = layout
        // Any window a person sees in front, whatever draws it: an app, a system panel or a system dialog.
        val live = service.windows
        val drawn = windows.map { (id, bounds) ->
            val window = live.firstOrNull { it.id == id } ?: return null.also { pictureNote("failed window=gone") }
            val box = Rect().also(window::getBoundsInScreen)
            if (bounds != listOf(box.left, box.top, box.right, box.bottom)) return null.also { pictureNote("failed window=moved") }
            window
        }
        // A protected window, of an app or of the system, leaves its items without a picture. Nothing of what lies beside it goes out either.
        fun refused(): TaskFrames.Picture? { refusedWindow = true; return null }
        val single = drawn.singleOrNull()?.takeIf { one -> Rect().also(one::getBoundsInScreen).let { it.left <= 0 && it.top <= 0 && it.right >= w && it.bottom >= h } }
        if (single != null) {
            val bitmap = shot(single.id) ?: return null
            if (bitmap === PROTECTED_BITMAP) return refused()
            if (bitmap.width == w && bitmap.height == h) {
                val box = Rect().also(single::getBoundsInScreen)
                blacken(android.graphics.Canvas(bitmap), black.boxes[single.id].orEmpty(), box.left, box.top)
                native?.invoke(bitmap)
                return jpeg(bitmap)
            }
            bitmap.recycle()
        }
        val scale = if (native == null) minOf(1f, AgentBudget.CAPTURE_EDGE.toFloat() / maxOf(w, h)) else 1f
        val canvasBitmap = Bitmap.createBitmap(maxOf(1, (w * scale).toInt()), maxOf(1, (h * scale).toInt()), Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(canvasBitmap)
        canvas.drawColor(android.graphics.Color.BLACK)
        val paint = android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)
        var display: Bitmap? = null
        val own = mutableListOf<Box>()
        try {
            // Back to front, as Android shows them.
            for (window in drawn.asReversed()) {
                val bitmap = shot(window.id)
                if (bitmap === PROTECTED_BITMAP) { canvasBitmap.recycle(); return refused() }
                if (bitmap == null) { canvasBitmap.recycle(); return null }
                val box = Rect().also(window::getBoundsInScreen)
                val target = android.graphics.RectF(box.left * scale, box.top * scale, box.right * scale, box.bottom * scale)
                if (bitmap.width == box.width() && bitmap.height == box.height()) {
                    canvas.drawBitmap(bitmap, null, target, paint)
                    bitmap.recycle()
                    blacken(canvas, black.boxes[window.id].orEmpty(), scale = scale)
                    continue
                }
                // A system panel can draw on a surface larger than the part Android reports, as the volume panel does.
                // Its pixels then come from the display, cropped to the window, with any window in front of it that is
                // not part of the picture (Airhand's own controls, the keyboard, a bar) painted black.
                bitmap.recycle()
                // The display shows more than the windows, such as the letter over a pressed key.
                if (black.secret) { canvasBitmap.recycle(); return null }
                // Android leaves a window that forbids pictures black in it, which would look like a picture of that page.
                if (live.any { proof.forbids(it.id) }) { canvasBitmap.recycle(); return refused() }
                // The camera's picture can change its size around the shot, and is not in the list while it takes no touches.
                if (display == null) ownPicture()?.let(own::add)
                val whole = display ?: displayShot(window.displayId)?.also { display = it; ownPicture()?.let(own::add) } ?: run { canvasBitmap.recycle(); return null }
                if (whole.width != w || whole.height != h) { canvasBitmap.recycle(); return null }
                canvas.drawBitmap(whole, box, target, paint)
                // These pixels show the windows behind this one too.
                blacken(canvas, black.boxes.values.flatten().mapNotNull { b -> Rect(b[0], b[1], b[2], b[3]).takeIf { it.intersect(box) }?.let { listOf(it.left, it.top, it.right, it.bottom) } }, scale = scale)
                val dark = android.graphics.Paint().apply { color = android.graphics.Color.BLACK }
                for (other in live.takeWhile { it.id != window.id }) {
                    if (drawn.any { it.id == other.id }) continue
                    val cover = Rect().also(other::getBoundsInScreen)
                    if (cover.intersect(box)) canvas.drawRect(cover.left * scale, cover.top * scale, cover.right * scale, cover.bottom * scale, dark)
                }
                for (one in own) {
                    val cover = Rect(one.left, one.top, one.right, one.bottom)
                    if (cover.intersect(box)) canvas.drawRect(cover.left * scale, cover.top * scale, cover.right * scale, cover.bottom * scale, dark)
                }
            }
        } catch (later: TaskFrames.NotNow) {
            canvasBitmap.recycle()
            throw later
        } finally {
            display?.recycle()
        }
        native?.invoke(canvasBitmap)
        return jpeg(canvasBitmap)
    }

    /** The whole display's pixels, or null. Android leaves a protected window black in it. */
    private fun displayShot(displayId: Int): Bitmap? {
        if (!Pictures.allowed || !available()) return null
        // The display shows more than the chosen windows, and a page on its way in or out is not always in the list of windows.
        if (OwnPages.closed) return null
        val out = java.util.concurrent.CompletableFuture<AccessibilityService.ScreenshotResult?>()
        var refusal = ShotRefusal.FAILED
        shotPace.asked(ShotPace.DISPLAY)
        service.takeScreenshot(displayId, service.mainExecutor, object : AccessibilityService.TakeScreenshotCallback {
            override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                if (!out.complete(result)) result.hardwareBuffer.close()
            }
            override fun onFailure(error: Int) {
                refusal = refused(ShotPace.DISPLAY, error)
                out.complete(null)
            }
        })
        val result = try {
            out.get(TaskFrames.WAIT_LIMIT, TimeUnit.MILLISECONDS)
        } catch (_: java.util.concurrent.TimeoutException) {
            if (out.cancel(false)) return null
            out.get()
        } ?: return if (refusal == ShotRefusal.TOO_SOON) throw TaskFrames.NotNow() else null
        if (OwnPages.closed) { result.hardwareBuffer.close(); return null }
        result.hardwareBuffer.use { buffer ->
            val hardware = Bitmap.wrapHardwareBuffer(buffer, result.colorSpace) ?: return null
            try { return hardware.copy(Bitmap.Config.ARGB_8888, false) } finally { hardware.recycle() }
        }
    }

    /** Reduced to at most 1,000 pixels on its long side, as JPEG. Recycles [bitmap]. */
    private fun jpeg(bitmap: Bitmap): TaskFrames.Picture {
        val scale = AgentBudget.CAPTURE_EDGE.toFloat() / maxOf(bitmap.width, bitmap.height)
        val small = if (scale < 1f) Bitmap.createScaledBitmap(bitmap,
            (bitmap.width * scale).toInt(), (bitmap.height * scale).toInt(), true) else bitmap
        val grid = Bitmap.createScaledBitmap(small, 48, 48, true)
        val samples = IntArray(48 * 48)
        grid.getPixels(samples, 0, 48, 0, 0, 48, 48)
        if (grid !== small) grid.recycle()
        val format = Bitmap.CompressFormat.valueOf(AgentBudget.IMAGE_FORMAT)
        val bytes = ByteArrayOutputStream().also { small.compress(format, AgentBudget.IMAGE_QUALITY, it) }.toByteArray()
        if (small !== bitmap) small.recycle()
        bitmap.recycle()
        return TaskFrames.Picture(bytes, samples)
    }

    private val PROTECTED_BITMAP: Bitmap by lazy { Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888) }

    /** Android's own number for the refusal goes to the log, and never what was on the screen. */
    private fun refused(window: Int, error: Int) = ShotRefusal.of(error).also {
        pictureNote("refused error=$error")
        if (it == ShotRefusal.TOO_SOON) shotPace.refused(window)
    }

    /** One window's pixels, or [PROTECTED_BITMAP] for a secure window, or null. */
    private fun shot(id: Int): Bitmap? {
        if (!Pictures.allowed || !available()) return null
        val out = java.util.concurrent.CompletableFuture<AccessibilityService.ScreenshotResult?>()
        var refusal = ShotRefusal.FAILED
        shotPace.asked(id)
        service.takeScreenshotOfWindow(id, service.mainExecutor, object : AccessibilityService.TakeScreenshotCallback {
            override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                if (!out.complete(result)) result.hardwareBuffer.close()
            }
            override fun onFailure(error: Int) {
                refusal = refused(id, error)
                out.complete(null)
            }
        })
        // Copy on the producer thread. A late callback must close its own buffer after a timeout.
        val result = try {
            out.get(TaskFrames.WAIT_LIMIT, TimeUnit.MILLISECONDS)
        } catch (_: java.util.concurrent.TimeoutException) {
            if (out.cancel(false)) return null
            out.get()
        } ?: return when (refusal) {
            ShotRefusal.PROTECTED -> { proof.refused(id); PROTECTED_BITMAP }
            ShotRefusal.TOO_SOON -> throw TaskFrames.NotNow()
            ShotRefusal.FAILED -> null
        }
        result.hardwareBuffer.use { buffer ->
            val hardware = Bitmap.wrapHardwareBuffer(buffer, result.colorSpace) ?: return null
            proof.given(id)
            try { return hardware.copy(Bitmap.Config.ARGB_8888, true) } finally { hardware.recycle() }
        }
    }

    /** Whether Android has given pictures of all that [look] shows. */
    fun open(look: PhoneHands.Look) = layout(look)?.let { proof.open(it.windows.map { (id, _) -> id }) } == true

    /** Whether the reading [look] itself says what the checks before a picture would say: nothing private or unread in any window, no
     * number of the device, and pages that Android has given pictures of before. One that was never asked about may forbid them. */
    fun clear(look: PhoneHands.Look) = PictureBlock.clear(look.windows) && open(look)

    private companion object {
        /** One for all hands: Android counts for the whole service. */
        val shotPace = ShotPace()
        val proof = WindowProof()
    }
}
