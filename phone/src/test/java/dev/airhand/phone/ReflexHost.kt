package dev.airhand.phone

/** Offline stdio bridge for the Mac replay. No device, provider credentials or execution path. */
internal object ReflexHost {
    @JvmStatic fun main(args: Array<String>) {
        println("ready")
        generateSequence(::readLine).forEach { line ->
            val data = ScreenJson.parse(line) as Map<*, *>
            val screen = ScreenJson.readView(data["view"] as String)
            val words = data["words"] as String
            val action = Reflexes.decide(words, screen, emptyList())?.act
            println(if (action is Act.Tap) action.ref else 0)
        }
    }
}
