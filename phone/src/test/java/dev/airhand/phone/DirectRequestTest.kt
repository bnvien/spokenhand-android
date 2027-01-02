package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/**
 * Direct requests and system controls: the planner writes an Android request itself; the phone checks its form
 * and safety, guards anything that reaches a person like any final action, and reports honestly what happened.
 */
class DirectRequestTest {
    @get:org.junit.Rule val announced: org.junit.rules.TestRule = Announcing()
    private val view = "android.intent.action.VIEW"
    private val call = "android.intent.action.CALL"
    private val sendto = "android.intent.action.SENDTO"

    private fun request(action: String = view, uri: String = "https://example.com/page", app: String = "", mime: String = "",
                        extras: List<Map<String, Any?>> = emptyList(), screen: Boolean = true) =
        mapOf("op" to "Request", "action" to action, "uri" to uri, "app" to app, "mime" to mime, "extras" to extras, "screen" to screen)
    private fun extra(key: String, type: String, value: String) = mapOf("key" to key, "type" to type, "value" to value)
    private fun step(act: Map<String, Any?>, effect: String = "NONE", note: String = "Opening the page") =
        mapOf("note" to note, "effect" to effect, "act" to act)
    private fun parse(act: Map<String, Any?>, effect: String = "NONE") = AgentWire.parse(step(act, effect))
    private fun rejected(act: Map<String, Any?>, effect: String = "NONE") {
        assertThrows(act.toString(), Exception::class.java) { AgentWire.parse(step(act, effect)) }
    }
    private fun act(action: String = view, uri: String = "https://example.com", extras: List<Act.Request.Extra> = emptyList(),
                    screen: Boolean = true, app: String = "", mime: String = "") = Act.Request(action, uri, app, mime, extras, screen)

    // ---- The wire and the schema

    @Test fun aRequestIsReadWithItsTypedExtras() {
        val alarm = parse(request("android.intent.action.SET_ALARM", "", extras = listOf(
            extra("android.intent.extra.alarm.HOUR", "int", "6"), extra("android.intent.extra.alarm.MINUTES", "int", "45"),
            extra("android.intent.extra.alarm.SKIP_UI", "bool", "true"), extra("android.intent.extra.alarm.DAYS", "ints", "2, 3"),
            extra("android.intent.extra.alarm.MESSAGE", "text", "Gym"), extra("com.example.extra.SNOOZE", "long", "300000")),
            screen = false), "CHANGE")
        val r = alarm.act as Act.Request
        assertEquals(Effect.CHANGE, alarm.effect)
        assertEquals(6, r.extras.size)
        assertEquals(listOf(6, 45, true), r.extras.take(3).map(DirectRequest::typed))
        assertEquals(arrayListOf(2, 3), DirectRequest.typed(r.extras[3]))
        assertEquals(300_000L, DirectRequest.typed(r.extras[5]))
        val mail = parse(request(sendto, "mailto:", extras = listOf(extra("android.intent.extra.EMAIL", "texts", "a@example.com, b@example.com"))))
        assertArrayEquals(arrayOf("a@example.com", "b@example.com"), DirectRequest.typed((mail.act as Act.Request).extras[0]) as Array<*>)
        assertEquals("Request", r.toString())
        assertEquals(Act.Control(SystemControl.MEDIA_VOLUME, "down"),
            parse(mapOf("op" to "Control", "control" to "media_volume", "value" to "Down"), "CHANGE").act)
        assertEquals(Act.FindContact("Sam Carter"), parse(mapOf("op" to "FindContact", "text" to "Sam Carter")).act)
    }

    @Test fun malformedRequestsAreRejected() {
        rejected(request(action = "VIEW"))
        rejected(request(action = "android.intent.action.VIEW now"))
        rejected(request(uri = "no scheme here"))
        rejected(request(uri = "https://example.com/\nline"))
        rejected(request(mime = "Text Plain"))
        rejected(request(extras = listOf(extra("android.intent.extra.TEXT", "parcel", "x"))))
        rejected(request(extras = listOf(extra("android.intent.extra.alarm.HOUR", "int", "six"))))
        rejected(request(extras = listOf(extra("a b", "text", "x"))))
        rejected(request(extras = List(DirectRequest.MOST_EXTRAS + 1) { extra("key$it", "text", "x") }))
        rejected(request(extras = listOf(extra("query", "text", "a"), extra("query", "text", "b"))))
        rejected(request() - "screen")
        rejected(request() + ("component" to "com.example/.Inner"))
        rejected(mapOf("op" to "Control", "control" to "brightness", "value" to "up"), "CHANGE")
        rejected(mapOf("op" to "Control", "control" to "media_volume", "value" to "loud"), "CHANGE")
        rejected(mapOf("op" to "Control", "control" to "flashlight", "value" to "on"), "COMMIT")
        rejected(mapOf("op" to "FindContact", "text" to "Sam"), "CHANGE")
    }

    @Test fun thePlannerIsOfferedTheThreeOperationsStrictly() {
        val template = ScreenJson.parse(liveTemplate()) as Map<*, *>
        val options = actForms(template["schema"] as Map<*, *>)
        fun option(op: String) = options.single {
            (((it["properties"] as Map<*, *>)["op"] as Map<*, *>)["enum"] as List<*>).contains(op)
        }
        val req = option("Request")
        assertEquals(setOf("op", "action", "uri", "app", "mime", "extras", "screen"), (req["required"] as List<*>).toSet())
        val item = ((req["properties"] as Map<*, *>)["extras"] as Map<*, *>)["items"] as Map<*, *>
        assertEquals(false, item["additionalProperties"])
        assertEquals(DirectRequest.Kind.entries.map { it.wire },
            (((item["properties"] as Map<*, *>)["type"] as Map<*, *>)["enum"] as List<*>))
        val control = option("Control")
        assertEquals(SystemControl.entries.map { it.wire },
            (((control["properties"] as Map<*, *>)["control"] as Map<*, *>)["enum"] as List<*>))
        assertTrue("OpenApp" in ((((option("FindContact")["properties"] as Map<*, *>)["op"] as Map<*, *>)["enum"]) as List<*>))
        // The prompt names the capability once, not any app, package or link.
        val instructions = template["instructions"] as String
        assertEquals(1, instructions.split("Write one Android intent").size - 1)
    }

    // ---- Final by form, whatever the planner marked

