package dev.airhand.phone

import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URL
import java.net.URLDecoder
import java.net.HttpURLConnection
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.interfaces.RSAPublicKey
import java.util.Base64
import java.util.Collections
import kotlin.concurrent.thread

/** OpenAI's models on the owner's ChatGPT subscription: how it is asked, how the sign-in is made, renewed and ended, and that it never turns to the API key. */
class ChatGptTest {
    @get:Rule val pictures: org.junit.rules.TestRule = PicturesOn()
    private var time = 1_000_000_000L
    private val permit = AccessWindow.agent({ 0L }) { true }
    private val limits = mutableListOf<Boolean>()

    @Before fun choose() { CameraSight.clock = { 0L }; ChatGpt.on = true; ChatGpt.limit = { limits += it } }
    @After fun back() { ChatGpt.on = false; ChatGpt.limit = {}; ResearchSettings.use(Job.RESEARCHER.preselected, Job.HELPER.preselected) }

    private inner class Vault(var kept: ChatGptSession?) : ChatGpt.Vault {
        override var open = true
        var failing = false
        val saved = Collections.synchronizedList(mutableListOf<String>())
        override fun read(permit: AccessWindow) = checkNotNull(kept)
        override fun save(session: ChatGptSession) { if (failing) throw IOException("locked"); saved += session.access; kept = ChatGptSession.read(session.bytes()) }
        override fun forget() { kept = null }
    }
    private fun session(left: Long, n: Int = 0) = ChatGptSession("oaiapp_1", "access-$n", "refresh-$n", time + left)
    private fun fresh(n: Int): Pair<Int, Map<String, Any?>> = 200 to mapOf("access_token" to "access-$n", "refresh_token" to "refresh-$n", "expires_in" to 3600)
    private fun ChatGpt.token(): String { var token = ""; authorize(permit) { token = it }; return token }
    private fun failure(work: () -> Unit) = checkNotNull(runCatching(work).exceptionOrNull())

    // ---- Requests

    private val view = ScreenView("app", "Home", emptyList(), image = "one".toByteArray(), id = 1, thread = ThreadText(emptyList(), 0))
    private fun question(line: LineProvider, tier: ServiceTier) =
        line.question(OpenAiProfile.SOL_LOW_ULTRAFAST, view, "words", "one".toByteArray(), null, tier, true, "image/jpeg", "low", null, set = Skills.now())

    @Test fun onlyWhatASubscriptionRefusesIsLeftOut() {
        val key = question(OpenAiLine, ServiceTier.ULTRAFAST)
        val plan = question(ChatGptLine, ServiceTier.ULTRAFAST)
        assertEquals(setOf("max_output_tokens", "max_tool_calls", "prompt_cache_options"), key.keys - plan.keys)
        assertTrue("prompt_cache_breakpoint" in EngineJson.write(key))
        assertFalse("prompt_cache_breakpoint" in EngineJson.write(plan))
        for (name in plan.keys - "input") assertEquals(name, key[name], plan[name])
        assertEquals(EngineJson.write(key["input"]!!.let { mapOf("x" to it) }).replace(Regex(",\"prompt_cache_breakpoint\":\\{[^}]*\\}"), ""), EngineJson.write(mapOf("x" to plan["input"])))
        assertEquals("response.create" to false, plan["type"] to plan["store"])
        val ahead = ChatGptLine.ahead(OpenAiProfile.SOL_LOW, null, null, ServiceTier.DEFAULT, "low", Skills.now())
        assertEquals(false, ahead["generate"])
        assertFalse("prompt_cache_options" in ahead)
    }

