package dev.airhand.phone

import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SystemClock
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.FileInputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Reads the chat's files in a process of its own, which Android gives no rights at all: no network, no storage, none of the app's
 * data and keys. It gets one open file and gives back text or pictures. A file that breaks it or keeps it busy ends that process, not the app.
 */
class FileReader : Service() {
    private val door = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code == END) { Process.killProcess(Process.myPid()); return true }
            if (code != READ) return super.onTransact(code, data, reply, flags)
            val file = checkNotNull(data.readTypedObject(ParcelFileDescriptor.CREATOR))
            val out = checkNotNull(data.readTypedObject(ParcelFileDescriptor.CREATOR))
            val pages = data.createIntArray()
            val whole = data.readInt() == 1
            Thread({
                val said = try { answer(file, pages, whole) } catch (problem: FileRefused) { refusal(problem.why) } catch (_: Throwable) { refusal(FileRefusal.BROKEN) }
                runCatching { ParcelFileDescriptor.AutoCloseOutputStream(out).use { it.write(said) } }
                runCatching { file.close() }
            }, "airhand-file").start()
            return true
        }
    }
    override fun onBind(intent: Intent): IBinder = door

    private fun refusal(why: FileRefusal) = byteArrayOf(REFUSED, why.ordinal.toByte())

    /** [pages]: these as pictures. [whole]: the text of all pages. Neither: what it is, with the text of anything but a PDF. */
    private fun answer(file: ParcelFileDescriptor, pages: IntArray?, whole: Boolean): ByteArray {
        val source = OpenFile(file)
        if (source.size == 0L) throw FileRefused(FileRefusal.EMPTY)
        val head = source.bytes(0, minOf(source.size, 1_024L).toInt())
        fun starts(vararg marks: Int) = head.size >= marks.size && marks.indices.all { head[it].toInt() and 0xff == marks[it] }
        val pdf = String(head, Charsets.ISO_8859_1).contains("%PDF-")
        if (pdf) return pdf(file, pages, whole)
        val text = when {
            starts(0x50, 0x4B, 3, 4) || starts(0x50, 0x4B, 5, 6) -> OfficeFiles.read(source)
            starts(0xD0, 0xCF, 0x11, 0xE0) -> throw FileRefused(OfficeFiles.older(source))
            else -> {
                // Of a very large text the beginning, which ends with a whole line.
                val most = 4 * FileText.MOST_CHARS
                val bytes = source.bytes(0, minOf(source.size, most.toLong()).toInt())
                val words = PlainText.decode(if (bytes.size < source.size) bytes.copyOf(bytes.indexOfLast { it == '\n'.code.toByte() }.takeIf { it > 0 } ?: bytes.size) else bytes) ?: throw FileRefused(FileRefusal.KIND)
                PlainText.read(words).let { if (bytes.size < source.size) FileText(it.kind, it.parts, 0, cut = true) else it }
            }
        }
        return byteArrayOf(TEXT) + text.write()
    }

    private fun pdf(file: ParcelFileDescriptor, pages: IntArray?, whole: Boolean): ByteArray {
        val open = try { PdfRenderer(file.dup()) } catch (_: SecurityException) { throw FileRefused(FileRefusal.PASSWORD) } catch (_: Exception) { throw FileRefused(FileRefusal.BROKEN) }
        open.use { pdf ->
            if (pdf.pageCount == 0) throw FileRefused(FileRefusal.BROKEN)
            if (pages != null) return pictures(pdf, pages)
            if (!whole) {
                // The first page has to open. A damaged file often still has a number of pages.
                try { pdf.openPage(0).close() } catch (_: Exception) { throw FileRefused(FileRefusal.BROKEN) }
                return byteArrayOf(COUNT) + ByteArrayOutputStream().also { DataOutputStream(it).writeInt(pdf.pageCount) }.toByteArray()
            }
            val parts = ArrayList<FileText.Part>()
            var chars = 0
            val until = SystemClock.elapsedRealtime() + TEXT_MS
            while (parts.size < minOf(pdf.pageCount, PAGES) && chars < FileText.MOST_CHARS && SystemClock.elapsedRealtime() < until) {
                val n = parts.size
                val words = runCatching { pdf.openPage(n).use { page -> page.textContents.joinToString("\n") { it.text } } }.getOrDefault("")
                    .replace("\r\n", "\n").replace('\r', '\n').filter { it == '\n' || it == '\t' || !it.isISOControl() && it != '\uFFFE' }.trim()
                chars += words.length
                // A few letters beside a scan, such as a number the scanner put there, are no text of the page.
                parts += FileText.Part("page ${n + 1}", words, bare = words.count(Char::isLetterOrDigit) < LETTERS)
            }
            return byteArrayOf(TEXT) + FileText(FileKind.PDF, parts, pdf.pageCount, cut = parts.size < pdf.pageCount).write()
        }
    }

    private fun pictures(pdf: PdfRenderer, pages: IntArray): ByteArray {
        val out = ByteArrayOutputStream()
        DataOutputStream(out).use { to ->
            to.writeByte(PICTURES.toInt())
            for (n in pages.filter { it in 1..pdf.pageCount }.take(FilePages.PICTURES)) {
                val picture = runCatching { pdf.openPage(n - 1).use(::picture) }.getOrNull() ?: continue
                to.writeInt(n); to.writeInt(picture.size); to.write(picture)
            }
            to.writeInt(0)
        }
        return out.toByteArray()
    }

    private fun picture(page: PdfRenderer.Page): ByteArray {
        val part = EDGE.toFloat() / maxOf(page.width, page.height, 1)
        val all = Bitmap.createBitmap((page.width * part).toInt().coerceIn(1, EDGE), (page.height * part).toInt().coerceIn(1, EDGE), Bitmap.Config.ARGB_8888)
        all.eraseColor(Color.WHITE)
        page.render(all, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
        for (quality in listOf(85, 70, 55, 35, 15)) {
            val bytes = ByteArrayOutputStream().also { all.compress(Bitmap.CompressFormat.JPEG, quality, it) }.toByteArray()
            if (bytes.size <= AgentBudget.IMAGE_BYTES) return bytes
        }
        error("Too large")
    }

    private class OpenFile(private val file: ParcelFileDescriptor) : FileSource {
        private val channel = FileInputStream(file.fileDescriptor).channel
        override val size = channel.size()
        override fun read(at: Long, to: ByteArray, from: Int, count: Int) = channel.read(java.nio.ByteBuffer.wrap(to, from, count), at)
    }

    internal companion object {
        const val READ = IBinder.FIRST_CALL_TRANSACTION
        const val END = READ + 1
        const val REFUSED: Byte = 0
        const val TEXT: Byte = 1
        const val COUNT: Byte = 2
        const val PICTURES: Byte = 3
        /** The longer side of a page's picture: small print can be read, and it costs about as much as a screen. */
        private const val EDGE = 1_536
        private const val PAGES = 2_000
        private const val TEXT_MS = 45_000L
        private const val LETTERS = 20
    }
}

