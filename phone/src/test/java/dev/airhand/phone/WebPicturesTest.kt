package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.URI
import java.util.concurrent.CopyOnWriteArrayList

/** What the phone loads from the open web, and everything it refuses to. */
class WebPicturesTest {
    private val jpeg = byteArrayOf(-1, -40, -1, -32) + ByteArray(60) { it.toByte() }
    private val hosts = hashMapOf("shop.example" to "93.184.215.14", "cdn.example" to "2606:2800:21f:cb07:6820:80da:af6b:8b2c")
    private class Site(val status: Int = 200, val body: () -> InputStream = { InputStream.nullInputStream() }, val to: String? = null, val length: Long = -1)
    private val sites = HashMap<String, Site>()
    private val asked = CopyOnWriteArrayList<String>()
    private val closed = CopyOnWriteArrayList<String>()
    @Volatile private var now = 0L
    private val logged = CopyOnWriteArrayList<String>()

    private fun at(name: String): List<InetAddress> = (hosts[name] ?: if (name[0].isDigit() || ':' in name) name else throw java.net.UnknownHostException())
        .split(' ').map(InetAddress::getByName)
    private val fetch = WebFetch(::at, { url, _, _, _ ->
        asked += url.toString()
        val site = sites[url.toString()] ?: Site(404)
        WebFetch.Reply(site.status, site.to, site.length, site.body()) { closed += url.toString() }
    }) { now }
    private fun of(bytes: ByteArray) = Site(body = { ByteArrayInputStream(bytes) })
    private fun why(url: String, stop: WebFetch.Stop = WebFetch.Stop()) = try { fetch.picture(URI(url), now + 1_000, stop); null } catch (problem: WebFetch.Refused) { problem.why }

    // ---- Where it may go

    @Test fun onlyAddressesOnTheInternetCount() {
        fun four(vararg part: Int) = InetAddress.getByAddress(ByteArray(4) { part.getOrElse(it) { 7 }.toByte() })
        // The beginning of each range that is not on the internet, and its neighbours that are.
        for (home in listOf(four(0), four(10), four(127), four(169, 254), four(172, 16), four(172, 31), four(192, 168), four(100, 64), four(100, 127), four(192, 0, 0), four(192, 0, 2), four(192, 88, 99),
            four(198, 18), four(198, 19), four(198, 51, 100), four(203, 0, 113), four(224), four(239), four(240), four(255, 255, 255, 255))) {
            assertFalse("$home", PublicAddress.ok(home))
            // The same address in the forms of IPv6: written for a network without IPv4, and 6to4.
            assertFalse("$home", PublicAddress.ok(InetAddress.getByAddress(byteArrayOf(0, 0x64, -1, 0x9b.toByte()) + ByteArray(8) + home.address)))
            assertFalse("$home", PublicAddress.ok(InetAddress.getByAddress(byteArrayOf(0x20, 0x02) + home.address + ByteArray(10))))
        }
        for (open in listOf(four(9), four(11), four(172, 15), four(172, 32), four(100, 63), four(100, 128), four(192, 167), four(192, 169), four(198, 17), four(198, 20), four(223))) assertTrue("$open", PublicAddress.ok(open))
        for (home in listOf("::1", "::", "fe80::1", "fc00::1", "fd00::1", "ff02::fb", "::ffff:127.0.0.1", "::ffff:10.0.2.2", "2001:db8::1", "2001:0:1::1")) assertFalse(home, PublicAddress.ok(InetAddress.getByName(home)))
        for (open in listOf("93.184.215.14", "8.8.8.8", "2606:4700::1111", "64:ff9b::808:808"))
            assertTrue(open, PublicAddress.ok(InetAddress.getByName(open)))
    }

    @Test fun aPictureComesFromTheOpenWebOnlyAndOnlyOverHttps() {
        sites["https://shop.example/a.jpg"] = of(jpeg)
        assertArrayEquals(jpeg, fetch.picture(URI("https://shop.example/a.jpg"), 1_000, WebFetch.Stop()))
        asked.clear()
        for (bad in listOf("http://shop.example/a.jpg", "file:///sdcard/a.jpg", "content://media/1", "https://owner:key@shop.example/a.jpg", "https://shop.example:8443/a.jpg", "https:///a.jpg"))
            assertEquals(bad, WebFetch.Why.ADDRESS, why(bad))
        hosts["router.example"] = "10.0.2.2"
        hosts["both.example"] = "93.184.215.14 10.0.2.7"
        for (home in listOf("https://router.example/a.jpg", "https://both.example/a.jpg", "https://127.0.0.1/a.jpg", "https://[::1]/a.jpg", "https://10.0.2.2/a.jpg", "https://[fd00::5]/a.jpg"))
            assertEquals(home, WebFetch.Why.HOME, why(home))
        assertEquals(WebFetch.Why.NETWORK, why("https://nowhere.example/a.jpg"))
        assertTrue("nothing was asked", asked.isEmpty())
    }

