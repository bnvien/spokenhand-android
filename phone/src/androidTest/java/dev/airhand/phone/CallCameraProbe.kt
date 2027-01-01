package dev.airhand.phone

import android.app.Instrumentation
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.hardware.camera2.CameraManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.TextureView
import android.widget.FrameLayout
import org.webrtc.LabEncoders
import org.webrtc.VideoFrame
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

/** Lab only, free: the call's own camera ([CallCamera]) on the emulator's camera, over a [LiveCall] to [LoopEnd]. */
internal class CallCameraProbe(private val host: Instrumentation, private val report: Bundle) {
    private val context = host.targetContext
    private val steps = CopyOnWriteArrayList<String>()
    @Volatile private var inUse = false

    private fun until(what: String, ms: Long = 10_000, test: () -> Boolean): Long {
        val from = SystemClock.elapsedRealtime()
        while (!test()) { check(SystemClock.elapsedRealtime() - from < ms) { "Waited for $what: $steps" }; Thread.sleep(5) }
        return (SystemClock.elapsedRealtime() - from).also { steps += "$what $it ms" }
    }
    private fun ui(work: () -> Unit) = host.runOnMainSync(work)
    private fun save(name: String, bytes: ByteArray) = File(context.cacheDir, name).writeBytes(bytes)

    /** Mean difference of two pictures on a coarse grid, 0 to 255. */
    private fun apart(a: Bitmap, b: Bitmap): Int {
        fun grid(of: Bitmap) = IntArray(32 * 32).also { Bitmap.createScaledBitmap(of, 32, 32, true).copy(Bitmap.Config.ARGB_8888, false).getPixels(it, 0, 32, 0, 0, 32, 32) }
        val x = grid(a); val y = grid(b)
        return x.indices.sumOf { i -> listOf(16, 8, 0).sumOf { s -> kotlin.math.abs((x[i] shr s and 255) - (y[i] shr s and 255)) } } / (x.size * 3)
    }

    /** What the screen shows there: the part of the picture that fits this shape, against the whole picture squeezed into it. */
    private fun looks(view: TextureView, whole: Bitmap, seen: MutableList<String>, at: String) {
        val screen = host.uiAutomation.takeScreenshot().copy(Bitmap.Config.ARGB_8888, false)
        val corner = IntArray(2).also(view::getLocationOnScreen)
        val shot = Bitmap.createBitmap(screen, corner[0], corner[1], minOf(view.width, screen.width - corner[0]), minOf(view.height, screen.height - corner[1]))
        val shape = shot.width / shot.height.toFloat()
        val w = minOf(whole.width, (whole.height * shape).toInt())
        val h = minOf(whole.height, (whole.width / shape).toInt())
        val fits = apart(shot, Bitmap.createBitmap(whole, (whole.width - w) / 2, (whole.height - h) / 2, w, h))
        val squeezed = apart(shot, whole)
        seen += "${shot.width}x${shot.height} $at $fits/$squeezed"
        check(fits <= 25 && (kotlin.math.abs(shape - whole.width / whole.height.toFloat()) < .1f || fits < squeezed)) {
            save("call-camera-stretched.jpg", java.io.ByteArrayOutputStream().also { shot.compress(Bitmap.CompressFormat.JPEG, 80, it) }.toByteArray())
            "Stretched: $seen"
        }
    }

    /** Full screen and small in turn while the call runs: one camera, one video line, no pause, and never a stretched picture. */
    private fun sizes(view: TextureView, camera: CallCamera, end: LoopEnd, still: ByteArray) {
        val opened = camera.opened
        val joined = camera.joined
        val frames = end.frames.get()
        var pause = 0L
        val whole = BitmapFactory.decodeByteArray(still, 0, still.size)
        val seen = mutableListOf<String>()
        for (n in 1..10) {
            val full = n % 2 == 1
            ui { view.layoutParams = FrameLayout.LayoutParams(if (full) -1 else 240, if (full) -1 else if (n % 4 == 0) 240 else 427) }
            // At once after the change, then again: the picture must not be stretched for a moment either.
            val drawn = java.util.concurrent.CountDownLatch(1)
            ui { view.viewTreeObserver.registerFrameCommitCallback(drawn::countDown); view.invalidate() }
            drawn.await(500, TimeUnit.MILLISECONDS)
            Thread.sleep(34)
            repeat(3) { looks(view, whole, seen, "at once"); pause = maxOf(pause, SystemClock.elapsedRealtime() - end.lastFrame) }
            val stop = SystemClock.elapsedRealtime() + 900
            while (SystemClock.elapsedRealtime() < stop) { pause = maxOf(pause, SystemClock.elapsedRealtime() - end.lastFrame); Thread.sleep(5) }
            looks(view, whole, seen, "after")
        }
        steps += "10 size changes: camera opened ${camera.opened - opened} more times, line taken ${camera.joined - joined} more times, " +
            "${end.frames.get() - frames} frames went out, longest pause $pause ms, cropped/stretched difference $seen"
        check(camera.opened == opened && camera.joined == joined && camera.state == LiveCamera.State.ON && pause < 1_000) { steps.last() }
    }

