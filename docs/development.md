# Development

## Parts

- `phone`: the app. Start with `ChatActivity`, `SettingsActivity`, `PhoneService`, `VoiceSession` and `AgentLoop`. `Agent.kt` is the contract between the parts: a `Brain` chooses the next act and a `Hands` carries it out. The rules of the planner and of the voice are in `phone/src/main/resources/instructions/`, the skills and the answer form beside them ([guide](skills.md)).
- `lab`: practice apps with invented content, such as Lab Mail, Lab Chat and Lab Market. Nothing in them reaches anyone, so sends, calls and purchases can be tried.
- `shared`: code used by more than one app.
- `tools`: scripts for the Mac.

Versions before 4.21.0 in comments are from before this repository was public. “The owner” in comments and prompts is the person who uses the phone.

## Build

`tools/android COMMAND` runs a command in this folder with `JAVA_HOME` and `ANDROID_HOME` set.

| Command | Result |
| --- | --- |
| `tools/android ./gradlew :phone:assembleDebug` | `phone/build/outputs/apk/debug/phone-debug.apk`, for emulators. Installs as `dev.airhand.phone.testbed` beside the real app. |
| `tools/android ./gradlew :phone:assemblePersonal` | `phone/build/outputs/apk/personal/phone-personal.apk`, for your phone. Not debuggable, signed with your own debug key. |
| `tools/android ./gradlew :lab:assembleDebug` | `lab/build/outputs/apk/debug/lab-debug.apk`, the practice apps. |

Never install after a failed build: the old APK is still there.

## Test

Install Pillow once for the image tests and emulator scripts with `python3 -m pip install Pillow`.

```sh
tools/android ./gradlew :phone:testDebugUnitTest
python3 -m unittest discover -s tools
```

Tests that only write files for the scripts in `tools` are skipped.

**After a change to the planner's rules**, a skill, or how questions are sent, tests such as `ClaudeParityTest`, `PlannerLineBytesTest` and `SkillsPageTest` fail, because they compare with recorded results. Look at what changed, then renew them: `python3 tools/skills_size.py --write`, `python3 tools/claude_parity.py`, and `AIRHAND_UPDATE_GOLDEN=1` with `PlannerLineBytesTest`. [The guide for skills](skills.md#adding-one) has the order.

**The recorded screens** in `phone/src/test/resources/screens` are the text of pages of Google's apps. Of their pictures only the one that a unit test needs is in this repository. `evaluate_agent.py` and `compare_engines.py` leave out the replays that need another one and say so, and so do the tests of these tools.

### On an emulator

Use an emulator without an account, never a real phone. The scripts expect a Pixel Fold with Android 17 (`system-images;android-37.0;google_apis_playstore;arm64-v8a`):

It needs the SDK's **command-line tools** and that system image, both from Android Studio's SDK Manager. The first command makes the emulator and keeps running, so give it a terminal of its own:

```sh
AIRHAND_NEW_AVD=1 AIRHAND_AVD=Airhand_Lab tools/emulator --window
```

Then, in a second one:

```sh
tools/android ./gradlew :phone:assembleDebug :phone:assembleDebugAndroidTest :lab:assembleDebug
AIRHAND_AVD=Airhand_Lab tools/android python3 tools/chat_lab.py
```

`chat_lab.py` leaves the microphone and the controls of the test app switched on, and the next script refuses to start with them. This takes them back, on that emulator alone and only if no other service is on:

```sh
tools/android adb -s emulator-5582 shell 'pm revoke dev.airhand.phone.testbed android.permission.RECORD_AUDIO
  if [ "$(settings get secure enabled_accessibility_services)" = dev.airhand.phone.testbed/dev.airhand.phone.PhoneService ]
  then settings delete secure enabled_accessibility_services; settings put secure accessibility_enabled 0; fi'
AIRHAND_AVD=Airhand_Lab tools/android python3 tools/faster_planner.py checks
```

Both checks are free: prepared answers stand in for the provider. The other commands of `faster_planner.py` that speak need sound clips that are not in this repository. To make your own on a Mac with `ffmpeg`, write `{}` into `tools/faster_planner_clips.json` and run `python3 tools/faster_planner.py clips`.

Scripts with `--paid` spend real money; without it they only show what they would cost. They need keys in the Mac's keychain (`python3 tools/save_key.py`) and limits in `.local/approved-cents.json`, for Claude in `.local/approved-cents-anthropic.json`.

## Known problems

- **The question before a final step can be wrong.** It can name the wrong recipient or leave something out. A bare “yes” to somebody else in the room, right after the question, cannot be told from an answer.
- **A spoken “Stop” can be missed.** It can sound like an echo of SpokenHand's own voice, or reach the app late, split into pieces or with punctuation. To cancel, tap the floating icon.
- **A readable log copy can stay longer than expected.** If you change the period in the same second a copy is made, it can take the new expiry. A one-day copy could stay for 30 days.
- **A file name can still reach the planner after a failed send.** Even if you remove the attachment, its name can appear in an unrelated request until you restart SpokenHand.

- **The Kotlin compiler crashes or runs out of memory.** `gradle.properties` allows it 3 GB. Close other builds and add `--max-workers=2`.
- **Errors in a file nobody changed, after a merge.** The compiler's cache is out of date. Add `-Pkotlin.incremental=false` once.
- **A new member of an interface has no effect after a merge, though the tests pass.** Classes that hand the interface on were not built anew. Run `tools/android ./gradlew :phone:clean` before you build for a phone.
- **After an update the controls stay off, although Android shows them on.** Seen on a Samsung phone. Turn **SpokenHand controls** off and on again in the accessibility settings.
- **SpokenHand's button vanishes after `uiautomator dump`.** The dump suspends accessibility services. Use screenshots instead.
- **An app on the emulator cannot reach a server on the Mac.** Android 17 keeps apps from the local network. Grant `ACCESS_LOCAL_NETWORK` with `pm grant`.
- **On-device speech recognition fails on a new emulator.** The English language pack is missing. Start the test app once and let it download.

## Before anything is published

`tools/check_private.py` looks for private content in files, commits, messages, pushes and texts. Switch it on once with `python3 tools/check_private.py hooks`; it then runs before every commit and push, in all worktrees of the checkout. `python3 tools/check_private.py summary` shows what it stopped, and `since DATE` checks everything since a date or a commit again with today's list of words. Check the text of a ticket or a pull request before you post it: `python3 tools/check_private.py text < text.md`. A new picture, sound or other binary file is stopped until somebody has looked at it: `python3 tools/check_private.py allow FILE`. Look at the pixels, not only at the name.
