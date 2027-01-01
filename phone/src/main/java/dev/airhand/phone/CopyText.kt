package dev.airhand.phone

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.SystemClock

/**
 * The clipboard. What Airhand copied stays known for a while, in memory only, so that a paste can be checked character for
 * character. What the owner copied by hand is never read: Android gives it only to the app that pastes it.
 */
internal object CopiedText {
    private const val KEPT_MS = 60 * 60_000L
    private var mine: String? = null
    private var at = 0L

    @Synchronized fun put(context: Context, text: String): Boolean = runCatching {
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(APP_NAME, text))
    }.isSuccess.also { ok -> if (ok) { mine = text; at = SystemClock.elapsedRealtime() } }

    /** What Airhand copied last. The owner may have copied something since: Android tells that to no app in the background. */
    @Synchronized fun mine(): String? = mine?.takeIf { SystemClock.elapsedRealtime() - at < KEPT_MS }
    /** For tests. */
    @Synchronized fun forget() { mine = null }
}

/** What the planner is told about a copy and a paste. Never the text itself, only its size and, for a copy, its first and last words. */
internal object CopyText {
    const val NO_TEXT = "Android gives no text here: the app hides it, or it stands in a picture. Nothing was copied. You can only read it from the picture, " +
        "and that may not be exact: say so and ask whether to copy it like that."
    const val PRIVATE = "$APP_NAME never copies from a private field."
    const val CHANGED = "The page changed while it was read, so the text is not certain. Nothing was copied. Look again."
    const val UNSURE = "That is only your reading of a picture. Tell the owner that it may not be exact and ask whether to copy it."
    const val EMPTY = "There is nothing to paste, or this field takes no paste. Nothing was changed."
    /** The app took the paste, or a new line was begun for it, but the text was not seen. A second paste could double it. */
    const val UNSEEN = "The pasted text does not show in the field: the clipboard may be empty, or the text comes late. Look at the field before you paste again."
    /** Behind the report when the field offered no paste of its own. */
    const val INSTEAD = " This field takes no paste, so $APP_NAME put in what it copied itself last. If the owner has copied something since, that is not it: say so."
    private const val OWN = "what the owner had copied by hand. In Finish say only that it is pasted, never a word of it."
    private const val ENDS = 5

    private fun count(n: Int) = "%,d character".format(java.util.Locale.ROOT, n) + if (n == 1) "" else "s"
    private val space = Regex("[\\s\\p{Z}]+")

    /** For the owner's progress line: no word of the text. */
    fun size(text: String) = "Copied ${count(text.length)} to the clipboard."

    fun copied(text: String, reading: Boolean = false): String {
        val words = text.split(space).filter { it.isNotEmpty() }
        fun few(some: List<String>) = some.joinToString(" ").let { if (it.length > 60) SessionThread.clip(it, 60) else it }
        val what = if (words.size <= 2 * ENDS) "“${few(words)}”" else "from “${few(words.take(ENDS))}” to “${few(words.takeLast(ENDS))}”"
        return "${size(text)} ${what.replaceFirstChar(Char::uppercase)}. " +
            (if (reading) "It is your reading of a picture: say in Finish that it may not be exact." else "Character for character as it stands there.") +
            " Do not copy it again."
    }

    /** Why the words that should name a range do not. */
    fun missed(miss: PageText.Miss): String {
        val which = if (miss.first) "The first words" else "The last words"
        val where = if (miss.first) "" else " after the first ones"
        return (if (miss.count == 0) "$which do not stand in the text$where." else "$which stand there ${miss.count} times$where.") +
            " Nothing was copied. " + if (miss.count == 0) "Take them exactly from the text; ReadText shows it." else "Name more of them, so that they stand there once."
    }

    /**
     * Compares the field after a paste. [before]: its text, [start] to [end] what was to be replaced, [now] its text now. [mine]: what
     * was copied, when the phone knows it. Null: nothing was pasted.
     */
    fun pasted(before: String, start: Int, end: Int, now: String, mine: String?): String? {
        val head = before.substring(0, start)
        val tail = before.substring(end)
        if (now.length < head.length + tail.length || !now.startsWith(head) || !now.endsWith(tail)) return if (now == before) null else
            "Something was pasted, but the field changed the text around it. Look at the field."
        val part = now.substring(head.length, now.length - tail.length)
        if (mine != null && part == mine) return "Pasted ${count(part.length)}. The field holds exactly the copied text" + (if (head.isEmpty() && tail.isEmpty()) "." else " beside what stood there.")
        if (part.isEmpty() || now == before) return null
        if (mine == null) return "Pasted ${count(part.length)}, $OWN"
        if (part.replace(space, " ").trim() == mine.replace(space, " ").trim())
            return "Pasted, but this field keeps no line breaks or spaces as they were: ${count(part.length)} instead of ${mine.length}. Say so if it matters."
        if (mine.startsWith(part)) return "Only the first ${count(part.length)} of ${mine.length} fit into this field. Tell the owner."
        return "Pasted ${count(part.length)}. It is not what you copied before, so it is $OWN"
    }
}
