package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

class GoodbyeTest {
    @Test fun shortThanksPraiseAndClosingRemarksMayComeFirst() {
        for (text in listOf("Goodbye", "Okay, bye.", "Ah. Thanks a lot, nice work! Goodbye", "thanks a lot nice work goodbye",
            "Thanks a lot, nice work, goodbye.", "Great, that's all, bye.", "Perfect, thanks so much. Bye bye!",
            "That was great, thank you, bye for now.", "You did a great job. Goodbye!", "Thank you and goodbye.",
            "No thanks, that’s it. Hang up, please.", "You're the best, bye!", "Thanks for your help, goodbye.",
            "Well done. I'm done, goodbye.", "Goodbye, goodbye.")) assertTrue(text, Goodbye.closes(text))
    }

    @Test fun anythingElseIsNotAGoodbye() {
        for (text in listOf("", "Thanks a lot, nice work.", "Tell them goodbye", "Say goodbye to Sam", "Okay, say goodbye",
            "Text her thanks, bye", "Write nice work, goodbye", "Thanks, write nice work, goodbye", "Don't hang up",
            "Okay, don't hang up", "Nice work, don't. Hang up", "\"Thank you, goodbye\"", "“Nice work, goodbye”",
            "She said thank you, goodbye", "Reply: thanks, bye", "Thank you, goodbye is the title", "Goodbye?",
            "That's a great goodbye", "Nice goodbye!", "Thank you for the nice goodbye", "Thank you for this say goodbye",
            "Thanks for the goodbye", "And goodbye", "Nice work goodbye Sam", "Yes, goodbye", "Thank you. ".repeat(20) + "Bye"))
            assertFalse(text, Goodbye.closes(text))
    }

    @Test fun onlyWordsThatEndInAGoodbyeAreMentioned() {
        for (text in listOf("Tell them goodbye.", "Text her thanks, bye", "\"Goodbye\"", "Don't hang up!"))
            assertTrue(text, Goodbye.mentioned(text))
        for (text in listOf("Say goodbye to Sam", "Thank you", "Standby")) assertFalse(text, Goodbye.mentioned(text))
    }
}
