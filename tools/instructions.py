"""The standing texts of the planner and the voice, as Instructions.kt puts them together."""
import json
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
PLACE = "phone/src/main/resources"


def texts(root=ROOT):
    """The parts of every text, by its name."""
    folder = Path(root) / PLACE / "instructions"
    return {file.stem: file.read_text(encoding="utf-8").partition("\n\n")[2].strip().split("\n\n") for file in sorted(folder.glob("*.txt"))}


def start(reader, root=ROOT):
    """What the "planner" or the "voice" is told before everything else."""
    order, parts = json.loads((Path(root) / PLACE / "instructions/order.json").read_text(encoding="utf-8")), texts(root)

    def words(place):
        name, _, number = place.partition(" ")
        return parts[name][int(number or 1) - 1]
    return "\n".join(" ".join(map(words, paragraph)) for paragraph in order[reader])


def rules(root=ROOT):
    """The planner's file with its basics under "instructions", and under "behind" what stands behind the menu in English (Language.line)."""
    file = Path(root) / PLACE / "languages/en.json"
    english = json.loads(file.read_text(encoding="utf-8")) if file.is_file() else {"announcements": True}  # Before there were languages.
    behind = "" if english["announcements"] else "\n" + texts(root)["planner-last-tap"][0].replace("{language}", english["english"])
    return dict(instructions=start("planner", root), behind=behind, **json.loads((Path(root) / PLACE / "airhand-line-step.json").read_text(encoding="utf-8")))