    @Test fun everyRedirectIsCheckedAsTheFirstAddressWas() {
        sites["https://shop.example/a"] = Site(302, to = "/b")
        sites["https://shop.example/b"] = Site(301, to = "https://cdn.example/c.jpg")
        sites["https://cdn.example/c.jpg"] = of(jpeg)
        assertNull(why("https://shop.example/a"))
        assertEquals("all are closed", asked.toList(), closed.toList())
        hosts["inside.example"] = "10.0.2.3"
        for ((to, reason) in listOf("https://inside.example/x.jpg" to WebFetch.Why.HOME, "https://10.0.2.2/x.jpg" to WebFetch.Why.HOME, "http://cdn.example/c.jpg" to WebFetch.Why.ADDRESS,
            "file:///data/x" to WebFetch.Why.ADDRESS, "::bad::" to WebFetch.Why.ADDRESS, null to WebFetch.Why.ADDRESS)) {
            sites["https://shop.example/go"] = Site(302, to = to)
            asked.clear()
            assertEquals(to, reason, why("https://shop.example/go"))
            assertEquals(listOf("https://shop.example/go"), asked)
        }
        sites["https://shop.example/round"] = Site(307, to = "https://shop.example/round")
        asked.clear()
        assertEquals(WebFetch.Why.REDIRECTS, why("https://shop.example/round"))
        assertEquals(WebFetch.REDIRECTS + 1, asked.size)
    }

    /** The name is asked again for every step, so one that changes its mind is caught. */
    @Test fun aNameThatTurnsHomewardsAfterARedirectIsRefused() {
        var first = true
        val turning = WebFetch({ name -> listOf(InetAddress.getByName(if (first) "93.184.215.14" else "127.0.0.1")).also { first = false; assertEquals("shop.example", name) } },
            { url, _, _, _ -> asked += url.toString(); WebFetch.Reply(302, "/again", 0, InputStream.nullInputStream()) {} }) { 0 }
        assertEquals(WebFetch.Why.HOME, assertThrows(WebFetch.Refused::class.java) { turning.picture(URI("https://shop.example/a"), 1_000, WebFetch.Stop()) }.why)
        assertEquals(1, asked.size)
    }

    // ---- What it takes

    @Test fun onlyRealPicturesCount() {
        for (kind in listOf(jpeg, "\u0089PNG\r\n\u001a\n12345678".toByteArray(Charsets.ISO_8859_1), "GIF89a1234567".toByteArray(), "RIFF1234WEBPVP8 ".toByteArray(), "1234ftypavif12".toByteArray())) assertTrue(PictureKind.known(kind))
        for (other in listOf("<!doctype html><html>", "<svg xmlns='x'></svg>", "%PDF-1.7 and more", "RIFF1234WAVEfmt ", "1234ftypmp42....", "", "GIF"))
            assertFalse(other, PictureKind.known(other.toByteArray()))
        // Named and declared as a picture, but a page. It is not read to its end.
        var read = 0
        sites["https://shop.example/a.jpg"] = Site(body = { object : InputStream() {
            override fun read() = '<'.code.also { read++ }
            override fun read(b: ByteArray, off: Int, len: Int): Int { b.fill('<'.code.toByte(), off, off + len); read += len; return len }
        } })
        assertEquals(WebFetch.Why.KIND, why("https://shop.example/a.jpg"))
        assertTrue(read < 100_000)
        sites["https://shop.example/a.jpg"] = of(ByteArray(0))
        assertEquals(WebFetch.Why.KIND, why("https://shop.example/a.jpg"))
        for (status in listOf(204, 206, 401, 403, 404, 500)) { sites["https://shop.example/a.jpg"] = Site(status, { ByteArrayInputStream(jpeg) }); assertEquals(WebFetch.Why.STATUS, why("https://shop.example/a.jpg")) }
    }

