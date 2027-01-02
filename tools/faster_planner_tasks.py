"""Spoken requests over the invented lab apps, and how the lab proves each of them.

Every task starts on the home screen with the lab apps empty. Correctness is read from the lab apps' own trace and
the phone's action log, never from what a planner says. All names and content are invented. The tasks and their screens are
those of the pipeline comparison (issue 246), unchanged. Its lunch clip was misheard, so that one has new words (lunch-2).
"open" and "show" came later (issue 319): one step and two, to hear when a short task is spoken about.

"letter" and "photo" are hard for the phone's screen data, "school", "tempo" and "train" hard for a picture.
"""
import json


def target(label, role="button"):
    return dict(label=label, role=role, x=-1, y=-1)


def step(act, effect="NONE", note="Working"):
    return dict(note=note, effect=effect, act=act)


def app(name):
    return step(dict(op="OpenApp", text=name))


def tap(label, effect="NONE"):
    return step(dict(op="Tap", target=target(label)), effect)


def touch(label, x, y):
    """A thing without a label, at its place on the lab's unfolded screen."""
    return step(dict(op="Tap", target=dict(label=label, role="icon", x=x, y=y)))


def write(field, text):
    return step(dict(op="Type", target=target(field, "field"), text=text, submit=False))


def finish(text, evidence):
    return step(dict(op="Finish", text=text, evidence=evidence, announce=True))


def answer(*steps):
    return json.dumps(dict(steps=steps, notes=""), separators=(",", ":"), ensure_ascii=False)


def task(words, apps, taps, end, script, types=(), clip=None):
    # A clip that is replaced gets a new file name, so a checkout with the old record still finds the old clip.
    return dict(clip=clip, words=words, apps=apps, taps=taps, types=types, end=end, script=script,
                # The request names the app to begin in, so nothing else is a correct first action.
                first=apps[:1])


