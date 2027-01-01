package dev.airhand.phone

import java.security.MessageDigest

/** A single executor's evidence of a direct SMS launch. Never a planner action, a
 * stored fact, or a way to promote a chat found by navigating a list. */
internal class PersonalChat private constructor(
    private val contact: SavedContact,
    private val app: String,
    private val label: String,
    private val window: String,
    private val conversation: ByteArray
) {
    @Volatile private var lost = false

    fun revoke() { lost = true }

    // Window events can catch Back and re-entry between two tree reads.
    fun paneChanged(id: Int) {
        if (window == "$app#$id") revoke()
    }

    fun focusedWindow(id: Int?) {
        if (id == null || window != "$app#$id") revoke()
    }

    fun matches(view: ScreenView, person: SavedContact = contact): Boolean {
        if (lost) return false
        if (person != contact || view.app != app || view.appName != label || view.window != window ||
            !AgentGate.savedConversation(view, contact, openedByNumber = true) ||
            !conversation.contentEquals(signature(view))) revoke()
        return !lost
    }

    companion object {
        /** Only Hands can supply launch evidence. Reject a stale window even
         * when the default SMS app was already showing the requested name. */
        fun opened(contact: SavedContact, smsApp: String, previous: Set<String>,
                   first: ScreenView, settled: ScreenView): PersonalChat? {
            if (smsApp.isBlank() || first.app != smsApp || !first.window.startsWith("$smsApp#") ||
                first.window.substringAfterLast('#').toIntOrNull()?.let { it >= 0 } != true ||
                first.window in previous || !Hands.sameApproval(first, settled) ||
                !AgentGate.savedConversation(first, contact, openedByNumber = true)) return null
            return PersonalChat(contact, smsApp, first.appName, first.window, signature(first))
                .takeIf { it.matches(settled) }
        }

        // Focusing and filling the composer can move rows and change its buttons.
        // Keep the chat labels, including folded authors, and the editor's identity.
        private fun signature(view: ScreenView): ByteArray {
            val rows = view.items.filterNot {
                it.role == "button" || view.app == UiFrame.MESSAGES && it.tappable && !it.editable &&
                    it.id in setOf("ComposeRowIcon:Gallery", "Compose:Draft:Send")
            }.map {
                listOf(it.role, it.id, it.viewId, it.rowInfo?.id, it.fullHint,
                    if (it.editable) "" else it.text, if (it.editable) "" else it.fullLabel)
            }
            return MessageDigest.getInstance("SHA-256").digest(EngineJson.write(rows).toByteArray())
        }
    }
}
