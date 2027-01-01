package dev.airhand.phone

import android.widget.LinearLayout
import dev.airhand.screenAvailable

/** Remembered conversations, the newest first: open one, mark and delete some or all. Only the owner opens it from Setup. */
class ConversationsActivity : ListScreen() {
    override val name = "Saved conversations"
    override val marks = ListMarks("conversation")
    @Volatile private var saved: Map<String, ConversationArchive.Listed> = emptyMap()
    @Volatile private var broken = false
    /** The conversation shown as its own page, or null for the list. */
    private var opened: ConversationArchive.Listed? = null
    // The system back gesture on an opened conversation returns to the list, as its Back does.
    private val back = android.window.OnBackInvokedCallback { showList() }
    private val archive get() = phone.conversations
    /** Opened from a call's bubble in the chat: only that conversation, and Back returns to the chat. */
    private val only by lazy { intent.getLongExtra(ROW, -1).takeIf { it >= 0 } }

    override fun LinearLayout.notes() {
        // What this is stands beside the switch, on the page History.
        if (!phone.rememberConversations) label("Saving conversations is off. Nothing new is saved.", 14, quiet)
    }

    override fun read(): Found {
        var found = archive.list()
        // Just after an unlock the lock can still read as on for a moment.
        var tries = 0
        while (found == null && archive.unavailable in listOf(ConversationArchive.LOCKED, "locked") && tries++ < 4) {
            Thread.sleep(400)
            found = archive.list()
        }
        // Only what can never be opened again is offered for deletion unread. The typed chat lies in the same store.
        broken = found == null && archive.broken
        if (found == null) return if (archive.unavailable == ConversationArchive.LOCKED) Found(null, "Saved conversations were locked with the phone. Try again.", again = true)
            else if (broken) Found(null, "Saved conversations and the chat can’t be opened any more.", wipe = "Delete conversations and chat")
            else Found(null, "Saved conversations are unavailable at the moment.", again = true)
        saved = found.associateBy { it.id.toString() }
        return Found(found.map { ListLine(it.id.toString(), it.firstLine.ifBlank { "(no words kept)" }, ListDate.near(it.started, always = true, time = ::clock)) },
            "No conversations saved yet.")
    }

    override fun arrived(found: Found): Boolean {
        val one = only?.let { saved[it.toString()] } ?: return false
        if (opened == null) show(one)
        return true
    }

    /** Opened from the chat, the page can be there before it may read. */
    override fun onWindowFocusChanged(focus: Boolean) {
        super.onWindowFocusChanged(focus)
        if (focus && only != null && opened == null) load()
    }

    override fun open(line: ListLine) { saved[line.id]?.let(::show) }

    override fun ask(chosen: List<ListLine>, everything: Boolean) {
        val ids = chosen.map { it.id }
        if (broken) sheet("Delete all saved conversations and the whole chat?", "Everything you typed in the chat goes too. $STAYS", null, "Delete both", red) { delete(ids) { archive.deleteAll(chatToo = true) } }
        else if (everything) sheet("Delete all saved conversations?", STAYS, null, "Delete all", red) { delete(ids) { archive.deleteAll() } }
        else sheet(if (ids.size == 1) "Delete this conversation?" else "Delete ${ids.size} conversations?", if (ids.size == 1) chosen.single().name else STAYS, null, "Delete", red) {
            delete(ids) { archive.delete(ids.map { it.toLong() }) }
        }
    }

    private fun showList() {
        if (only != null) return finish()
        if (opened != null) onBackInvokedDispatcher.unregisterOnBackInvokedCallback(back)
        opened = null
        slide(deeper = false) { backToList() }
    }

    /**
     * An opened conversation is a page of its own, with Setup's Back at the top (and the back
     * gesture) returning to the list. The page scrolls the whole text; Delete sits below it and still asks first.
     * Nothing on it takes typing, so no keyboard opens.
     */
    private fun show(item: ConversationArchive.Listed) {
        if (!hasWindowFocus() || !screenAvailable()) return
        tell("")
        work {
            val lines = archive.read(item.id, ::clock)
            runOnUiThread {
                if (isDestroyed || opened != null || !screenAvailable()) return@runOnUiThread
                onBackInvokedDispatcher.registerOnBackInvokedCallback(
                    android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, back)
                opened = item
                leaveList()
                // From the chat it is the first page of this screen, which slides as a whole.
                if (only != null) page(item, lines) else slide(deeper = true) { page(item, lines) }
            }
        }
    }

    private fun page(item: ConversationArchive.Listed, lines: List<String>?) {
        setupPage("Conversation", ::showList).apply {
            label(dated(item.started), 14, quiet)
            gap(14)
            addView(card().apply {
                label(lines?.joinToString("\n\n") ?: "Couldn’t read this conversation.", 16,
                    if (lines == null) red else dark)
            }, -1, -2)
            gap(16)
            addView(action("Delete this conversation", raised, red) {
                if (!hasWindowFocus() || !screenAvailable()) return@action
                sheet("Delete this conversation?", item.firstLine, null, "Delete", red) { gone(item) }
            }, -1, -2)
        }
    }

    /** Deleted on its own page, which closes. The list shows the result. */
    private fun gone(item: ConversationArchive.Listed) {
        if (only == null) { showList(); return delete(listOf(item.id.toString())) { archive.delete(item.id) } }
        if (screenAvailable()) work { runCatching { archive.delete(item.id) }; runOnUiThread { finish() } }
    }

    internal companion object {
        /** A conversation's place in the store, for its page alone. */
        const val ROW = "conversation"
        private const val STAYS = "Saved facts in Memory stay unchanged."
    }
}