    @Test fun anEndlessOrHugeAnswerEnds() {
        sites["https://shop.example/a.jpg"] = Site(length = WebFetch.PICTURE_BYTES + 1L, body = { throw AssertionError("not opened") }).let { Site(200, { InputStream.nullInputStream() }, null, it.length) }
        assertEquals(WebFetch.Why.BYTES, why("https://shop.example/a.jpg"))
        var given = 0L
        fun endless(step: Long) = Site(body = { java.io.SequenceInputStream(ByteArrayInputStream(jpeg), object : InputStream() {
            override fun read() = 0
            override fun read(b: ByteArray, off: Int, len: Int): Int { now += step; given += len; return len }
        }) })
        sites["https://shop.example/a.jpg"] = endless(0)
        assertEquals("no length was named", WebFetch.Why.BYTES, why("https://shop.example/a.jpg"))
        assertTrue(given < WebFetch.PICTURE_BYTES + 100_000)
        sites["https://shop.example/a.jpg"] = endless(100)
        assertEquals("a slow drip", WebFetch.Why.TIME, why("https://shop.example/a.jpg"))
    }

    @Test fun aStopEndsTheLoadingAtOnce() {
        val stop = WebFetch.Stop()
        var ended = false
        stop.hold { ended = true }
        sites["https://shop.example/a.jpg"] = Site(body = { stop.stop(); object : InputStream() { override fun read(): Int = throw IOException("closed") } })
        assertEquals(WebFetch.Why.STOPPED, why("https://shop.example/a.jpg", stop))
        assertTrue(ended)
        var late = false
        stop.hold { late = true }
        assertTrue("what begins after the stop ends too", late)
    }

    // ---- The page's own picture

    private val page = URI("https://shop.example/lamps/pebble")
    @Test fun thePictureOfAPageIsTheOneItNames() {
        fun named(html: String) = PagePicture.of(html, page)?.toString()
        assertEquals("https://cdn.example/p.jpg?w=1&h=2", named("""<head><meta property="og:image" content="https://cdn.example/p.jpg?w=1&amp;h=2"/></head>"""))
        assertEquals("https://shop.example/p.jpg", named("<META content='/p.jpg' data-x name='twitter:image'>"))
        assertEquals("https://cdn.example/p.jpg", named("<link rel=image_src href=//cdn.example/p.jpg>"))
        assertEquals("the page's own order of worth", "https://a.example/1.jpg",
            named("""<meta name="twitter:image" content="https://b.example/2.jpg"><meta property="og:image" content="https://a.example/1.jpg"><meta property="og:image" content="https://c.example/3.jpg">"""))
        assertEquals("https://cdn.example/a%20b.jpg", named("""<meta property="og:image" content="http://cdn.example/a b.jpg">"""))
        for (none in listOf("", "<meta", "<meta property=og:image>", """<meta property="og:image" content="">""", """<meta property="og:image" content="javascript:alert(1)">""",
            """<meta property="og:image" content="file:///x.jpg">""", """<meta property="og:image" content="data:image/png;base64,AAAA">""", """<meta property="og:title" content="https://a.example/1.jpg">"""))
            assertNull(none, named(none))
        // A page made to keep the phone busy.
        val began = System.nanoTime()
        named("<meta ".repeat(60_000) + "<meta " + "a=".repeat(100_000) + ">")
        assertTrue((System.nanoTime() - began) / 1_000_000 < 3_000)
    }

    @Test fun ofAPageOnlyTheHeadIsRead() {
        sites["https://shop.example/lamps/pebble"] = of(("<head><title>x</title></head>" + "y".repeat(2_000_000)).toByteArray())
        assertTrue(fetch.page(page, 1_000, WebFetch.Stop()).length < 40_000)
        sites["https://shop.example/lamps/pebble"] = of("y".repeat(2_000_000).toByteArray())
        assertEquals(WebFetch.PAGE_BYTES, fetch.page(page, 1_000, WebFetch.Stop()).length)
    }

    // ---- All of a find

    private val permit = AccessWindow.agent({ 0L }) { true }
    private var spoiled = emptySet<Int>()
    private val clock = { System.nanoTime() / 1_000_000 }
    private fun loader() = WebPictures(WebFetch(::at, { url, _, _, _ ->
        asked += url.toString()
        val site = sites[url.toString()] ?: Site(404)
        WebFetch.Reply(site.status, site.to, site.length, site.body()) {}
    }, clock), { bytes, _ -> if (bytes.size in spoiled) throw IllegalStateException("bad file") else LoadedPicture(bytes, bytes.size, 100) }, { all -> ByteArray(all.size) }, clock) { logged += it }
    private fun sized(n: Int) = jpeg + ByteArray(n)
    private fun found(name: String, small: Boolean = true) = FoundPicture(URI("https://shop.example/$name-large.jpg"), if (small) URI("https://cdn.example/$name-small.jpg") else null, page, "The $name lamp")

