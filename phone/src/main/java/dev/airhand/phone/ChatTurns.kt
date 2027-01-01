package dev.airhand.phone

import java.util.concurrent.Executors
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

/**
 * The line of typed messages without an answer. They are answered one after the other. A message that comes while others
 * wait is first sorted ([ChatFollowUp]), and the running answer goes on meanwhile: a question of its own joins the line, a change
 * joins the request it changes and has that begin anew, and what takes a request back ends it at once. Whatever is not clear in time is
 * a question of its own. A request whose answer is ready can no longer be changed or taken back. A message that the owner deletes leaves
 * the line at once, and nothing begins until it is gone everywhere ([delete]).
 *
 * It knows neither Android nor a provider: [Host] stands for both.
 */
internal class ChatTurns(private val host: Host, private val limitMs: Long = CHECK_MS) {
    interface Host {
        /** The first message of a line that was empty: from here on the keys and the processor are held. Called inside the lock. */
        fun begin()
        /** Nothing is left to do. Called inside the lock. */
        fun rest()
        /** What the page shows as being answered: the message [key], or null. Called inside the lock. */
        fun show(key: String?)
        /** The permission for one check. Closing it ends the check. */
        fun window(): AccessWindow
        fun decide(open: List<List<ChatItem>>, incoming: ChatItem, permit: AccessWindow): ChatFollowUp.Verdict
        /** Makes the answer. On the thread of the line. Its result does not count once [Run.over]. */
        fun answer(run: Run): Outcome
        fun store(item: ChatItem): Boolean
        /** [reply] is stored. Its question can be deleted by now. */
        fun answered(reply: ChatItem, outcome: Outcome)
        /** [turn] was taken back with [by]. [asks]: [by] is a request too. */
        fun takenBack(turn: List<ChatItem>, by: ChatItem, asks: Boolean)
        /** The messages without an answer, kept for the case that the app is closed. See [entry]. */
        var unanswered: Set<String>
    }

    class Outcome(val kind: ChatItem.Kind, val text: String, val spoken: String? = null, val webAnswer: Boolean = false,
                  val private: Boolean = false, val stopped: Boolean = false, val pictures: List<ChatItem.Picture> = emptyList())

    /** One attempt at the answer to [messages]: a request, and what changed it since. */
    class Run(val messages: List<ChatItem>) {
        val newest get() = messages.last()
        /** Changed or taken back meanwhile. */
        @Volatile var over = false
            private set
        @Volatile var takenBack = false
            private set
        private var end: (() -> Unit)? = null
        /** [stop] ends the work, at once if it is over already. */
        fun onEnd(stop: () -> Unit) { if (synchronized(this) { end = stop; over }) stop() }
        internal fun drop(back: Boolean) { takenBack = back; over = true }
        internal fun end() { synchronized(this) { end }?.invoke() }
    }

    private class Turn(var messages: List<ChatItem>)
    /** Every request without an answer, the running one too, in the order in which they are answered. */
    private val line = ArrayList<Turn>()
    /** Messages whose meaning for the line is not known yet, the oldest first. */
    private val sorting = LinkedHashMap<String, ChatItem>()
    /** Decided, and being stored. */
    private val closing = HashSet<String>()
    /** Stored, and on their way here. */
    private val coming = HashSet<String>()
    private var running: Pair<Turn, Run>? = null
    /** From [Host.begin] to [Host.rest]. Nothing can be left to do a moment before the line lets go, and a message that comes then finds
     * the keys and the processor held. */
    private var held = false
    /** The check that is out: for which message, and which others it reads. */
    private class Asking(val key: String, val about: Set<String>, val window: AccessWindow)
    private var asking: Asking? = null
    /** Deleted by the owner. Nothing of them goes anywhere any more, whoever still holds them. */
    private val gone = HashSet<String>()
    /** Held while something about a message is written down, so that it is deleted before that or after it. Taken before this object's own lock. */
    private val writing = Any()

    private val runner = Executors.newSingleThreadExecutor { Thread(it, "airhand-chat") }
    private val sorter = Executors.newSingleThreadExecutor { Thread(it, "airhand-chat-words") }

    /** Messages that are being answered or wait for it. */
    @Synchronized fun busy(key: String) = key in coming || key in sorting || key in closing || line.any { turn -> turn.messages.any { it.key == key } }

    private fun idle() = line.isEmpty() && sorting.isEmpty() && closing.isEmpty() && running == null

    private fun left(messages: List<ChatItem>) = messages.filter { it.key !in gone }

    /** [messages] are stored and will be asked: a closed app must not forget them. */
    @Synchronized fun coming(messages: List<ChatItem>) {
        val left = left(messages).ifEmpty { return }
        left.forEach { coming += it.key }
        host.unanswered += entry(left)
    }

    /** The owner wants an answer to [messages] once more. False: it is being made already, so a second tap does not bring two. */
    @Synchronized fun again(messages: List<ChatItem>): Boolean {
        if (left(messages).isEmpty() || messages.any { busy(it.key) }) return false
        coming(messages)
        return true
    }

