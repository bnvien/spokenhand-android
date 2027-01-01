package dev.airhand.phone

import java.io.Writer
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * The page of an export, for any browser and without the web: no script, nothing loaded from outside, and every word that is not
 * this page's own goes through [safe].
 */
internal class DataPage(private val out: Writer, private val pictures: Map<String, String>, /** On the phone, but it could not be read. */ private val missing: Set<String>, private val zone: ZoneId) {
    private val moment = DateTimeFormatter.ofPattern("MMMM d, yyyy, h:mm a", Locale.US)
    private val hour = DateTimeFormatter.ofPattern("h:mm a", Locale.US)
    private fun Long.said(form: DateTimeFormatter) = form.format(Instant.ofEpochMilli(this).atZone(zone))

    /** [talks]: the newest first. [gone]: a file of the chat that was deleted before. */
    fun write(made: Long, talks: Sequence<Talk>, facts: List<PersonalFact>, words: List<Shortcuts.Custom>, gone: (String) -> Boolean) {
        out.write("<!doctype html>\n<html lang=\"en\"><head><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width\"><meta name=\"referrer\" content=\"no-referrer\">" +
            "<meta http-equiv=\"Content-Security-Policy\" content=\"$POLICY\"><title>$APP_NAME</title><style>$LOOK</style></head><body><h1>$APP_NAME</h1><p class=\"q\">Exported ${safe(made.said(moment))}</p>\n")
        var count = 0
        for (talk in talks) {
            if (count++ == 0) out.write("<h2>Conversations</h2>\n")
            out.write("<details><summary>${safe(talk.title)}<small>${safe(talk.at.said(moment))}${if (talk is Talk.Call) " · Call" else ""}</small></summary>\n")
            when (talk) {
                is Talk.Call -> {
                    talk.narrative?.let { out.write("<p class=\"q\" dir=\"auto\">${styled(it, false)}</p>\n") }
                    for (line in talk.lines) bubble(line.owner, if (line.owner) "You" else OwnName.speaker, line.at) {
                        text(line.text, line.owner)
                        // The whole answer of a researcher, with its links. What was said is a summary of it.
                        line.full?.takeIf { it.trim() != line.text.trim() }?.let { text(it, typed = false) }
                    }
                }
                is Talk.Chat -> chat(talk.items, gone)
            }
            out.write("</details>\n")
        }
        if (facts.isNotEmpty()) {
            out.write("<h2>Memories</h2>\n")
            for (fact in facts) {
                out.write("<div class=\"c\"><div dir=\"auto\">${safe(fact.description)}</div><small>${if (fact.short) "Short term" else "Long term"}${if (fact.at == 0L) "" else " · " + safe(fact.at.said(moment))}</small>")
                picture(fact.photo, "Photo")
                out.write("</div>\n")
            }
        }
        if (words.isNotEmpty()) {
            out.write("<h2>Shortcuts</h2>\n")
            for (word in words) out.write("<div class=\"c\"><div dir=\"auto\">“${safe(word.phrase)}”</div><small>${safe(word.description)}</small></div>\n")
        }
        out.write("</body></html>\n")
    }

    private fun chat(items: List<ChatItem>, gone: (String) -> Boolean) {
        val back = items.filter { it.kind == ChatItem.Kind.CANCELLED }.map { it.to }.toSet()
        for (item in items) if (item.kind != ChatItem.Kind.CANCELLED) bubble(item.owner, (if (item.owner) "You" else OwnName.speaker) + if (item.key in back) " · Cancelled" else "", item.at) {
            item.quote?.let { q -> out.write("<blockquote dir=\"auto\"><small>${safe(OwnName.of(q.who))}</small>${safe(q.text.ifBlank { q.files.joinToString(", ") { it.name }.ifEmpty { "Photo" } })}</blockquote>") }
            item.allPhotos.forEach { picture(it, "Photo") }
            // The file itself stays on the phone. Its message says so and keeps its name.
            for (f in item.files) out.write("<div class=\"f\" dir=\"auto\">${safe(f.name)}<small>${if (gone(f.id)) "Deleted" else safe(f.detail) + " · The file itself is not in this export"}</small></div>")
            text(item.text, item.owner)
            for (p in item.pictures) {
                picture(p.photo, "Picture")
                HostedSearch.link(p.page)?.let { out.write("<small><a rel=\"noreferrer\" href=\"${safe(p.page.trim())}\">${safe(p.site)}</a></small>") }
            }
        }
    }

    private fun bubble(mine: Boolean, who: String, at: Long, inside: () -> Unit) {
        out.write("<div class=\"b${if (mine) " m" else ""}\"><small>${safe(who)} · ${safe(at.said(hour))}</small>")
        inside()
        out.write("</div>\n")
    }

