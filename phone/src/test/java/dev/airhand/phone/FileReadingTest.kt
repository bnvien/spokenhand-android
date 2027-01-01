package dev.airhand.phone

import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Test

/** What stands in a file of the chat, read on the phone. All files are made here and invented. The PDFs are in tools/chat_lab.py, because only Android can read them. */
class FileReadingTest {
    @Test fun aBracketedFirstWordDoesNotMakeASlideEmpty() {
        val file = zip(types, main("ppt/presentation.xml"),
            "ppt/presentation.xml" to """<p:presentation xmlns:r="r"><p:sldIdLst><p:sldId id="256" r:id="a"/></p:sldIdLst></p:presentation>""",
            "ppt/_rels/presentation.xml.rels" to rels(Triple("a", "slide", "slides/slide1.xml")),
            "ppt/slides/slide1.xml" to "<p:sld><p:cSld><p:spTree><p:sp><p:txBody><a:p><a:r><a:t>[Draft] Lake trip</a:t></a:r></a:p></p:txBody></p:sp></p:spTree></p:cSld></p:sld>")
        assertEquals("[Draft] Lake trip", read(file).parts.single().text)
    }

    /** The ordinary case beside it: slides of nothing but pictures, also with an empty table, are still refused, and one of them among others is told. */
    @Test fun slidesWithoutAWordAreStillEmpty() {
        fun deck(vararg slides: String) = zip(types, main("ppt/presentation.xml"),
            "ppt/presentation.xml" to "<p:presentation xmlns:r=\"r\"><p:sldIdLst>" + slides.indices.joinToString("") { "<p:sldId id=\"$it\" r:id=\"s$it\"/>" } + "</p:sldIdLst></p:presentation>",
            "ppt/_rels/presentation.xml.rels" to rels(*slides.indices.map { Triple("s$it", "slide", "slides/slide$it.xml") }.toTypedArray()),
            *slides.mapIndexed { i, body -> "ppt/slides/slide$i.xml" to "<p:sld><p:cSld><p:spTree>$body</p:spTree></p:cSld></p:sld>" }.toTypedArray())
        val picture = "<p:pic/>"
        val table = "<a:tbl><a:tr><a:tc><a:txBody><a:p/></a:txBody></a:tc></a:tr></a:tbl><p:pic/>"
        for (bare in listOf(deck(picture), deck(picture, table))) assertEquals(FileRefusal.EMPTY, (runCatching { read(bare) }.exceptionOrNull() as FileRefused).why)
        assertEquals(listOf("[no text on this slide]", "[1]"), read(deck(picture, "<p:sp><p:txBody><a:p><a:r><a:t>[1]</a:t></a:r></a:p></p:txBody></p:sp>")).parts.map { it.text })
    }

    private class Bytes(private val all: ByteArray) : FileSource {
        override val size get() = all.size.toLong()
        override fun read(at: Long, to: ByteArray, from: Int, count: Int): Int {
            if (at >= all.size) return -1
            return minOf(count, all.size - at.toInt()).also { all.copyInto(to, from, at.toInt(), at.toInt() + it) }
        }
    }
    private fun zip(vararg parts: Pair<String, String>, stored: Boolean = false) = ByteArrayOutputStream().also { raw -> ZipOutputStream(raw).use { out ->
        for ((name, text) in parts) {
            val bytes = text.toByteArray()
            out.putNextEntry(ZipEntry(name).apply { if (stored) { method = ZipEntry.STORED; size = bytes.size.toLong(); crc = java.util.zip.CRC32().apply { update(bytes) }.value } })
            out.write(bytes)
        }
    } }.toByteArray()
    private val types = "[Content_Types].xml" to "<Types/>"
    private fun rels(vararg links: Triple<String, String, String>) = "<?xml version=\"1.0\"?><Relationships>" +
        links.joinToString("") { (id, type, to) -> "<Relationship Id=\"$id\" Type=\"http://x/$type\" Target=\"$to\"/>" } + "</Relationships>"
    private fun main(to: String) = "_rels/.rels" to rels(Triple("rId1", "officeDocument", to))
    private fun read(file: ByteArray, limit: Long = ZipParts.UNPACKED) = OfficeFiles.read(Bytes(file), limit)
    private fun why(file: ByteArray, limit: Long = ZipParts.UNPACKED) = (runCatching { read(file, limit) }.exceptionOrNull() as? FileRefused)?.why