    @Test fun aRequestThatReachesAPersonByItsFormIsFinal() {
        assertEquals(Effect.COMMIT, parse(request(call, "tel:5550142", screen = false)).effect)
        assertEquals(Effect.COMMIT, parse(request(call, "tel:5550142", screen = true)).effect)
        // A send that expects no screen and names someone to reach.
        assertEquals(Effect.COMMIT, parse(request(sendto, "smsto:5550142", screen = false)).effect)
        assertEquals(Effect.COMMIT, parse(request("com.example.action.SEND_NOW", "", screen = false,
            extras = listOf(extra("com.example.extra.PHONE", "text", "5550142")))).effect)
        // A screen that opens prefilled is ordinary: the tap that sends is the final action, as today.
        assertEquals(Effect.NONE, parse(request(sendto, "smsto:5550142", extras = listOf(extra("sms_body", "text", "On my way")))).effect)
        assertEquals(Effect.NONE, parse(request("android.intent.action.DIAL", "tel:5550142")).effect)
        assertEquals(Effect.NONE, parse(request(sendto, "mailto:pat@example.com?subject=Hi&body=See%20you")).effect)
        // The planner's own COMMIT stands, such as a purchase link that completes on open.
        assertEquals(Effect.COMMIT, parse(request(view, "https://shop.example/buy?item=7"), "COMMIT").effect)
        assertEquals(Effect.CHANGE, parse(request("android.intent.action.SET_ALARM", "", screen = false), "CHANGE").effect)
    }

    @Test fun batchesKeepDirectRequestsSimple() {
        val finish = mapOf("note" to "Done", "effect" to "NONE",
            "act" to mapOf("op" to "Finish", "text" to "Alarm set.", "evidence" to "Sent to Clock", "announce" to true))
        fun batch(vararg steps: Map<String, Any?>) = AgentWire.batch(steps.toList())
        assertEquals(1, batch(step(request()), finish).following.size)
        assertEquals(1, batch(step(request("android.intent.action.SET_ALARM", "", screen = false), "CHANGE"), finish).following.size)
        assertEquals(1, batch(step(mapOf("op" to "Control", "control" to "flashlight", "value" to "on"), "CHANGE"), finish).following.size)
        // A final request is alone; a lookup's matches come back before anything else.
        assertThrows(IllegalArgumentException::class.java) { batch(step(request(call, "tel:5550142")), finish) }
        assertThrows(IllegalArgumentException::class.java) { batch(step(mapOf("op" to "FindContact", "text" to "Sam")), finish) }
        assertThrows(IllegalArgumentException::class.java) {
            batch(step(request()), step(mapOf("op" to "Tap", "ref" to 3)))
        }
    }

    // ---- Each validation rule

    @Test fun eachSafetyRuleRefusesByForm() {
        val own = "dev.airhand.phone"
        fun refusal(r: Act.Request) = DirectRequest.refusal(r, own)
        assertNull(refusal(act()))
        assertNull(refusal(act(view, "content://com.android.contacts/contacts/7")))
        assertNull(refusal(act(sendto, "smsto:5550142", listOf(Act.Request.Extra("sms_body", "text", "On my way")))))
        assertEquals(DirectRequest.Refusal.FILE, refusal(act(view, "file:///sdcard/Download/statement.pdf")))
        assertEquals(DirectRequest.Refusal.FILE, refusal(act("android.intent.action.SEND", "",
            listOf(Act.Request.Extra("android.intent.extra.STREAM", "text", "file:///sdcard/a.jpg")))))
        assertEquals(DirectRequest.Refusal.CONTENT, refusal(act("android.intent.action.SEND", "",
            listOf(Act.Request.Extra("android.intent.extra.STREAM", "text", "content://media/external/images/media/9")))))
        assertEquals(DirectRequest.Refusal.CONTENT, refusal(act("android.intent.action.SEND", "content://media/external/images/media/9")))
        assertEquals(DirectRequest.Refusal.COMPONENT, refusal(act(view, "intent://scan/#Intent;component=com.example/.Inner;end")))
        assertEquals(DirectRequest.Refusal.COMPONENT, refusal(act(view, "android-app://com.example/https/example.com")))
        assertEquals(DirectRequest.Refusal.COMPONENT, refusal(act(view, "javascript:alert(1)")))
        assertEquals(DirectRequest.Refusal.SECRET, refusal(act(view, "https://bank.example/login?user=a&password=hunter2")))
        assertEquals(DirectRequest.Refusal.SECRET, refusal(act(view, "https://example.com/verify?otp=123456")))
        assertEquals(DirectRequest.Refusal.SECRET, refusal(act("android.app.action.SET_NEW_PASSWORD", "")))
        assertEquals(DirectRequest.Refusal.SECRET, refusal(act(sendto, "smsto:5550142",
            listOf(Act.Request.Extra("sms_body", "text", "Card 4111 1111 1111 1111")))))
        assertEquals(DirectRequest.Refusal.SECRET, refusal(act("com.example.action.PAY", "",
            listOf(Act.Request.Extra("com.example.extra.CVV", "text", "123")))))
        assertEquals(DirectRequest.Refusal.SELF, refusal(act(app = own)))
        // An ordinary long number is not a card, and "pinned" on a map link is not a PIN.
        assertNull(refusal(act(sendto, "smsto:5550142", listOf(Act.Request.Extra("sms_body", "text", "Order 1234 5678 9012 3456")))))
        assertNull(refusal(act(view, "geo:0,0?q=Space%20Needle&pinned=1")))
    }

    @Test fun cardNumbersNeedTheirCheckDigit() {
        assertTrue(DirectRequest.cardNumber("4111111111111111"))
        assertTrue(DirectRequest.cardNumber("5500-0000-0000-0004"))
        assertFalse(DirectRequest.cardNumber("4111111111111112"))
        assertFalse(DirectRequest.cardNumber("5550142"))
    }

