package dev.airhand.lab

import android.app.Activity
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Bundle
import android.util.Log
import android.webkit.ConsoleMessage
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.widget.FrameLayout

/**
 * Debug only: a web page with a film that plays by itself. A touch on it shows its buttons for two seconds, and starts it when it is paused.
 * Its media session tells of a change only [late] ms after it, never with -1. [players]: how many sessions the app has. What the film does
 * stands in the log. Drawn by the page itself, no sound, no network.
 */
class FilmActivity : Activity() {
    private val late get() = intent.getIntExtra("late", 450)
    private val sessions = mutableListOf<MediaSession>()
    private lateinit var web: WebView

    private fun stands(playing: Boolean) = sessions.forEach {
        it.setPlaybackState(PlaybackState.Builder().setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE)
            .setState(if (playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED, 0, 1f).build())
    }

    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        repeat(intent.getIntExtra("players", 1)) { n ->
            sessions += MediaSession(this, "film $n").apply {
                setCallback(object : MediaSession.Callback() {
                    override fun onPause() { Log.i("AirhandLabPage", "asked pause"); web.evaluateJavascript("film.pause()", null) }
                    override fun onPlay() { Log.i("AirhandLabPage", "asked play"); web.evaluateJavascript("film.play()", null) }
                })
                isActive = true
            }
        }
        stands(playing = true)
        web = WebView(this).apply {
            settings.blockNetworkLoads = true
            settings.javaScriptEnabled = true
            settings.mediaPlaybackRequiresUserGesture = false
            webChromeClient = object : WebChromeClient() {
                override fun onConsoleMessage(said: ConsoleMessage) = true.also {
                    Log.i("AirhandLabPage", said.message())
                    if (late >= 0 && said.message() in listOf("film plays", "film paused")) postDelayed({ stands(said.message() == "film plays") }, late.toLong())
                }
            }
            loadDataWithBaseURL(null, PAGE, "text/html", "utf-8", null)
        }
        setContentView(FrameLayout(this).apply { setPadding(0, 160, 0, 80); addView(web, -1, -1) })
    }

    override fun onDestroy() { sessions.forEach { it.release() }; web.destroy(); super.onDestroy() }

    private companion object {
        const val PAGE = """<h1>Harbor news</h1><p>The ferry has a new bell.</p>
<div id=stage style='position:relative;height:40vh;background:#123'><video id=film muted playsinline style='width:100%;height:100%'></video>
<div id=buttons style='display:none;position:absolute;bottom:0'><button>Skip back 10 seconds</button><button id=turn>Pause</button><button>Full screen</button></div></div>
<p>Letters to the harbor are read on Sunday.</p><canvas id=c width=160 height=90 style='display:none'></canvas><script>
let n=0,timer;const pen=c.getContext('2d');setInterval(()=>{pen.fillStyle='hsl('+(n++*9%360)+' 60% 50%)';pen.fillRect(0,0,160,90)},100);
film.srcObject=c.captureStream(10);
film.onplay=()=>{turn.textContent='Pause';console.log('film plays')};film.onpause=()=>{turn.textContent='Play';console.log('film paused')};
turn.onclick=e=>{e.stopPropagation();film.paused?film.play():film.pause()};
stage.onclick=()=>{console.log('touched');if(film.paused)film.play();buttons.style.display='block';clearTimeout(timer);timer=setTimeout(()=>buttons.style.display='none',2000)};
film.play()</script>"""
    }
}