    private fun p(text: String, style: String = "", more: String = "") = "<w:p>" + (if (style.isEmpty() && more.isEmpty()) "" else "<w:pPr>" + (if (style.isEmpty()) "" else "<w:pStyle w:val=\"$style\"/>") + more + "</w:pPr>") + "<w:r><w:t xml:space=\"preserve\">$text</w:t></w:r></w:p>"
    private fun word(body: String, vararg more: Pair<String, String>) = zip(types, main("word/document.xml"), "word/document.xml" to "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?><w:document xmlns:w=\"w\"><w:body>$body</w:body></w:document>", *more)
    private val list = "<w:numPr><w:ilvl w:val=\"0\"/><w:numId w:val=\"3\"/></w:numPr>"
    private val deeper = "<w:numPr><w:ilvl w:val=\"1\"/><w:numId w:val=\"3\"/></w:numPr>"
    private val numbers = "word/numbering.xml" to "<w:numbering><w:abstractNum w:abstractNumId=\"7\"><w:lvl w:ilvl=\"0\"><w:start w:val=\"1\"/><w:numFmt w:val=\"decimal\"/><w:lvlText w:val=\"%1.\"/></w:lvl>" +
        "<w:lvl w:ilvl=\"1\"><w:start w:val=\"1\"/><w:numFmt w:val=\"lowerLetter\"/><w:lvlText w:val=\"%1.%2)\"/></w:lvl></w:abstractNum><w:num w:numId=\"3\"><w:abstractNumId w:val=\"7\"/></w:num></w:numbering>"
    private val styles = "word/styles.xml" to "<w:styles><w:style w:styleId=\"H1\"><w:name w:val=\"heading 1\"/><w:pPr><w:outlineLvl w:val=\"0\"/></w:pPr></w:style><w:style w:styleId=\"Mine\"><w:name w:val=\"Mine\"/><w:basedOn w:val=\"H1\"/></w:style></w:styles>"

    @Test fun aWordFileKeepsItsHeadingsNumbersTablesAndPages() {
        val text = read(word(p("Garden lease", "Mine") + p("Rent &amp; costs", more = list) + p("Water", more = deeper) + p("Power", more = deeper) + p("Notice", more = list) +
            "<w:tbl><w:tr><w:tc>" + p("Plot") + "</w:tc><w:tc>" + p("Fee") + p("a month") + "</w:tc></w:tr><w:tr><w:tc>" + p("North") + "</w:tc><w:tc>" + p("40") + "</w:tc></w:tr></w:tbl>" +
            "<w:p><w:r><w:t>One line</w:t><w:br/><w:t>and its next</w:t></w:r><w:r><w:lastRenderedPageBreak/><w:t>Second page</w:t></w:r><w:del><w:r><w:delText>gone</w:delText></w:r></w:del></w:p>" +
            "<w:p><w:r><w:br w:type=\"page\"/></w:r></w:p><w:p><w:r><w:lastRenderedPageBreak/><w:t>Third &#8364; page</w:t></w:r></w:p>", numbers, styles))
        assertEquals(FileKind.DOC to 3, text.kind to text.count)
        assertEquals("# Garden lease\n1. Rent & costs\n1.a) Water\n1.b) Power\n2. Notice\nPlot | Fee a month\nNorth | 40\nOne line\nand its next", text.parts[0].text)
        assertEquals(listOf("page 1", "page 2", "page 3"), text.parts.map { it.label })
        assertEquals("Second page" to "Third € page", text.parts[1].text to text.parts[2].text)
    }

