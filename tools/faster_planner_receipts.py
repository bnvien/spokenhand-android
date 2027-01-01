"""What one paid spoken run reported, and its settlement in the shared ledger."""
import json
import math
import re

#: What one run may hold: the voice model, and the planner. The shipped planner repeats a slow call beside the first one.
VOICE, PHONE = 150_000, 800_000
#: The planner's row in the shared ledger. A Claude planner spends within Anthropic's own limits.
ENGINE = "engine:faster-planner-phone"


def save(path, evidence):
    temp = path.with_suffix(".tmp")
    temp.write_text(json.dumps(evidence, sort_keys=True, indent=2) + "\n")
    temp.replace(path)


def snapshot(ledger, evidence):
    nonce = evidence["trial"]
    rows = ledger.db.execute(
        "SELECT id,amount,input_count,output_count FROM calls WHERE id IN (?,?,?)",
        (nonce + "-live", nonce + "-phone", nonce + "-receipts"))
    evidence["ledger"] = {key: dict(micros=amount, inputs=i, outputs=o) for key, amount, i, o in rows}
    evidence["held_micros"] = sum(r["micros"] for r in evidence["ledger"].values() if r["inputs"] is None)
    evidence["settled_micros"] = sum(r["micros"] for r in evidence["ledger"].values() if r["inputs"] is not None)


def total(ledger, prefix):
    """Settled and still held, in millionths of a US dollar, for every call whose task starts with the prefix."""
    row = ledger.db.execute(
        "SELECT coalesce(sum(CASE WHEN input_count IS NOT NULL THEN amount END),0),"
        "coalesce(sum(CASE WHEN input_count IS NULL THEN amount END),0) FROM calls WHERE substr(task,1,?)=?",
        (len(prefix), prefix)).fetchone()
    return tuple(row)


def collect(fields, evidence):
    # Never serialize a raw Bundle, exception message, task text, or adb output.
    if "failure" in fields:
        failure = fields["failure"]
        evidence["failure"] = failure if re.fullmatch(
            r"\w+(?: (?:\w+\.kt \d+ ?){1,4})?", failure) else "instrumentation_failure"
    if fields.get("trial") != evidence["trial"]:
        evidence["errors"].append("missing_or_wrong_trial")
        return
    for key, pattern in (("seconds", r"[0-9.]+"), ("meterstart", r"\d+"), ("meterend", r"\d+"),
                         ("receipts", r"none|[0-9,;]+"), ("pipeline", r"[A-Z_]+"),
                         ("line", r"open|closed")):
        if re.fullmatch(pattern, fields.get(key, "")):
            if key == "meterstart" and key in evidence and evidence[key] != fields[key]:
                evidence["errors"].append("meter_boundary_changed")
                continue
            evidence[key] = fields[key]


def settle_phone(ledger, evidence):
    if "meter_boundary_changed" in evidence["errors"]:
        raise ValueError("Meter boundary changed")
    start, end = int(evidence["meterstart"]), int(evidence["meterend"])
    data = evidence["receipts"]
    rows = [] if data == "none" else data.split(";")
    if end - start != len(rows):
        raise ValueError("Incomplete meter")
    pending = inputs = outputs = amount = 0
    for expected, row in enumerate(rows, start + 1):
        identity, held, i, o, cost = map(int, row.split(","))
        if identity != expected or held not in (0, 1) or min(i, o) < 0 or cost < 0:
            raise ValueError("Invalid receipt")
        if held:
            pending += cost
        elif not cost and not i and not o:
            # Turned away by the provider before any words: nothing was made and nothing is charged.
            continue
        elif i and cost:
            inputs += i
            outputs += o
            amount += cost
        else:
            raise ValueError("Missing input count")
    reserved = evidence.get("reserved", PHONE)
    if pending + amount > reserved:
        raise ValueError("Exceeded reservation")
    # Keep the original hold ID open for pending calls. Split off known charges atomically.
    nonce = evidence["trial"]
    with ledger.db as db:
        db.execute("BEGIN IMMEDIATE")
        original = db.execute("SELECT task,day,model FROM calls WHERE id=? AND amount=? "
                              "AND input_count IS NULL AND model=?",
                              (nonce + "-phone", reserved, ENGINE)).fetchone()
        if not original:
            raise ValueError("Missing reservation")
        if pending and amount:
            task, day, model = original
            db.execute("INSERT INTO calls(id,task,day,model,amount,input_count,output_count) VALUES(?,?,?,?,?,?,?)",
                       (nonce + "-receipts", task, day, model, amount, inputs, outputs))
        db.execute("UPDATE calls SET amount=?,input_count=?,output_count=? WHERE id=?",
                   (pending or amount, None if pending else inputs, None if pending else outputs, nonce + "-phone"))


def settle_live(ledger, evidence):
    seconds = float(evidence["seconds"])
    if not math.isfinite(seconds) or not 0 < seconds <= 180:
        raise ValueError("Invalid close")
    ledger.settle_engine(evidence["trial"] + "-live", math.ceil(seconds), 0, math.ceil(seconds * 50_000 / 60))


def reconcile(ledger, evidence):
    for name, settle in (("live", settle_live), ("phone", settle_phone)):
        try:
            settle(ledger, evidence)
        except Exception as error:
            evidence["errors"].append(name + "_" + type(error).__name__)
    snapshot(ledger, evidence)
    evidence["usage_status"] = "HELD" if evidence["held_micros"] else "SETTLED"