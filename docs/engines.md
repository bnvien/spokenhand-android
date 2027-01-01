# Engines: what can be swapped and how to add one

The planner comes from OpenAI or Anthropic; hearing is Android's own on-device recognizer. Another provider or a model on a computer of your own can each be added as one adapter, without touching the agent loop.

## What Setup offers

- **Voice:** GPT Live 1.2 is the only voice model (`VoiceAgents`), so Setup has a list for the voice and none for the model. The ids `combined-…` in `Engines.candidates` are older ways to listen: a choice saved by an older version still opens (`Engines.stored`), and lab runs name them.
- **Planner:** one section with three lists. *Model*: GPT-6.2 Sol, GPT-6.3 Astra, Claude Opus 5.6 or Claude Sonnet 5.6 (`Engines.plannerModels()`). *Speed*: the provider's service tiers for that model (`Engines.speeds`): regular, fast and, for Sol only, ultrafast; Claude has the regular one only; each row shows its own prices and what a short lab task cost (`Prices.kt`; see the [price table](costs.md)). *Effort*: low or medium. The pair of model and speed is one `LineProfile` (`OpenAiProfile` or `ClaudeProfile`), saved as `engine_planner`; nothing saved keeps the choice's own planner. Another speed starts with the next request, also during a session; another model starts with the next session.
- **Researcher and helper:** a box each, with *Model* and *Speed* (`Job` in `SearchEngine.kt`). Under *Effort* the researcher has Low, Medium (the default) and High. The same choice (`researcher_effort`) applies from the next question, even during a call, at the selected speed for either model. Choose between GPT-6.2 Sol, at Ultrafast unless changed, or Claude Opus 5.6. The helper finds pictures, sums up conversations and sorts what is added to a task, at low effort: GPT-6.2 Sol, at Fast unless changed. Each model keeps its own speed (`researcher_model`, `researcher_speed_<model>` and the same for `helper`). A busy speed gives way to the next slower one of the same model, never to another model or company. Every model the app uses is named on this page. The box On your phone names the small ear for a spoken “Stop” (`StopModel.kt`), the only model on the phone.
- **Decision model:** OpenAI Decisions API (the model GPT-6 Luna), unless changed, or Gemini Decision 2 (`QuickModel.kt`). It chooses skills and simple moves beside the planner through its company's Decisions API and gets no picture, so choosing it leaves the sharing of the screen as it is. It is saved as `quick_model` and cannot be changed during a call. [More](skills.md#opened-before-the-planner-asks).
- **API key or subscription**: OpenAI's models of the planner, the researcher and the helper can run on the owner's ChatGPT subscription (`ChatGpt.kt`, `ChatGptSignIn.kt`), saved as `openai_on_subscription`. The choice travels with the model: `ChatGpt.running` gives the same planner or model with `KeySlot.CHATGPT`, and from there on nothing asks again. `ChatGpt.body` leaves out what a subscription refuses and calls the speed Fast by its name there, `priority`; the packets for the key stay byte for byte. The voice and the decision model never use it. For the lab: `tools/chatgpt_lab.mjs`.
- **API keys:** a row for every key (`KeySlot.keys`). A key is needed while a chosen model is of that company (`Missing.stands`), else it is optional. OpenAI's is always needed, for the voice. Without Google's a call still starts, and the planner does those requests itself.
- **Final actions:** no model checks them. Every final action the planner marks COMMIT (send, call, post, delete, share, purchase, or a drag that reaches other people or cannot be undone) is announced aloud, with a 1.5 s Stop window, and nothing happens when the warning cannot be spoken.

## How long a lookup can take

The planner chooses a search budget and who should use the result in one `Research` step. With `answer=true`, a supported answer goes straight to the voice or chat. With `answer=false`, the findings come back to the planner for another step, a choice or a final goodbye. A failed search or an empty answer goes back while there is time. A calculation can stand on its own. A web answer needs no citations. Once the voice has started a summary, it reports only a partial answer or a failure. The planner does not answer again.

The chat and answer card leave out citations. The planner gets up to two short web addresses alongside the last answer for follow-ups. In a call it can put a requested link in the chat or open it with Android. In a typed conversation it can reply with the link. If it lacks the address, it can search again.

