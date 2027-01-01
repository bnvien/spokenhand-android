package dev.airhand.phone

import android.content.Context

/**
 * Waits until every deferred save of the app's options and floating-button state has reached disk. The setters save
 * with apply(), and an instrumentation ends by force-stopping the app: a save cut short leaves options.xml.bak or
 * floating.xml.bak beside a half-applied file, which the next run restores and the scorecard refuses. An empty
 * commit() runs after the saves already queued, so call this after the last restore of a probe's cleanup.
 */
internal fun Context.flushOptions() {
    for (name in listOf("options", "floating")) check(getSharedPreferences(name, Context.MODE_PRIVATE).edit().commit())
}
