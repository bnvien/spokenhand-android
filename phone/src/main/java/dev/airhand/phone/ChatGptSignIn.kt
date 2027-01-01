package dev.airhand.phone

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import dev.airhand.screenAvailable
import java.io.IOException
import java.math.BigInteger
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.RSAPublicKeySpec
import java.util.Base64
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import javax.net.ssl.HttpsURLConnection
import kotlin.concurrent.thread

/**
 * One sign-in with ChatGPT. The phone's browser asks the owner, and OpenAI's answer comes back to an address that only this phone has. The code in it is
 * worth nothing without the secret made here. [known]: the name OpenAI gave this app at an earlier sign-in. [host]: a random number for this installation.
 */
internal class ChatGptSignIn(private val web: ChatGptWeb, host: String, private val known: String?, private val clock: () -> Long = System::currentTimeMillis,
                             port: Int = PORT) : AutoCloseable {
    /** [anew]: the name from before may be at fault, so the next one asks for another. */
    class Failed(val words: String, val anew: Boolean = false) : Exception()

    private val state = random()
    private val nonce = random()
    private val secret = random()
    private val server = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)).let { here ->
        try { ServerSocket(port, 8, here) } catch (_: IOException) { ServerSocket(0, 8, here) }
    }
    private val back = "http://127.0.0.1:${server.localPort}/auth/callback"
    private val answer = CompletableFuture<Map<String, String>>()

    /** What the browser opens at OpenAI. */
    val address = "/api/accounts/authorize?" + form(linkedMapOf("client_id" to (known ?: "dynamic_agent_client")).apply { if (known == null) put("agent_name_hint", APP_NAME) } +
        linkedMapOf("ext_agent_host_id" to host, "response_type" to "code", "redirect_uri" to back, "scope" to "openid profile email offline_access resource.invoke $USE",
            "resource" to ChatGpt.RESOURCE, "state" to state, "nonce" to nonce, "code_challenge_method" to "S256", "code_challenge" to base64(sha256(secret.toByteArray()))))

    init {
        // A browser opens lines that it does not use, so none waits for another.
        thread(isDaemon = true, name = "airhand-sign-in") { runCatching { while (true) server.accept().let { line -> thread(isDaemon = true, name = "airhand-sign-in-page") { runCatching { line.use(::page) } } } } }
    }

    private fun page(line: Socket) {
        line.soTimeout = 10_000
        val input = line.getInputStream().buffered()
        val first = buildString { while (length < 8_192) { val c = input.read(); if (c < 32) break; append(c.toChar()) } }.split(' ')
        val asked = first.getOrNull(1).orEmpty()
        val said = if (first[0] == "GET" && asked.substringBefore('?') == "/auth/callback") fields(asked.substringAfter('?', "")) else emptyMap()
        val mine = said["state"] == state
        val words = if (mine) "<!doctype html><meta name=viewport content=\"width=device-width\"><title>$APP_NAME</title><p style=\"font:20px sans-serif;margin:3em 1.5em\">You can close this page and go back to $APP_NAME.</p>" else ""
        line.getOutputStream().run {
            write(("HTTP/1.1 ${if (mine) "200 OK" else "404 Not Found"}\r\nContent-Type: text/html; charset=utf-8\r\nCache-Control: no-store\r\nReferrer-Policy: no-referrer\r\n" +
                "Content-Length: ${words.length}\r\nConnection: close\r\n\r\n$words").toByteArray())
            flush()
        }
        if (mine) answer.complete(said)
    }

    /** Waits for the owner and OpenAI. [came]: the browser is done. The name OpenAI gave this app, and the sign-in. */
    fun finish(came: () -> Unit): ChatGptSession {
        val said = try { answer.get(WAIT_MS, TimeUnit.MILLISECONDS) } finally { close() }
        came()
        if (said["iss"].let { it != null && it != ISSUER }) throw Failed(REFUSED)
        said["error"]?.let { throw if (it == "access_denied") Failed("You didn’t allow it in ChatGPT, so nothing changed.") else Failed(REFUSED, anew = true) }
        val client = said["client_id"] ?: known ?: throw Failed(REFUSED)
        if (known != null && client != known) throw Failed(REFUSED, anew = true)
        val (status, reply) = web.ask(ChatGpt.TOKEN, mapOf("grant_type" to "authorization_code", "client_id" to client, "code" to (said["code"] ?: throw Failed(REFUSED)),
            "code_verifier" to secret, "redirect_uri" to back, "resource" to ChatGpt.RESOURCE))
        if (status != 200) throw Failed(REFUSED, anew = true)
        if (!runCatching { fits(reply["id_token"] as String, keys(), client, nonce, clock()) }.getOrElse { if (it is IOException) throw it else false }) throw Failed(REFUSED)
        if (USE !in (reply["scope"] as? String).orEmpty().split(' ')) throw Failed("ChatGPT didn’t let $APP_NAME use your subscription. Sign in again and allow it.")
        return ChatGptSession.of(reply, client, null, clock())
    }

    private fun keys() = (web.ask("/.well-known/jwks.json", null).second["keys"] as List<*>).map { it as Map<*, *> }

    /** From any thread. */
    override fun close() { answer.cancel(false); runCatching { server.close() } }

    companion object {
        const val ISSUER = "https://auth.openai.com"
        const val USE = "chatgpt.tokens.use.direct"
        private const val PORT = 1455
        private const val WAIT_MS = 600_000L
        private const val REFUSED = "ChatGPT didn’t complete the sign-in. Try again."

        private fun random() = base64(ByteArray(32).also(SecureRandom()::nextBytes))
        private fun base64(bytes: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
        fun form(fields: Map<String, String>) = fields.entries.joinToString("&") { (name, value) -> name + "=" + URLEncoder.encode(value, "UTF-8") }
        private fun fields(text: String) = text.split('&').filter { '=' in it }.associate { it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8") }

        /** The ID token is OpenAI's own, made for this app and this very sign-in, and still good. Nothing in it is kept. */
        fun fits(token: String, keys: List<Map<*, *>>, client: String, nonce: String, now: Long): Boolean {
            val (head, body, mark) = token.split('.').also { require(it.size == 3) }
            fun bytes(part: String) = Base64.getUrlDecoder().decode(part)
            fun read(part: String) = checkNotNull(EngineJson.read(bytes(part).decodeToString()))
            // RS256 is the only one OpenAI names. The key is chosen by us, never by the token's word for how it is signed.
            val top = read(head).also { require(it["alg"] == "RS256") }
            val key = keys.single { it["kid"] == top["kid"] && it["kty"] == "RSA" }
            fun number(name: String) = BigInteger(1, bytes(key[name] as String))
            val good = Signature.getInstance("SHA256withRSA").run {
                initVerify(KeyFactory.getInstance("RSA").generatePublic(RSAPublicKeySpec(number("n"), number("e"))))
                update("$head.$body".toByteArray())
                verify(bytes(mark))
            }
            val said = read(body)
            return good && said["iss"] == ISSUER && client in (said["aud"].let { it as? List<*> ?: listOf(it) }) && said["nonce"] == nonce && (said["exp"] as Number).toLong() * 1_000 > now
        }
    }
}

/** The subscription on this phone: the sign-in as Setup has it, for as long as the app runs, and where it is kept. Main thread, except where it says so. */
internal class ChatGptDesk(private val phone: PhoneApp) {
    private val key = DeviceKey(phone, KeySlot.CHATGPT)
    private val notes = phone.getSharedPreferences("chatgpt", 0)
    private val main = Handler(Looper.getMainLooper())
    val plan = ChatGpt(object : ChatGpt.Vault {
        override val open get() = phone.screenAvailable()
        override fun read(permit: AccessWindow): ChatGptSession { lateinit var kept: ChatGptSession; key.authorize(permit) { kept = ChatGptSession.read(it) }; return kept }
        override fun save(session: ChatGptSession) = key.save(session.bytes())
        override fun forget() = key.eraseStoredKey()
    }, web)

    val signedIn get() = key.configured
    /** What Setup says below the button. */
    var words = ""
        private set
    /** The owner is in the browser. */
    val asking get() = pending != null
    /** The browser is done and OpenAI is being asked. */
    var working = false
        private set
    /** The first sign-in was a moment ago, and the owner has not read yet what it means. */
    var greets = false
        private set
    fun greeted() { greets = false; notes.edit().putBoolean("greeted", true).apply() }
    /** The page that shows it. */
    var changed: () -> Unit = {}
    private var pending: ChatGptSignIn? = null

    /** From any thread. */
    fun tell() { main.post { changed() } }

    /** [browse] opens the address in the browser. Who closes that page again has changed nothing. */
    fun signIn(browse: (Intent) -> Unit) {
        pending?.close()
        val host = notes.getString("host", null) ?: "urn:uuid:${java.util.UUID.randomUUID()}".also { notes.edit().putString("host", it).apply() }
        val client = notes.getString("client", null)
        // OpenAI shows its own page when it no longer knows the name, and nothing comes back. So the next try asks for a new one, unless this one gets an answer.
        notes.edit().remove("client").apply()
        val one = try { ChatGptSignIn(web, host, client) } catch (_: IOException) { return say("The sign-in couldn’t start. Try again.") }
        pending = one
        say("")
        try { browse(Intent(Intent.ACTION_VIEW, Uri.parse((testSite ?: ChatGptSignIn.ISSUER) + one.address)).putExtras(Bundle().apply { putBinder("android.support.customtabs.extra.SESSION", null) })) }
        catch (_: android.content.ActivityNotFoundException) { pending = null; one.close(); return say("Signing in needs a browser, and this phone has none.") }
        // The app is still in front, so Android lets it.
        runCatching { TypingService.start(phone) }
        thread(isDaemon = true, name = "airhand-sign-in-wait") {
            val problem = runCatching {
                val session = one.finish { main.post { say("Signing in…", busy = true) }; front() }
                plan.keep(session)
                notes.edit().putString("client", session.client).apply()
                phone.onSubscription = true
            }.exceptionOrNull()
            if (client != null && problem is ChatGptSignIn.Failed && !problem.anew) notes.edit().putString("client", client).apply()
            main.post {
                if (pending !== one) return@post
                pending = null
                if (!phone.typing.open) TypingService.stop(phone)
                greets = problem == null && !notes.getBoolean("greeted", false)
                say(when (problem) { null, is java.util.concurrent.TimeoutException -> ""; is ChatGptSignIn.Failed -> problem.words; is IOException -> "The internet connection failed. Try again."; else -> "The sign-in couldn’t be saved. Try again." })
            }
        }
    }

    /** Setup comes back over the browser's page, which belongs to the same task. */
    private fun front() = runCatching { phone.startActivity(Intent(phone, SettingsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)) }

    fun signOut() {
        phone.onSubscription = false
        thread(isDaemon = true, name = "airhand-sign-out") {
            val told = plan.signOut(AccessWindow(android.os.SystemClock::elapsedRealtime) { true })
            main.post { say(if (told) "" else "Signed out on this phone. ChatGPT couldn’t confirm it, so also disconnect $APP_NAME in ChatGPT’s settings.") }
        }
    }

    private fun say(text: String, busy: Boolean = false) { words = text; working = busy; changed() }

    companion object {
        /** Instrumented lab only: a stand-in for OpenAI's page. */
        @Volatile internal var testSite: String? = null
            get() = if (BuildConfig.DEBUG) field else null

        /** One fixed origin, no redirects, and nothing of it in a log. */
        val web = ChatGptWeb { path, form ->
            val line = URL(ChatGptSignIn.ISSUER + path).openConnection() as HttpsURLConnection
            try {
                line.instanceFollowRedirects = false
                line.useCaches = false
                line.connectTimeout = 10_000
                line.readTimeout = 15_000
                if (form != null) {
                    line.requestMethod = "POST"
                    line.doOutput = true
                    line.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
                    line.outputStream.use { it.write(ChatGptSignIn.form(form).toByteArray()) }
                }
                val status = line.responseCode
                val said = (if (status < 400) line.inputStream else line.errorStream)?.use { it.readNBytes(262_144).decodeToString() }.orEmpty()
                status to runCatching { EngineJson.read(said) }.getOrNull().orEmpty()
            } finally { line.disconnect() }
        }
    }
}
