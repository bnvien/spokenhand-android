package dev.airhand.phone

import android.content.Intent
import java.security.MessageDigest

/** Lab only: invented things of every kind, many of them, and a hash of all that the owner sees, to compare before an export and after an import. */
internal object DataLab {
    private const val DAY = 86_400_000L

    fun run(phone: PhoneApp, what: String, words: String) {
        when (what) {
            "data-open" -> phone.startActivity(Intent(phone, DataActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            "data-seed" -> later { seed(phone) }
            // So many calls, messages with a photo of about 100 KB each, and memories.
            "data-many" -> later { words.split(' ').map(String::toInt).let { (calls, photos) -> many(phone, calls, photos) } }
            "data-sum" -> later { sum(phone) }
        }
    }

    private fun later(work: () -> Unit) { kotlin.concurrent.thread { runCatching(work).onFailure { CallLab.log("data failed ${it.javaClass.simpleName}") }; CallLab.log("data ready") } }

    private fun picture(n: Int, wide: Int = 640, high: Int = 480, noise: Boolean = false): ByteArray {
        val random = java.util.Random(n.toLong())
        val all = android.graphics.Bitmap.createBitmap(wide, high, android.graphics.Bitmap.Config.ARGB_8888)
        android.graphics.Canvas(all).apply {
            drawColor(android.graphics.Color.HSVToColor(floatArrayOf(n * 67f % 360, .35f, .9f)))
            val ink = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
            if (noise) repeat(4_000) { ink.color = random.nextInt() or 0xff000000.toInt(); drawCircle(random.nextInt(wide).toFloat(), random.nextInt(high).toFloat(), 6f, ink) }
            ink.color = android.graphics.Color.rgb(40, 60, 90)
            drawRoundRect(wide * .3f, high * .2f, wide * .7f, high * .8f, 40f, 40f, ink)
        }
        return java.io.ByteArrayOutputStream().also { all.compress(android.graphics.Bitmap.CompressFormat.JPEG, 85, it) }.toByteArray()
    }

    private fun call(phone: PhoneApp, at: Long, summary: String?, said: List<String>) {
        var t = 0L
        val talk = SessionTranscript({ at }, { t })
        said.forEachIndexed { i, words -> if (i % 2 == 0) talk.owner(words) else talk.airhand(words); t += 9_000 }
        check(phone.conversations.save(talk.snapshot(), summary?.let { SessionTranscript.Summary(it, listOf(SessionTranscript.Carried("The ferry leaves at 9", 2)), said.size) }) == true)
    }
    private fun item(phone: PhoneApp, at: Long, kind: ChatItem.Kind, text: String, more: (ChatItem) -> ChatItem = { it }) = more(ChatItem(ChatItem.fresh(), at, kind, text)).also { check(phone.chat.add(it)) }

    private fun seed(phone: PhoneApp) {
        val now = System.currentTimeMillis()
        call(phone, now - 2 * DAY, "Tide gates in a harbor town. They close when the river stands high.", listOf("How do tide gates work?", "They close when the river stands higher than the canal behind them.", "“Really?” & how many are there?", "Eight. 🌊"))
        call(phone, now - 2 * DAY - 4_000_000, "Rain forecast", listOf("Will it rain?", "A little after 4 PM."))
        call(phone, now - 9 * DAY, null, listOf("Presents for the holidays", "A kettle, a scarf and a lamp."))
        SessionTranscript({ now - 3 * DAY }, { 0L }).run {
            request("Which kettle is best?", 1)
            result("The steel kettle is the best of the three.", 1, "**The steel kettle** is the best of the three, see [the test](https://example.org/kettles).\n- quiet\n- 1.7 liters")
            check(phone.conversations.save(snapshot()) == true)
        }
        val photos = phone.chatPhotos
        val asked = item(phone, now - 600_000, ChatItem.Kind.TYPED, "Which of these lamps is easier to clean? 👩‍🚀") { it.copy(photo = photos.add(picture(1)), photos = listOf(photos.add(picture(2, 480, 640)))) }
        item(phone, now - 590_000, ChatItem.Kind.ANSWER, "**The Pebble lamp.** Its shade comes off, see [the guide](https://example.org/guide) or https://example.org/lamps?a=1&b=2.\n- wipe it with a damp cloth\n- no soap") {
            it.copy(to = asked.key, pictures = listOf(ChatItem.Picture(photos.add(picture(3)), "https://lab-lighting.example/pebble", "The Pebble lamp", 640, 480))) }
        val taken = item(phone, now - 500_000, ChatItem.Kind.TYPED, "And the bulb?") { it.copy(quote = ChatItem.Quote(APP_NAME, "The Pebble lamp.", asked.key)) }
        check(phone.chat.add(ChatItem.cancelled(taken, now - 499_000)))
        item(phone, now - 400_000, ChatItem.Kind.TYPED, "What do we spend on lamps?") { it.copy(files = listOf(ChatItem.FileRef(ChatItem.fresh(), "Budget.xlsx", FileKind.XLS, 84_000, 3))) }
        item(phone, now - 390_000, ChatItem.Kind.ANSWER, "About $31 a month.") { it.copy(private = true) }
        val card = item(phone, now - 4 * DAY, ChatItem.Kind.TYPED, "Lamp repair budget")
        // A reply days later, for an export without the message it quotes.
        item(phone, now - 300_000, ChatItem.Kind.TYPED, "Is it still the same?") { it.copy(quote = ChatItem.Quote("You", card.text, card.key)) }
        item(phone, now - 4 * DAY + 5_000, ChatItem.Kind.FAILED, "The connection to the AI was lost twice, so I stopped.")
        val book = phone.personalMemory
        phone.rememberFacts = true
        book.remember(PersonalFact("fact", "I take my coffee black", at = now - 5 * DAY))
        book.remember(PersonalFact("fact", "Parked on level 3", short = true), picture = picture(4))
        book.remember(PersonalFact("fact", "My desk is 140 cm wide", at = now - 3 * DAY))
        Shortcuts.add("Lights out", Shortcuts.Action.HOME)
        Shortcuts.add("Mail", Shortcuts.Action.OPEN_APP, "Gmail")
    }

    private fun many(phone: PhoneApp, calls: Int, photos: Int) {
        val now = System.currentTimeMillis()
        val words = "the ferry leaves the harbor at nine and comes back before the rain begins over the old lighthouse on the hill".split(' ')
        val random = java.util.Random(7)
        for (n in 0 until calls) call(phone, now - (n + 1) * 3_600_000L, "Trip $n to the harbor", List(40) { List(25) { words[random.nextInt(words.size)] }.joinToString(" ") + " $it" })
        val some = List(8) { picture(it, 1024, 768, noise = true) }
        for (n in 0 until photos) item(phone, now - n * 1_800_000L, ChatItem.Kind.TYPED, "Photo $n of the harbor") { it.copy(photo = phone.chatPhotos.add(some[n % 8] + byteArrayOf(n.toByte(), (n shr 8).toByte()))) }
        CallLab.log("data many bytes=${some.sumOf { it.size } / 8L * photos}")
    }

    /** The same on both phones when everything looks the same. */
    private fun sum(phone: PhoneApp) {
        fun hash(all: Sequence<Any?>) = MessageDigest.getInstance("SHA-256").run { all.forEach { update((if (it is ByteArray) it.contentHashCode() else it).toString().toByteArray()) }; digest() }.take(6).joinToString("") { b -> "%02x".format(b) }
        val chat = phone.chat.since(0, Long.MAX_VALUE)!!
        val talks = phone.conversations.list()!!
        val facts = phone.personalMemory.list()
        CallLab.log("data sum chat=${chat.size}/${hash(chat.asSequence().flatMap { b -> b.item?.let { listOf(it.key, it.at, it.kind, it.text, it.quote?.text, it.photo, it.photos, it.to, it.pictures.map { p -> p.photo + p.page }, it.files.map { f -> f.map() }, b.gone.sorted()).asSequence() + it.things.asSequence().map(phone.chat::photo) } ?: sequenceOf(b.id, b.at, b.call!!.seconds, b.call.text) })} " +
            "history=${talks.size}/${hash(talks.asSequence().flatMap { listOf(it.key, it.started, it.ended, it.firstLine, phone.conversations.read(it.id)) })} memory=${facts.size}/${hash(facts.asSequence().flatMap { listOf(it.description, it.short, it.at, phone.personalMemory.photo(it)?.bytes) })} " +
            "shortcuts=${Shortcuts.custom.size}/${hash(Shortcuts.custom.asSequence().map { it.toString() })} found=${phone.chat.find("harbor")?.size}/${phone.chat.find("pebble lamp")?.size} " +
            "photos=${java.io.File(phone.noBackupFilesDir, "chat/photos").list().orEmpty().size} cache=${phone.cacheDir.walkTopDown().count { it.isFile && "import" in it.name }}")
    }
}