    @Synchronized fun deleted(key: String) = key in gone
    /** Does [block] unless the owner deleted the message [key]. What it writes is there before a deletion looks for it. */
    fun unlessDeleted(key: String, block: () -> Unit) = synchronized(this) { if (key !in gone) block() }
    /** No message is deleted in the middle of [block]. */
    fun <T> steady(block: () -> T): T = synchronized(writing, block)

    /**
     * The owner deletes the messages [keys]. They leave the line first: an answer that is being made to one of them ends, and what else was in
     * that request, or replies to one, begins anew without them. [anew]: so does the running answer, whatever it is about. Then [erase]
     * takes them out of the chat, and only then the next answer begins. If that fails they are asked again, each as a question of its own.
     */
    fun delete(keys: Set<String>, anew: Boolean = false, erase: () -> Boolean): Boolean = synchronized(writing) {
        var ended: Run? = null
        val out = ArrayList<ChatItem>()
        val check = synchronized(this) {
            gone += keys
            closing += keys
            keys.forEach { key -> sorting.remove(key)?.let(out::add) }
            for (turn in line.toList()) {
                val (off, left) = turn.messages.partition { it.key in keys }
                if (off.isEmpty() && left.none { it.quote?.key in keys } && !(anew && running?.first === turn)) continue
                out += off
                over(turn, back = false)?.let { ended = it }
                turn.messages = left
                if (left.isEmpty()) line -= turn
            }
            if (ended != null) host.show(line.firstOrNull()?.messages?.last()?.key)
            asking?.takeIf { check -> check.key in keys || check.about.any(keys::contains) }?.window
        }
        // Outside the lock: whoever waits for either may need it.
        check?.close()
        ended?.end()
        val done = runCatching(erase).getOrDefault(false)
        synchronized(this) {
            closing -= keys
            val touched = host.unanswered.filter { entry -> keys(entry).any(keys::contains) }.toSet()
            var next = host.unanswered - touched + touched.map { entry -> entry.split(' ').filter { it !in keys }.joinToString(" ") }.filter { it.isNotEmpty() }
            if (!done) {
                gone -= keys
                out.forEach { line += Turn(listOf(it)); next = next + it.key }
            }
            if (next != host.unanswered) host.unanswered = next
        }
        runner.execute(::work)
        done
    }

    /** The app was closed before [entry] had its answer. */
    @Synchronized fun lost(entry: String) = entry in host.unanswered && keys(entry).none(::busy)
    @Synchronized fun told(entry: String) { host.unanswered -= entry }

    /** A new message. [again]: the owner asked for the answer to a request once more, so its meaning is known. */
    fun ask(asked: List<ChatItem>, again: Boolean = false) {
        lateinit var item: ChatItem
        val sort = synchronized(this) {
            asked.forEach { coming -= it.key }
            val messages = left(asked).ifEmpty { return }
            item = messages.last()
            if (!held) { held = true; host.begin() }
            val alone = line.isEmpty() && sorting.isEmpty()
            if (alone || again) line += Turn(messages) else sorting[item.key] = item
            // One that waits behind another shows itself when its turn comes. Inside the lock, or it could show after its own answer.
            if (alone) host.show(item.key)
            !(alone || again)
        }
        if (sort) sorter.execute { sort(item) } else runner.execute(::work)
    }

    /** Does [block] unless [run] is over, so that nothing old is shown after something new. */
    fun during(run: Run, block: () -> Unit) = synchronized(this) { if (!run.over) block() }

    private fun sort(item: ChatItem) {
        while (true) {
            val (open, said) = synchronized(this) {
                if (item.key !in sorting) return
                line.toList().let { all -> all to all.map { it.messages } }
            }
            val verdict = if (open.isEmpty()) ChatFollowUp.NEXT else decide(said, item)
            // One it read was deleted meanwhile: that says nothing about the others.
            if (synchronized(this) { said.any { left(it).size < it.size } }) continue
            return settle(item, open, verdict)
        }
    }

    private fun decide(open: List<List<ChatItem>>, item: ChatItem): ChatFollowUp.Verdict {
        val window = host.window()
        val about = open.flatten().map { it.key }.toSet()
        synchronized(this) {
            if (item.key !in gone && about.none(gone::contains)) asking = Asking(item.key, about, window)
        }
        if (synchronized(this) { asking == null }) { window.close(); return ChatFollowUp.NEXT }
        val task = FutureTask { host.decide(open, item, window) }
        Thread(task, "airhand-chat-check").apply { isDaemon = true }.start()
        return try { task.get(limitMs, TimeUnit.MILLISECONDS) } catch (_: Exception) { ChatFollowUp.NEXT } finally {
            synchronized(this) { asking = null }
            window.close()
        }
    }

