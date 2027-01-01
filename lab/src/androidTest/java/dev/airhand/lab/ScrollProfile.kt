package dev.airhand.lab

import android.app.UiAutomation
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo as Node

/** Report counts and overlap only. The observer does not expose row text. */
internal object ScrollProfile {
    fun measure(observer: UiAutomation): String {
        require(Build.VERSION.SDK_INT >= 35)
        var previous = emptyList<Node>()
        var order = emptyList<Node>()
        val result = mutableListOf<String>()
        repeat(8) {
            observer.clearCache()
            var scroll: Node? = null
            val visible = mutableListOf<Node>()
            val leaves = mutableListOf<Node>()
            fun visit(n: Node) {
                if (n.packageName != "dev.airhand.lab") return
                if (n.childCount == 0) leaves += n
                if (n.isVisibleToUser) {
                    if (n.isScrollable) scroll = n
                    if (n.isClickable) visible += n
                }
                for (index in 0 until n.childCount) n.getChild(index)?.let(::visit)
            }
            visit(checkNotNull(observer.rootInActiveWindow))
            val container = checkNotNull(scroll)
            val forward = container.actionList.any { it.id == Node.ACTION_SCROLL_FORWARD }
            val backward = container.actionList.any { it.id == Node.ACTION_SCROLL_BACKWARD }
            val overlap = visible.intersect(previous.toSet()).size
            if (order.isEmpty()) order = leaves
            val current = leaves.indices.filter { leaves[it].isVisibleToUser }
            result.add("${visible.size}/$overlap/$forward/$backward " +
                "ordered=${order == leaves},${current.first()}..${current.last()} of ${leaves.size}," +
                "children=${container.childCount},granular=${container.isGranularScrollingSupported}")
            if (!forward) return result.joinToString(" ")
            previous = visible
            check(container.performAction(Node.ACTION_SCROLL_FORWARD, Bundle().apply {
                putFloat(Node.ACTION_ARGUMENT_SCROLL_AMOUNT_FLOAT, 0.6f)
            }))
            SystemClock.sleep(470)
        }
        error("No list end observed")
    }
}
