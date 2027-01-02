# Engines: what can be swapped and how to add one

The planner comes from OpenAI or Anthropic; hearing is Android's own on-device recognizer. Another provider or a model on a computer of your own can each be added as one adapter, without touching the agent loop.

## What Setup offers

- **Voice:** GPT Live 1.2 is the only voice model (`VoiceAgents`), so Setup has a list for the voice and none for the model. The ids `combined-…` in `Engines.candidates` are older ways to listen: a choice saved by an older version still opens (`Engines.stored`), and lab runs name them.
- **Planner:** one section with three lists. *Model*: GPT-6.2 Sol, GPT-6.3 Astra, Claude Opus 5.6 or Claude Sonnet 5.6 (`Engines.plannerModels()`). *Speed*: the provider's service tiers for that model (`Engines.speeds`): regular, fast and, for Sol only, ultrafast; Claude has the regular one only; each row shows its own prices and what a short lab task cost (`Prices.kt`; see the [price table](costs.md)). *Effort*: low or medium. The pair of model and speed is one `LineProfile` (`OpenAiProfile` or `ClaudeProfile`), saved as `engine_planner`; nothing saved keeps the choice's own planner. Another speed starts with the next request, also during a session; another model starts with the next session.
- **Helper** finds pictures, sums up conversations and sorts what you add while a task is running. It uses GPT-6.2 Sol at low effort. Its speed starts at Fast and is saved independently of the planner in `helper_speed_gpt-6.2-sol`. If a speed is busy the same model tries the next slower speed.
- **Decision model:** OpenAI Decisions API (the model GPT-6 Luna), unless changed, or Gemini Decision 2 (`QuickModel.kt`). It chooses skills and simple moves beside the planner through its company's Decisions API and gets no picture, so choosing it leaves the sharing of the screen as it is. It is saved as `quick_model` and cannot be changed during a call. [More](skills.md#opened-before-the-planner-asks).
- **API key or subscription** lets the OpenAI planner and helper run on your ChatGPT subscription. The choice is saved as `openai_on_subscription`. `ChatGpt.body` leaves out unsupported parameters and sends Fast as `priority`. The voice and the decision model keep using their keys. The lab has a stand-in in `tools/chatgpt_lab.mjs`.
- **API keys:** a row for every key (`KeySlot.keys`). A key is needed while a chosen model is of that company (`Missing.stands`), else it is optional. OpenAI's is always needed, for the voice. Without Google's a call still starts, and the planner does those requests itself.
- **Final actions:** no model checks them. Every final action the planner marks COMMIT (send, call, post, delete, share, purchase or a swipe that cannot be undone) waits for the owner's yes: the voice asks, the decision model reads what was said since the question, and the planner decides where that model is not sure. Silence, a no or a voice that is switched off does nothing. A drag that reaches other people or cannot be undone is never made, because Android can finish it after a Stop: the planner looks for a button or leaves it to the person. The planner also says what such a step does, for example COMMIT_SEND or COMMIT_BUY. The phone takes it from there and never from the name of the button, which can be in any language.

## How the planner searches

Every packet on the connection for the web offers automatic web search. Claude has only this connection, and its rules sent in advance offer the search too. OpenAI's planner has a second one without the search, see below. OpenAI gets low search context. Claude calls its search tool directly. App maps and the decision model have no search tool.

The planner looks up public facts that the phone, apps and conversation lack. It checks facts that may have changed. The rules ask for one search for one fact, up to three normally and up to six for a thorough answer or when mistakes are costly. Independent searches can run together. The key packets set a ceiling of six calls. ChatGPT omits that parameter, so the limit there depends on the instructions.

Search events keep the connection alive and allow up to 90 seconds from the first event. The voice keeps checking in. A new request, Stop or hanging up closes the search. The timing log and the session record include search count, elapsed time and token counts.

With OpenAI an attached web search makes every step slower, by more than a second on a ChatGPT subscription and by about 0.4 seconds with an API key. On a subscription, a connection opened without it also refuses it later. So OpenAI's planner has two connections (`PlannerLine.search`, `LineProfile.searching`). Steps run on one without search. The other is the connection described above. A call opens both, and a typed request opens the one it needs. Only the steps connection gets its rules in advance. Those of the other go with its first question, so an unused one costs nothing. That makes a web question about half a second slower. Stop never waits for what goes in advance.

- The decision model is asked one more yes-or-no question, whether the web comes first. The planner's first question waits for that answer until 0.4 seconds after the request began. Without an answer it goes to the steps connection.
- On the steps connection the planner is told that it cannot search. If it needs a fact from the web, it gives the step `SearchWeb`, which touches and shows nothing, and the app asks the same question on the other connection. That one doesn't know the step, so a question never goes back and forth.
- The search connection answers, or gives the first step together with what it found. The steps connection then goes on in a new conversation with the goal, the steps so far and the finding. What the planner noted before the search goes along but is no part of the saved web answer.
- A final action or a lock never stands in one answer with `SearchWeb`. New words or a corrected request end a search and what was noted for it.

The timing log says which connection is asked next and why (`Planner line asks=search why=quick`).

A plain answer is a `Finish`. If more steps follow, the planner starts a fresh conversation with the cached rules and its short findings. It leaves the retrieved pages behind. The last answer and up to two addresses are available for follow-ups. The owner can ask for a link or use `ShowAnswer` to see the saved answer.

## Add a model from an existing provider

1. Add its row, with prices, to `OpenAiProfile` or `ClaudeProfile`, and to `ENGINES` in `tools/compare_engines.py`.
2. To offer it as a planner, add its id to `Engines.suitable`. A model needs one profile at the regular speed (no tier) and one for each other speed the provider accepts.

## Add a provider

1. Write one `LineProvider` with its `LineProfile` rows and its `ModelLink`, and create the link in `FasterPlanner.line`. The provider holds what differs: packets, events, prices, refusals, and whether a picture sent ahead saves time. Rules, checks on the answer, recovery and Stop are shared. `ClaudeLine.kt` is the example over ordinary web requests, `OpenAiLine` over a socket. Give `PreparedLine` the provider's packet form, then run the free checks with `tools/faster_planner.py checks --planner <id>`.
2. Add a `KeySlot` for its key and its key check in `DeviceKey.valid`. Setup shows a row for every one of `KeySlot.keys`, and asks for the key once a chosen model needs it. The key's form also belongs in `tools/check_private.py` and `tools/phone_trial.py`, so that one that gets into a commit or an app file is found.
3. Add its models as above, and its host, path, request, usage and reply shape to `tools/compare_engines.py`.

## Add a voice model

1. Write one `VoiceAgent`, as `LiveVoiceAgent` is one, and add its id, name, voices and constructor to `VoiceAgents`. The calls, tasks and questions around it (`VoiceSession`) stay as they are.
2. With two models Setup needs a list for them again, on the page AI Models. A sample of each voice goes to `assets/voices/<model>/<voice>.m4a`.

## Add a hearing engine

Hearing is one `Ears` adapter (`Engine.kt`). Register it in `Engines.entries` as `Part.EARS` and give it a listening choice in `Engines.candidates`. An on-phone speech model or a cloud streaming voice model would each be one adapter; `Hearing.Final.doubt` stays for an adapter that reads a sentence twice.

## Left on purpose

Keys saved by versions before 1.0 for providers that are gone (`provider-google.bin`, `provider-mac.bin`) and the `live_transcribe` and `mac-engine` preferences stay on an updated phone, unused. Gemini's key of today is therefore `provider-gemini.bin`. So does `listening-test.tsv`, where an old listening test kept its readings.
