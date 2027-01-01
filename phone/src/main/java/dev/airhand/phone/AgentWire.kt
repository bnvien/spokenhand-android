package dev.airhand.phone

/** Provider-independent facts for the request, and strict decision decoding. */
internal object AgentWire {
    fun now(): String = java.time.ZonedDateTime.now().format(java.time.format.DateTimeFormatter.ISO_OFFSET_DATE_TIME)

    /** Chrome stands for the browser only while the phone has no default one. */
    private val commonApps = setOf("calendar", "chrome", "clock", "contacts", "gmail", "maps",
        "messages", "phone", "photos", "settings")

    // Never fill spare space with unrelated installed names. Match whole labels, or the word that says what an
    // uncommon app holds, so "note down" lists Notes or Keep Notes. Common apps are listed anyway.
    fun relevantApps(goal: String, apps: List<String>, browser: String = ""): List<String> {
        val default = icons(apps, browser).map { it.lowercase() }
        val common = if (default.isEmpty()) commonApps else commonApps - "chrome" + default
        val words = " ${Route.words(goal)} "
        val held = words.split(' ').filter { it.length >= 4 }.toSet()
        val (mentioned, others) = apps.distinct().filter { it.isNotBlank() && it.length <= 60 }.partition {
            val name = Route.words(it)
            val last = name.substringAfterLast(' ')
            name.isNotEmpty() && (" $name " in words || name !in common && last.length >= 4 &&
                (last in held || last.removeSuffix("s") in held || last + "s" in held))
        }
        return mentioned.take(12) + others.filter { it.lowercase() in common }.take(10)
    }

    /** The default browser's launcher names. Two icons with one name carry a detail ([AppNames.names]). */
    private fun icons(apps: List<String>, browser: String) =
        if (browser.isEmpty()) emptyList() else apps.filter { it == browser || it.startsWith("$browser (") }

    /** The default browser as the planner is told it, or null when there is none it could open. */
    fun defaultBrowser(apps: List<String>, browser: String): String? = browser.takeIf { icons(apps, it).isNotEmpty() }

    private val DAY = Regex("\\d{4}-\\d{2}-\\d{2}")

    /** Room for a contact lookup's matches in the history the planner reads. */
    const val FOUND_ROOM = 600

    /** A notification's id as a read gave it. */
    private val NOTICE_ID = Regex("n[0-9]{1,6}")

    /** A direct request or a system control: one step instead of taps. */
    fun direct(act: Act) = act is Act.Request || act is Act.Control || act is Act.Own ||
        act is Act.ReplyNotice || act is Act.MarkNoticeRead || act is Act.DismissNotice

    /** A step whose result is data for the planner: a contact lookup or a notifications read. Alone in an answer. */
    fun reads(act: Act) = act is Act.FindContact || act is Act.ReadNotices

    fun navigation(act: Act) = act is Act.Tap && act.level == null || act is Act.TapAt || act is Act.OpenApp ||
        act == Act.Back || act == Act.Home || act is Act.Scroll || act is Act.ScrollBy || act is Act.Place

