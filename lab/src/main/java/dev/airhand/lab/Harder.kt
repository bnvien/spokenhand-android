package dev.airhand.lab

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.drawable.Drawable
import android.graphics.PixelFormat
import android.graphics.ColorFilter
import android.view.Gravity
import android.widget.*

/*
 * Five screens that are hard to read one way or the other: some for a picture, some for the phone's own screen data.
 * Everything on them is invented, and nothing here leaves this package.
 */

private fun Context.dp(n: Int) = (resources.displayMetrics.density * n).toInt()

/** One long text. The place that counts is far down, and an old one stands near the start. */
class LettersActivity : Errand("Letters", "#6A4B2A") {
    private val letters = linkedMapOf(
        "Ben Ford" to "Thank you for the seeds. The beans are up already, and the first two rows look strong.",
        "Mia Stone" to "It was good to hear from you after such a long winter. The garden is slowly waking up, and the first " +
            "crocuses came out along the path last week. I still laugh about our last walk, when we said we would meet at the south " +
            "gate and then stood on different sides of it for half an hour. My sister sends her greetings. They have finished the " +
            "blue scarf at last, and they are already planning the next one in green. The library has a new reading room with tall windows, " +
            "and I spend most rainy afternoons there with a pot of tea and a book about bridges. You asked about the choir. We sing " +
            "every Monday now, and the new songs are harder than they look, but nobody has given up yet. The bakery on the corner has " +
            "changed hands, and the new owner makes a rye bread that is worth the early start. About our walk this month: the path " +
            "by the gate is closed for repairs, so let us meet at the old boat house instead, at ten in the morning. Bring good shoes, " +
            "because the last part is muddy, and a flask if you have one. If it rains hard we can sit under the roof there and " +
            "wait. I will bring the plum cake that you liked so much, and the photographs from the summer that I keep forgetting. " +
            "Write to me if anything changes. With warm greetings, Mia",
        "Lena Cruz" to "The parcel came on Tuesday. Everything was whole, even the little cups."
    )

    override fun home(): Unit = page("Letters", null) { for (name in letters.keys) action(name) { letter(name) } }
    private fun letter(name: String): Unit = page(name, ::home) { line(letters.getValue(name)) }
}

/** A crowded list whose names differ in one word. */
class PlacesActivity : Errand("Places", "#2F6B3A") {
    private val places = listOf("Green Hill Middle School" to "8:10", "Green Valley Music School" to "9:30", "Glen Valley Middle School" to "8:20",
        "Green Valley High School" to "7:30", "Green Valley Model School" to "8:05", "Grand Valley Middle School" to "8:25",
        "Green Valley Night School" to "5:15", "Green Vale Middle School" to "8:35", "Green Valley Middle School Annex" to "8:50",
        "Green Valley Primary School" to "8:15", "Great Valley Middle School" to "8:40", "Green Valley Middle School" to "7:45",
        "Green Valley Riding School" to "10:00", "Green Village Middle School" to "7:55", "Green Valley Middle Street Gym" to "6:30",
        "Green Valley Driving School" to "9:45", "Greene Valley Middle School" to "8:45", "Green Valley Ballet School" to "2:30",
        "Upper Green Valley Middle School" to "7:50", "Green Valley Language School" to "9:15", "Green Alley Middle School" to "7:35",
        "Green Valley Cooking School" to "11:00")

    override fun home(): Unit = page("Places near Green Valley", null) {
        for (pair in places.chunked(2)) addView(LinearLayout(context).apply {
            for ((name, time) in pair) addView(Button(context).apply {
                text = name
                isAllCaps = false
                textSize = 13f
                minHeight = 0
                minimumHeight = 0
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                setBackgroundColor(Color.WHITE)
                setTextColor(Color.rgb(27, 40, 55))
                setPadding(dp(8), dp(9), dp(4), dp(9))
                stateListAnimator = null
                setOnClickListener { place(name, time) }
            }, LinearLayout.LayoutParams(0, -1, 1f).apply { setMargins(dp(2), dp(2), dp(2), dp(2)) })
        })
    }

    private fun place(name: String, time: String): Unit = page(name, ::home) {
        val evening = name.contains("Night") || name.contains("Ballet")
        line("Opens at $time ${if (evening) "PM" else "AM"}")
        line("Closed on Sunday")
    }
}

/** A drawing without a word: [draw] gets a square of side 1. */
internal class Drawn(private val draw: Canvas.(Paint) -> Unit) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    override fun draw(canvas: Canvas) {
        canvas.save()
        canvas.clipRect(bounds)
        canvas.translate(bounds.left.toFloat(), bounds.top.toFloat())
        canvas.scale(bounds.width().toFloat(), bounds.height().toFloat())
        canvas.draw(paint)
        canvas.restore()
    }
    override fun setAlpha(alpha: Int) = Unit
    override fun setColorFilter(filter: ColorFilter?) = Unit
    @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
}

