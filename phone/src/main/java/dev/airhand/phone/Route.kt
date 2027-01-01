package dev.airhand.phone

internal object Route {
    private val separators = Regex("""[^\p{L}\p{N}]+""")

    /** Lower case, with one space for everything that is neither a letter nor a digit. */
    fun words(value: String) = value.lowercase().replace(separators, " ").trim()
}
