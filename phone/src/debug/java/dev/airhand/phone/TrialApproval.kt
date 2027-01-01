package dev.airhand.phone

/** The trial transports synthetic speech as text. No injected words count as keyboard confirmation. */
internal class TrialApproval(opening: String) {
    val approval = LiveApproval().apply { input(opening, typed = false, followUp = false) }

    /** A "then" turn begins after result(), when the phone is neither active nor asking. */
    fun followUp(words: String): LiveApproval {
        approval.input(words, typed = false, followUp = false)
        return approval
    }

    /** An answer or correction still belongs to the current request. */
    fun duringRequest(words: String) {
        approval.input(words, typed = false, followUp = true)
    }
}
