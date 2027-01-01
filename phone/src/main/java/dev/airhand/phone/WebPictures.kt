package dev.airhand.phone

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.Proxy
import java.net.Socket
import java.net.URI
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import javax.net.ssl.HttpsURLConnection

/** A picture that a search named. Nothing of it is loaded yet, and all of it is untrusted. */
internal class FoundPicture(val image: URI?, val small: URI?, val page: URI, val caption: String) {
    /** The website's name as the owner reads it. */
    val site get() = site(page.host.orEmpty())
    // Neither addresses nor words reach a log through this class.
    override fun toString() = "FoundPicture"
    companion object { fun site(host: String) = host.lowercase().removePrefix("www.") }
}

/** A picture as the phone wrote it anew: a JPEG without anything else its file had. */
internal class LoadedPicture(val bytes: ByteArray, val width: Int, val height: Int)

/** A picture on its way into the chat. */
internal class ShownPicture(val bytes: ByteArray, val width: Int, val height: Int, val page: URI, val caption: String)

/** Which addresses are on the internet. The phone itself, the home network, a VPN and everything reserved are not. */
internal object PublicAddress {
    fun ok(address: InetAddress): Boolean = when (address) {
        is Inet4Address -> four(address.address)
        is Inet6Address -> six(address.address)
        else -> false
    }

    private fun four(b: ByteArray): Boolean {
        val a = b[0].toInt() and 0xff
        val c = b[1].toInt() and 0xff
        val d = b[2].toInt() and 0xff
        return when {
            a == 0 || a == 10 || a == 127 || a >= 224 -> false
            a == 100 && c in 64..127 -> false
            a == 169 && c == 254 -> false
            a == 172 && c in 16..31 -> false
            a == 192 && (c == 168 || c == 0 && d in listOf(0, 2) || c == 88 && d == 99) -> false
            a == 198 && (c == 18 || c == 19 || c == 51 && d == 100) -> false
            a == 203 && c == 0 && d == 113 -> false
            else -> true
        }
    }

    private fun six(b: ByteArray): Boolean {
        fun starts(vararg part: Int) = part.indices.all { b[it].toInt() and 0xff == part[it] }
        return when {
            // A mobile network without IPv4 writes an IPv4 address like this.
            starts(0, 0x64, 0xff, 0x9b, 0, 0, 0, 0, 0, 0, 0, 0) -> four(b.copyOfRange(12, 16))
            starts(0x20, 0x02) -> false
            starts(0x20, 0x01, 0x0d, 0xb8) || starts(0x20, 0x01, 0, 0) -> false
            else -> b[0].toInt() and 0xe0 == 0x20
        }
    }
}

/** One picture or page from the open web, within limits. Every address is checked, the one after each redirect too. */
internal class WebFetch(private val resolve: (String) -> List<InetAddress>, private val dial: Dial, private val clock: () -> Long) {
    /** The start of an answer. [body] is read only as far as the limits allow. */
    class Reply(val status: Int, val location: String?, val length: Long, val body: InputStream, val close: () -> Unit)
    /** Opens a connection to [url], only to an address that is [PublicAddress.ok]. [began] hears at once how to end it. */
    fun interface Dial { fun open(url: URI, picture: Boolean, limitMs: Int, began: (() -> Unit) -> Unit): Reply }

    /** Why nothing came. Only these words are in the log. */
    enum class Why { ADDRESS, HOME, REDIRECTS, STATUS, KIND, BYTES, SIZE, TIME, NETWORK, STOPPED }
    class Refused(val why: Why) : IOException(why.name)

    /** Ends the connection that is open now, from any thread. */
    class Stop {
        @Volatile var stopped = false
            private set
        private var end: (() -> Unit)? = null
        fun hold(end: () -> Unit) { if (synchronized(this) { this.end = end; stopped }) end() }
        fun stop() { synchronized(this) { stopped = true; end }?.let { runCatching(it) } }
    }

    private fun check(url: URI) {
        if (!url.scheme.equals("https", true) || url.host.isNullOrEmpty() || url.userInfo != null || url.port !in listOf(-1, 443)) throw Refused(Why.ADDRESS)
        val at = try { resolve(url.host.removeSurrounding("[", "]")) } catch (_: IOException) { throw Refused(Why.NETWORK) }
        // One private address among them is enough: nobody knows which one is taken.
        if (at.isEmpty()) throw Refused(Why.NETWORK)
        if (!at.all(PublicAddress::ok)) throw Refused(Why.HOME)
    }

