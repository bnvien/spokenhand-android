package dev.airhand.phone

/** What the screen shows about a final action: its app, control, recipient or item, and the text in its fields. */
internal data class ActionFacts(
    val app: String, val kind: AgentGate.Kind, val control: String,
    val recipientOrItem: List<String>, val content: List<String>, val amount: List<String>,
    val recipientDetails: List<String> = emptyList(),
    val group: Boolean = false,
    val row: Boolean = false,
    val subject: List<String> = emptyList(),
    val rowId: String = "",
    val attachments: List<String> = emptyList(),
    /** At least one description or amount read from the screen has a missing suffix. */
    val partial: Boolean = false,
    /** Only for a Lab Notes replacement. */
    val previousText: String? = null
) {
    /** It reaches somebody whom the page names. */
    val toSomebody get() = kind == AgentGate.Kind.SEND || kind == AgentGate.Kind.CALL

    fun warning(): String {
        // A send button named "Send SMS" says nothing the words "About to send" do not already say.
        val namedControl = listOf(control).filter { it.contains(' ') && kind != AgentGate.Kind.OTHER &&
            !(kind == AgentGate.Kind.SEND && Route.words(it).startsWith("send")) }
        val fields = namedControl + recipientOrItem + recipientDetails + subject.map { "Subject $it" }
        // Audience and body are different facts even when their text is identical.
        val parts = if (kind == AgentGate.Kind.POST) fields + content + (amount - content.toSet())
            else (fields + content + amount).distinct()
        val details = (parts + attachments.map { "Attachment $it" }).joinToString(" · ") { "“$it”" }
        val action = when (kind) {
            AgentGate.Kind.SEND -> if (group) "send to a group" else "send"
            AgentGate.Kind.POST -> "post"
            AgentGate.Kind.CALL -> "call"
            AgentGate.Kind.BUY -> "purchase"
            AgentGate.Kind.DELETE -> "delete"
            AgentGate.Kind.REPLACE -> {
                val name = recipientOrItem.joinToString(", ")
                val value = content.joinToString("\n")
                return if (value.isEmpty()) "About to clear “$previousText” from “$name” in $app."
                else "About to replace “$previousText” with “$value” in “$name” in $app."
            }
            AgentGate.Kind.OTHER -> "use “$control”"
        }
        return "About to $action in $app" + (if (details.isEmpty()) "" else " — $details") + "."
    }
}