    // One long number in ten passes the check digit alone.
    @Test fun aLongNumberThatIsNoCardMayGo() {
        val body = "sms_body"
        fun luhnEnd(start: String) = (0..9).map { start + it }.single { d ->
            d.reversed().mapIndexed { i, c -> (c - '0').let { if (i % 2 == 1) (it * 2).let { t -> if (t > 9) t - 9 else t } else it } }.sum() % 10 == 0 }
        val numbers = listOf(luhnEnd("187000000000000000"), luhnEnd("100500612345678"), luhnEnd("0034043400000000001"), luhnEnd("730000000000000"), luhnEnd("912345678901234"))
        for (n in numbers) {
            assertFalse(n, DirectRequest.cardNumber(n))
            assertNull(n, DirectRequest.refusal(act(view, "https://example.com/item/$n"), "dev.airhand.phone"))
            assertNull(n, DirectRequest.refusal(act(sendto, "smsto:5550142", listOf(Act.Request.Extra(body, "text", "Your parcel is $n"))), "dev.airhand.phone"))
        }
        // A phone number may look like a card, in any of its addresses.
        val mobile = luhnEnd("491520000000")
        assertTrue(DirectRequest.cardNumber(mobile))
        for (uri in listOf("smsto:+$mobile", "tel:$mobile", "tel:+49%20152$mobile".take(18), "sms:$mobile;5550142?body=On%20my%20way", "mmsto:5550142,$mobile"))
            assertNull(uri, DirectRequest.refusal(act(sendto, uri), "dev.airhand.phone"))
    }

    @Test fun aCardIsHeldBackInEveryPlaceAndForm() {
        val cards = listOf("4111111111111111", "4222222222222", "5555555555554444", "2223003122003222", "378282246310005", "6011111111111117",
            "3530111333300000", "30569309025904", "6200000000000005", "2201382000000013", "6759649826438453")
        for (card in cards) {
            assertTrue(card, DirectRequest.cardNumber(card))
            assertTrue(card, DirectRequest.cardNumber("It is " + card.chunked(4).joinToString(" ") + " 12 29 123"))
            assertTrue(card, DirectRequest.cardNumber("no 17 " + card.chunked(4).joinToString("-")))
            for (r in listOf(act(view, "https://example.com/pay/$card"), act(sendto, "smsto:5550142?body=$card"), act(call, "tel:5550142,,$card"),
                    act(sendto, "smsto:5550142", listOf(Act.Request.Extra("sms_body", "text", "Card $card")))))
                assertEquals("$r $card", DirectRequest.Refusal.SECRET, DirectRequest.refusal(r, "dev.airhand.phone"))
        }
        // Longer than any phone number, so it is none.
        assertEquals(DirectRequest.Refusal.SECRET, DirectRequest.refusal(act(call, "tel:4111111111111111"), "dev.airhand.phone"))
        assertEquals(DirectRequest.Refusal.SECRET, DirectRequest.refusal(act(sendto, "smsto:4111111111111111"), "dev.airhand.phone"))
    }

    @Test fun aTextMayBeginWithAWordAndAColon() {
        val send = "android.intent.action.SEND"
        fun refusal(value: String) = DirectRequest.refusal(act(send, "", listOf(Act.Request.Extra("android.intent.extra.TEXT", "text", value))), "dev.airhand.phone")
        for (text in listOf("Content: two pages about bees", "File: the blue one", "content:\nmilk and eggs", "FILE:done")) assertNull(text, refusal(text))
        for (file in listOf("file:///sdcard/a.jpg", "File:/sdcard/a.jpg", " file:///sdcard/a.jpg", "javascript:alert(1)", "intent://scan/#Intent;end", "android-app://com.example"))
            assertEquals(file, DirectRequest.Refusal.FILE, refusal(file))
        for (content in listOf("content://media/external/images/media/9", "CONTENT://media/9")) assertEquals(content, DirectRequest.Refusal.CONTENT, refusal(content))
    }

    // A password app among those that answer no longer stops the others, and never receives anything.
    @Test fun aPasswordAppIsLeftOutOfTheChoice() {
        fun taker(app: String) = DirectRequest.Taker(app, "$app.Share")
        val vault = taker("com.x8bit.bitwarden"); val mail = taker("com.example.mail"); val notes = taker("com.example.notes")
        fun takers(chosen: DirectRequest.Taker?, vararg found: DirectRequest.Taker) = DirectRequest.takers(found.toList(), BlockedScreens::app, chosen, found.toList())
        with(checkNotNull(takers(null, mail, vault, notes))) {
            assertEquals(listOf(mail, notes), usable); assertEquals(listOf(vault), shut); assertTrue(chooser); assertEquals("", target)
        }
        // One other app: the request is for it alone, also when the password app is the default.
        for (chosen in listOf(null, vault)) with(checkNotNull(takers(chosen, vault, mail))) {
            assertFalse(chooser); assertEquals(mail.app, target); assertEquals(listOf(vault), shut)
        }
        with(checkNotNull(takers(vault, vault, mail, notes))) { assertTrue(chooser); assertFalse(vault in usable) }
        with(checkNotNull(takers(notes, vault, mail, notes))) { assertFalse(chooser); assertEquals(notes.app, target) }
        // Nobody else: refused. Nobody else who may take it: nothing to open, and not the password app either.
        assertNull(takers(vault, vault))
        with(checkNotNull(DirectRequest.takers(listOf(vault, mail), BlockedScreens::app, vault, listOf(vault)))) { assertTrue(usable.isEmpty()); assertEquals("", target) }
        // Without one, all as before.
        with(checkNotNull(takers(null, mail, notes))) { assertTrue(chooser); assertTrue(shut.isEmpty()) }
    }

    // About one event time in five was refused as a payment card.
    @Test fun noCalendarTimeIsTakenForACard() {
        val zone = java.time.ZoneId.of("America/Los_Angeles")
        var at = java.time.LocalDateTime.of(2027, 1, 1, 0, 0)
        while (at.year == 2027) {
            val begin = at.atZone(zone).toInstant().toEpochMilli()
            val event = act("android.intent.action.INSERT", "content://com.android.calendar/events", listOf(
                Act.Request.Extra("title", "text", "Dentist"), Act.Request.Extra("beginTime", "long", "$begin"),
                Act.Request.Extra("endTime", "long", "${begin + 3_600_000}")))
            assertNull("$at", DirectRequest.refusal(event, "dev.airhand.phone"))
            // The calendar opens on a day by an address that ends in the same kind of time.
            assertNull("$at", DirectRequest.refusal(act(view, "content://com.android.calendar/time/$begin"), "dev.airhand.phone"))
            at = at.plusMinutes(30)
        }
        for (r in listOf(act(sendto, "smsto:5550142", listOf(Act.Request.Extra("sms_body", "text", "4111 1111 1111 1111"))),
                act(sendto, "smsto:5550142", listOf(Act.Request.Extra("list", "texts", "a,4111111111111111"))),
                act(view, "https://example.com/pay/4111111111111111"), act(view, "https://example.com/pay/4222222222222"),
                act(view, "https://example.com", listOf(Act.Request.Extra("card_number", "long", "4111111111111111")))))
            assertEquals("$r", DirectRequest.Refusal.SECRET, DirectRequest.refusal(r, "dev.airhand.phone"))
    }