    @Test fun overHttpItIsAskedAsAStreamWithoutWhatItRefuses() {
        ResearchSettings.use(ChatGpt.running(Job.RESEARCHER.preselected), ChatGpt.running(Job.HELPER.preselected))
        val helper = ResearchSettings.helper
        assertEquals(KeySlot.CHATGPT to ServiceTier.FAST, helper.model.slot to helper.speed)
        assertEquals("priority", ChatGpt.streamed(mapOf("service_tier" to helper.speed.wire))["service_tier"])
        val small = ChatGpt.streamed(ChatFollowUp.request(helper, emptyList(), ChatItem("k", 0L, ChatItem.Kind.TYPED, "Hello")))
        for (engine in listOf(ResearchSettings.deepResearcher, ResearchSettings.lightResearcher)) {
            assertEquals(KeySlot.CHATGPT, engine.model.slot)
            val step = if (engine === ResearchSettings.deepResearcher) Act.Research("A lamp", "") else Act.Research("A lamp", kind = ResearchKind.QUICK, answer = false)
            val asked = checkNotNull(EngineJson.read(HostedSearch.request(step, engine)))
            assertFalse("no code runs at OpenAI's side", "shell" in EngineJson.write(asked["tools"]!!.let { mapOf("x" to it) }))
            form(asked)
        }
        form(small)
        // A conversation's summary and a light question have one text as their input.
        form(ChatGpt.streamed(mapOf("model" to "m", "store" to false, "max_output_tokens" to 5, "input" to "words")))
        val map = MapQuestions(ChatGpt.running(OpenAiProfile.SOL_LOW), "Fir", { true }, emptySet(), emptySet(), "lab.fir") { error("not sent") }.packet("look", mapOf("type" to "object"), "words", emptyList())
        assertFalse(map, "max_output_tokens" in map)
        assertTrue("response.create" in map)
    }
    private fun form(asked: Map<String, Any?>) {
        assertEquals(true to false, asked["stream"] to asked["store"])
        assertTrue(asked["input"] is List<*>)
        assertFalse(EngineJson.write(asked), listOf("max_output_tokens", "max_tool_calls", "prompt_cache_options", "previous_response_id").any { it in asked })
    }

    @Test fun theKeysRequestsStayAsTheyWere() {
        ChatGpt.on = false
        assertSame(OpenAiProfile.SOL_LOW_FAST, ChatGpt.running(OpenAiProfile.SOL_LOW_FAST))
        val job = Job.HELPER.preselected
        assertSame(job, ChatGpt.running(job))
        val asked = checkNotNull(EngineJson.read(HostedSearch.request(Act.Research("A lamp", kind = ResearchKind.QUICK, answer = false), ResearchSettings.lightResearcher)))
        assertTrue("max_output_tokens" in asked && "max_tool_calls" in asked && "stream" !in asked && EngineJson.read(asked["input"] as String)?.get("question") == "A lamp")
    }

    @Test fun anEmptyEndIsFilledFromTheParts() {
        fun event(json: String) = "data: $json\n\n"
        val one = """{"type":"message","content":[{"type":"output_text","text":"Found it"}]}"""
        val said = event("""{"type":"response.output_item.done","output_index":1,"item":$one}""") + event("""{"type":"response.output_item.done","output_index":0,"item":{"type":"reasoning"}}""") +
            event("""{"type":"response.completed","response":{"status":"completed","output":[],"usage":{"input_tokens":3}}}""")
        fun read(parts: Boolean) = (EngineJson.read(ResponseStream.read(said.byteInputStream(), errors = true, parts = parts) {})!!["response"] as Map<*, *>)
        assertEquals(listOf("reasoning", "message"), (read(true)["output"] as List<*>).map { (it as Map<*, *>)["type"] })
        assertEquals("completed", read(true)["status"])
        assertEquals(emptyList<Any>(), read(false)["output"])
    }

