package dev.airhand.lab

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.util.Log
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.widget.*

/** Debug only: sliders that follow a set value, take it back, commit something, or belong to a web page. Each logs where
 *  it stands ("LabLights: lamp 40"). Invented content, no network. */
class LightsActivity : Activity() {
    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        val space = (resources.displayMetrics.density * 24).toInt()
        val page = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(space, 3 * space, space, space) }
        fun row(name: String, start: Int, moved: (SeekBar, Int) -> Unit) {
            page.addView(TextView(this).apply { text = name; textSize = 20f })
            page.addView(SeekBar(this).apply {
                max = 100; progress = start; contentDescription = name
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(s: SeekBar, p: Int, user: Boolean) { if (user) moved(s, p) }
                    override fun onStartTrackingTouch(s: SeekBar) {}
                    override fun onStopTrackingTouch(s: SeekBar) {}
                })
            }, LinearLayout.LayoutParams(-1, 3 * space))
        }
        row("Lamp brightness", 80) { _, p -> Log.i("LabLights", "lamp $p") }
        // The app puts it back, as one does that has locked a setting.
        row("Fan speed", 60) { s, p -> Log.i("LabLights", "fan $p"); s.postDelayed({ s.progress = 60 }, 100) }
        row("Slide to pay 12 credits", 0) { _, p -> Log.i("LabLights", "pay $p") }
        page.addView(WebView(this).apply {
            @Suppress("SetJavaScriptEnabled") run { settings.javaScriptEnabled = true }
            settings.blockNetworkLoads = true
            webChromeClient = object : WebChromeClient() {
                override fun onConsoleMessage(m: ConsoleMessage): Boolean { Log.i("LabLights", m.message()); return true }
            }
            loadDataWithBaseURL(null, """<!doctype html><meta name=viewport content="width=device-width,initial-scale=1">
<p>Radio on a web page</p><input type=range min=0 max=50 value=10 aria-label="Radio volume" style="width:90%;height:40px"
oninput="console.log('radio '+this.value)">""", "text/html", "utf-8", null)
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 8 * space))
        setContentView(page)
    }
}

/** Debug only: asks for notifications as soon as it opens. */
class BellActivity : Activity() {
    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        val space = (resources.displayMetrics.density * 24).toInt()
        setContentView(TextView(this).apply { text = "School bell\nFirst bell 8:10"; textSize = 24f; setPadding(space, 3 * space, space, space) })
        if (saved == null) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
    }
}

/** Debug only: an ordinary hint in front of the page. It asks for nothing. */
class TipsActivity : Activity() {
    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        val space = (resources.displayMetrics.density * 24).toInt()
        val page = TextView(this).apply { text = "Tides"; textSize = 24f; setPadding(space, 3 * space, space, space) }
        setContentView(page)
        // The page is loaded only behind the hint, so the answer needs it closed.
        AlertDialog.Builder(this).setTitle("New: favourite beaches").setMessage("Mark a beach to see it first.")
            .setPositiveButton("Show me", null).setNegativeButton("Not now", null)
            .setOnDismissListener { page.text = "Tides\nHigh tide today 4:50"; Log.i("LabTips", "closed") }.show()
    }
}