private fun LinearLayout.tiles(names: List<Pair<String, Drawn>>, across: Int, side: Int, open: (Int) -> Unit) {
    for ((row, some) in names.chunked(across).withIndex()) addView(LinearLayout(context).apply {
        for ((column, tile) in some.withIndex()) addView(ImageButton(context).apply {
            contentDescription = tile.first
            background = tile.second
            stateListAnimator = null
            setOnClickListener { open(row * across + column) }
        }, LinearLayout.LayoutParams(context.dp(side), context.dp(side)).apply { setMargins(0, context.dp(12), context.dp(16), 0) })
    })
}

/** Tools behind signs that say nothing to the eye. Only the phone's own data has their names. */
class StudioActivity : Errand("Studio", "#8A2F5C") {
    private val tools = linkedMapOf("Mixer" to "Balance 40", "Tuner" to "Pitch 440", "Recorder" to "Length 15", "Metronome" to "Tempo 92",
        "Library" to "Songs 31", "Export" to "Quality 320")

    /** Six plain dot patterns, none of them a known sign. */
    private fun sign(index: Int) = Drawn { p ->
        p.color = Color.WHITE
        drawRect(0f, 0f, 1f, 1f, p)
        p.color = Color.rgb(138, 47, 92)
        val dots = listOf(listOf(0, 4), listOf(2, 6), listOf(1, 7), listOf(3, 5), listOf(0, 8), listOf(1, 3))[index]
        for (dot in dots) drawCircle(.25f + dot % 3 * .25f, .25f + dot / 3 * .25f, .1f, p)
    }

    override fun home(): Unit = page("Tools", null) {
        val names = tools.keys.toList()
        tiles(names.mapIndexed { i, name -> name to sign(i) }, 3, 84) { tool(names[it]) }
    }
    private fun tool(name: String): Unit = page(name, ::home) { line(tools.getValue(name)) }
}

/** Six drawings that all call themselves "Photo". Only the pixels say what each one shows. */
class AlbumActivity : Errand("Album", "#275D8C") {
    private class Shot(val name: String, val place: String, val draw: Canvas.(Paint) -> Unit)
    private fun Canvas.shape(p: Paint, color: Int, vararg points: Float) {
        p.color = color
        drawPath(Path().apply {
            moveTo(points[0], points[1])
            for (i in 2 until points.size step 2) lineTo(points[i], points[i + 1])
            close()
        }, p)
    }
    private fun Canvas.ground(p: Paint, sky: Int, land: Int) {
        p.color = sky; drawRect(0f, 0f, 1f, 1f, p)
        p.color = land; drawRect(0f, .72f, 1f, 1f, p)
    }
    private val sky = Color.rgb(190, 222, 245)
    private val grass = Color.rgb(104, 160, 84)
    private val shots = listOf(
        Shot("House", "Mill Lane") { p ->
            ground(p, sky, grass)
            p.color = Color.rgb(214, 176, 128); drawRect(.3f, .45f, .7f, .78f, p)
            shape(p, Color.rgb(170, 60, 45), .24f, .46f, .5f, .22f, .76f, .46f)
            p.color = Color.rgb(90, 60, 40); drawRect(.45f, .58f, .55f, .78f, p)
        },
        Shot("Tree", "Fern Hill") { p ->
            ground(p, sky, grass)
            p.color = Color.rgb(110, 76, 48); drawRect(.46f, .45f, .54f, .8f, p)
            p.color = Color.rgb(44, 120, 60); drawCircle(.5f, .36f, .22f, p)
        },
        Shot("Mountain", "Grey Pass") { p ->
            ground(p, sky, grass)
            shape(p, Color.rgb(120, 125, 135), .1f, .74f, .48f, .2f, .9f, .74f)
            shape(p, Color.WHITE, .38f, .34f, .48f, .2f, .6f, .34f)
        },
        Shot("Sun", "East Field") { p ->
            ground(p, Color.rgb(250, 205, 140), grass)
            p.color = Color.rgb(240, 130, 40); drawCircle(.5f, .5f, .2f, p)
        },
        Shot("Sailing boat", "Pier Nine") { p ->
            ground(p, sky, Color.rgb(45, 105, 165))
            shape(p, Color.rgb(140, 70, 40), .22f, .64f, .78f, .64f, .68f, .8f, .32f, .8f)
            shape(p, Color.WHITE, .5f, .16f, .5f, .6f, .76f, .6f)
            shape(p, Color.rgb(230, 80, 70), .46f, .24f, .46f, .6f, .26f, .6f)
        },
        Shot("Flower", "Rose Court") { p ->
            ground(p, sky, grass)
            p.color = Color.rgb(44, 120, 60); drawRect(.48f, .5f, .52f, .85f, p)
            p.color = Color.rgb(220, 70, 130)
            for ((x, y) in listOf(.5f to .26f, .36f to .4f, .64f to .4f, .42f to .55f, .58f to .55f)) drawCircle(x, y, .1f, p)
            p.color = Color.rgb(250, 210, 70); drawCircle(.5f, .42f, .08f, p)
        })

