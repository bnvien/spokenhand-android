package dev.airhand.phone

import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * The files of the chat, sealed on the disk. Each has a key of its own, sealed by the phone's key store, and is sealed in pieces of
 * one megabyte, so that a large one never stands in the memory. They open only on an unlocked phone. Beside a file lie what it is and,
 * once it was read, its text, both sealed too. Until its message is sent a file is a draft.
 */
internal class ChatFiles(private val folder: File, private val sealer: Sealer, private val most: Long = FILES_BYTES) {
    private val drafts = File(folder, "drafts")
    private val known = HashMap<String, ChatItem.FileRef>()

    private fun place(id: String, end: String = ""): File? {
        if (!ChatItem.NAME.matches(id)) return null
        return listOf(folder, drafts).map { File(it, id + end) }.firstOrNull { it.isFile }
    }
    private fun all() = listOf(folder, drafts).flatMap { it.listFiles().orEmpty().filter(File::isFile) }
    /** Room for so many more bytes, here and on the phone. */
    fun room(bytes: Long) = all().sumOf { it.length() } + bytes <= most && (folder.takeIf { it.isDirectory } ?: folder.parentFile)?.usableSpace.let { it == null || it > 2 * bytes + SPARE }

    /** Seals what comes from [from] as a draft, and gives it to [also] as it is. Returns its id and size. It may come slowly from the web, so
     * nothing else waits for it. */
    fun add(from: InputStream, also: OutputStream): Pair<String, Long> {
        check(drafts.isDirectory || drafts.mkdirs())
        val id = ChatItem.fresh()
        val target = File(drafts, id)
        var size = 0L
        try {
            val key = ByteArray(32).also(SecureRandom()::nextBytes)
            java.io.FileOutputStream(target).use { raw ->
                val out = raw.buffered()
                val sealed = sealer.seal(key)
                out.write(byteArrayOf(FORM, (sealed.size shr 8).toByte(), sealed.size.toByte())); out.write(sealed)
                var now = from.readNBytes(PIECE)
                var n = 0
                while (true) {
                    size += now.size
                    if (size > MOST) throw FileRefused(FileRefusal.SIZE)
                    if (n % 8 == 0 && !room(8L * PIECE)) throw FileRefused(FileRefusal.ROOM)
                    also.write(now)
                    val next = if (now.size < PIECE) ByteArray(0) else from.readNBytes(PIECE)
                    out.write(piece(key, id, n++, last = next.isEmpty(), Cipher.ENCRYPT_MODE, now, 0, now.size))
                    if (next.isEmpty()) break
                    now = next
                }
                key.fill(0)
                out.flush(); raw.fd.sync()
            }
            if (size == 0L) throw FileRefused(FileRefusal.EMPTY)
            return id to size
        } catch (problem: Exception) { target.delete(); throw problem }
    }

    /** Each piece knows its place and whether it is the last, so none can be moved, left out or cut off. */
    private fun piece(key: ByteArray, id: String, n: Int, last: Boolean, way: Int, bytes: ByteArray, from: Int, count: Int): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        // The key seals this one file, so its pieces' numbers never come twice.
        cipher.init(way, SecretKeySpec(key, "AES"), GCMParameterSpec(128, java.nio.ByteBuffer.allocate(12).putInt(8, n).array()))
        cipher.updateAAD("$id/$n/$last".toByteArray())
        return cipher.doFinal(bytes, from, count)
    }

    /** Writes the file as it was to [to]. False: it is gone, damaged or the phone is locked. */
    fun open(id: String, to: OutputStream): Boolean = runCatching {
        checkNotNull(place(id)).inputStream().buffered().use { from ->
            require(from.read() == FORM.toInt())
            val key = sealer.open(from.readNBytes((from.read() shl 8) or from.read()))
            val whole = PIECE + 16
            var now = from.readNBytes(whole)
            var n = 0
            while (true) {
                val next = from.readNBytes(whole)
                to.write(piece(key, id, n++, last = next.isEmpty(), Cipher.DECRYPT_MODE, now, 0, now.size))
                if (next.isEmpty()) break
                now = next
            }
            key.fill(0)
        }
    }.isSuccess

    /** Notes what the file is. */
    @Synchronized fun about(ref: ChatItem.FileRef) {
        val at = checkNotNull(place(ref.id)).parentFile
        DurableFile.write(File(at, ref.id + ABOUT), sealer.seal(EngineJson.write(ref.map()).toByteArray()))
        known[ref.id] = ref
    }
    @Synchronized fun keepText(id: String, text: FileText) {
        val at = place(id)?.parentFile ?: return
        val sealed = sealer.seal(text.write())
        if (room(sealed.size.toLong())) DurableFile.write(File(at, id + TEXT), sealed)
    }
    fun text(id: String): FileText? = runCatching { FileText.read(sealer.open(checkNotNull(place(id, TEXT)).readBytes())) }.getOrNull()
    fun has(id: String) = place(id) != null
    /** The bytes it takes with its text, or null when it is gone. */
    fun size(id: String): Long? = place(id)?.let { at -> listOf("", ABOUT, TEXT).sumOf { File(at.parentFile, id + it).length() } }

    /** Its message is sent: from here on it stands in the chat. */
    @Synchronized fun sent(id: String) {
        // The file itself comes last: without it the others are swept.
        for (end in listOf(ABOUT, TEXT, "")) File(drafts, id + end).let { if (it.isFile) check(it.renameTo(File(folder, it.name))) }
    }

    /** Those of the chat, the newest first. Without a file it costs one look at an empty folder. */
    fun newest(count: Int): List<ChatItem.FileRef> = folder.listFiles { f -> f.isFile && f.name.endsWith(ABOUT) }.orEmpty().sortedByDescending { it.lastModified() }.take(count).mapNotNull { file ->
        val id = file.name.removeSuffix(ABOUT)
        synchronized(this) { known[id] } ?: runCatching { ChatItem.FileRef.read(checkNotNull(EngineJson.read(String(sealer.open(file.readBytes()))))) }.getOrNull()?.also { synchronized(this) { known[id] = it } }
    }

    @Synchronized fun remove(id: String) {
        if (!ChatItem.NAME.matches(id)) return
        for (at in listOf(folder, drafts)) for (end in listOf("", ABOUT, TEXT)) File(at, id + end).delete()
        known -= id
    }

    /** Taken out of the message bar. A file that was sent meanwhile stays. */
    @Synchronized fun removeDraft(id: String) { if (File(drafts, id).isFile) remove(id) }

    /** Files that no message names, and drafts that nobody has sent for an hour. */
    @Synchronized fun sweep(named: Set<String>, now: Long = System.currentTimeMillis()) {
        folder.listFiles().orEmpty().filter { it.isFile && it.name.substringBefore('.') !in named }.forEach { it.delete(); known -= it.name.substringBefore('.') }
        drafts.listFiles().orEmpty().filter { now - it.lastModified() > DRAFT_MS }.forEach { it.delete() }
    }

    companion object {
        /** All files of the chat together. */
        const val FILES_BYTES = 500_000_000L
        /** One file. */
        const val MOST = 50L * 1024 * 1024
        private const val PIECE = 1 shl 20
        private const val FORM: Byte = 1
        private const val SPARE = 100_000_000L
        private const val DRAFT_MS = 3_600_000L
        private const val ABOUT = ".about"
        private const val TEXT = ".text"
    }
}