    fun picture(url: URI, until: Long, stop: Stop): ByteArray = get(url, true, PICTURE_BYTES, until, stop).also {
        if (!PictureKind.known(it)) throw Refused(Why.KIND)
    }

    /** The beginning of a page, as far as its head goes. */
    fun page(url: URI, until: Long, stop: Stop): String = String(get(url, false, PAGE_BYTES, until, stop), Charsets.UTF_8)

    private fun get(first: URI, picture: Boolean, most: Int, until: Long, stop: Stop): ByteArray {
        var url = first
        for (turn in 0..REDIRECTS) {
            fun left() = (until - clock()).also { if (stop.stopped) throw Refused(Why.STOPPED); if (it <= 0) throw Refused(Why.TIME) }
            left()
            check(url)
            val reply = try { dial.open(url, picture, left().toInt(), stop::hold) } catch (problem: Refused) { throw problem } catch (problem: IOException) {
                left()
                throw Refused(if (problem is java.net.SocketTimeoutException) Why.TIME else Why.NETWORK)
            }
            try {
                if (reply.status in MOVED) {
                    url = runCatching { url.resolve(checkNotNull(reply.location).trim()) }.getOrNull() ?: throw Refused(Why.ADDRESS)
                    continue
                }
                if (reply.status != 200) throw Refused(Why.STATUS)
                // A page only needs its head, so a long one is cut. Half a picture is none.
                if (picture && reply.length > most) throw Refused(Why.BYTES)
                val out = ByteArrayOutputStream()
                val part = ByteArray(16_384)
                var looked = !picture
                while (true) {
                    left()
                    val n = try { reply.body.read(part, 0, if (picture) part.size else minOf(part.size, most - out.size())) } catch (_: IOException) {
                        left()
                        throw Refused(Why.NETWORK)
                    }
                    if (n < 0) break
                    out.write(part, 0, n)
                    if (picture && out.size() > most) throw Refused(Why.BYTES)
                    // What cannot be a picture is not loaded to its end.
                    if (!looked && out.size() >= PictureKind.ENOUGH) { looked = true; if (!PictureKind.known(out.toByteArray())) throw Refused(Why.KIND) }
                    if (!picture && (out.size() >= most || "</head" in String(out.toByteArray(), Charsets.ISO_8859_1))) break
                }
                return out.toByteArray()
            } finally { runCatching(reply.close) }
        }
        throw Refused(Why.REDIRECTS)
    }

    companion object {
        const val REDIRECTS = 3
        const val PICTURE_BYTES = 8_000_000
        const val PAGE_BYTES = 400_000
        private val MOVED = setOf(301, 302, 303, 307, 308)
        /** Says nothing about the phone, its owner or this app. */
        const val CLIENT = "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Mobile Safari/537.36"

        /** Android's own connection: no cookies, no account, no cache, no proxy, no redirect that nobody checked. */
        val android = Dial { url, picture, limitMs, began ->
            val connection = url.toURL().openConnection(Proxy.NO_PROXY) as HttpsURLConnection
            began { connection.disconnect() }
            connection.sslSocketFactory = PublicSockets(connection.sslSocketFactory)
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.connectTimeout = minOf(limitMs, 1_500)
            connection.readTimeout = limitMs
            connection.setRequestProperty("User-Agent", CLIENT)
            connection.setRequestProperty("Accept", if (picture) "image/webp,image/jpeg,image/png,image/*;q=0.8" else "text/html")
            val status = connection.responseCode
            Reply(status, connection.getHeaderField("Location"), connection.contentLengthLong,
                if (status == 200) connection.inputStream else InputStream.nullInputStream()) { connection.disconnect() }
        }
    }

    /** The name was checked before. This checks where the connection really went, before anything is sent on it. */
    private class PublicSockets(real: javax.net.ssl.SSLSocketFactory) : OwnSockets(real) {
        override fun createSocket(s: Socket, host: String, port: Int, autoClose: Boolean): Socket {
            if (s.inetAddress?.let(PublicAddress::ok) != true) { s.close(); throw Refused(Why.HOME) }
            return super.createSocket(s, host, port, autoClose)
        }
    }
}

