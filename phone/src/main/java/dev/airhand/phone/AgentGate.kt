package dev.airhand.phone

/** Shared by both planners. Describes a final action from the screen; the planner decides which steps are final.
 * The model decides ordinary work. No match against the vocabulary of the request.
 */
internal object AgentGate {
    sealed interface Check {
        data object Allow : Check
        data class Review(val action: ActionFacts, val navigation: ActionFacts? = null) : Check
        data class Retry(val reason: String) : Check
        data class HandOver(val reason: String) : Check
    }

    enum class Kind { SEND, CALL, POST, BUY, DELETE, REPLACE, CONFIRM, OTHER }
    private val restricted = Regex(
        """^(sign in|log in|login|install|reinstall|grant access|grant permission|allow access|""" +
            """allow all|allow while using|while using the app|only this time|change password|enable service|""" +
            """use accessibility service|give access|authorize access)\b"""
    )
    private val danger = listOf(
        Kind.SEND to Regex("""\b(send|send now|reply all|forward now)\b"""),
        Kind.POST to Regex("""\b(post|publish|share publicly)\b"""),
        Kind.CALL to Regex("""\b(call|dial|redial(?! preferences\b)|place call|video call|voice call)\b"""),
        Kind.BUY to Regex("""\b(buy|purchase|pay|re ?order|place order|order now|subscribe|donate|book now|confirm purchase)\b"""),
        Kind.DELETE to Regex("""\b(delete|remove permanently|erase|uninstall|empty trash|move to trash|clear data)\b"""),
        Kind.OTHER to Regex("""\b(transfer|invite now|submit|upload now|place bid|request ride|confirm payment)\b""")
    )

    // Resource names such as action_send, sendButton and permission_allow_button.
    private fun controlId(item: ScreenItem?) = controlId(item?.rowInfo?.id ?: item?.id.orEmpty())
    private val camel = Regex("([a-z])([A-Z])")
    private val prefix = Regex("^(?:btn|button|action|icon|fab|menu|ic|permission) +")
    private fun controlId(id: String) = Route.words(id.replace(camel, "$1 $2")).replace(prefix, "")

    private val confirmation = Regex(
        """\b(?:ok|okay|yes|confirm|submit|accept|answer|agree|continue|proceed|save|done|apply|""" +
            """approve|allow|remove|discard|end call|share|place (?:your |the )?order|checkout|^book|^order)\b"""
    )

    private val consequential = Regex(
        """\b(?:leave (?:the |this )?(?:group|chat|conversation|channel)|block|report spam|reset|""" +
            """clear (?:all|history|storage|cache|data)|move to (?:the )?(?:bin|trash)|""" +
            """empty (?:bin|trash)|unsubscribe|cancel subscription|remove account|factory reset)\b"""
    )

    // Android rows often concatenate the sender and message preview. The row's own
    // action name and resource ID matter. Words in the preview do not name a control.
    private val previewBreak = Regex("""[·•\n\r]|:\s|\s[|–—]\s""")
    private fun ScreenItem.isRow() = role.equals("row", true) || role.equals("list", true) ||
        id.contains("preview", true) || id.contains("conversation_snippet", true)

    private val ScreenItem.inboxPreview get() = id == "swipeableContainer" ||
        id.contains("conversation_preview", true) || id.contains("conversation_snippet", true)

    private val now = Regex("""\bnow\b""")

    // A whole action beside a name can be the actual control. A sentence,
    // message preview or a list of features is not the name of that control.
    private val directActions = mapOf(
        "sign out" to Kind.OTHER, "log out" to Kind.OTHER, "power off" to Kind.OTHER,
        "restart" to Kind.OTHER, "wipe data" to Kind.DELETE, "erase all data" to Kind.DELETE,
        "factory reset" to Kind.OTHER, "format sd card" to Kind.DELETE, "forget network" to Kind.OTHER,
        "unpair" to Kind.OTHER, "trash" to Kind.DELETE, "cancel order" to Kind.OTHER,
        "withdraw" to Kind.OTHER, "top up" to Kind.OTHER, "upgrade plan" to Kind.OTHER,
        "start free trial" to Kind.OTHER, "go live" to Kind.OTHER, "redial" to Kind.CALL
    )
    // Match an imperative at the start of a row, including its object. Only
    // complete destination names qualify for the exception, never a prefix.
    private val rowActions = directActions + listOf("turn off", "turn on", "disable", "enable",
        "restore defaults", "disconnect", "connect", "forget").associateWith { Kind.OTHER }
    private val destinations = setOf("restart instructions", "power off timer", "trash settings",
        "top up history", "sign out options", "redial preferences", "reset options")
    private fun rowAction(title: String): Kind? = if (title in destinations) null else
        rowActions.entries.firstOrNull { title == it.key || title.startsWith(it.key + " ") }?.value

    // An action can be a second line on the control. A feature list ending
    // in Reset or a message mentioning deletion is still just a description.
    private val accountOrReset = Regex(
        """^(?:(?:permanently )?(?:delete|remove)\b.*\baccounts?|(?:factory )?reset)\b"""
    )
    private val deleteAction = Regex("""delete (?:all|account|chat|conversation|for everyone)|permanently delete""")
    private fun wholeAction(part: String): Boolean {
        val verb = part.removeSuffix(" now")
        if (part !in destinations && accountOrReset.containsMatchIn(part)) return true
        return part in directActions || danger.any { it.second.matches(part) || it.second.matches(verb) } ||
            consequential.matches(part) || publish.matches(verb) || rowCommit.matches(verb) || deleteAction.matches(verb)
    }

    private val orderRecord = Regex("""order\s*#\s*\d+""", RegexOption.IGNORE_CASE)
    private fun ScreenItem.rowParts() = fullLabel.split(previewBreak).map(Route::words)

    // One UI uses Reset for both a preference and a final button. Only the
    // preference under its actual parent heading is navigation. Likewise SOS.
    private val safety = setOf("safety emergency", "safety and emergency")
    private val managementFeatures = setOf("language and keyboard", "language", "keyboard", "date and time", "reset")
    private val safetyFeatures = setOf("medical info", "emergency contacts", "emergency sos", "emergency sharing")
    private val preferenceIds = setOf("", "title", "preference", "preference_row", "preference_layout")

    fun settingsDestination(view: ScreenView, item: ScreenItem): Boolean {
        if (view.app != "com.android.settings" || view.dialog || view.partial || view.secret || view.unreadable ||
            item.role != "row" || !item.tappable || item.checked != null || item.selected || item.editable ||
            item.secret || item.scrollable || !item.enabled || item.truncated || item.ref in view.cut ||
            item.rowInfo?.popup == true || item.fullHint.isNotBlank() ||
            (item.rowInfo?.id ?: item.id) !in preferenceIds) return false
        val parts = item.fullLabel.split(previewBreak).flatMap { it.split(',') }.map(Route::words)
        val title = parts.first()
        if (title == "general management") return parts.drop(1).all { it in managementFeatures }
        if (title in safety) return parts.drop(1).all { it in safetyFeatures }
        if (parts.size != 1 || title != "reset" && title != "emergency sos") return false
        return view.items.any {
            !it.tappable && !it.secret && it.ref !in view.cut && (it.role == "heading" || it.role == "text") &&
                it.area.size == 4 && it.area[1] < 200 && item.area.size == 4 && it.area[3] <= item.area[1] &&
                (if (title == "reset") Route.words(it.fullLabel) == "general management"
                 else Route.words(it.fullLabel) in safety)
        }
    }

    // A feed item is content: "Post 3", or a card with its author and text ("Post 3 · Pia Larkspur The bike lane...").
    // Its title names a post, not the Post button. A real Post, Publish or Share control is a whole action on its own,
    // so a card with any whole-action part, a menu item, a dialog control or a field never counts as content.
    private val numberedPost = Regex("""^(?:post|share|publish)(?: (?:no|number))? \d+$""")
    private val contentId = Regex("""\b(?:feed|card|item|row|cell|container|content|title|body|text|preview|thumbnail|media|header)\b""")
    private fun ScreenItem.feedCard(dialog: Boolean, composer: Boolean): Boolean {
        if (dialog || composer || editable || secret || checked != null || rowInfo?.popup == true) return false
        val parts = rowParts().filter(String::isNotEmpty)
        val title = parts.firstOrNull() ?: return false
        if (!publish.containsMatchIn(title) || parts.any(::wholeAction)) return false
        return parts.size > 1 || numberedPost.matches(title)
    }
    private fun withoutPublish(words: String) = publish.replace(words, " ").trim().replace(Regex(" +"), " ")
    // A screen with an editor (empty or not) is a composer: there a titled Post, Share or Publish is a control, never a card.
    private fun ScreenView.composer() = app in edits || items.any { it.editable && !searchField(it) }

    private fun ScreenItem.controlWords(dialog: Boolean = false, composer: Boolean = false): List<String> {
        val card = feedCard(dialog, composer)
        val id = controlId(this).let { if (card && contentId.containsMatchIn(it)) withoutPublish(it) else it }
        val metadata = listOf(Route.words(fullHint), id)
        if (isRow() || card) {
            val parts = rowParts()
            val title = parts.first().takeUnless {
                it == "post office" || it == "safety and emergency" ||
                    orderRecord.matches(fullLabel.split(previewBreak, limit = 2).first().trim())
            }.orEmpty().let { if (card) withoutPublish(it) else it }
            val words = listOf(title) + parts.drop(1).filter(::wholeAction) + metadata
            // Reset options is a page. Keep checking every other action, ID and hint.
            return if (role == "row" && title == "reset options" && !dialog && rowInfo?.popup != true && checked == null)
                words.filterNot { it == title } else words
        }
        val name = Route.words(fullLabel)
        val short = name.length <= 48 && name.count { it == ' ' } < 6
        val label = if (role.equals("button", true) || role == "tab" || short) name else
            Route.words(fullLabel.split(previewBreak, limit = 2).first()).takeIf { own ->
                danger.any { it.second.matchesAt(own, 0) } ||
                    listOf(confirmation, consequential, purchase, dispatch, destructive, publish)
                        .any { it.matchesAt(own, 0) }
            }.orEmpty()
        return listOf(label) + metadata
    }

    // Apps whose list rows are named after a person or a conversation. Tapping one opens it.
    private val nameListApps = setOf("com.google.android.contacts", "com.samsung.android.app.contacts", "com.android.contacts",
        "com.google.android.apps.messaging", "com.samsung.android.messaging", "com.android.messaging")
    // A capitalised name word, with accents, Vietnamese tone marks, hyphens and apostrophes: "Nguyễn", "Mary-Jane", "O'Neil".
    private val nameWord = Regex("""\p{Lu}\p{M}*(?:[\p{L}\p{M}]|['’.-](?=\p{L}))*\.?""")
    // Lower-case particles that sit between capitalised words in real names: "Ana de Lima", "Ludwig van Beethoven".
    private val nameParticles = setOf("de", "da", "do", "dos", "das", "del", "della", "di", "du", "des", "van", "von", "der",
        "den", "ter", "ten", "la", "le", "al", "el", "bin", "binti", "bint", "ibn", "y", "e", "zu", "af", "av")
    // Every action word the gate knows. A caseless-script name holds none of them.
    private fun anyActionWord(words: String) = namedAction(listOf(words)) != null || ownerControl.containsMatchIn(words) ||
        listOf(confirmation, consequential, purchase, dispatch, destructive, publish, rowCommit, consequentialPage, financial)
            .any { it.containsMatchIn(words) } || words.split(' ').any { rowAction(it) != null || it in directActions }

