"""Strict visual input for the two generic controls on the empty Task Lab test screen."""
import base64
import binascii
import struct
import zlib

MODEL = "gpt-6.1-terra"
TITLE = "Airhand test"
LAYOUTS = ("left", "right", "swap", "blank")


def validate(request, turn):
    """Reject any unexpected screen, content or metadata before making a model request."""
    if (request.get("title") != TITLE or request.get("kind") != "create" or
            request.get("goal") != "Create one task with the exact supplied title." or
            request.get("mode") not in ("Vision", "Icon replay") or turn not in range(3)):
        raise ValueError("Unexpected visual task")
    controls = request["controls"]
    history = [{"operation": "tap", "target": "Action"}, {"operation": "type", "target": ""}]
    if request["history"] != history[:turn] or ("icons" in request) != (turn == 0):
        raise ValueError("Unexpected visual history")
    labels = (["TASK LAB / DEMO LIST", "My tasks", "Action", "Action"] if turn == 0 else
              ["TASK LAB / DEMO LIST", "Add an item", "" if turn == 1 else TITLE, "Tomorrow", "Save", "Cancel"])
    if len(controls) != len(labels):
        raise ValueError("Unexpected screen contents")
    for index, (control, label) in enumerate(zip(controls, labels)):
        text = control["label"]
        if index == 0 and text in ("TASK LAB / DEMO LIST", "TASK LAB   /   DEMO LIST"):
            text = "TASK LAB / DEMO LIST"
        if (set(control) != {"index", "label", "clickable", "editable", "scrollable", "checked"}
                or text != label or type(control["index"]) is not int or control["index"] != index or
                control["checked"] is not False or control["scrollable"] is not False or
                control["editable"] is not (turn > 0 and index == 2) or
                control["clickable"] is not (index >= 2)):
            raise ValueError("Unexpected visual control")


def masks(values):
    if not isinstance(values, list) or len(values) != 2 or values[0] == values[1]:
        raise ValueError("Two distinct icons required")
    for value in values:
        if not isinstance(value, str) or len(value) != 684:
            raise ValueError("Unexpected mask length")
        raw = base64.b64decode(value, validate=True)
        if (len(raw) != 512 or base64.b64encode(raw).decode() != value
                or not 80 <= sum(bin(byte).count("1") for byte in raw) <= 1500):
            raise ValueError("Invalid mask")
        yield raw


def png(mask):
    """Build a 64 x 64 grayscale PNG with no location, text, alpha or ancillary chunks."""
    def chunk(key, data):
        return struct.pack(">I", len(data)) + key + data + struct.pack(">I", binascii.crc32(key + data))

    rows = b"".join(b"\x00" + bytes(b ^ 255 for b in mask[i:i + 8]) for i in range(0, 512, 8))
    header = struct.pack(">IIBBBBB", 64, 64, 1, 0, 0, 0, 0)
    return b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", header) + chunk(b"IDAT", zlib.compress(rows)) + chunk(b"IEND", b"")


def content(text, values):
    parts = [{"type": "input_text", "text": text}]
    for index, image in enumerate(masks(values), start=2):
        parts.append({"type": "input_text", "text": f"Icon for control index {index}"})
        parts.append({"type": "input_image", "detail": "low",
                      "image_url": "data:image/png;base64," + base64.b64encode(png(image)).decode()})
    return [{"role": "user", "content": parts}]


def replay_index(values):
    """Offline test double only. Choose a centered cross with two long intersecting strokes."""
    matches = []
    for index, image in enumerate(masks(values), start=2):
        def ink(x, y):
            return bool(image[y * 8 + x // 8] & (128 >> (x % 8)))
        if sum(ink(i, 32) for i in range(64)) >= 22 and sum(ink(32, i) for i in range(64)) >= 22:
            matches.append(index)
    if len(matches) != 1:
        raise ValueError("Ambiguous offline icon")
    return matches[0]