/** What a file is by its first bytes, whatever its name or the server says. */
internal object PictureKind {
    const val ENOUGH = 12
    fun known(b: ByteArray): Boolean {
        fun at(from: Int, text: String) = b.size >= from + text.length && text.indices.all { b[from + it].toInt() and 0xff == text[it].code }
        return at(0, "\u00ff\u00d8\u00ff") || at(0, "\u0089PNG\r\n\u001a\n") || at(0, "GIF8") || at(0, "RIFF") && at(8, "WEBP") || at(4, "ftypavif")
    }
}

/** The picture that a page names as its own. */
internal object PagePicture {
    private val tag = Regex("<(meta|link)\\b([^>]{1,3000})>", RegexOption.IGNORE_CASE)
    private val field = Regex("([a-zA-Z:-]{1,40})\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s\"'>]+))")
    private val names = listOf("og:image:secure_url", "og:image", "og:image:url", "twitter:image", "twitter:image:src", "image_src")

    fun of(html: String, page: URI): URI? {
        val found = HashMap<String, String>()
        for (m in tag.findAll(html)) {
            val fields = field.findAll(m.groupValues[2]).associate { it.groupValues[1].lowercase() to it.groupValues.drop(2).joinToString("") }
            val name = (fields["property"] ?: fields["name"] ?: fields["rel"])?.lowercase() ?: continue
            val value = (fields["content"] ?: fields["href"])?.let(::plain)?.trim()?.takeIf { it.isNotEmpty() } ?: continue
            if (name in names) found.putIfAbsent(name, value)
        }
        return names.firstNotNullOfOrNull { name -> found[name]?.let { address(it, page) } }
    }

    private fun plain(text: String) = text.replace("&#x2F;", "/", true).replace("&#47;", "/").replace("&#38;", "&").replace("&quot;", "\"").replace("&amp;", "&")

    /** Https only, complete, and with the characters that addresses on real pages wrongly have. */
    fun address(text: String, page: URI? = null): URI? = runCatching {
        val clean = text.trim().replace(" ", "%20").replace("|", "%7C")
        (page?.resolve(clean) ?: URI(clean)).let { if (it.scheme.equals("http", true) && it.port == -1) URI("https" + it.toString().substring(4)) else it }
    }.getOrNull()?.takeIf { it.scheme.equals("https", true) && it.host != null && it.userInfo == null }
}

/** What a search for pictures brought, loaded in a small size and numbered from 1. The large ones come while the planner looks at it. */
internal class Album(private val pictures: List<Entry>, val sheet: ByteArray, private val clock: () -> Long, private val log: (String) -> Unit) {
    class Entry(val found: FoundPicture, val small: LoadedPicture, val large: Future<LoadedPicture?>?, val stop: WebFetch.Stop)
    val size get() = pictures.size

    /** For the planner. Captions are other people's text. */
    val told get() = pictures.withIndex().joinToString(" | ") { (i, p) ->
        "${i + 1}: " + listOf(p.found.caption.takeIf { it.isNotEmpty() }?.let { "“$it”" }, p.found.site).filterNotNull().joinToString(" ") }

    /** The pictures with these [numbers], in their order, large where that was quick enough. */
    fun take(numbers: List<Int>, active: () -> Boolean): List<ShownPicture> {
        val began = clock()
        val chosen = numbers.distinct().mapNotNull { pictures.getOrNull(it - 1) }.take(Act.FindPictures.MOST)
        pictures.filter { it !in chosen }.forEach { it.stop.stop() }
        var large = 0
        val shown = chosen.map { p ->
            var best: LoadedPicture? = null
            val coming = p.large
            while (coming != null && active()) {
                val left = began + WAIT_MS - clock()
                try { best = coming.get(left.coerceIn(0, 50), TimeUnit.MILLISECONDS); break } catch (_: java.util.concurrent.TimeoutException) { if (left <= 0) break } catch (_: Exception) { break }
            }
            // Some originals are smaller than their preview.
            val taken = best?.takeIf { it.width >= p.small.width }?.also { large++ } ?: p.small
            ShownPicture(taken.bytes, taken.width, taken.height, p.found.page, p.found.caption)
        }
        close()
        log("Pictures shown=${shown.size} large=$large bytes=${shown.sumOf { it.bytes.size }} waited_ms=${clock() - began}")
        return shown
    }

    fun close() = pictures.forEach { it.stop.stop() }

    private companion object { const val WAIT_MS = 1_500L }
}

