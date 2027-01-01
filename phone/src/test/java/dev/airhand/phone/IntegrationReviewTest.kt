package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** Faults found where two features meet. */
class IntegrationReviewTest {
    // The Lab exceptions (any final action, any routine control) come from the package name alone. The personal
    // build is not a debug build, so another app installed as dev.airhand.lab would get them on the owner's phone.
    // Fails under :phone:testPersonalUnitTest; the debug suite cannot see it.
    @Test fun labExceptionsApplyOnlyInADebugBuild() {
        val bank = ScreenView("dev.airhand.lab", "Bank", listOf(
            ScreenItem(1, "heading", "Transfer"),
            ScreenItem(2, "button", "Confirm transfer USD 500", tappable = true)))
        if (!BuildConfig.DEBUG) {
            assertFalse(PostDelete.lab(bank))
        }
        // Only debug unit tests run here, so check by construction that the rule depends on a debug build too.
        val rule = AppSource.text(Allowed.LAB).lines().single { "fun lab(" in it }
        assertTrue(rule, "BuildConfig.DEBUG" in rule)
        // Every other place goes through that rule: none names the Lab package itself.
        val direct = AppSource.shipped.flatMap { file ->
            file.readLines().filter { "\"dev.airhand.lab\"" in it }.map { "${file.nameWithoutExtension}: ${it.trim()}" } }
        assertEquals(listOf("${Allowed.LAB}: const val LAB = \"dev.airhand.lab\""), direct)
    }
}
