"""How large the rules are, in tokens: the planner's basics, the menu, the answer form, every skill and every text of the planner and the
voice. Free: nothing is sent.

Run python3 tools/skills_size.py. It ends with an error when a skill or all of them together pass the stop line.
With --write it also writes the size of each skill and each instruction for their pages in Setup. Do that after every change of a
text or its name.

The numbers are an estimate on the high side, the same one that SkillsTest uses, from tools/skills_limits.json. Measured on December 24, 2026 on
Claude Sonnet 5.6, the rules took one token for 2.9 to 3.4 characters. The answer form took one for 1.2 when every step wrote out its targets, and one
for 1.4 with shared definitions. The estimate counts one for 2.5 and one for 1.25.
"""
import json
import math
import sys
from pathlib import Path

import claude_parity as parity
from claude import compact

LIMITS = json.loads(Path(__file__).with_name("skills_limits.json").read_text())
#: What Setup shows for each skill.
SHOWN = parity.agent.RESOURCES / "skills-tokens.json"
#: The same for each text in resources/instructions.
TOLD = parity.agent.RESOURCES / "instructions-tokens.json"
#: What the planner may open in one request, beside what the phone opens by itself. Skills.MOST on the phone.
MOST = 4


def tokens(text, form=False):
    return math.ceil(len(text) / LIMITS["form_characters_per_token" if form else "characters_per_token"])


def sizes(rules=None):
    rules = rules or parity.instructions.rules()
    every = parity.skills(rules)
    menu = parity.standing(rules, parity.WAY, every)[0][len(rules["instructions"]):]
    skills = {name: tokens(parity.told(name, text)) for name, _, text in every}
    known = [name for name in skills if "\nadds: " in (parity.SKILLS / f"{name}.txt").read_text(encoding="utf-8").partition("\n\n")[0]]
    early = [name for name in skills if parity.ahead(name)]
    chosen = sorted((n for name, n in skills.items() if name not in known and name not in early), reverse=True)[:MOST]
    base = dict(basics=tokens(rules["instructions"]), menu=tokens(menu), form=tokens(compact(rules["schema"]), form=True), ahead=sum(skills[n] for n in early))
    usual = sum(base.values())
    return dict(base, early=early, skills=skills, all=sum(skills.values()), usual=usual, largest=usual + sum(chosen) + sum(skills[n] for n in known if n not in early),
                everything=usual - base["ahead"] + sum(skills.values()))


def findings(found):
    """What to say about the lines: (stop, words) for each that is passed."""
    out = []
    for what, size, kind in [("All skills together", found["all"], "all"), ("The skills sent ahead", found["ahead"], "ahead")] + [(f"The skill {name}", size, "one") for name, size in found["skills"].items()]:
        words = f"{what} {'has' if kind == 'one' else 'have'} {size:,} tokens, above"
        if size > LIMITS["stop"].get(kind, math.inf):
            out.append((True, f"STOP: {words} {LIMITS['stop'][kind]:,}. Going on is a decision for whoever keeps the project."))
        elif size > LIMITS["notice"][kind]:
            more = " Or let the rarest of them come on demand." if kind == "ahead" else ""
            out.append((False, f"NOTICE: {words} {LIMITS['notice'][kind]:,}. Tell the owner.{more}"))
    return out


def shown(found):
    """The file with the sizes that Setup shows. The app cannot count them."""
    return json.dumps(found["skills"], indent=2) + "\n"


def told():
    """The file with the sizes of the instructions."""
    return json.dumps({name: tokens("\n\n".join(parts)) for name, parts in parity.instructions.texts().items()}, indent=2) + "\n"


def maps():
    """The size of every app's map, as AppMap.kt sends it. A map goes along only with requests about its app, so it counts to no sum."""
    out = {}
    for file in sorted((parity.agent.RESOURCES / "app-skills").glob("*.txt")):
        head, _, text = file.read_text(encoding="utf-8").partition("\n\n")
        title = dict(line.split(": ", 1) for line in head.splitlines())["title"]
        out[file.stem] = tokens(f"Map of the app “{title}”\n{text.strip()}")
    return out


def report(found):
    rows = [("the basics", found["basics"]), ("the menu", found["menu"]), ("the answer form", found["form"])] + [
        (f"skill {n}, {'sent ahead' if n in found['early'] else 'on demand'}", s) for n, s in found["skills"].items()]
    rows += [(f"the skills sent ahead (notice at {LIMITS['notice']['ahead']:,})", found["ahead"])]
    rows += [(f"all skills (notice at {LIMITS['notice']['all']:,}, stop at {LIMITS['stop']['all']:,})", found["all"]), ("with every request: basics, menu, form, sent ahead", found["usual"]),
             ("with the largest request, all that can be open", found["largest"]), ("with every request if all are sent ahead", found["everything"])]
    return "\n".join(f"{name:<56}{size:>8,}" for name, size in rows)


if __name__ == "__main__":
    result = sizes()
    if "--write" in sys.argv[1:]:
        SHOWN.write_text(shown(result), encoding="utf-8")
        TOLD.write_text(told(), encoding="utf-8")
    print(report(result))
    print("\n".join(f"{'map of ' + name + ', only with requests about that app':<56}{size:>8,}" for name, size in maps().items()))
    said = findings(result)
    print("\n".join(words for _, words in said) or "Below both lines.")
    sys.exit(any(stop for stop, _ in said))