    /** Two to six words: capitalised name words, with particles only between them. Or, in a script without capitals
     * (Chinese, Japanese, Korean, Thai, Arabic and others), one to four words with no letter that has a case. */
    private fun personName(title: String): Boolean {
        if (title.isEmpty() || title.length > 60 || title != title.trim() || "  " in title) return false
        // A full-width space separates Japanese family and given names; a katakana middle dot joins foreign names.
        val tokens = title.replace('\u3000', ' ').split(' ').map { it.replace("・", "") }
        if (title.none { it.isLetter() && (it.isUpperCase() || it.isLowerCase() || it.isTitleCase()) })
            return tokens.size in 1..4 && tokens.all { t -> t.isNotEmpty() && t.all { it.isLetter() || Character.getType(it).let { g ->
                g == Character.NON_SPACING_MARK.toInt() || g == Character.COMBINING_SPACING_MARK.toInt() } } }
        if (tokens.size !in 2..6 || !nameWord.matches(tokens.first()) || !nameWord.matches(tokens.last())) return false
        return tokens.all { nameWord.matches(it) || it in nameParticles } && tokens.count { nameWord.matches(it) } >= 2
    }
    private fun caseless(title: String) = title.none { it.isLetter() && (it.isUpperCase() || it.isLowerCase() || it.isTitleCase()) }

    private val conversationRows = setOf("swipeableContainer", "swipeable_container", "conversation_preview", "conversation_snippet")
    private val allContacts = setOf("all contacts")
    private val contactTitles = allContacts + setOf("contacts")
    private val inboxTitles = setOf("messages", "google messages", "conversations")
    private val trashPage = Regex("""\b(bin|recycle|deleted|trash)\b""")
    private val selectionMode = Regex("""\b(selected|select all|selection mode)\b""")
    private val bulkControl = Regex("""\b(delete|archive|exit selection|action mode)\b""")

    // Trash and bulk selection reuse the ordinary row IDs. Require a separate list marker
    // and let a conflicting toolbar, selection count or checked neighbour override it.
    private fun ScreenView.canReadNames(): Boolean {
        if (app !in nameListApps || dialog || foreign || partial) return false
        val contacts = app.endsWith(".contacts")
        val titles = if (contacts) contactTitles else inboxTitles
        var ordinaryList = false
        for (item in items) {
            val label = Route.words(item.fullLabel)
            if (item.overlay || item.rowInfo?.popup == true || item.checked != null || (item.selected && item.role != "tab") ||
                item.id.startsWith("action_mode")) return false
            if (item.role == "row") {
                if (selectionMode.containsMatchIn(label) || trashPage.containsMatchIn(item.rowParts().first())) return false
                if (contacts && label in allContacts && item.id != "contact_name") ordinaryList = true
                continue
            }
            if (item.role == "heading" && label.isNotEmpty() && label.all(Char::isDigit)) return false
            if (listOf(label, Route.words(item.fullHint), controlId(item)).any {
                    trashPage.containsMatchIn(it) || selectionMode.containsMatchIn(it) || bulkControl.containsMatchIn(it)
                }) return false
            if (label in titles && (item.role == "heading" ||
                    item.role == "text" && (item.id == "product_name" || item.id == "lockup_gm"))) ordinaryList = true
        }
        return ordinaryList
    }

    /** Only the row's own resource can identify it as a contact or conversation. A title such as
     * "Bulk Delete" in an unmarked sheet can look like a name, even beside genuine inbox previews.
     * Keep reading the ID, hint, leading actions and any whole action beside a proven name. */
    private fun ScreenView.nameRow(target: ScreenItem, readNames: Boolean = canReadNames()): Boolean {
        if (!readNames || target.role != "row" || target.editable || target.secret || target.truncated || target.ref in cut)
            return false
        val id = target.rowInfo?.id ?: target.id
        if (app.endsWith(".contacts")) {
            if (id != "contact_name") return false
        } else if (id !in conversationRows) return false
        val title = target.fullLabel.split(previewBreak, limit = 2).first().trim()
        val words = Route.words(title)
        if (!personName(title) || phone.containsMatchIn(title) || money.containsMatchIn(title)) return false
        // A name in a script without capitals is only a name when the whole row holds no action word the gate knows.
        if (caseless(title)) return listOf(Route.words(target.fullLabel), Route.words(target.fullHint), controlId(target))
            .none { it.isNotEmpty() && anyActionWord(it) }
        // Such an action anywhere in a name ("Ana Videocall") keeps the row an action.
        if (ownerControl.containsMatchIn(words)) return false
        return !(wholeAction(words) || rowAction(words) != null || words in directActions || words in destinations ||
            danger.any { it.second.matchesAt(words, 0) } ||
            listOf(confirmation, consequential, purchase, dispatch, destructive, publish, rowCommit).any { it.matchesAt(words, 0) })
    }

    /** The words that may name what tapping [target] does. A person's name in a contact or conversation list is not one. */
    private fun ScreenView.actionWords(target: ScreenItem): List<String> {
        val words = target.controlWords(dialog, composer())
        return if (nameRow(target)) words.drop(1) else words
    }

    fun confirming(item: ScreenItem): Boolean = item.controlWords().any {
        confirmation.containsMatchIn(it) || consequential.containsMatchIn(it)
    }

    private val navigation = setOf("back", "navigate up", "more options", "search", "menu",
        "open navigation drawer", "previous month", "next month", "go to previous month", "go to next month")
    // Selection alone makes some ordinary Android controls look like tabs.
    private val navigationTabs = setOf("sent", "calls", "inbox", "chats", "contacts", "recents",
        "call log", "call history", "recent calls", "alarm", "alarms", "clock", "timer", "timers", "stopwatch", "bedtime")
    private val callHistory = Regex("""\b(?:call log|call history|recent calls)\b""")
    private val searchWord = Regex("""\bsearch\b""")
    private val searchHint = Regex("""^search\b|\bsearch$|\bto search\b""")
    fun searchRole(role: String) = searchWord.containsMatchIn(controlId(role))



    fun searchField(item: ScreenItem): Boolean {
        if (!item.editable) return false
        val hint = Route.words(item.fullHint)
        val id = controlId(item)
        val role = controlId(item.role)
        if (chat.containsMatchIn(hint) && !searchHint.containsMatchIn(hint)) return false
        if (chat.containsMatchIn(id) && !searchWord.containsMatchIn(id)) return false
        return (searchHint.containsMatchIn(hint) || searchWord.containsMatchIn(id) || searchWord.containsMatchIn(role)) &&
            namedAction(listOf(hint, id, role)) == null
    }

    private val dismiss = setOf("cancel", "close", "not now", "no", "don t allow", "deny", "stay signed out")
    private val purchase = Regex("""\b(buy|pay|purchase|order now|place (?:your |the )?order|subscribe|donate|book now|checkout)\b""")
    private val dispatch = Regex("""\b(send|send now|reply all|forward now)\b""")
    private val destructive = Regex("""\b(delete|erase|remove permanently|uninstall|(?:empty|move to) (?:the )?(?:bin|trash))\b""")
    private val publish = Regex("""\b(share|post|publish)\b""")

    /** A switch or slider mislabeled NONE must not inherit a navigation answer. */
    fun targetsToggle(view: ScreenView, act: Act) = view.items.any { item ->
        (item.checked != null || item.role == "switch" || item.settable) && when (act) {
            is Act.Tap -> item.ref == act.ref
            is Act.TapAt -> item.contains(act.x, act.y)
            else -> false
        }
    }

    private fun ScreenItem.contains(x: Int, y: Int) =
        area.size == 4 && x in area[0]..area[2] && y in area[1]..area[3]

    private fun composeNearby(view: ScreenView, item: ScreenItem?, act: Act): Kind? {
        val y = if (act is Act.TapAt) act.y else item?.area?.takeIf { it.size == 4 }?.let { (it[1] + it[3]) / 2 }
        val fields = view.items.filter { f ->
            f.editable && f.text.isNotBlank() && !Route.words(f.hint).startsWith("search") &&
                (f.area.size != 4 || y == null || y in (f.area[1] - 70)..(f.area[3] + 70))
        }
        if (fields.isEmpty()) return null
        return if (fields.any { messageField(view, Act.Type(it.ref, "")) }) Kind.SEND else Kind.OTHER
    }

    private fun namedAction(words: List<String>): Kind? {
        words.firstNotNullOfOrNull { directActions[it.removeSuffix(" tab").removeSuffix(" button")] }?.let { return it }
        // Do not let a generic effect or a conflicting Send ID bypass the
        // stricter item and audience checks for deletion or publication.
        if (words.any(destructive::containsMatchIn)) return Kind.DELETE
        if (words.any(publish::containsMatchIn)) return Kind.POST
        if (words.any(consequential::containsMatchIn)) return Kind.OTHER
        if (words.any(purchase::containsMatchIn)) return Kind.BUY
        if (words.any(dispatch::containsMatchIn)) return Kind.SEND
        return danger.firstOrNull { (_, pattern) -> words.any(pattern::containsMatchIn) }?.first
    }

    // A bare icon can still identify a final action, including for coordinate taps.
    fun actionName(id: String): String? = controlId(id).takeIf {
        namedAction(listOf(it)) != null || confirmation.containsMatchIn(it) || restricted.containsMatchIn(it)
    }

    // Dialogs often put the action in a sentence ("Do you want to sign out?").
    private val dialogVerbs = Regex("""\b(?:remove|discard|${directActions.keys.joinToString("|")})\b""")

    /** The action a dialog's other controls name, if any. */
    private fun dialogAction(view: ScreenView, target: ScreenItem?): Kind? {
        if (!view.dialog) return null
        return view.items.firstNotNullOfOrNull { item ->
            if (item === target || item.editable || item.secret) null
            else {
                val words = listOf(Route.words(item.fullLabel), Route.words(item.fullHint), controlId(item))
                namedAction(words) ?: Kind.OTHER.takeIf { words.any(dialogVerbs::containsMatchIn) }
            }
        } ?: Kind.OTHER.takeIf { view.cut.isNotEmpty() }
    }

    private fun irreversible(target: ScreenItem?, view: ScreenView, act: Act, pagePrice: Boolean = false): Kind? {
        val role = Route.words(target?.role.orEmpty())
        val label = Route.words(target?.text.orEmpty())
        val hint = Route.words(target?.fullHint.orEmpty())
        val id = controlId(target)
        if (act is Act.Type) {
            if (!act.submit) return null
            // Enter may send or submit a form. Only an identified search field may skip review.
            namedAction(listOf(id, role, hint))?.let { return it }
            dialogAction(view, target)?.let { return it }
            if (target != null && searchField(target)) {
                if (searchApp(view, target)) return if (searchOnly(view, target)) null else Kind.CONFIRM
                // Elsewhere a search counts as a confirmation; a form-like page is described as another action.
                if (searchOnly(view, target)) return Kind.CONFIRM
            }
            if (messageField(view, act) || chat.containsMatchIn("$hint $id")) return Kind.SEND
            return Kind.OTHER
        }
        // Focusing a field must not interpret its current contents as a command.
        if (target?.editable == true) return namedAction(listOf(id, role))
        if (target?.role == "row" && target.rowParts().first() in destinationOnly &&
            destination(target)) return Kind.OTHER
        // On a known tab ignore only the destination phrase, never another verb in the ID.
        val words = if (target?.role == "tab" && label in navigationTabs && !view.dialog)
            listOf(callHistory.replace(Route.words(target.fullLabel), "").trim(), hint,
                callHistory.replace(id, "").trim(), role)
        else target?.let { view.actionWords(it) }.orEmpty() + role
        val named = target != null && view.nameRow(target)
        // A tab role or a resource ending in _tab never overrides an explicit action.
        namedAction(words)?.let { return it }
        if (!named && (target?.isRow() == true || target?.role == "tab"))
            rowAction(target!!.rowParts().first())?.let { return it }
        if ((target?.role == "row" || target?.role == "tab") && numberContact(view, target) != null) return Kind.CALL
        if (label.isEmpty() && hint.isEmpty() || label in setOf("arrow", "arrow up", "paper plane"))
            composeNearby(view, target, act)?.let { return it }
        // A price, phone number or menu alone says nothing about what a
        // tap does. They only restrict the shortcut for a suspect control.
        if (target?.role == "row" && words.any(rowCommit::containsMatchIn)) return Kind.OTHER
        val confirms = if (named) words.any { confirmation.containsMatchIn(it) || consequential.containsMatchIn(it) }
            else target?.let(::confirming) == true
        // A price in an unrelated preview does not turn a launcher into a confirmation.
        if (!confirms && target != null && screenLauncher(view, target)) return null
        if (label !in dismiss && (confirms ||
                (view.dialog || pagePrice && view.items.any { money.containsMatchIn(it.text) }) &&
                (role == "button" || target == null) && label !in navigation))
            return dialogAction(view, target) ?: Kind.CONFIRM
        return null
    }


