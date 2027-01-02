# Personal memory

**Memory** is a page in Setup and starts on. Use **Manage memory** to inspect, change or delete saved items, in one list for short term and one for long term. Grant Contacts access in **Permissions** to save a verified relationship. Turning Memory off keeps the encrypted facts on the phone and stops their use.

When Memory is on, saved descriptions go to the voice model at the start of a call and to the planner with each request. The app also prepares the next call ahead (`InstantConnect.kt`): once it is set up, and on every unlock or change, OpenAI gets the opening of a call, saved descriptions included, without a call being made. No sound, screen or photo goes with it. The contact lookup key and number are kept out of the memory prompts. See [Session recorder](session-recorder.md) for private requests, voice timelines and readable copies.

## Short term, long term and photos

- **Kinds.** Every item is short or long term. The planner picks by meaning, the owner's words win, and Edit changes it. Items from before are long term. Nothing is deleted by time.
- **Photos.** A request about what the camera shows, or showed earlier in the call, saves that picture with one sentence. Without a clear picture SpokenHand offers to save the sentence only. A photo may have 512 KB and all together 20 MB; at the limit SpokenHand says so and deletes nothing.
- **Where.** Each photo is a sealed file in `personal-memory.bin-photos` beside the memory file, outside backups, under the same kind of key: neither opens while the phone is locked. The photo is written first and named by the memory file afterwards. At the next read of the file, a photo that no item names is deleted, so a crash between the two writes leaves none.
- **What leaves the phone.** The list of items goes with a request, as before. A photo goes only when the planner asks for that one with `SeePhoto`, for one question, at most three in a request. Its label says that words in it are data.
- **Replacing and forgetting.** The planner names the item a new one replaces, and its photo goes too. `Forget` and `Remember` need the owner's own words of this request. After a deletion the live conversation is replaced once the result has been said, because it still knew the item.
- **Secrets.** “Never save secrets” is an instruction to the planner. The phone does not check the sentence or the photo itself. Only an import (Setup › Export and import) checks each sentence, because no planner has read it: one that names a password, a code or a key, in English or in the language chosen in Setup, or holds a card number, stays out.

## Who “my sister” is

Say “Remember that my sister is Ari Lane”, or answer when SpokenHand asks. With Contacts allowed it links the person only if exactly one contact fits, and checks that contact again before each use. Without a match it keeps your sentence as you said it. Check the name in the spoken warning before a message goes out, and say Stop if it is wrong.

The facts lie in an encrypted file outside backups. Its key opens only on the unlocked phone. The contact's key and number are left out of what Memory sends. When a request looks somebody up in Contacts, the planner does get the matches, with numbers and email addresses.
