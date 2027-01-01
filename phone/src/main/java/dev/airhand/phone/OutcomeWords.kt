package dev.airhand.phone

internal enum class FeedbackKind(val words: String) {
    SUCCESS("Verified the unsent message draft."),
    ADDRESS("I verified the street address. It's on your screen."),
    AGENT_VISIBLE("The result is on screen."),
    AGENT_PAGE("The page is open. $APP_NAME cannot read it."),
    AGENT_POINT("I marked it on the screen."),
    AGENT_ASK("I need one detail. Check the screen."),
    AGENT_HANDOVER("I stopped before the next action. Please check the screen."),
    AGENT_FAILED("The task failed. Check the screen for details."),
    AGENT_UNVERIFIED("I couldn’t finish that step. Check the screen."),
    SENT("Sent."),
    SEND_STOPPED("Not sent."),
    SEND_FAILED("Not sent. Check the app before trying again."),
    SEND_PENDING("Still sending. Check the app."),
    SEND_UNKNOWN("I couldn’t confirm whether the message was sent. Check the app before trying again."),
    STOPPED("Stopped."),
    UNCERTAIN("The draft may already exist. Check Messages before trying again."),
    NETWORK("Check your internet connection and try again."),
    LIMIT("The request reached a usage limit."),
    CITY("Which city? Add it to your request, then try again."),
    PLACE("I couldn't confirm the place. Try the full name and city."),
    DETAILS("I couldn't verify the street address. Check the place details in Maps."),
    CATEGORY("I couldn't confirm a matching result. Try a specific place and city."),
    LOCATION("Turn on location and allow Google Maps to use it, then try again."),
    RECIPIENT("Choose a contact or enter one mobile number for the draft."),
    NUMBER("I couldn't confirm the phone number in Messages. Check the conversation."),
    EXISTING("There's already a draft. I left it untouched."),
    MESSAGES("Check that Google Messages is ready and the conversation is empty."),
    PRIVATE("Keep phone numbers, private addresses and secrets out of requests."),
    PRIVATE_PAGE(PrivateScreens.TOLD),
    UNPLACED_PAGE(PrivateScreens.UNPLACED_TOLD),
    INTENT("Do you want an address lookup or a draft text?"),
    BODY("What should the message say?"),
    COMMAND("I can look up a public address or prepare an unsent text. Ask without other actions."),
    SETUP("Check your API key in $APP_NAME setup."),
    FAILED("I stopped. Check the instructions on your screen.")
}

/** One current report, whether waiting for initialization or already queued with Android. */
internal class OutcomeSpeechState {
    /** [text] is [kind]'s fixed words, or a confirmed answer from [SpokenAnswer]. */
    data class Report(val id: String, val kind: FeedbackKind, val expires: Long, val text: String = kind.words)

    private var revision = 0L
    private var queued = false
    var current: Report? = null
        private set

    fun replace(kind: FeedbackKind, now: Long, answer: String? = null) {
        // An answer may take longer to say than a fixed phrase. It still ends with the screen or a touch.
        current = Report((++revision).toString(), kind, now + if (answer == null) MAX_AGE_MS else ANSWER_AGE_MS,
            answer ?: kind.words)
        queued = false
    }

    fun take(now: Long): Report? {
        val report = current ?: return null
        if (queued || now >= report.expires) return null
        queued = true
        return report
    }

    fun finish(id: String): Boolean {
        if (!queued || current?.id != id) return false
        clear()
        return true
    }

    fun clear() {
        current = null
        queued = false
    }

    companion object {
        private const val MAX_AGE_MS = 8_000L
        private const val ANSWER_AGE_MS = 20_000L
    }
}
