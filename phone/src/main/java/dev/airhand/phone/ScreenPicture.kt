package dev.airhand.phone

internal object ScreenPicture {
    /** So little readable text that a picture would help. With pictures off, the model is told it has text only. */
    fun littleText(view: ScreenView) = view.items.count { it.text.isNotBlank() || it.hint.isNotBlank() } <= 3
}
