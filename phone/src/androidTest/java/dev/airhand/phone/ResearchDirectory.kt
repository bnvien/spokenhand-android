package dev.airhand.phone

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import java.util.UUID

/** A lab-only bridge to installed, signed, read-only search providers.
 * Only the platform supplies authorities. Model strings never become routes. */
internal class ResearchDirectory(context: Context, private val scenario: String,
                                 private val permit: AccessWindow) : MilestoneLoop.Directory {
    private val pm = context.packageManager
    private val resolver = context.contentResolver
    private val run = UUID.randomUUID().toString().replace("-", "")
    private val trusted = setOf("dev.airhand.lab", "dev.airhand.phone.testbed")
    private val providers = pm.queryIntentContentProviders(Intent("dev.airhand.lab.SEARCH_RESEARCH"), 0)
        .mapNotNull { it.providerInfo }
        .filter { it.packageName in trusted && it.authority == "${it.packageName}.research" &&
            it.readPermission == "dev.airhand.phone.testbed.READ_RESEARCH" && it.exported &&
            pm.checkSignatures(context.packageName, it.packageName) == PackageManager.SIGNATURE_MATCH }
        .map { it.authority }.distinct().sorted()
    private data class Binding(val authority: String, val title: String)
    private val bindings = mutableMapOf<String, Binding>()
    private val visited = mutableSetOf<String>()
    val providerCount get() = visited.size
    val visits = mutableListOf<String>()
    var queries = 0
        private set

    private fun route(authority: String) = Uri.Builder().scheme("content").authority(authority)
        .appendQueryParameter("case", scenario).appendQueryParameter("run", run)

    override fun search(query: String): Map<String, String> {
        queries++
        val hits = linkedMapOf<String, String>()
        for (authority in providers) {
            check(permit.active())
            val uri = route(authority).appendPath("search").appendQueryParameter("q", query).build()
            checkNotNull(resolver.query(uri, null, null, null, null)).use { rows ->
                check(rows.count <= 12)
                while (rows.moveToNext()) {
                    val key = rows.getString(0)
                    val title = rows.getString(1)
                    val binding = Binding(authority, title)
                    val old = bindings.putIfAbsent(key, binding)
                    check(old == null || old == binding)
                    check(hits.put(key, title) == null)
                }
            }
        }
        return hits
    }

    override fun read(key: String): String {
        val binding = bindings.getValue(key)
        val uri = route(binding.authority).appendPath("document").appendPath(key).build()
        check(permit.active())
        return checkNotNull(resolver.query(uri, null, null, null, null)).use { rows ->
            check(rows.count == 1 && rows.moveToFirst() && rows.getString(0) == key && rows.getString(1) == binding.title)
            visited += binding.authority
            visits += key
            rows.getString(2)
        }
    }
}