    @Test fun everySpeedIsThereAndFastHasItsNameOfASubscription() {
        for (own in OpenAiProfile.entries) assertEquals(own.speed, ChatGpt.running(own).speed)
        for (job in Job.entries) ChatGpt.running(job.preselected).let { assertEquals(job.preselected.speed to job.preselected.model.speeds, it.speed to it.model.speeds) }
        assertEquals(listOf("ultrafast", "priority", "default"), ServiceTier.entries.map { question(ChatGptLine, it)["service_tier"] })
        assertEquals("priority", ChatGptLine.ahead(OpenAiProfile.SOL_LOW_FAST, null, null, ServiceTier.FAST, "low", Skills.now())["service_tier"])
        assertEquals("fast", question(OpenAiLine, ServiceTier.FAST)["service_tier"])
        ChatGpt.on = false
        assertEquals(ServiceTier.FAST, ChatGpt.running(OpenAiProfile.SOL_LOW_FAST).speed)
        assertSame("Claude stays on its key", ClaudeProfile.OPUS, ChatGpt.running(ClaudeProfile.OPUS))
    }

    // ---- Never the key

    private class Link(vararg val answers: String) : ModelLink {
        val packets = mutableListOf<Map<String, Any?>>()
        override val lastReceived = 0L
        override fun connect() = Unit
        override fun ping() = Unit
        override fun close() = Unit
        override fun send(text: String) { packets += checkNotNull(EngineJson.read(text)) }
        override fun receive() = answers.getOrNull(packets.size - 1) ?: throw java.io.EOFException()
    }
    private fun line(vararg links: Link) = links.toMutableList().let { left -> PlannerLine(ChatGpt.running(OpenAiProfile.SOL_LOW_ULTRAFAST), { false }, { "image/jpeg" }, { 0L }, { _, _ -> {} }) { left.removeAt(0) } }
    private fun PlannerLine.ask() = Request().next("Go home", view, emptyList(), emptyList(), permit, "run")
    private val done = """{"type":"response.completed","response":{"id":"r","status":"completed","service_tier":"default","usage":{"input_tokens":9,"output_tokens":2},"output":[{"type":"message","content":[{"type":"output_text","text":""" +
        ScreenJson.quote("""{"steps":[{"note":"Going home","effect":"NONE","act":{"op":"Home"}}],"notes":""}""") + "}]}]}}"

    @Test fun aReachedLimitEndsTheTaskAtOnceInBothForms() {
        val full = """"error":{"code":"subscription_sharing_usage_limit_exceeded"}"""
        for (said in listOf("""{"type":"error","status":429,$full}""", """{"type":"response.failed","response":{"id":"r","status":"failed",$full}}""")) {
            limits.clear()
            val first = Link(said)
            val problem = failure { line(first, Link(done)).ask() } as Blocked
            assertEquals(ChatGpt.LIMIT, problem.explanation)
            assertEquals("asked once, at one speed", 1, first.packets.size)
            assertFalse(problem.retryable)
            assertEquals(listOf(true), limits)
        }
        limits.clear()
        line(Link(done)).ask()
        assertEquals("a request that works takes the band away", listOf(false), limits)
    }

    @Test fun aLineWhoseTokenEndedIsOpenedAnew() {
        val next = Link(done)
        line(Link("""{"type":"error","status":401,"error":{"code":"token_expired"}}"""), next).ask()
        assertEquals(1, next.packets.size)
    }

    @Test fun aBusySpeedGivesWayToTheNextSlowerOne() {
        val busy = Link("""{"type":"error","status":503,"error":{"code":"server_is_overloaded"}}""")
        val next = Link(done)
        line(busy, next).ask()
        assertEquals(listOf("ultrafast", "priority"), (busy.packets + next.packets).map { it["service_tier"] })
    }

    @Test fun nothingTurnsToTheKeyByItself() {
        // The choice is made in Setup alone, and by signing in or out there.
        assertEquals(listOf("ChatGptSignIn", "SettingsActivity"), AppSource.shipped.filter { Regex("onSubscription = ").containsMatchIn(it.readText()) }.map { it.nameWithoutExtension }.sorted())
        val api = AppSource.text("OpenAI")
        assertTrue("the subscription has no key to use", "Company(\"ChatGPT\", RESPONSES, null, openAi.headers, plan)" in api)
        assertTrue("decisions never have the token", Regex("DECISIONS, vault").containsMatchIn(api) && api.split("chatGpt").size == 3)
        assertFalse("nor has the voice", AppSource.shipped.filter { it.name.startsWith("LiveVoice") }.any { "subscription" in it.readText() || "ChatGpt" in it.readText() })
        assertEquals("a dead sign-in stays chosen", 1, Regex("onSubscription = false").findAll(AppSource.text("ChatGptSignIn")).count())
    }