    fun batch(steps: List<Map<String, Any?>>, notes: String = "",
              research: PhoneResearch.Selection? = null): Decision {
        require(steps.size in 1..4)
        // In prepare mode Finish supplies the exact unsent message body.
        // Its evidence string is never used as proof of a completed action.
        val prepare = research?.mode == "prepare"
        val web = steps.size == 1 && (research?.mode == "collect" || prepare)
        val actions = steps.map { parse(it, prepare, web) }
        if (prepare || research?.mode == "show" || research?.mode == "recall")
            require(actions.single().effect == Effect.NONE &&
                (actions.single().act is Act.Finish || prepare && actions.single().act is Act.Research))
        if (actions.any { it.act is Act.Remember || it.act is Act.Forget || it.act is Act.SeePhoto || it.act is Act.ReadFile }) require(actions.size == 1 && research == null)
        // A contact lookup's matches come back to the planner, so nothing may follow it in the same answer.
        require(actions.size == 1 || actions.none { reads(it.act) })
        require(actions.size == 1 || actions.none { it.act is Act.LookCloser || it.act is Act.Zoom || it.act is Act.Swipe || it.act is Act.DragDrop || it.act is Act.LongPress })
        // The screen goes dark after a lock, so nothing after it can run or be checked: the phone keeps the lock
        // alone and reports it. Sol answered a request to lock with a Lock three times, and a
        // stricter rule refused each one.
        if (actions.first().act == Act.Lock) return actions.first().copy(effect = Effect.NONE, notes = notes, research = research)
        require(actions.none { it.act == Act.Lock })
        if (actions.any { it.act is Act.Point }) {
            // One to three marks on this screen, then at most the answer. Nothing that acts.
            val marks = actions.takeWhile { it.act is Act.Point }
            val rest = actions.drop(marks.size)
            require(marks.size in 1..Pointing.MOST && marks.distinctBy { (it.act as Act.Point).ref }.size == marks.size &&
                rest.size <= 1 && rest.all { it.act is Act.Finish } && actions.all { it.effect == Effect.NONE })
        } else if (actions.size == 2 && actions[0].act is Act.OpenSettings && actions[1].act is Act.Finish) {
            // Opening a Settings page and saying it is open. The phone keeps the answer only if a fresh look shows the
            // page’s own title.
            require(actions.all { it.effect == Effect.NONE })
        } else if (actions.size == 2 && direct(actions.first().act) && actions.last().act is Act.Finish) {
            // A direct request or control and its answer. The phone keeps the answer only when the request went out
            // and, for one that opens a screen, a new screen is in front. Never after a final action.
            require(actions.first().effect != Effect.COMMIT && actions.last().effect == Effect.NONE)
        } else if (actions.size == 2 && navigation(actions.first().act) && actions.last().act is Act.Finish) {
            require(actions.all { it.effect == Effect.NONE })
        } else if (actions.size > 1) {
            // An unsent draft may end with its answer: Finish right after the Type that fills the field.
            // The phone still checks the real screen before anything is said.
            val finish = actions.last().takeIf { it.act is Act.Finish }
            val acting = if (finish != null) actions.dropLast(1) else actions
            require(acting.all {
                (it.act is Act.Type || it.act is Act.Tap || it.act is Act.TapAt) && it.effect != Effect.COMMIT
            })
            if (finish != null) require(finish.effect == Effect.NONE && acting.last().let { last ->
                last.effect == Effect.NONE && (last.act as? Act.Type)?.submit == false
            })
        }
        return actions.first().copy(following = actions.drop(1), notes = notes, research = research)
    }

    private val FACT_ID = Regex("f[1-9][0-9]?")
    private val breaks = Regex("[\\s\\u000B\\u0085\\p{Z}]+")
    private val invisible = Regex("[\\u200B\\u2060\\uFEFF]")

    /** One line for the person to read. A list or a time often has line breaks or special spaces.
     * Direction controls and other hidden characters stay, so the checks below refuse them. */
    fun display(text: String) = text.replace(invisible, "").replace(breaks, " ").trim()

    /** Text for the chat: its lines stay, other control and hidden characters do not pass. */
    private fun written(raw: String, most: Int) = raw.replace("\r\n", "\n").replace(invisible, "").trim().also { text ->
        require(text.isNotEmpty() && text.length <= most && text.none { it != '\n' && it != '\t' && LocalDraft.unsafeCharacter(it) })
    }

    fun parse(fields: Map<String, Any?>): Decision = parse(fields, false)
    /** A step [LineWire] has checked: an ending may name no text, and [AgentLoop] decides whether the screen has to prove it. */
    fun parseChecked(fields: Map<String, Any?>, chat: Boolean = false): Decision = parse(fields, false, checked = true, chat = chat)