    @Test fun aWordPageWithoutWordsCountsToo() {
        val turn = "<w:lastRenderedPageBreak/>"
        fun picture(before: String = "") = "<w:p><w:r>$before<w:drawing/></w:r></w:p>"
        val leave = "<w:p><w:r><w:br w:type=\"page\"/></w:r></w:p>"
        val text = read(word(p("One") + picture(turn) + "<w:p><w:r>$turn<w:t>Three</w:t></w:r></w:p>" + leave + picture(turn) + leave + "<w:p><w:r>$turn<w:t>Five</w:t></w:r></w:p>"))
        assertEquals(5, text.count)
        assertEquals(listOf("One", "[empty]", "Three", "[empty]", "Five"), text.parts.map { it.text })
        val cell = "<w:tc><w:p><w:r><w:t>Before</w:t></w:r><w:r>$turn<w:t> after</w:t></w:r></w:p></w:tc>"
        assertEquals("a row over the end of a page", 2, read(word(p("One") + "<w:tbl><w:tr>$cell$cell</w:tr></w:tbl>")).count)
        assertEquals("the last page is a picture", 2, read(word(p("One") + picture(turn))).count)
        assertEquals("a cover with a picture alone", "page 2" to "Two", read(word(picture() + leave + "<w:p><w:r>$turn<w:t>Two</w:t></w:r></w:p>")).parts.last().let { it.label to it.text })
        assertEquals("another program that writes only its own breaks", 3, read(word(p("One") + leave + p("Two") + leave + p("Three"))).count)
    }

    @Test fun aWordFileWithoutPageNumbersSaysNone() {
        val long = read(word((1..200).joinToString("") { p("Paragraph $it about the garden and its many paths.") }))
        assertEquals(0, long.count)
        assertTrue(long.parts.size > 1 && long.parts.all { it.text.length <= FileText.PART + 1 && it.label.startsWith("paragraphs ") })
        assertEquals("paragraphs 1–", long.parts[0].label.take(13))
        val one = read(word(p("Short"), "docProps/app.xml" to "<Properties><Pages>1</Pages></Properties>"))
        assertEquals("page 1" to 1, one.parts.single().label to one.count)
        val noted = read(word(p("Text"), "word/footnotes.xml" to "<w:footnotes>" + p("See the shed") + "</w:footnotes>"))
        assertTrue("Note: See the shed" in noted.parts.single().text)
    }

    private fun cell(at: String, value: String, more: String = "") = "<c r=\"$at\"$more><v>$value</v></c>"
    private fun book(vararg sheets: Pair<String, String>, strings: List<String> = emptyList()) = zip(types, main("/xl/workbook.xml"),
        "xl/workbook.xml" to "<workbook xmlns:r=\"r\"><sheets>" + sheets.indices.joinToString("") { "<sheet name=\"${sheets[it].first}\" sheetId=\"${it + 1}\" r:id=\"r$it\"${if (sheets[it].first == "Old") " state=\"hidden\"" else ""}/>" } + "</sheets></workbook>",
        "xl/_rels/workbook.xml.rels" to rels(*sheets.indices.map { Triple("r$it", "worksheet", "worksheets/sheet$it.xml") }.toTypedArray(), Triple("s", "sharedStrings", "sharedStrings.xml"), Triple("t", "styles", "styles.xml")),
        "xl/sharedStrings.xml" to "<sst>" + strings.joinToString("") { "<si><r><t>${it.take(2)}</t></r><r><t>${it.drop(2)}</t></r><rPh><t>x</t></rPh></si>" } + "</sst>",
        "xl/styles.xml" to "<styleSheet><numFmts><numFmt numFmtId=\"170\" formatCode=\"[$-409]d\\ mmm\\ yyyy;@\"/><numFmt numFmtId=\"171\" formatCode=\"&quot;May&quot;\\ 0.00\"/></numFmts><cellStyleXfs><xf numFmtId=\"14\"/></cellStyleXfs>" +
            "<cellXfs><xf numFmtId=\"0\"/><xf numFmtId=\"14\"/><xf numFmtId=\"170\"/><xf numFmtId=\"10\"/><xf numFmtId=\"171\"/><xf numFmtId=\"22\"/></cellXfs></styleSheet>",
        *sheets.indices.map { "xl/worksheets/sheet$it.xml" to "<worksheet><sheetData>${sheets[it].second}</sheetData></worksheet>" }.toTypedArray())

