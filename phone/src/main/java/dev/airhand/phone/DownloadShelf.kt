package dev.airhand.phone

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.provider.MediaStore

/** Exports in Download/Airhand/, written and listed through MediaStore. The app sees only its own files there. */
internal class DownloadShelf(private val context: Context) : ExportShelf {
    companion object { const val FOLDER = "Download/Airhand/" }
    private val collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI

    override fun write(name: String, bytes: ByteArray, permitted: () -> Boolean): String? {
        if (!permitted()) return null
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            // Android adds an ending that does not fit the kind, so each name has its own.
            put(MediaStore.Downloads.MIME_TYPE, when {
                name.endsWith(SessionRecorder.PICTURE) -> "application/octet-stream"
                name.endsWith(SessionRecorder.TIMES_TEXT) -> "text/plain"
                else -> "application/json"
            })
            put(MediaStore.Downloads.RELATIVE_PATH, FOLDER)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = checkNotNull(resolver.insert(collection, values))
        try {
            checkNotNull(resolver.openOutputStream(uri)).use { it.write(bytes) }
            // Android keeps the staging row private until this final publish.
            if (!permitted()) {
                resolver.delete(uri, null, null)
                return null
            }
            check(resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null) == 1)
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
        ExportCleanup.schedule(context)
        return FOLDER + name
    }

    override fun mine(): List<Shelved> = context.contentResolver.query(collection,
        arrayOf(MediaStore.Downloads._ID, MediaStore.Downloads.DISPLAY_NAME, MediaStore.Downloads.DATE_ADDED),
        MediaStore.Downloads.RELATIVE_PATH + " = ?", arrayOf(FOLDER), null)?.use { cursor ->
        buildList {
            while (cursor.moveToNext()) add(Shelved(cursor.getLong(0), cursor.getString(1).orEmpty(), cursor.getLong(2) * 1000))
        }
    }.orEmpty()

    override fun delete(item: Shelved) {
        check(context.contentResolver.delete(ContentUris.withAppendedId(collection, item.id), null, null) == 1)
    }
}