The planner asks for one search for a quick fact, up to three for standard research and up to six for thorough research. It chooses thorough research when asked or when a mistake could be costly. The researcher gets the limit in words. A key also sends the provider’s tool limit. A ChatGPT subscription leaves that parameter out, so the model can go over the limit. A usable answer still counts.

| Time allowed in seconds | Low | Medium | High |
| --- | ---: | ---: | ---: |
| Quick | 25 | 27 | 29 |
| Standard at Fast or Ultrafast | 60 | 70 | 80 |
| Thorough at Fast or Ultrafast | 70 | 80 | 90 |
| Standard at Regular | 90 | 95 | 100 |
| Thorough at Regular | 100 | 105 | 110 |

A quick lookup can be silent until it ends. Its deadline stays below the call’s 30 seconds without progress. Longer answers report progress as they arrive. Regular speed has taken 58 seconds, so even Low keeps the previous 90 seconds there and 60 at faster speeds. More thinking and more searches get extra time, within the two minutes of an access window. After a lost connection a longer lookup can start its allowance again once. A quick lookup gets only the time left.

## Add a model from an existing provider

1. Add its row, with prices, to `OpenAiProfile` or `ClaudeProfile`, and to `ENGINES` in `tools/compare_engines.py`.
2. To offer it as a planner, add its id to `Engines.suitable`. A model needs one profile at the regular speed (no tier) and one for each other speed the provider accepts.

## Add a researcher or a helper

1. Add a `SearchModel` with its title, prices, speeds and the room a question gets, and put it in the list of its `Job`. An OpenAI model needs nothing else.
2. Another company as the researcher needs its request and a reader that puts its answer into the form of OpenAI's, as `ClaudeSearch.kt` does, and its address and key in `OpenAI.Company`. Limits, sources, holds and the second try after a lost connection are shared. During a call, Sol can send a short first line to the voice as soon as a newline arrives in a final assistant message marked `final_answer`. Claude waits for the full answer. Then run the prepared answers: `am instrument -w -r -e case researchers` with `ResearcherProbe`.

## Add a provider

1. Write one `LineProvider` with its `LineProfile` rows and its `ModelLink`, and create the link in `FasterPlanner.line`. The provider holds what differs: packets, events, prices, refusals, and whether a picture sent ahead saves time. Rules, checks on the answer, recovery and Stop are shared. `ClaudeLine.kt` is the example over ordinary web requests, `OpenAiLine` over a socket. Give `PreparedLine` the provider's packet form, then run the free checks with `tools/faster_planner.py checks --planner <id>`.
2. Add a `KeySlot` for its key and its key check in `DeviceKey.valid`. Setup shows a row for every one of `KeySlot.keys`, and asks for the key once a chosen model needs it. The key's form also belongs in `tools/check_private.py` and `tools/phone_trial.py`, so that one that gets into a commit or an app file is found.
3. Add its models as above, and its host, path, request, usage and reply shape to `tools/compare_engines.py`.

## Add a voice model

1. Write one `VoiceAgent`, as `LiveVoiceAgent` is one, and add its id, name, voices and constructor to `VoiceAgents`. The calls, tasks and warnings around it (`VoiceSession`) stay as they are.
2. With two models Setup needs a list for them again, on the page AI Models. A sample of each voice goes to `assets/voices/<model>/<voice>.m4a`.

## Add a hearing engine

Hearing is one `Ears` adapter (`Engine.kt`). Register it in `Engines.entries` as `Part.EARS` and give it a listening choice in `Engines.candidates`. An on-phone speech model or a cloud streaming voice model would each be one adapter; `Hearing.Final.doubt` stays for an adapter that reads a sentence twice.

## Left on purpose

Keys saved by versions before 1.0 for providers that are gone (`provider-google.bin`, `provider-mac.bin`) and the `live_transcribe` and `mac-engine` preferences stay on an updated phone, unused. Gemini's key of today is therefore `provider-gemini.bin`. So does `listening-test.tsv`, where an old listening test kept its readings.
