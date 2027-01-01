# What leaves the phone

To **OpenAI**, to **Anthropic** if you chose a Claude planner or researcher, to **Google** if you chose its decision model, and to nobody else (a picture it finds for you on the web is loaded from its website):

- **before a call:** once everything is set up, the app prepares the next call by itself, for example when you unlock the phone, and renews that. OpenAI gets the voice's instructions, your assistant's name and, while Memory is on, what it remembers about you. No sound, no screen, no photos;
- **your voice** during a call, the camera picture while the camera is on, and the text of the page in front, so that the voice knows what you mean by “this” (OpenAI);
- **during a task:** your words, the visible text of the app in use, a reduced **screenshot** at each step, names of installed apps, and what was said and seen earlier in the conversation. With an OpenAI planner one screenshot can go as soon as a call hears you, or a noise, before you have asked for anything. The last camera picture is kept until the call ends or the phone locks, and can go with a later request;
- **what it looks up for you:** matching contacts with their numbers and email addresses, and notifications with who wrote them and what;
- **about the phone:** model, Android version, languages and local time;
- **to recognize simple requests** and what a request needs: your words, in a call also while you are still speaking, the name of the open app and the names of your apps go to the company of the decision model, whichever model plans: OpenAI, or **Google** if you chose Gemini Decision 2;
- **for a question to the web:** the question and, for a deep one, the conversation around it and sometimes a picture of the screen (the researcher's company). For follow-ups the planner can receive the last research answer and up to two web addresses kept with it;
- **in the chat:** what you type, and the photos and files you send. After a failed send, [a file name can still reach the planner](development.md#known-problems) even if you remove the file;
- **to the helper**, which is always OpenAI's, also beside Claude: messages you add while an answer is on its way, and the older part of a long conversation for a summary, private requests included;
- **when it maps an app:** the names of its buttons and pictures of its pages;
- **what it remembers about you**, with each request, while Memory is on.

With a **ChatGPT subscription**, the same things go to OpenAI under your ChatGPT account instead of your API key. You sign in on OpenAI's own page in your browser, so SpokenHand never sees your password. It keeps only the access that OpenAI gives it, encrypted like the keys, and neither your name nor your email address. Signing out asks OpenAI to end that access and clears it from the phone. If ChatGPT cannot confirm it, also disconnect SpokenHand in ChatGPT settings.

Password, code and card fields that it recognizes are not read and are painted black in the pictures; where the place of such a field is not certain, no picture is sent. The password managers and authenticator apps it knows are not read at all. Banks and payment apps are read like any other app; if an app forbids pictures of its windows, only their text is sent. The keys, the chat, transcripts and memory are stored encrypted on the phone and kept out of backups. **Keep logs** is on at first: up to 50 encrypted records of what SpokenHand saw and did, on the phone only. More in [Session recorder](session-recorder.md) and [Memory](personal-memory.md).
