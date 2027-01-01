package dev.airhand.phone

import android.app.Activity
import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.view.Choreographer
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.widget.Checkable
import android.widget.TextView

/** Lab only: knows the chat page that is open. A provider, because Android makes it before anything of the app runs. */
class LabPage : ContentProvider() {
    override fun onCreate(): Boolean {
        (context?.applicationContext as? Application ?: return true).registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(activity: Activity) { front = activity; if (activity is ChatActivity) { shown = activity; watch(activity) } }
            override fun onActivityDestroyed(activity: Activity) { if (shown === activity) shown = null; if (front === activity) front = null }
            override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
        })
        return true
    }
    override fun query(uri: Uri, columns: Array<out String>?, where: String?, args: Array<out String>?, order: String?) = null
    override fun getType(uri: Uri) = null
    override fun insert(uri: Uri, values: ContentValues?) = null
    override fun update(uri: Uri, values: ContentValues?, where: String?, args: Array<out String>?) = 0
    override fun delete(uri: Uri, where: String?, args: Array<out String>?) = 0

    internal companion object {
        @Volatile var shown: ChatActivity? = null
        /** The highest number that the bubble on the Setup button has shown since the chat last came to the front, in any frame. */
        @Volatile var most = 0
        private fun watch(page: ChatActivity) {
            val bubble = page.findViewById<CountBubble>(R.id.chat_missing)
            most = 0
            if (bubble.tag == null) bubble.viewTreeObserver.addOnPreDrawListener { most = maxOf(most, bubble.count); true }
            bubble.tag = "watched"
        }
        /** Whichever of the app's pages is in front. */
        @Volatile var front: Activity? = null
    }
}

/** Lab only: says when the app's window in front stands still, so that no scene has to guess how long that takes. Still means: the same window has
 * Android's focus, and each word, place and choice in it was the same for [QUIET_MS] and in [FRAMES] pictures. A busy phone draws fewer pictures, so
 * there it takes longer. [other]: how the page looked before; as long as it still looks like that, it is not answered. */
internal class Still(private val phone: PhoneApp, private val number: String, private val other: String, private val limitMs: Long) : Choreographer.FrameCallback {
    private val began = SystemClock.elapsedRealtime()
    private var was: String? = null
    private var since = began
    private var frames = 0

    fun look() = Choreographer.getInstance().postFrameCallback(this)

    override fun doFrame(at: Long) {
        val now = sign()
        val ms = SystemClock.elapsedRealtime()
        if (now != was) { was = now; since = ms; frames = 0 } else frames++
        val still = now != null && now != other && frames >= FRAMES && ms - since >= QUIET_MS
        if (!still && ms - began < limitMs) return look()
        val how = LabPage.front?.resources?.configuration
        CallLab.log("still $number ok=$still after=${ms - began} sign=$now page=${LabPage.front?.javaClass?.simpleName} " +
            "night=${how?.isNightModeActive} font=${how?.fontScale} wide=${how?.screenWidthDp} high=${how?.screenHeightDp}")
    }

    internal companion object {
        private const val QUIET_MS = 300
        private const val FRAMES = 6
        /** The window that has the focus, as a short sign. Null: another app has it, or none yet. */
        fun sign(): String? {
            val window = WindowInspector.getGlobalWindowViews().lastOrNull { it.hasWindowFocus() } ?: return null
            val all = StringBuilder().append(System.identityHashCode(window))
            val at = IntArray(2)
            fun see(v: View) {
                // The three dots move for as long as an answer is made.
                if (v.visibility != View.VISIBLE || v.id == R.id.chat_dots) return
                v.getLocationOnScreen(at)
                all.append('|').append(v.id).append(',').append(at[0]).append(',').append(at[1]).append(',').append(v.width).append(',').append(v.height)
                    .append(v.isSelected).append(v.isEnabled).append(v.isFocused).append((v as? Checkable)?.isChecked).append(v.stateDescription)
                if (v is TextView) all.append(v.text).append(v.currentTextColor)
                if (v is ViewGroup) for (i in 0 until v.childCount) see(v.getChildAt(i))
            }
            see(window)
            return Integer.toHexString(all.toString().hashCode())
        }
    }
}
