package dev.airhand.phone

private val PIXELS = byteArrayOf(1)

/** This screen with its picture, as the phone reads it. Without one, the loop looks again before it asks the planner. */
internal fun ScreenView.pictured() = copy(image = PIXELS)