    @Test fun anyListedAppNameIsAccepted() {
        val names = AppNames.names(listOf(AppNames.Entry("Clock", "com.sec.android.app.clockpackage", "a.Clock"),
            AppNames.Entry("Clock", "com.google.android.deskclock", "b.Clock")), { "Clock" }).keys
        assertTrue("$names", names.any { '(' in it })
        for (name in names + listOf("Yahoo!", "Domino\u2019s", "Lab Town: World", "AT&T", "Disney+", "Notes / Lists", "Caf\u00e9 \u2615"))
            assertEquals(name, (parse(request(app = name)).act as Act.Request).app)
        // One odd name does not cost the planner's whole answer.
        assertEquals("Lab App", (parse(request(app = "Lab\u0007 App")).act as Act.Request).app)
        assertTrue(DirectRequest.sameApp("Domino\u2019s", "domino's"))
        assertFalse(DirectRequest.sameApp("Clock (Samsung)", "Clock"))
    }

    @Test fun aCallNamesOnlyANumber() {
        assertEquals("5550142", DirectRequest.number(act(call, "tel:555-0142")))
        assertEquals("+12025550150", DirectRequest.number(act(call, "tel:+1%20202%20555%200150")))
        assertNull(DirectRequest.number(act(call, "tel:")))
        assertNull(DirectRequest.number(act(call, "tel:12+34")))
        assertNull(DirectRequest.number(act(call, "sip:pat@example.com")))
    }

    // ---- The guard on a direct call

    private val permit = AccessWindow.agent({ 0L }) { true }
    private val home = ScreenView("com.example.home", "Home", listOf(
        ScreenItem(1, "button", "Phone", tappable = true, area = listOf(100, 800, 200, 900)),
        // A number on the current screen is never the one announced: only the request's own number counts.
        ScreenItem(2, "field", "202-555-0199", "Phone number", editable = true, id = "digits", area = listOf(20, 100, 900, 180))))

    private class Phone(val screen: ScreenView, val stop: Boolean = false, speaks: Boolean = true,
                        val contact: String? = "Sam Carter", val answer: Done? = null, val refusal: String? = null) : Hands {
        val events = mutableListOf<String>()
        override val spokenFinal = if (!speaks) null else inertSpeech { words, ticket ->
            events += "warning: $words"
            if (stop) ticket.interrupted = true
        }
        override fun contactName(number: String) = contact.also { events += "lookup $number" }
        override fun requestRefusal(request: Act.Request) = refusal
        override fun apps() = listOf("Phone")
        override fun observe() = screen
        /** The phone reads the screen once more before it hands the request to Android. */
        var beforeDispatch: ((ReadbackWindow) -> Unit)? = null
        private var current = { true }
        override fun owner(words: String, current: () -> Boolean) { this.current = current }
        override fun perform(act: Act, view: ScreenView): Done {
            beforeDispatch?.invoke(checkNotNull(spokenFinal).window)
            if (!current()) return Done.Refused(DirectRequest.refused(DirectRequest.Refusal.STOPPED), untouched = true)
            events += if (act is Act.Request) "request " + act.action.substringAfterLast('.') + " " + act.uri else "tap"
            return answer ?: Done.Changed(screen.copy(app = "com.example.dialer", appName = "Phone", items = emptyList()))
        }
    }

    private fun run(phone: Phone, step: Decision, words: String = "Call Sam Carter"): Done =
        AgentExecutor(phone, permit).forRun("run", null).execute(words, phone.screen, phone.apps(), step, listOf(words))

    private val direct = Decision(act(call, "tel:5550142", screen = true), "Calling Sam Carter", Effect.COMMIT)

    @Test fun aPauseAndExtensionDoNotChangeTheAnnouncedPhoneNumber() {
        val phone = Phone(home, contact = null)
        val step = parse(request(call, "tel:2025550142,7890"))
        assertEquals(Effect.COMMIT, step.effect)
        assertNull(DirectRequest.refusal(step.act as Act.Request, "example.home"))
        val result = AgentExecutor(phone, permit).forRun("run", null)
            .execute("Call the office", home, phone.apps(), step, listOf("Call the office"))
        assertTrue("${phone.events}", result is Done.Refused ||
            phone.events.any { it.startsWith("warning:") && it.contains("0 1 4 2") })
    }

    @Test fun encodingTheSpacesDoesNotHideACardInALink() {
        fun refusal(gap: String) = DirectRequest.refusal(parse(request(uri =
            "https://example.com/search?q=" + List(4) { if (it == 0) "4111" else "1111" }.joinToString(gap))).act as Act.Request, "example.home")
        for (gap in listOf(" ", "%20", "+", "%2D", "%20%20", "%C2%A0", "%0A", "%2520")) assertEquals(gap, DirectRequest.Refusal.SECRET, refusal(gap))
        val card = List(4) { if (it == 0) "4111" else "1111" }
        for (uri in listOf("sms:5550142?body=" + card.joinToString("%20"), "tel:5550142%2C" + card.joinToString(""), "https://example.com/?q=100%&n=" + card.joinToString("%20")))
            assertEquals(uri, DirectRequest.Refusal.SECRET, DirectRequest.refusal(parse(request(uri = uri)).act as Act.Request, "example.home"))
    }

    @Test fun ordinaryAddressesWithEscapesAndNumbersStillGo() {
        for (uri in listOf("https://example.com/search?q=red%20kettle%20under%2050", "https://example.com/search?q=50%+off+kettles",
            "https://example.com/track?id=1Z%2B4111%2B1111%2B22", "geo:0,0?q=12+Hazel+Lane+94110", "sms:5550142?body=Call%20%2B1%20650%20555%200142%20or%20%2B1%20212%20555%200150",
            "tel:+1%20(650)%20555-0142,7890"))
            assertNull(uri, DirectRequest.refusal(parse(request(uri = uri)).act as Act.Request, "example.home"))
    }

    @Test fun aDirectCallIsAnnouncedWithTheContactsNameThenPlaced() {
        with(Phone(home)) {
            val done = run(this, direct)
            assertTrue("$done $events", done is Done.Changed)
            assertEquals(listOf("lookup 5550142", "warning: Calling Sam Carter.", "request CALL tel:5550142"), events)
        }
        // No contact for the number: the number is announced, never the planner's words or the screen's number.
        with(Phone(home, contact = null)) {
            run(this, direct.copy(note = "Calling Mom", recipient = "Mom"))
            assertEquals("warning: Calling the number ending in 0 1 4 2.", events[1])
        }
    }

