package dev.airhand.phone

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Seals bytes kept on the phone. */
internal interface Sealer {
    fun seal(plain: ByteArray): ByteArray
    fun open(sealed: ByteArray): ByteArray
}

/** Each store has a separate Android Keystore key, usable only while the phone is unlocked. */
internal class DeviceSealer private constructor(context: Context, purpose: String) : Sealer {
    private val alias = alias(purpose)
    private val aad = (context.packageName + "/$purpose/v1").toByteArray()

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setKeySize(256)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true)
            .setUnlockedDeviceRequired(true)
            .build())
        return generator.generateKey()
    }

    override fun seal(plain: ByteArray): ByteArray = AesGcm.seal(key(), aad, plain)
    override fun open(sealed: ByteArray): ByteArray = AesGcm.open(key(), aad, sealed)

    companion object {
        /** Personal memory's key: alias airhand.personal-memory.v1. Never the retired route key, which OldRoutes deletes. */
        const val PERSONAL_MEMORY = "personal-memory"

        /** The Keystore alias of a store's key. Personal memory's must stay airhand.personal-memory.v1 to open saved facts. */
        fun alias(purpose: String) = "airhand.$purpose.v1"

        fun personalMemory(context: Context): Sealer = DeviceSealer(context, PERSONAL_MEMORY)

        /** The key that seals remembered conversations' own data key: alias airhand.conversation-memory.v1. */
        fun conversationMemory(context: Context): Sealer = DeviceSealer(context, "conversation-memory")

        /** The photos of the chat: alias airhand.chat-photos.v1. */
        fun chatPhotos(context: Context): Sealer = DeviceSealer(context, "chat-photos")

        /** The maps of apps the owner had made: alias airhand.app-maps.v1. */
        fun appMaps(context: Context): Sealer = DeviceSealer(context, "app-maps")

        /** The files of the chat: alias airhand.chat-files.v1. It seals each file's own key. */
        fun chatFiles(context: Context): Sealer = DeviceSealer(context, "chat-files")
    }
}

/** AES-GCM with a fresh IV: version byte, 12-byte IV, then the sealed bytes. */
internal object AesGcm {
    fun seal(key: SecretKey, aad: ByteArray, plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        cipher.updateAAD(aad)
        val sealed = cipher.doFinal(plain)
        check(cipher.iv.size == 12)
        return byteArrayOf(1) + cipher.iv + sealed
    }

    fun open(key: SecretKey, aad: ByteArray, data: ByteArray): ByteArray {
        require(data.size > 29 && data[0].toInt() == 1)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, data, 1, 12))
        cipher.updateAAD(aad)
        return cipher.doFinal(data, 13, data.size - 13)
    }
}
