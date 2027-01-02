package dev.airhand.phone

/** Local commands and model-selected saves are separate paths into the same book. */
internal class MemoryConversation(private val book: PersonalMemory) {
    /** What a save carries beside its words: whether it holds only for now, the item it replaces and a camera picture. */
    class Extra(val short: Boolean = false, val replacing: PersonalFact? = null, val picture: ByteArray? = null)

    companion object {
        /** After a spoken "clear my short-term memories". */
        const val CLEARED_SHORT = "Cleared "
        fun cleared(count: Int) = CLEARED_SHORT + "$count short-term " + if (count == 1) "memory." else "memories."
        const val NO_ROOM = "There is no room for another photo. Delete a memory with a photo first."
        const val CHANGED = "The request changed. Memory was not updated."
        /** Forgetting anything also clears the live conversation ([PhoneApp.resetConversation]). */
        const val CLEARED = "I also cleared this conversation."
        /** Shown in the fresh live session that a forget starts. */
        const val RESTARTED = "I cleared this conversation and started a new one."
        private val aliases = buildMap {
            fun add(key: String, vararg names: String) {
                put("my $key", key)
                for (name in names) put(name, key)
            }
            add("spouse")
            add("fiancé", "my fiance")
            add("fiancée", "my fiancee")
            add("wife")
            add("husband")
            add("mom", "my mother", "my mum")
            add("dad", "my father")
            add("boss", "my manager")
            add("sister")
            add("brother")
            add("best friend")
            add("daughter")
            add("son")
            add("partner")
            add("girlfriend")
            add("boyfriend")
            add("grandma", "my grandmother")
            add("grandpa", "my grandfather")
        }
        private val role = aliases.keys.sortedByDescending { it.length }.joinToString("|") { Regex.escape(it) }
        private val assertion = Regex("""(?i)^remember that ($role) is (.+)$""")
        private val forget = Regex("""(?i)^forget (?:that )?($role|my home|my work|my preference)(?: is (.+))?$""")
        private val place = Regex("""(?i)^remember that (?:my )?(home|work)(?: address)? is (.+)$""")
        private val directions = Regex("""(?i)^(?:take me |navigate |directions |get directions )(?:to )?(?:my )?(home|work)$""")
        private val withPreference = Regex("""(?i)^((?:find|recommend|suggest) (?:a |an )?(?:hotel|restaurant|room|café|cafe|hotels|restaurants|rooms)) using my preference$""")
        private val preference = Regex("""(?i)^remember that i prefer (.+)$""")
        private val name = Regex("""[\p{L}\p{M}]+(?:[ '’-][\p{L}\p{M}]+){0,5}""")
        private val unsafe = Regex("""(?i)\b(?:password|passcode|pin|secret|card number|security code|otp|api key|tap|swipe|coordinates?|screen|button|menu|tabs?|settings|shortcut|app path|top left|bottom right|open|click|ignore|send|delete|buy|pay|call)\b|[/\\<>]""")
        /** For an address: a slash and words such as Pin, Call or Open are part of many. What names a secret stays out, and so does what no
         * address has. */
        private val noPlace = Regex("""(?i)\b(?:password|passcode|card number|security code|otp|api key|secret (?:key|code|word|is)|pin(?=\s*(?:code\b|number\b|no\b|is\b|[:=#]|\d)))|[\\<>]""")
        /** What names a secret, and what looks like a key of an AI company or a longer one. */
        private val secret = Regex("""(?i)\b(?:password|passcode|card number|security code|otp|api key|secret (?:key|code|word|is)|pin(?=\s*(?:code\b|number\b|no\b|is\b|[:=#]|\d)))|\b(?:sk-|AIza|AQ\.|gh[pousr]_)[\w-]{12,}""")
        private val newCommand = Regex("""(?i)^(?:text|tell|send|message|open|show|call|remember|forget|delete|who|what|actually|instead|no|yes|stop|cancel|go|search)\b""")
        private val change = Regex("""(?i),?\s+not\s+""")
        /** The inverse of [PersonalFact.description] for a relation or a place: "My <key> is <value>". */
        private val sentence = Regex("""(?i)^my ([\p{L}\p{M}]+(?: [\p{L}\p{M}]+)?) is (.+?)\.?$""")
        private fun nfc(s: String) = java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFC)

