# Changes

Newest first.

## Unreleased

- In English, SpokenHand now asks before a message, a call, a purchase or anything else that is final, as it already does in Vietnamese: "Shall I send Anna: 'I'm running late'?" It is done only when you say yes, in your own words, and then you hear only "Sent." Say nothing, no or something unclear, and nothing is sent: everything stays ready on the screen. Say "yes, but fifteen minutes", and it changes the message and asks again. Until now such steps were announced and done unless you said "Stop" within 1.5 seconds. "Stop" still stops at any time.
- To understand your answer, the decision model you chose in AI Models now also gets whom or what the step is for, what you and the voice say about it, and the words of the message when they are read out. Setup and the privacy page say so.
- A swipe that is final, such as one that deletes a mail, is asked about too. After your yes it is made only if the page is still the same. In Vietnamese you had to make it yourself until now. A spot in a picture without a button stays yours to tap, now in English too.
- The small model on the phone that listened for "Stop" during an announcement is gone. SpokenHand takes about 34 MB less space on your phone.
- Everything you hear in a call now comes from the voice model. The phone's own voice, which announced a last step when the voice model could not, is gone, and so is the check of each announcement. So no speech setting of the phone matters for it any more.
- While a last step goes out, "Stop" or "Cancel" by itself stops it, as at any other time. What a longer sentence means is for the voice model to say. The floating icon stops it at once.
- A request can turn out to rest on something you saved about yourself only after it began. From then on your answer to a question is read by the planner alone and no longer goes to the decision model.
- "Continue" after a message was sent is an ordinary request again.
- When mapping an app, SpokenHand uses the page and its picture to decide which buttons to open, even when their names are in another language.
- Even on an English phone, SpokenHand now recognizes Vietnamese labels for passwords, codes and card details. It skips those fields when reading or typing and hides them in pictures.

## 4.32.0 — January 1, 2027

- In Vietnamese, one short confirmation after your yes, and sooner. As soon as SpokenHand has sent the message, placed the order or deleted something, you hear only that, such as "Đã gửi rồi.", about three seconds earlier than before. It no longer says first that it is about to do it, and no longer repeats the name and the message. If the app then reports a problem, or there is more to tell, you hear that too. After a plain no you hear once that nothing was done. In English nothing changes.
- SpokenHand no longer guesses from the English name of a button whether a last step sends a message, calls, pays, posts or deletes. The planner, which reads the whole page, says it. So the announcement, the question before a last step and the answer to a late "Stop" fit in apps in any language, and money sent with a button called "Send" is not taken for a message.
- SpokenHand can find more unlabeled buttons, swipe across buttons in any language and take another look when the typing field changes.
- When you say "yes" to a question or "Continue" after a "Stop", SpokenHand taps only the button it told you about, also when that button has no name. If another one has taken its place, nothing is tapped. "Stop" during the announcement of a swipe or a drag is no longer reported as a failure.

## 4.31.0 — January 1, 2027

- In Vietnamese, and in every language that is added later, SpokenHand now asks before a message, a call, a purchase or anything else that is final: whom or what it is for, and what the message says. It is done only when you say yes, in your own words. If you say nothing, no or something unclear, nothing is sent and everything stays ready on the screen. Say "yes, but fifteen minutes", and it changes the message and asks again. Until now you had to make the last tap yourself. In English nothing changes: such steps are announced, and "Stop" still stops them.
- In Setup › Calls, Language now comes second, right below "Assistant's name".

## 4.30.0 — January 1, 2027

- SpokenHand can tap a button while it is still planning the rest of your request. If several buttons on a new page match the same name, it takes another look before choosing.
- Holding the power button starts a call, from any app while the phone is unlocked. Setup › Calls now has a card for it, "Power button": tap "Set up" and choose SpokenHand as your assistant. The card shows when that is done, and a tap there lets you change it. The row "Default assistant" in Permissions is gone, because the card does the same.
- The language of the assistant is now chosen in Setup › Calls, in a card below "Power button". It has the download for typing by voice and the words that stop the assistant or end a call, as before. The page Language is gone.
- In Setup, Calls moves up to the second place, right below AI Models.

## 4.29.0 — January 1, 2027

- Setup has a new page, Language. Choose what the assistant speaks and understands: English as before, or Tiếng Việt as the first of more languages. The page shows the words that stop the assistant and the ones that end a call. "Stop", "Cancel" and "Bye" work in every language. SpokenHand's own pages stay in English, and your phone has to be set to English too.
- In Vietnamese you can talk, ask, search the web, open apps, scroll and have things looked up or filled in. For messages, calls, purchases and everything else that is final, SpokenHand gets everything ready and leaves the last tap to you, because it can't announce such steps in Vietnamese yet.
- If your phone still needs to download its speech recognition for the language, the page says so and starts Android's own download.
- When you import memories, those that name a password, a code or a card number stay out in the chosen language too, not only in English.

## 4.28.2 — January 1, 2027