    /** [name]: as the app has it, or empty. */
    private fun picture(name: String, what: String) {
        if (name.isEmpty()) return
        val file = pictures[name]
        out.write(if (file == null) "<div class=\"f\">$what<small>${if (name in missing) "It couldn’t be read" else "Deleted"}</small></div>" else "<img loading=\"lazy\" alt=\"$what\" src=\"${DataFile.FOLDER}${safe(file)}\">")
    }

    private fun text(written: String, typed: Boolean) { if (written.isNotBlank()) out.write("<div class=\"t\" dir=\"auto\">${styled(written, typed)}</div>") }

    companion object {
        private const val POLICY = "default-src 'none'; img-src 'self' file:; style-src 'unsafe-inline'; base-uri 'none'; form-action 'none'"
        private const val LOOK = ":root{color-scheme:light dark;--p:#f1f7f3;--c:#fff;--t:#0f3a36;--q:#41605b;--a:#086252;--m:#c9f4de}" +
            "@media(prefers-color-scheme:dark){:root{--p:#0c1614;--c:#192825;--t:#e2f0eb;--q:#a6c2bb;--a:#7cd8bd;--m:#1c5042}}" +
            "body{max-width:720px;margin:0 auto;padding:24px 16px;background:var(--p);color:var(--t);font:16px/1.45 system-ui,sans-serif;overflow-wrap:anywhere}h1{font-size:26px;margin:0}h2{font-size:20px;margin:28px 0 10px}" +
            "small{display:block;color:var(--q);font-size:14px;font-weight:400}.q{color:var(--q);margin:4px 0 12px}a{color:var(--a)}details,.c{background:var(--c);border-radius:16px;padding:12px 16px;margin:0 0 10px}" +
            "summary{cursor:pointer;font-weight:600}.b{background:var(--p);border-radius:16px;padding:10px 14px;margin:10px 15% 0 0}.m{background:var(--m);margin:10px 0 0 15%}.t{white-space:pre-wrap}.t+.t{margin-top:10px}" +
            ".f,blockquote{border-left:3px solid var(--q);margin:6px 0;padding:2px 0 2px 10px}blockquote{white-space:pre-wrap}img{display:block;max-width:100%;max-height:70vh;border-radius:12px;margin:8px 0;background:#fff}"
        private val address = Regex("https?://[^\\s<>\"“”]*[^\\s<>\"“”.,;:!?)\\]'’]")

        fun safe(text: String) = buildString(text.length + 16) {
            for (c in text) when (c) {
                '&' -> append("&amp;"); '<' -> append("&lt;"); '>' -> append("&gt;"); '"' -> append("&quot;"); '\'' -> append("&#39;")
                '\n', '\t' -> append(c)
                else -> append(if (c.isISOControl()) ' ' else c)
            }
        }

        /** Bold words, lists and links as in the chat. What the owner typed keeps its marks there and here. */
        fun styled(written: String, typed: Boolean): String {
            val form = if (typed) ChatText.Shown(written) else ChatText.of(written)
            val named = form.links.filter { (range, url) -> !range.isEmpty() && HostedSearch.link(url) != null }
            val links = named + address.findAll(form.text).filter { m -> !form.literal(m.range.first, m.range.last + 1) && named.none { (r, _) -> m.range.first <= r.last && r.first <= m.range.last } && HostedSearch.link(m.value) != null }.map { it.range to it.value }
            val bold = form.bold.filter { !it.isEmpty() }
            val dots = form.items.associate { (range, deep) -> range.first to "  ".repeat(deep) + "• " }
            val rows = form.items.filter { it.first.first in form.numbers }.toMap()
            val heads = form.headings.toMap()
            val blocks = (rows.keys + heads.keys).associateBy { it.first }
            val ends = blocks.values.associate { it.last + 1 to if (it in rows) "</span></span>" else "</span>" }
            // Cut wherever anything begins or ends, so that no mark can stand across another.
            val cuts = (listOf(0, form.text.length) + (links.map { it.first } + bold + form.italic + blocks.values).flatMap { listOf(it.first, it.last + 1) } + dots.keys).toSortedSet().toList()
            return buildString {
                for ((from, to) in cuts.zipWithNext()) {
                    val number = form.numbers[from]
                    val scale = heads[blocks[from]]
                    when {
                        scale != null -> append("<span style=\"display:inline-block;width:100%;padding-top:.3em;font-size:${scale}em\">")
                        number != null -> append("<span style=\"display:inline-grid;grid-template-columns:auto 1fr;max-width:100%;box-sizing:border-box;padding-left:${rows[blocks[from]]}em\"><span>$number</span><span>")
                        else -> dots[from]?.let(::append)
                    }
                    var part = safe(form.text.substring(from + number.orEmpty().length, to))
                    if (form.italic.any { from in it }) part = "<i>$part</i>"
                    if (bold.any { from in it }) part = "<b>$part</b>"
                    links.firstOrNull { from in it.first }?.let { part = "<a rel=\"noreferrer\" href=\"${safe(it.second)}\">$part</a>" }
                    append(part)
                    ends[to]?.let(::append)
                }
            }
        }
    }
}
