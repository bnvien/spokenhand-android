package dev.airhand.phone

import java.util.IdentityHashMap

/**
 * What belongs to something that costs money, by the structure of the page alone. A price that stands by itself makes the card or the bar
 * around it one thing: "Add to cart" in a product's card, "Next" beside a total. Nothing in it is pressed, whatever it is called. Only the entry
 * itself may be opened as an example: the card as a whole, or the link that carries its heading. What stands beside a list of such cards or above them, as
 * the filters of a shop, is not part of any. In doubt it is.
 *
 * [main] marks the first page or a tab. A price in one message or offer protects the smallest group around it with a button, see [groups].
 * On other pages, where the user may order or pay, the whole page is protected.
 */
internal class MapCards(root: RawNode, private val main: Boolean = false) {
    private val up = IdentityHashMap<RawNode, RawNode>()
    private val priced = IdentityHashMap<RawNode, Boolean>()
    /** Where the amounts themselves stand. */
    private val amounts = mutableListOf<RawNode>()

    init { look(root, null) }

    /** [choice]: the control it stands on, if that says more than a price. "Up to \$20" is the name of a filter and prices nothing around it. */
    private fun look(n: RawNode, choice: RawNode?): Boolean {
        val on = choice ?: n.takeIf { acts(it) && button(it) || it.checkable }
            ?: n.takeIf { acts(it) && !whole(it) && says(it).let { s -> AgentGate.price(s) && bare(s).isNotEmpty() } && ScreenReader.walk(it).none { c -> c !== it && acts(c) } }
        // Also out of sight: a card is one when its price is just below the edge of the screen.
        var has = on == null && !n.silent && AgentGate.price(says(n))
        if (has) amounts += n
        for (c in n.children) { up[c] = n; if (look(c, on)) has = true }
        priced[n] = has
        return has
    }

    /** Part of a card or bar with a price, and not the way into it. */
    fun holds(n: RawNode): Boolean {
        val opens = !button(n) && !n.checkable
        // The tile itself. A price alone that can be pressed is a part of its card.
        if (priced[n] == true) return !(opens && ScreenReader.walk(n).any { it.visible && bare(says(it)).isNotEmpty() })
        var at = up[n]
        while (at != null) {
            if (priced[at] == true) return if (apart(at, n) || main && free(n)) false else !(opens && heads(n))
            at = up[at]
        }
        return false
    }

    /**
     * [around] is no card: it holds a whole list of priced entries, and [n] is none of them. It stands beside the list, or in it above the first
     * price, as the filters of a shop do. Between the entries or below one it is held: there a price and its button can be rows of their own.
     */
    private fun apart(around: RawNode, n: RawNode): Boolean {
        // [around] can itself be the only thing in a list, as the column of a page that scrolls.
        val lists = (ScreenReader.walk(around) + generateSequence(up[around]) { up[it] }.filter { entries(it) == around.children }).filter { list(it) }.map { it to entries(it) }.filter { (_, all) -> all.count { priced[it] == true } >= 2 }.toList()
        if (lists.isEmpty()) return false
        fun has(where: RawNode) = ScreenReader.walk(where).any { it === n }
        val within = lists.filter { has(it.first) }
        // A price beside the list and nearer to [n] than the list is a bar of its own.
        if (within.isEmpty()) return around.children.none { c -> priced[c] == true && has(c) && ScreenReader.walk(c).none { x -> lists.any { it.first === x } } }
        return within.all { (_, all) -> all.indexOfFirst(::has).let { it >= 0 && it < all.indexOfFirst { e -> priced[e] == true } } }
    }

    /** On a main page: in no group with an amount, and in no list of priced entries. */
    private fun free(n: RawNode) = generateSequence(n) { up[it] }.none { it in groups || list(it) && entries(it).count { e -> priced[e] == true } >= 2 }

    /**
     * What each amount belongs to: from it upwards the first thing that holds a button, or the tile that is pressed as a whole. A link beside it, such as the
     * name of the product, does not end the search, for the button of a card stands further out. Without any button it is the whole page.
     */
    private val groups: Set<RawNode> by lazy {
        java.util.Collections.newSetFromMap(IdentityHashMap<RawNode, Boolean>()).apply {
            for (amount in amounts) generateSequence(amount) { up[it] }.let { way ->
                add(way.firstOrNull { at -> acts(at) && whole(at) || ScreenReader.walk(at).any { it !== amount && presses(it) } } ?: way.last())
            }
        }
    }
    private fun presses(n: RawNode) = button(n) || n.checkable || acts(n) && n.web != "link" && !whole(n) && !heads(n)

    private fun list(n: RawNode) = ScreenReader.listing(n) || n.collection != null || n.web == "list" || n.role.contains("ListView") || n.role.contains("GridView") || n.role.contains("RecyclerView") || n.role == "ScrollView"
    /** The children, below wrappers that hold nothing else. */
    private fun entries(n: RawNode): List<RawNode> = n.children.let { if (it.size == 1) entries(it.single()) else it }
    private fun heads(n: RawNode) = ScreenReader.walk(n).any { it.heading || it.web == "heading" }
    private fun acts(n: RawNode) = n.clickable || n.longClickable
    private fun button(n: RawNode) = n.role.contains("Button") || n.web == "button"
    /** A tile that can be pressed as a whole holds texts of its own, the price among them. */
    private fun whole(n: RawNode) = n.children.count { it.visible } > 1
    private fun says(n: RawNode) = n.text.ifEmpty { n.desc }
    /** What is left of these words without amounts and signs. */
    private fun bare(words: String) = words.replace(Regex("\\p{Sc}|[\\d.,\\s–-]"), "")
}