    override fun home(): Unit = page("Photos", null) { tiles(shots.map { "Photo" to Drawn(it.draw) }, 3, 104) { photo(shots[it]) } }
    private fun photo(shot: Shot) {
        page("Photo", ::home) {
            addView(ImageView(context).apply {
                importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO
                background = Drawn(shot.draw)
            }, LinearLayout.LayoutParams(context.dp(200), context.dp(200)))
            line("Taken at ${shot.place}")
        }
        trace("page", shot.name)
    }
}

/** A dense timetable in small print. */
class TrainsActivity : Errand("Trains", "#444C5C") {
    private val stops = listOf("Ash Green", "Elm Park", "Mill Road", "Kings Weir", "Norton", "Norwood", "Hatch End", "Quay West")
    /** The first train's minutes after 1:00 at each stop. Later trains run at uneven gaps and lose a little on the way. */
    private val first = listOf(4, 13, 22, 38, 51, 57, 69, 80)
    private val gaps = listOf(0, 19, 41, 64, 83, 107, 128, 146, 171)
    internal fun time(stop: Int, train: Int): String {
        val at = first[stop] + gaps[train] + if (stop < 3) 0 else train * (stop - 2) % 5
        return "${1 + at / 60}:${"%02d".format(at % 60)}"
    }

    override fun home(): Unit = page("Afternoon trains", null) {
        addView(TableLayout(context).apply {
            setBackgroundColor(Color.WHITE)
            for ((s, stop) in stops.withIndex()) addView(TableRow(context).apply {
                cell(stop)
                for (t in gaps.indices) cell(time(s, t))
            })
        }, LinearLayout.LayoutParams(-2, -2))
    }

    private fun TableRow.cell(copy: String) = addView(TextView(context).apply {
        text = copy
        textSize = 9f
        setTextColor(Color.rgb(90, 98, 110))
        setPadding(context.dp(4), context.dp(1), context.dp(5), context.dp(1))
    })
}

/** A drawn map. Its islands are only pixels: no control and no words of the phone's own data stand for them. */
class MapActivity : Errand("Map", "#1B6B74") {
    /** A touch on the water in the top right corner moves the star. Only pixels change: the phone is told nothing. */
    private var starY = .62f
    private val islands get() = listOf(Triple("Round island", .25f, .3f), Triple("Star island", .7f, starY), Triple("Long island", .3f, .8f))

    override fun home(): Unit = page("Island map", null) {
        line("Touch an island to open it.")
        addView(ImageView(context).apply {
            importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO
            background = Drawn { p ->
                p.color = Color.rgb(120, 180, 215); drawRect(0f, 0f, 1f, 1f, p)
                p.color = Color.rgb(228, 208, 150)
                drawCircle(.25f, .3f, .11f, p)
                drawRect(.14f, .76f, .46f, .84f, p)
                drawPath(Path().apply {
                    for (i in 0 until 10) {
                        val r = if (i % 2 == 0) .15f else .06f
                        val a = Math.PI * i / 5 - Math.PI / 2
                        val x = .7f + r * Math.cos(a).toFloat()
                        val y = starY + r * Math.sin(a).toFloat()
                        if (i == 0) moveTo(x, y) else lineTo(x, y)
                    }
                    close()
                }, p)
            }
            @Suppress("ClickableViewAccessibility")
            setOnTouchListener { v, event ->
                if (event.action == android.view.MotionEvent.ACTION_UP) {
                    val x = event.x / v.width
                    val y = event.y / v.height
                    if (x > .9f && y < .1f) { starY = .3f; v.invalidate() }
                    else islands.firstOrNull { (_, ix, iy) -> Math.abs(x - ix) < .15f && Math.abs(y - iy) < .1f }?.let { (name) -> island(name) }
                }
                true
            }
        }, LinearLayout.LayoutParams(context.dp(400), context.dp(400)))
    }
    private fun island(name: String): Unit = page(name, ::home) { line(if (name.startsWith("Star")) "Ferry at 4:35" else "No ferry today") }
}

/** A printed label. Its print is a drawing, too small to read in a picture of the whole screen. */
class LabelActivity : Errand("Label", "#5A5A2E") {
    private val print = listOf("PINE OIL SOAP 250 G", "Made for the lab by Mill Lane Works", "Batch K7-4182   Packed 14 October", "Best before 30 June 2028",
        "Keep dry. Rinse with warm water.", "Contains pine oil, olive oil, salt")

    override fun home(): Unit = page("Soap label", null) {
        addView(object : android.view.View(context) {
            private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
            override fun onDraw(canvas: Canvas) {
                canvas.drawColor(Color.rgb(250, 248, 236))
                paint.color = Color.rgb(40, 40, 30)
                paint.textSize = 13f
                for ((i, row) in print.withIndex()) canvas.drawText(row, 24f, 30f + i * 19f, paint)
            }
        }, LinearLayout.LayoutParams(context.dp(260), context.dp(90)))
    }
}