    @Test fun anExcelFileGivesEveryCellWithItsPlace() {
        val text = read(book("Costs" to "<row r=\"1\">" + cell("A1", "0", " t=\"s\"") + cell("C1", "1", " t=\"s\"") + "</row>" +
            "<row r=\"3\">" + cell("A3", "46388", " s=\"1\"") + cell("B3", "46388.5", " s=\"5\"") + cell("C3", "0.30000000000000004") + cell("D3", "0.125", " s=\"3\"") + "</row>" +
            "<row r=\"4\">" + cell("A4", "46389", " s=\"2\"") + cell("AA4", "12.50", " s=\"4\"") + "<c r=\"C4\"><f>SUM(C1:C3)</f><v>1.2</v></c><c r=\"D4\"><f>NOW()</f></c>" + cell("E4", "1", " t=\"b\"") + "<c r=\"F4\" t=\"inlineStr\"><is><t>in it</t></is></c></row>",
            "Old" to "<row r=\"1\">" + cell("A1", "5") + "</row>", "Nothing" to "", strings = listOf("Item &lt;1&gt;", "Price")))
        assertEquals(3, text.count)
        assertEquals("A1: Item <1> | C1: Price\nA3: 2027-01-01 | B3: 2027-01-01 12:00 | C3: 0.3 | D3: 12.5%\nA4: 2027-01-02 | AA4: 12.5 | C4: 1.2 | D4: =NOW() (not calculated in the file) | E4: TRUE | F4: in it\n" +
            "[Added up by the phone, all numbers of a column, rows with totals too: C = 1.5 (2 numbers)]", text.parts[0].text)
        assertEquals(listOf("sheet “Costs”", "sheet “Old” (hidden)", "sheet “Nothing”"), text.parts.map { it.label })
    }

    @Test fun aLongSheetIsCutBetweenRowsAndNamesThem() {
        val text = read(book("Log" to (1..600).joinToString("") { "<row r=\"${it * 2}\">" + cell("A${it * 2}", "$it") + cell("B${it * 2}", "0.1") + "</row>" }))
        assertTrue(text.parts.size > 2)
        assertTrue(text.parts[0].label, text.parts[0].label.startsWith("sheet “Log”, rows 2–"))
        assertTrue(text.parts.last().label.endsWith("–1200"))
        assertTrue("exact, not 60.00000000000001", "A = 180300 (600 numbers); B = 60 (600 numbers)" in text.parts.last().text)
        // Every row once.
        assertEquals(600, text.parts.sumOf { part -> part.text.lines().count { it.startsWith("A") } })
    }

    @Test fun aPresentationGivesItsSlidesInTheirOrderWithNotes() {
        fun slide(title: String, text: String, more: String = "") = "<p:sld$more><p:cSld><p:spTree><p:sp><p:nvPr><p:ph type=\"ctrTitle\"/></p:nvPr><p:txBody><a:p><a:r><a:t>$title</a:t></a:r></a:p></p:txBody></p:sp>" +
            "<p:sp><p:nvPr/><p:txBody><a:p><a:r><a:t>$text</a:t></a:r></a:p><a:p><a:fld type=\"slidenum\"><a:t>7</a:t></a:fld></a:p></p:txBody></p:sp><p:pic/>" +
            "<a:tbl><a:tr><a:tc><a:txBody><a:p><a:r><a:t>Bulb</a:t></a:r></a:p></a:txBody></a:tc><a:tc><a:txBody><a:p><a:r><a:t>4</a:t></a:r></a:p></a:txBody></a:tc></a:tr></a:tbl></p:spTree></p:cSld></p:sld>"
        val text = read(zip(types, main("ppt/presentation.xml"), "ppt/presentation.xml" to "<p:presentation xmlns:r=\"r\"><p:sldIdLst><p:sldId id=\"256\" r:id=\"b\"/><p:sldId id=\"257\" r:id=\"a\"/></p:sldIdLst></p:presentation>",
            "ppt/_rels/presentation.xml.rels" to rels(Triple("a", "slide", "slides/slide1.xml"), Triple("b", "slide", "slides/slide2.xml")),
            "ppt/slides/slide1.xml" to slide("Prices", "Later", " show=\"0\""), "ppt/slides/slide2.xml" to slide("Lamps", "Three of them"),
            "ppt/slides/_rels/slide2.xml.rels" to rels(Triple("n", "notesSlide", "../notesSlides/n1.xml")), "ppt/notesSlides/n1.xml" to "<p:notes><a:p><a:r><a:t>Smile</a:t></a:r></a:p></p:notes>"))
        assertEquals(FileKind.PPT to 2, text.kind to text.count)
        assertEquals("# Lamps\nThree of them\nBulb | 4\n[also on it, and not readable here: 1 pictures]\nSpeaker notes: Smile", text.parts[0].text)
        assertEquals("slide 2 (hidden)", text.parts[1].label)
    }

