package dev.airhand.phone

/** One synthetic phrase per stdin line, one TSV row in the same order. No phone or provider. */
internal object ShortcutScore {
    private fun label(act: Act?) = when (act) {
        is Act.Scroll -> "SCROLL_${act.direction}"
        Act.Home -> "HOME"
        Act.Back -> "BACK"
        else -> "-"
    }

    @JvmStatic fun main(args: Array<String>) {
        val page = ScreenView("fixture", "Feed", emptyList(), frame = FrameStamp(1, intArrayOf(1)))
        println("line\tquick\texact\tlegacyDirect\tclassifier\tcombinedDirect\tcombined")
        generateSequence(::readLine).forEachIndexed { i, words ->
            val exact = Reflexes.decide(words, page, emptyList())?.act
            val scroll = Reflexes.scrollOnly(words)
            val previous = scroll?.takeIf { "scroll" in Route.words(words).split(' ') }
                ?.let { Act.Scroll(null, it) } ?: Reflexes.navigationOnly(words, page, emptyList())?.act
            val candidate = Reflexes.settled(words, page, emptyList())?.act
            val direct = Reflexes.directScroll(words, page, scroll)?.let { Act.Scroll(null, it) }
                ?: Reflexes.navigationOnly(words, page, emptyList())?.act ?: candidate
            println(listOf(i + 1, Reflexes.quick(words), label(exact), label(previous),
                label(candidate), label(direct), label(exact ?: direct)).joinToString("\t"))
        }
    }
}
