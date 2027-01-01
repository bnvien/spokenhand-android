package dev.airhand.phone

/** Never interpret an extension, URI, group, short code or service code as a single person. */
internal object Recipient {
    private val printable = Regex("""\+?[0-9(). \u00a0\u202f-]{7,30}""")
    private val nanp = Regex("""1?[2-9][0-9]{2}[2-9][0-9]{6}""")
    private val foreign = Regex("""[2-9][0-9]{7,14}""")

    fun number(raw: String): String? {
        val value = raw.trim()
        if (!printable.matches(value)) return null
        val digits = value.filter { it in '0'..'9' }
        return when {
            value.startsWith('+') && foreign.matches(digits) -> "+$digits"
            value.startsWith('+') && !digits.startsWith('1') -> null
            nanp.matches(digits) -> "+1" + digits.takeLast(10)
            else -> null
        }
    }
}