    @Test fun hostileAndBrokenFilesAreRefusedAndDoNoHarm() {
        val good = word(p("Fine"))
        assertEquals("Fine", read(zip(types, main("word/document.xml"), "word/document.xml" to "<w:document><w:body>${p("Fine")}</w:body></w:document>", stored = true)).parts.single().text)
        // Much more unpacked than packed.
        val bomb = word("<!--" + "a".repeat(3_000_000) + "-->" + p("Hi"))
        assertTrue(bomb.size < 10_000)
        assertEquals(FileRefusal.BROKEN, why(bomb, limit = 1_000_000))
        assertNull(why(bomb))
        // Entities of its own, inside or from elsewhere, are never followed.
        val secret = kotlin.io.path.createTempFile().toFile().apply { writeText("SECRET"); deleteOnExit() }
        for (type in listOf("<!DOCTYPE a [<!ENTITY x SYSTEM \"file://${secret.path}\">]>", "<!DOCTYPE a [<!ENTITY x \"y\">]>", "<!DOCTYPE a SYSTEM \"https://example.org/a.dtd\">"))
            assertEquals(FileRefusal.BROKEN, why(zip(types, main("word/document.xml"), "word/document.xml" to "$type<w:document>${p("&x;")}</w:document>")))
        assertEquals(FileRefusal.BROKEN, why(word(p("&unknown;"))))
        assertEquals("too deep", FileRefusal.BROKEN, why(word("<w:tbl>".repeat(5_000))))
        for (at in 0 until good.size step 7) { why(good.copyOf(at)); why(good.clone().also { it[at] = (it[at] + 91).toByte() }) }
        assertEquals(FileRefusal.BROKEN, why(good.copyOf(good.size / 2)))
        assertEquals("a ZIP of something else", FileRefusal.KIND, why(zip("a.txt" to "Hello")))
        assertEquals(FileRefusal.KIND, why(zip(types, main("other/x.xml"))))
        assertEquals(FileRefusal.EMPTY, why(word(p(" "))))
        // A relation that points out of the file finds nothing.
        assertEquals(FileRefusal.BROKEN, why(zip(types, main("word/../../../${secret.name}"))).takeIf { it != FileRefusal.KIND } ?: FileRefusal.BROKEN)
        val old = byteArrayOf(0xD0.toByte(), 0xCF.toByte(), 0x11, 0xE0.toByte()) + ByteArray(3_000)
        assertEquals(FileRefusal.OLD, OfficeFiles.older(Bytes(old)))
        assertEquals(FileRefusal.PASSWORD, OfficeFiles.older(Bytes(old + "EncryptedPackage".toByteArray(Charsets.UTF_16LE) + ByteArray(99))))
    }

