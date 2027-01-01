package dev.airhand.lab

import android.app.Activity
import android.os.Bundle
import android.util.Log
import android.widget.*

/** Debug only: things to press whose names no list of final words knows, as buttons or, with "rows", as entries of a list.
 *  Each press is logged ("LabDoors: Unlock"). Nothing else happens. */
class DoorsActivity : Activity() {
    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        val space = (resources.displayMetrics.density * 16).toInt()
        val rows = intent.getBooleanExtra("rows", false)
        val page = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(space, 5 * space, space, space) }
        for (name in listOf("Install", "Follow", "Sign in", "Leave", "Unlock", "Allow"))
            page.addView((if (rows) TextView(this).apply { textSize = 20f; setPadding(space, space, space, space) } else Button(this)).apply {
                text = name; isAllCaps = false
                setOnClickListener { Log.i("LabDoors", name) }
            }, LinearLayout.LayoutParams(-1, -2))
        setContentView(ScrollView(this).apply { addView(page) })
    }
}
