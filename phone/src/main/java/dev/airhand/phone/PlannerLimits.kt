package dev.airhand.phone

/**
 * What the planner cannot use right now, told before it plans, so it spends no step on an operation the phone
 * would refuse. It goes in the part of each call that already varies, never the cached instructions or the schema.
 * A passing disconnection is not listed: a read or reply waits for Android to reconnect the reader.
 */
internal object PlannerLimits {
    fun line(notices: Notices.Access, callsAllowed: Boolean): String = listOfNotNull(
        when (notices) {
            Notices.Access.OFF -> "Notifications are off in Setup"
            Notices.Access.NOT_GRANTED -> "Notifications have no access"
            else -> null
        }?.let { "$it: ReadNotifications, ReplyNotification, MarkNotificationRead and DismissNotification are refused; use the screen." },
        if (callsAllowed) null
        else "Direct calls are not allowed in Setup: a Request with the CALL action is refused; open the dial pad instead.",
    ).joinToString(" ")

    /**
     * What works now, so a refusal carried in the conversation from an earlier task (an older build, or before Setup
     * allowed it) is not taken for a current limit. Only what is allowed is said here; a
     * current limit is in [line].
     */
    fun available(callsAllowed: Boolean, volumes: String = ""): String = listOf(
        if (callsAllowed) "Direct calls work now: a Request with the CALL action places the call, whatever an earlier task was told." else "",
        volumes).filter { it.isNotEmpty() }.joinToString(" ")
}