    @Test fun smallOnesComeFirstAndTheLargeOneIsShownWhenItIsThere() {
        for (name in listOf("one", "two", "three")) { sites["https://cdn.example/$name-small.jpg"] = of(sized(10)); sites["https://shop.example/$name-large.jpg"] = of(sized(500)) }
        // One original is a page, another is smaller than its preview.
        sites["https://shop.example/two-large.jpg"] = of("<html>sorry</html>".toByteArray())
        sites["https://shop.example/three-large.jpg"] = of(jpeg)
        val album = loader().album(listOf(found("one"), found("two"), found("three"), found("gone")), emptyList(), permit)!!
        assertEquals("one that does not load has no number", 3, album.size)
        assertEquals("1: “The one lamp” shop.example | 2: “The two lamp” shop.example | 3: “The three lamp” shop.example", album.told)
        val shown = album.take(listOf(2, 1, 1, 3, 9, 0, -1)) { true }
        assertEquals(listOf("The two lamp", "The one lamp", "The three lamp"), shown.map { it.caption })
        assertEquals(listOf(sized(10).size, sized(500).size, sized(10).size), shown.map { it.bytes.size })
        assertTrue(logged.last().startsWith("Pictures shown=3 large=1 "))
        assertTrue("no address and no word in the log", logged.none { "example" in it || "lamp" in it })
    }

    @Test fun withoutAPreviewThePictureItselfIsUsedOnce() {
        sites["https://shop.example/one-large.jpg"] = of(sized(500))
        val album = loader().album(listOf(found("one", small = false), found("two")), emptyList(), permit)!!
        assertEquals(1, album.size)
        assertEquals(1, album.take(listOf(1)) { true }.size)
        assertEquals("loaded once", 1, asked.count { "one-large" in it })
    }

    @Test fun withoutPicturesThePagesAreAskedForTheirs() {
        val pages = (1..6).map { URI("https://shop.example/page$it") }
        sites["https://shop.example/page1"] = of("""<head><meta property="og:image" content="/shared.jpg"></head>""".toByteArray())
        sites["https://shop.example/page2"] = of("""<head><meta property="og:image" content="https://shop.example/shared.jpg"></head>""".toByteArray())
        sites["https://shop.example/page3"] = of("""<head><meta property="og:image" content="https://10.0.2.2/admin.jpg"></head>""".toByteArray())
        sites["https://shop.example/shared.jpg"] = of(sized(500))
        val album = loader().album(emptyList(), pages, permit)!!
        assertEquals("the same picture once, and nothing from home", 1, album.size)
        assertEquals("1: shop.example", album.told)
        assertEquals("a few pages only", WebPictures.PAGES, asked.count { "/page" in it })
        assertTrue(asked.none { "10.0.2" in it })
        assertTrue("home:1" in logged.last())
    }

    @Test fun nothingThatLoadsIsNoAlbumAndABrokenFileIsNone() {
        assertNull(loader().album(listOf(found("one")), emptyList(), permit))
        spoiled = setOf(jpeg.size)
        sites["https://cdn.example/one-small.jpg"] = of(jpeg)
        assertNull(loader().album(listOf(found("one")), listOf(page), permit))
        val over = AccessWindow.agent({ 0L }) { true }.apply { close() }
        asked.clear()
        assertNull(loader().album(listOf(found("one")), listOf(page), over))
        assertTrue(asked.isEmpty())
    }

    @Test fun aSlowOriginalIsNotWaitedForAndAStopEndsIt() {
        sites["https://cdn.example/one-small.jpg"] = of(sized(10))
        sites["https://shop.example/one-large.jpg"] = Site(body = { Thread.sleep(8_000); ByteArrayInputStream(sized(500)) })
        val began = clock()
        val album = loader().album(listOf(found("one")), emptyList(), permit)!!
        assertEquals(sized(10).size, album.take(listOf(1)) { true }.single().bytes.size)
        assertTrue(clock() - began < 3_000)
        val again = loader().album(listOf(found("one")), emptyList(), permit)!!
        val later = clock()
        again.take(listOf(1)) { false }
        assertTrue("whoever stopped does not wait", clock() - later < 500)
    }
}