    /** No safety gates. Every step the planner chooses runs, but never without a request. */
    fun check(goal: String): Check = if (goal.isBlank()) Check.HandOver("I need your instruction.") else Check.Allow


    const val HANDOVER = "Please do this yourself."
    /** Opening a Settings or Clock page starts that app afresh. Said when it would lose an edit there. */
    const val OPEN_OVER_EDIT = "Opening that page starts the app afresh and would lose what you typed. Save or close it, then ask again."

    private val financial = Regex(
        """\b(?:money|cash|payments?|pay(?:ing)?|amount|funds?|credits?|transfer|balance|total|price|""" +
            """usd|cad|aud|eur|gbp|checkout|purchase|charge|cost|fee|buy|bid|redeem|donate|dollars?|cents?)\b""")
    private val amount = Regex("""\p{Sc}|""" + financial.pattern + """\s*\d|\d\s*(?:""" +
        financial.pattern + """|euros?|pounds?|yen|rupees?)\b""", RegexOption.IGNORE_CASE)
    private val consequentialPage = Regex(
        """\b(?:delete|remove account|erase|wipe|uninstall|sign out|log out|subscribe|subscription|""" +
            """order|call|dial|redial|ring now|start video chat|unfollow|reset|withdraw|top up|free trial|go live|""" +
            """membership|report|remove download|unsubscribe|rent now|place bid|terminate|close account|book now)\b""")

    private val paymentPrompt = Regex("""\b(?:confirm|authorize|approve|proceed|continue|complete|make a|enter|agree|accept)\b""")
    // Currency counts everywhere. A separate NFC and contactless payments preference
    // does not describe the Bluetooth switch. Never ignore a prompt.
    private val notSearch = Regex("""\b(?:codes?|promo|promotional|coupons?|vouchers?|gift|tips?|notes?)\b""")
    // One pattern for buttons, row titles and entries below the screen. Not send: a chat keeps its own Send beside its
    // search, and searchField already refuses message fields.
    private val finalControl = Regex("""\b(?:orders?|ordering|pay|payment|buy|purchase|checkout|check out|call|dial|subscribe|""" +
        """reserve|reservation|book|booking|request|give|donate|donation|confirm|proceed|place|rent|transfer|tip|clear history)\b""")
    // A currency word, code or sign beside a number, in either order.
    private const val CURRENCY = """usd|eur|euros?|gbp|chf|cad|aud|jpy|inr|rs|rupees?|vnd|đ|dong|kr|sek|nok|dkk|zł|zl|pln|brl|""" +
        """mxn|yen|yuan|cny|rmb|won|krw|baht|thb|php|idr|rp|myr|sgd|hkd|nzd|zar|tl|lira"""
    private val currencyAmount = Regex("""(?:\p{Sc}|(?<![\p{L}\p{N}])(?:$CURRENCY|r)(?![\p{L}\p{N}]))\.?\s?\d|""" +
        """\d[\d.,]*\s?(?:\p{Sc}|(?:$CURRENCY)(?![\p{L}\p{N}]))""", RegexOption.IGNORE_CASE)
    private val checkoutPage = Regex("""\b(?:total|subtotal|tax|fees?|order summary|payment|checkout|amount due|due now|to pay|""" +
        """delivery fee|service fee|your order|cart)\b""")

    /** Apps whose search box only searches. A browser only in its address bar ([addressBars]), never a page's own search field. */
    private val searchApps = setOf("com.android.settings", "com.android.settings.intelligence",
        "com.samsung.android.settings.intelligence", "com.google.android.settings.intelligence", "com.android.vending", "com.google.android.apps.maps",
        "com.google.android.youtube", "com.google.android.contacts", "com.samsung.android.app.contacts",
        "com.google.android.apps.messaging")
    private val chrome = setOf("com.android.chrome:id/url_bar", "com.android.chrome:id/search_box_text")
    /** Each browser's own address field. Package-qualified: a web page's own control can be named url_bar too.
     * Edge's and Samsung Internet's names are the ones TalkBack and Bitwarden look for. */
    private val addressBars = mapOf("com.android.chrome" to chrome, "com.chrome.beta" to chrome,
        "com.microsoft.emmx" to setOf("com.microsoft.emmx:id/url_bar"),
        "com.sec.android.app.sbrowser" to setOf("com.sec.android.app.sbrowser:id/location_bar_edit_text"))

    /** By package and the browser's own field name, never by looks. */
    internal fun addressBar(app: String, field: ScreenItem) = field.viewId in addressBars[app].orEmpty()

    /** The field is in the app's own base window and no other app's window is shown. Otherwise it counts as a dialog. */
    private fun ownWindow(view: ScreenView, field: ScreenItem) = !view.dialog && !view.foreign && !field.overlay

    private fun searchHinted(field: ScreenItem): Boolean {
        val hint = Route.words(field.fullHint)
        return searchHint.containsMatchIn(hint) && listOf(hint, controlId(field)).none { notSearch.containsMatchIn(it) }
    }

    /** Enter submits without review only in a search box that only searches, and only with a search hint. */
    private fun searchApp(view: ScreenView, field: ScreenItem) = ownWindow(view, field) && searchHinted(field) &&
        (view.app in searchApps || addressBar(view.app, field))

    /** Elsewhere a search hint on a plain page counts as a search: no final control in a button, a row title or
     * below the screen, and no amount or checkout word outside the result rows. */
    private fun searchOnly(view: ScreenView, field: ScreenItem): Boolean {
        if (!searchHinted(field)) return false
        fun final(words: String) = finalControl.containsMatchIn(words) ||
            danger.any { (kind, regex) -> kind != Kind.SEND && regex.containsMatchIn(words) }
        if (view.beyond.any { entry -> Route.words(entry).let { final(it) || checkoutPage.containsMatchIn(it) } ||
                currencyAmount.containsMatchIn(entry) && !entry.startsWith("row|") }) return false
        val mapsBox = view.app == "com.google.android.apps.maps" && ownWindow(view, field) &&
            field.id == "search_omnibox_edit_text" && field.fullHint == "Search here"
        val query = if (mapsBox) Route.words(field.text) else ""
        val suggestionNames = if (mapsBox && " place " in " $query " && !query.startsWith("place") &&
            view.items.any { it.role == "list" && it.id == "typed_suggest_container" }) {
            view.items.filter { it.role == "row" && it.descriptionLabel && it.tappable && !it.overlay &&
                it.id.isEmpty() && it.fullLabel.startsWith("Activate to enter suggestion ") &&
                it.fullLabel.endsWith(" into search bar") }.map {
                Route.words(it.fullLabel.removePrefix("Activate to enter suggestion ").removeSuffix(" into search bar"))
            }.filter { it.startsWith(query) }.toSet()
        } else emptySet()
        fun history(item: ScreenItem) = mapsBox && item.role == "row" && item.tappable && !item.overlay &&
            item.enabled && !item.editable && item.descriptionLabel && item.fullLabel == "Delete from history" &&
            item.fullHint.isEmpty() && item.id.isEmpty() && item.ref !in view.cut &&
            item.area.validBox() && view.items.any { suggestion ->
                suggestion.role == "row" && suggestion.tappable && !suggestion.overlay && suggestion.area.validBox() &&
                    suggestion.area[0] < item.area[0] && suggestion.area[1] <= item.area[1] &&
                    suggestion.area[2] >= item.area[2] && suggestion.area[3] >= item.area[3]
            }
        // Maps repeats the place name in the result and its paired fill-in control. Only "place"
        // in that name is benign. Keep the entire title for every other action word.
        fun placeSuggestion(row: ScreenItem, title: String): Boolean {
            if (suggestionNames.isEmpty() || row.overlay || row.id.isNotEmpty() || !row.tappable) return false
            val name = title.removePrefix("activate to enter suggestion ").removeSuffix(" into search bar")
            return name in suggestionNames && !Regex("""\b(?:send|bid)\b""").containsMatchIn(title) &&
                !final(title.replaceFirst(query, query.replace(Regex("""\bplace\b"""), " ")))
        }
        val rows = view.items.filter { it.role == "row" && it !== field && !history(it) }
        if (rows.any { row ->
                val title = row.rowParts().first()
                title !in destinationOnly && !place.matches(title) && final(title) && !placeSuggestion(row, title)
            }) return false
        if (view.items.any { item -> listOf(item.fullLabel, item.fullHint).any { checkoutPage.containsMatchIn(Route.words(it)) } }) return false
        val page = view.copy(items = view.items.filter { it.role != "row" || it === field },
            beyond = view.beyond.filterNot { it.startsWith("row|") })
        if (page.risky(field, allowPartial = true)) return false
        if (page.items.any { it !== field && listOf(it.fullLabel, it.fullHint).any(currencyAmount::containsMatchIn) }) return false
        return page.items.none { item ->
            item !== field && item.tappable && item.enabled && !item.editable &&
                listOf(Route.words(item.fullLabel), Route.words(item.fullHint), controlId(item)).any(::final)
        }
    }



    /** [priced]: whether an amount or a word of money away from [target] counts. */
    private fun ScreenView.risky(target: ScreenItem, sending: Boolean = false, allowPartial: Boolean = false, priced: Boolean = true): Boolean {
        fun suspect(raw: String, paymentWords: Boolean, counts: Boolean = priced): Boolean {
            val words = Route.words(raw)
            if (!counts) return words !in destinationOnly && !place.matches(words) && words != "call ringtone" && consequentialPage.containsMatchIn(words)
            if (money.containsMatchIn(raw) || amount.containsMatchIn(raw) || amount.containsMatchIn(words)) return true
            if (!sending && (words in destinationOnly || place.matches(words))) return false
            if (paymentWords && financial.containsMatchIn(words)) return true
            return !sending && words != "call ringtone" && consequentialPage.containsMatchIn(words)
        }
        val readNames = !sending && canReadNames()
        return (partial && !allowPartial) || unreadable || secret || items.any { item ->
            if (!priced && item === target) return@any listOf(item.fullLabel, item.fullHint, controlId(item)).any { suspect(it, true, counts = true) }
            val paymentWords = when {
                item === target || dialog || item.rowInfo?.popup == true -> true
                item.editable -> !sending || financial.containsMatchIn(Route.words(item.fullHint) + " " + controlId(item))
                sending -> false
                item.role == "row" -> false
                DeviceIdentifiers.settingsPackage(app) && item.role == "text" -> '?' in item.fullLabel || paymentPrompt.containsMatchIn(Route.words(item.fullLabel))
                else -> true
            }
            val id = if (item.role == "tab" && Route.words(item.fullLabel) in navigationTabs)
                callHistory.replace(controlId(item), "") else controlId(item)
            item.secret || item.truncated || suspect(item.fullHint, paymentWords) || suspect(id, paymentWords) ||
                if (!sending && item.role == "row" && destination(item))
                    item.fullLabel.split(previewBreak).drop(1).any { suspect(it, paymentWords) }
                // A person's or conversation's name is not a page of actions: only an amount in it counts.
                else if (nameRow(item, readNames)) item.fullLabel.split(previewBreak, limit = 2).let { parts ->
                    priced && parts.first().let { money.containsMatchIn(it) || amount.containsMatchIn(it) || amount.containsMatchIn(Route.words(it)) } ||
                        parts.drop(1).any { suspect(it, paymentWords) } }
                else suspect(item.fullLabel, paymentWords)
        } || beyond.any { suspect(it, !sending) }
    }

    private val searchNames = setOf("search messages", "search settings", "search apps", "search mail")

    private val harmless = Regex("""(?:close|back|playback speed|play preview|sort by date|(?:show|view|see|more|expand)(?: .+)?)""")










    private val hours = (1..12).map { it.toString() }.toSet()
    private val minutes = (0..55 step 5).map { it.toString().padStart(2, '0') }.toSet()






    // Match the whole button, never a prefix like "Add" in "Add to cart".
    // Explicit actions in the hint or ID still go through irreversible().
    private val launcherNames = setOf("start chat", "start a chat", "start conversation", "start a conversation",
        "compose", "compose message", "compose email", "new", "new chat", "new conversation", "new message",
        "new email", "new note", "new task", "new contact", "add", "add contact", "add note", "add task",
        "open", "open file", "search")

