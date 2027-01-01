# Languages of the assistant

Setup › Language chooses what the assistant speaks and understands: one language at a time, nothing is detected. SpokenHand's own pages stay in English. The phone and its apps have to be in English too, because the safety rules know the buttons of an app by their English names.

**A new language is a new file** in `phone/src/main/resources/languages`, called after its code (`vi.json`). Nothing else has to change: the build finds the file, Setup lists it, and `LanguageTest` says what is missing in it.

| Line | What it is for |
| --- | --- |
| `name` | The language in itself, as the list shows it |
| `english` | Its name in English. The instructions for the voice, the planner and the summaries are written for English, and this name takes its place there |
| `speech` | The code for Android's own speech recognition, such as `vi-VN`. Which ones a phone has: `SpeechRecognizer.checkRecognitionSupport` |
| `sign_off` | The fixed last words of the voice. When it says them, the call ends, so choose words that are said at no other time |
| `stop` | What stops the assistant when it is all that is said. Setup shows these |
| `stop_not` | Words before it that turn it round, as in "don't stop". Leave out a word that also means "no": "No, stop" is a stop |
| `goodbye` | What ends a call when it is all that is said. Setup shows these |
| `goodbye_with` | Words that may stand beside a goodbye or a stop without changing it, such as thanks |
| `announcements` | `true` only when the phone can say a final action in this language first and surely hears a stop. With `false` it prepares messages, calls, purchases and everything else that is final, and leaves the last tap to you |
| `phrases` | Empty. The place for the phrases of the built-in shortcuts |

Other spellings of the same word stand behind a `|`, as in `"Hủy|Huỷ"`. Setup shows the first. Capitals make no difference. "Stop", "Cancel", "Bye" and "Hang up" work in every language.

How it works: the patterns for a stop and a goodbye are English. `Language.plain` puts the words of the file into their English ones before they are compared, so every rule about them holds in each language, and with English nothing is touched. Requests are never changed. The fixed English commands such as "scroll down" run only with English. In another language the decision model recognizes the same wishes by meaning.