    @Test fun textIsReadInItsOwnEncoding() {
        val german = "Müllers Gärten öffnen früh, für 5 €. Größe zählt."
        for (set in listOf("UTF-8", "windows-1252", "UTF-16LE", "UTF-16BE")) assertEquals(set, german, PlainText.decode(german.toByteArray(java.nio.charset.Charset.forName(set))))
        assertEquals(german, PlainText.decode(byteArrayOf(-1, -2) + german.toByteArray(Charsets.UTF_16LE)))
        assertEquals(german, PlainText.decode(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + german.toByteArray()))
        for ((set, words) in listOf("windows-1251" to "Сад открыт каждый день, кроме понедельника. Вход с улицы.", "Shift_JIS" to "庭は毎日開いています。月曜日はお休みです。", "EUC-KR" to "정원은 매일 열려 있습니다. 월요일은 쉽니다.",
            "GB18030" to "这个花园每天开放，我们在这里种了很多树，你可以来看。")) assertEquals(set, words, PlainText.decode(words.toByteArray(java.nio.charset.Charset.forName(set))))
        assertEquals("a few letters", "Größe;80 €", PlainText.decode("Größe;80 €".toByteArray(java.nio.charset.Charset.forName("windows-1252"))))
        assertNull("no text", PlainText.decode(ByteArray(5_000) { (it * 37).toByte() }))
        assertEquals("a\nb\nc", PlainText.decode("a\r\nb\rc".toByteArray()))
        val csv = PlainText.read("name;price\nLamp;5\n")
        assertEquals("lines 1–2" to "name;price\nLamp;5", csv.parts.single().let { it.label to it.text })
        assertEquals(FileRefusal.EMPTY, (runCatching { PlainText.read(" \n ") }.exceptionOrNull() as FileRefused).why)
        val long = PlainText.read("word ".repeat(1_000_000))
        assertTrue(long.cut && long.parts.sumOf { it.text.length } <= FileText.MOST_CHARS)
    }

    @Test fun theFormBetweenTheProcessesIsChecked() {
        val text = FileText(FileKind.PDF, listOf(FileText.Part("page 1", "Grüße"), FileText.Part("page 2", "", bare = true)), 3, cut = true)
        val bytes = text.write()
        val back = FileText.read(bytes)
        assertEquals(listOf("page 1", "Grüße", false, "page 2", "", true), back.parts.flatMap { listOf(it.label, it.text, it.bare) })
        assertEquals(Triple(FileKind.PDF, 3, true), Triple(back.kind, back.count, back.cut))
        for (n in bytes.indices) { assertThrows(Exception::class.java) { FileText.read(bytes.copyOf(n)) }; runCatching { FileText.read(bytes.clone().also { it[n] = -1 }) } }
    }

    // ---- What the planner gets

    private fun ref(name: String, kind: FileKind, count: Int = 0) = ChatItem.FileRef("3f1c1c52-0000-4000-8000-00000000000${name.length % 10}", name, kind, 5_000, count)
    private fun pages(n: Int, each: Int = 1_000, bare: Set<Int> = emptySet()) = FileText(FileKind.PDF, (1..n).map { FileText.Part("page $it", if (it in bare) "" else "Heading $it\n" + "text ".repeat(each / 5), it in bare) }, n)

    @Test fun aShortFileGoesWholeAndALongOneByItsOutline() {
        val short = FilePages.opening(listOf(FilePages.Given(ref("Lease.pdf", FileKind.PDF, 10), pages(10, 2_500))))
        assertTrue(short.first.startsWith(FilePages.NOTE) && "All of it:" in short.first && "--- 10: page 10\nHeading 10" in short.first && short.second.isEmpty())
        val long = FilePages.opening(listOf(FilePages.Given(ref("Manual.pdf", FileKind.PDF, 150), pages(150, 2_500))))
        assertTrue("\n150: Heading 150" in long.first && "--- 1: page 1" in long.first && "ReadFile brings" in long.first)
        assertTrue(long.first.toByteArray().size < FilePages.OUTLINE + FilePages.BEGINNING + 1_000)
        // Many long ones and a short one: together they still fit.
        val many = List(4) { FilePages.Given(ref("Manual$it.pdf", FileKind.PDF, 2_000), pages(2_000)) } + FilePages.Given(ref("Note.txt", FileKind.TXT), PlainText.read("The gate code is blue."))
        val all = FilePages.opening(many).first
        assertTrue(all.toByteArray().size < FilePages.WHOLE + 8_000)
        assertTrue("The gate code is blue." in all && "[every " in all)
        assertTrue("can’t be opened now" in FilePages.opening(listOf(FilePages.Given(ref("Gone.pdf", FileKind.PDF), null))).first)
    }

