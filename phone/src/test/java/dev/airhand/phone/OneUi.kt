package dev.airhand.phone

import java.io.File

/** The SYNTHETIC One UI screens in src/test/resources/synthetic-oneui. Built from Samsung help pages, not recorded. */
internal object OneUi {
    private val dir = File("src/test/resources/synthetic-oneui")
    fun windows(name: String) = ScreenJson.readWindows(File(dir, "$name.windows.json").readText())
    fun view(name: String, windows: List<RawWindow> = windows(name).first): ScreenView {
        val (_, width, height) = windows(name)
        return checkNotNull(ScreenReader.summarize(windows, width, height, { "Settings" }).first).view
    }
}