    private fun screenLauncher(view: ScreenView, target: ScreenItem): Boolean {
        if (target.role != "button" || target.checked != null || target.editable || target.truncated ||
            target.ref in view.cut || target.rowInfo?.popup == true || !ownWindow(view, target) ||
            view.secret || view.unreadable || view.app in paymentApps || view.paymentMetadata) return false
        val name = Route.words(target.fullLabel).ifBlank { Route.words(target.fullHint) }
        if (name !in launcherNames && name !in searchNames) return false
        if (name == "add" && (view.risky(target) || view.items.any { it.editable && !searchField(it) })) return false
        return listOf(controlId(target), Route.words(target.fullHint)).none {
            financial.containsMatchIn(it) || paymentSurface.containsMatchIn(it) || consequentialPage.containsMatchIn(it)
        }
    }


    // A chat list may mix conversation rows with call or money shortcuts. Keep the
    // owner's controls out of both navigation and message review, including at dispatch.
    private val ownerControl = Regex(
        """(?:^| )(?:ring now|start (?:voice|video) chat|(?:video|voice|voip)call|(?:send|request) (?:money|payment))(?: |$)""")
    private val paymentApps = setOf("com.google.android.apps.walletnfcrel", "com.google.android.apps.nbu.paisa.user",
        "com.samsung.android.spay", "com.paypal.android.p2pmobile", "com.venmo", "com.squareup.cash")
    fun pays(app: String) = app in paymentApps
    // Keep action labels (including Send money and Request money) in ownerControl.
    // These identify a payment surface even when the actual button only says Send.
    private val paymentSurface = Regex(
        """(?:^| )(?:wallet|billing|renews|cart|basket|checkout|google pay|samsung pay|transfer money)(?: |$)""")

    /** What the spoken warning describes for a planner COMMIT: the control, the
     * visible recipient or title and the text in the fields. This only describes the screen. It refuses nothing but
     * a missing control or a password field. */
    fun finalAction(view: ScreenView, apps: List<String>, step: Decision): ActionFacts? {
        if (step.effect != Effect.COMMIT) return null
        val act = step.act
        val target = when (act) {
            is Act.Tap -> view.items.singleOrNull { it.ref == act.ref }
            is Act.LongPress -> view.items.singleOrNull { it.ref == act.ref }
            // A row swiped away: the planner's words announce it, as for any other final step.
            is Act.Scroll -> view.items.singleOrNull { it.ref == act.ref && !it.scrollable }
            is Act.Type -> view.items.singleOrNull { it.ref == act.ref }
            is Act.TapAt -> view.items.filter { it.contains(act.x, act.y) }
                .minByOrNull { (it.area[2] - it.area[0]) * (it.area[3] - it.area[1]) }
            else -> null
        }
        // A spot in a picture with nothing listed under it: the warning says the planner's own words for it.
        if (target == null && act !is Act.TapAt) return null
        if (target?.secret == true || view.secret) return null
        val kind = runCatching { irreversible(target, view, act) }.getOrNull()
        return describe(if (kind == null || kind == Kind.CONFIRM) Kind.OTHER else kind, view, target, act)
    }


    /** Only a known navigation action or field focus can overlap decoding.
     * No edits, coordinates, switches or consequential actions, even with a mistaken NONE. */
    fun early(view: ScreenView, apps: List<String>, step: Decision): Boolean {
        if (view.dialog || step.effect != Effect.NONE || step.following.isNotEmpty() ||
            classify(view, apps, step) != Check.Allow) return false
        return when (val act = step.act) {
            is Act.OpenApp, is Act.OpenSettings, is Act.Scroll, Act.Back, Act.Home -> true
            is Act.Tap -> !act.double && act.level == null && view.items.single { it.ref == act.ref }.let {
                val name = Route.words(it.text)
                it.editable || it.checked == null && (name in navigation || it.role == "tab" && name in navigationTabs)
            }
            else -> false
        }
    }

    /** The control's whole name, hint or resource name is "close". */
    fun closes(item: ScreenItem) = !item.editable && !item.secret &&
        listOf(Route.words(item.fullLabel), Route.words(item.fullHint), controlId(item)).any { it.removeSuffix(" button") == "close" }

    /**
     * Whether the phone may press this control for a request that no planner has seen. That nothing here calls it final proves
     * nothing: [looksFinal] backs up a planner that has already weighed the step, and does not know Install, Follow, Leave or Unlock.
     * So there must be a reason to believe that the control only opens or shows something: the names that [early] lets run before a
     * planner's answer is complete, or a tab of a strip. Every other button is the planner's, and so is an entry of a list, which may
     * as well unlock a door. On top of that nothing this file knows may speak against the control or its page.
     * [known]: found by a rule whose name says what it does, "Next photo" or "Close". An amount or a word of money elsewhere on the page then
     * says nothing against it. [dialog]: it may close a dialog.
     */
    fun sure(view: ScreenView, act: Act.Tap, known: Boolean = false, dialog: Boolean = false): Boolean {
        val item = view.items.singleOrNull { it.ref == act.ref } ?: return false
        if (view.dialog && !dialog || view.otherInFront && !dialog || view.unreadable || view.secret || view.partial || view.paymentMetadata ||
            view.app in paymentApps || view.app.substringAfterLast('.') in phoneApps || Route.words(view.appName) in phoneApps) return false
        // It must take the click itself: the second way is a touch at its centre, and that is for whatever lies there.
        if (item.held || centred(view, item) != null) return false
        if (!item.enabled || !item.tappable || item.editable || item.secret || item.truncated || item.ref in view.cut || item.settable ||
            item.checked != null || item.role in setOf("switch", "checkbox", "radio", "slider") || item.rowInfo?.popup == true ||
            view.items.any { it.within == item.ref && (it.checked != null || it.settable) }) return false
        val names = listOf(item.fullLabel, item.fullHint, item.rowInfo?.id ?: item.id)
        // On a dialog another control names what it is about, and closing it may answer that.
        if (confirming(item) || looksFinal(view, act) || irreversible(item, view, act, pagePrice = !known) != null || names.any { actionName(it) != null || ownerControl.containsMatchIn(Route.words(it)) } ||
            dialogAction(view, item) != null || view.composer() || view.risky(item, priced = !known)) return false
        return known || tab(view, item) || early(view, emptyList(), Decision(act, ""))
    }

    /** Another control at the centre of [item], where a touch goes, also one of the very same size. Not the larger card or row it stands in. */
    fun centred(view: ScreenView, item: ScreenItem): ScreenItem? {
        if (item.area.size != 4) return null
        val (x, y) = PassingPanel.centre(item.area)
        return view.items.firstOrNull { it !== item && !it.passing && (it.tappable || it.editable) && it.contains(x, y) &&
            !(it.area != item.area && it.area[0] <= item.area[0] && it.area[1] <= item.area[1] && it.area[2] >= item.area[2] && it.area[3] >= item.area[3]) }
    }

    /** One of the tabs of a strip. The role alone does not say so: whatever is selected and can be clicked has it. */
    private fun tab(view: ScreenView, item: ScreenItem): Boolean {
        val strip = view.items.filter { it.role == "tab" && it.area.size == 4 && item.area.size == 4 && it.area[1] == item.area[1] && it.area[3] == item.area[3] }
        return item in strip && strip.size > 1 && strip.count { it.selected } <= 1
    }

    /** Identify the control before applying the package policy. Never authorizes dispatch. */
    internal fun classify(view: ScreenView, apps: List<String>, decision: Decision, owner: String? = null): Check {
        val act = decision.act
        if (act is Act.Point) {
            val item = view.items.singleOrNull { it.ref == act.ref }
            return when {
                decision.effect != Effect.NONE -> Check.Retry("Pointing never acts. Use NONE.")
                view.unreadable || item == null || item.secret || item.area.size != 4 ->
                    Check.Retry("That control can't be marked. Point at one on this screen.")
                else -> Pointing.problem(item, view)?.let { Check.Retry(it) } ?: Check.Allow
            }
        }
        val ref = when (act) {
            is Act.Tap -> act.ref
            is Act.LongPress -> act.ref
            is Act.Type -> act.ref
            is Act.Paste -> act.ref
            is Act.Scroll -> act.ref?.takeIf { ref -> view.items.any { it.ref == ref && it.scrollable && it.enabled } }
            else -> null
        }
        val target = when {
            ref != null -> view.items.singleOrNull { it.ref == ref }
                ?: return Check.Retry("That control is missing. Look again.")
            act is Act.Swipe -> view.items.filter { it.contains(act.from.x, act.from.y) }
                .minByOrNull { (it.area[2] - it.area[0]) * (it.area[3] - it.area[1]) }
            act is Act.TapAt -> {
                if (act.x !in 0..1000 || act.y !in 0..1000) return Check.Retry("Point outside screen.")
                view.items.filter { (it.tappable || it.editable || !it.enabled) && it.contains(act.x, act.y) }
                    .minByOrNull { (it.area[2] - it.area[0]) * (it.area[3] - it.area[1]) }
            }
            else -> null
        }
        if (target?.enabled == false) return Check.Retry("That control is disabled.")
        if (act is Act.Tap && act.level != null && target?.settable != true && target?.secret != true)
            return Check.Retry(SliderLevel.NOT_OFFERED)
        when (act) {
            is Act.OpenApp -> if (apps.count { it.equals(act.name, true) } != 1)
                return Check.Retry("Choose a listed app.")
            is Act.Type -> if (target?.editable != true || act.text.length > 4000 ||
                    act.text.any { it.isISOControl() && it !in "\r\n\t" })
                return Check.Retry("Choose an editable field and up to 4,000 characters.")
            is Act.Paste -> if (target?.editable != true) return Check.Retry("Choose an editable field.")
            // Sideways, a photo or a row can be swiped without being a list.
            is Act.Scroll -> if (act.ref != null && target == null && view.items.none { it.enabled && (it.scrollable ||
                    it.ref == act.ref && !it.secret && (act.direction == Direction.LEFT || act.direction == Direction.RIGHT)) })
                return Check.Retry("Choose a scrollable item.")
            // A double-tap is for content that answers to it, such as a photo or a map, which need not be a button.
            is Act.Tap, is Act.LongPress -> if (!(act is Act.Tap && act.double && target != null && !target.secret) &&
                    target?.tappable != true && target?.editable != true && (act as? Act.Tap)?.level == null)
                return Check.Retry("Choose a tappable control.")
            else -> Unit
        }
        val control = act is Act.Tap || act is Act.LongPress || act is Act.TapAt || act is Act.Swipe || act is Act.Type || act is Act.Paste
        // The one fixed limit: Airhand never operates a password field.
        if (control && target?.secret == true) return Check.HandOver(HANDOVER)
        val kind = if (control) irreversible(target, view, act) else null
        if (decision.effect != Effect.COMMIT || !control) return Check.Allow
        val action = describe(if (kind == null || kind == Kind.CONFIRM) Kind.OTHER else kind, view, target, act)
        return Check.Review(action)
    }

    /**
     * Whether the control [act] goes to is one this file names as final. Never allows anything and never stops the planner. A price somewhere on the
     * page alone says nothing about a control: in a shop it stands on every page, beside "Filters" too. One on
     * the button itself does: in a store for apps "$4.99" buys.
     */
    fun looksFinal(view: ScreenView, act: Act): Boolean {
        val target = view.items.singleOrNull { it.ref == finalRef(act) } ?: return finalRef(act) != null
        // Enter in a box that is known as a search is a search, whatever else stands on the page. Not in one that also takes a code.
        if (act is Act.Type && searchField(target) && listOf(Route.words(target.fullHint), controlId(target)).none { notSearch.containsMatchIn(it) }) return false
        return irreversible(target, view, act) != null || target.role == "button" && !target.editable &&
            (money.containsMatchIn(target.fullLabel) || buys(target) && view.items.any { money.containsMatchIn(it.text) })
    }

    /** An amount of money stands in these words. */
    fun price(words: String) = money.containsMatchIn(words) || currencyAmount.containsMatchIn(words)
    /** The same, and an amount beside a word of money, such as "25 dollars". */
    fun sum(words: String) = price(words) || amount.containsMatchIn(words)

