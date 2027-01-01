package dev.airhand.phone

import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.RectF
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * The two moments a photo of the chat is an ordinary file: while the camera app writes it, and while another app reads one the
 * owner shares. The same holds for a file that the owner opens or shares. All lie in the app's own cache, are lent by name to that one app, and are deleted afterwards. No other app can ask.
 */
class ChatPictures : ContentProvider() {
    override fun onCreate() = true
    /** [TAKEN], or the id of a photo or file with its name behind it. */
    private fun file(uri: Uri): File {
        val name = checkNotNull(uri.pathSegments.firstOrNull())
        require(name == TAKEN || ChatItem.NAME.matches(name))
        return File(folder(checkNotNull(context)), name)
    }
    private fun own(uri: Uri) = uri.pathSegments.size == 2
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        // Only the camera writes, and only its own picture.
        require(mode == "r" || uri.lastPathSegment == TAKEN)
        return ParcelFileDescriptor.open(file(uri), ParcelFileDescriptor.parseMode(mode))
    }
    override fun getType(uri: Uri) = if (own(uri)) type(uri.lastPathSegment.orEmpty()) else "image/jpeg"
    override fun query(uri: Uri, columns: Array<out String>?, where: String?, args: Array<out String>?, order: String?): Cursor {
        val names = (columns ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)).toList()
        return MatrixCursor(names.toTypedArray()).apply {
            addRow(names.map { when (it) { OpenableColumns.DISPLAY_NAME -> if (own(uri)) uri.lastPathSegment else "photo.jpg"; OpenableColumns.SIZE -> file(uri).length(); else -> null } })
        }
    }
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun update(uri: Uri, values: ContentValues?, where: String?, args: Array<out String>?) = 0
    override fun delete(uri: Uri, where: String?, args: Array<out String>?) = 0

    internal companion object {
        private const val TAKEN = "taken.jpg"
        private const val LENT_MS = 3_600_000L
        /** Smaller is an icon or a counter's dot, larger is a trap or a poster. */
        private const val LEAST = 80
        private const val WIDEST = 12_000
        private const val PIXELS = 40_000_000L
        private fun folder(context: Context) = File(context.cacheDir, "chat").apply { mkdirs() }
        private fun uri(context: Context, name: String) = Uri.parse("content://${context.packageName}.chatpictures/$name")

        fun target(context: Context) = uri(context, TAKEN)
        fun forget(context: Context) { File(folder(context), TAKEN).delete() }
        /** At the app's start: what a crash or a finished share left. Not a photo just taken: Android can close the app while the camera is
         * open, and starts it again for that photo. */
        fun sweep(context: Context) = sweep(folder(context), System.currentTimeMillis())
        internal fun sweep(folder: File, now: Long) { folder.listFiles().orEmpty().filter { it.name != TAKEN || now - it.lastModified() > LENT_MS }.forEach { it.delete() } }
        /** Each photo has an address of its own. An app that reads it later, when a message is sent, never finds another one there. */
        fun lendPhoto(context: Context, id: String, name: String, bytes: ByteArray): Uri? = lendFile(context, id, name) { it.write(bytes); true }

        /** A copy in the phone's gallery, album SpokenHand. True once it is there whole. */
        fun keep(context: Context, bytes: ByteArray): Boolean {
            val at = java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH.mm.ss", java.util.Locale.ROOT))
            val images = android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            val values = android.content.ContentValues().apply {
                put(android.provider.MediaStore.Images.Media.DISPLAY_NAME, "SpokenHand $at.jpg")
                put(android.provider.MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                put(android.provider.MediaStore.Images.Media.RELATIVE_PATH, "Pictures/SpokenHand")
                put(android.provider.MediaStore.Images.Media.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(images, values) ?: return false
            val whole = runCatching {
                checkNotNull(resolver.openOutputStream(uri)).use { it.write(bytes) }
                resolver.update(uri, android.content.ContentValues().apply { put(android.provider.MediaStore.Images.Media.IS_PENDING, 0) }, null, null) == 1
            }.getOrDefault(false)
            if (!whole) resolver.delete(uri, null, null)
            return whole
        }

        /** What other apps are told a file is: by its ending, as they expect it. */
        internal fun type(name: String): String {
            val end = name.substringAfterLast('.', "").lowercase()
            return FileKind.entries.firstOrNull { it.end == ".$end" }?.mime
                ?: when (end) { "csv" -> "text/csv"; "jpg" -> "image/jpeg"; else -> "text/plain" }
        }

        /** Lies here as it is until the next hour's lending or the app's next start, for the one app that is given the address. Null: it cannot be lent now, as on a phone
         * without room. Whoever asks says so. */
        fun lendFile(context: Context, id: String, name: String, write: (java.io.OutputStream) -> Boolean): Uri? {
            if (!lay(folder(context), id, System.currentTimeMillis(), write)) return null
            return Uri.parse("content://${context.packageName}.chatpictures/$id/${Uri.encode(name)}")
        }

        internal fun lay(folder: File, id: String, now: Long, write: (java.io.OutputStream) -> Boolean): Boolean {
            folder.listFiles().orEmpty().filter { ChatItem.NAME.matches(it.name) && now - it.lastModified() > LENT_MS }.forEach { it.delete() }
            val next = File(folder, "$id.new")
            return try { next.outputStream().use(write) && next.renameTo(File(folder, id)) } catch (_: java.io.IOException) { false } finally { next.delete() }
        }

        fun forgetLent(context: Context, id: String) { if (ChatItem.NAME.matches(id)) File(folder(context), id).delete() }

        /** Upright, without its place and other data, within the limits of a picture for the planner. */
        fun shrink(from: ContentResolver, uri: Uri): ByteArray {
            return written(decoded(ImageDecoder.createSource(from, uri), AgentBudget.IMAGE_EDGE))
        }

        /** At most [most] pixels at its longer side. */
        private fun decoded(source: ImageDecoder.Source, most: Int, check: (Int, Int) -> Unit = { _, _ -> }) = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            val (width, height) = info.size.width to info.size.height
            check(width, height)
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val edge = maxOf(width, height)
            if (edge > most) decoder.setTargetSize(maxOf(1, width * most / edge), maxOf(1, height * most / edge))
        }

        /** For a place that shows it no larger than that. Null: it cannot be opened. */
        fun small(bytes: ByteArray, most: Int): Bitmap? = runCatching { decoded(ImageDecoder.createSource(java.nio.ByteBuffer.wrap(bytes)), most) }.getOrNull()

        /** A photo of the chat as a planner gets it: as it is stored, or as large as the picture of a page when it is larger than any question may carry. */
        fun lent(bytes: ByteArray): ByteArray? {
            val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }.also { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, it) }
            return if (fits(size.outWidth, size.outHeight, bytes.size)) bytes else small(bytes, AgentBudget.CAPTURE_EDGE)?.let { written(it, best = 75) }
        }
        internal fun fits(width: Int, height: Int, bytes: Int) = maxOf(width, height) <= AgentBudget.IMAGE_EDGE && bytes <= AgentBudget.IMAGE_BYTES

        /** As a JPEG of at most [most] bytes. [parts]: how much of its size it may keep, the most first. [best]: the quality to begin with. */
        internal fun written(picture: Bitmap, most: Int = PersonalMemory.PHOTO_BYTES, parts: List<Float> = listOf(1f), best: Int = 88) = fitting(most, parts, best) { part, quality ->
            val small = if (part == 1f) picture else Bitmap.createScaledBitmap(picture, maxOf(1, (picture.width * part).toInt()), maxOf(1, (picture.height * part).toInt()), true)
            ByteArrayOutputStream().also { small.compress(Bitmap.CompressFormat.JPEG, quality, it) }.toByteArray().also { if (small !== picture) small.recycle() }
        }

        /** The first that fits: less quality before less size. */
        internal fun fitting(most: Int, parts: List<Float>, best: Int = 88, write: (Float, Int) -> ByteArray): ByteArray {
            for (part in parts) for (quality in listOf(88, 75, 60, 40)) if (quality <= best) write(part, quality).let { if (it.size <= most) return it }
            error("Too large")
        }

        /** A picture from the web, written anew as a photo of the owner is. Its size is known before any of it is decoded. */
        internal fun anew(from: ByteArray, most: Int): LoadedPicture? {
            val picture = decoded(ImageDecoder.createSource(java.nio.ByteBuffer.wrap(from)), most) { width, height ->
                require(minOf(width, height) >= LEAST && maxOf(width, height) <= WIDEST && width.toLong() * height <= PIXELS)
            }
            return LoadedPicture(written(onWhite(picture)), picture.width, picture.height)
        }

        /** A JPEG knows no transparency and would make it black. */
        private fun onWhite(picture: Bitmap) = if (!picture.hasAlpha()) picture else
            Bitmap.createBitmap(picture.width, picture.height, Bitmap.Config.ARGB_8888).also {
                Canvas(it).apply { drawColor(Color.WHITE); drawBitmap(picture, 0f, 0f, null) }
            }

        /** All of them in one picture with their numbers, for the planner. */
        internal fun sheet(pictures: List<LoadedPicture>): ByteArray {
            val across = if (pictures.size < 2) 1 else if (pictures.size <= 4) 2 else 3
            val side = if (across == 1) 512 else AgentBudget.IMAGE_EDGE / across
            val all = Bitmap.createBitmap(side * across, side * ((pictures.size + across - 1) / across), Bitmap.Config.ARGB_8888)
            val canvas = Canvas(all).apply { drawColor(Color.WHITE) }
            val ink = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            for ((i, p) in pictures.withIndex()) {
                val left = side * (i % across)
                val top = side * (i / across)
                val picture = checkNotNull(BitmapFactory.decodeByteArray(p.bytes, 0, p.bytes.size))
                val part = minOf((side - 12f) / picture.width, (side - 12f) / picture.height)
                val wide = picture.width * part
                val high = picture.height * part
                canvas.drawBitmap(picture, null, RectF(left + (side - wide) / 2, top + (side - high) / 2, left + (side + wide) / 2, top + (side + high) / 2), ink)
                ink.color = Color.BLACK
                canvas.drawRect(left.toFloat(), top.toFloat(), left + 44f, top + 44f, ink)
                ink.color = Color.WHITE
                ink.textSize = 34f
                ink.textAlign = Paint.Align.CENTER
                canvas.drawText("${i + 1}", left + 22f, top + 34f, ink)
            }
            return written(all)
        }
    }
}