    fun run() {
        host.uiAutomation.grantRuntimePermission(context.packageName, android.Manifest.permission.CAMERA)
        val watch = object : CameraManager.AvailabilityCallback() {
            override fun onCameraUnavailable(id: String) { inUse = true }
            override fun onCameraAvailable(id: String) { inUse = false }
        }
        val manager = context.getSystemService(CameraManager::class.java)!!
        manager.registerAvailabilityCallback(watch, Handler(Looper.getMainLooper()))
        val activity = host.startActivitySync(Intent(context, ShortcutsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val rate = VoiceSound.RATE
        val end = LoopEnd(host, rate, {}) {}
        val call = LiveCall(context, rate, {}, {}, { steps += "failed $it" }, LabEncoders())
        val notes = CopyOnWriteArrayList<Boolean>()
        val line = object : CameraLine {
            override fun share(ready: (((VideoFrame) -> Unit)?) -> Unit) = call.share(ready)
            override fun unshare() = call.unshare()
            override fun note(on: Boolean) { notes += on }
        }
        val camera = CallCamera(context)
        val problems = CopyOnWriteArrayList<String>()
        lateinit var view: TextureView
        try {
            ui {
                camera.failed = { problems += it }
                view = camera.preview(activity) as TextureView
                (activity.window.decorView as FrameLayout).addView(view, FrameLayout.LayoutParams(360, 480))
                camera.on()
            }
            // Turned on while the call is still connecting: shown at once, sent once the call is there.
            until("shown before the call") { camera.state == LiveCamera.State.ON }
            check(CameraSight.now()?.picture == null || end.frames.get() == 0)
            call.open(end::answer)
            check(end.ready(10_000))
            camera.attach(line)
            until("first frame at the far end") { end.frames.get() > 0 }
            until("note on") { notes.toList() == listOf(true) }
            Thread.sleep(3_000)
            val sent = end.frames.get()
            Thread.sleep(3_000)
            steps += "frames in 3 s " + (end.frames.get() - sent)
            val began = SystemClock.elapsedRealtime()
            val still = checkNotNull(CameraSight.now()?.picture)
            val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }.also { BitmapFactory.decodeByteArray(still, 0, still.size, it) }
            steps += "picture ${size.outWidth}x${size.outHeight} ${still.size} bytes in ${SystemClock.elapsedRealtime() - began} ms, aspect ${camera.aspect}"
            save("call-camera-still.jpg", still)
            ui { val shot = checkNotNull(view.bitmap)
                File(context.cacheDir, "call-camera-window.png").outputStream().use { shot.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) } }

            sizes(view, camera, end, still)

            ui { camera.off() }
            until("camera released") { !inUse }
            // Its last clear picture stays for the rest of the call, as an earlier one.
            until("the last picture kept") { CameraSight.now()?.let { it.picture != null && it.ageMs != null } == true }
            val kept = checkNotNull(CameraSight.now())
            BitmapFactory.Options().apply { inJustDecodeBounds = true }.let { BitmapFactory.decodeByteArray(kept.picture!!, 0, kept.picture!!.size, it)
                check(it.outWidth == size.outWidth && it.outHeight == size.outHeight) }
            steps += "kept ${kept.picture!!.size} bytes, age ${kept.ageMs} ms"
            Thread.sleep(300)
            val after = end.frames.get()
            Thread.sleep(1_000)
            check(end.frames.get() == after) { "Frames after off" }
            check(notes.toList() == listOf(true, false))

            // Quick taps, then a turn. The emulator has one camera, so the turn opens it again.
            ui { camera.on(); camera.off(); camera.on() }
            until("on again") { camera.state == LiveCamera.State.ON && end.frames.get() > after }
            check(CameraSight.now()?.ageMs == null) { "The live picture counts while the camera is on" }
            ui { camera.turn() }
            val turned = end.frames.get()
            until("turned") { camera.state == LiveCamera.State.ON && end.frames.get() > turned + 5 }
            check(camera.front)

            // The window is rebuilt, as on folding: the call keeps its picture.
            ui {
                (view.parent as FrameLayout).removeView(view)
                view = camera.preview(activity) as TextureView
                (activity.window.decorView as FrameLayout).addView(view, FrameLayout.LayoutParams(480, 360))
            }
            val rebuilt = end.frames.get()
            until("frames after a new window") { end.frames.get() > rebuilt + 5 }
            check(camera.state == LiveCamera.State.ON)

            // The call ends: off for good.
            camera.detach()
            until("released at the end") { !inUse && camera.state == LiveCamera.State.OFF }
            ui { camera.on() }
            Thread.sleep(500)
            check(CameraSight.now() == null && kept.picture == null) { "The last picture outlived the call" }
            check(camera.state == LiveCamera.State.OFF && CameraSight.source == null && problems.isEmpty())
            report.putString("verified", "call-camera")
        } finally {
            report.putString("steps", steps.joinToString("; "))
            report.putString("notes", notes.toString())
            report.putString("problems", problems.toString())
            camera.detach()
            call.close()
            Thread.sleep(500)
            end.close()
            manager.unregisterAvailabilityCallback(watch)
            ui { activity.finish() }
        }
    }
}