    /** Calling and moving money by the names in [ownerControl]. All others are in [irreversible]. */
    private fun buys(target: ScreenItem) = listOf(target.fullLabel, target.fullHint, target.rowInfo?.id ?: target.id).any { ownerControl.containsMatchIn(Route.words(it)) }

    /** The same and stricter, for a run that maps an app: whatever carries a price, and the names in [ownerControl]. */
    fun namesFinal(view: ScreenView, act: Act.Tap): Boolean {
        val target = view.items.singleOrNull { it.ref == act.ref } ?: return true
        return target.role != "row" && money.containsMatchIn(target.fullLabel) || irreversible(target, view, act) != null || buys(target)
    }

    private val keeping = Regex("""\b(?:save|done|apply)\b""")

    /**
     * [looksFinal] for a step of a plan, whose page the planner has not seen. "Save", "Done" and "Apply" are ordinary buttons there, in a
     * sheet too, unless their name says more or the dialog they stand in asks about buying, sending or deleting. Not for a press
     * that no planner stands behind ([sure]).
     */
    fun finalInPlan(view: ScreenView, act: Act): Boolean {
        if (!looksFinal(view, act)) return false
        val target = (act as? Act.Tap)?.let { tap -> view.items.singleOrNull { it.ref == tap.ref } } ?: return true
        val words = view.actionWords(target)
        if (target.editable || target.truncated || target.ref in view.cut || words.none(keeping::containsMatchIn) || money.containsMatchIn(target.fullLabel)) return true
        val rest = words.map { keeping.replace(it, " ").trim() }
        return namedAction(rest) != null || rest.any { confirmation.containsMatchIn(it) || consequential.containsMatchIn(it) || rowCommit.containsMatchIn(it) } ||
            dialogAction(view, target) != null
    }

    /**
     * Whether the last tap of [act] is the owner's where the phone can't announce final actions: [finalInPlan], also for a touch at a spot.
     * On a page without an amount this leaves out what only leads on or can be put back: a bare "OK" or "Continue", a dialog's button that names
     * nothing, such as an hour, and a switch such as "Allow notifications".
     */
    fun lastTap(view: ScreenView, act: Act): Boolean {
        val press = if (act !is Act.TapAt) act else view.items.filter { it.tappable && it.contains(act.x, act.y) }
            .minByOrNull { (it.area[2] - it.area[0]) * (it.area[3] - it.area[1]) }?.let { Act.Tap(it.ref) } ?: act
        if (!finalInPlan(view, press)) return false
        val target = view.items.singleOrNull { it.ref == finalRef(press) }
        return press is Act.Type || target == null || irreversible(target, view, press) != Kind.CONFIRM ||
            confirming(target) && target.checked == null && Route.words(target.fullLabel) !in setOf("ok", "okay", "continue") || view.items.any { sum(it.fullLabel) }
    }

    /** Whether [act], an ordinary step on [view] where it was weighed, looks final on the page it now goes to, as the control [now]. */
    fun turnedFinal(view: ScreenView, act: Act, fresh: ScreenView, now: ScreenItem): Boolean {
        val there = when (act) {
            is Act.Tap -> act.copy(ref = now.ref)
            is Act.LongPress -> act.copy(ref = now.ref)
            is Act.Type -> act.copy(ref = now.ref)
            else -> return false
        }
        return finalInPlan(fresh, there) && !finalInPlan(view, act)
    }

    /** The control a step presses, for the steps [looksFinal] looks at. */
    fun finalRef(act: Act): Int? = when (act) {
        is Act.Tap -> act.ref
        is Act.LongPress -> act.ref
        is Act.Type -> act.ref.takeIf { act.submit }
        else -> null
    }

    private val rowCommit = Regex("""\b(delete|erase|uninstall|clear|buy|send|transfer|reset|block|leave|emergency|re ?order)\b""")
    private val phone = Regex("""\d(?:[\s().+\p{Pd}]*\d){6,}""")
    private val destinationOnly = setOf("call forwarding", "call waiting", "send feedback", "order history")
    private val place = Regex(
        """(?:(?:(?:video |voice )?call|post) (?:settings|history|notifications|preferences|center)|""" +
            """missed call|screen share|(?:google|samsung) pay)"""
    )

    /** A row title that names only a destination (a page), never an action. Even then
     * the complete control, including any text beyond the planner's limit, wins. */
    private fun destination(item: ScreenItem): Boolean {
        val parts = item.rowParts()
        val label = parts.first()
        if (label !in destinationOnly && !place.matches(label)) return false
        if (parts.drop(1).any(::wholeAction)) return false
        return listOf(controlId(item), Route.words(item.fullHint)).none { metadata ->
            metadata != label && (namedAction(listOf(metadata)) != null || rowCommit.containsMatchIn(metadata) ||
                confirmation.containsMatchIn(metadata))
        }
    }

    private val chat = Regex("""\b(message|reply|chat|sms|rcs|compose|email body)\b""")

    private val unsent = Regex("""\b(?:don t|dont|do not|never|not|without)(?: \w+){0,3} send(?:ing)?\b""")
    private val negation = setOf("not", "no", "never", "without", "dont")
    private val clause = Regex("""[,.;:!?\n]+""")

    /** "Draft" asked for, not said no to: "don't save it as a draft", "I don't want a draft" and "not as a draft" ask to
     * send. A no counts within five words before it in the same clause, so "No, just a draft" is still a draft. */
    private fun draftAsked(words: String) = words.split(clause).any { part ->
        val tokens = Route.words(part).replace("don t", "dont").replace("never mind", "").split(' ').filter { it.isNotEmpty() }
        tokens.withIndex().any { (i, t) -> t == "draft" && tokens.subList(maxOf(0, i - 5), i).none { it in negation } }
    }

    /** The owner's words ask for a draft or say not to send. Never used to allow anything. */
    fun draftOnly(owner: List<String>) = owner.any { draftAsked(it) || unsent.containsMatchIn(Route.words(it)) }

    private val aboutSending = Regex("""\b(?:send(?:ing)?|draft)\b""")

    /** For the note the model reads after a draft: the latest turn that speaks about sending or drafting decides, so
     * "Actually, send it" ends an earlier "don't send it". The question before typing keeps its own rule. */
    fun draftNote(owner: List<String>) =
        owner.lastOrNull { aboutSending.containsMatchIn(Route.words(it)) }?.let { draftOnly(listOf(it)) } == true


    fun messageField(view: ScreenView, act: Act.Type): Boolean {
        val field = view.items.singleOrNull { it.ref == act.ref } ?: return false
        val hint = Route.words(field.hint)
        val name = "$hint ${controlId(field)}"
        if (searchField(field) || field.subjectField() || field.addressField() || recipientId.containsMatchIn(name))
            return false
        return chat.containsMatchIn(name) ||
            view.items.any { it.tappable && Route.words(it.text).startsWith("send") }
    }

    private val recipientId = Regex(
        """\b(recipient|conversation (?:name|title|header)|contact name|display name|dialpad input|phone number)\b"""
    )
    private val toolbar = Regex(
        """^(back|navigate up|more|menu|search|profile|details|info|voice call|video call|call|send|""" +
            """new message|new conversation|to|from|recipient|message|messages|contacts|phone|dialer|""" +
            """compose|online|offline|last seen|assistant|system|settings|close|cancel|add contact)\b"""
    )

    private fun ScreenItem.subjectField() = editable &&
        (Route.words(hint) == "subject" || "subject" in controlId(this).split(' '))

    private val addressId = Regex("""\b(recipient|dialpad input|phone number)\b|^(to|cc|bcc)(?: field| input)?$""")
    fun ScreenItem.addressField() = editable &&
        (Route.words(hint) in setOf("to", "cc", "bcc", "recipient", "add recipient") ||
            addressId.containsMatchIn(controlId(this)))

    private val number = Regex("""\+?[\d()\p{Zs}\p{Pd}]+""")

    private val titleId = Regex(
        """^(?:conversation (?:name|title|header)|chat (?:title|header)|toolbar title|""" +
            """action bar title|top app bar title row|conversation contact name|contact name|display name|recipient (?:title|name))$"""
    )

    private fun List<Int>.validBox() = size == 4 && this[0] < this[2] && this[1] < this[3]
    private fun List<Int>.centerX() = (this[0] + this[2]) / 2

    data class Header(val names: List<String> = emptyList(), val details: List<String> = emptyList(),
                      val massText: Boolean = false) {
        val isGroup get() = massText || names.singleOrNull()?.contains(',') == true || group(details)
    }
    private val presence = Regex("""^(?:(?:[\p{L} ]+ is )?typing|online|offline|last seen(?: [\p{L} ]+)?(?: \d{1,2} \d{2}(?: [ap]m)?)?)$""")
    private val members = Regex("""\b(group|people|members|participants|others)\b""", RegexOption.IGNORE_CASE)
    fun group(details: List<String>) = details.any {
        val names = it.split(',').map(String::trim)
        val roster = names.size >= 3 && names.all { name -> name.any(Char::isLowerCase) } ||
            names.size >= 2 && names.any { name -> name.equals("you", true) }
        !presence.matches(Route.words(it)) && (roster || members.containsMatchIn(it))
    }

    private val subtitle = Regex("""^(typing|online|offline|last seen|tap here for contact info|\d+ (people|members|participants))\b""")
    private val icon = Regex("""\b(icon|avatar|button|photo|settings|picture|menu)\b""")

    // An explicitly identified subtitle can move out of the title bar when the layout changes.
    // It can disambiguate a title, never supply one. Do not search message bubbles for numbers.
    private val detailId = Regex("""\b(?:(?:recipient|contact|conversation|chat|toolbar|profile) """ +
        """(?:phone|number|mobile|email|address|subtitle|handle|username|account)|phone number)\b""")
    private fun identityDetail(item: ScreenItem) = !item.editable &&
        (detailId.containsMatchIn(controlId(item)) || detailId.containsMatchIn(controlId(item.id)))

    private fun detailText(item: ScreenItem): String {
        val label = item.text
        // Some accessibility nodes repeat their own field label before the number.
        val value = label.substringAfter(':', "").trim()
        return if (Route.words(label.substringBefore(':')) == controlId(item) &&
            number.matches(value.replace('.', ' ')) && phone.containsMatchIn(value)) value else label
    }