- Say "pause the video" or "play it", and SpokenHand now notices that it worked when the player reports it a moment late, as videos on web pages do. Before, it could say that it couldn't confirm the change, or start the video again.
- When the planner pauses or plays something, it now uses the player of the app in front and hears whether that worked.
- "Next" in a photo viewer works at once again and again, also when all photos carry the same words, such as the same author and date. Before, SpokenHand thought that nothing had happened and tried once more.

## 4.28.1 — January 1, 2027

- "Scroll all the way up" goes on until the top, also on a very long page. Before, it gave up after ten seconds. It is faster too, and if something stops it earlier, SpokenHand says plainly that it has stopped.
- Scrolling up or down works at once in apps that report a page and its feed as two lists of the same size.
- "Check for app updates" takes fewer steps: SpokenHand opens the right page of the Play Store directly and has it look for updates again, so the answer isn't hours old. This also works if you had your own map made of the Play Store; your map stays as it is.
- If you say more while SpokenHand is reading a page, it keeps what it has read and goes on from there.
- In a call you can think for up to eight seconds in the middle of a sentence, and SpokenHand still hears it as one request.
- "Zoom out again" and "a bit more" after a zoom work at once, as they do after a scroll.
- SpokenHand now uses the map of an app from the start when your request can only be done there, even if you don't name the app.
- If the voice keeps talking after announcing a message, call or other final action, you now get 1.5 seconds to say “Stop” after it finishes. The countdown starts at most four seconds after the announcement. You can still stop the action while the voice is speaking.

## 4.28.0 — January 1, 2027

- With OpenAI’s planner, each step of a task is faster: by more than a second on a ChatGPT subscription and by about 0.4 seconds with an API key. Steps now use a connection without web search, and a second connection is ready for questions that need the web. It costs nothing until you ask one. SpokenHand picks the right one by itself, also for messages you type.
- After a web search, the steps that follow no longer search again for the same fact.
- Say "go all the way up" or "take me to the bottom of the page" in your own words, and SpokenHand scrolls there by itself, without waiting for the planner. It uses the app's own scrolling, so nothing reloads at the top. Say "Stop", tap the floating icon or touch the page to end it. On a page that goes on and on it stops after a few seconds and tells you so.

## 4.27.4 — January 1, 2027

"Swipe right" on an app's first page opens its side menu again, also in apps that offer to turn the page there and then don't.

## 4.27.3 — January 1, 2027

"Swipe left" and "swipe right" turn the page at once in apps that report a page and its feed as two lists of the same size.

## 4.27.2 — January 1, 2027

Sideways swipes work in more places: SpokenHand turns the page directly or looks for clear space first. If only a row is left and its app doesn't say what a swipe does there, a swipe you ask for can still archive or delete that row.

## 4.27.1 — January 1, 2027

On a ChatGPT subscription, SpokenHand no longer drops the finished answer after a web search.

## 4.27.0 — January 1, 2027

- The planner can now look things up on the web as it works. For example, it can check when a library closes and put the time in a message.
- Web searches use the planner you chose in Setup. The separate Researcher settings are gone. The Helper still finds pictures and sums up long conversations.

## 4.26.0 — December 31, 2026

- SpokenHand can now answer a quick question as soon as it finds the fact.
- Research answers leave out citations, and you can ask for a link afterward.
- During a call, the voice can start giving you Sol’s summary while the rest of the answer is still coming in.

## 4.25.0 — December 31, 2026

- In Setup under AI Models, you can choose how long the researcher thinks. Your choice applies to the next question, even during a call.
- The planner asks for one search for a quick fact and up to three for everyday questions. It asks for up to six when you want thorough research or a wrong answer could be costly.
- SpokenHand now keeps quick answers and their sources when it searches more than once.
- SpokenHand looks for room to zoom around controls and can confirm a zoom even when the words stay the same.
- For more than three items, SpokenHand announces the count while still naming everyone who receives something.

## 4.24.3 — December 31, 2026

When announcing who will receive a message, SpokenHand leaves out old messages that have scrolled behind the chat title.

## 4.24.2 — December 31, 2026

Calls to a single matching contact with one number can start sooner, with the same spoken warning and time to stop.

## 4.24.1 — December 31, 2026

- Setup now tells you that OpenAI can get saved Memory details before a call.
- The listener for a spoken "Stop" was trained again, with other voices.

## 4.24.0 — December 31, 2026

The first public version. SpokenHand is a voice assistant that works your Android phone:

- calls in which you ask for one thing after the other, and tasks in your apps, with a spoken warning and time to stop before the steps that the AI takes for final;
- simple moves such as opening an app or scrolling at once, without the planner;
- drawing on the screen, web research, shopping advice, the camera, and a chat with pictures and files;
- memory, skills, app maps, captions, and export and import to another phone;
- a choice of models from OpenAI, Anthropic and Google, with your own keys or, for the OpenAI planner, researcher and helper, your ChatGPT subscription.

What it can and cannot do: [README](README.md).
