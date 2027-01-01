package dev.airhand.phone

import android.graphics.BitmapFactory

/** Every file, photo and picture from the web that the chat keeps, the largest first. What is deleted here leaves its message in the chat. */
class AttachmentsActivity : ListScreen() {
    override val name = "Attachments"
    override val marks = ListMarks("item")
    @Volatile private var kept: Map<String, ChatStore.Kept> = emptyMap()

    override fun read(): Found {
        val found = phone.chat.kept()?.sortedByDescending { it.size } ?: return Found(null, "Attachments can’t be read right now.", wait = true)
        kept = found.associateBy { it.id }
        return Found(found.map { ListLine(it.id, it.name, ListDate.day(it.at), it.size, when (it.sort) {
            ChatStore.Sort.FILE -> it.file!!.kind.label
            ChatStore.Sort.PHOTO -> KindSquare.PHOTO
            ChatStore.Sort.WEB -> KindSquare.WEB
        }) }, "No attachments kept.")
    }

    override fun open(line: ListLine) {
        val item = kept[line.id] ?: return
        tell("")
        work {
            if (item.file != null) return@work lend(item.file) { tell(it, bad = true) }
            val picture = phone.chat.photo(item.id)?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
            runOnUiThread { if (!isDestroyed) { if (picture != null) enlarge(picture, "Photo. Close") else tell("This photo can’t be opened.", bad = true) } }
        }
    }

    override fun ask(chosen: List<ListLine>, everything: Boolean) {
        val ids = chosen.map { it.id }
        sheet(if (ids.size == 1) "Delete this attachment?" else "Delete ${ids.size} attachments?", if (ids.size == 1) "Its message stays in the chat." else "Their messages stay in the chat.", null, "Delete", red) {
            delete(ids) { phone.chat.deleteKept(ids); true }
        }
    }
}
