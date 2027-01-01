package dev.airhand.phone

import android.content.Context
import android.content.pm.verify.domain.DomainVerificationManager
import android.content.pm.verify.domain.DomainVerificationUserState
import android.content.res.Resources

/**
 * What an installed app says about itself, read from the app and never from its screen: the texts it was built with, which are the
 * same for everybody, and the web hosts Android opens in it.
 */
internal object AppOwnWords {
    private val space = Regex("[\\s\\p{Z}]+")
    fun plain(words: CharSequence) = words.toString().replace(space, " ").trim()

    /** Every text of the app in the phone's language, as it stands on a control. One with a place for a value is left out: what is filled in there may be anybody's. */
    fun texts(context: Context, app: String): Set<String> {
        val from = context.createPackageContext(app, 0).resources
        return texts({ id -> from.typeName(id) }, { id -> try { from.getText(id) } catch (_: Resources.NotFoundException) { null } })
    }

    private fun Resources.typeName(id: Int) = try { getResourceTypeName(id) } catch (_: Resources.NotFoundException) { null }

    internal fun texts(type: (Int) -> String?, text: (Int) -> CharSequence?): Set<String> {
        val out = HashSet<String>()
        for (kind in 1..MOST_TYPES) {
            val first = OWN or (kind shl 16)
            // The first entries of a type can be missing in a build that was made smaller.
            if ((0 until FIRST).firstNotNullOfOrNull { type(first + it) } != "string") continue
            var missing = 0
            for (entry in 0..0xFFFF) {
                val words = text(first + entry)
                if (words == null) { if (++missing > GAP) break else continue }
                missing = 0
                if (words.length <= LONGEST && !value.containsMatchIn(words)) plain(words).takeIf { it.isNotEmpty() }?.let(out::add)
            }
        }
        return out
    }

    /**
     * A JavaScript app can keep its labels in the program instead of the resources that [texts] reads. Null if no bundle is found.
     * A short label can match by chance because strings can sit side by side in the bundle.
     */
    fun built(context: Context, app: String): ((String) -> Boolean)? = try {
        context.createPackageContext(app, 0).assets.open(PROGRAM).use { file -> file.readNBytes(MOST_PROGRAM + 1) }.takeIf { it.size <= MOST_PROGRAM }?.let(::built)
    } catch (_: java.io.IOException) { null }

    internal fun built(program: ByteArray): (String) -> Boolean {
        val known = HashMap<String, Boolean>()
        return { words -> known.getOrPut(words) { words.length >= 3 && (holds(program, words.toByteArray()) || words.any { it.code > 127 } && holds(program, words.toByteArray(Charsets.UTF_16LE))) } }
    }

    private fun holds(all: ByteArray, some: ByteArray): Boolean {
        val first = some[0]
        for (at in 0..all.size - some.size) if (all[at] == first && some.indices.all { all[at + it] == some[it] }) return true
        return false
    }

    /** Hosts Android itself has checked to belong to the app, and opens in it. Never one the owner or the app merely chose. */
    fun hosts(context: Context, app: String): Set<String> = try {
        val state = context.getSystemService(DomainVerificationManager::class.java).getDomainVerificationUserState(app)
        if (state == null || !state.isLinkHandlingAllowed) emptySet()
            else state.hostToStateMap.filterValues { it == DomainVerificationUserState.DOMAIN_STATE_VERIFIED }.keys.toSet()
    } catch (_: android.content.pm.PackageManager.NameNotFoundException) { emptySet() }

    /** Resources of the app itself, not of Android. */
    private const val OWN = 0x7F000000
    private const val PROGRAM = "index.android.bundle"
    private const val MOST_PROGRAM = 40_000_000
    private const val MOST_TYPES = 48
    private const val FIRST = 1_024
    /** Resource IDs within one type can have gaps of hundreds of unused numbers. */
    private const val GAP = 8_192
    /** A label on a control is short. */
    const val LONGEST = 60
    private val value = Regex("%(?:\\d+\\$)?[-#+ 0,(]*\\d*(?:\\.\\d+)?[a-zA-Z]|\\{[^}]*\\}")
}