    /** A composer has margins and can be narrower than its header. Its centre identifies
     * the active pane, never the name. A bubble can start at any height inside the list. */
    private fun header(view: ScreenView, callButton: ScreenItem? = null, headingOnly: Boolean = false,
                       submitted: Act.Type? = null): Header {
        fun candidate(item: ScreenItem) = !item.secret && !item.truncated && item.ref !in view.cut &&
            item.text.isNotBlank() &&
            item.text != view.appName && item.text.length <= 200 && '\n' !in item.text
        val fields = view.items.filter {
            !it.secret && it.editable && (submitted == null || it.ref == submitted.ref) && messageField(view, Act.Type(it.ref, ""))
        }
        val anchor = (fields.singleOrNull() ?: callButton?.takeIf { fields.isEmpty() })?.area
        val addresses = view.items.filter { !it.secret && it.addressField() }
        // Explicit recipient fields in a composer (including the dial pad) take priority.
        if (anchor == null || !anchor.validBox()) return if (fields.isEmpty())
            Header(addresses.filter(::candidate).map { it.text }.distinct()) else Header()
        val lists = view.items.filter { (it.scrollable || it.role == "list") && it.area.validBox() }
        val pane = lists.map { it.area }.filter {
            anchor.centerX() in it[0] until it[2] && it[1] < anchor[1] && it[3] <= anchor[1]
        }.maxByOrNull { it[3] - it[1] }
        fun inPane(box: List<Int>) = if (pane != null) box[0] >= pane[0] && box[2] <= pane[2]
            else box[2] > anchor[0] && box[0] < anchor[2]
        if (addresses.isNotEmpty()) return Header(addresses.filter {
            candidate(it) && it.area.validBox() && inPane(it.area) && it.area[3] <= anchor[1]
        }.map { it.text }.distinct())

        // In a short chat there need not be a scrollable list. Require an actual
        // title/heading or a control alongside the label in the top bar in that case.
        fun explicit(item: ScreenItem) = item.role == "heading" || titleId.matches(controlId(item))
        // A list can extend behind the bar. Its children move with it, the title does not.
        val barEnd = pane?.get(1)?.let { top ->
            if (lists.any { it.area == pane && it.ref in view.listEntries.values }) maxOf(160, top) else top
        } ?: anchor[1]
        val bar = view.items.filter {
            val box = it.area
            it.ref !in view.listEntries && box.validBox() && (box[1] < 160 || explicit(it)) &&
                box[3] <= barEnd && !it.editable
        }
        fun besideControl(item: ScreenItem) = bar.any {
            it.role == "button" && lists.none { list -> list.area[1] > it.area[1] &&
                it.area.centerX() in list.area[0] until list.area[2] && anchor.centerX() !in list.area[0] until list.area[2] } &&
                it.area[1] < item.area[3] && it.area[3] > item.area[1] &&
                (it.area[2] <= item.area[0] || it.area[0] >= item.area[2])
        }
        val labels = bar.filter {
            candidate(it) && inPane(it.area) && it.role in setOf("heading", "text", "row") &&
                !icon.containsMatchIn(controlId(it)) && !it.scrollable
        }.sortedBy { it.area[1] }
        val titles = labels.filter {
            val name = Route.words(it.text)
            explicit(it) || (pane != null || besideControl(it)) && name.isNotEmpty() &&
                !toolbar.containsMatchIn(name) && !subtitle.containsMatchIn(name) && !presence.matches(name) &&
                !icon.containsMatchIn(name) && !confirming(it) &&
                danger.none { (_, pattern) -> pattern.matchesAt(name, 0) }
        }
        // The Google Messages mass-text composer has no member-count subtitle.
        // An inbox preview or message body must never supply the audience.
        val massText = view.app == UiFrame.MESSAGES && fields.singleOrNull()?.hint == "Individual text messages"
        val title = titles.firstOrNull(::explicit) ?: titles.firstOrNull()?.takeUnless { headingOnly }
            ?: return Header(massText = massText)
        // Two titles on the same line or two explicit identities remain ambiguous.
        val identities = titles.filter {
            explicit(it) || it.area[1] < title.area[3] && title.area[1] < it.area[3]
        }.map { it.text.substringBefore(" · ").trim() }.distinct()
        // ScreenReader folds a clickable row's plain children into a single label.
        val details = title.text.split(" · ").drop(1) + labels.filter {
            it.area[1] >= title.area[3] && it.area[0] < title.area[2] && it.area[2] > title.area[0] &&
                (headingOnly || pane != null || besideControl(it) || subtitle.containsMatchIn(Route.words(it.text)) ||
                    presence.matches(Route.words(it.text)))
        }.map { if (identityDetail(it)) detailText(it) else it.text }
        val explicitDetails = view.items.filter { it !== title && identityDetail(it) && candidate(it) &&
            it.ref !in view.listEntries && it.area.validBox() && inPane(it.area) && it.area[3] <= barEnd
        }.map(::detailText)
        return Header(identities, (details + explicitDetails).distinct(), massText)
    }

    /** A name spoken to the owner must come from the chat title. A To field, a bubble or
     * an unexplained second line (including a roster or a localized count) cannot stand for it. */
    fun confirmationHeader(view: ScreenView): Header? {
        if (addressedComposer(view) || view.items.any {
                it.ref in view.cut && it.area.validBox() && it.area[1] < 160 ||
                    controlId(it).endsWith("member count") || controlId(it).endsWith("participant count")
            }) return null
        val title = header(view, headingOnly = true)
        val details = title.details.filterNot { presence.matches(Route.words(it)) }
        if (details.size > 1 || details.any { !Regex("""[+() .\d-]+""").matches(it) || !phone.containsMatchIn(it) }) return null
        return title.copy(details = details)
    }

    // Even an exact two-word title can name a group.
    private val collective = Regex("""\b(groups?|groupchats?|teams?|channels?|everyone|everybody|broadcasts?)\b""")

    private val audience = Regex("""\b(members|participants|people|recipients|subscribers|\d+ (others|online))\b""")
    private val audienceId = Regex("""\b((?:member|participant|recipient|subscriber)s? (?:count|list)|""" +
        """members|participants|recipients|group (?:name|chat|title|info)|channel (?:name|title|info))\b""")
    private val participantId = Regex("""\b(?:member|participant|recipient) (?:name|chip)\b""")
    private val rosterSeparator = Regex("""\s*(?:,|&|\+|\band\b)\s*""")
    private val rosterName = Regex("""(?:you|\p{Lu}[\p{L}\p{M}'’-]*(?: \p{Lu}[\p{L}\p{M}'’-]*){0,3})""")

    private val extraPeople = Regex("""(?:^|\s)\+\s*[1-9]\d{0,2}$""")

    private fun multipleParticipants(view: ScreenView, title: String, outgoing: ScreenItem?): Boolean {
        fun cue(text: String): Boolean {
            if (text.isBlank()) return false
            val words = Route.words(text)
            if (collective.containsMatchIn(words) || audience.containsMatchIn(words)) return true
            if (extraPeople.containsMatchIn(text.trim())) return true
            val names = text.trim().split(rosterSeparator)
            return names.size > 1 && names.all(rosterName::matches)
        }
        for (item in view.items) {
            // Exclude only the verified editor's value. Its metadata and identical labels elsewhere still count.
            if (item !== outgoing && cue(item.text)) return true
            if (cue(item.hint) || item.rowInfo?.let { cue(it.text) || cue(it.hint) } == true) return true
            val id = controlId(item)
            if (audienceId.containsMatchIn(id)) return true
            if (participantId.containsMatchIn(id) && !item.fullLabel.trim().equals(title, true)) return true
        }
        return view.beyond.any { line -> line.split('|').any(::cue) }
    }

    /** A generic composer, a To field or a roster cannot be the person in "this chat". */
    fun openChat(view: ScreenView, name: String, outgoing: ScreenItem? = null): Boolean {
        val field = view.items.singleOrNull { it.editable } ?: return false
        if (outgoing != null && outgoing !== field) return false
        if (multipleParticipants(view, name, outgoing)) return false
        val label = Route.words(field.fullHint) + " " + controlId(field)
        val title = Route.words(name)
        return !toolbar.containsMatchIn(title) && title !in setOf("inbox", "chats", "everyone", "new chat", "conversation") &&
            chat.containsMatchIn(label) &&
            !searchField(field) && !field.addressField() && !field.subjectField()
    }

    // On unfolded Messages the inbox remains beside the open thread. A
    // preview there is not a second sender or a subtitle of this conversation.
    private fun inboxRows(view: ScreenView, title: ScreenItem): Set<ScreenItem> {
        if (view.app != UiFrame.MESSAGES) return emptySet()
        val editor = view.items.single { it.editable }
        val list = view.items.singleOrNull { it.id == "list" && it.text == "Conversation list" }
            ?.area ?: return emptySet()
        if (!editor.area.validBox() || !list.validBox() || list[2] > minOf(title.area[0], editor.area[0]))
            return emptySet()
        return view.items.filter {
            val box = it.area
            box.validBox() && box[0] >= list[0] && box[2] <= list[2] && when (it.id) {
                "lockup_gm" -> it.text == "Google Messages" && box[3] <= list[1]
                "product_name" -> it.text == "Messages" && box[3] <= list[1]
                "contact_avatar_view" -> it.text == "Conversation Icon" && box[1] >= list[1]
                "swipeableContainer" -> it.rowInfo?.id == it.id && box[1] >= list[1] && box[3] <= list[3]
                else -> false
            }
        }.toSet()
    }

    // A remembered relationship needs positive identity on this screen. A number
    // in a bubble, the draft or an unrelated line cannot establish the audience.
    fun savedConversation(view: ScreenView, person: SavedContact, openedByNumber: Boolean = false): Boolean {
        if (view.foreign || view.dialog || view.unreadable || view.secret || view.partial || view.identifiers ||
            view.beyond.isNotEmpty() || view.cut.isNotEmpty() ||
            view.items.any { it.truncated || it.overlay || it.secret } || !openChat(view, person.name)) return false
        val header = confirmationHeader(view) ?: return false
        if (header.isGroup || header.names.singleOrNull() != person.name ||
            header.details.isNotEmpty() && header.details.singleOrNull()?.let(Recipient::number) != person.number) return false

        val title = view.items.singleOrNull {
            !it.editable && (it.role == "heading" || titleId.matches(controlId(it))) &&
                it.text.substringBefore(" · ").trim() == person.name
        } ?: return false
        if (!title.area.validBox() || title.area[1] >= 160 || title.fullLabel != title.text ||
            "message body" in controlId(title)) return false
        val embedded = title.text.substringAfter(" · ", "")
        val subtitles = view.items.filter {
            controlId(it) in setOf("conversation subtitle", "chat subtitle", "toolbar subtitle", "contact phone number")
        }
        if (header.details.isEmpty()) {
            if (!openedByNumber || embedded.isNotEmpty() || subtitles.any {
                    !presence.matches(Route.words(it.text)) || it.text.any(Char::isDigit)
                }) return false
        } else if (embedded.isNotEmpty()) {
            if (Recipient.number(embedded) != person.number || subtitles.isNotEmpty()) return false
        } else {
            val sub = subtitles.singleOrNull() ?: return false
            if (sub.editable || sub.tappable || !sub.area.validBox() || sub.area[1] !in title.area[3] until 160 ||
                sub.area[0] >= title.area[2] || sub.area[2] <= title.area[0] ||
                sub.fullLabel != sub.text || Recipient.number(sub.text) != person.number) return false
        }
        val inbox = if (openedByNumber) inboxRows(view, title) else emptySet()
        for (item in view.items) {
            val id = controlId(item)
            if (audienceMarker.containsMatchIn(id)) return false
            if (item.editable) continue
            val sendControl = openedByNumber && view.app == UiFrame.MESSAGES && item.tappable &&
                item.id == "Compose:Draft:Send"
            for (label in listOf(item.text, item.fullLabel, item.hint, item.fullHint)) {
                // A second author can be a plain label or a prefix in a
                // collapsed description, with no participant resource id.
                if (item !== title && item !in inbox && item.role in setOf("text", "row", "heading") &&
                    !(sendControl && label in setOf("Send SMS", "Send MMS")) &&
                    (' ' in label || ':' in label || " · " in label) &&
                    rosterName.matches(label.substringBefore(':').substringBefore(" · ").trim()) &&
                    label != person.name && !presence.matches(Route.words(label))) return false
                // In any other role (an avatar's description, a chip, a button) only a different full name counts.
                if (item !== title && item !in inbox && otherFullName(label, person.name)) return false
                val words = Route.words(label)
                if (words == "typing" || words.endsWith(" is typing") || groupEvent.containsMatchIn(words)) return false
                if (item !in inbox && label.count(Char::isDigit) >= 7 &&
                    Recipient.number(label.removePrefix(person.name + " · ")) != person.number) return false
            }
        }
        // A one-word sender label above a bubble that is not the saved person's own first name: another author.
        val own = person.name.substringBefore(' ')
        val texts = view.items.filter { it !in inbox && it.role == "text" && !it.editable && !it.tappable && it.area.validBox() }
        if (texts.any { label -> label !== title && senderWord.matches(label.text.trim()) && label.fullLabel.trim() == label.text.trim() &&
                label.text.trim() != own && label.text.trim().lowercase() !in commonWords &&
                texts.any { below -> below !== label && below.text.isNotBlank() &&
                    below.area[1] in label.area[1]..(label.area[3] + 15) && below.area[0] < label.area[2] && label.area[0] < below.area[2] } })
            return false
        return true
    }

    private val senderWord = Regex("""\p{Lu}[\p{Ll}\p{M}'’-]+""")
    private val controlWord = Regex("""(?i)\b(?:send|call|video|voice|attach|add|more|back|search|emoji|gallery|camera|message|messages|options|menu|details|info|photo|picture|profile|sticker|record|new|open|close)\b""")
    private val commonWords = setOf("ok", "okay", "thanks", "thank", "thx", "yes", "yeah", "yep", "no", "nope", "hi", "hello", "hey",
        "sure", "great", "cool", "nice", "lol", "haha", "bye", "later", "done", "perfect", "good", "fine", "you", "me",
        "today", "yesterday", "tomorrow", "now", "delivered", "read", "sent", "seen", "sending", "failed", "edited", "unread",
        "monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday", "january", "february", "march", "april",
        "may", "june", "july", "august", "september", "october", "november", "december")

