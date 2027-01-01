package dev.airhand.phone

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.ContactsContract.CommonDataKinds.Phone
import java.io.File

internal fun memoryBook(context: Context, enabled: () -> Boolean) =
    PersonalMemory(File(context.noBackupFilesDir, "personal-memory.bin"),
        DeviceSealer.personalMemory(context), enabled) { name ->
        if (context.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED)
            null
        else context.contentResolver.query(Phone.CONTENT_URI,
            arrayOf(Phone.LOOKUP_KEY, Phone.DISPLAY_NAME, Phone.NORMALIZED_NUMBER, Phone.NUMBER),
            Phone.DISPLAY_NAME + " LIKE ? OR " + Phone.DISPLAY_NAME + " LIKE ?",
            arrayOf(name, "$name %"), null)?.use { cursor ->
            val candidates = mutableSetOf<SavedContact>()
            while (cursor.moveToNext()) {
                val label = cursor.getString(1) ?: continue
                if (!label.equals(name, true) && (' ' in name || !label.startsWith("$name ", true))) continue
                val key = cursor.getString(0).orEmpty()
                val number = Recipient.number(cursor.getString(2) ?: cursor.getString(3).orEmpty()).orEmpty()
                candidates += SavedContact(key, label, number)
                if (candidates.size > 1) break
            }
            candidates.toList()
        }
    }
