"""Send the evaluators' reviewed OpenAI Responses requests to Claude, with the same content.

The instructions become the system prompt, cached because they never change within a run. The user text, which
holds the screen JSON, the thread and the request, is passed unchanged, and so is the picture. The step schema
becomes Claude's JSON output format, without unsupported size limits or the two-picture operation, as on the phone.
OpenAI-only settings (store, service tier, reasoning) map to Claude's own or are dropped. Never prints provider text.
"""
import base64
import http.client
import io
import json
import re
import ssl

from usage import CLAUDE, CLAUDE_HOLDS, CLAUDE_MAX_OUTPUT

MODELS = tuple(CLAUDE)
HOST, PATH = "api.anthropic.com", "/v1/messages"
VERSION = "2026-10-21"  # AnthropicFormat on the phone
TIMEOUT = 60
# What a Responses request may carry. Anything else would be silently lost, so it is refused.
KNOWN = {"model", "store", "max_output_tokens", "instructions", "text", "input", "reasoning", "service_tier"}
EFFORTS = {"low": "low", "medium": "medium", "high": "high"}
# The long side of a Claude planner's picture when the words already name every control.
# Zero sends the picture as the phone took it. evaluate_agent --picture-edge sets it for a run.
LABELLED_EDGE = 768
PICTURE_EDGE = 0
# ScreenPicture on the phone, word for word: when a picture is worth its full size.
VISUAL = re.compile(r"\b(?:look like|looks like|what do you see|describe|colou?r|shape|appearance|"
                    r"photos?|pictures?|images?|diagrams?|maps?|graphs?|charts?|icons?|highlighted|"
                    r"on the (?:left|right)|above|below|point (?:to|at)|circle)\b")
SURFACE = re.compile(r"\b(?:maps?|photos?|gallery|canvas|mapview|surfaceview|textureview|photo viewer)\b")
STUCK = ("No visible change", "Refused.", "Repeated action", "The first step was dispatched")


class ProviderError(Exception):
    def __init__(self, status, code=""):
        super().__init__(f"Anthropic returned HTTP {status}")
        self.status, self.code = status, code


def simpler(schema):
    # As compare_engines: Anthropic refuses these limits, and the checks repeat them.
    if isinstance(schema, dict):
        return {k: simpler(v) for k, v in schema.items() if k not in ("maxItems", "maxLength")}
    # The phone's single-picture adapter cannot deliver a closer look.
    return [simpler(v) for v in schema if not isinstance(v, dict) or
            v.get("properties", {}).get("op", {}).get("enum") != ["LookCloser"]] if isinstance(schema, list) else schema


def parts(data):
    """The OpenAI user turn as (text parts, JPEG pictures), in order."""
    source = data["input"]
    if isinstance(source, str):
        return [source], []
    (turn,) = source
    if turn.get("role") != "user":
        raise ValueError("Expected one user turn")
    texts, images = [], []
    for part in turn["content"]:
        if part["type"] == "input_text":
            texts.append(part["text"])
        elif part["type"] == "input_image":
            prefix = "data:image/jpeg;base64,"
            if not part["image_url"].startswith(prefix):
                raise ValueError("Only inline JPEG pictures")
            images.append(part["image_url"][len(prefix):])
        else:
            raise ValueError("Unknown content part")
    return texts, images


def words(value):
    """Route.words: lower case, every run of other characters one space."""
    return re.sub(r"[^\w]+|_+", " ", value.lower()).strip()


def picture_useful(context):
    """ScreenPicture.useful on the step's own JSON: True keeps the picture whole. Unreadable text keeps it too."""
    try:
        data = json.loads(context)
        screen, goal = data["screen"], data["goal"]
        items = screen["items"]
    except (ValueError, KeyError, TypeError):
        return True
    if sum(1 for i in items if i.get("text", "").strip() or i.get("hint", "").strip()) <= 3:
        return True
    if any((i.get("tap") or i.get("edit")) and not i.get("text", "").strip() and not i.get("hint", "").strip()
           for i in items):
        return True
    if SURFACE.search(words(screen.get("app", "") + " " + screen.get("appName", ""))) or \
            any(SURFACE.search(words(i.get("role", "") + " " + i.get("id", ""))) for i in items):
        return True
    if VISUAL.search(words(goal)):
        return True
    history = data.get("history") or []
    # The phone reads the last result itself. Here it follows the step, as "Tap(ref=3). No visible change".
    return bool(history) and any(". " + stuck in history[-1] for stuck in STUCK)