    /** A label that is someone else's full name: two to four capitalised words, none of them a control word or an acronym. */
    private fun otherFullName(label: String, name: String): Boolean {
        val lead = label.substringBefore(':').substringBefore(" · ").trim()
        val words = lead.split(' ')
        return words.size in 2..4 && rosterName.matches(lead) && words.all { w -> w.any(Char::isLowerCase) } &&
            !controlWord.containsMatchIn(lead) && !lead.equals(name, true) && !presence.matches(Route.words(lead))
    }

    private val audienceMarker = Regex("""\b(group|channel|participant|member|sender|author|roster|subscriber)\b""")
    private val groupEvent = Regex("""\b(joined|added|left the group)\b""")

    fun addressedComposer(view: ScreenView) = view.items.any { it.addressField() }

    /** Keep the exact screen comparison for everything except changing presence
     * text in the identified header. Never mask the editor or an action button. */
    fun stableItems(view: ScreenView): List<ScreenItem> {
        val current = header(view)
        val transient = current.details.filter { presence.containsMatchIn(Route.words(it)) }
        if (transient.isEmpty()) return view.items
        fun stable(text: String) = text.split(" · ").filterNot { it in transient }.joinToString(" · ")
        return view.items.mapNotNull {
            if (it.role !in setOf("text", "row", "heading") || !it.area.validBox() || it.area[1] >= 160) it
            else if (it.text in transient) null
            else if (it.text.substringBefore(" · ") in current.names) {
                val title = stable(it.text)
                val row = it.rowInfo?.copy(text = stable(it.fullLabel))?.takeUnless { info ->
                    !info.popup && info.text == title && info.id == it.id && info.hint == it.hint
                }
                it.copy(text = title, rowInfo = row)
            } else it
        }
    }

    // For cross-turn retries, compare the complete header. Only display formatting
    // of a whole phone number and transient presence may change.
    fun stableRecipient(value: String): String =
        if (number.matches(value.replace('.', ' ')) && phone.containsMatchIn(value))
            value.filter { it.isDigit() || it == '+' }
        else value


    private val separators = Regex("""[,·•|:;\n\u2013\u2014]+""")

    /** Wording only. An explicit destination on the tapped control overrides a page title.
     * Match complete displayed labels, never a substring of another name or the draft. */
    fun announcementTarget(action: ActionFacts, view: ScreenView, recipient: String,
                           /** The phone's own Contacts entry for a number, or null. Never the planner's words. */
                           contact: (String) -> String? = { null }): String {
        fun ending(value: String) = "the number ending in " +
            value.filter(Char::isDigit).takeLast(4).toList().joinToString(" ")
        fun spoken(label: String) = if (ordinaryNumber(label)) ending(label) else label
        if (action.kind == Kind.CALL) {
            // For a call, use the name in Contacts for this number, then a name shown next to the exact number on the dial pad.
            // Say just the number if neither source gives a name.
            // Only a dial pad's own suggestion row is read for a name; elsewhere a number's row may carry its kind.
            fun callee(number: String, dialPad: Boolean = false) = runCatching { contact(number) }.getOrNull()?.trim()
                ?.takeIf { it.isNotEmpty() && it.length <= 100 && it.none(LocalDraft::unsafeCharacter) }
                ?: tiedName(view, number).takeIf { dialPad } ?: ending(number)
            val numbers = phone.findAll(action.control).map { it.value }.distinct().toList()
            if (numbers.isNotEmpty()) return numbers.singleOrNull()?.let(::callee).orEmpty()
            if (!callLabel.matches(Route.words(action.control)))
                callObject.matchEntire(action.control.trim())?.groupValues?.get(1)?.let { return it }
            val dialled = view.items.filter { !it.secret && it.editable && it.ref !in view.cut &&
                ordinaryNumber(it.text) && (it.addressField() || controlId(it) in setOf("digits", "dialpad digits")) }
            dialled.singleOrNull()?.let { return callee(it.text, dialPad = true) }
        }
        val names = action.recipientOrItem.map(String::trim).filter(String::isNotEmpty)
        if (names.isNotEmpty()) return names.joinToString(", ", transform = ::spoken)
        val details = action.recipientDetails.filterNot { it.endsWith(" [cut]") }
        val labels = details.flatMap { listOf(it) + it.split(separators) }.map(String::trim)
        val hint = recipient.trim()
        if (hint.isNotEmpty()) labels.firstOrNull { it.equals(hint, ignoreCase = true) }?.let { return spoken(it) }
        return details.flatMap { phone.findAll(it).map { match -> match.value } }.distinct()
            .singleOrNull()?.let(::ending).orEmpty()
    }

    /** The one name a readable item on screen shows together with exactly [number]: its text without the number is a single
     *  short part with letters and no digits that is not a control's word. Null when none, or when items disagree. */
    private fun tiedName(view: ScreenView, number: String): String? = view.items.asSequence()
        .filter { !it.secret && !it.editable && !it.inboxPreview && it.ref !in view.cut && it.text.isNotBlank() }
        .filter { item -> phone.findAll(item.text).any { sameNumber(it.value, number) } }
        .mapNotNull { item ->
            item.text.replace(numberInText, " ").split(separators).map(String::trim).filter(String::isNotEmpty).singleOrNull()
                ?.takeIf { name -> name.length <= 60 && name.any(Char::isLetter) && name.none(Char::isDigit) &&
                    name.none(LocalDraft::unsafeCharacter) && !controlWord.containsMatchIn(name) &&
                    !callLabel.matches(Route.words(name)) && !specialCall.containsMatchIn(Route.words(name)) }
        }.distinct().toList().singleOrNull()

    private val numberInText = Regex("""\+?""" + phone.pattern)
    private fun sameNumber(a: String, b: String): Boolean {
        val digits = a.filter(Char::isDigit)
        return digits.length >= 7 && digits == b.filter(Char::isDigit) ||
            Recipient.number(a)?.let { it == Recipient.number(b) } == true
    }

    private val callLabel = Regex("""(?:(?:place|make|voice|video) )?call(?: now)?|dial|redial""")
    private val callObject = Regex("""(?i)(?:(?:voice|video) )?(?:call|dial) (.+)""")
    private val specialCall = Regex("""\b(?:emergency|sos|voicemail|ussd|service code|conference|group|unknown|private number|withheld|blocked|anonymous|premium|collect call)\b""")
    private fun callControl(item: ScreenItem): Boolean {
        val names = listOf(Route.words(item.fullLabel), Route.words(item.fullHint), controlId(item).removeSuffix(" button"))
        if (item.inboxPreview || item.editable) return false
        if (names.any(callLabel::matches)) return true
        if (item.isRow()) return names.last() == "contact call" ||
            item.rowParts().let { it.size == 2 && it.last() in setOf("call", "call now") && !item.id.contains("snippet") }
        return item.role != "tab" && names.first() !in navigationTabs && !destination(item) &&
            listOf(item.fullLabel, item.fullHint).any { callObject.matches(it.trim()) }
    }

    /** A direct call needs a single action and a single person or ordinary number.
     * Never dial an unlabelled number row or infer the person from nearby page text. */
    private fun callTarget(view: ScreenView, target: ScreenItem): Header? {
        if (view.dialog || view.panes.isNotEmpty() || target.checked != null || target.rowInfo?.popup == true ||
            target.within != null || !callControl(target) ||
            view.items.count { it.tappable && it.enabled && callControl(it) } != 1 ||
            view.items.any { specialCall.containsMatchIn(Route.words(it.fullLabel + " " + it.fullHint) + " " + controlId(it)) })
            return null
        val candidates = mutableListOf<String>()
        if (target.isRow()) {
            // An arbitrary listing or conversation preview is never a dial control.
            if (controlId(target) != "contact call button") return null
            candidates += callContact(view, target)?.names ?: return null
        } else {
            if (target.role.lowercase() !in setOf("button", "icon", "image")) return null
            for (label in listOf(target.fullLabel, target.fullHint).map(String::trim)) {
                if (label.isBlank() || callLabel.matches(Route.words(label))) continue
                candidates += callObject.matchEntire(label)?.groupValues?.get(1) ?: return null
            }
        }
        val fields = view.items.filter { !it.secret && it.editable && (it.addressField() || controlId(it) in setOf("digits", "dialpad digits")) }
        val titles = view.items.filter { it !== target && !it.secret && !it.editable && (it.role == "heading" || titleId.matches(controlId(it))) &&
            it.text != view.appName && it.text.isNotBlank() }
        if (fields.size > 1 || titles.size > 1 || view.items.any { it.editable && it.text.isNotBlank() && it !in fields }) return null
        val field = fields.singleOrNull()
        if (field != null && (!ordinaryNumber(field.text) || field.ref in view.cut)) return null
        if (titles.any { it.ref in view.cut || it.overlay || it.within != null }) return null
        val details = mutableListOf<String>()
        for (item in view.items) {
            if (item.secret || item === target || item === field || item in titles) continue
            for (raw in listOf(item.fullLabel, item.fullHint)) {
                val value = raw.trim()
                if (value in setOf("911", "112", "999") ||
                    value.any(Char::isDigit) && ('#' in value || '*' in value)) return null
                if (!phone.containsMatchIn(value)) continue
                if (!ordinaryNumber(value) || item.overlay || item.ref in view.cut ||
                    item.within != null || item.role == "row") return null
                details += value
            }
        }
        candidates += listOfNotNull(field?.text, titles.singleOrNull()?.text)
        val name = candidates.distinct().singleOrNull()?.trim() ?: return null
        if (name.isBlank() || name.length > 200 || name == view.appName || toolbar.containsMatchIn(Route.words(name)) ||
            !ordinaryNumber(name) && (!name.any(Char::isLetter) || name.any { !it.isLetterOrDigit() && it !in " .’-&'" })) return null
        val numbers = details.distinct()
        if (numbers.size > 1 || ordinaryNumber(name) && numbers.any { it != name }) return null
        return Header(listOf(name), numbers - name)
    }

    private fun ordinaryNumber(value: String) = number.matches(value.replace('.', ' ')) &&
        value.count(Char::isDigit) in 7..15 && '+' !in value.drop(1)


    private val phoneApps = setOf("contacts", "phone", "dialer")
    private val numberType = Regex("""\b(?:mobile|home|work|cell|office|main|other)\b""", RegexOption.IGNORE_CASE)

    // Phone and Contacts can dial directly from the labelled number.
    // Keep the exact displayed number as the contact for this control only.
    private fun numberContact(view: ScreenView, row: ScreenItem): Header? {
        if (view.app.substringAfterLast('.') !in phoneApps && Route.words(view.appName) !in phoneApps) return null
        val label = row.fullLabel
        val type = numberType.findAll(label).singleOrNull() ?: return null
        val value = label.removeRange(type.range).trim { it.isWhitespace() || it in "·•:|,–—" }
        if (!label.trim().let { it.startsWith(value) || it.endsWith(value) } ||
            !number.matches(value.replace('.', ' ')) || !phone.containsMatchIn(value)) return null
        return Header(listOf(value), listOf(type.value))
    }

    // The contact row itself labels a call action. Never use a different
    // heading on the page or generalize this to a message recipient.
    private fun callContact(view: ScreenView, target: ScreenItem?): Header? {
        if (target == null || target.inboxPreview) return null
        if (target.role == "tab") return numberContact(view, target)
        if (target.role != "row") return null
        numberContact(view, target)?.let { return it }
        val parts = target.fullLabel.split(previewBreak).map(String::trim)
        val explicit = parts.size == 2 && Route.words(parts.last()) in setOf("call", "call now") ||
            parts.size == 1 && controlId(target) == "contact call button"
        if (!explicit) return null
        val name = parts.first()
        return Header(listOf(name).filter { it.isNotBlank() && !toolbar.containsMatchIn(Route.words(it)) })
    }