    @Test fun stopDuringTheWarningCancelsADirectCall() {
        with(Phone(home, stop = true)) {
            val done = run(this, direct)
            assertTrue("$done", done is Done.Refused && done.untouched)
            assertEquals(listOf("lookup 5550142", "warning: Calling Sam Carter."), events)
        }
    }

    /** One yes is one call, to the number they were asked about. */
    @Test fun aYesPlacesTheCallOnceAndAStopAtTheLastMomentNone() {
        Languages.now = Languages.english
        for (stop in listOf(null, { it: ReadbackWindow -> it.interrupt() }, { it: ReadbackWindow -> it.voiceStop() })) with(Phone(home)) {
            beforeDispatch = stop
            val executor = AgentExecutor(this, permit).inACall()
            val done = executor.withAYes(screen, direct, listOf("Call Sam Carter"), between = { assertEquals("Shall I call Sam Carter?", it.question); assertTrue(events.none { it.startsWith("request") }) })
            assertEquals(stop == null, done is Done.Changed)
            assertEquals("$events", if (stop == null) 1 else 0, events.count { it.startsWith("request") })
            assertFalse("The planner does not go on by tapping", executor.phoneRefused)
            val again = executor.execute("Call Sam Carter", screen, apps(), direct, listOf("Call Sam Carter"))
            assertTrue("$again", again is Done.Refused && again.untouched)
            assertEquals("The yes is used up", if (stop == null) 1 else 0, events.count { it.startsWith("request") })
        }
    }

    // A touch in the last moment holds back a tapped call. It must hold back a direct one too, and end it there.
    @Test fun aStopInTheLastMomentStillHoldsBackADirectCall() {
        with(Phone(home)) {
            beforeDispatch = { it.interrupt() }
            val executor = AgentExecutor(this, permit).forRun("run", null)
            val done = executor.execute("Call Sam Carter", screen, apps(), direct, listOf("Call Sam Carter"))
            assertTrue("$done", done is Done.Refused && done.untouched)
            assertTrue(events.toString(), events.none { it.startsWith("request") })
            assertFalse("the planner must not go on by tapping", executor.phoneRefused)
        }
    }

    @Test fun withoutAVoiceThereIsNoDirectCall() {
        with(Phone(home, speaks = false)) {
            val done = run(this, direct)
            assertTrue("$done", done is Done.Refused && done.untouched)
            assertTrue(events.none { it.startsWith("request") })
        }
    }

    @Test fun aCallWithoutANumberIsRefusedBeforeAnyWarning() {
        with(Phone(home)) {
            val done = run(this, direct.copy(act = act(call, "tel:")))
            assertEquals(Done.Refused(AgentExecutor.NO_NUMBER, untouched = true), done)
            assertTrue(events.isEmpty())
        }
    }

    /** A code for the line, such as one that sends calls elsewhere, was announced as the number in it. */
    @Test fun aCodeIsNeverDialledUnderTheNameOfANumber() {
        for (code in listOf("*21*5550142%23", "%2A67%2A5550142", "*%2306%23")) with(Phone(home)) {
            assertEquals(code, Done.Refused(AgentExecutor.NO_NUMBER, untouched = true), run(this, Decision(act(call, "tel:$code", screen = true), "Calling Sam Carter", Effect.COMMIT)))
            assertTrue("$code $events", events.isEmpty())
        }
    }

    @Test fun withoutTheCallGrantNothingIsAnnouncedAndThePlannerHearsWhy() {
        val why = DirectRequest.refused(DirectRequest.Refusal.CALL_PERMISSION)
        with(Phone(home, refusal = why)) {
            assertEquals(Done.Refused(why, untouched = true), run(this, direct))
            assertTrue(events.isEmpty())
        }
        assertTrue(why.contains("dial pad") && why.endsWith(DirectRequest.FALLBACK))
    }

    @Test fun aCallTheFormMakesFinalIsGuardedEvenWhenThePlannerSaidNone() {
        val step = AgentWire.parse(step(request(call, "tel:5550142", screen = false), "NONE", "Calling Sam"))
        with(Phone(home)) {
            run(this, step)
            assertEquals("warning: Calling Sam Carter.", events[1])
        }
        // A prefilled dial pad is ordinary: no warning, the request goes out.
        with(Phone(home)) {
            val done = run(this, AgentWire.parse(step(request("android.intent.action.DIAL", "tel:5550142"))))
            assertTrue(done is Done.Changed)
            assertEquals(listOf("request DIAL tel:5550142"), events)
        }
    }

    @Test fun anyOtherFinalRequestIsAnnouncedInThePlannersWords() {
        with(Phone(home)) {
            run(this, Decision(act(view, "https://shop.example/buy?item=7"), "Buying the blue mug for 12 credits from Lab Shop", Effect.COMMIT))
            assertEquals(listOf("warning: Buying the blue mug for 12 credits from Lab Shop.", "request VIEW https://shop.example/buy?item=7"), events)
        }
    }

    // ---- A contact lookup followed by a direct call.

    private val findAnna = step(mapOf("op" to "FindContact", "text" to "Anna"), note = "Looking up Anna")
    private val callContact = step(request(call, "tel:contact"), "COMMIT", "Calling a guessed name")
    private fun answer(vararg steps: Map<String, Any?>) =
        LineWire.decode(EngineJson.write(mapOf("steps" to steps.toList(), "notes" to "")), home)

    @Test fun onlyTheLookupCanSupplyTheNumberForAnImmediateCall() {
        val plan = answer(findAnna, callContact)
        assertEquals(Act.FindContact("Anna"), plan.act)
        assertEquals(Effect.COMMIT, plan.following.single().effect)
        assertFalse("tel:contact" in SessionRecorder.target(plan.following.single().act, home).orEmpty())
        // No final action on a guessed number, or with an unrelated step.
        assertTrue(answer(findAnna, step(request(call, "tel:5550142"), "COMMIT")).following.isEmpty())
        assertThrows(LineWire.Unusable::class.java) { answer(findAnna, step(request(view, "tel:contact"))) }
        assertThrows(LineWire.Unusable::class.java) { answer(findAnna, callContact, findAnna) }
        assertThrows(LineWire.Unusable::class.java) {
            answer(findAnna, step(request(call, "tel:contact", extras = listOf(extra("number", "text", "555-0143")))))
        }
        assertEquals(Effect.COMMIT, answer(findAnna, step(request(call, "tel:contact"))).following.single().effect)
    }

