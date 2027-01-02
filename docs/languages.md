# Languages of the assistant

Setup › Calls chooses what the assistant speaks and understands: one language at a time, nothing is detected. SpokenHand's own pages stay in English. The phone and its apps have to be in English too, because the safety rules know the buttons of an app by their English names.

**A new language is a new file** in `phone/src/main/resources/languages`, called after its code (`vi.json`). Nothing else has to change: the build finds the file, Setup lists it, and `LanguageTest` says what is missing in it. Languages that are written without spaces between words, or with other punctuation such as the Arabic comma, still need work in the code before their words for a stop and a goodbye are always found.

| Line | What it is for |
| --- | --- |
| `name` | The language in itself, as the list shows it |
| `english` | Its name in English. The instructions for the voice, the planner and the summaries are written for English, and this name takes its place there |
| `speech` | The code for Android's own speech recognition, such as `vi-VN`. Which ones a phone has: `SpeechRecognizer.checkRecognitionSupport` |
| `sign_off` | The fixed last words of the voice. When it says them, the call ends, so choose words that are said at no other time |
| `stop` | What stops the assistant when it is all that is said. Setup shows these |
| `stop_not` | Words before it that turn it round, as in "don't stop". They count only while a final action is announced, so they have no effect in a language whose file says `false` below, which is every one so far. Leave out a word that also means "no": over an announcement "No, stop" is a stop |
| `goodbye` | What ends a call when it is all that is said. Setup shows these |
| `goodbye_with` | Words that may stand beside a goodbye or a stop without changing it, such as thanks |
| `password_managers` | Exact page titles of password managers, one per entry. Titles from every file count, whatever the language in Setup |
| `secrets` | Words for private fields such as passwords, verification codes and card numbers. SpokenHand checks a field against **every language file**, even when the phone and the assistant use English. Memory still uses the chosen language and its own English checks for imported sentences, a home, a workplace and a name without a contact |
| `announcements` | The one switch for final actions: messages, calls, purchases and everything else that reaches others or can't be undone. `false` in every file so far: SpokenHand asks before each one, and only your yes does it. After a yes the voice is silent until the last tap is made, then says in two or three words that it is done, and afterwards only what is new. Silence, a no or anything unclear does nothing, and what was prepared stays on the screen. The planner decides which steps are final. `true` is the older way: the phone says what it is about to do and does it unless it hears a stop within 1.5 seconds. That needs a language in which it surely hears one, so far only English |
| `phrases` | Empty. The place for the phrases of the built-in shortcuts |

Other spellings of the same word stand behind a `|`, as in `"Hủy|Huỷ"`. Setup shows the first. Capitals make no difference. "Stop", "Cancel", "Bye" and "Hang up" work in every language.

Words in `secrets` also match inside longer words. Leave out short or ambiguous ones. For example, use “mã xác minh” (verification code) instead of “mã” (code), and name the card in a phrase for its expiry date. Try the result on ordinary fields such as postal codes and phone numbers. A match keeps the field out of the screen text and pictures and prevents typing into it.

How it works: the patterns for a stop and a goodbye are English. `Language.plain` puts the words of the file into their English ones before they are compared, so every rule about them holds in each language, and with English nothing is touched. Requests are never changed. The fixed English commands such as "scroll down" run only with English. In another language the decision model recognizes the same wishes by meaning.
