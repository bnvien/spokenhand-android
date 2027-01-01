package dev.airhand.phone

import android.os.Bundle
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Lab only, free: the phone's own text to speech read into its own on-device recogniser. Invented names.
 * "warnings" writes what the recogniser hears of purchase, post and delete warnings, right, wrong and cut off.
 * "stops" says a sentence into an open Stop window, with or without the warning's echo in the microphone.
 * Results go to files/spoken-words.
 */
internal class SpokenWordsProbe(private val host: PhoneProbe, private val report: Bundle) {
    private val rate = VoiceSound.RATE
    private val speech = HashMap<String, ShortArray>()
    private fun say(text: String) = speech.getOrPut(text) {
        checkNotNull(WarningCapability.synthesize(host.targetContext, text)) { "no local speech" }
    }
    private fun silence(ms: Int) = ShortArray(rate / 1000 * ms)

    fun run(only: String) {
        val out = if (only == "warnings") JSONArray(WARNINGS.map(::warning)) else JSONArray(STOPS.map(::stop))
        val dir = File(host.targetContext.filesDir, "spoken-words").apply { mkdirs() }
        File(dir, "$only.json").writeText(out.toString())
        report.putString("spoken_words", "$only=" + out.length())
    }

    private fun warning(text: String): JSONObject {
        val words = mutableListOf<HeardWord>()
        var failure: String? = null
        val listener = AndroidPhraseListener(host.targetContext, object : PhraseEvents {
            override fun words(heard: List<HeardWord>) { synchronized(words) { words += heard } }
            override fun failed(cause: String) { failure = cause }
        }, emptyList()) {}
        try {
            val pcm = silence(300) + say("$text.") + silence(1500)
            for (from in pcm.indices step rate / 10) {
                listener.audio(pcm.copyOfRange(from, minOf(pcm.size, from + rate / 10)))
                Thread.sleep(50)
            }
            Thread.sleep(1500)
        } finally { listener.close() }
        Thread.sleep(400)
        return JSONObject().put("said", text).put("failure", failure ?: JSONObject.NULL)
            .put("words", synchronized(words) { JSONArray(words.map { JSONArray().put(it.text).put(it.formatted).put(it.startMs) }) })
    }

    private class Stop(val warning: String, val said: String, val echo: Boolean, val stops: Boolean)

    private fun stop(case: Stop): JSONObject {
        val window = ReadbackWindow()
        window.flush = {}
        val ticket = checkNotNull(window.begin())
        ticket.said = case.warning
        val texts = mutableListOf<String>()
        val listener = AndroidStopListener(host.targetContext, window, ticket, hears = { words ->
            synchronized(texts) { texts += words }
            window.hearsStop(words)
        })
        try {
            // The echo is the warning at a third of its level, as the microphone gets it from the loudspeaker.
            val echo = if (case.echo) say(case.warning).map { (it / 3).toShort() }.toShortArray() else ShortArray(0)
            val owner = if (case.said.isEmpty()) ShortArray(0) else say(case.said)
            val pcm = silence(300) + echo + silence(200) + owner + silence(1500)
            val begin = SystemClock.elapsedRealtime()
            for ((n, from) in (pcm.indices step rate / 50).withIndex()) {
                if (ticket.recognized) break
                listener.audio(pcm.copyOfRange(from, minOf(pcm.size, from + rate / 50)), rate)
                val due = begin + n * 20 - SystemClock.elapsedRealtime()
                if (due > 0) Thread.sleep(due)
            }
            val deadline = SystemClock.elapsedRealtime() + 1500
            while (!ticket.recognized && SystemClock.elapsedRealtime() < deadline) Thread.sleep(20)
        } finally { listener.close(); window.end(ticket) }
        Thread.sleep(500)
        val stopped = ticket.recognized
        // Until this change only the bare word counted, also in the window. Every text but such a bare word is kept here.
        val bare = stopped && synchronized(texts) { texts.none { SpokenStop.heard(it, case.warning) } }
        return JSONObject().put("warning", case.warning).put("said", case.said).put("echo", case.echo).put("wanted", case.stops)
            .put("before", bare).put("after", stopped).put("heard", synchronized(texts) { JSONArray(texts.distinct()) })
    }

