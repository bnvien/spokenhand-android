package dev.airhand.discovery

import android.content.ContentProvider
import android.content.ContentValues
import android.database.MatrixCursor
import android.net.Uri
import org.json.JSONObject

/** Two debug-only Android packages serve disjoint fictional documents. Search uses
 * the fixture's title and keyword index. Detail text is available only by opening a hit. */
class ResearchProvider : ContentProvider() {
    private val app get() = checkNotNull(context)
    private fun load(name: String) = JSONObject(app.assets.open(name).bufferedReader().use { it.readText() })
    private val pages by lazy { load("research.json") }
    private val documents by lazy { load("directory.json") }
    private val provider get() = if (app.packageName == "dev.airhand.lab") "atlas" else "guide"
    private var session = ""
    private val accessed = mutableSetOf<String>()

    override fun onCreate() = true

    @Synchronized
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                       selectionArgs: Array<out String>?, sortOrder: String?): MatrixCursor {
        val scenario = uri.getQueryParameter("case")
        val token = checkNotNull(uri.getQueryParameter("run"))
        require(token.matches(Regex("[0-9a-f]{32}")) && scenario in setOf("stable", "changed", "impossible", "missing", "extend", "recap"))
        if (token != session) {
            accessed.clear()
            session = token
        }
        fun words(text: String) = text.lowercase().split(Regex("[^a-z0-9]+")).filter { it.length >= 3 }.toSet()
        val search = uri.path == "/search"
        val query = if (search) words(checkNotNull(uri.getQueryParameter("q")).take(160)) else emptySet()
        val rows = MatrixCursor(arrayOf("key", "title", "value"))
        for (id in documents.keys().asSequence().sorted()) {
            val doc = documents.getJSONObject(id)
            val page = doc.optString("page")
            if (doc.getString("app") != provider || scenario == "missing" && page == "E") continue
            if (id == "r64" && scenario !in setOf("extend", "recap")) continue
            val title = doc.getString("title")
            if (search) {
                if (query.intersect(words("$title ${doc.getString("terms")}")).isNotEmpty())
                    rows.addRow(arrayOf(id, title, ""))
            } else if (uri.path == "/document/$id") {
                val record = pages.optJSONObject(page)
                val field = when {
                    scenario == "changed" && id in accessed && record?.has("changed") == true -> "changed"
                    scenario == "impossible" && record?.has("impossible") == true -> "impossible"
                    else -> "original"
                }
                accessed += id
                val value = listOfNotNull(record?.getString(field), doc.optString("extra")).joinToString(" ").trim()
                rows.addRow(arrayOf(id, title, value))
            }
        }
        return rows
    }

    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Nothing = throw UnsupportedOperationException()
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Nothing =
        throw UnsupportedOperationException()
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Nothing =
        throw UnsupportedOperationException()
}