/** The app's side of [FileReader]. Every answer is checked: a hostile file may have taken that process over. */
internal class FileProcess(private val context: Context) {
    sealed interface Found
    class Words(val text: FileText) : Found
    class Pages(val count: Int) : Found

    fun look(file: ParcelFileDescriptor): Found = ask(file, null, false, LOOK_MS).let { said ->
        when (said[0]) {
            FileReader.TEXT -> Words(FileText.read(said.copyOfRange(1, said.size)))
            FileReader.COUNT -> Pages(DataInputStream(ByteArrayInputStream(said, 1, said.size - 1)).readInt().also { require(it in 1..1_000_000) })
            else -> throw FileRefused(FileRefusal.BROKEN)
        }
    }
    fun text(file: ParcelFileDescriptor): FileText = ask(file, null, true, TEXT_MS).let { said ->
        if (said[0] != FileReader.TEXT) throw FileRefused(FileRefusal.BROKEN)
        FileText.read(said.copyOfRange(1, said.size))
    }
    /** By their page's number. */
    fun pictures(file: ParcelFileDescriptor, pages: List<Int>): List<Pair<Int, ByteArray>> = ask(file, pages.toIntArray(), false, LOOK_MS).let { said ->
        if (said[0] != FileReader.PICTURES) throw FileRefused(FileRefusal.BROKEN)
        val from = DataInputStream(ByteArrayInputStream(said, 1, said.size - 1))
        val out = ArrayList<Pair<Int, ByteArray>>()
        while (out.size < FilePages.PICTURES) {
            val n = from.readInt()
            if (n == 0) break
            require(n in pages)
            val bytes = ByteArray(from.readInt().also { require(it in 4..AgentBudget.IMAGE_BYTES) }).also(from::readFully)
            require(bytes[0] == (-1).toByte() && bytes[1] == (-40).toByte())
            out += n to bytes
        }
        out
    }

