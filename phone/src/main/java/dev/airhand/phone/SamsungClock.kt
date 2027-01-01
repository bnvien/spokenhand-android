package dev.airhand.phone

/** Local provenance for otherwise anonymous buttons. Rebuilt from the accessibility tree on every read. */
internal enum class SamsungPicker(val unit: String) {
    ALARM_HOUR("Hour"), ALARM_MINUTE("Minute"), TIMER_HOUR("Hour"), TIMER_MINUTE("Minute"), TIMER_SECOND("Second");

    fun value(text: String) = digits.matches(text.removeSuffix(", $unit"))

    companion object {
        const val APP = "com.sec.android.app.clockpackage"
        val digits = Regex("[0-9]{1,2}")
        val alarm = listOf(ALARM_HOUR, ALARM_MINUTE)
        val timer = listOf(TIMER_HOUR, TIMER_MINUTE, TIMER_SECOND)

        fun controls(root: RawNode): Map<RawNode, SamsungPicker> {
            val container = ScreenReader.walk(root).singleOrNull {
                it.id == "sesl_timepicker_hour_minute_layout" || it.id == "timer_picker_view"
            } ?: return emptyMap()
            if (!container.visible || !container.enabled || container.silent) return emptyMap()
            val units = if (container.id == "timer_picker_view") timer else alarm
            val pickers = ScreenReader.walk(container).filter { it.role == "NumberPicker" }.toList()
            if (pickers.size != units.size) return emptyMap()
            val result = mutableMapOf<RawNode, SamsungPicker>()
            for ((picker, unit) in pickers.zip(units)) {
                if (!picker.visible || !picker.enabled) return emptyMap()
                val input = picker.children.singleOrNull { it.role == "EditText" && it.id == "numberpicker_input" }
                    ?: return emptyMap()
                if (!input.visible || !input.enabled || input.showingHint || !unit.value(input.text)) return emptyMap()
                result[input] = unit
                for (key in picker.children) {
                    if (key.role == "Button" && key.id.isEmpty() && digits.matches(key.text) &&
                        key.desc.isEmpty() && key.hint.isEmpty() && key.children.isEmpty()) result[key] = unit
                }
            }
            return result
        }
    }
}