def smaller(encoded, edge):
    """The long side at most edge, JPEG quality 70, and never larger than before."""
    from PIL import Image
    raw = base64.b64decode(encoded, validate=True)
    with Image.open(io.BytesIO(raw)) as picture:
        long = max(picture.size)
        if picture.format != "JPEG" or long <= edge:
            return encoded
        scale = edge / long
        small = picture.convert("RGB").resize((max(1, int(picture.width * scale)), max(1, int(picture.height * scale))),
                                              Image.BILINEAR)
    out = io.BytesIO()
    small.save(out, "JPEG", quality=70)
    return base64.b64encode(out.getvalue()).decode() if 0 < out.tell() < len(raw) else encoded


def convert(body, model, max_output=CLAUDE_MAX_OUTPUT, picture_edge=None):
    """A Claude Messages request with the same instructions, text, picture and schema as an OpenAI body."""
    data = json.loads(body) if isinstance(body, (bytes, str)) else body
    if model not in MODELS or not set(data) <= KNOWN or data.get("store") is not False:
        raise ValueError("Unknown model or request field")
    fmt = data["text"]["format"]
    if fmt["type"] != "json_schema" or fmt.get("strict") is not True:
        raise ValueError("Expected a strict JSON schema")
    effort = EFFORTS[(data.get("reasoning") or {}).get("effort", "low")]
    texts, images = parts(data)
    edge = PICTURE_EDGE if picture_edge is None else picture_edge
    if edge and images and len(texts) == 1 and not picture_useful(texts[0]):
        images = [smaller(image, edge) for image in images]
    # Picture first, then the words, as ClaudeLine sends them from the phone.
    content = [{"type": "image", "source": {"type": "base64", "media_type": "image/jpeg", "data": image}}
               for image in images] + [{"type": "text", "text": text} for text in texts]
    for image in images:
        base64.b64decode(image, validate=True)
    return {"model": model, "max_tokens": max_output,
            "thinking": {"type": "adaptive"},
            "output_config": {"effort": effort, "format": {"type": "json_schema", "schema": simpler(fmt["schema"])}},
            # The stable prefix: instructions and schema are the same on every call of a suite.
            "system": [{"type": "text", "text": data["instructions"], "cache_control": {"type": "ephemeral"}}],
            "messages": [{"role": "user", "content": content}]}


def compact(data):
    return json.dumps(data, ensure_ascii=False, separators=(",", ":"))


def key():
    """The Anthropic key saved by save_key.py. Read inside this process only, never printed or passed on."""
    from compare_engines import provider_key
    return provider_key("anthropic")


def error_code(raw):
    try:
        code = json.loads(raw)["error"]["type"]
    except (ValueError, KeyError, TypeError):
        return ""
    return code if isinstance(code, str) and code.replace("_", "").isalpha() and len(code) <= 40 else ""


def send(request, secret):
    """One request, no retries and no redirects. Returns the whole reply."""
    client = http.client.HTTPSConnection(HOST, timeout=TIMEOUT, context=ssl.create_default_context())
    try:
        client.request("POST", PATH, compact(request).encode(), {
            "Content-Type": "application/json", "x-api-key": secret, "anthropic-version": VERSION})
        response = client.getresponse()
        raw = response.read(262_145)
        if response.status != 200:
            raise ProviderError(response.status, error_code(raw))
        if len(raw) > 262_144:
            raise ValueError("Oversized reply")
        return json.loads(raw)
    finally:
        client.close()


