package dev.airhand.phone

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.os.Handler
import android.os.Looper
import android.view.Surface
import android.view.TextureView
import android.view.View
import java.util.concurrent.Executors

/** The phone's camera, shown in the camera window and nowhere else: nothing is sent or kept. */
internal class PhoneCamera(context: Context) : LiveCamera {
    private val manager = context.getSystemService(CameraManager::class.java)
    private val main = Handler(Looper.getMainLooper())

    override var state = LiveCamera.State.OFF
        private set
    override var front = false
        private set
    override var aspect = .75f
        private set
    override var changed: () -> Unit = {}
    override var failed: (String) -> Unit = {}

    private var picture: Picture? = null
    /** Every opening has its own number. What an earlier one still reports is dropped. */
    @Volatile private var turn = 0
    // On the camera thread only.
    private var device: CameraDevice? = null
    private var surface: Surface? = null

    override fun on() {
        if (state != LiveCamera.State.OFF) return
        state = LiveCamera.State.STARTING
        open()
        changed()
    }

    override fun off() {
        if (state == LiveCamera.State.OFF) return
        state = LiveCamera.State.OFF
        close()
        changed()
    }

    override fun turn() {
        front = !front
        if (state != LiveCamera.State.OFF) {
            state = LiveCamera.State.STARTING
            open()
        }
        changed()
    }

    override fun preview(context: Context): View = Picture(context).also { picture = it }

    /** Opens once the window has a surface to draw on: the surface calls this again when it is there. */
    private fun open() {
        val n = ++turn
        val view = picture
        val texture = view?.surfaceTexture
        if (texture == null || !view.isAttachedToWindow) return worker.execute(::release)
        val side = if (front) CameraCharacteristics.LENS_FACING_FRONT else CameraCharacteristics.LENS_FACING_BACK
        val display = view.display.rotation * 90
        worker.execute {
            release()
            if (n != turn) return@execute
            try { start(n, side, texture, display, view) } catch (e: Exception) {
                fail(n, if (e is CameraAccessException && e.reason in BUSY) CameraButton.BUSY else CameraButton.BROKEN)
            }
        }
    }

    // The button asks for the permission first. Without it the open is refused and ends in fail().
    @SuppressLint("MissingPermission")
    private fun start(n: Int, side: Int, texture: SurfaceTexture, display: Int, view: Picture) {
        val all = manager.cameraIdList.associateWith(manager::getCameraCharacteristics)
        val (id, facts) = all.entries.firstOrNull { it.value[CameraCharacteristics.LENS_FACING] == side }
            ?: all.entries.firstOrNull() ?: return fail(n, CameraButton.BROKEN)
        val sizes = facts[CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP]
            ?.getOutputSizes(SurfaceTexture::class.java).orEmpty().map { it.width to it.height }
        val (width, height) = CameraFrame.pick(sizes) ?: return fail(n, CameraButton.BROKEN)
        val sensor = facts[CameraCharacteristics.SENSOR_ORIENTATION] ?: 0
        texture.setDefaultBufferSize(width, height)
        main.post {
            if (n != turn) return@post
            view.fit(width, height, sensor, display)
            aspect = CameraFrame.aspect(width, height, sensor, display)
            changed()
        }
        manager.openCamera(id, worker, object : CameraDevice.StateCallback() {
            override fun onOpened(camera: CameraDevice) {
                if (n != turn) return camera.close()
                device = camera
                val out = Surface(texture)
                surface = out
                try {
                    val request = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply { addTarget(out) }.build()
                    camera.createCaptureSession(SessionConfiguration(SessionConfiguration.SESSION_REGULAR,
                        listOf(OutputConfiguration(out)), worker, object : CameraCaptureSession.StateCallback() {
                            override fun onConfigured(session: CameraCaptureSession) {
                                if (n != turn) return
                                try { session.setRepeatingRequest(request, null, null) }
                                catch (_: Exception) { return fail(n, CameraButton.BROKEN) }
                                main.post { if (n == turn) { state = LiveCamera.State.ON; changed() } }
                            }
                            override fun onConfigureFailed(session: CameraCaptureSession) = fail(n, CameraButton.BROKEN)
                        }))
                } catch (_: Exception) { fail(n, CameraButton.BROKEN) }
            }
            override fun onDisconnected(camera: CameraDevice) { camera.close(); fail(n, CameraButton.BUSY) }
            override fun onError(camera: CameraDevice, error: Int) {
                camera.close()
                fail(n, if (error == ERROR_CAMERA_IN_USE || error == ERROR_MAX_CAMERAS_IN_USE) CameraButton.BUSY else CameraButton.BROKEN)
            }
        })
    }

    private fun fail(n: Int, why: String) {
        main.post {
            if (n != turn || state == LiveCamera.State.OFF) return@post
            off()
            failed(why)
        }
    }

    private fun close() {
        turn++
        worker.execute(::release)
    }

    private fun release() {
        runCatching { device?.close() }
        device = null
        surface?.release()
        surface = null
    }

    /** The camera draws stretched to the view and upright for the display's natural position. This puts it right. */
    private inner class Picture(context: Context) : TextureView(context), TextureView.SurfaceTextureListener {
        private var wide = 0f
        private var high = 0f
        private var turned = 0

        init { surfaceTextureListener = this }

        fun fit(width: Int, height: Int, sensor: Int, display: Int) {
            val side = Math.floorMod(sensor, 180) == 90
            wide = (if (side) height else width).toFloat()
            high = (if (side) width else height).toFloat()
            turned = display
            place()
        }

        private fun place() {
            if (wide == 0f || width == 0 || height == 0) return
            val x = width / 2f
            val y = height / 2f
            val across = turned % 180 != 0
            val fill = maxOf(width / if (across) high else wide, height / if (across) wide else high)
            setTransform(Matrix().apply {
                setScale(wide / width * fill, high / height * fill, x, y)
                postRotate(-turned.toFloat(), x, y)
            })
        }

        override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
            if (picture === this && state != LiveCamera.State.OFF) open()
        }
        override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) = place()
        override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
            // The window is being rebuilt, or closed. A new surface opens the camera again.
            if (picture === this && state != LiveCamera.State.OFF) {
                state = LiveCamera.State.STARTING
                close()
            }
            return true
        }
        override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit
    }

    private companion object {
        val worker = Executors.newSingleThreadExecutor { Thread(it, "airhand-camera").apply { isDaemon = true } }
        val BUSY = setOf(CameraAccessException.CAMERA_IN_USE, CameraAccessException.MAX_CAMERAS_IN_USE)
    }
}
