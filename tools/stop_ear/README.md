# The second listener for a spoken stop

While a warning is spoken and in the 1.5 seconds after it, two listeners wait for "stop" or "cancel": the phone's own speech recognition (`AndroidStopListener`) and a small model inside the app (`SmallStopListener`). Whatever one of them hears stops. If the small one cannot run, everything goes on as before.

## Why a second one

The phone allows one recognition session at a time. During a warning in the assistant's voice that session checks the warning; what the owner says meanwhile is replayed to it afterwards, three times as fast, and a single short word is easily lost there. The small model hears the microphone live, from the first word of the warning to the end of the window.

## What it is

- A streaming recogniser with 3.3 million values (`encoder`, `decoder`, `joiner`, `tokens.txt`; source and licence in [NOTICE](../../NOTICE)). It writes what it hears and is unchanged.
- `head.onnx`, made here: it looks at the recogniser's own view of the sound and says how sure it is that a word was "stop" or "cancel". The recogniser alone writes "step", "stuff" or nothing for about every fifth real "stop".
- `StopEar` puts such a word into the written sentence, and `SpokenStop` decides as everywhere else: "don't stop" and the warning's own words are none.
- Two streams, 160 ms apart. Files 5.7 MB. All of it runs on the phone; no sound is kept or sent.

English words only, as with the phone's recognition. "Stop" said by a German, French, Spanish or Vietnamese voice is mostly recognised too.

## What it does, December 31, 2026

On a lab emulator, with sounds, speakers and voices that training had not used (`lab_sounds.py 3`; the version before was tested with them too), the limit chosen before. The phone's recognition alone was measured on December 24, with the same sounds:

| | Phone's recognition alone | Both |
| --- | --- | --- |
| Spoken stops caught, of 134 | 52 | 125 |
| of them the single word recorded from people, of 50 | 20 | 46 |
| Other sounds that stopped | 2 of 139 | 13 of 145 |
| of them coughs, of 30 | 0 | 0 |
| Start of the word to the stop, median | 1.04 s | 0.73 s |

What still stops wrongly is mostly a word very close to it ("stuff", "stock", "council"), also in the assistant's own warning, and a quiet "don't stop". Not measured on a real phone.

## Make it again

Nothing costs money. Everything lands in `.local/stop-ear` (or `$STOP_EAR`), which Git ignores; about 20 GB with the archives. Python packages: `onnxruntime numpy scipy soundfile torch onnx kaldi-native-fbank piper-tts`.

| Folder | Content |
| --- | --- |
| `models/kws` | `sherpa-onnx-kws-zipformer-gigaspeech-3.3M-2024-01-01.tar.bz2` of the sherpa-onnx release `kws-models`, unpacked |
| `sctrain`, `speechcommands` | Speech Commands 0.02, the whole set and its test set, unpacked |
| `libri`, `libritest` | LibriSpeech `dev-clean` for training, `test-clean` for the lab test |
| `tts` | the Piper voices `en_US-libritts_r-medium-int8` for training and `en_GB-vctk-medium-int8` for the lab test, from the sherpa-onnx release `tts-models` |
| `mswc/dev`, `mswc/test` | the English `opus` archives of Multilingual Spoken Words (`MLCommons/ml_spoken_words` on Hugging Face) |
| `esc` | ESC-50, for the first two lab rounds only. Its licence forbids commercial use, so never train with it |

```sh
python tools/stop_ear/get_sounds.py           # coughs, laughter, doors ... from FSD50K, only clips that are CC0 or CC BY
python tools/stop_ear/get_words.py            # "stop", "cancel" and words close to them, read by many people
python tools/stop_ear/piper_words.py          # the same in 900 computer voices. Do not add the voices of macOS: their licence limits what they may be used for
python tools/stop_ear/scenes.py val 6400 9000000     # the set the limit is chosen on: speakers and recordings of its own
python tools/stop_ear/scenes.py train 40000 0        # words and sounds in rooms, with noise and televisions
EPOCHS=5 python tools/stop_ear/train.py 1.5 64       # as for the layer in the app; prints a table for five limits
python tools/stop_ear/export.py /tmp/stop-new        # copy to phone/src/main/assets/stop once the lab test is good
```

Which words are close to "stop" is a matter of letters (`kind` in `get_words.py`), not of a list. Choose the limit (`StopEar.SURE`) from the table that `train.py` prints, before any lab round.

## The lab test

`lab_sounds.py [SEED]` makes 279 cases in `lab[SEED]`: 134 spoken stops and 145 other sounds, 30 of them coughs. It takes no recording an earlier round has played, and only speakers, voices and recordings that training has not seen. Copy the folder to `files/stop-bench` of the test app and run, on a lab emulator only:

```sh
adb -s emulator-5582 shell am instrument -w -e case stop-bench -e both 0 -e from 0 -e to 50 dev.airhand.phone.testbed.test/dev.airhand.phone.PhoneProbe
```

`both 0` is the phone's recognition alone, `both 1` both listeners. Fetch `present.jsonl` and `both.jsonl` into the same folder and count them with `python3 tools/stop_ear/score.py FOLDER -v`. A case whose warning was not verified does not count. `replay.py FOLDER HEAD.pt` shows what the second listener alone would do with the same sounds at six limits, without a phone.

## What it costs

`-e case stop-cost` measures loading, memory and the time for one look at 320 ms of sound, both streams together. On the phone each warning leaves one line in the log (tag `AirhandTiming`), numbers only:

```
small_ear_cost looks=12 streams=2 look_ms=9.8 p90_ms=14.2 max_ms=31.0 ready_ms=6 lag_max_ms=40 lag_end_ms=11
```

It keeps up while `look_ms` stays far below 320 and `lag_end_ms`, how far it was behind the microphone at the end, stays small.