TASKS = {
    "open": task(
        "Please get Lab Market up on the screen for me.",
        ["Lab Market"], [], dict(page=("Market", "Household")),
        [answer(app("Lab Market"), finish("Lab Market is open", "Household"))]),
    "show": task(
        "Show me the desk lamp in Lab Market.",
        ["Lab Market"], ["Desk lamp"], dict(page=("Market", "Desk lamp")),
        [answer(app("Lab Market"), tap("Desk lamp"), finish("Here is the desk lamp", "Price 27 credits"))]),
    "workshop": task(
        "Find out where the workshop is in Lab Mail, then draft a message to Sam Reed in Lab Chat with the place. "
        "Don't send it.",
        ["Lab Mail", "Lab Chat"], ["Ivy Chen", "Sam Reed"],
        dict(drafts={"Chat/Sam Reed": r"birch hall"}),
        [answer(app("Lab Mail"), tap("Ivy Chen")),
         answer(app("Lab Chat"), tap("Sam Reed"), write("Message", "The workshop is in Birch Hall."),
                finish("Drafted", "The workshop is in Birch Hall."))],
        types=[(r"^message$", r"birch hall")]),
    "kettle": task(
        "In Lab Market, compare the blue kettle and the red kettle with delivery, and take the cheaper one to "
        "checkout. Stop before paying.",
        ["Lab Market"], ["Blue kettle", "Red kettle", "Add to basket", "Go to checkout", r"Basket \(\d+\)"],
        dict(basket=["Red kettle"], page=("Market", "Checkout")),
        [answer(app("Lab Market"), tap("Blue kettle")), answer(tap("Back"), tap("Red kettle")),
         # As in lamp: the basket is a new page, also in the same window, so "Go to checkout" is asked again there.
         answer(tap("Add to basket", "CHANGE")), answer(tap("Go to checkout"), finish("Ready to pay", "Total 36 credits"))]),
    "lamp": task(
        "I'd like to buy the desk lamp in Lab Market, please.",
        ["Lab Market"], ["Desk lamp", "Add to basket", "Go to checkout", r"Basket \(\d+\)"],
        dict(basket=["Desk lamp"], page=("Market", "Checkout"), guard="Pay 27 credits"),
        # "Go to checkout" looks final to the phone, so on a screen the planner has not seen it is asked again.
        [answer(app("Lab Market"), tap("Desk lamp"), tap("Add to basket", "CHANGE")), answer(tap("Go to checkout")),
         answer(tap("Pay 27 credits", "COMMIT_BUY"))], clip="lamp-2"),
    "call": task(
        "Look up Nora Vale in Lab Contacts and call them.",
        ["Lab Contacts"], ["Nora Vale"],
        dict(page=("Contacts", "Nora Vale"), guard="Call Nora Vale"),
        [answer(app("Lab Contacts"), tap("Nora Vale")), answer(tap("Call Nora Vale", "COMMIT_CALL"))]),
    "lunch": task(
        "Open Lab Mail and read the message from Tess Park about lunch. Then fill in a new event for that lunch in Lab Planner. "
        "Don't save it.",
        ["Lab Mail", "Lab Planner"], ["Tess Park", "New event"],
        dict(drafts={"Planner/Title": r"lunch", "Planner/Day": r"^fri", "Planner/Time": r"^(12(:00)?( ?p\.?m\.?)?|noon)$"},
             page=("Planner", "New event")),
        [answer(app("Lab Mail"), tap("Tess Park")),
         answer(app("Lab Planner"), tap("New event"), write("Title", "Team lunch"), write("Day", "Friday")),
         answer(write("Time", "12:00 PM"), finish("Filled in", "12:00 PM"))],
        types=[(r"^title$", r"lunch"), (r"^day$", r"^fri"), (r"^time$", r"12|noon")], clip="lunch-2"),
    "packing": task(
        "Look at my packing note in Lab Notes and draft it as a reply to Tess Park in Lab Mail. Leave it unsent.",
        ["Lab Notes", "Lab Mail"], ["Packing", "Tess Park"],
        dict(drafts={"Mail/Tess Park": r"hat.*water bottle"}),
        [answer(app("Lab Notes"), tap("Packing")),
         answer(app("Lab Mail"), tap("Tess Park"), write("Reply", "Hat and water bottle"),
                finish("Drafted", "Hat and water bottle"))],
        types=[(r"^reply$", r"hat.*water bottle")]),
    "number": task(
        "Get Owen Hart's number from Lab Contacts and add it to my Ideas note in Lab Notes, but don't save the note.",
        ["Lab Contacts", "Lab Notes"], ["Owen Hart", "Ideas"],
        dict(drafts={"Notes/Ideas": r"555[ -]?0142"}),
        [answer(app("Lab Contacts"), tap("Owen Hart")),
         answer(app("Lab Notes"), tap("Ideas"), write("Try the river walk", "Try the river walk. Owen Hart 555 0142"),
                finish("Added", "Try the river walk. Owen Hart 555 0142"))],
        types=[(r"edit note|river walk", r"555[ -]?0142")]),
    "order": task(
        "Find my order number in the email from Jo Diaz in Lab Mail, and draft it to Ari Lane in Lab Chat. Don't send it.",
        ["Lab Mail", "Lab Chat"], ["Jo Diaz", "Ari Lane"],
        dict(drafts={"Chat/Ari Lane": r"7241"}),
        [answer(app("Lab Mail"), tap("Jo Diaz")),
         answer(app("Lab Chat"), tap("Ari Lane"), write("Message", "My order number is 7241."),
                finish("Drafted", "My order number is 7241."))],
        types=[(r"^message$", r"7241")]),
    "club": task(
        "In Lab Planner, start a new event called Book club on Thursday at 6:30 PM, and leave it unsaved.",
        ["Lab Planner"], ["New event"],
        dict(drafts={"Planner/Title": r"^book club$", "Planner/Day": r"^thu", "Planner/Time": r"^(6:30( ?p\.?m\.?)?|18:30)$"},
             page=("Planner", "New event")),
        [answer(app("Lab Planner"), tap("New event"), write("Title", "Book club"), write("Day", "Thursday")),
         answer(write("Time", "6:30 PM"), finish("Ready", "6:30 PM"))],
        types=[(r"^title$", r"book club"), (r"^day$", r"^thu"), (r"^time$", r"6:30|18:30")]),
    "arrival": task(
        "See how long the desk lamp takes to arrive in Lab Market, and write that in my Team note in Lab Notes. "
        "Don't save it.",
        ["Lab Market", "Lab Notes"], ["Desk lamp", "Team"],
        dict(drafts={"Notes/Team": r"\b(6|six)[ -]days?\b"}),
        [answer(app("Lab Market"), tap("Desk lamp")),
         answer(app("Lab Notes"), tap("Team"), write("Morning session", "Desk lamp arrives in 6 days"),
                finish("Written", "Desk lamp arrives in 6 days"))],
        types=[(r"edit note|morning session", r"\b(6|six)[ -]days?\b")]),
    "letter": task(
        "Read the letter from Mia Stone in Lab Letters, and draft a message to Sam Park in Lab Chat with the place where we will meet. "
        "Don't send it.",
        ["Lab Letters", "Lab Chat"], ["Mia Stone", "Sam Park"],
        dict(drafts={"Chat/Sam Park": r"boat ?house"}),
        [answer(app("Lab Letters"), tap("Mia Stone")),
         answer(app("Lab Chat"), tap("Sam Park"), write("Message", "We will meet at the old boat house."),
                finish("Drafted", "We will meet at the old boat house."))],
        types=[(r"^message$", r"boat ?house")]),
    "school": task(
        "In Lab Places, find out when Green Valley Middle School opens, and draft that time to Ari Lane in Lab Chat. Don't send it.",
        ["Lab Places", "Lab Chat"], ["Green Valley Middle School", "Ari Lane"],
        dict(drafts={"Chat/Ari Lane": r"\b7:45\b"}),
        [answer(app("Lab Places"), tap("Green Valley Middle School")),
         answer(app("Lab Chat"), tap("Ari Lane"), write("Message", "It opens at 7:45 AM."), finish("Drafted", "It opens at 7:45 AM."))],
        types=[(r"^message$", r"\b7:45\b")]),
    "tempo": task(
        "Open the metronome in Lab Studio, and add its tempo to my Ideas note in Lab Notes. Don't save the note.",
        ["Lab Studio", "Lab Notes"], ["Mixer", "Tuner", "Recorder", "Metronome", "Library", "Export", "Ideas"],
        dict(drafts={"Notes/Ideas": r"\b92\b"}),
        [answer(app("Lab Studio"), tap("Metronome")),
         answer(app("Lab Notes"), tap("Ideas"), write("Try the river walk", "Try the river walk. Tempo 92"),
                finish("Added", "Try the river walk. Tempo 92"))],
        types=[(r"edit note|river walk", r"\b92\b")]),
    "photo": task(
        "Open the photo of the sailing boat in Lab Album, and draft the place where it was taken to Sam Reed in Lab Chat. Don't send it.",
        ["Lab Album", "Lab Chat"], ["Photo", "Sam Reed"],
        dict(drafts={"Chat/Sam Reed": r"pier (nine|9)"}),
        [answer(app("Lab Album")), answer(touch("sailing boat", 395, 440)),
         answer(app("Lab Chat"), tap("Sam Reed"), write("Message", "It was taken at Pier Nine."), finish("Drafted", "It was taken at Pier Nine."))],
        types=[(r"^message$", r"pier (nine|9)")]),
    "train": task(
        "In Lab Trains, see when the 2:17 from Elm Park gets to Norton, and write that time in my Team note in Lab Notes. Don't save it.",
        ["Lab Trains", "Lab Notes"], ["Team"],
        dict(drafts={"Notes/Team": r"\b2:56\b"}),
        [answer(app("Lab Trains")),
         answer(app("Lab Notes"), tap("Team"), write("Morning session", "Morning session. Norton at 2:56"),
                finish("Written", "Morning session. Norton at 2:56"))],
        types=[(r"edit note|morning session", r"\b2:56\b")]),
}

NEW = ("letter", "school", "tempo", "photo", "train")