    // ---- Searches and maps stop with the reason

    private val full = """{"type":"response.failed","response":{"id":"r","status":"failed","error":{"code":"subscription_sharing_usage_limit_exceeded"}}}"""

    private fun searching(step: Act.Lookup, problem: Blocked): Pair<AgentResult, Int> {
        ResearchSettings.use(ChatGpt.running(Job.RESEARCHER.preselected), ChatGpt.running(Job.HELPER.preselected))
        var asked = 0
        // A planner of another company would carry on.
        val planner = object : Brain {
            override val info = EngineInfo(Part.BRAIN, "fake", "Fake", Runs.PHONE)
            override fun next(goal: String, view: ScreenView, history: List<Turn>, apps: List<String>, permit: AccessWindow, run: String) =
                if (++asked == 1) Decision(step, "Looking it up", research = PhoneResearch.Selection("collect", "", emptyList())) else Decision(Act.GiveUp("Nothing found"), "Done")
        }
        val hands = object : Hands {
            override fun apps() = listOf("Books")
            override fun observe() = ScreenView("com.android.vending", "Books", listOf(ScreenItem(1, "text", "Library")), image = "one".toByteArray(), id = 1, thread = ThreadText(emptyList(), 0))
            override fun perform(act: Act, view: ScreenView): Done = Done.Unchanged(view)
        }
        val research = PhoneResearch(search = { sent, _, _ -> assertEquals(KeySlot.CHATGPT, sent.engine.model.slot); throw problem })
        return AgentLoop(planner, hands, AccessWindow.agent({ 0L }) { true }, research = research).start("Look up the tower", "lab") to asked
    }

    @Test fun aSearchThatIsRefusedForGoodEndsTheTaskWithTheReason() {
        for (step in listOf(Act.Research("tower", kind = ResearchKind.QUICK, answer = false), Act.Research("tower"), Act.FindPictures("tower")))
            for ((problem, words) in listOf(ChatGpt.refusal(429, "subscription_sharing_usage_limit_exceeded") to ChatGpt.LIMIT, ChatGpt.refusal(401, null) to ChatGpt.AGAIN)) {
                val (result, asked) = searching(step, problem)
                assertEquals("$step", 1, asked)
                assertTrue(result.summary, words in result.summary)
            }
        assertEquals("any other failure leaves the planner to go on", 2, searching(Act.Research("tower", kind = ResearchKind.QUICK, answer = false), ChatGpt.refusal(503, null)).second)
        assertFalse("nor does the key's own limit change", OpenAI.refusal(429).over)
    }

    private fun questions(link: Link) = MapQuestions(ChatGpt.running(OpenAiProfile.SOL_LOW), "Books", { true }, emptySet(), emptySet(), "lab.books") { link }
    private val pages = (1..8).map { n -> MapPage(n, false).apply { labels["Home"] = MapLabel("Home", MapLabel.Kind.BUTTON) } }

    @Test fun aMapAsksNothingMoreOnceItIsRefusedForGood() {
        val link = Link(full, done)
        questions(link).use {
            it.names(pages)
            assertTrue(it.ended)
            assertNull(it.sort(emptyList()))
            assertEquals("two batches of pages, one question", 1, link.packets.size)
            assertEquals(ChatGpt.LIMIT, it.refusal)
        }
        val busy = Link("""{"type":"error","status":503,"error":{"code":"server_is_overloaded"}}""", done)
        questions(busy).use { it.names(pages); assertFalse("a busy moment ends nothing", it.ended); assertEquals(2, busy.packets.size) }
    }

    // ---- Renewal

