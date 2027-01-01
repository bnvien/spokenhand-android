package dev.airhand.phone

import android.os.Bundle
import android.os.SystemClock

/** Lab only: how long one look at the screen takes through PhoneHands, as an agent step does it. Times only. */
internal class ObserveTime(private val report: Bundle, private val shell: (String) -> String) {
    fun run() {
        val name = "dev.airhand.phone.testbed/dev.airhand.phone.PhoneService"
        shell("settings put secure enabled_accessibility_services dev.airhand/.ControlService")
        SystemClock.sleep(300)
        shell("settings put secure enabled_accessibility_services $name")
        shell("settings put secure accessibility_enabled 1")
        val until = SystemClock.uptimeMillis() + 10_000
        var service = PhoneService.active
        while (service == null && SystemClock.uptimeMillis() < until) { SystemClock.sleep(100); service = PhoneService.active }
        checkNotNull(service) { "Airhand controls are off" }
        PhoneHands(service, { true }).observe()
        // New hands each time, so no picture is reused from the look before.
        val times = (1..12).map {
            val hands = PhoneHands(service, { true })
            val start = SystemClock.uptimeMillis()
            val view = hands.observe()
            (SystemClock.uptimeMillis() - start).also { _ -> if (view == null) report.putString("null_view", "true") }
        }.sorted()
        report.putString("pictures", Pictures.allowed.toString())
        report.putString("median_ms", times[times.size / 2].toString())
        report.putString("p90_ms", times[times.size * 9 / 10].toString())
        report.putString("all_ms", times.joinToString(","))
    }
}
