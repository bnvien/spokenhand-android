# Contributing

Bug reports and changes are welcome. This is a small project; an answer can take a while.

**Compile and test.** Follow [Install](README.md#install) up to the first build. Install Pillow once for the image tests with `python3 -m pip install Pillow`. Then, before every commit:

```sh
tools/android ./gradlew :phone:testDebugUnitTest
python3 -m unittest discover -s tools
```

Neither needs a phone or a key. [Development](docs/development.md) explains the rest.

**Invented data only.** Everything here is public, also in old commits. Never put in a real name, message, address, phone number, order, screenshot, log or key, not even in a comment, a test, a commit message or a ticket. If you found a bug with your own data, make up an example of the same shape: `Ari Lane`, `Lab Mail`, `202-555-0142`, `pat@example.com`. Take pictures on an emulator without an account.

Switch on the check that looks for such things before each commit and push:

```sh
python3 tools/check_private.py hooks
```

It accepts only no-reply addresses, because a commit shows its address to everyone. GitHub gives you one under Settings › Emails; put it into `git config user.email`. For names of your own that it should stop, write them into `.local/private-words.txt`, one a line. That file stays on your computer.

**Changes.** One subject for each pull request, with the reason and the tests you ran. Do not add rules for single apps, phrases or situations where the planner can decide; say it in its instructions instead. What keeps the user safe, such as the question before a final step, Stop and the password fields, needs a test with every change.