    @Test fun twoAtTheSameMomentRenewOnce() {
        val vault = Vault(session(60_000))
        val asked = java.util.concurrent.atomic.AtomicInteger()
        val plan = ChatGpt(vault, { path, form ->
            assertEquals(ChatGpt.TOKEN to "refresh-0", path to form!!["refresh_token"])
            Thread.sleep(80)
            assertTrue("nothing is used before it is stored", vault.saved.isEmpty())
            fresh(asked.incrementAndGet())
        }, { time })
        val got = Collections.synchronizedList(mutableListOf<String>())
        List(4) { thread { got += plan.token() } }.forEach { it.join() }
        assertEquals(List(4) { "access-1" }, got)
        assertEquals(1, asked.get())
        assertEquals(listOf("access-1"), vault.saved)
    }

    @Test fun aRenewalThatCouldNotBeStoredIsNotLost() {
        val vault = Vault(session(1_000)).apply { failing = true }
        var asked = 0
        val plan = ChatGpt(vault, { _, _ -> fresh(++asked) }, { time })
        failure { plan.token() }
        vault.failing = false
        assertEquals("access-1", plan.token())
        assertEquals("OpenAI gives each only once", 1, asked)
    }

    @Test fun withoutTheNetworkAGoodTokenIsStillUsed() {
        val offline = ChatGptWeb { _, _ -> throw IOException("offline") }
        assertEquals("access-0", ChatGpt(Vault(session(60_000)), offline, { time }).token())
        val problem = failure { ChatGpt(Vault(session(-1)), offline, { time }).token() } as Blocked
        assertEquals(FeedbackKind.NETWORK, problem.kind)
    }

    @Test fun aDeadSignInIsForgottenAndSaidPlainly() {
        for (error in listOf<Any>("invalid_grant", mapOf("code" to "refresh_token_reused"))) {
            val vault = Vault(session(0))
            val problem = failure { ChatGpt(vault, { _, _ -> 400 to mapOf("error" to error) }, { time }).token() } as Blocked
            assertEquals("Sign in to ChatGPT again in Setup.", problem.explanation)
            assertNull(vault.kept)
        }
        val vault = Vault(session(0))
        failure { ChatGpt(vault, { _, _ -> 503 to emptyMap() }, { time }).token() }
        assertNotNull("a fault at OpenAI ends no sign-in", vault.kept)
    }

    @Test fun aRefusedTokenIsRenewedOnce() {
        val vault = Vault(session(3_000_000))
        var asked = 0
        val plan = ChatGpt(vault, { _, _ -> fresh(++asked) }, { time })
        assertTrue(plan.refused(401, null, "access-0", permit) is ChatGpt.Renewed)
        assertEquals("access-1", plan.token())
        assertEquals("a new one that is refused too ends it", ChatGpt.AGAIN, (plan.refused(401, null, "access-1", permit) as Blocked).explanation)
        assertEquals(1, asked)
        assertEquals(ChatGpt.LIMIT, (plan.refused(429, "subscription_sharing_usage_limit_exceeded", "access-1", permit) as Blocked).explanation)
    }

    @Test fun onALockedPhoneNothingIsRenewedThatCouldNotBeStored() {
        val never = ChatGptWeb { _, _ -> error("asked") }
        assertEquals("access-0", ChatGpt(Vault(session(60_000)).apply { open = false }, never, { time }).token())
        assertEquals(ChatGpt.LOCKED, (failure { ChatGpt(Vault(session(0)).apply { open = false }, never, { time }).token() } as Blocked).explanation)
    }

    @Test fun signingOutDeletesAlsoWhenOpenAiCannotBeAsked() {
        for ((status, told) in listOf(200 to true, 503 to false, 0 to false)) {
            val vault = Vault(session(0))
            var form = emptyMap<String, String>()
            val plan = ChatGpt(vault, { path, sent -> assertEquals(ChatGpt.REVOKE, path); form = sent!!; if (status == 0) throw IOException() else status to emptyMap() }, { time })
            assertEquals(told, plan.signOut(permit))
            assertNull(vault.kept)
            assertEquals("refresh-0", form["token"])
        }
    }

