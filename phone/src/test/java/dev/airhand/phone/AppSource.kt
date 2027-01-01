package dev.airhand.phone

import org.junit.Assert.assertEquals
import java.io.File

/**
 * The app's own source, for rules of the kind "only this place may do it". Every source set that goes into a build is
 * searched, also one added later, so a new file or folder cannot escape a rule. Tests and phone probes are not in it.
 */
internal object AppSource {
    private val phone = listOf(File("."), File("phone")).first { File(it, "src/main/AndroidManifest.xml").isFile }
    val files: List<File> = (File(phone, "src").listFiles()!!.filter { it.isDirectory && !it.name.contains("test", true) } + File(phone, "../shared"))
        .flatMap { root -> root.walkTopDown().filter { it.extension in setOf("kt", "java") }.toList() }
    /** Without the debug build's own source, which never reaches the owner's phone. */
    val shipped = files.filterNot { "/src/debug/" in it.path || "/shared/discovery/" in it.path }

    fun text(name: String) = files.single { it.nameWithoutExtension == name }.readText()
    /** The files, by name, in which [rule] is found. */
    fun where(rule: Regex) = files.filter { rule.containsMatchIn(it.readText()) }.map { it.nameWithoutExtension }.sorted()
    fun where(words: String) = where(Regex(Regex.escape(words)))
    /** [words] stand once in the app, in whatever file. */
    fun once(words: String) = assertEquals(words, 1, files.sumOf { it.readText().split(words).size - 1 })

    private val function = Regex("""(?m)^ {4}(?:(?:private|internal|override|protected) )*fun (?:[\w.]+\.)?(\w+)\(""")
    /** The class functions of [text] that contain [rule], once for each place. */
    fun callers(text: String, rule: Regex) = rule.findAll(text)
        .map { hit -> function.findAll(text).lastOrNull { it.range.first < hit.range.first }?.groupValues?.get(1) }.toList()
    fun body(text: String, name: String) = text.substringAfter("fun $name(", "").substringAfter("{\n").substringBefore("\n    }\n").trim()
        .also { check(it.isNotEmpty()) { "No function $name" } }
}

/** The places a safeguard allows, each named here only. Change one when its code moves. A second place needs a good reason. */
internal object Allowed {
    /** Asks Android for the pixels of the screen, and logs why there are none. */
    const val PICTURES = "PagePictures"
    /** Touches the screen with a gesture. */
    const val GESTURES = "PhoneHands"
    /** Writes to the clipboard, for the planner's Copy step. */
    const val CLIPBOARD = "CopyText"
    /** Gives the permit for a final action, after the spoken warning and the Stop window. */
    const val FINAL_PERMIT = "AgentExecutor"
    /** Sends a notification reply, after spending that permit. */
    const val NOTICE_REPLY = "NoticeReader"
    /** Asks for the camera, from its button. */
    const val CAMERA_ASK = "LiveOverlay"
    /** Names the lab app, whose exceptions hold only in a debug build. */
    const val LAB = "PostDelete"
    /** Shows a message of Android's own. Everything else goes under the icon. */
    val TOASTS = listOf("IconMessage", "SettingsActivity")
    /** Decide what may be done. They may never read earlier requests or the conversation. */
    val DECIDERS = listOf("AgentExecutor", "AgentGate", "LiveApproval", "LocalDraft", "SessionActions")
}
