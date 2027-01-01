package dev.airhand.phone

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import dev.airhand.screenAvailable
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** One separate file and wrapping key per provider. OpenAI keeps the names used since version 0.1. A phone from before 1.0 may still hold
 * "-google" of an engine that is gone (docs/engines.md), so Google's key has another name. */
internal enum class KeySlot(val suffix: String, val provider: String, /** The most bytes it holds. */ val most: Int = 512) {
    OPENAI("", "OpenAI"), ANTHROPIC("-anthropic", "Anthropic"), GOOGLE("-gemini", "Google"),
    /** No key: the sign-in to the owner's ChatGPT subscription ([ChatGpt]). */
    CHATGPT("-chatgpt", "OpenAI", 24_000);

    companion object {
        /** Those with a field in Setup. */
        val keys = entries - CHATGPT
    }
}

/** The provider key is user input. Only the AES wrapping key lives in Android Keystore. */
internal class DeviceKey(private val context: Context, private val slot: KeySlot = KeySlot.OPENAI) {
    private val file = AtomicFile(File(context.noBackupFilesDir, "provider${slot.suffix}.bin"))
    // A stored key cannot be moved to another provider's file and then sent to the wrong company.
    private val aad = (context.packageName + "/provider${slot.suffix}/v1").toByteArray()
    private val alias = "airhand.wrap${slot.suffix}.v1"

    private fun store() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    private fun existing(): SecretKey? = store().getKey(alias, null) as? SecretKey
    private fun generate(): SecretKey {
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(KeyGenParameterSpec.Builder(alias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setKeySize(256)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true)
            .setUnlockedDeviceRequired(true)
            .build())
        return generator.generateKey()
    }

    val configured get() = file.baseFile.isFile
    private fun replaced() { (context.applicationContext as? PhoneApp)?.keyChanged(slot) }

    @Synchronized
    fun save(value: ByteArray) {
        try {
            check(context.screenAvailable())
            require(valid(value, slot))
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, existing() ?: generate())
            cipher.updateAAD(aad)
            val sealed = cipher.doFinal(value)
            check(cipher.iv.size == 12 && context.screenAvailable())
            val out = file.startWrite()
            try {
                out.write(1)
                out.write(cipher.iv)
                out.write(sealed)
                file.finishWrite(out)
                replaced()
            } catch (e: Exception) {
                file.failWrite(out)
                throw e
            }
        } finally {
            value.fill(0)
        }
    }

    /** Keep decrypted bytes only for construction of one authenticated HTTPS call. An open call lends the key it holds
     * ([OpenCall]), as the key store gives none out while the phone is locked. */
    fun authorize(permit: AccessWindow, attach: (ByteArray) -> Unit) {
        check(permit.active())
        val lent = (context.applicationContext as? PhoneApp)?.lend(slot) { key ->
            check(valid(key, slot) && permit.active())
            attach(key)
        } == true
        if (!lent) unseal { key ->
            check(permit.active())
            attach(key)
        }
    }

    /** Opens the stored key for the time of [use]. Only on an unlocked phone. */
    internal fun unseal(use: (ByteArray) -> Unit) {
        check(context.screenAvailable())
        val data = file.openRead().use { it.readNBytes(slot.most + 30) }
        check(data.size in 49..slot.most + 29 && data[0].toInt() == 1)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, checkNotNull(existing()), GCMParameterSpec(128, data, 1, 12))
        cipher.updateAAD(aad)
        val key = cipher.doFinal(data, 13, data.size - 13)
        try {
            check(valid(key, slot) && context.screenAvailable())
            use(key)
        } finally {
            key.fill(0)
        }
    }

    /** Erases only this app's local copy. The provider key is separately revocable by its owner. */
    @Synchronized
    fun forget() {
        check(context.screenAvailable())
        eraseStoredKey()
    }

    // Erasure needs no decryption. An owned ephemeral credential must also expire on screen-off.
    @Synchronized
    internal fun eraseStoredKey() {
        val keys = store()
        keys.deleteEntry(alias)
        file.delete()
        replaced()
        check(!configured && !keys.containsAlias(alias))
    }

    companion object {
        fun valid(value: ByteArray, slot: KeySlot = KeySlot.OPENAI): Boolean {
            if (value.size !in 20..slot.most || value.any { it !in 33..126 }) return false
            val text = String(value, Charsets.US_ASCII)
            fun plain(extra: String) = text.all { it.isLetterOrDigit() || it in extra }
            return when (slot) {
                KeySlot.OPENAI -> text.startsWith("sk-") && !text.startsWith("sk-ant-") && plain("-_")
                KeySlot.ANTHROPIC -> text.startsWith("sk-ant-") && plain("-_")
                // The kind of before May 2026, and the one that Google gives since.
                KeySlot.GOOGLE -> (text.startsWith("AIza") || text.startsWith("AQ.")) && plain("-_.")
                KeySlot.CHATGPT -> text.startsWith("{\"client\":")
            }
        }
    }
}
