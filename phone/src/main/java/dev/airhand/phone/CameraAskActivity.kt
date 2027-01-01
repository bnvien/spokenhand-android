package dev.airhand.phone

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle

/** Android's own camera question, at the first tap on the camera button. Only an activity can ask it. Shows nothing else. */
class CameraAskActivity : Activity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        if (state == null) requestPermissions(arrayOf(Manifest.permission.CAMERA), ASK)
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, grants: IntArray) {
        super.onRequestPermissionsResult(code, permissions, grants)
        finish()
    }

    override fun onDestroy() {
        super.onDestroy()
        if (!isFinishing) return
        // Also a question that was swept away or closed counts as an answer.
        val waiting = answer
        answer = null
        waiting?.invoke(allowed(this))
    }

    companion object {
        private const val ASK = 1
        private var answer: ((Boolean) -> Unit)? = null

        fun allowed(context: Context) =
            context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

        /** Main thread. [then] hears once whether the camera is allowed. */
        internal fun ask(context: Context, then: (Boolean) -> Unit) {
            answer = then
            try {
                context.startActivity(Intent(context, CameraAskActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION))
            } catch (_: RuntimeException) {
                answer = null
                then(false)
            }
        }
    }
}
