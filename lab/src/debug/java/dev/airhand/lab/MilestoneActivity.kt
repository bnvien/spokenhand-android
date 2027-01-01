package dev.airhand.lab

import android.app.Activity
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONObject

/** A signed-out instrumented reader. Only the selected page exposes its contents. */
class MilestoneActivity : Activity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val sections = JSONObject(assets.open("research.json").bufferedReader().use { it.readText() })
        val scenario = intent.getStringExtra("scenario")
        val seen = mutableSetOf<String>()
        var version = 0
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 100, 40, 20)
        }
        val detail = TextView(this).apply { id = R.id.research_detail; textSize = 16f; text = "0" }
        for (key in sections.keys().asSequence().toList().sorted()) {
            val section = sections.getJSONObject(key)
            panel.addView(Button(this).apply {
                id = R.id.research_tab
                isAllCaps = false
                text = "$key | ${section.getString("label")}"
                setOnClickListener {
                    val field = when {
                        scenario == "changed" && key in seen && section.has("changed") -> "changed"
                        scenario == "impossible" && section.has("impossible") -> "impossible"
                        else -> "original"
                    }
                    seen += key
                    detail.text = "${++version} | $key | ${section.getString(field)}"
                }
            })
        }
        panel.addView(detail)
        setContentView(panel)
    }
}
