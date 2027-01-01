package dev.airhand.phone

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.spec.MGF1ParameterSpec
import java.security.spec.RSAKeyGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.spec.OAEPParameterSpec
import javax.crypto.spec.PSource
import javax.crypto.spec.SecretKeySpec

/**
 * Seals at any time, opens only on an unlocked phone. A fresh AES key seals the text, and the public half of a key pair
 * seals that key: version byte, length of the sealed key, the sealed key, then [AesGcm]'s bytes. Whoever has the public half can add
 * something and read nothing.
 */
internal class PairSeal(private val public: () -> PublicKey, private val private: () -> PrivateKey, private val aad: ByteArray) : Sealer {
    override fun seal(plain: ByteArray): ByteArray {
        val raw = ByteArray(32).also(SecureRandom()::nextBytes)
        try {
            val wrapped = Cipher.getInstance(WRAP).run { init(Cipher.ENCRYPT_MODE, public(), OAEP); doFinal(raw) }
            val body = AesGcm.seal(SecretKeySpec(raw, "AES"), aad, plain)
            return byteArrayOf(1, (wrapped.size shr 8).toByte(), wrapped.size.toByte()) + wrapped + body
        } finally { raw.fill(0) }
    }

    override fun open(sealed: ByteArray): ByteArray {
        require(sealed.size > 3 && sealed[0].toInt() == 1)
        val size = (sealed[1].toInt() and 0xff shl 8) or (sealed[2].toInt() and 0xff)
        require(size in 1 until sealed.size - 3)
        val raw = Cipher.getInstance(WRAP).run { init(Cipher.DECRYPT_MODE, private(), OAEP); doFinal(sealed, 3, size) }
        try { return AesGcm.open(SecretKeySpec(raw, "AES"), aad, sealed.copyOfRange(3 + size, sealed.size)) } finally { raw.fill(0) }
    }

    companion object {
        const val BITS = 3072
        private const val WRAP = "RSA/ECB/OAEPPadding"
        /** Android's key store takes SHA-1 for the mask, whatever the digest. The mask needs no collision resistance. */
        private val OAEP = OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA1, PSource.PSpecified.DEFAULT)
    }
}

/**
 * The key pair of the chat's outbox. The private half never leaves the Android key store, which uses it only while the phone is
 * unlocked. The public half is no secret: it lies beside the outbox as a file, so sealing asks the key store for nothing.
 */
internal class DevicePair(context: Context, private val folder: File) {
    private val alias = DeviceSealer.alias("chat-outbox")
    private val file = File(folder, "outbox.pub")
    private fun store() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    val seal: Sealer = PairSeal({ if (!file.isFile) prepare(); read(file.readBytes()) }, { checkNotNull(store().getKey(alias, null) as? PrivateKey) { "No key" } },
        (context.packageName + "/chat-outbox/v1").toByteArray())

    /** Makes the pair at first use. On an unlocked phone and off the main thread: before anything has to be sealed. */
    @Synchronized fun prepare() {
        val known = store().getCertificate(alias)?.publicKey ?: KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, "AndroidKeyStore").run {
            initialize(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_DECRYPT)
                .setAlgorithmParameterSpec(RSAKeyGenParameterSpec(PairSeal.BITS, RSAKeyGenParameterSpec.F4))
                .setDigests(KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_SHA1)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_RSA_OAEP)
                .setUnlockedDeviceRequired(true)
                .build())
            generateKeyPair().public
        }
        val bytes = known.encoded
        if (file.isFile && file.readBytes().contentEquals(bytes)) return
        check(folder.isDirectory || folder.mkdirs())
        DurableFile.write(file, bytes)
    }

    private fun read(bytes: ByteArray): PublicKey = KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(bytes))
}

/** A file that is whole and on the disk when [write] returns, also after an empty battery. */
internal object DurableFile {
    /** Puts a folder's own list of names on the disk. Only the phone can. */
    @Volatile var folder: (File) -> Unit = { dir ->
        val handle = android.system.Os.open(dir.path, android.system.OsConstants.O_RDONLY, 0)
        try { android.system.Os.fsync(handle) } finally { android.system.Os.close(handle) }
    }

    fun write(target: File, bytes: ByteArray) {
        val next = File(target.path + ".new")
        try {
            java.io.FileOutputStream(next).use { it.write(bytes); it.fd.sync() }
            check(next.renameTo(target))
            folder(checkNotNull(target.parentFile))
        } finally { next.delete() }
    }
}