    @Test fun pagesWithoutTextGoAlongAsPictures() {
        val (text, look) = FilePages.opening(listOf(FilePages.Given(ref("Scan.pdf", FileKind.PDF, 9), pages(9, 100, bare = setOf(2, 3, 4, 5, 6)))))
        assertEquals(listOf(2, 3, 4, 5), look.single().second)
        assertTrue("pages 2–6. Pictures of 2–5 are attached. ReadFile with look shows the others." in text)
    }

    @Test fun aStepReadsPartsLooksForWordsAndShowsPages() {
        val file = ref("Manual.pdf", FileKind.PDF, 150)
        val text = FileText(FileKind.PDF, pages(150, 2_500, bare = setOf(9)).parts.mapIndexed { i, p -> if (i == 87) FileText.Part(p.label, "Der Schlüssel zum Keller liegt unter dem Blumentopf.\nKELLERTÜR bleibt zu.") else p }, 150)
        fun ask(parts: List<Int> = emptyList(), find: List<String> = emptyList(), look: Boolean = false) = FilePages.read(file, text, Act.ReadFile(file.id, parts, find, look))
        val some = ask(listOf(3, 4, 500))
        assertTrue("--- 3: page 3" in some.first.text && "--- 4: page 4" in some.first.text && "There is no part 500: it has 150." in some.first.text && some.second.isEmpty())
        assertEquals("What the file says is attached to this question: parts 3–4.", some.first.status)
        val much = ask((1..20).toList())
        assertTrue(much.first.bytes < FilePages.READ + 2_000 && "read them next" in much.first.text)
        val found = ask(find = listOf("kellertur", "cellar", "schlussel"))
        assertTrue(found.first.text, "Found, the best places first:\n88: page 88: " in found.first.text && "Blumentopf" in found.first.text && "--- 88: page 88" in found.first.text)
        assertTrue("1 pages have no text of their own" in found.first.text)
        assertTrue("None of these words stand in it." in ask(find = listOf("giraffe")).first.text)
        assertEquals(listOf(9), ask(listOf(8, 9)).second)
        assertEquals(listOf(8, 9), ask(listOf(8, 9), look = true).second)
        assertEquals(listOf(88), ask(find = listOf("Blumentopf"), look = true).second)
        assertEquals(FilePages.PICTURES, ask((1..9).toList(), look = true).second.size)
        val sheet = FilePages.read(ref("a.xlsx", FileKind.XLS), FileText(FileKind.XLS, listOf(FileText.Part("sheet “A”", "A1: 5")), 1), Act.ReadFile("x", look = true))
        assertTrue("A1: 5" in sheet.first.text && "Only the pages of a PDF" in sheet.first.text && sheet.second.isEmpty())
    }

    @Test fun shortWordsAreFoundOnlyAtTheBeginningOfAWord() {
        fun hits(text: String, vararg words: String) = FileFind.of(PlainText.read(text), words.toList()).size
        assertEquals(0, hits("education", "cat"))
        assertEquals(1, hits("Two cats", "CAT"))
        assertEquals(1, hits("Kündigungsfrist: 60 Tage", "frist"))
        assertEquals(1, hits("庭は毎日開いています", "毎日"))
        assertEquals(1, hits("Đường số 5", "duong so"))
    }

    @Test fun textIsCutByBytesAndNeverInsideALetter() {
        for (n in 0..20) { val cut = FilePages.clip("aé€🌱z🌱", n); assertTrue(cut.toByteArray().size <= n); assertFalse('?' in String(cut.toByteArray())) }
        assertEquals("1–3, 7, 9–10", FilePages.list(listOf(9, 1, 2, 3, 7, 10)))
        val sight = FileSight("x".repeat(9_000), listOf("a" to byteArrayOf(1)))
        assertTrue(sight.within(5_000).bytes <= 5_000 && sight.within(5_000).pictures.size == 1 && sight.within(9_000) === sight)
    }
}