    /** One question to a process that Android starts for it. It ends when nobody uses it. */
    private fun ask(file: ParcelFileDescriptor, pages: IntArray?, whole: Boolean, limitMs: Long): ByteArray {
        val there = CountDownLatch(1)
        var door: IBinder? = null
        val link = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, service: IBinder) { door = service; there.countDown() }
            override fun onServiceDisconnected(name: ComponentName) = Unit
        }
        val began = SystemClock.elapsedRealtime()
        // Its answers come on a thread of their own: the main one may be waiting for nothing.
        val worker = java.util.concurrent.Executors.newSingleThreadExecutor()
        check(context.bindService(Intent(context, FileReader::class.java), Context.BIND_AUTO_CREATE, worker, link))
        try {
            check(there.await(START_MS, TimeUnit.MILLISECONDS))
            val (read, write) = ParcelFileDescriptor.createPipe()
            val data = Parcel.obtain()
            try {
                data.writeTypedObject(file, 0); data.writeTypedObject(write, 0); data.writeIntArray(pages); data.writeInt(if (whole) 1 else 0)
                check(checkNotNull(door).transact(FileReader.READ, data, null, IBinder.FLAG_ONEWAY))
            } finally { data.recycle(); write.close() }
            val said = ByteArrayOutputStream()
            read.use { pipe ->
                val part = ByteArray(65_536)
                val wait = android.system.StructPollfd().apply { fd = pipe.fileDescriptor; events = (android.system.OsConstants.POLLIN or android.system.OsConstants.POLLHUP).toShort() }
                while (true) {
                    val left = began + limitMs - SystemClock.elapsedRealtime()
                    if (left <= 0 || android.system.Os.poll(arrayOf(wait), left.toInt()) == 0) {
                        val end = Parcel.obtain()
                        runCatching { door?.transact(FileReader.END, end, null, IBinder.FLAG_ONEWAY) }
                        end.recycle()
                        TimingLog.w("AirhandTiming", "File reading stopped reason=time")
                        throw FileRefused(FileRefusal.BROKEN)
                    }
                    val n = android.system.Os.read(pipe.fileDescriptor, part, 0, part.size)
                    if (n <= 0) break
                    said.write(part, 0, n)
                    if (said.size() > MOST) throw FileRefused(FileRefusal.BROKEN)
                }
            }
            val bytes = said.toByteArray()
            // Nothing: the process broke over the file.
            if (bytes.size < 2) throw FileRefused(FileRefusal.BROKEN)
            if (bytes[0] == FileReader.REFUSED) throw FileRefused(FileRefusal.entries.getOrElse(bytes[1].toInt()) { FileRefusal.BROKEN })
            return bytes
        } finally {
            runCatching { context.unbindService(link) }
            worker.shutdown()
        }
    }

    private companion object {
        const val START_MS = 10_000L
        const val LOOK_MS = 30_000L
        const val TEXT_MS = 60_000L
        const val MOST = 40_000_000
    }
}
