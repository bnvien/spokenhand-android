package dev.airhand.phone

import java.io.File
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Memory's sealed file, what is left of old routes, and names in a chat's list of people. */
class MemoryMergeReviewTest {
    @get:Rule val folder = TemporaryFolder()
    private val lan = SavedContact("lookup-lan", "Lan Nguyen", "+12025550132")
    private val messages = "com.google.android.apps.messaging"
    private val src = File("src/main/java/dev/airhand/phone")

    /** An earlier AesSealer, word for word, to check the stored format did not change. */
    private object OldAes {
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

    @Test fun aFileSealedBeforeTheMoveStillOpensAndTheKeyAndAadAreUnchanged() {
        val key = SecretKeySpec(ByteArray(32) { it.toByte() }, "AES")
        val aad = "dev.airhand.phone/personal-memory/v1".toByteArray()
        val plain = "facts".repeat(20).toByteArray()
        assertArrayEquals(plain, AesGcm.open(key, aad, OldAes.seal(key, aad, plain)))
        assertArrayEquals(plain, OldAes.open(key, aad, AesGcm.seal(key, aad, plain)))
        assertEquals("airhand.personal-memory.v1", DeviceSealer.alias(DeviceSealer.PERSONAL_MEMORY))
        val sealing = File(src, "Sealing.kt").readText()
        assertTrue(sealing.contains("(context.packageName + \"/\$purpose/v1\").toByteArray()"))
        assertTrue(sealing.contains("setUnlockedDeviceRequired(true)"))
        assertTrue(File(src, "MemoryContacts.kt").readText().contains("File(context.noBackupFilesDir, \"personal-memory.bin\")"))
    }

    @Test fun oldRoutesNeverTouchesTheMemoryFileOrKey() {
        val dir = folder.root
        val memory = File(dir, "personal-memory.bin").apply { writeBytes(byteArrayOf(1, 2)) }
        val pending = File(dir, "personal-memory.bin.new").apply { writeBytes(byteArrayOf(3)) }
        File(dir, OldRoutes.FILE).writeBytes(byteArrayOf(4))
        assertTrue(OldRoutes.wipeFiles(dir))
        assertTrue(memory.exists() && pending.exists())
        assertNotEquals(OldRoutes.KEY_ALIAS, DeviceSealer.alias(DeviceSealer.PERSONAL_MEMORY))
        assertEquals("airhand.shortcuts.v1", OldRoutes.KEY_ALIAS)
        val app = File(src, "PhoneApp.kt").readText()
        assertTrue(app.contains("OldRoutes.wipe(this, preferences)"))
        assertFalse(app.contains("shortcuts.bin"))
    }

    private fun line(text: String, y: Int, role: String = "TextView", desc: String = "", x: Int = 70) =
        RawNode(role, text = text, desc = desc, bounds = listOf(x, y, 800, y + 36))

    private fun chat(vararg extra: RawNode): ScreenView {
        val box = listOf(0, 0, 1000, 1000)
        val root = RawNode("FrameLayout", bounds = box, children = listOf(
            RawNode("TextView", text = lan.name, heading = true, bounds = listOf(70, 45, 800, 90)), *extra,
            RawNode("EditText", text = "", hint = "Text message", editable = true, bounds = listOf(70, 900, 800, 950)),
            RawNode("Button", text = "Send", clickable = true, bounds = listOf(820, 910, 980, 955))))
        return checkNotNull(ScreenReader.summarize(listOf(RawWindow("app", messages, "Messages", root, true, box, id = 21)),
            1000, 1000, { "Messages" }).first).view
    }
    private fun binds(v: ScreenView) = PersonalChat.opened(lan, messages, setOf("$messages#1"), v, v) != null

    @Test fun anotherPersonAnywhereRefusesAndOrdinaryChatsStillBind() {
        val refused = linkedMapOf(
            "avatar of another person" to chat(RawNode("ImageView", desc = "Mai Tran", bounds = listOf(10, 380, 60, 430))),
            "one-word sender above a bubble" to chat(line("Mai", 380), line("running late", 400)),
            "another person's chip" to chat(RawNode("Button", text = "Mai Tran", clickable = true, bounds = listOf(70, 120, 300, 160))),
            "two-word sender above a bubble" to chat(line("Mai Tran", 380), line("running late", 400)))
        val ordinary = linkedMapOf(
            "empty" to chat(),
            "sentences" to chat(line("See you at six", 400), line("Running late, sorry", 460), line("Delivered", 500)),
            "own avatar" to chat(RawNode("ImageView", desc = "Lan Nguyen", bounds = listOf(10, 380, 60, 430)), line("See you", 400)),
            "own first name above a bubble" to chat(line("Lan", 380), line("running late", 400)),
            "date header above a bubble" to chat(line("Today", 380), line("running late", 400)),
            "weekday header above a bubble" to chat(line("Thursday", 380), line("running late", 400)),
            "short reply then a bubble" to chat(line("Thanks", 380), line("see you", 400)))
        assertEquals(emptyList<String>(), refused.filterValues(::binds).keys.toList())
        assertEquals(emptyList<String>(), ordinary.filterNot { binds(it.value) }.keys.toList())
        // The safe direction: ordinary 1:1 shapes the hardening now refuses. Recorded, not asserted.
        val strict = linkedMapOf(
            "one-word reply over the next bubble" to chat(line("Awesome", 380), line("see you at six", 400)),
            "title-case greeting" to chat(line("Happy Birthday", 400)),
            "place name bubble" to chat(line("Space Needle", 400)),
            "a name mentioned with a colon" to chat(line("Mai: can you call her", 400)))
        println("PROBE|ordinary 1:1 now refused|" + strict.filterNot { binds(it.value) }.keys)
    }
}