    // ---- The sign-in

    private val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
    private fun base64(bytes: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    private val keys = (pair.public as RSAPublicKey).let { listOf(mapOf("kid" to "k", "kty" to "RSA", "n" to base64(it.modulus.toByteArray()), "e" to base64(it.publicExponent.toByteArray()))) }
    private fun token(nonce: Any?, change: Map<String, Any?> = emptyMap(), head: Map<String, Any?> = mapOf("alg" to "RS256", "kid" to "k")): String {
        val said = mapOf("iss" to ChatGptSignIn.ISSUER, "aud" to listOf("oaiapp_1"), "nonce" to nonce, "exp" to time / 1_000 + 60) + change
        val text = base64(EngineJson.write(head).toByteArray()) + "." + base64(EngineJson.write(said).toByteArray())
        return text + "." + base64(Signature.getInstance("SHA256withRSA").run { initSign(pair.private); update(text.toByteArray()); sign() })
    }

    @Test fun onlyOpenAisOwnTokenForThisSignInFits() {
        fun fits(token: String) = runCatching { ChatGptSignIn.fits(token, keys, "oaiapp_1", "n", time) }.getOrDefault(false)
        assertTrue(fits(token("n")))
        assertTrue(fits(token("n", mapOf("aud" to "oaiapp_1"))))
        for (wrong in listOf(token("other"), token(null), token("n", mapOf("iss" to "https://example.com")), token("n", mapOf("aud" to listOf("oaiapp_2"))), token("n", mapOf("exp" to time / 1_000)),
            token("n", head = mapOf("alg" to "none", "kid" to "k")), token("n", head = mapOf("alg" to "RS256", "kid" to "x")), token("n").dropLast(6) + "AAAAAA", token("n").substringBeforeLast('.') + ".", "", "a.b.c"))
            assertFalse(wrong, fits(wrong))
        val (head, _, mark) = token("n").split('.')
        assertFalse("other words below the same signature", fits(head + "." + base64("""{"iss":"${ChatGptSignIn.ISSUER}","aud":"oaiapp_1","nonce":"n","exp":9999999999}""".toByteArray()) + "." + mark))
    }

    private fun asked(address: String) = address.substringAfter('?').split('&').associate { it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8") }
    private fun visit(address: String) = (URL(address).openConnection() as HttpURLConnection).run { responseCode.also { disconnect() } }
    private fun signIn(known: String? = null, port: Int = 0, reply: (Map<String, String>) -> Map<String, Any?> = { emptyMap() }, said: (Map<String, String>) -> Map<String, String>): Pair<ChatGptSignIn, Result<ChatGptSession>> {
        lateinit var page: Map<String, String>
        val one = ChatGptSignIn({ path, form ->
            if ("jwks" in path) 200 to mapOf("keys" to keys) else {
                assertEquals(page["redirect_uri"], form!!["redirect_uri"])
                assertEquals(page["code_challenge"], base64(java.security.MessageDigest.getInstance("SHA-256").digest(form["code_verifier"]!!.toByteArray())))
                200 to mapOf("access_token" to "a", "refresh_token" to "r", "expires_in" to 3600, "scope" to page["scope"], "id_token" to token(page["nonce"])) + reply(page)
            }
        }, "urn:uuid:1", known, { time }, port)
        page = asked(one.address)
        assertEquals("any other visitor gets nothing", 404, visit(page["redirect_uri"] + "?code=c&state=wrong"))
        thread { visit(page["redirect_uri"] + "?" + ChatGptSignIn.form(said(page) + ("state" to page["state"]!!))) }
        return one to runCatching { one.finish {} }
    }
    private val yes = mapOf("code" to "c", "client_id" to "oaiapp_1")

    @Test fun theBrowsersAnswerBecomesASignIn() {
        val (one, session) = signIn { yes }
        assertEquals("oaiapp_1" to "a", session.getOrThrow().let { it.client to it.access })
        val page = asked(one.address)
        assertEquals("dynamic_agent_client" to APP_NAME, page["client_id"] to page["agent_name_hint"])
        assertTrue(page["redirect_uri"]!!.matches(Regex("http://127\\.0\\.0\\.1:\\d+/auth/callback")))
        // Later the name OpenAI gave, which it need not repeat, and no hint.
        val (again, second) = signIn(known = "oaiapp_1") { mapOf("code" to "c") }
        assertTrue(second.isSuccess)
        assertEquals("oaiapp_1" to null, asked(again.address).let { it["client_id"] to it["agent_name_hint"] })
    }

    @Test fun whatDoesNotFitIsNoSignIn() {
        fun problem(result: Pair<ChatGptSignIn, Result<ChatGptSession>>) = result.second.exceptionOrNull() as ChatGptSignIn.Failed
        assertEquals("You didn’t allow it in ChatGPT, so nothing changed.", problem(signIn { mapOf("error" to "access_denied") }).words)
        assertTrue("no name came", !problem(signIn { mapOf("code" to "c") }).anew)
        assertTrue("another name", problem(signIn(known = "oaiapp_9") { yes }).anew)
        problem(signIn { yes + ("iss" to "https://example.com") })
        problem(signIn(reply = { mapOf("id_token" to token("other")) }) { yes })
        assertTrue("allow it" in problem(signIn(reply = { mapOf("scope" to "openid") }) { yes }).words)
    }

    @Test fun aTakenPortIsNoObstacle() {
        ServerSocket(0, 1, InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))).use { taken ->
            val (one, session) = signIn(port = taken.localPort) { yes }
            assertTrue(session.isSuccess)
            assertFalse(":${taken.localPort}/" in asked(one.address)["redirect_uri"]!!)
        }
    }

