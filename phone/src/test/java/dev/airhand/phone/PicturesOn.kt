package dev.airhand.phone

import org.junit.rules.ExternalResource

/** For tests of the picture code kept for later. Pictures are off in every build; see PicturesTest. */
internal class PicturesOn : ExternalResource() {
    private var was = false
    override fun before() { was = Pictures.allowed; Pictures.allowed = true }
    override fun after() { Pictures.allowed = was }
}
