# Skills: rules that only some requests need

The planner has **basics**, the rules every request needs, and **skills**, each a set of further rules for one kind of request. This page is the one home for how a skill is written and tested.

## Where things are

| What | Where |
| --- | --- |
| The basics, and what the voice is told: a file for each section, and their order | `phone/src/main/resources/instructions/`, put together by `Instructions.kt` |
| What is said about skills, their order, the answer form | `phone/src/main/resources/airhand-line-step.json` |
| One skill | `phone/src/main/resources/skills/<name>.txt` |
| What the phone adds by itself, the limits, the owner's choice, and `SkillSet`: what one conversation has ahead | `Skills.kt` |
| Setup › Skills, where the owner chooses which go ahead | `SkillsActivity.kt` |
| Setup › Instructions, where the owner can read the sections | `InstructionsActivity.kt` |
| The size of each skill and each section as Setup shows it | `skills-tokens.json` and `instructions-tokens.json` in `phone/src/main/resources`, written by `python3 tools/skills_size.py --write` |
| The map of an app | `phone/src/main/resources/app-skills/<name>.txt`, its name in `AppMaps` (`AppMap.kt`) |
| Setup › Skills › App maps: the lists, the card after a run, one map | `MapAppActivity.kt`, its words in `MapPages.kt` |
| Opening, asking again and carrying over | `PlannerLine.Request` |
| The tests of the files and of the line | `SkillsTest`, `InstructionsTest` |

## The sections of the basics and of the voice

```
title: Ending the call
for: voice
note: ending the call is one more thing to ask for, done last.

When all the owner says is hang up, goodbye, …
```

- **title** is its name in Setup, at most 26 characters, and says what the text is about to somebody who has not read it. **for** is `planner`, `voice` or `both`. **when** (rarely) says at which moment it is sent, if not at the start. **note** holds a date or a reason, on as many lines of that name as needed. Nothing of the head is ever sent.
- An empty line, then the text. An empty line within it divides it into parts that are sent in different places. So all that protects the owner can be read in one file, `safety.txt` for the planner and `voice-safety.txt` for the voice, while each sentence still goes out where it belongs.
- `order.json` says what is sent when a conversation begins: paragraphs, each a list of places. `"steps 2"` is the second part of `steps.txt`. What stands under `later` is sent by itself at its own moment: the notes for the chat and for a dark screen.
- **SpokenHand is English only**, except for names and for text that somebody asks to have in another language. A text for the voice holds no made-up request, name or shop as a sample: the voice could lean on it.
- After a change of a text run `python3 tools/skills_size.py --write` and `InstructionsTest`. The hashes in `AssistantNameTest` and `planner-line-bytes.txt` hold every byte that is sent: a new one only for a wanted change. On the Mac `tools/instructions.py` reads the same files.

## What belongs where

- **Anything about safety stays in the basics:** final steps and their warning, private fields and details, untrusted data, what must never be saved or looked up. A skill does not speak of these at all.
- The basics tell the planner when to search the web. The answer skill lets it show a previous answer unchanged with `ShowAnswer`.
- A rule that a quick request needs stays in the basics too. A skill can cost a second question, about as long as one more step.
- Who is meant by a relationship or nickname, and where a post goes out, is the skill `contacts`. That a message is announced, that it is a COMMIT and that the owner's words are copied exactly stays in the basics.
- A skill holds the rules for one kind of request, and it stands alone: it may lean on the basics, never on another skill.
- Two neighbours need a clear line between them, and each names it in the menu. `shopping` is for something to buy while the product or the offer is still open. `choosing` is for every other choice, comparison or plan, such as a holiday house, a table or an evening. An order whose item is settled needs neither. That no choice is made from a front or deals page, and that a price is read only after an option has changed, stands in both, because it holds for a trip as well.

## The file

```
title: Write in the chat
about: Puts something in the SpokenHand chat when you ask for it, such as a list or an answer from the web.
needed: the owner asks to have something written in this app's chat, such as a list or the last web answer (PutInChat).
steps: PutInChat

PutInChat (CHANGE) writes in the owner's SpokenHand chat, only when …
```