    // ---- What stays on the phone

    @Test fun noTokenGetsIntoWordsLogsOrTheExport() {
        val session = session(0)
        assertEquals("ChatGptSession", "$session")
        assertFalse(listOf(session.bytes().decodeToString()).any { "id_token" in it || "email" in it })
        for (name in listOf("ChatGpt", "ChatGptSignIn")) assertFalse(name, Regex("Log\\.|println|printStackTrace").containsMatchIn(AppSource.text(name)))
        for (name in listOf("DataCopy", "DataFile", "DataDesk", "DataPage", "SessionRecorder")) assertFalse(name, Regex("ChatGpt|KeySlot|DeviceKey|subscription|\"chatgpt\"").containsMatchIn(AppSource.text(name)))
        assertTrue("sealed outside of Android's backup", "File(context.noBackupFilesDir, \"provider\${slot.suffix}.bin\")" in AppSource.text("DeviceKey"))
        val bytes = session.bytes()
        assertTrue(DeviceKey.valid(bytes, KeySlot.CHATGPT))
        assertFalse("a sign-in is no key, and a key no sign-in", KeySlot.keys.any { DeviceKey.valid(bytes, it) } || DeviceKey.valid(("sk-" + "a".repeat(40)).toByteArray(), KeySlot.CHATGPT))
    }

    @Test fun setupNamesThePartsByTheirCompany() {
        assertEquals(mapOf(KeySlot.OPENAI to "Planner, Helper", KeySlot.ANTHROPIC to "Researcher"), EngineCopy.users(KeySlot.OPENAI, KeySlot.ANTHROPIC, KeySlot.OPENAI))
        assertEquals(setOf(KeySlot.OPENAI), EngineCopy.users(KeySlot.OPENAI, KeySlot.OPENAI, KeySlot.OPENAI).keys)
        val choice = Engines.choice(Engines.FIRST_TRY)
        assertEquals("the voice still needs the key", listOf(KeySlot.OPENAI), EngineCopy.slots(choice, ChatGpt.running(Job.RESEARCHER.preselected).model))
        assertEquals("OpenAI", EngineCopy.recipients(choice, ChatGpt.running(Job.RESEARCHER.preselected).model))
    }
}
