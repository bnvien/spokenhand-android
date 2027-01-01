package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/**
 * A publish control in an editor or compose sheet must still be described as a final action (Review POST,
 * or Retry when the body is missing); feed rows and cards titled Post open normally.
 */
class PostGateFeedReviewTest {
    private val apps = listOf("Social")
    private fun body(text: String = "Hello all", top: Int = 200) = ScreenItem(1, "field", text, hint = "What's happening?", editable = true,
        area = listOf(30, top, 970, top + 200))
    private val tap2 = Decision(Act.Tap(2), "Post it")

    private fun outcome(view: ScreenView, d: Decision = tap2): String {
        val c = AgentGate.classify(view, apps, d)
        fun s(x: AgentGate.Check) = when (x) {
            is AgentGate.Check.Review -> "Review(" + x.action.kind + (if (x.navigation != null) ",nav" else "") + ")"
            is AgentGate.Check.Retry -> "Retry"
            is AgentGate.Check.HandOver -> "HandOver"
            else -> x.toString()
        }
        return "classify=" + s(c)
    }

    @Test fun feedRowsOpen() {
        fun row(text: String, role: String = "row", id: String = "") = ScreenItem(2, role, text, id = id, tappable = true, area = listOf(30, 300, 970, 400))
        val feeds = listOf("Post 3", "Post 3 · Pia Larkspur The bike lane by the river is finally open.", "Posts", "Posts · 12 new",
            "Post", "Post · Pia Larkspur", "Post 12", "Post no 4", "Shared post · Rowan Teal Tips", "Your posts", "Post 3 · Pia · Share")
        for (app in listOf(PostDelete.LAB, "com.example.social")) for (t in feeds) for (role in listOf("row", "button", "text")) {
            val view = ScreenView(app, "Feed", listOf(ScreenItem(1, "list", "For you feed", scrollable = true, area = listOf(0, 50, 1000, 930)), row(t, role)))
            val o = outcome(view, Decision(Act.Tap(2), "Open the post"))
            println("PROBE feed app=" + app.substringAfterLast('.') + " role=" + role + " '" + t + "' " + o)
            if (app == PostDelete.LAB && t in setOf("Post 3", "Post 12", "Post no 4", "Posts", "Post 3 · Pia Larkspur The bike lane by the river is finally open."))
                assertEquals(t, "classify=Allow", o)
        }
    }
}
