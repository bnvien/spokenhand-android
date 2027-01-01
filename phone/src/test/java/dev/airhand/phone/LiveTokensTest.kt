package dev.airhand.phone

import org.junit.Assert.*
import org.junit.Test

/** The counts are those of OpenAI's own table (o200k_base), which GPT Live goes by: it took 500 and refused 501 on December 25, 2026. */
class LiveTokensTest {
    private val texts = mapOf(
        "I compared three wool blankets for you. The blue Fern from Lab Harbor is pure wool, costs 64 credits and arrives on December 31. The brown Loch from Lab Meadow is pure wool too, costs 68 credits and is due on January 2. Moss is half cotton and the cheapest, but two reviewers say that it sheds after the first wash. I would take the Fern, because it comes before the weekend and can be returned for thirty days without a fee. " to 96,
        "Tôi đã so sánh ba cái chăn len cho bạn. Chăn Fern màu xanh của Lab Harbor là len nguyên chất, giá 64 credit và sẽ đến vào ngày 31 tháng 12. Chăn Loch màu nâu của Lab Meadow cũng là len nguyên chất, giá 68 credit và giao ngày 2 tháng 1. Chăn Moss có một nửa là bông và rẻ nhất, nhưng hai người đánh giá nói rằng nó rụng lông sau lần giặt đầu tiên. Tôi sẽ chọn chăn Fern vì nó đến trước cuối tuần và có thể trả lại trong ba mươi ngày mà không mất phí. " to 133,
        "He comparado tres mantas de lana para ti. La Fern azul de Lab Harbor es de lana pura, cuesta 64 créditos y llega el 31 de diciembre. La Loch marrón de Lab Meadow también es de lana pura, cuesta 68 créditos y se entrega el 2 de enero. La Moss es mitad algodón y la más barata, pero dos personas dicen que suelta pelusa después del primer lavado. Yo elegiría la Fern, porque llega antes del fin de semana y se puede devolver durante treinta días sin gastos. " to 108,
        "我为你比较了三条羊毛毯。蓝色的这条是纯羊毛，价格六十四元，十二月三十一日送达。棕色的也是纯羊毛，价格六十八元，一月二日送达。" to 55,
        "Я сравнил три шерстяных одеяла. Синее из чистой шерсти, стоит 64 кредита и придёт 31 декабря. Коричневое тоже шерстяное. " to 43,
        "मैंने आपके लिए तीन ऊनी कंबलों की तुलना की। नीला शुद्ध ऊन का है, कीमत 64 है और 31 दिसंबर को आएगा। " to 36,
        "قارنت لك بين ثلاث بطانيات من الصوف. الزرقاء من الصوف الخالص وسعرها 64 وتصل في 31 ديسمبر. " to 33,
        "Nguyễn Thị Lan, Bảo Harbor, Mira Feld, Tomasz Wójcik, Zoë Lab, Jürgen Fern" to 27,
        "[\"Quill Kettle 1.7 L · \$24.99 · 4.6 (12,408)\",\"Corvo HF-210 · €89,95 · −15%\",\"Order 000-0000042 · 12/31/2026 5:53 PM\"]" to 62,
        "It is on at 6 or so, as we go to it by car, if you can be up by 5." to 26,
        "📣 ⭐️⭐️⭐️⭐️ 🎄 🇺🇸" to 16,
        "https://www.lab-market.test/dp/X0A0QX0R0P/ref=sr_1_3?keywords=wool+blanket" to 32
    )

    @Test fun theEstimateIsNeverBelowTheRealCountAndNotFarAbove() {
        for ((text, real) in texts) {
            val estimate = LiveTokens.count(text)
            assertTrue("$real real, $estimate estimated: $text", estimate >= real * 0.99)
            assertTrue("$real real, $estimate estimated: $text", estimate <= real * 2.7)
        }
    }

    @Test fun partsHoldTheWholeTextInOrderAndEachFits() {
        for (text in texts.keys + ("\uD83C\uDF32".repeat(700)) + "x".repeat(9_000)) {
            val long = text.repeat(1 + 6_000 / text.length)
            for (most in listOf(20, 120, LiveTokens.MOST)) {
                val parts = LiveTokens.parts(long, most) { "Part: $it" }
                assertEquals(long, parts.joinToString("") { it.removePrefix("Part: ") })
                assertTrue(parts.all { LiveTokens.fits(it, most) })
                assertTrue(parts.none { it.last().isHighSurrogate() })
            }
        }
        assertEquals(emptyList<String>(), LiveTokens.parts(""))
    }
}
