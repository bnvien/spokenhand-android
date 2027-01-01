# Synthetic One UI screens

**These are synthetic screens, not phone recordings.** Each `*.windows.json` has `"synthetic": true` and names its source. They were built from Samsung's own help pages and the screenshots those pages describe, treated as content, so that the tests also cover Samsung's pages. Labels follow One UI 6.1 in English. Layouts, IDs and coordinates are plausible, not measured.

Sources:
- samsung.com/ae/support/mobile-devices/how-can-i-check-what-version-of-android-i-have-on-my-device (Settings > About phone > Software information)
- samsung.com/ae/support/mobile-devices/how-to-check-the-operating-system-of-samsung-galaxy-devices
- samsung.com/us/support/answer/ANS10002918 (Mobile Hotspot and Tethering under Connections)
- samsung.com/au/support/mobile-devices/flight-mode
- samsung.com/us/support/tip/TIP00080627 and samsung.com/ca/support/mobile-devices/set-and-manage-alarms-on-your-samsung-galaxy (Clock alarms)
- samsung.com/ca/support/mobile-devices/galaxy-phone-power-saving-mode (Battery > Power saving)

Screens: Settings home, Connections, Mobile Hotspot and Tethering, About phone, Software information, Samsung Clock alarms, Samsung Messages (empty, after an SMS, and with a delivery report), and Google Messages with Samsung Keyboard up. The Galaxy Apps screen has two Clock and two Messages icons.

`OneUi.kt` reads them for the tests.
