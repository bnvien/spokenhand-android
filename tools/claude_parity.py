"""The planner's opening question as the phone sends it, for OpenAI and for Claude. See ClaudeParityTest.kt.

Run python3 tools/claude_parity.py to rewrite tools/claude_parity_golden.json after a deliberate change.
"""
import hashlib
import json
from pathlib import Path

import claude
import evaluate_agent as agent
import instructions

GOLDEN = Path(__file__).with_name("claude_parity_golden.json")
SKILLS = agent.RESOURCES / "skills"
#: How the rules of skills reach the planner, as Skills.way has it on the phone.
WAY = "mixed"
# Planner ids on the phone and the model each one sends.
PLANNERS = {"openai-sol-low-ultrafast": "gpt-6.2-sol", "claude-opus-low": "claude-opus-5-6",
            "claude-sonnet-low": "claude-sonnet-5-6"}


def picks():
    """Three reviewed screens, with and without a picture, as the words of one question."""
    trials = agent.trials()
    brain = [t for t in trials if t.split == "brain" and t.model == agent.MODELS[0] and t.effort == "low"]
    chosen = [("brain-1-picture", next(t for t in brain if t.index == 1 and t.image)),
              ("brain-2-text", next(t for t in brain if t.index == 2 and not t.image)),
              ("lab-1", agent.lab_steps()[0])]
    cases = agent.json.loads(agent.reviewed(agent.CASES, agent.CASES_SHA))
    return [(name, trial, cases["brain"][trial.index - 1]["screen"] if trial.image else None) for name, trial in chosen]


def without_limits(schema):
    """Anthropic refuses limits on length. The phone checks them on every answer."""
    if isinstance(schema, dict):
        return {k: without_limits(v) for k, v in schema.items() if k not in ("maxItems", "maxLength")}
    return [without_limits(v) for v in schema] if isinstance(schema, list) else schema


def ahead(name, folder=SKILLS):
    """Whether a skill's own file sends its rules with the basics."""
    file = folder / f"{name}.txt"
    return file.is_file() and "\nsent: ahead" in file.read_text(encoding="utf-8").partition("\n\n")[0]


def listed(name, folder=SKILLS):
    """Whether the menu has a line for a skill (Skill.listed)."""
    file = folder / f"{name}.txt"
    return not (file.is_file() and "\nlisted: no" in file.read_text(encoding="utf-8").partition("\n\n")[0])


def skills(rules, folder=SKILLS):
    """The name, the line for the menu and the text of every skill, as Skills.kt reads them."""
    files = [(name, (folder / f"{name}.txt").read_text(encoding="utf-8").partition("\n\n")) for name in rules["skills"]["order"]]
    return [(name, dict(line.split(": ", 1) for line in head.splitlines())["needed"], text.strip()) for name, (head, _, text) in files]


def told(name, text):
    return f"Skill {name}\n{text}"


def standing(rules, way=WAY, every=None, early=None):
    """What stands before every request: the rules with the menu, and the text of each skill that is sent ahead: with "mixed" those in
    [early], or whose file says so."""
    every = every or skills(rules)
    early = early or [name for name, _, _ in every if ahead(name)]
    first = [skill for skill in every if way == "ahead" or way == "mixed" and skill[0] in early]
    menu = "".join(f"\n{rules['skills'][key]}" for key in ("rules", way)) + "".join(
        f"\n- {name}{' (rules below)' if way == 'mixed' and name in early else ''}: {needed}" for name, needed, _ in every
        if listed(name) or way == "ahead" or way == "mixed" and name in early)
    return [rules["instructions"] + menu + rules["behind"]] + [told(name, text) for name, _, text in first]


def question(planner, words, picture=None, way=WAY):
    """The first question of a conversation: the rules, the words and the picture, if there is one. OpenAI's goes to the connection without web search."""
    rules, model = instructions.rules(), PLANNERS[planner]
    if not planner.startswith("claude-"):
        other, acts = rules["elsewhere"], rules["schema"]["$defs"]["act"]["anyOf"]
        rules["instructions"] = rules["instructions"].replace(instructions.texts()["lookup"][0], other["rule"])
        rules["schema"]["$defs"]["act"]["anyOf"] = acts + [other["act"]]
    parts = standing(rules, way)
    # The end of the rules and the end of the skills are kept by the provider.
    kept = {0, len(parts) - 1}
    if planner.startswith("claude-"):
        cached = {"type": "ephemeral"}
        content = [{"type": "image", "source": {"type": "base64", "media_type": "image/jpeg", "data": picture}}] if picture else []
        return dict(model=model, max_tokens=2048, stream=True, thinking={"type": "adaptive"},
                    tools=[dict(type="web_search_20260318", name="web_search", max_uses=6, allowed_callers=["direct"])],
                    output_config={"effort": "low", "format": {"type": "json_schema", "schema": without_limits(rules["schema"])}},
                    system=[dict(type="text", text=part, **({"cache_control": cached} if i in kept else {})) for i, part in enumerate(parts)],
                    messages=[dict(role="user", content=content + [dict(type="text", text=words)])],
                    cache_control=cached, thread={"type": "create"})
    ends = {"mode": "explicit"}
    content = [dict(type="input_text", text=words, prompt_cache_breakpoint=ends)]
    if picture:
        content.append(dict(type="input_image", detail="high", image_url="data:image/jpeg;base64," + picture))
    return dict(type="response.create", model=model, store=False, max_output_tokens=768, reasoning={"effort": "low"},
                text={"format": dict(type="json_schema", name="android_step", strict=True, schema=rules["schema"])},
                prompt_cache_key="airhand-line-step-v1", prompt_cache_options=ends,
                input=[dict(role="developer", content=[dict(type="input_text", text=part, **({"prompt_cache_breakpoint": ends} if i in kept else {}))
                                                       for i, part in enumerate(parts)]),
                       dict(role="user", content=content)], service_tier="ultrafast")


def entries():
    rows = []
    for name, trial, screen in picks():
        texts, images = claude.parts(json.loads(trial.body))
        for planner in PLANNERS:
            body = claude.canonical(question(planner, texts[0], images[0] if images else None))
            rows.append(dict(name=name, planner=planner, text=texts[0], screen=screen,
                             sha256=hashlib.sha256(body.encode()).hexdigest()))
    return rows


if __name__ == "__main__":
    GOLDEN.write_text(json.dumps(dict(cases=entries()), ensure_ascii=False, indent=1) + "\n", encoding="utf-8")
    print("Wrote", GOLDEN.name)