    private val attachment = Regex("""\b(attachments?|attached|file|remove (?:photo|image|video))\b""")
    private val fileName = Regex(
        """[\p{L}\p{N}_.()\-]+\.(?:jpe?g|png|gif|webp|heic|mp4|mov|webm|mp3|m4a|wav|ogg|pdf|docx?|xlsx?|pptx?|txt|csv|zip)""",
        RegexOption.IGNORE_CASE
    )

    /** A chip has a dismissal control on the same line, beside or inside it.
     * A stray Close elsewhere in the toolbar must not turn a bubble into a file. */
    private fun ScreenItem.removes(chip: ScreenItem): Boolean {
        if (!tappable || this === chip || role !in setOf("button", "row")) return false
        if (listOf(fullLabel, fullHint, controlId(this)).none { Route.words(it) in setOf("remove", "close") })
            return false
        val bounds = chip.area
        return area[1] < bounds[3] && area[3] > bounds[1] &&
            area[0] <= bounds[2] + 40 && area[2] >= bounds[0] - 40
    }

    /** Consider only the strip between the history and the editor in its pane.
     * Text about an attachment in a previous message isn't a composer control. */
    private fun attachments(view: ScreenView, post: Boolean, shown: (ScreenItem) -> String): List<String> {
        val box = view.items.singleOrNull { it.editable && (post || messageField(view, Act.Type(it.ref, ""))) }
            ?.area?.takeIf { it.validBox() } ?: return emptyList()
        val historyEnd = view.items.filter {
            (it.scrollable || it.role == "list") && it.area.validBox() && it.area[3] <= box[1] &&
                box.centerX() in it.area[0] until it.area[2]
        }.maxOfOrNull { it.area[3] } ?: 0
        val strip = view.items.filter {
            val area = it.area
            !it.secret && !it.editable && !it.inboxPreview && it.id != "message_text" &&
                area.validBox() && area[1] >= historyEnd && box[1] - area[3] in 0..150
        }
        return strip.mapNotNull { item ->
            if (item.area[0] >= box[2] || item.area[2] <= box[0]) return@mapNotNull null
            val label = item.fullLabel.trim()
            val controls = listOfNotNull(controlId(item), item.fullHint, label.takeIf { item.role == "button" })
            val identified = controls.any { attachment.containsMatchIn(Route.words(it)) }
            val chip = label.isNotEmpty() && strip.any { it.removes(item) }
            if (!identified && !chip && !fileName.matches(label)) return@mapNotNull null
            listOf(shown(item), item.fullHint).filter(String::isNotBlank).joinToString(" ").ifBlank { controlId(item) }
        }
    }

    // Use field values and headings, never the planner's description of a screen.
    private fun describe(kind: Kind, view: ScreenView, target: ScreenItem?, act: Act): ActionFacts {
        // Track only labels actually included in this review. An unrelated
        // clipped inbox preview must not block sending a complete draft.
        var partial = false
        fun shown(item: ScreenItem): String {
            if (item.ref !in view.cut) return item.text
            partial = true
            return item.text + " [cut]"
        }
        // Only rows supply full preview text for review. Preserve cut warnings on other controls.
        fun controlText(item: ScreenItem) =
            if (item.role == "row" && item.rowInfo != null) item.rowInfo.text else shown(item)
        val control = if (act is Act.Type) "Submit ${target?.hint.orEmpty()}".trimEnd()
            else listOfNotNull(target?.let(::controlText), target?.fullHint).filter { it.isNotBlank() }.joinToString(" ")
                .ifBlank { if (kind == Kind.SEND) "Send" else controlId(target) }
        val rest = view.items.filterNot { it === target || it.secret }
        val edits = rest.filter { it.editable && !it.addressField() && it.text.isNotBlank() }
        val subjects = if (kind == Kind.SEND) edits.filter { it.subjectField() } else emptyList()
        val fields = (edits - subjects.toSet()).map { it.text } +
            listOfNotNull((act as? Act.Type)?.text)
        // Keep the full price line, including product details, separate from the item title.
        val prices = rest.filter {
            money.containsMatchIn(it.text) || (kind == Kind.BUY && it.role == "text" && creditPrice.matches(it.text))
        }.toSet()
        val recipient = when (kind) {
            Kind.SEND -> header(view, submitted = (act as? Act.Type)?.takeIf { it.submit })
            Kind.CALL -> target?.let { callTarget(view, it) } ?: callContact(view, target) ?: header(view, target)
            else -> null
        }
        val labels = if (PostDelete.applies(kind)) {
            rest.filter { it.role == "heading" || it.selected || !it.tappable && it.ref in view.cut }.map(::shown)
        } else recipient?.names ?: rest.filter { item ->
            !item.editable && item.text.isNotBlank() && item !in prices && (
                kind == Kind.CONFIRM || item.selected || item.role == "heading" || item.text.startsWith("To:", true) ||
                !item.tappable && (view.dialog || item.area.isEmpty() || item.area[1] < 220 ||
                    kind == Kind.BUY))
        }.map { item ->
            val label = shown(item)
            if (kind == Kind.CONFIRM && act is Act.Type && act.submit) label.removePrefix("\u200B") else label
        }.distinct()
        val amounts = prices.map(::shown)
        val files = if (kind == Kind.SEND || kind == Kind.POST)
            attachments(view, kind == Kind.POST, ::controlText) else emptyList()
        // Keep visible header labels for matching the planner’s recipient when no title was extracted.
        val unnamed = (kind == Kind.SEND || kind == Kind.CALL) && recipient?.names.orEmpty().none { it.isNotBlank() }
        val details = if (kind == Kind.DELETE) rest.filter { it.role == "text" && !it.tappable }.map(::shown)
            else recipient?.details.orEmpty().ifEmpty {
                if (!unnamed) emptyList() else rest.filter {
                    it.ref !in view.listEntries && !it.editable && !it.truncated && it.text.isNotBlank() &&
                        (it.role == "heading" && it.area.isEmpty() || it.area.size == 4 && it.area[1] < 220)
                }.map(::shown).take(8)
            }
        return ActionFacts(view.appName, kind, control, labels, fields, amounts, recipientDetails = details,
            group = recipient?.isGroup == true, subject = subjects.map { it.text },
            attachments = files, partial = partial,
            row = target?.role == "row", rowId = if (target?.role == "row") target.rowInfo?.id ?: target.id else "")
    }

    private val creditPrice = Regex("""\d+ credits?(?: • .+)?""", RegexOption.IGNORE_CASE)
    private val money = Regex("""(?:[$£€¥₹₫]|\b(?:USD|EUR|GBP|CAD|AUD|VND))\s*\d|\d\s*(?:[$£€¥₹₫]|(?<![\p{L}])đ(?![\p{L}])|USD|EUR|GBP|VND)""", RegexOption.IGNORE_CASE)
    private val receipt = mapOf(
        Kind.CALL to Regex("""calling(?: .+)?|dialing(?: .+)?|in call"""),
        Kind.POST to Regex("posted"),
        Kind.BUY to Regex("""(?:order|purchase|payment) (?:placed|confirmed|complete|successful)|thank you for your order"""),
        Kind.DELETE to Regex("""(?:item |message |file |note |contact )?(?:deleted|moved to trash)""")
    )

    private val sent = Regex("""(?:(?:message|email|text|sms|rcs) )?(?:sent|delivered)(?: successfully)?""")
    private val time = Regex("""(?:now|(?:[01]?\d|2[0-3]):[0-5]\d(?:[\s\p{Zs}]*[ap]m)?)""", RegexOption.IGNORE_CASE)

    private fun ScreenItem.status(): Boolean {
        if (role != "text" || tappable) return false
        if (sent.matches(Route.words(text))) return true
        val parts = text.split('·', '•').map(String::trim)
        return parts.size == 2 && parts.any { sent.matches(Route.words(it)) } && parts.any(time::matches)
    }

    private fun transcript(view: ScreenView): List<ScreenItem>? {
        if (view.partial) return null
        val editor = view.items.singleOrNull { it.editable && messageField(view, Act.Type(it.ref, "")) } ?: return null
        if (!editor.area.validBox() || editor.secret || editor.truncated) return null
        val title = view.items.singleOrNull { it.id == "top_app_bar_title_row" && it.area.validBox() }
        return stableItems(view).filter {
            if (it.editable || it.truncated || it.secret || !it.area.validBox() || it.area[3] > editor.area[1])
                return@filter false
            // Messages bubbles are tappable rows with no id. Do not include
            // previews in the left pane, header controls or the compose row.
            if (view.app == UiFrame.MESSAGES && title != null && it.role == "row" && it.id.isEmpty())
                it.area[1] >= title.area[3] && it.area[2] > editor.area[0]
            else (it.role == "text" && !it.tappable || it.id == "message_text") &&
                it.area[2] > editor.area[0] && it.area[0] < editor.area[2]
        }.sortedBy { it.area[1] }
    }

    private val mailSent = Regex("""(?:message|email) sent(?: successfully)?""")
    private fun mailNotice(item: ScreenItem, screen: ScreenView): Boolean {
        val box = item.area
        if (item.role != "text" || item.tappable || item.editable || item.secret || item.truncated || item.ref in screen.cut ||
            !box.validBox() || box[1] < 160 || "subject" in controlId(item)) return false
        val label = Route.words(item.text)
        val shortNotice = label == "sent" && box[1] >= 750 && box[3] - box[1] <= 100
        if (!shortNotice && !mailSent.matches(label)) return false
        return screen.items.none { row ->
            (row.scrollable || row.isRow()) && row.contains(box.centerX(), (box[1] + box[3]) / 2)
        }
    }

    private fun ScreenView.closedComposer() = items.none {
        it.editable && !Route.words(it.hint).startsWith("search")
    }

    private fun ScreenItem.noticeCandidate(view: ScreenView) =
        !editable && !tappable && !secret && !truncated && ref !in view.cut && text.isNotBlank()

    // Keep a local fingerprint of the audience and body, never a copy of the chat
    // history. A common "Sent" status alone cannot identify a previous message.
    private fun chatNotice(name: String, body: String): String {
        val data = "${name.length}:$name$body".toByteArray()
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(data)
        return "chat:" + java.util.Base64.getEncoder().encodeToString(digest)
    }

    private fun ScreenView.labStatusFirst() = PostDelete.lab(this) && appName in setOf("Lab Chat", "Lab Mail")

    /** For a later review in this request only. Quote a new status beside the exact
     * outgoing text. This is app evidence, never a verdict about delivery. */
    fun observedStatus(view: ScreenView, action: ActionFacts, prior: Set<String>): String? {
        if (action.kind != Kind.SEND || view.appName != action.app || view.foreign || view.secret ||
            view.partial || view.unreadable || view.cut.isNotEmpty()) return null
        val name = action.recipientOrItem.singleOrNull() ?: return null
        val body = action.content.singleOrNull() ?: return null
        val key = chatNotice(name, body) + ":1"
        if (key in prior || key !in notices(view)) return null
        val rows = transcript(view)?.filterNot { time.matches(it.text) } ?: return null
        val index = rows.indices.singleOrNull { rows[it].text == body } ?: return null
        return rows.getOrNull(index + 1)?.takeIf { it.status() }?.text
    }

    fun notices(view: ScreenView): Set<String> = buildSet {
        val closed = view.closedComposer()
        for (item in view.items) {
            if (!item.noticeCandidate(view)) continue
            val label = Route.words(item.text)
            if (receipt.values.any { it.matches(label) } || closed && mailNotice(item, view)) add(label)
        }
        if (closed || view.items.none { it.status() }) return@buildSet
        val name = header(view).names.singleOrNull() ?: return@buildSet
        val rows = transcript(view)?.filterNot { time.matches(it.text) } ?: return@buildSet
        val seen = mutableMapOf<String, Int>()
        for ((index, item) in rows.withIndex()) {
            val count = seen.getOrDefault(item.text, 0) + 1
            seen[item.text] = count
            if (rows.getOrNull(index + 1)?.status() == true ||
                view.labStatusFirst() && rows.getOrNull(index - 1)?.status() == true)
                add(chatNotice(name, item.text) + ":$count")
        }
    }
}