    @Test fun aPlaceholderIsNeverAStandaloneRequestOrAnEarlyStep() {
        assertThrows(LineWire.Unusable::class.java) { answer(callContact) }
        assertThrows(LineWire.Unusable::class.java) { answer(step(mapOf("op" to "Home")), callContact) }
        val opening = EngineJson.write(mapOf("skills" to listOf("shopping"), "steps" to listOf(callContact), "notes" to ""))
        assertThrows(LineWire.Unusable::class.java) {
            LineWire.answer(opening, home, false, false, emptySet(), 1, SkillSet.NONE)
        }
        assertNull(LineWire.first(EngineJson.write(callContact), home))
        rejected(request(call, "tel:contact"))
        rejected(request("android.intent.action.DIAL", "tel:contact"))
    }

    /** The only place a call can go here is the event list. The second question ends the trial. */
    private fun contactPlan(people: Int = 1, saved: String = "Anna Vale", numbers: List<String> = listOf("555-0142"),
                            reverse: String? = saved, permission: Boolean = true, stop: Boolean = false,
                            correction: Boolean = false, speaking: Boolean = false, lookupOnly: Boolean = false,
                            locked: Boolean = false, refusal: String? = null): List<String> {
        val events = mutableListOf<String>()
        val report = if (!permission) "Contacts unavailable." else "$people found. $saved: ${numbers.joinToString()}."
        lateinit var loop: AgentLoop
        var speech = 0L
        var lit = true
        val window = ReadbackWindow()
        var now = 0L
        val hands = object : Hands {
            override val spokenFinal = SpokenFinal(window, { now }, { now += it }, { true }, { words, _, _ ->
                events += words
                if (stop) window.interrupt()
                true
            })
            override fun contactName(number: String): String? {
                if (correction) check(loop.update("Never mind"))
                if (speaking) speech++
                if (locked) lit = false
                return reverse
            }
            override fun requestRefusal(request: Act.Request) = refusal
            override fun apps() = listOf("Phone")
            override fun observe() = home
            override fun perform(act: Act, view: ScreenView): Done = when (act) {
                is Act.FindContact -> {
                    events += "lookup"
                    val match = if (!permission) null else ContactDetails.match(act.name, people, saved,
                        numbers.map { ContactDetails.Entry("mobile", it) })
                    Done.Unchanged(view, report, contact = match)
                }
                is Act.Request -> {
                    events += "${act.uri} at $now"
                    Done.Changed(view.copy(app = "com.example.dialer"))
                }
                else -> error("Unexpected $act")
            }
        }
        val brain = object : Brain {
            override val info = EngineInfo(Part.BRAIN, "fixture", "Fixture", Runs.PHONE)
            override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>,
                              permit: AccessWindow, run: String): Decision {
                if (events.isEmpty()) {
                    events += "plan"
                    return if (lookupOnly) answer(findAnna) else answer(findAnna, callContact)
                }
                if (history.lastOrNull()?.decision?.act is Act.Request) assertEquals(report, history.first().result)
                events += when (history.lastOrNull()?.result) {
                    report -> "matches"
                    "$report No call was started. Call by number or ask." -> "call skipped"
                    else -> "replan"
                }
                return Decision(Act.Ask("Which number?"), "Asking")
            }
        }
        loop = AgentLoop(brain, CallHands(hands) { lit }, AccessWindow.agent({ 0L }) { true }, speechStarts = { speech })
        loop.start("Call Anna", "test")
        return events
    }

    @Test fun theSavedNameIsAnnouncedAndOneNumberIsCalledAfterTheStopWindow() {
        val expected = listOf("plan", "lookup", "Calling Anna Vale.", "tel:5550142 at 1500", "replan")
        assertEquals(expected, contactPlan())
        assertEquals(expected, contactPlan(numbers = listOf("555-0142", "555 0142")))
    }

    @Test fun anOrdinaryLookupReportsOnlyTheMatches() {
        assertEquals(listOf("plan", "lookup", "matches"), contactPlan(lookupOnly = true))
    }

    @Test fun whenThePairStopsAtTheLookupThePlannerHearsThatNoCallStarted() {
        val expected = listOf("plan", "lookup", "call skipped")
        assertEquals(expected, contactPlan(people = 0))
        assertEquals(expected, contactPlan(people = 2))
        assertEquals(expected, contactPlan(people = DirectHands.MOST_PEOPLE + 1))
        assertEquals(expected, contactPlan(numbers = listOf("555-0142", "555-0143")))
        assertEquals(expected, contactPlan(numbers = emptyList()))
        assertEquals(expected, contactPlan(saved = "Annabelle Vale"))
        assertEquals(expected, contactPlan(permission = false))
        assertEquals(expected, contactPlan(numbers = listOf("*5550142#")))
    }

    @Test fun sharedNumbersAndADifferentSavedNameGoBackToThePlanner() {
        val expected = listOf("plan", "lookup", "call skipped")
        assertEquals(expected, contactPlan(reverse = null))
        assertEquals(expected, contactPlan(reverse = "Ben Slate"))
    }

    @Test fun newWordsOrSpeechBetweenTheLookupAndCallDropThePlan() {
        assertEquals(listOf("plan", "lookup", "replan"), contactPlan(correction = true))
        assertEquals(listOf("plan", "lookup", "matches"), contactPlan(speaking = true))
    }

    @Test fun stopDuringTheContactAnnouncementCancelsTheCall() {
        assertEquals(listOf("plan", "lookup", "Calling Anna Vale."), contactPlan(stop = true))
    }

    @Test fun aLockOrPhoneRefusalStillBlocksTheCallBeforeTheWarning() {
        assertEquals(listOf("plan", "lookup", "replan"), contactPlan(locked = true))
        assertEquals(listOf("plan", "lookup", "replan"), contactPlan(refusal = "A call is in progress."))
    }

    /** FindContact, then a direct call, through the real loop. [saved] is the phone's Contacts name for the number. */
    private fun lookUpThenCall(saved: String?, uri: String = "tel:5550142"): Pair<List<String>, List<String>> {
        val events = mutableListOf<String>()
        val results = mutableListOf<String>()
        val hands = object : Hands {
            override val spokenFinal = inertSpeech { words, _ -> events += "warning: $words" }
            override fun contactName(number: String) = saved
            override fun apps() = listOf("Phone")
            override fun observe() = home
            override fun perform(act: Act, view: ScreenView): Done = when (act) {
                is Act.FindContact -> Done.Unchanged(view, "1 found. Sam Carter: mobile 555-0142.")
                is Act.Request -> { events += "request " + act.action.substringAfterLast('.'); Done.Changed(view.copy(app = "com.example.dialer")) }
                else -> error("Unexpected $act")
            }
        }
        val brain = object : Brain {
            override val info = EngineInfo(Part.BRAIN, "fixture", "Fixture", Runs.PHONE)
            override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>,
                              permit: AccessWindow, run: String): Decision {
                results += history.map { it.result }
                return when (history.size) {
                    0 -> Decision(Act.FindContact("Sam Carter"), "Finding Sam")
                    1 -> Decision(act(call, uri), "Calling Sam Carter", Effect.COMMIT, recipient = "Sam Carter")
                    else -> Decision(Act.Finish("Called.", "Call placed"), "Done")
                }
            }
        }
        AgentLoop(brain, hands, AccessWindow.agent({ 0L }, { true })).start("Call Sam Carter", "test")
        return events to results
    }

    @Test fun aContactLookupIsAnAnswerNotAFailedAttempt() {
        val (_, results) = lookUpThenCall("Sam Carter")
        // The screen does not change after a lookup by design: the planner is not told to try another way.
        assertTrue(results.first(), results.first().contains("1 found. Sam Carter") && "Try another way" !in results.first())
        for (act in listOf(Act.FindContact("Sam"), Act.ReadNotices("", "", 0), Act.Control(SystemControl.FLASHLIGHT, "on"),
                act(call, "tel:5550142", screen = false), Act.Recall(listOf("trip"), "", "")))
            assertTrue("$act", AgentLoop.offScreen(act))
        for (act in listOf(Act.Tap(1), act(view, "https://example.com", screen = true), Act.Back))
            assertFalse("$act", AgentLoop.offScreen(act))
    }

    @Test fun aDirectCallAfterALookupNamesThePersonThePhoneFindsForThatNumber() {
        val (events, _) = lookUpThenCall("Sam Carter")
        assertEquals(listOf("warning: Calling Sam Carter.", "request CALL"), events)
    }

    @Test fun aDirectCallToANumberNoContactHoldsNamesTheNumberNotThePlannersName() {
        val (events, _) = lookUpThenCall(null, "tel:202-555-0177")
        assertEquals(listOf("warning: Calling the number ending in 0 1 7 7.", "request CALL"), events)
    }

    // ---- Fallback after a failed request, and the result wording

    @Test fun aRefusedRequestLeavesThePlannerToGoOnByTapping() {
        val screen = ScreenView("com.example.home", "Home", listOf(ScreenItem(4, "button", "Chrome", tappable = true, area = listOf(100, 700, 300, 800))))
        val seen = mutableListOf<String>()
        val hands = object : Hands {
            override fun apps() = listOf("Chrome")
            override fun observe() = screen
            override fun perform(act: Act, view: ScreenView): Done {
                seen += act.toString()
                return if (act is Act.Request) Done.Refused(DirectRequest.refused(DirectRequest.Refusal.NO_APP), untouched = true)
                else Done.Changed(screen.copy(app = "com.android.chrome", appName = "Chrome"))
            }
        }
        val results = mutableListOf<String>()
        val brain = object : Brain {
            override val info = EngineInfo(Part.BRAIN, "fixture", "Fixture", Runs.PHONE)
            override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>,
                              permit: AccessWindow, run: String): Decision {
                results += history.map { it.result }
                return when (history.size) {
                    0 -> Decision(act(this@DirectRequestTest.view, "https://example.com"), "Opening the page")
                    1 -> Decision(Act.Tap(4), "Opening Chrome")
                    else -> Decision(Act.Finish("Chrome is open.", "Chrome"), "Done")
                }
            }
        }
        val result = AgentLoop(brain, hands, AccessWindow.agent({ 0L }, { true })).start("Open example.com", "test")
        assertEquals(AgentState.FINISH, result.state)
        assertEquals(listOf("Request", "Tap(ref=4, double=false)"), seen)
        assertTrue(results.first(), results.first().startsWith("Not done. " + DirectRequest.refused(DirectRequest.Refusal.NO_APP)))
    }

    // ---- A direct call with no handler.

    @Test fun aNamedAppThatCannotAnswerFallsBackToTheAppThatCan() {
        // Android's call service answers the call action; the Phone app the planner named does not.
        val handlers = mapOf("com.android.server.telecom" to listOf("UserCallActivity"))
        fun query(pkg: String?) = if (pkg == null) handlers.values.flatten() else handlers[pkg].orEmpty()
        DirectRequest.resolve(true, "com.example.dialer", ::query).let {
            assertEquals(listOf("UserCallActivity"), it.found); assertFalse(it.inNamed); assertEquals("named_cannot", it.check)
        }
        // A named app that is not installed: any app that can.
        DirectRequest.resolve(true, null, ::query).let { assertFalse(it.inNamed); assertEquals("named_missing", it.check) }
        // The named app answers: only it.
        DirectRequest.resolve(true, "com.android.server.telecom", ::query).let { assertTrue(it.inNamed); assertEquals("named", it.check) }
        // Nothing answers at all: empty, with the check that decided it.
        DirectRequest.resolve(false, null) { emptyList<String>() }.let { assertTrue(it.found.isEmpty()); assertEquals("any", it.check) }
        assertEquals("Phone could not take that request; Android sent it to the app that can. ", DirectRequest.fellBack("Phone"))
    }

    @Test fun aFormattedNumberFromContactsStillMakesACall() {
        for (uri in listOf("tel:+1 (555) 014-2", "tel:555%20014%202", "tel:+15550142", "tel:555-0142"))
            assertNotNull(uri, DirectRequest.number(act(call, uri)))
        assertEquals("+15550142", DirectRequest.number(act(call, "tel:+1 (555) 014-2")))
        // The number before a pause, however the pause is written. Without a number before it there is none.
        for (uri in listOf("tel:2025550142,7890", "tel:202-555-0142%2C%2C7890", "tel:2025550142;ext=7890", "tel:2025550142p7890"))
            assertEquals(uri, "2025550142", DirectRequest.number(act(call, uri)))
        assertNull(DirectRequest.number(act(call, "tel:,7890")))
        assertEquals("Digits after the pause", "+12025550142", DirectRequest.number(act(call, "tel:+12025550142,,1")))
        for (code in listOf("*21*5550142%23", "%2A21%2A5550142%23", "*21*5550142#", "*#06%23", "%2523%25235550142", "*67 202 555 0142", "2025550142,,1%23", "5550142?*12%23"))
            assertNull(code, DirectRequest.number(act(call, "tel:$code")))
        assertNull(DirectRequest.refusal(act(call, "tel:+1 (555) 014-2", screen = true), "dev.airhand.phone"))
    }

    @Test fun aRefusedDirectCallLeavesThePlannerToTapAndAnnouncesNothing() {
        val screen = ScreenView("com.example.dialer", "Phone", listOf(ScreenItem(4, "button", "Call", tappable = true, area = listOf(100, 700, 300, 800))))
        val events = mutableListOf<String>()
        val why = DirectRequest.refused(DirectRequest.Refusal.NO_APP)
        val hands = object : Hands {
            override val spokenFinal = inertSpeech { words, _ -> events += "warning: $words" }
            override fun requestRefusal(request: Act.Request) = why
            override fun apps() = listOf("Phone")
            override fun observe() = screen
            override fun perform(act: Act, view: ScreenView): Done { events += act.toString().take(12); return Done.Unchanged(view) }
        }
        val results = mutableListOf<String>()
        val brain = object : Brain {
            override val info = EngineInfo(Part.BRAIN, "fixture", "Fixture", Runs.PHONE)
            override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>,
                              permit: AccessWindow, run: String): Decision {
                results += history.map { it.result }
                return when (history.size) {
                    0 -> Decision(act(call, "tel:5550142", screen = true), "Calling Sam Carter", Effect.COMMIT)
                    1 -> Decision(Act.Tap(4), "Opening the call screen")
                    else -> Decision(Act.Finish("The call screen is open.", "Phone"), "Done")
                }
            }
        }
        val result = AgentLoop(brain, hands, AccessWindow.agent({ 0L }, { true })).start("Call Sam Carter", "test")
        assertEquals(result.summary, AgentState.FINISH, result.state)
        // Nothing announced, the request never performed; the planner went on to tap.
        assertEquals(listOf("Tap(ref=4, d"), events)
        assertTrue(results.first(), results.first().startsWith("Not done. $why"))
    }

    @Test fun theSameRefusedRequestAgainStillEndsTheRun() {
        val screen = ScreenView("com.example.dialer", "Phone", emptyList())
        val hands = object : Hands {
            override val spokenFinal = inertSpeech { _, _ -> }
            override fun requestRefusal(request: Act.Request) = DirectRequest.refused(DirectRequest.Refusal.NO_APP)
            override fun apps() = listOf("Phone")
            override fun observe() = screen
            override fun perform(act: Act, view: ScreenView): Done = Done.Unchanged(view)
        }
        var calls = 0
        val brain = object : Brain {
            override val info = EngineInfo(Part.BRAIN, "fixture", "Fixture", Runs.PHONE)
            override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>,
                              permit: AccessWindow, run: String): Decision {
                calls++
                return Decision(act(call, "tel:5550142", screen = true), "Calling Sam Carter", Effect.COMMIT)
            }
        }
        val result = AgentLoop(brain, hands, AccessWindow.agent({ 0L }, { true })).start("Call Sam Carter", "test")
        assertEquals(AgentState.FAILED, result.state)
        assertEquals(2, calls)
    }

    @Test fun androidRefusingToStartAWarnedCallIsAlsoThePlannersToWorkAround() {
        val phone = Phone(home, answer = Done.Refused(DirectRequest.refused(DirectRequest.Refusal.NO_APP), untouched = true))
        val executor = AgentExecutor(phone, permit).forRun("run", null)
        val done = executor.execute("Call Sam Carter", phone.screen, phone.apps(), direct, listOf("Call Sam Carter"))
        assertTrue("$done", done is Done.Refused && done.untouched)
        assertTrue(executor.phoneRefused)
        // A Stop is the owner's: never something to work around.
        val stopped = Phone(home, stop = true)
        val guard = AgentExecutor(stopped, permit).forRun("run", null)
        guard.execute("Call Sam Carter", stopped.screen, stopped.apps(), direct, listOf("Call Sam Carter"))
        assertFalse(guard.phoneRefused)
    }

    @Test fun theReadableCopyRecordsTheWholeRequest() {
        val target = SessionRecorder.target(act(call, "tel:5550142", app = "Phone", screen = true,
            extras = listOf(Act.Request.Extra("android.intent.extra.TEXT", "text", "Hi"))), home)
        assertEquals("android.intent.action.CALL | tel:5550142 | app=Phone | mime= | screen=true | android.intent.extra.TEXT:text=Hi", target)
        assertEquals("media_volume down", SessionRecorder.target(Act.Control(SystemControl.MEDIA_VOLUME, "down"), home))
        assertEquals("Sam Carter", SessionRecorder.target(Act.FindContact("Sam Carter"), home))
        assertEquals("id=n2", SessionRecorder.target(Act.DismissNotice("n2"), home))
    }

    @Test fun resultsSayWhatHappened() {
        assertEquals("Opened Chrome directly. This is its screen now; check it.", DirectRequest.delivered(true, "Chrome", "Chrome", false))
        assertEquals("Sent to Clock without opening a screen.", DirectRequest.delivered(false, null, "Clock", false))
        assertEquals("Sent to Maps, and its page has changed. This is its screen now; check it.", DirectRequest.delivered(true, null, "Maps", false, changed = true))
        assertEquals("Sent to Maps, but no new screen opened. Check the screen or do it on screen.", DirectRequest.delivered(true, null, "Maps", false))
        assertEquals("Android is asking which app to use. Choose one on screen.", DirectRequest.delivered(true, "Android", "", true))
        assertEquals("No app on this phone handles that request. Nothing was opened. Do it on screen instead.",
            DirectRequest.refused(DirectRequest.Refusal.NO_APP))
        for (refusal in DirectRequest.Refusal.entries) {
            val words = DirectRequest.refused(refusal)
            assertTrue(words, words.length <= 200 && words.endsWith(DirectRequest.FALLBACK))
            assertTrue(refusal.code.matches(Regex("[a-z_]+")))
        }
    }
}
