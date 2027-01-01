package dev.airhand.phone

/**
 * Whether Airhand may capture the screen at all. One switch, screenPictures in phone/build.gradle.kts, on since
 * 0.7.0. During a task the latest small JPEG of the readable app windows can also be saved during an active
 * diagnostic window (see [DiagnosticCopies]). Planner steps
 * send the picture with the screen text at [AgentBudget.IMAGE_DETAIL]. None is taken of a
 * protected window, and none leaves the phone while a password field is on the screen ([ScreenView.picture]).
 * Off: no screenshot is taken, kept or reused for any engine, the
 * accessibility service is not allowed to take one, and models receive the visible text only.
 */
internal object Pictures {
    /** Only unit tests change this, to check both states. Main code never assigns it. */
    @Volatile var allowed: Boolean = BuildConfig.SCREEN_PICTURES
        internal set

    /** Said in place of a picture when the screen has little readable text and pictures are off. */
    const val TEXT_ONLY = "Text only. $APP_NAME takes no pictures of the screen. If this is not enough, go Back, " +
        "Scroll or say that you cannot see enough."
}