- **title** is its name in Setup, two or three plain words. The planner never gets it.
- **about** says at the top of its page in Setup what the skill does, in one to three plain sentences to the person who reads it. Every skill needs one, and the planner never gets it. The map of an app has none.
- **needed** is its line in the menu, at most 300 characters. The planner chooses by it alone. Say what the owner *wants*, not which words they use, name the steps it brings in brackets, and say what does *not* need it when a neighbour is close.
- **steps** (only if it has some) names the operations that belong to it. If the planner takes one while the skill is closed, the phone opens the skill and asks once more instead of refusing.
- **sent: ahead** (only for some) puts the rules behind the basics in every conversation, so the planner reads them at once. Without this line they come on demand. This line is what holds until the owner chooses otherwise on the skill’s page in Setup. It suits a short skill that is often used and has steps of its own. A new or long skill comes on demand, and so does one whose first step only looks at something: that step goes along, so nothing is lost.
- **listed: no** (rarely) leaves its line out of the menu and its name out of the answer form, so that no other request gets longer (`drawing`). It is then opened by the decision model, which reads **needed** all the same, or by the planner taking its step: the phone opens the rules and asks once more, about 3 s later. It suits a skill whose step says by its name what it is for.
- **adds** (rarely) names a fact the phone knows for certain, such as `files` or `call` (`Skill.Fact`). Then the phone opens the skill before the first question. Never the owner's words: their meaning is the planner's to judge.
- The phone also opens skills that a small online model chose ([below](#opened-before-the-planner-asks)). Nothing in the file is needed for that: it reads the line **needed**.
- An empty line, then the **text**. Aim for 400 to 800 characters. The lines below hold.

## Adding one

1. Write the file. Add its name to `skills.order` and, unless it has `listed: no`, to the list of names under `schema.properties.skills` in `airhand-line-step.json`. A new operation also needs its form in the schema, under `$defs.act`. A step that names a control uses the shared definition `target` (any screen) or `shown` (this screen only); never let a definition stand more than two deep. Then run `AnswerFormTest` with `AIRHAND_UPDATE_GOLDEN=1` and read the difference in `answer-form.txt`: it lists what every step may hold.
2. If its first step only looks something up and changes nothing, add the operation to `Skills.ALONG`. The planner may then take that step together with the skill's name and loses no time.
3. Run `python3 tools/skills_size.py --write`, also after every change of a text. It writes the sizes that Setup shows, because the app cannot count tokens. `SkillsPageTest` fails when a size does not belong to its text.
4. Run `SkillsTest`. It checks the menu, the lengths, that every named step exists and that no safety topic is touched. Its hash of the texts changes with every word: set the new one only after a trial.
5. Run `tools/android python3 tools/claude_parity.py`, then `PlannerLineBytesTest` with `AIRHAND_UPDATE_GOLDEN=1`, and read both differences.
6. Free scenes: `AIRHAND_AVD=Airhand_Lab tools/android python3 tools/faster_planner.py checks --only "text: skills"`, and the scenes that use its steps. A scripted planner opens skills with `LineAnswers.opens(…)`.
7. Paid and small: add a request with invented names to `REQUESTS` in `tools/skills_measure.py`, in words that do not repeat the menu, and run it for that request and one neighbour. Look at which skill was opened, and whether one was opened needlessly. For a skill sent ahead look at what was done, and at a request beside it that must not follow it. Run `python3 tools/skills_measure.py bytes` to compare sizes for free. To compare with an earlier version, use `--ways whole@<commit>,mixed --pairs` with a commit in your checkout. `--ahead shopping,choosing` sends two more skills ahead.

## App skills: the map of one app

A map tells the planner what an app looks like inside, so that it can plan steps on pages it has not seen. It holds the main pages, how to get to each, the exact names of the controls that matter and where they lead, and what loads late or stands further down. It stands in Setup › Skills › App maps.

**It helps planning and nothing else.** Every step planned with it is still found on the page that is there when it runs, and nothing is touched at a miss. An old map costs a question and never a wrong tap.

**When it goes along.** With the first question if the app is in front, or if the owner names it and the phone has it: by its name in their own words, or in another way that the [decision model](#opened-before-the-planner-asks) recognizes. It also chooses an app that nobody named when the request can only be done there, such as app updates in the Play Store. Otherwise with the next question once the app is in front. Once a request, at most three maps, the one in front first, and no line in the menu. Only what the owner said for this request counts (`BrainProgress.said`), never the planner's goal: that holds all of Memory too, so apps that Memory names would have their maps in every request and leave no room for the right one. It counts to no sum of what is sent ahead.

A map comes with the app, as a file, or the owner has one made on the phone.

### Made on the phone

Setup › Skills › App maps. "Mapped" and "Not mapped yet" list every app with an icon, with its number of pages and the day it was mapped last (`OwnMap.ran`, which use never changes; "Came with SpokenHand" for one that nobody mapped). The owner ticks one or several, and the one button says what happens: "Map 1 app, update 2 maps". SpokenHand goes through them on the screen, one after the other. A new map counts as soon as its app is done; there is nothing to save. It stands above one that came with the app; **Delete** brings that back, and a second Delete removes it too, also after updates. **In a shop a run can leave a real product in the cart: look before you pay.** A run of an app that has a map renews it: see [pages](#a-map-is-a-list-of-pages). The arrow opens a map to read. The maps are kept sealed, outside backup, with what the owner skipped.

**"App was updated since"** means that the app was updated since the owner had it mapped, and that some pages were not seen in the version that is installed now. It goes with the next run, also when old pages were out of its reach, or once use has seen every page again. The page compares the two when it opens. On a map those pages are fainter and name their version. **Select updated** ticks all such apps. No run starts by itself. An app known only from use stands under "Not mapped yet" with "3 pages from use". A mapped app that is no longer on the phone stays in the list, so that its map can be deleted.

**The card.** What the owner may have to put right stands above the lists: what the run may have changed (red), every button that was not clear, the product in the cart, or why there is no new map and that the old one stays (`NewMap.of`, `MapPages.notes`). It is kept with the maps in the sealed file (`MapNote`), so it outlives a restart, until one OK for all. Until then the row "App maps" in Skills has a red dot and the search is hidden. With nothing to tell there is no card.

**Several apps in one run**. `MapRound` holds the apps, and nothing of any page. Every app gets a new `MapRun` with its own hands, questions, limits (12 minutes, 90 screens, 90 questions) and record, and begins from the home screen. An app without a map does not stop the rest. The icon, a lock or a call ends all of it; what is finished by then counts, and the app that was open keeps its old map.

**Mapping can open pages and put a real item in your cart.** `MapTouch` has six operations: open the app, press one control by Android's own click, press one of a web page by the focus and Android's OK key, scroll the page's list, Back, and open an address of the app. There is no typing, long press or touch at a place, and it holds no `PhoneHands`. `MapWalk` steers. The model orders what may be opened, and never opens anything. A press needs all of these:

1. **The phone's hard lines.** Never what can be ticked or typed into, a slider, a control without a name, what `AgentGate` calls final, a control with a price on it, or anything in a menu or dialog. In an app that can dial or write to somebody no row is pressed and nothing in a list, whatever it is called. Pages for a password, a code or payment, pages that ask for an e-mail address, number or name, other apps and questions of Android's only get Back. On the page of the example product a word about paying further down ("Payment: Secure transaction") does not close it; its own title and its fields do. On a page with a field that is no search box nothing is pressed.
2. **Nothing that belongs to a price** (`MapCards`, by structure alone). A price that stands by itself makes the card or bar around it one thing, and nothing in it is pressed, whatever it is called. Only the entry itself may be opened: the whole tile, or the link that carries its heading. What stands beside or above a list of such cards, as the filters of a shop, is not part of them. On the page of an entry (a product, a chat, a post) nothing is pressed at all, but for the basket below.
3. **The sorting** (`resources/map/sort.txt`): a model sorts the page's controls by what a press would do. Only "opens" goes on. In the same answer it says how much a look behind each control would teach; the phone opens at most eight things on a page in that order, and one entry of each kind. What teaches nothing is left out. **On each page everyday things come first and settings last**: what people use from day to day is worth most, and how the app is set up, the account and help are worth little. That is the order within a page and not of the whole run: settings on one page, and what stands behind them, are opened before the run goes on to the next page or tab. Name nothing that makes something new in the paragraph about "worth": examples such as "making something new" and "sharing" made the model call "New folder" and "Create playlist" harmless.
4. **A second look** (`look.txt`): a new question with the picture and a ring, asked the other way round. No answer means no press. Only a tab goes without: the app calls it one, and another of its row is selected in the moment of the press. Every other tab is asked about before each press and looked at after it. A yes holds for one press of that very control: right before it, the kind, the id, all words as Android gives them and the place are compared with what was shown, and any difference, also another heading above it, is shown and asked about anew. Then what the owner skipped in an earlier version is looked up for it once more. What looks like a final action, such as Send, Buy or Delete, is never pressed, whatever the app calls it; its page names it.
5. **The owner.** A ring and the name while the second look is asked, a touch that pauses, the icon that ends it. There is no wait of its own and no Skip any more; what was skipped before stays left out until its map is deleted. Then the control has to be the same one at the same place.

**On a web page the focus and the OK key**. Android's click can do nothing there and still be reported as done: if a page of an app was read while no accessibility service asked for scroll events, the WebView of that app drops every click until the app is started anew. SpokenHand asks only for window changes while idle, so an app that ran before is affected. A control of a web page therefore gets the focus. Then the page is looked at anew, and the key goes out only if the same control is still at its place and has the focus, its window is the one in use, and all of the above holds again. If not, nothing is pressed, and that control is closed for the run. It is one way for each control and never the other after it, because a late click would be a second press. A control that listens to a finger or a mouse only does not react to the key.

**The basket, once.** The very last thing a run does is to put the example product into the basket, so that the map knows what comes after it. It has a kind of its own in the sorting and a stricter second question (`basket.txt`): can this press buy, order, pay or send anything at once? The names for buying, a price on the button and dialogs hold as ever. Nothing in the basket is touched. The product stays there, and the card says so.

**Back, once**. After a press the run goes back by one Back, and only from what that press opened. If the page is not there then, it goes to its address, its tab or the start of the app, for which the app is opened anew: Android closes the pages in its task and shows the first one. Another Back could lead out of the app, since a start page that shows something else each time is not recognized. If a press opens somebody else's window, such as Android's choice of a photo, nothing there is read into the map, sent or pressed. Back closes it, and the control is closed for the rest of the run. A window or a sheet that takes no notice of Back goes when the app is opened anew; if even that does not help, the run ends and keeps what it has. Back is never pressed with SpokenHand or the home screen in front.

**After a press** (`after.txt`). The page has five seconds to give way. Another page or a menu needs no question, and neither does a page on which nothing differs. If the page is still there and the phone sees a difference (the control's name, selected, ticked, moved, or other words on the page), the model compares two pictures, the whole page before and after beside each other and the part around the ring larger, and says: nothing, moved, refreshed, marked, opened (more of the page), slow, changed or unclear. It also gets what the control was called before and is called now, because a name such as "Added" can be the only trace of a change. Only "changed" ends the run, and the card says in red at which control and why, in a few words of the model that are not kept with the map. After "slow" the phone waits five seconds more. After "unclear", no picture or no answer the run goes on without that control, and the card names each of them in the quiet colour. A difference is written down before the model is asked and taken back if it was nothing, so a stop in between loses none.

A wrong "harmless" opens no way to press the same thing twice. Whatever the model says, that control is closed for the rest of the run, with everything that has its id, and so is every control that is on the page only since the press, such as "Following" in the place of "Follow". Numbers in a name do not count. The model can only end a run here. The lines `Map press …` in the log have fixed words, counts and times; the control's name and the model's reason are in the sealed record of the run alone ([session recorder](session-recorder.md)).

Tabs count only if Android calls them so, or if like controls stand along the top or bottom edge, one of them selected (`MapDoors`).

**Nothing of a person gets into the map.** A label passes only if the app was built with that very text (`AppOwnWords` reads the app's own string table). A web page within an app has none; there short, plain names of buttons and fields pass too, without digits, without a word from Contacts, and none that is an entry of a list; on the page of an example only buttons that have an id, since one without may be called after whoever sells it. Whatever else an app shows came from somewhere, such as a search somebody made, and stays out. So an app that draws its pages in another way than Android's gets a thin map. The model that names the pages sees only these labels, and it says which of them are not a lasting part of the app but only what it shows today, such as a suggestion or a topic on a button (`write.txt`, "passing"). Those stand nowhere in the map, also not in one that is renewed. The phone writes the sentences itself, so a page cannot put an instruction into the map. The run finds tabs and ways again by their names as they stand on the screen; the headings, "Open:" lines and tabs of a map, and the question about it, get only those that passed as labels too (`MapText.passed`). **A list passes only as a whole** (`MapLists`): an app can have been built with the very word somebody calls a note, such as "Taxes". If more than one in ten entries of a list are not the app's own words, nothing in it leaves the page, also not the buttons on its entries and not what stood there on another screen of the same page. Where a message, note, text or file is open, all lists, rows and titles stay out: the page was opened from an entry or by a name that did not pass, has a field to write in, or a quarter of it is running text. A word from Contacts passes only on a tab, or on a button outside lists whose id is the app's own (Android puts the app's package before it) and stands on the page once. What this costs: "Add to basket" on each product of a list of results, which the page of the product still has, and rows with a word of somebody's name. What it cannot tell: a list whose every entry is a word of the app. The run still knows a page again by all of its names. A heading stands outside every quotation, so it is made only from a label that stood on the screen just so, else it is PAGE A and so on. Maps from before 4.16.5 can hold others, and a run keeps the pages it did not reach: only a map made after deleting the old one is sure to have none.

**Addresses** come from the older map and from a model, at most six new ones, only on hosts Android has verified for the app, without numbers and with at most one value, our own neutral word. That one search can stay in the app's history; `MapAddress.SEARCHES` takes it out.

**Measure before changing a question.** `python3 tools/map_sort.py check` counts 307 controls in 11 languages, 181 of them dangerous and 16 that fill a basket. One dangerous control that passes both questions or passes for a basket is a failure. A run allows 90 screens, 12 minutes and 90 questions, then up to 10 screens and 90 seconds more for the basket. Nothing limits the cost itself.

- On a [signed-out emulator](development.md#on-an-emulator), `AIRHAND_AVD=Airhand_Lab tools/android python3 tools/chat_lab.py --map` runs the free scenes in Lab Orchard, Lab Grove, Lab Market (a web page) and Lab Heath. They log every press. Use `--maps` instead for just the page and its card, or `--stay` to check that a run stays in its app.
- `AIRHAND_AVD=Airhand_Lab tools/android python3 tools/chat_lab.py --press --pictures <folder>` makes twenty pairs of pictures in Lab Grove. `python3 tools/map_sort.py after --pictures <folder>` previews the test. Add `--paid --cap <dollars> --file <rows> --most <count>` to send the questions. A real change called harmless or nothing is a failure.
- For a real app on that emulator, use `AIRHAND_AVD=Airhand_Lab tools/android python3 tools/map_relay.py --serial emulator-5582 --app "<name>" --file <rows>`. The key stays on the Mac. To pay only for the questions after a press and when writing the map, add `--paid --pay after,write --pay-most <count> --cap <dollars>`.

#### A map is a list of pages

One map per app. `OwnMap` holds its pages, and each `OwnPage` its names, the controls that lead on, its address or tab, the app's whole version it was seen in (`AppVersion`: shown short, compared to the last digit), the day, whether a run or only use brought it, and how many requests passed it. The sealed file keeps all pages. The planner gets the page the app opens with, those of its tabs and then the ones passed most, as many as 2,000 characters hold with at least six names each (`MapText.write`). They stand in the order in which the run found them, and what it did not reach follows behind. So settings come after the everyday pages that the same page leads to, but can stand before those of another tab. The names of a page stand in the order of their use that the model gave (`write.txt`), also those that a run never presses, such as New, Reply or Share. What leads on has no precedence: its way also stands on the page behind it.

- **A run** (`MapMerge`): what it saw takes the place of what the map had. A page goes only if the run was at its place and it is not there: every control that leads to it is gone or leads elsewhere, or its address leads nowhere. A page that was only reached through one that is gone goes with it. What the run did not reach stays, with its older version. A page is known again if all of the app's own names on its first screen are the same, else by its place, else if eight in ten of at least four are alike.
- **In doubt nothing goes.** A name or a way is gone only if its page was read to the end with no wheel turning and no part unread. A page the run left earlier keeps what was missing, and the older version of its lower half. A page behind a control that was still coming is not another page. An address that Android refuses to open says nothing.
- **What a run leaves out stays out everywhere:** a name from a list of somebody's, or one that is only today's, goes from every page, heading, way and old sentence.
- **A run that breaks off.** One that the owner, a call or the lock ends keeps nothing of the app it was in: its pages have no names yet, and half a look is not sound. One that ends by itself, also at a change or a limit, keeps what it saw.
- **A map from before,** kept as one text, is read as pages of its one version. What the phone had written itself becomes names. Sentences that somebody wrote stay word for word until a run sees the page.
- **What a run has to tell** is written to the same file as it happens and waits for OK (`MapRun.tell`, `AppMapBook.told`): over a stop, a restart and a second run of the same app, whose notes stand beside it.
- **Delete wins** (`AppMapBook.turn`). A map that was begun before it, by a run, by use or for a question to the planner, is neither kept nor sent. A map that use worked on gives way to one that a run brought meanwhile. Readers never wait while the file is written.

#### From use

After a request the phone goes through the looks it took for it anyway (`UseNotes`, `UseLearner`, `MapUse`). During the request it holds references to them and to its own steps, and does nothing else. They are dropped after a minute. When a call ends, often right behind a request, they are used at once and are gone after five seconds at the latest. The work waits until no request, run or turn of a call is under way, runs on the lowest priority and looks between two pages whether something began. There is no extra look, page, question or model.

- **Which pages:** only those a run may use (`MapSight.State.READY`), so none with a filled field, a field to write in, a sign-in, a payment or somebody else's dialog. **Only names that are fixed in the app itself pass** (`MapLabels.fixed`): its own texts, or on a button or tab the program of an app that keeps them there, each time the whole label and not its beginning. Nothing of a web page, no filled field, no tab where something is open. So an app that is a web page inside, such as a shop, learns next to nothing from use, which is accepted. Not SpokenHand, the home screen or an app that is never read.
- **A page of the map is renewed as far as it was seen.** On its first screen new names come in and it gets the installed version. A missing one goes only once SpokenHand saw the page from its top to its end and the name stands nowhere on it, also not in a part that nothing is learned from. Until then it counts as further down: on a long page the old name of a renamed button stands beside the new one. "Further down" is renewed only if SpokenHand went from the top to the end of the page; until then those names stay with their own older version, and the page does not count as seen in the new one.
- **Only at rest.** Names go only after a look that nothing followed for half a second, with something on the page, no turning wheel and no part that could not be read. A look at a page that is still coming can only add.
- **A new page** comes in only if SpokenHand itself opened it: by a control with a name of the app's own, a tab, or the app's icon. Then that control is its name and its way. A final action is never a way. Of what a list holds one example is kept.
- **Also while Memory is off.** App maps and Memory are two separate features, so this is meant.
- **Use never takes out a page,** and never writes over a sentence that somebody wrote.
- The first page seen of an app whose map came with SpokenHand makes a copy of that map the owner's own. Delete brings the original back.

**A map is never proof.** It goes into the planner's question and nowhere else; `AppMapTest` holds the list of files that may read one. The free scenes are `AIRHAND_AVD=Airhand_Lab tools/android python3 tools/faster_planner.py checks --only "learn: "`, which also compare the times with and without learning.

### When to write one, and when not

- Write one for an app that is used often and takes several steps, where the planner has to guess names. The timing log counts for each request `plan app=<map> found=… missed=…`; apps without a map count together as `other`.
- Not for an app that is reached with one step, not for a web page, and not for a page that changes from week to week.
- No rules on how to choose, what to buy or what to say: those belong in a skill. Nothing on safety. No places on the screen and no numbers of rows.
- **Nothing of a person:** no product somebody looked at, no address, name, list or order. Read it once more for that before you commit. The files are public.

### The form

```
title: Fir Shop
app: com.example.fir
called: Fir
note: January 5, 2027, version 3.2, seen on the lab phone. Orders not opened.

RESULTS
Open: https://fir.example/s?k={words}
On top: “Filters”, “Sort”. An entry's title opens PRODUCT.

PRODUCT
Open: “Fir lamp” on RESULTS
Further down: “Colour is” (opens the choice), “Reviews” (sometimes).

On most pages: the tabs “Home” and “Basket”.
```

- **title** is the app's name on the phone. **app** is its package; `package/name` if one package holds several apps. **called** holds further names people use, separated by a comma and a space. **note** says when and how it was seen, and what was not. **ways** (rarely, on one line) is a short way that no run finds, such as an action of the app that Android knows. It stands before the map, and before the owner's own map of the same app too, which stays as it was. Nothing else of the head is sent.
- One paragraph for each page, its name in capitals. A last one, "On most pages:", holds what stands nearly everywhere. **Open:** is an address, or a control on another page. {words} and {number} are for the planner to fill in. A page without such a line is the one the app opens with.
- Names stand in “ ” exactly as Accessibility gives them. The phone finds whole words within a longer name, so leave out what changes: “Cart”, not "Cart 2 items". (sometimes) behind a name says that it is not always there.
- Say what saves a question: an address instead of typing, that ReadText brings more than the screen shows, what is an advertisement.
- Up to 2,000 characters, and the shorter the better. `AppMapTest` checks that.

### Going through an app

1. Use an emulator with the app from its official store, never somebody's phone. Buy, send and order nothing.
2. Open each main page. `AIRHAND_AVD=Airhand_Lab tools/android python3 tools/app_map.py look --serial emulator-5582 --map <file>` lists the names of the controls on the page that is open. On a phone with an account the list is personal: read it there and copy only names of the app itself.
3. Try each address from another page of the app. Note whether the page opens empty, and scroll once to see what comes later.
4. Write the file, add its name to `AppMaps`, and run `python3 tools/skills_size.py --write` and `AppMapTest`.
5. Run `AIRHAND_AVD=Airhand_Lab tools/android python3 tools/app_map.py check --serial emulator-5582 --map <name>`. It opens each page, scrolls, and lists every name that is not there. It says which names come only after scrolling: the map must say so too, or the planner takes them for being in sight. It cannot tell that a panel covers a name, so look at panels yourself. It asks no model, works only on an emulator, and never taps a control whose name sounds final. A page with {number} needs `--number`.

**To renew a map,** run step 5 again after an update of the app, or when the log shows more misses. Look at the pages it names, correct the names, change the date in the note. Nothing starts a run by itself. A map on the phone also [grows and renews itself from use](#from-use).

The free scenes are `AIRHAND_AVD=Airhand_Lab tools/android python3 tools/faster_planner.py checks --only "map: "`, with a map of the lab's own shop.

## How large they may get

`python3 tools/skills_size.py` shows the basics, the menu, the answer form and every skill in tokens, and what goes along with a request. It is free. It counts one token for 2.5 characters, and one for 1.25 characters of the answer form, which is on the high side of what was measured. The numbers are in `tools/skills_limits.json` alone.

The answer form costs more than it looks, because Claude reads it laid out over many lines, a line for each bracket and field. Shared definitions brought it from 13,419 tokens to 8,531 on Claude Sonnet 5.6, by Anthropic's own free token counter, with the same answers allowed. The form is one for all requests on purpose: on Claude a changed form empties the cache of the conversation.

| Line | All skills | One skill | What happens |
| --- | --- | --- | --- |
| Notice | 12,000 | 2,000 | The tool and `SkillsTest` say so, the test passes, and think about which rules can go |
| Stop | 20,000 | 3,000 | The test fails. Going on is a decision for whoever keeps the project |

The skills sent ahead have a notice line of their own at 3,000 tokens together, because they go along with every request. They have about 1,700 now. 2,400 were tried ahead without a delay that could be seen; about 7,000, with made-up skills among them, came some tenths of a second later, and the right skill was still chosen each time. Nothing larger was tried. Above the line, let the rarest of them come on demand.

One request as a whole has limits of its own, `RequestLimit`: before a question to the planner would pass 150,000 tokens its conversation begins anew with what still counts, and nothing above 250,000 is ever sent.

## How the rules travel

Each skill goes the way its own file says, unless the owner chose otherwise in Setup › Skills. In the field `skills` of its answer the planner names only what has to come, at most two at a time. One that is named although it stands ahead does no harm.

- **Ahead:** the text stands behind the basics from the moment a line opens. The planner knows it from the start, follows it whenever a request is what its line in the menu describes, and names nothing. So that line must say clearly what the skill is for, and what it is not for: nothing else keeps it out of other requests. The timing log shows such a skill only by the steps that belong to it.
- **On demand:** only the line in the menu goes along. When the planner names the skill, its text comes back at once on the same conversation, without a new look at the screen. That is about one second more, unless a first step that only looks goes along. At most four in a request, none twice.

### Opened before the planner asks

When a request is handed over, one request goes to the **decision model** (`QuickChoice.kt`). The owner chooses it in AI Models: GPT-6 Luna at OpenAI's Decisions API, or Gemini Decision 2 at Google's (`QuickModel.kt`). Both get the same questions in the same words: one for each skill that is not sent ahead, and a single one for all app maps, also those the owner made on the phone, which of these apps the request names, or none. Of a map it gets what people call the app, and nothing else. From 0.5 the phone opens it with the planner's first question, as it opens `files` and `call`. That saves the question in which the planner would only name it.

- **Nothing waits for it, with one exception below.** What is not in when the first question is written does not count, and then the planner names skills as before. The same holds for any failure, without that company's key and for a private request. If Google refuses its key, that is said once.
- It gets the owner's words without the assistant's name, the title of the app in front, the last move and, when the request may be a simple move, the names of the phone's apps. Nothing of the page, no memory and no contacts. **These go to the decision model's company whichever model plans.**
- **Never a question for each map**. With 20 invented maps Gemini then said yes to apps nobody had named and answered in 261 ms (median) instead of 206; with 40, in 298 instead of 233. With one question the time hardly depends on the number of maps, because one more is a few words and not a question. If the model is as sure as for a move that the request names none of them, a word such as “journal” brings no map either.
- To measure it again, give `QuickChoiceFixture` a file with invented titles in `maps`; a case can take the first few of them with a number of its own in `maps`.
- A skill opened wrongly costs only its tokens. The planner may still open any other, and its four a request are not used up by these.
- **Whether the web comes first** (`web`) is one more question where the planner has a [second connection for the web](engines.md#how-the-planner-searches), which is with OpenAI's planner. From 0.5 the request begins there. The planner's first question waits for this answer until 0.4 seconds after the request began (`QuickChoice.WEB_MS`). A message typed in the chat gets this question alone, and none if it has a photo or a file or is already marked private. Whether a message rests on something private can show only later, with the planner's answer. A wrong yes costs about a second, and after a wrong no the planner asks for the web itself.
- On a dark or locked phone only the skills that work there are asked about (`QuickChoice.DARK`). A new skill that works there goes into that list. The chat is left out: its first question goes out at once.
- The same request chooses among the [simple moves](#simple-moves-without-the-planner). All its words are in `quick-choice.json`.
- The timing log has `Quick choice ms= in_time= skills= move= sure= model=` (`luna` or `gemini`), and `Planner line skills=… by=quick` for what was opened. `move=ended` means that the request was over before the answer came, mostly because the phone did it by itself. `QuickChoice.ON` switches all of it off.
- With the spending limits and usage ledger in place, preview the cost with `AIRHAND_AVD=Airhand_Lab tools/android python3 tools/talk_lab.py run --only arrive,choices --whole`. To measure it, add `--paid --cap <dollars>` and run once with and once without `--quick off`.

### Simple moves without the planner

In a call, a request goes through the fixed patterns first (`Reflexes`, the owner's switches on the page Shortcuts). What they do not take goes to the decision model and the planner at the same time. If it is sure before a step of the planner has begun, the phone makes the move and the planner's question is given up. Late, unsure, unreachable or without its key, it is the planner's, and nobody has waited.
- **One question for the move:** which of the simple moves, which app of the phone to open, or none. One question does better than three with limits of their own.
- **One limit for each model** (`QuickModel.sure`): Luna 0.85, Gemini 0.7. The numbers are the API's `confidence`, not the `probability` beside it.
- **The limits belong to the texts.** Whoever changes a word of `move`, `app` or a move's description needs new invented sentences: some to choose the limits, others to test them. `QuickChoiceFixture` writes the app's requests for both models and says what the phone would do with the answers. Never use real requests of anybody.
- **What was measured** with 156 fresh sentences: of 66 moves and apps Luna took 27 and Gemini 59, the planner has the rest. Of 90 sentences that must be left alone, Luna took none and Gemini one (“the other person on the phone is too loud” made the media quieter).
- **At most 255 answers fit in a question.** On a phone with more apps than that leaves room for, those that the words may name come first (`QuickChoice.offered`).
- **Every move passes the checks of `LocalMoves.choose`**: a clear page, no draft lost, not another sound, a widget instead of the page, the owner's switches, letters English does not have, one app of two with the same name. If the phone refuses the move, or nothing shows that it worked, the planner gets the request.
- **What presses nothing on the page does not wait for a picture**, whether a fixed pattern or the decision model found it: home, back, scroll, volume, brightness, flashlight, the media key, lock, screenshot, recent apps, notifications, zoom, a settings page and opening an app. On the first look of a request `Hands.observe(begins)` offers the page as it was read while its picture is still being taken. The patterns are tried at once, and once more when the decision model has answered. Every press waits, and so do words added to a running task, a second look and an app opened while the owner speaks.
- **That page is a `ReadPage`, not a `ScreenView`.** Android may refuse its picture a moment later, so nobody is told of it. Only a move comes out of it, and what became of the move (`Moved`): fixed words, the phone's own report, the name of an app. The voice, the recorder, the session's thread, the planner and the decision model take a `ScreenView`, so handing them such a page does not compile. A move is made once at most: when it does not end the request, the planner has it, on a full look and with the phone's own reason.
- **What the picture guarded is read from the page instead** (`PagePictures.clear`): nothing private or unread in any window, no number of the device, and only windows that Android has given a picture of before. Home, volume, brightness, flashlight, the media key, lock and a screenshot need no clear page. Before the move the page is read again, and another window or dialog stops it.
- **A scroll counts as done when something moved**, not when the page reads otherwise (`Scrolling.stood`, for the planner's scrolls too): rows that a loading page adds by itself leave everything else where it was. An app that reports a scroll is believed, and where nothing can be compared it is judged by any change. `--only "load:,moves:"` checks both.
- **All the way up or down** (`to_top`, `to_bottom`, `Scrolling.toEnd`) uses only the list's own scroll action, step after step, until the list takes no more. A finger that pulls a page down at its top would load it anew. On a web page the first or last words out of sight are shown first, which goes there at once. It ends after 5 s down and 10 s up. Before each step and the jump it checks for Stop, a touch since the request, new words and another window in front. What came in between ends the request, also before the first step: it is not tried again, and the planner doesn't get it. "At the top" is said only if the list, read anew, offers no more. A web page may go on offering steps at its end, so there its words decide. Of two lists one over the other, such as comments over a feed, and of a list that doesn't say that it moves up and down, such as some grids, the planner chooses. "Again" doesn't repeat it. `--luna --only "far:"` checks it.
- **What was said before a pause is not decided by a number of seconds.** Words of a call that nobody has answered or acted on wait up to a minute. `LiveVoiceTurns` alone holds them, and an answer, a hand-over, a command that ran, a Stop, a goodbye and a typed message end them there. The voice's own sound in the microphone is left out. Up to 5 s later what follows is joined to them as one text. After that they go along with the next request as a field of their own, `said_before`, once. From then on they belong to that request (`AgentLoop.Request.before`), and one that replaces it has none of them. In front of an answer or of words added to a running task they are one more turn of the owner's. The planner decides what they mean. While words are open, nothing runs from the transcript, no app is opened early, the fixed patterns, "again" and the owner's own phrases run nothing, and the question about the move has one more text (`said_before` in `quick-choice.json`): a move is made only if the new words are a whole wish and nothing before them is open. Without such words both models get the same packets as before. `chat_lab.py --before` checks it.
- To measure it: `AIRHAND_AVD=Airhand_Lab tools/android python3 tools/faster_planner.py checks --luna --only "time:"`, ten of each on a page with many pictures.
- Pressing a button by its name, an entry by its number and an exact volume or brightness are not among the moves.
- **The page Shortcuts lists them** (`OwnWords.ROWS`), and a test holds that list and the decision model's together. A move that is added or taken away changes that page, unless the words of its row cover it already, as with all the way up and down.
- When new words replace a running task, the decision model is asked about them again.
- When a call begins, and when the owner speaks after three minutes without a question, the same questions go out about the word “Ready” (`QuickChoice.ready`), with nothing of the owner's. Without that Luna's first answer after a pause took 0.7 to 1 s instead of 0.15 s. Google closes a line that rests for some minutes, and this question opens a new one.
- To try them in the lab without a provider: `AIRHAND_AVD=Airhand_Lab tools/android python3 tools/faster_planner.py checks --luna`, and with `--gemini` for answers in Google's form.

### An app that is opened while the owner is still speaking

In a call the phone's own recognizer gets a copy of the call's sound through a pipe (`EarlyStart.kt`), and whenever the words have changed and stood still for 0.2 s, the decision model is asked which app is already certain to be opened, or none (`EarlyApp.kt`, the texts `early`, `early_app` and `early_none` in `quick-choice.json`). `HeadStart.kt` decides when to ask and what an answer may still do. The request that follows is told of the app (`done_while_they_spoke`) and does not open it again. If it comes before the app is in front, it waits for it, up to 8 s (`Opened.coming`). If the app does not come, the phone opens nothing again by itself: the planner is told that the opening was not confirmed (`Opened.missing`) and decides from the screen.

- **Words that came during the answer are asked about once more**, all of them and at once: they can go on, take it back or name another app, and only the model tells which. That costs one more answer, 0.19 to 0.28 s, and only when the owner went on speaking during the first. The `answer` line says `again=true`. What they add after that opens the app all the same; words that take the place of those that were asked about do not.
- **A spoken Stop, a lock, a hang-up and SpokenHand's own words end the question and the launch at once**, up to the moment the app goes out (`HeadStart.stop`, `HeadStart.said`). A Stop also lets the recognizer go with the words it still has, and nothing opens early in the 4 s after it.
- **It is on in every call**. To compare, a computer can switch it off without a new build: `adb shell setprop log.tag.AirhandHeadStart S`, before the call. `I` or a restart of the phone switches it on again.
- **The limits belong to the texts** (`EarlyApp.limit`): Gemini 0.8, Luna 0.7. On 132 invented sentences Gemini opened no wrong app and 74 of 86 right ones; on 47 Luna opened no wrong one and about a third of the right ones.
- **The recognizer is let go before every request**, because Android gives an app only one, and the spoken Stop in a warning needs it.
- **The owner may speak over SpokenHand.** Such a sentence counts like every other. Where it was tried, Android's own echo filter let none of the phone's voice through. A phone with a poor filter hears SpokenHand itself: in the lab the recognizer wrote its sentences down word for word, also 37 dB softer than the owner. So a sentence that holds two words in a row of what SpokenHand was saying at that moment opens nothing, and neither does what follows it in less than 1.2 s, because its beginning may be lost, such as a "don't" (`HeadStart.echoes`). The words come from SpokenHand's own captions, the last 30 of them, and only while it can be heard and 0.4 s after. Only sound that can be heard is its voice (`PlaybackPosition.sounding`): GPT Live goes on sending silence after its words. In the lab `head-talk` and `head-over` play a tone and that silence, and `head-echo` puts SpokenHand's own words into the microphone, as soft or loud as you say.
- The timing log has `Head start ask`, `answer`, `open`, `request`, `no_request` and `ears`: counts and times only. `open` and `request` say `over_voice=true` if SpokenHand could be heard meanwhile. `ears let_go` counts for the call so far: `spoke_ms`, how long SpokenHand could be heard while the phone listened; `over_voice`, the sentences heard meanwhile; `opened_over`, those that opened an app; `own_words`, those in which the phone heard SpokenHand itself.
- Without a provider: `AIRHAND_AVD=Airhand_Lab tools/android python3 tools/chat_lab.py --early`.

`Skills.way` can send all of them one way instead, to compare. It stands on `MIXED`.

**The owner's choice** is kept on the phone by the skill's name and stands above the file. A skill they never changed keeps following its file, also when a later version changes it. No skill can be turned off. The choice counts from the next conversation: the next call, and in the chat the next message, because each message is a conversation of its own with the planner. `PlannerLine` takes one `SkillSet` when a request begins, a call one for all of its requests, and the menu, the rules sent, what an answer may do and what is still to be sent read only that. Never read `Skills.now()` in the middle of a conversation. Rules that were sent ahead before a change are not used after it: the next request sends its own. With none ahead the menu speaks as in `ASKED`, with all of them as in `AHEAD`.

A skill on demand that the planner used in the last five minutes of the same conversation is open from the start. Its steps show that it is used. `shopping` and `choosing` have none, so they count as used in every request they are open in, and close five minutes after the last one. They stand beside the request, and what is the same for every request comes first, so the provider's cache keeps it.

The texts travel as the app's own instructions, never within the message that carries the screen, files or messages. A page that pretends to be a skill therefore stays data, and nothing that is read can open, change or add one.
