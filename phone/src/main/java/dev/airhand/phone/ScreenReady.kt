package dev.airhand.phone

/**
 * When a reading made while the person spoke may stand in for a new one. Screen events from other apps
 * arrive with their time; Airhand's own pill and pointer are left out before they get here.
 */
internal object ScreenReady {
    /** No screen event since the reading began. An event during the reading counts as a change. */
    fun unchanged(readAt: Long, lastEvent: Long) = readAt > 0 && lastEvent < readAt
}

/**
 * The one reading kept while the person speaks. It is given out once, only if no screen event has arrived since
 * it began, and it is dropped when the person stops the task.
 */
internal class KeptReading<T : Any> {
    private var value: T? = null
    private var readAt = 0L

    @Synchronized fun keep(reading: T, readAt: Long) { value = reading; this.readAt = readAt }

    /** Single use: a second request reads the screen for itself. */
    @Synchronized fun take(lastEvent: Long): T? {
        val reading = value
        value = null
        return reading?.takeIf { ScreenReady.unchanged(readAt, lastEvent) }
    }

    @Synchronized fun forget() { value = null }
}