def send_stream(request, secret, clock=None):
    """The same request, streamed as the phone streams it. Returns the whole reply in send()'s shape and when its
    headers, its first answer words (after any thinking) and its end arrived, in seconds from the start. No retries."""
    import time
    clock = clock or time.monotonic
    start = clock()
    marks = {}
    client = http.client.HTTPSConnection(HOST, timeout=TIMEOUT, context=ssl.create_default_context())
    try:
        client.request("POST", PATH, compact(dict(request, stream=True)).encode(), {
            "Content-Type": "application/json", "x-api-key": secret, "anthropic-version": VERSION,
            "Accept": "text/event-stream", "Accept-Encoding": "identity"})
        response = client.getresponse()
        marks["headers"] = clock() - start
        if response.status != 200:
            raise ProviderError(response.status, error_code(response.read(262_145)))
        usage, blocks, stop, done, total = {}, {}, None, False, 0
        for raw in response:
            total += len(raw)
            if total > 4_000_000:
                raise ValueError("Oversized reply")
            line = raw.decode().strip()
            if not line.startswith("data:"):
                continue
            event = json.loads(line[5:])
            kind = event.get("type")
            if kind == "error":
                raise ProviderError(200, (event.get("error") or {}).get("type", ""))
            if kind == "message_start":
                usage.update(event["message"].get("usage") or {})
            elif kind == "content_block_start":
                blocks[event["index"]] = dict(event["content_block"])
            elif kind == "content_block_delta" and event["delta"].get("type") == "text_delta":
                marks.setdefault("text", clock() - start)
                block = blocks.setdefault(event["index"], {"type": "text", "text": ""})
                block["text"] = block.get("text", "") + event["delta"]["text"]
            elif kind == "message_delta":
                stop = event["delta"].get("stop_reason")
                usage.update({k: v for k, v in (event.get("usage") or {}).items() if v is not None})
            elif kind == "message_stop":
                done = True
                break
        marks["done"] = clock() - start
        if not done:
            raise ValueError("The stream broke off")
        return {"stop_reason": stop, "usage": usage,
                "content": [blocks[i] for i in sorted(blocks) if blocks[i].get("type") == "text"]}, marks
    finally:
        client.close()


def returned(response):
    """The decoded JSON answer, or None. Scoring treats None as a miss, as returned_goal does for OpenAI."""
    try:
        if response["stop_reason"] != "end_turn":
            return None
        texts = [part["text"] for part in response["content"] if part["type"] == "text"]
        if len(texts) != 1:
            return None
        return json.loads(texts[0])
    except (ValueError, KeyError, TypeError):
        return None


def tokens(response):
    """(input including cache, output) for reports."""
    usage = response["usage"]
    count = sum(usage.get(k) or 0 for k in ("input_tokens", "cache_creation_input_tokens", "cache_read_input_tokens"))
    return count, usage["output_tokens"]


def estimate(model, input_tokens, output_tokens, cached=0):
    """Planning only, in millionths of a US dollar: cached tokens at the read price, the rest written once."""
    price = CLAUDE[model]
    return price.cost(0, input_tokens - cached, cached, output_tokens)


def hold(model):
    return CLAUDE_HOLDS[model]


def canonical(data):
    """Sorted, compact JSON. ClaudeParityTest.kt writes a phone request the same way before hashing it."""
    return json.dumps(data, ensure_ascii=False, separators=(",", ":"), sort_keys=True)


# Planning figures only. Claude's current tokenizer counts about 2.5 characters of English per token, and JSON
# is denser, so 2.5 bytes per token errs high. A low-effort step with adaptive thinking is taken as 400 tokens out.
BYTES_PER_TOKEN = 2.5
OUTPUT_GUESS = 400


def picture_tokens(encoded):
    from compare_engines import jpeg_size
    width, height = jpeg_size(encoded)
    return (width * height + 749) // 750


def expected(requests, output=OUTPUT_GUESS):
    """Expected millionths of a US dollar for these requests in order: each distinct system prompt is written to
    the cache on its first call and read on later ones, everything else is fresh input."""
    seen, total = set(), 0
    for request in requests:
        price = CLAUDE[request["model"]]
        system = request["system"][0]["text"]
        cached = int(len(system.encode()) / BYTES_PER_TOKEN) + 1
        rest = 0
        for part in request["messages"][0]["content"]:
            rest += picture_tokens(part["source"]["data"]) if part["type"] == "image" else \
                int(len(part["text"].encode()) / BYTES_PER_TOKEN) + 1
        rest += int(len(compact(request["output_config"]["format"]["schema"]).encode()) / BYTES_PER_TOKEN) + 1
        written, read = (0, cached) if system in seen else (cached, 0)
        seen.add(system)
        total += price.cost(rest, written, read, output)
    return total
