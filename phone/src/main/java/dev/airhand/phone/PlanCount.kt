package dev.airhand.phone

/** How the plans of one run went, and its planner calls. */
internal class PlanCount {
    /** Answers of several steps, steps carried out without a planner call, steps whose control was not found. */
    var plans = 0; var moves = 0; var mismatches = 0
    /** Pending steps dropped because the request changed. */
    var cancelled = 0
    var calls = 0; var callMs = 0L
    /** For each app with a map, and for all others together: controls planned for a later page that were found there, and those that were not. */
    val apps = sortedMapOf<String, Pair<Int, Int>>()

    /** A step that names no control says nothing about a map, nor does one that ran into another app. */
    fun sought(app: String, found: Boolean) = apps.merge(app, if (found) 1 to 0 else 0 to 1) { a, b -> a.first + b.first to a.second + b.second }

    fun called(ms: Long) { calls++; callMs += ms }
}