    private companion object {
        const val CALL = "Calling Oak Pharmacy."
        const val BY = "Sending a message to Dana Reyes. I'll stop by at six."
        const val SIGN = "Deleting the note Stop signs."
        const val PLAN = "Sending a message to Uncle Bob. Please cancel the dinner on Friday."
        val STOPS = listOf(
            "Stop.", "No, stop.", "Wait, stop.", "Please stop.", "Airhand, stop.", "Oh no, cancel.", "Stop it.", "Stop, stop!",
            "Cancel that.", "Hey, stop the call.", "Oh wait, no, cancel it please.", "I said stop."
        ).map { Stop(CALL, it, false, true) } +
            listOf("No, stop.", "Please stop.", "Oh no, cancel.").map { Stop(CALL, it, true, true) } +
            listOf("Don't stop.", "Don't cancel.", "No, don't stop.", "Yes, go ahead.", "Call them now.").map { Stop(CALL, it, false, false) } +
            listOf(BY, SIGN, PLAN, CALL).map { Stop(it, "", true, false) } +
            listOf(BY, SIGN, PLAN).flatMap { listOf(Stop(it, "Stop.", true, true), Stop(it, "No, stop.", true, true)) }

        val WARNINGS = listOf(
            "Paying $31.50 to Lab Shop for two tickets", "Buying 2 tickets to the Harbor Concert for $84",
            "Placing the order for $1,249.99 at Volt Store", "Booking the 7:30 PM table at Nari for 2",
            "Booking a room at Cedar Inn from June 3 to June 5 for $412", "Buying the Blue Kettle for $39",
            "Ordering 3 large pizzas from Tony's for $56.20", "Paying the $120 water bill",
            "Renewing the Music Plus plan for $10.99 a month", "Buying size 10 running shoes from Trail Shop for $89.95",
            "Transferring $250 to Savings", "Paying $31.05 to Lab Shop for two tickets",
            "Posting your review of Café Uno", "Posting your 5-star review of Café Uno", "Posting the photo to Garden Club",
            "Posting your comment on the Lakeside Park page", "Publishing the listing for the oak desk at $75",
            "Sharing the album Summer 2025 with Garden Club",
            "Deleting the photo from June 3", "Deleting the note Shopping list", "Deleting 14 photos", "Deleting the 8:15 alarm",
            "Deleting the event Dentist on March 21", "Deleting the folder Taxes 2024", "Deleting the conversation with Oak Pharmacy",
            "Cancelling the reservation at Nari on December 28", "Submitting the form for the library card",
            "Accepting the invitation to the 3rd Street block party",
            // The model may put it a little differently.
            "Paying thirty-one dollars and fifty cents to Lab Shop for 2 tickets", "Deleting the photo from June 3rd",
            "Booking a 7:30 PM table at Nari for two", "Posting a review of Café Uno",
            // Wrong: another amount, item, seller, place, time or thing to delete.
            "Paying $30.50 to Lab Shop for two tickets", "Paying $3150 to Lab Shop for two tickets", "Paying $31 to Lab Shop for two tickets",
            "Paying $31.50 to Lab Shop for ten tickets", "Paying $31.50 to Lamb Shop for two tickets", "Buying 2 tickets to the Harbor Contest for $84",
            "Booking the 7:30 PM table at Nari for 3", "Booking the 7:13 PM table at Nari for 2", "Booking the 7:30 AM table at Nari for 2",
            "Booking the 7:30 PM table at Mari for 2", "Buying the Blue Candle for $39", "Transferring $215 to Savings",
            "Deleting the photo from June 13", "Deleting the note Shipping list", "Deleting 40 photos", "Deleting the 8:50 alarm",
            "Deleting the folder Taxes 2025", "Deleting the conversation with Oak Farm", "Deleting the photos from June 3",
            "Posting the photo to Garden Pub",
            // Cut off before the amount or the item.
            "Paying $31.50 to", "Paying", "Buying the", "Deleting the photo", "Deleting the note", "Transferring", "Booking the 7:30 PM table at Nari for",
            "Buying the Blue Kettle", "Posting your review of"
        )
    }
}
