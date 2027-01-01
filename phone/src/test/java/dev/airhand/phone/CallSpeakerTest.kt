package dev.airhand.phone

import org.junit.Assert.assertEquals
import org.junit.Test

class CallSpeakerTest {
    private val calls = mutableListOf<String>()
    private var speaker: String? = "loudspeaker"
    private var accepts = true
    private fun route() = CallSpeaker({ speaker }, { calls += it; accepts }, { calls += "clear" }, { it() })

    @Test fun theLoudspeakerIsTheCallRouteOnlyWhileTheSessionIsOpen() {
        val route = route()
        route.update()
        route.update()
        route.close()
        route.close()
        route.update()
        assertEquals(listOf("loudspeaker", "clear"), calls)
    }

    @Test fun aHeadsetTakesOverAndTheLoudspeakerComesBack() {
        val route = route()
        route.update()
        speaker = null
        route.update()
        speaker = "loudspeaker"
        route.update()
        assertEquals(listOf("loudspeaker", "clear", "loudspeaker"), calls)
    }

    @Test fun withAHeadsetFromTheStartNothingIsTouched() {
        speaker = null
        val route = route()
        route.update()
        route.close()
        assertEquals(emptyList<String>(), calls)
    }

    @Test fun aRefusedRequestIsTriedAgainAndNotCleared() {
        accepts = false
        val route = route()
        route.update()
        route.update()
        route.close()
        assertEquals(listOf("loudspeaker", "loudspeaker"), calls)
    }

    // The voice's own track was made for the loudspeaker and stayed there after a headset was plugged in.
    @Test fun theVoiceIsToldOfEveryHeadsetThatComesOrGoes() {
        var follows = 0
        val route = CallSpeaker({ speaker }, { calls += it; accepts }, { calls += "clear" }, { it() }, voice = { follows++ })
        route.update()
        speaker = null
        route.update()
        speaker = "loudspeaker"
        route.update()
        assertEquals(3, follows)
        route.close()
        route.update()
        assertEquals(3, follows)
    }
}
