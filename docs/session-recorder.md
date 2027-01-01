# Session recorder

Open **Setup › Logs**. **Keep logs** starts on. In the code and on the disk a log is called a recording. SpokenHand keeps up to 50 records in encrypted files outside Android backup, using an Android Keystore key. The folder holds up to 8 MiB and each sealed record up to 2 MiB. SpokenHand drops screen detail first from oversized records and removes the oldest records first when the folder fills.

## What you can review

A planner record can include the request, questions and answers, warnings, Stop, the engines, the app version and the outcome. Steps show the operation, target, note, result and spoken warning. Times are milliseconds from the start, except for durations such as `decide_ms`.

The `screen` list includes the full sanitized view, including rows cut from a long planner request. `planner_fitted_refs` is left from an older planner and always null. Secret fields and text typed into an unknown or secret field are excluded. Ordinary free text can still contain names, numbers, codes and messages.

SpokenHand discards a planner record when it identifies use of personal evidence, including a saved contact citation. A separate voice timeline can span many requests. It always keeps event kinds, times and usage counts. While readable copies are on, it also keeps the heard and said words and the task texts, with two exceptions: nothing from a private request (from the owner's words before it, through its outcome, until the owner speaks again) and no saved person's name or number, which reads "[saved person]". With copies off it keeps no words. Ordinary planner requests still have their own records.

**The times of a call**. The lines `AirhandRun`, `AirhandVoice`, `AirhandHands` and `AirhandTiming` of Android's log are also kept beside the record of the call, in `<id>.timing`: packed, sealed with the same key and written when the call ends. A planner run inside a call has none of its own, because they are in the call's; its line `end <id>` names it. A request typed outside a call and a chat answer have their own; a chat answer has no record otherwise. They hold times, counts and technical names only (`LogPrivacyTest` reviews every line), so a private request inside a call or in the chat keeps them, as the voice timeline keeps its times.

The first line says when the call began, `clock_ms` (what `at_ms` in the lines counts from), how it ended and how many lines were kept and dropped. Each line after it begins with the milliseconds since the start. One call keeps up to 2 MiB of text, about 45 minutes; after that the oldest lines go. All of them together stay under 8 MiB on the disk, apart from the 8 MiB of the records, so they never push a record out. They are deleted with the oldest record. If SpokenHand crashes in a call, the lines so far are written first, with `end=crash`, although the record of that call is lost. If Android ends the app, they are lost too.

**A run that maps an app** has a record of its own, `<id>-map.rec`, with its lines beside it. It holds how the run ended and, for each press that left its page standing with something different on it, the name of the control, what the planner's model made of it and the model's reason in a few words. The names and the reason are in the sealed record only and never in Android's log. The last ten are kept, and they are counted by themselves: none of them pushes out a call or a request. A readable copy ends in `-map.json`. It is no conversation and does not stand in History.

A private request also stays out of the saved conversations and out of anything sent to a Researcher. The planner of the same live conversation keeps it: what was asked, the result and the voice model's reply, so a later request can refer to them. The planner already receives the saved people with every request. These controls do not change what the voice model receives.

## Readable copies

**Readable copies** starts off. With **Keep logs** on, turn it on and choose **1 day**, **7 days** or **30 days**. Setup shows the expiry. Turning **Keep logs** off also turns copies off.

During that period, new records can produce readable JSON and up to 30 approved step pictures each in `Download/Airhand/`. A run must start and publish under the same choice. Switching on never automatically copies older records. Protected windows still block pictures, and a password field is painted black in them or, where its place is not certain, blocks them too. Treat these files as private.

New files use `airhand-run-diagnostic-<id>.json` and `airhand-run-diagnostic-<id>-step<n>.jpg.bin`. A step picture is an ordinary JPEG; the last ending keeps it out of the phone's gallery, so remove `.bin` to open it. The first start of 4.1.1 deletes the step pictures that earlier versions saved as `.jpg` and leaves the JSON files. The times of a call are in `airhand-run-diagnostic-<id>.timing.txt` beside it. SpokenHand rotates these files by count, normally keeping up to 600 files in total; the times do not count and go with their JSON file. When the chosen period is over, the hourly cleanup job deletes the copies and pictures made in it, also when nothing new is recorded. Turning copies off early stops new writes; the files made so far stay until the period would have ended. A new choice starts a new period. A copy made [in that same second](development.md#known-problems) can take the new expiry. After an update from a version without this cleanup, older copies stay until the current period ends, or go at the first start when no period is running. Earlier per-run files (`airhand-run-<id>…`, before 1.5.6) are outside both. SpokenHand only ever deletes files it wrote itself, by these names.

## Export and delete

While copies are on, **Export logs** writes **all** retained records, including older records, to one readable JSON file in the same folder. It includes both flagged and unflagged records. The kept times go into a second file, `….timing.txt`, the newest call first, up to 8 MiB. SpokenHand checks for bulk exports at least a day old at startup, during export and through an hourly Android job. Android can delay cleanup or prevent a deletion. The one-day cleanup applies only to bulk exports; copies follow their own period above.

**Delete all logs** clears the private logs and the current conversation. Its **Delete with copies** button also deletes the readable copies, pictures and exports in `Download/Airhand/`.