/**
 * Loads what a search for pictures named: small ones first, for the planner to look at, several at the same time. If the search
 * brought none that loads, the pages it found are asked for the picture they name themselves.
 */
internal class WebPictures(
    private val fetch: WebFetch,
    /** Decodes and writes anew, at most so many pixels at the longer edge. Null: no picture, or one with too many pixels. */
    private val decode: (ByteArray, Int) -> LoadedPicture?,
    private val sheet: (List<LoadedPicture>) -> ByteArray,
    private val clock: () -> Long, private val log: (String) -> Unit
) {
    private val reasons = java.util.concurrent.ConcurrentHashMap<WebFetch.Why, Int>()

    fun album(found: List<FoundPicture>, pages: List<URI>, permit: AccessWindow): Album? {
        val began = clock()
        reasons.clear()
        val stops = java.util.concurrent.CopyOnWriteArrayList<WebFetch.Stop>()
        if (!permit.active()) return null
        permit.bind { stops.forEach { it.stop() } }
        try {
            fun <T : Any, R : Any> each(all: List<T>, ms: Long, work: (T, Long, WebFetch.Stop) -> R): List<Pair<T, R>> {
                val until = clock() + ms
                val jobs = all.map { one ->
                    val stop = WebFetch.Stop().also { stops += it }
                    Triple(one, stop, pool.submit(Callable { counted { work(one, until, stop) } }))
                }
                return jobs.mapNotNull { (one, stop, job) ->
                    val result = try { job.get((until - clock()).coerceAtLeast(1), TimeUnit.MILLISECONDS) } catch (_: Exception) { null }
                    if (result == null) stop.stop()
                    result?.let { one to it }
                }
            }
            fun small(all: List<FoundPicture>) = each(all.take(CANDIDATES), SMALL_MS) { p, until, stop ->
                // Without a preview, or when that is gone, the picture itself is made small.
                p.small?.let { url -> runCatching { load(url, LARGE, until, stop) }.getOrNull()?.let { url to it } }
                    ?: p.image?.let { it to load(it, LARGE, until, stop) } ?: throw WebFetch.Refused(WebFetch.Why.NETWORK)
            }
            var loaded = small(found)
            var asked = 0
            if (loaded.isEmpty() && permit.active()) {
                val named = each(pages.distinct().take(PAGES).also { asked = it.size }, PAGE_MS) { page, until, stop ->
                    PagePicture.of(fetch.page(page, until, stop), page) ?: throw WebFetch.Refused(WebFetch.Why.KIND)
                }
                loaded = small(named.distinctBy { it.second }.map { (page, image) -> FoundPicture(image, null, page, "") })
            }
            if (!permit.active()) return null
            val entries = loaded.map { (p, got) ->
                val (from, picture) = got
                val stop = WebFetch.Stop()
                val large = p.image?.takeIf { it != from }?.let { url ->
                    val until = clock() + LARGE_MS
                    pool.submit(Callable { counted { load(url, LARGE, until, stop) } })
                }
                Album.Entry(p, picture, large, stop)
            }
            return if (entries.isEmpty()) null else Album(entries, sheet(entries.map { it.small }), clock, log)
        } finally {
            permit.unbind()
            log("Pictures found=${found.size} pages=${pages.size} ms=${clock() - began} missed=" +
                reasons.entries.sortedBy { it.key }.joinToString(",") { "${it.key.name.lowercase()}:${it.value}" }.ifEmpty { "none" })
        }
    }

    private fun load(url: URI, edge: Int, until: Long, stop: WebFetch.Stop): LoadedPicture {
        val bytes = fetch.picture(url, until, stop)
        return runCatching { decode(bytes, edge) }.getOrNull() ?: throw WebFetch.Refused(WebFetch.Why.SIZE)
    }

    private fun <T> counted(work: () -> T): T? = try { work() } catch (problem: Exception) {
        reasons.merge((problem as? WebFetch.Refused)?.why ?: WebFetch.Why.NETWORK, 1, Int::plus)
        null
    }

    companion object {
        /** So many are looked at, whatever the search says. */
        const val CANDIDATES = 6
        const val PAGES = 4
        const val LARGE = AgentBudget.IMAGE_EDGE
        private const val SMALL_MS = 3_500L
        private const val PAGE_MS = 3_000L
        private const val LARGE_MS = 6_000L
        private val pool = Executors.newCachedThreadPool { Thread(it, "airhand-pictures").apply { isDaemon = true } }
    }
}