    /** [open]: the requests as the check saw them. */
    private fun settle(item: ChatItem, open: List<Turn>, verdict: ChatFollowUp.Verdict) {
        var ended: Run? = null
        val back = ArrayList<List<ChatItem>>()
        var asks = true
        synchronized(this) {
            // Its turn came before the check was through.
            if (sorting.remove(item.key) == null) return
            // What has its answer by now is past changing: then the message is a question of its own.
            val meant = verdict.of.mapNotNull { open.getOrNull(it - 1) }.filter { it in line }
            when {
                meant.isEmpty() -> line += Turn(listOf(item))
                verdict.kind == ChatFollowUp.Kind.CHANGE -> {
                    val turn = meant.last()
                    if (turn.messages.size >= MOST) line += Turn(listOf(item)) else {
                        val before = entry(turn.messages)
                        turn.messages += item
                        host.unanswered = host.unanswered - before - item.key + entry(turn.messages)
                        ended = over(turn, back = false)
                    }
                }
                verdict.kind == ChatFollowUp.Kind.TAKE_BACK || verdict.kind == ChatFollowUp.Kind.TAKE_BACK_AND_ASK -> {
                    asks = verdict.kind == ChatFollowUp.Kind.TAKE_BACK_AND_ASK
                    for (turn in meant) {
                        line -= turn
                        back += turn.messages
                        turn.messages.forEach { closing += it.key }
                        over(turn, back = true)?.let { ended = it }
                    }
                    if (asks) line += Turn(listOf(item)) else host.unanswered -= item.key
                }
                else -> line += Turn(listOf(item))
            }
            if (ended != null) host.show(line.firstOrNull()?.messages?.last()?.key)
        }
        ended?.end()
        for (turn in back) synchronized(writing) {
            // One that was deleted by now gets no mark.
            val left = synchronized(this) { left(turn) }
            // What could not be stored is told as unanswered when the app opens again.
            val stored = left.map { host.store(ChatItem.cancelled(it, System.currentTimeMillis())) }.all { it }
            if (left.isNotEmpty()) runCatching { host.takenBack(left, item, asks) }
            synchronized(this) {
                if (stored && left.isNotEmpty()) host.unanswered -= entry(left)
                turn.forEach { closing -= it.key }
            }
        }
        // Also when nothing was added: it notices that nothing is left.
        runner.execute(::work)
    }

    private fun over(turn: Turn, back: Boolean) = running?.takeIf { it.first === turn }?.second?.also { it.drop(back) }

    private fun work() {
        while (true) {
            var late: AccessWindow? = null
            val run = synchronized(this) {
                // Something is being taken back or deleted. The next answer begins once that is written down, and [settle] or [delete] calls again.
                if (closing.isNotEmpty()) return
                // Everything before it is answered, so it cannot be about any of that: no need to wait for the check.
                if (line.isEmpty()) sorting.values.firstOrNull()?.let {
                    sorting -= it.key
                    line += Turn(listOf(it))
                    late = asking?.takeIf { check -> check.key == it.key }?.window
                }
                val turn = line.firstOrNull()
                if (turn == null) { if (idle() && held) { held = false; host.show(null); host.rest() }; return }
                Run(turn.messages).also { running = turn to it }
            }
            late?.close()
            during(run) { host.show(run.newest.key) }
            val outcome = runCatching { host.answer(run) }.getOrElse { Outcome(ChatItem.Kind.FAILED, "I couldn’t continue.") }
            val reply = synchronized(writing) { finish(run, outcome) }
            if (reply != null) runCatching { host.answered(reply, outcome) }
        }
    }

    /** The answer is there. It counts unless its request was changed, taken back or deleted by now. Null: nothing new stands in the chat. */
    private fun finish(run: Run, outcome: Outcome): ChatItem? {
        val counts = synchronized(this) {
            val turn = checkNotNull(running).first
            running = null
            if (!run.over) { line -= turn; run.messages.forEach { closing += it.key } }
            !run.over
        }
        if (!counts) return null
        val reply = ChatItem(ChatItem.fresh(), System.currentTimeMillis(), outcome.kind, outcome.text, to = run.newest.key, webAnswer = outcome.webAnswer,
            also = run.messages.dropLast(1).map { it.key }, pictures = outcome.pictures, private = outcome.private)
        val stored = host.store(reply)
        synchronized(this) {
            if (stored) host.unanswered -= entry(run.messages)
            run.messages.forEach { closing -= it.key }
        }
        return reply.takeIf { stored }
    }

    companion object {
        /** A check that takes longer is not waited for. */
        const val CHECK_MS = 3_000L
        /** Messages one answer takes in: as many as the planner reads of one request ([AgentLoop]). */
        const val MOST = 5
        /** A request in the list of those without an answer: the newest message's key first, then those it changed. */
        fun entry(messages: List<ChatItem>) = messages.asReversed().joinToString(" ") { it.key }
        fun keys(entry: String) = entry.split(' ').asReversed()
        /** One of [items] is the answer to [entry], or says that there is none. Try again takes that away before it asks. */
        fun replied(entry: String, items: List<ChatItem>) = keys(entry).let { asked -> items.any { (it.kind == ChatItem.Kind.ANSWER || it.kind == ChatItem.Kind.FAILED) && it.to in asked } }
    }
}