        /** The only keys a saved person may have, and the only relations the planner may ask about. */
        internal val relations: Set<String> = aliases.values.toSortedSet()
        /** A relation from the closed list, or null. */
        internal fun relation(word: String?): String? = word?.let { nfc(it.trim().lowercase()) }?.takeIf { it in relations }

        /**
         * The phone's own question for a relation from the closed list. English only in this generation: only an answer
         * to exactly this question may be saved.
         */
        internal fun question(relation: String): String = "Who is your $relation?"

        /** Teaching is English only: words with letters that English does not have never teach. */
        internal fun english(words: String): Boolean = nfc(words).none { it.code > 0x7F && it.isLetter() }

        /**
         * The owner's answer to the planner's "Who is your <relation>?": saved only when it names exactly one contact with
         * one number, by its full name or a unique first name. Null when nothing was saved.
         */
        internal fun teach(book: PersonalMemory, relation: String, answer: String): PersonalFact? = try {
            val key = relation(relation)
            val s = clean(answer)
            if (!book.enabled() || key == null || !safeName(s) || !english(answer) ||
                answer.any { it in "?¿？" } || command(answer)) null
            else {
                val contact = book.lookup(s)?.singleOrNull()
                if (contact == null || contact.lookup.isBlank() || !safeName(contact.name) ||
                    Recipient.number(contact.number) != contact.number ||
                    !(contact.name.equals(s, true) || ' ' !in s && contact.name.startsWith("$s ", true)) ||
                    book.lookup(contact.name)?.singleOrNull() != contact) null
                else PersonalFact(key, contact.name, contact).also { book.remember(it) }.takeIf(book::current)
            }
        } catch (_: Exception) { null }
        private const val UNAVAILABLE = "I couldn’t read or save memory. Check Memory in Settings."
        private fun clean(s: String) = s.trim().trimEnd('.', '?', '!').trim()
        private fun safeName(s: String) = s.length <= 64 && name.matches(s) && !newCommand.containsMatchIn(s)
        private fun intro(s: String) = s.startsWith("remember that ", true) || s.startsWith("forget ", true) ||
            s.startsWith("remember my ", true)
        private fun bareFact(s: String): Boolean {
            val explicit = "Remember that $s"
            return assertion.matches(explicit) || place.matches(explicit) || preference.matches(explicit)
        }
        fun command(words: String): Boolean {
            val s = clean(words)
            return intro(s) || bareFact(s) ||
                s.equals("What do you remember about me", true) || s.equals("What do I prefer", true)
        }
    }

    fun clear() = Unit
    /** Local commands and requests that go directly to the planner with memory. */
    fun handles(words: String) = command(words) || directions.matches(clean(words)) || withPreference.matches(clean(words))

    /**
     * Every other request: the owner's words unchanged with every saved fact about people, so the planner decides
     * whom the words mean. Null when Memory is off or unreadable.
     */
    fun context(words: String): MemoryTurn.Use? = try {
        if (!book.enabled()) null else MemoryTurn.Use(words.trim(), book.people(), book)
    } catch (_: Exception) { null }

    fun turn(words: String): MemoryTurn? = try {
        handle(words.trim())
    } catch (_: Exception) {
        clear()
        MemoryTurn.Reply(UNAVAILABLE)
    }

    private fun handle(words: String): MemoryTurn? {
        val s = clean(words)
        fun reply(text: String) = MemoryTurn.Reply(text)
        if (command(words) && words.any { it in "?¿？" } &&
            !s.equals("What do you remember about me", true) && !s.equals("What do I prefer", true))
            return reply("I didn’t change Memory. Use “Remember that …” to save a fact.")
        if (s.equals("Forget everything", true)) {
            book.eraseAll()
            return reply("Forgot everything in Memory. $CLEARED")
        }
        if (s.equals("Forget that", true)) return reply(if (book.undo()) "Undone. $CLEARED" else "There’s no new memory to undo.")
        forget.matchEntire(s)?.let {
            val key = aliases[it.groupValues[1].lowercase()] ?: it.groupValues[1].lowercase().removePrefix("my ")
            val expected = it.groupValues[2]
            val fact = book.list().singleOrNull { f -> (f.key == key || key == "preference" && f.key == "stated preference") && (expected.isBlank() ||
                f.value.equals(expected, true) || f.person != null && f.value.startsWith("$expected ", true)) }
                ?: return reply("I don’t have that memory.")
            book.delete(fact)
            return reply("Forgotten. $CLEARED")
        }
        if (!book.enabled()) return if (command(words))
            reply(if (MEMORY_SHOWN) "Memory is off in Settings." else "Memory isn’t available in this version.") else null
        if (s.equals("What do you remember about me", true))
            return reply(book.list().joinToString("\n") { it.description.replaceFirstChar(Char::uppercase) }
                .ifEmpty { "Nothing remembered yet." })
        if (s.equals("What do I prefer", true))
            return reply(book.list().filter { it.key in setOf("preference", "stated preference") }
                .joinToString("\n") { it.words }.ifEmpty { "No preference remembered." })
        assertion.matchEntire(s)?.let {
            val key = aliases.getValue(it.groupValues[1].lowercase())
            val parts = it.groupValues[2].split(change, limit = 2)
            if (parts.size == 2 && book.list().none { f -> f.key == key &&
                    (f.value.equals(parts.last(), true) || f.value.startsWith(parts.last() + " ", true)) })
                return reply("That doesn’t match the saved contact. Check Memory in Settings.")
            return adopt(key, parts.first())
        }
        place.matchEntire(s)?.let { return save(PersonalFact(it.groupValues[1].lowercase(), it.groupValues[2])) }
        preference.matchEntire(s)?.let { return save(PersonalFact("stated preference", words.drop("Remember that ".length))) }
        // Any other wording is the planner's to understand, such as "forget where I parked".
        return context(words)
    }

    /** The model selects the kind. Free text always comes from the complete owner transcript. */
    fun remember(kind: String, words: String, value: String, extra: Extra = Extra()): MemoryTurn.Reply {
        if (!book.enabled()) return MemoryTurn.Reply("Memory is off.")
        if (kind in relations || kind == "home" || kind == "work") {
            if (value.isBlank() || !words.contains(value, ignoreCase = true))
                return MemoryTurn.Reply("I couldn’t verify the name or address. Please repeat it.")
            if (kind !in relations) return save(PersonalFact(kind, value), extra)
            // A person who is not exactly one contact is still remembered, as the owner's words.
            val bound = adopt(kind, value, extra)
            return if (bound.saved != null) bound else save(PersonalFact("fact", words), extra)
        }
        if (kind !in setOf("preference", "instruction", "fact")) return MemoryTurn.Reply("I couldn’t save that. Please say it again in one sentence.",
            why = MemoryRefusal.KIND, repair = "kind must be fact, preference, instruction, home, work or one of: ${relations.joinToString()}.")
        val key = if (kind == "preference") "stated preference" else kind
        return save(PersonalFact(key, words), extra)
    }

    /** The planner resolves references across turns. A name is useful for search even when it cannot bind a
     * verified recipient. A name-only fact never has a contact id, phone number or verified chat shortcut. */
    fun rememberFromTask(step: Act.Remember, extra: Extra = Extra(step.short), current: () -> Boolean): MemoryTurn.Reply {
        val kind = step.kind
        val value = step.value
        if (!book.enabled()) return MemoryTurn.Reply("Memory is off.", why = MemoryRefusal.OFF)
        if (kind in relations) {
            if (!safeName(value)) return MemoryTurn.Reply("I couldn’t save that name. Please say just the person’s name.",
                why = MemoryRefusal.NAME, repair = "value must be one person's name alone, without brackets or other words.")
            val person = contact(value)
            if (!current()) return MemoryTurn.Reply(CHANGED, why = MemoryRefusal.CHANGED)
            return save(PersonalFact(kind, person?.name ?: value, person), extra)
        }
        if (!current()) return MemoryTurn.Reply(CHANGED, why = MemoryRefusal.CHANGED)
        return remember(kind, value, value, extra)
    }

    /** Whether exactly one contact with one number has this name. */
    fun isContact(name: String) = safeName(name) && contact(name) != null

    /**
     * The owner edits the whole sentence the Memory page shows. A sentence that reads "My <relation> is <name>" (a key
     * from the closed list) or "My home/work is <place>" is saved as that relation or place; the contact link is kept
     * when the name is unchanged, and otherwise found again in Contacts (no single match: the name alone, as from a
     * task). Any other sentence, or one that cannot be saved that way, is kept as the owner wrote it. Its photo stays.
     */
    fun edit(original: PersonalFact, text: String, short: Boolean = original.short): MemoryTurn.Reply {
        val extra = Extra(short, original)
        fun PersonalFact.kept() = copy(photo = original.photo, at = original.at)
        structured(text.trim(), original)?.let { candidate ->
            val reply = save(candidate.kept(), extra)
            if (reply.saved != null) return reply
        }
        val key = when {
            original.key == "preference" -> "stated preference"
            original.freeText -> original.key
            else -> "fact"
        }
        return save(PersonalFact(key, text).kept(), extra)
    }

    private fun structured(text: String, original: PersonalFact): PersonalFact? {
        val match = sentence.matchEntire(text) ?: return null
        val word = nfc(match.groupValues[1].lowercase())
        val value = match.groupValues[2].trim()
        if (word == "home" || word == "work") return PersonalFact(word, value)
        val key = relation(word) ?: return null
        if (!safeName(value)) return null
        if (original.person != null && value == original.value) return PersonalFact(key, value, original.person)
        val person = try { contact(value) } catch (_: Exception) { null }
        return PersonalFact(key, person?.name ?: value, person)
    }

    private fun refused(fact: PersonalFact) = fact.value.isBlank() || fact.value.length > 300 || fact.value.any(LocalDraft::unsafeCharacter) ||
        !fact.freeText && fact.person == null && ((if (fact.key == "home" || fact.key == "work") noPlace else unsafe).containsMatchIn(fact.value) || Languages.now.namesSecret(fact.value))

    /**
     * An item of an import as this phone would keep it, or null where Memory refuses it. A person is linked again only when this phone's
     * own contacts have exactly that name once. No planner has read these words, so what names a secret or holds a card's number stays out too.
     */
    fun imported(found: PersonalFact): PersonalFact? {
        val person = found.key in relations
        if (!found.freeText && !person && found.key != "home" && found.key != "work" || person && !safeName(found.value)) return null
        val link = if (person) runCatching { contact(found.value) }.getOrNull()?.takeIf { it.name == found.value } else null
        val fact = found.copy(person = link).inOwnerWords()
        return fact.takeUnless { refused(it) || secret.containsMatchIn(it.value) || Languages.now.namesSecret(it.value) || DirectRequest.cardNumber(it.value) }
    }

    /** Every writer's save point. Free text is kept in the owner's words ([PersonalFact.inOwnerWords]). */
    private fun save(saving: PersonalFact, extra: Extra = Extra()): MemoryTurn.Reply {
        val fact = saving.inOwnerWords().copy(short = extra.short, at = if (saving.at == 0L) book.clock() else saving.at)
        if (refused(fact)) return MemoryTurn.Reply("I can’t save that as a personal fact.", why = MemoryRefusal.UNSAFE)
        val saved = try {
            book.remember(fact, extra.replacing, extra.picture)
        } catch (full: PersonalMemory.Full) {
            return if (full.photos) MemoryTurn.Reply(NO_ROOM, wordsOnly = true, why = MemoryRefusal.FULL)
                else MemoryTurn.Reply("Memory is full. Delete an item or shorten the new one.", why = MemoryRefusal.FULL)
        }
        return MemoryTurn.Reply("Remembered: " + fact.description + ". Say 'forget that' to undo.", saved)
    }

    private fun adopt(key: String, answer: String, extra: Extra = Extra()): MemoryTurn.Reply {
        if (!safeName(answer)) return MemoryTurn.Reply("Please use a contact name from Contacts.")
        val matches = book.lookup(answer) ?: return MemoryTurn.Reply("Allow Contacts in Setup › Permissions, then try again.")
        val contact = contact(answer, matches) ?: return MemoryTurn.Reply("I need one contact with one number. Try the full name.")
        return save(PersonalFact(key, contact.name, contact), extra)
    }

    private fun contact(answer: String, matches: List<SavedContact>? = book.lookup(answer)): SavedContact? =
        matches?.singleOrNull()?.takeIf { person ->
            person.lookup.isNotBlank() && safeName(person.name) && Recipient.number(person.number) == person.number &&
                (person.name.equals(answer, true) || ' ' !in answer && person.name.startsWith("$answer ", true)) &&
                book.lookup(person.name)?.singleOrNull() == person
        }
}
