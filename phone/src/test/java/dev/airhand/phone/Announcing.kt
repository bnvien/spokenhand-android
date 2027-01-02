package dev.airhand.phone

import org.junit.rules.ExternalResource

/** The English file with "announcements": true. The one line of the file is all it takes. */
internal fun announcingEnglish() = Language("en", EngineJson.read(java.io.File("src/main/resources/languages/en.json").readText())!! + ("announcements" to true))

/** English in which a final action is announced and a stop keeps it back, for everything that proves that way. The app asks first ([AskFirstTest]). */
internal class Announcing : ExternalResource() {
    override fun before() { Languages.now = announcingEnglish() }
    override fun after() { Languages.now = Languages.english }
}