    /** [chat]: the ending or question stands in the chat, so it may be long and keeps its lines. */
    private fun parse(fields: Map<String, Any?>, prepare: Boolean, web: Boolean = false, checked: Boolean = false, chat: Boolean = false): Decision {
        require(fields.keys == setOf("note", "effect", "act"))
        val note = display(requireNotNull(fields["note"] as? String))
        require(note.isNotBlank() && note.length <= 120 && note.none(LocalDraft::unsafeCharacter))
        val effect = Effect.valueOf(requireNotNull(fields["effect"] as? String))
        val data = requireNotNull(fields["act"] as? Map<*, *>)
        val op = data["op"]
        val used = mutableSetOf("op")
        fun arg(k: String): Any {
            used += k
            return requireNotNull(data[k])
        }
        fun text(k: String = "text", shown: Boolean = false): String {
            val raw = requireNotNull(arg(k) as? String)
            if (prepare && op == "Finish" && k == "text") {
                require(raw.isNotBlank() && raw.length <= 2000 && raw.none { it != '\n' && LocalDraft.unsafeCharacter(it) })
                return raw
            }
            if (chat && (op == "Finish" || op == "Ask") && k == "text") return written(raw, LineWire.CHAT_RESULT)
            val v = if (shown) display(raw) else raw
            require(v.isNotBlank() || op == "Type" && v.isEmpty() ||
                (prepare || checked) && op == "Finish" && k == "evidence" && v.isEmpty())
            if (op == "Type") require(v.length <= 4000 && v.none { it.isISOControl() && it !in "\r\n\t" })
            else require(v.length <= (if (checked && op == "Finish" && k == "text") LineWire.RESULT else 400) && v.none(LocalDraft::unsafeCharacter))
            return v
        }
        // An optional name: empty, or short words without control characters.
        fun optional(k: String) = requireNotNull(arg(k) as? String).trim().also {
            require(it.length <= 100 && it.none(LocalDraft::unsafeCharacter))
        }
        fun noticeId() = requireNotNull(arg("id") as? String).trim().also { require(it.isEmpty() || NOTICE_ID.matches(it)) }
        fun integer(k: String) = when (val v = arg(k)) {
            is Int -> v
            is Long -> v.toInt().also { require(it.toLong() == v) }
            else -> throw IllegalArgumentException()
        }
        fun target() = integer("ref").also { require(it > 0) }
        fun point(k: String) = integer(k).also { require(it in 0..1000) }
        fun quote() = requireNotNull(arg("request") as? String).also {
            require(it.isNotBlank() && it.length <= 600 && it.none(LocalDraft::unsafeCharacter)) }
        val act = when (op) {
            "Remember" -> {
                require(effect == Effect.CHANGE)
                Act.Remember(text("kind"), text("value").also { require(it.length <= 300) }, quote(),
                    short = "term" in data && when (text("term")) { "short" -> true; "long" -> false; else -> throw IllegalArgumentException() },
                    picture = "picture" in data && requireNotNull(arg("picture") as? Boolean),
                    replaces = if ("replaces" in data) optional("replaces") else "")
            }
            "Forget" -> {
                require(effect == Effect.CHANGE)
                val items = requireNotNull(arg("items") as? List<*>).map { requireNotNull(it as? String).trim() }
                require(items.size in 1..64 && items.all { it.length in 1..20 })
                Act.Forget(items, quote())
            }
            "PutInChat" -> {
                require(effect != Effect.COMMIT)
                val whole = requireNotNull(arg("whole") as? Boolean)
                val words = requireNotNull(arg("text") as? String)
                Act.PutInChat(if (whole) "" else written(words, Act.PutInChat.MOST), whole)
            }
            "Draw" -> {
                require(effect != Effect.COMMIT)
                Act.Draw(requireNotNull(arg("text") as? String).also { require(it.length <= Drawing.LENGTH) })
            }
            "SeePhoto" -> Act.SeePhoto(text("id")).also { require(effect == Effect.NONE) }
            "ReadFile" -> {
                require(effect == Effect.NONE)
                val parts = requireNotNull(arg("parts") as? List<*>).map { requireNotNull(it as? Number).toInt() }
                val find = requireNotNull(arg("find") as? List<*>).map { requireNotNull(it as? String).trim() }.filter { it.isNotEmpty() }
                require(find.all { it.length <= 80 && it.none(LocalDraft::unsafeCharacter) })
                Act.ReadFile(text("id"), parts.filter { it > 0 }.distinct().take(40), find.distinct().take(12), requireNotNull(arg("look") as? Boolean))
            }
            "OpenApp" -> Act.OpenApp(text())
            "OpenSettings" -> Act.OpenSettings(requireNotNull(SettingsPage.find(text("page"))))
            "Tap" -> Act.Tap(target())
            "DoubleTap" -> Act.Tap(target(), double = true)
            "TapAt" -> Act.TapAt(point("x"), point("y"))
            "LongPress" -> Act.LongPress(target())
            "Type" -> Act.Type(target(), text(), requireNotNull(arg("submit") as? Boolean))
            "Scroll" -> Act.Scroll(integer("ref").takeUnless { it == -1 }?.also { require(it > 0) },
                Direction.valueOf(text("direction")))
            "ScrollBy" -> Act.ScrollBy(Direction.valueOf(text("direction")).also {
                require(it == Direction.UP || it == Direction.DOWN)
            }, integer("percent").also { require(it in 1..100) })
            "DragDrop" -> Act.DragDrop(integer("from"), integer("to")).also {
                require(it.from > 0 && requireNotNull(it.to) > 0 && it.from != it.to)
            }
            "DragTo" -> Act.DragDrop(integer("from"), spot = DropSpot(point("x"), point("y"))).also {
                require(it.from > 0)
            }
            "Swipe" -> Act.Swipe(DropSpot(point("x"), point("y")), DropSpot(point("to_x"), point("to_y"))).also { require(it.from != it.to) }
            "Zoom" -> Act.Zoom(ZoomDirection.valueOf(text("direction")))
            "Place" -> Act.Place(target(), Alignment.valueOf(text("alignment")))
            "ReadText" -> Act.ReadText(integer("ref").takeUnless { it == -1 }?.also { require(it > 0) },
                PageReader.Reach.valueOf(text("reach").uppercase()), integer("part").also { require(it in 1..100) })
            "Copy" -> {
                fun words(k: String) = requireNotNull(arg(k) as? String).also { require(it.length <= 400) }
                if ("file" in data) Act.Copy(null, words("from"), words("to"), text("file"), integer("part").also { require(it > 0) })
                else Act.Copy(integer("ref").takeUnless { it == -1 }?.also { require(it > 0) }, words("from"), words("to"))
            }
            "CopyReading" -> Act.CopyReading(requireNotNull(arg("text") as? String).also { require(it.isNotBlank() && it.length <= 4000 &&
                it.none { c -> c.isISOControl() && c !in "\r\n\t" }) }, requireNotNull(arg("agreed") as? Boolean))
            "Paste" -> Act.Paste(target(), Act.Paste.Where.valueOf(text("where").uppercase()))
            "Request" -> {
                val extras = requireNotNull(arg("extras") as? List<*>).map { raw ->
                    val e = requireNotNull(raw as? Map<*, *>)
                    require(e.keys == setOf("key", "type", "value"))
                    Act.Request.Extra(requireNotNull(e["key"] as? String).trim(), requireNotNull(e["type"] as? String),
                        requireNotNull(e["value"] as? String))
                }
                requireNotNull(DirectRequest.form(requireNotNull(arg("action") as? String).trim(),
                    requireNotNull(arg("uri") as? String).trim(), requireNotNull(arg("app") as? String).trim(),
                    requireNotNull(arg("mime") as? String).trim().lowercase(), extras, requireNotNull(arg("screen") as? Boolean)))
            }
            "Control" -> {
                require(effect != Effect.COMMIT)
                val control = requireNotNull(SystemControl.of(text("control")))
                Act.Control(control, text("value").trim().lowercase().also { require(control.accepts(it)) })
            }
            "FindContact" -> {
                require(effect == Effect.NONE)
                Act.FindContact(text(shown = true).also { require(it.length <= 100) })
            }
            "ReadNotifications" -> {
                require(effect == Effect.NONE)
                Act.ReadNotices(optional("app"), optional("who"), integer("minutes").also { require(it in 0..10_080) })
            }
            "ReplyNotification" -> {
                val words = requireNotNull(arg("text") as? String).trim()
                require(words.isNotEmpty() && words.length <= 2000 && words.none { it.isISOControl() && it != '\n' })
                Act.ReplyNotice(noticeId(), optional("who"), optional("app"), words).also { require(it.id.isNotEmpty() || it.who.isNotEmpty()) }
            }
            "MarkNotificationRead" -> {
                require(effect != Effect.COMMIT)
                Act.MarkNoticeRead(noticeId().also { require(it.isNotEmpty()) })
            }
            "DismissNotification" -> {
                require(effect != Effect.COMMIT)
                Act.DismissNotice(noticeId().also { require(it.isNotEmpty()) })
            }
            "Back" -> Act.Back
            "Home" -> Act.Home
            "Lock" -> Act.Lock
            "Wait" -> Act.Wait
            "LookCloser" -> {
                require(effect == Effect.NONE)
                Act.LookCloser(point("left"), point("top"), point("right"), point("bottom"))
            }
            "AskLightResearcher" -> {
                require(web && effect == Effect.NONE)
                Act.Research(text("query"), kind = ResearchKind.QUICK, answer = false)
            }
            "FindPictures" -> {
                require(web && effect == Effect.NONE)
                Act.FindPictures(text("query"), requireNotNull(arg("several") as? Boolean))
            }
            "ShowPictures" -> {
                require(effect != Effect.COMMIT)
                val numbers = requireNotNull(arg("numbers") as? List<*>).map { (requireNotNull(it as? Number)).toInt() }.distinct()
                require(numbers.isNotEmpty())
                Act.ShowPictures(text(shown = true), numbers.take(Act.FindPictures.MOST))
            }
            "AskDeepResearcher" -> {
                require(web && effect == Effect.NONE)
                val query = arg("query") as String
                val facts = arg("facts") as String
                require(query.isNotBlank() && query.length <= ResearchSettings.deepResearcher.queryLimit && facts.length <= 1600)
                require(query.none(LocalDraft::unsafeCharacter) && facts.none(LocalDraft::unsafeCharacter))
                val picture = if ("picture" in data) ResearchPicture.parse(arg("picture")) else null
                val thorough = "thorough" in data && requireNotNull(arg("thorough") as? Boolean)
                Act.Research(query, facts, picture, if (thorough) ResearchKind.THOROUGH else ResearchKind.STANDARD, answer = !prepare)
            }
            "Recall" -> {
                require(effect == Effect.NONE)
                val words = requireNotNull(arg("words") as? List<*>).map { requireNotNull(it as? String).trim() }
                    .filter { it.isNotEmpty() }
                require(words.isNotEmpty() && words.size <= MemorySettings.recall.maxWords && words.all { it.length <= 60 })
                fun day(k: String) = requireNotNull(arg(k) as? String).trim().also { require(it.isEmpty() || DAY.matches(it)) }
                Act.Recall(words, day("from"), day("to"))
            }
            "Ask" -> Act.Ask(text(shown = true), (data["relation"] as? String)?.let { text("relation", shown = true) })
            "GiveUp" -> Act.GiveUp(text(shown = true))
            // The note of this step is the label, so the schema needs no text for it.
            "Point" -> Act.Point(target(), note)
            "Finish" -> Act.Finish(text(shown = true), text("evidence", shown = true),
                if ("announce" in data) requireNotNull(arg("announce") as? Boolean) else true,
                if ("photo" in data) optional("photo") else "",
                again = if ("again" in data) (arg("again") as? List<*>).orEmpty().mapNotNull { (it as? String)?.trim() }
                    .filter { it.length in 1..LastMove.MOST && it.none(LocalDraft::unsafeCharacter) }.take(4) else emptyList(),
                endCall = "end_call" in data && requireNotNull(arg("end_call") as? Boolean))
            else -> throw IllegalArgumentException()
        }
        if (act is Act.Zoom || act is Act.ScrollBy || act is Act.Place || act is Act.ReadText) require(effect == Effect.NONE)
        // The clipboard and an unsent field reach nobody, so a planner may call them a change as well.
        if (act is Act.Copy || act is Act.CopyReading || act is Act.Paste) require(effect != Effect.COMMIT)
        // A Tap or Type for a saved person cites the fact's id from the planner's goal. The schema offers this form on
        // every step, Memory on or off, and Claude chose it for an ordinary send with no saved fact.
        // A citation that names no fact id cites nothing: the step stays an ordinary Tap or
        // Type with every check, exactly as an id that matches no saved fact does (byId in PersonalMemory.kt).
        val cite = if ((op == "Tap" || op == "Type") && "fact" in data) {
            val fact = requireNotNull(arg("fact") as? String)
            val textMessage = requireNotNull(arg("text_message") as? Boolean)
            if (FACT_ID.matches(fact)) Cite(fact, textMessage) else null
        } else null
        val communication = "recipient" in data || "message" in data
        fun hint(key: String, max: Int): String {
            if (!communication) return ""
            require(effect == Effect.COMMIT && (act is Act.Tap || act is Act.LongPress ||
                act is Act.TapAt || act is Act.Type && act.submit))
            return requireNotNull(arg(key) as? String).also { require(it.length <= max) }
        }
        val recipient = hint("recipient", 400)
        val message = hint("message", 4000)
        require(data.keys == used)
        // A request whose form by itself reaches another person is final whatever the planner marked.
        // A notification reply reaches another person, so it is always final.
        val final = if (act is Act.Request && DirectRequest.actsOnPerson(act) || act is Act.ReplyNotice) Effect.COMMIT else effect
        return Decision(act, note, final, cite = cite, recipient = recipient, message = message)
    }
}