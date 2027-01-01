package dev.airhand.phone

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.PowerManager
import java.io.File

/**
 * The phone's lock as remembered conversations need it. Android's own "device locked" listener needs a permission only
 * system apps get, so the state is read at every use and the screen's broadcasts say when to look ([LockWatch]).
 *
 * Screen off is not locked: with a delay set, the phone locks later and tells no app. So with a lock code set the key
 * does not outlive a use while the screen is off, and each use asks the Keystore, which refuses once the phone is
 * locked. Without a lock code the phone never locks, and the key stays as it did.
 */
internal class DeviceLock(context: Context) : PhoneLock {
    private val guard = context.getSystemService(KeyguardManager::class.java)
    private val power = context.getSystemService(PowerManager::class.java)

    override fun locked() = runCatching { guard.isDeviceLocked }.getOrDefault(true)
    override fun keep() = keep(locked(), runCatching { power.isInteractive }.getOrDefault(false),
        runCatching { guard.isDeviceSecure }.getOrDefault(true))

    companion object {
        fun keep(locked: Boolean, screenOn: Boolean, code: Boolean) = !locked && (screenOn || !code)
    }
}

/**
 * Runs [changed] on [worker] when the screen goes on or off or the phone is unlocked, for the life of the process.
 * Not every device says that it was unlocked (the foldable lab doesn't), so while [again] holds it looks once a second.
 */
internal class LockWatch(private val worker: (() -> Unit) -> Unit, private val later: (Long, () -> Unit) -> Unit,
                         private val again: () -> Boolean, private val changed: () -> Unit) {
    private val looking = java.util.concurrent.atomic.AtomicBoolean()

    fun start(context: Context): BroadcastReceiver {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                // Held open until the key is gone, so the phone does not fall asleep in between.
                val pending = goAsync()
                signal { pending?.finish() }
            }
        }
        context.registerReceiver(receiver, IntentFilter(Intent.ACTION_SCREEN_OFF).apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }, Context.RECEIVER_NOT_EXPORTED)
        return receiver
    }

    fun signal(done: () -> Unit = {}) = worker { try { look() } finally { done() } }

    private fun look() {
        fun more() = runCatching(again).getOrDefault(false)
        // Asked before too: an unlock in between still gets its look.
        val before = more()
        runCatching(changed)
        if ((before || more()) && looking.compareAndSet(false, true))
            later(AGAIN_MS) { looking.set(false); look() }
    }

    companion object { const val AGAIN_MS = 1_000L }
}

/**
 * [Retractions] in one small file beside the database: a line per session, its key and entry numbers. Replaced whole at
 * every change, so a line is never half written. No store folder means no saved rows, and it never makes one.
 */
internal class RetractionFile(private val folder: File) : Retractions {
    private val file = File(folder, "conversations.retracted")

    @Synchronized override fun read(): Map<String, Set<Int>> {
        if (!file.exists()) return emptyMap()
        return file.readLines().mapNotNull { line ->
            val key = line.substringBefore(' ')
            val numbers = line.substringAfter(' ', "").split(',').mapNotNull { it.toIntOrNull() }.toSet()
            if (key.isEmpty() || numbers.isEmpty()) null else key to numbers
        }.groupBy({ it.first }, { it.second }).mapValues { it.value.flatten().toSet() }
    }

    @Synchronized override fun add(key: String, numbers: Set<Int>) {
        if (!folder.exists() || numbers.isEmpty()) return
        val all = LinkedHashMap(read())
        val before = all[key].orEmpty()
        if (before.containsAll(numbers)) return
        all[key] = before + numbers
        val next = File(folder, file.name + ".new")
        java.io.FileOutputStream(next).use { out ->
            out.write(all.entries.joinToString("") { (k, n) -> k + " " + n.sorted().joinToString(",") + "\n" }.toByteArray())
            out.fd.sync()
        }
        check(next.renameTo(file))
    }

    @Synchronized override fun clear() { file.delete() }
}
