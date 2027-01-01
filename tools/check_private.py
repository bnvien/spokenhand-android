#!/usr/bin/env python3
"""Stops private content before it is published: in files, commits, commit messages, pushes and texts for tickets.

  python3 tools/check_private.py hooks             switch on the checks before every commit and push, in this checkout and its worktrees
  python3 tools/check_private.py text < FILE       a ticket or pull request, before you post it
  python3 tools/check_private.py allow FILE...     you looked at these pictures, sounds or other binary files: they may go in

  python3 tools/check_private.py folder [PATH]     every file of a folder; in a Git checkout only the files Git would take
  python3 tools/check_private.py commit [REV]      every file of a commit, its message and its addresses
  python3 tools/check_private.py since REV|DATE    all commits after a commit or a date (2026-12-23), again, with today's words
  python3 tools/check_private.py summary           what the hooks have checked, stopped and let through so far
  python3 tools/check_private.py staged | message FILE | push [RANGE]      what the hooks run

It looks for keys, private keys, email addresses, home folders, phone serial numbers, private network addresses, links to another
repository's tickets, large files and binary files nobody has looked at. Further words, such as names, come from a private list that
is never in the repository: .local/private-words.txt, or the file in --words or AIRHAND_PRIVATE_WORDS. One word or sentence a line;
capitals, accents, spaces and punctuation make no difference. A finding names the file, the line and the kind, never the content.

If tools/public_files.txt exists, only the files it calls public are read. One that it does not name at all is a finding too.

The hooks write a line for each finding and for each commit and push that passed to .local/private-check.log. If a finding is wrong and
a person has decided so: AIRHAND_LET_THROUGH=yes before the git command. The log keeps that. --no-verify is noticed at the next push.
"""
import argparse
import bisect
import collections
import datetime
import hashlib
import os
from pathlib import Path
import re
import subprocess
import sys
import unicodedata

ROOT = Path(__file__).resolve().parents[1]
KNOWN = "tools/known_binaries.sha256"
PLACES = "tools/public_files.txt"
ACCOUNT = re.compile(r"\d+\+([^@\s]+)@users\.noreply\.github\.com", re.I)
NO_REPLY = re.compile(r"(?:[^@\s]+@users\.noreply\.github\.com|noreply@(?:github|anthropic|openai)\.com)", re.I)
MOST_BYTES = 5_000_000
NONE = "0" * 40

KINDS = [(kind, re.compile(rule)) for kind, rule in [
    ("key", r"(?<![\w-])(?:sk-[\w-]{20,}|gh[pousr]_\w{30,}|github_pat_\w{30,}|AKIA[0-9A-Z]{16}|AIza[\w-]{35}|AQ\.[\w-]{40,}|xox[abprs]-[\w-]{10,}|"
            r"glpat-[\w-]{20,}|hf_[A-Za-z0-9]{30,}|eyJ[\w-]{15,}\.eyJ[\w-]{15,}\.[\w-]{10,})"),
    ("private key", r"-----BEGIN (?:[A-Z]+ )*PRIVATE KEY"),
    ("email address", r"(?<![\w.+@-])[\w.+-]+@(?:[A-Za-z0-9-]+\.)+[A-Za-z]{2,}\b"),
    ("home folder", r"(?:/Users/|/home/|[A-Za-z]:\\+Users\\+)(?!Shared\b)[\w.-]+"),
    ("phone serial number", r"(?<![\w/+=-])R(?=[0-9A-Z]*[0-9][0-9A-Z]*[0-9])(?=[0-9A-Z]*[A-Z])[0-9A-Z]{10}(?![\w/+=-])|\badb\s+-s\s+(?!emulator-)[A-Za-z0-9][\w.:]{5,}"),
    ("private network address", r"(?<![\w.])(?:10\.\d{1,3}|192\.168|172\.(?:1[6-9]|2\d|3[01])|100\.(?:6[4-9]|[7-9]\d|1[01]\d|12[0-7]))"
                                r"\.\d{1,3}(?:\.\d{1,3})?(?![\w.]*\w)|(?<![\w:])(?:fe80|f[cd][0-9a-fA-F]{2}):[0-9a-fA-F:]{4,}"),
    ("link to tickets elsewhere", r"github\.com/(?:users|orgs)/[\w.-]+/projects\b|github\.com/([\w.-]+/[\w.-]*[Aa]irhand[\w.-]*)/(?:issues|pull|projects|commits?|blob|tree)\b"),
]]
EXAMPLE = re.compile(r"(?:^|[.@])(?:example\.(?:com|org|net)|example|test|invalid|localhost)$", re.I)
# Kotlin and Swift write this@Name.member, and a few well-known services have a user name of their own.
NO_MAIL = re.compile(r"^(?:this|super|return|break|continue|git)@", re.I)
SCISSORS = re.compile(r"^. -+ >8 -+$", re.M)


def git(*args, data=None, where=None, fail=True):
    done = subprocess.run(["git", *args], input=data, cwd=where, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
    if done.returncode and fail:
        raise SystemExit("Git could not run " + args[0] + ": " + done.stderr.decode("utf-8", "replace").strip()[:300])
    return done.stdout if not done.returncode else b""


def top():
    """The checkout that is being checked. With hooks, this file can come from another one."""
    found = git("rev-parse", "--show-toplevel", fail=False).decode().strip()
    return Path(found) if found else ROOT


def private_folder():
    """.local of the original checkout: every worktree has the same list and the same log."""
    common = git("rev-parse", "--path-format=absolute", "--git-common-dir", fail=False).decode().strip()
    return (Path(common).parent if common else ROOT) / ".local"


# ---- The private words.

PIECE = re.compile(r"[A-Z]+(?![a-z])|[A-Z]?[a-z]+|\d+|[^\W\d_a-zA-Z]+")


def plain(text):
    """Without accents. The length can change, so positions are taken afterwards."""
    split = unicodedata.normalize("NFKD", text).replace("đ", "d").replace("Đ", "D")
    return "".join(c for c in split if not unicodedata.combining(c))


class Words:
    """Finds each word of the list in a text, whatever stands between its letters, but never inside a longer word."""

    def __init__(self, lines, name=""):
        self.name = name
        self.wanted = []
        self.short = []
        for number, line in enumerate(lines, 1):
            line = line.strip()
            if not line or line.startswith("# "):
                continue
            word = "".join(p.casefold() for p in PIECE.findall(plain(line)))
            if len(word) < 3:
                self.short.append(number)
            else:
                self.wanted.append((number, word))

    def find(self, text):
        """(line in the text, line in the list) of each find."""
        if not self.wanted:
            return []
        folded = plain(text)
        parts, starts, places, at = [], [], [], 0
        for piece in PIECE.finditer(folded):
            word = piece.group().casefold()
            parts.append(word)
            starts.append(at)
            places.append(piece.start())
            at += len(word)
        whole = "".join(parts)
        edges = None
        found = []
        for number, word in self.wanted:
            i = whole.find(word)
            while i >= 0:
                if edges is None:
                    edges = set(starts) | {at}
                if i in edges and i + len(word) in edges:
                    place = places[bisect.bisect_right(starts, i) - 1]
                    found.append((folded.count("\n", 0, place) + 1, number))
                i = whole.find(word, i + 1)
        return found


def private_words(given):
    places = [Path(p) for p in (given, os.environ.get("AIRHAND_PRIVATE_WORDS")) if p][:1]
    if not places:
        places = [private_folder() / "private-words.txt", top() / ".local/private-words.txt"]
    for place in places:
        if place.is_file():
            words = Words(place.read_text(encoding="utf-8").splitlines(), str(place))
            for number in words.short:
                print(f"The word in line {number} of the private list is too short to look for.", file=sys.stderr)
            return words
    print("No list of private words found. Only the general checks run.", file=sys.stderr)
    return Words([])


# ---- What goes public.

class Places:
    """The list of what is published and what never is. Without a list everything is public."""

    def __init__(self, text=None):
        self.rules = None
        self.names = {}
        if text is None:
            return
        self.rules = {}
        for number, line in enumerate(text.splitlines(), 1):
            parts = line.split()
            if not parts or line.startswith("#"):
                continue
            if parts[0] not in ("public", "private") or len(parts) not in (2, 4) or len(parts) == 4 and parts[2] != "as":
                raise SystemExit(f"{PLACES}, line {number}: write public PATH, private PATH or public PATH as PATH.")
            self.rules[parts[1]] = parts[0]
            if len(parts) == 4:
                self.names[parts[1]] = parts[3]

    def of(self, path):
        """public, private or None when nobody has decided. The longest rule counts; one that ends in / is a folder."""
        if self.rules is None:
            return "public"
        fits = [r for r in self.rules if path == r or r.endswith("/") and path.startswith(r)]
        return self.rules[max(fits, key=len)] if fits else None


def places():
    for folder in (top(), ROOT):
        if (folder / PLACES).is_file():
            return Places((folder / PLACES).read_text(encoding="utf-8"))
    return Places()


# ---- One file, name or message.

def unescaped(text):
    """The text as a program would read it, where a file writes letters as \u00e9 or line breaks as \n."""
    if "\\" not in text:
        return text
    text = re.sub(r"\\u([0-9a-fA-F]{4})", lambda m: chr(int(m.group(1), 16)), text)
    text = text.encode("utf-16", "surrogatepass").decode("utf-16", "replace")
    return re.sub(r"\\[nrt]", "  ", text).replace("\\/", "/")


class Check:
    def __init__(self, words, own="", known=(), where=None):
        self.words, self.own, self.known, self.places = words, own.lower(), set(known), where or Places()
        self.found = []

    def say(self, where, line, kind):
        entry = (where, line, kind)
        if entry not in self.found:
            self.found.append(entry)

    def text(self, where, text):
        for version in dict.fromkeys((text, unescaped(text))):
            for kind, rule in KINDS:
                for hit in rule.finditer(version):
                    if not self.harmless(kind, hit):
                        self.say(where, version.count("\n", 0, hit.start()) + 1, kind)
            for line, number in self.words.find(version):
                self.say(where, line, f"private word (line {number} of the list)")

    def harmless(self, kind, hit):
        value = hit.group()
        if kind == "email address":
            return bool(EXAMPLE.search(value) or NO_MAIL.match(value) or NO_REPLY.fullmatch(value))
        if kind == "private network address":
            return value.startswith("10.0.2.") or value.count(".") < 3 and ":" not in value  # The emulator's own network; a version.
        if kind == "phone serial number":
            return "0000" in value  # An invented one.
        if kind.startswith("link"):
            return bool(hit.group(1)) and hit.group(1).lower() == self.own
        return False

    def name(self, path, number):
        """How to call a file: by its name, unless the name itself is a finding."""
        before = len(self.found)
        self.text(f"name of file {number}", path)
        return path if len(self.found) == before else f"file {number}"

    def wants(self, path, number):
        """Whether to read this file. A private one is not read; one on neither list is a finding, and read as if it were public."""
        place = self.places.of(path)
        if place is None:
            self.say(self.name(path, number), 0, f"on neither list: does it go public? Say so in {PLACES}")
        return place != "private"

    def file(self, path, number, data):
        if not self.wants(path, number):
            return
        where = self.name(path, number)
        if len(data) > MOST_BYTES:
            return self.say(where, 0, "larger than 5 MB")
        try:
            text = None if b"\0" in data else data.decode("utf-8")
        except UnicodeDecodeError:
            text = None
        if text is not None:
            self.text(where, text)
        elif hashlib.sha256(data).hexdigest() not in self.known:
            self.say(where, 0, "binary file nobody has looked at (see: check_private.py allow)")

    def person(self, where, line):
        """[line]: Name <address>, as Git keeps it."""
        name, _, address = line.partition("<")
        if not NO_REPLY.fullmatch(address.partition(">")[0].strip()):
            self.say(where, 0, "address that is not a no-reply address")
        # The account's own name before that same account's no-reply address says nothing the address does not say.
        account = ACCOUNT.fullmatch(address.partition(">")[0].strip())
        if account and account[1] == name.strip():
            return
        for _, number in self.words.find(name):
            self.say(where, 0, f"private word (line {number} of the list)")


def known(text):
    return [line.split()[0] for line in text.splitlines() if line.strip() and not line.startswith("#")]


# ---- What Git holds.

def blobs(shas, where=None):
    """The content of many Git objects at once."""
    out = git("cat-file", "--batch", data="".join(s + "\n" for s in shas).encode(), where=where)
    at = 0
    for sha in shas:
        end = out.index(b"\n", at)
        head = out[at:end].split()
        if len(head) != 3:
            raise SystemExit("Git has no object " + sha)
        size = int(head[2])
        yield out[end + 1:end + 1 + size]
        at = end + size + 2


def entries(raw):
    """(mode, sha, path) from the output of git diff --raw -z or git ls-tree -r -z."""
    fields = raw.decode("utf-8", "surrogateescape").split("\0")
    i = 0
    while i < len(fields) and fields[i]:
        if fields[i].startswith(":"):
            # A merge has one more mode and one more object for each further parent.
            parents = len(fields[i]) - len(fields[i].lstrip(":"))
            parts = fields[i][parents:].split()
            mode, sha, status = parts[parents], parts[2 * parents + 1], parts[-1]
            i += 1
            if status[0] in "RC":
                i += 1
            if status[0] != "D":
                yield mode, sha, fields[i]
        else:
            head, path = fields[i].split("\t", 1)
            mode, _, sha = head.split()[:3]
            yield mode, sha, path
        i += 1


def check_entries(check, items, where=None):
    items = [e for e in dict.fromkeys(items) if check.places.of(e[2]) != "private"]
    links = [e for e in items if e[0] == "160000"]
    for number, (_, _, path) in enumerate(links, 1):
        check.say(check.name(path, number), 0, "link to another repository")
    items = [e for e in items if e[0] != "160000"]
    shas = list(dict.fromkeys(e[1] for e in items))
    content = dict(zip(shas, blobs(shas, where))) if shas else {}
    for number, (_, sha, path) in enumerate(items, 1):
        check.file(path, number, content[sha])


def check_commit(check, sha, seen, where=None):
    """Message, addresses and what the commit changes. Of a merge only what is in none of its parents."""
    short = "commit " + sha[:10]
    author, committer, message = git("show", "-s", "--format=%an <%ae>%x00%cn <%ce>%x00%B", sha, where=where).decode("utf-8", "replace").split("\0", 2)
    check.person(short + ", author", author)
    check.person(short + ", committer", committer)
    check.text(short + ", message", message)
    raw = git("diff-tree", "-r", "-c", "--root", "--no-commit-id", "--raw", "-z", "--no-abbrev", "--no-renames", sha, where=where)
    fresh = [e for e in entries(raw) if e not in seen]
    seen.update(fresh)
    check_entries(check, fresh, where)


def pushed(lines, remote, where=None):
    """(names of what is pushed, commits) from what Git tells its push hook."""
    names, commits = [], []
    for line in lines:
        parts = line.split()
        if len(parts) != 4 or parts[1] == NONE:
            continue
        names.append((parts[2], parts[1]))
        there = [f"--remotes={remote}"] if remote else []
        # What the other side has, as far as this checkout knows it.
        if parts[3] != NONE and git("rev-parse", "--verify", "--quiet", parts[3] + "^{commit}", where=where, fail=False):
            there.append(parts[3])
        commits += git("rev-list", "--reverse", parts[1], *(["--not"] + there if there else []), where=where).decode().split()
    return names, list(dict.fromkeys(commits))


def folder_files(folder):
    inside = git("rev-parse", "--show-toplevel", where=folder, fail=False).decode().strip()
    if inside and Path(inside).resolve() == folder.resolve():
        names = git("ls-files", "-co", "--exclude-standard", "-z", where=folder).decode("utf-8", "surrogateescape").split("\0")
        paths = [folder / n for n in sorted(set(names)) if n]
    else:
        paths = sorted(p for p in folder.rglob("*") if ".git" not in p.relative_to(folder).parts)
    for path in paths:
        if path.is_symlink():
            yield path.relative_to(folder).as_posix(), os.readlink(path).encode()
        elif path.is_file():
            yield path.relative_to(folder).as_posix(), path.read_bytes()


def list_in(folder):
    path = folder / KNOWN
    return known(path.read_text(encoding="utf-8")) if path.is_file() else []


# ---- The log of the hooks.

class Log:
    """One line each: time, stage, file, kind, result. It lies in .local and never holds what was found."""

    def __init__(self, path):
        self.path = path

    def add(self, stage, where, kind, result):
        self.path.parent.mkdir(parents=True, exist_ok=True)
        now = datetime.datetime.now().astimezone().isoformat(timespec="seconds")
        with self.path.open("a", encoding="utf-8") as out:
            out.write("\t".join((now, stage, where, kind, result)) + "\n")

    def rows(self):
        if not self.path.is_file():
            return []
        return [r for r in (line.split("\t") for line in self.path.read_text(encoding="utf-8").splitlines()) if len(r) == 5]


def tree_now():
    """The content of the commit being made, to know it again when it is pushed."""
    return "tree " + git("write-tree").decode().strip()[:12]


def summary(log):
    rows = log.rows()
    if not rows:
        return print("The hooks have not written anything yet.")
    count = collections.Counter((r[1], r[4]) for r in rows if r[4] == "passed")
    print(f"{rows[0][0][:16].replace('T', ' ')} to {rows[-1][0][:16].replace('T', ' ')}")
    print(f"Commits that passed: {count['message', 'passed']}. Pushes that passed: {count['push', 'passed']}.")
    for result, title in (("stopped", "Findings that stopped something"), ("let through", "Let through by hand"), ("noticed", "Noticed at a push")):
        kinds = collections.Counter(re.sub(r" \(line \d+ of the list\)", "", r[3]) for r in rows if r[4] == result)
        print(f"{title}: {sum(kinds.values())}" + "".join(f"\n  {n} × {kind}" for kind, n in kinds.most_common()))


def allow(files):
    folder = top()
    path = folder / KNOWN
    old = path.read_text(encoding="utf-8") if path.is_file() else "# Binary files somebody has looked at: checksum and name. Add one with tools/check_private.py allow FILE\n"
    have = set(known(old))
    for name in files:
        file = Path(name).resolve()
        digest = hashlib.sha256(file.read_bytes()).hexdigest()
        if digest not in have:
            have.add(digest)
            old += f"{digest}  {file.relative_to(folder.resolve()).as_posix()}\n"
            Log(private_folder() / "private-check.log").add("allow", file.relative_to(folder.resolve()).as_posix(), "binary file", "let through")
    path.write_text(old, encoding="utf-8")
    print(f"Written to {KNOWN}. Commit it together with the files.")


HOOK = """#!/bin/sh
# Written by tools/check_private.py hooks. A worktree uses its own copy of the check, an older one that of the original checkout.
top="$(git rev-parse --show-toplevel)"
main="$(dirname "$(git rev-parse --path-format=absolute --git-common-dir)")"
for here in "$top" "$main"; do
  [ -f "$here/tools/check_private.py" ] && exec python3 "$here/tools/check_private.py" %s
done
echo "tools/check_private.py is missing, so nothing was checked and nothing goes on." >&2
exit 1
"""
HOOKS = {"pre-commit": "staged", "pre-merge-commit": "staged", "commit-msg": 'message "$1"', "pre-push": 'push --remote "$1"'}


def hooks():
    if git("config", "core.hooksPath", fail=False).strip():
        raise SystemExit("This repository keeps its hooks somewhere else (git config core.hooksPath). Nothing was changed.")
    folder = Path(git("rev-parse", "--path-format=absolute", "--git-common-dir").decode().strip()) / "hooks"
    for name in HOOKS:
        if (folder / name).exists() and "tools/check_private.py" not in (folder / name).read_text(encoding="utf-8", errors="replace"):
            raise SystemExit(f"There is another {name} hook already. Nothing was changed.")
    folder.mkdir(exist_ok=True)
    for name, what in HOOKS.items():
        (folder / name).write_text(HOOK % what, encoding="utf-8")
        (folder / name).chmod(0o755)
    print("The checks now run before every commit and push, in this checkout and all its worktrees.")


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("what", choices=["folder", "commit", "since", "staged", "message", "push", "text", "allow", "hooks", "summary"])
    parser.add_argument("rest", nargs="*")
    parser.add_argument("--words", metavar="FILE")
    parser.add_argument("--remote", default="", help=argparse.SUPPRESS)
    args = parser.parse_args(argv)
    if args.what == "allow":
        return allow(args.rest)
    if args.what == "hooks":
        return hooks()
    log = Log(private_folder() / "private-check.log")
    if args.what == "summary":
        return summary(log)

    origin = git("config", "remote.origin.url", fail=False).decode().strip()
    own = re.search(r"github\.com[:/]([\w.-]+/[\w.-]+?)(?:\.git)?/?$", origin)
    check = Check(private_words(args.words), own.group(1) if own else "", list_in(ROOT) + list_in(top()), places())
    one = args.rest[0] if args.rest else ""
    passed = ""
    if args.what == "folder":
        folder = Path(one or top()).resolve()
        if not folder.is_dir():
            raise SystemExit("There is no such folder.")
        check.known |= set(list_in(folder))
        if folder != top().resolve():
            check.places = Places()  # Another folder is taken as it is.
        for number, (path, data) in enumerate(folder_files(folder), 1):
            check.file(path, number, data)
    elif args.what == "commit":
        sha = git("rev-parse", "--verify", (one or "HEAD") + "^{commit}").decode().strip()
        check_commit(check, sha, set())
        check_entries(check, entries(git("ls-tree", "-r", "-z", "--full-tree", sha)))
    elif args.what == "since":
        if not one:
            raise SystemExit("Since which commit or date?")
        start = git("rev-parse", "--verify", "--quiet", one + "^{commit}", fail=False).decode().strip()
        if not start and not re.fullmatch(r"\d{4}-\d\d-\d\d(?:[T ]\d\d:\d\d(?::\d\d)?)?", one):
            raise SystemExit("That is neither a commit nor a date like 2026-12-23.")
        commits = git("rev-list", "--reverse", *([start + "..HEAD"] if start else ["--since=" + (one if len(one) > 10 else one + " 00:00"), "HEAD"])).decode().split()
        seen = set()
        for sha in commits:
            check_commit(check, sha, seen)
        print(f"{len(commits)} commits checked again.")
    elif args.what == "staged":
        for who in ("AUTHOR", "COMMITTER"):
            check.person("this commit's " + who.lower(), git("var", f"GIT_{who}_IDENT").decode("utf-8", "replace"))
        check_entries(check, entries(git("diff", "--cached", "--raw", "-z", "--no-abbrev", "--no-renames", "--diff-filter=d")))
    elif args.what == "message":
        if not one:
            raise SystemExit("Which file holds the message?")
        check.text("commit message", SCISSORS.split(Path(one).read_text(encoding="utf-8", errors="replace"))[0])
        passed = tree_now()
    elif args.what == "text":
        check.text("text", sys.stdin.buffer.read().decode("utf-8", "replace"))
    else:
        if one:
            names, commits = [], git("rev-list", "--reverse", one).decode().split()
        else:
            names, commits = pushed(sys.stdin.read().splitlines(), args.remote)
        for number, (name, sha) in enumerate(names, 1):
            check.text(f"name of branch or tag {number}", name)
            if git("cat-file", "-t", sha).strip() == b"tag":
                tag = git("cat-file", "tag", sha).decode("utf-8", "replace")
                head, _, message = tag.partition("\n\n")
                for line in head.splitlines():
                    if line.startswith("tagger "):
                        check.person(f"tag {number}, tagger", line[7:])
                check.text(f"tag {number}, message", message)
        seen, before = set(), {r[2] for r in log.rows() if r[1] == "message" and r[4] in ("passed", "passed by hand")}
        for sha in commits:
            check_commit(check, sha, seen)
            if not one and "tree " + git("show", "-s", "--format=%T", sha).decode().strip()[:12] not in before:
                log.add("push", "commit " + sha[:10], "made without the check at the commit", "noticed")
        passed = f"{len(commits)} commits"

    hook = args.what in ("staged", "message", "push")
    if not check.found:
        if passed and hook:
            log.add(args.what, passed, "", "passed")
        return None if hook else print("Nothing private found.")
    through = hook and os.environ.get("AIRHAND_LET_THROUGH") == "yes"
    for where, line, kind in check.found:
        place = where + (f":{line}" if line else "")
        print(f"{place}: {kind}", file=sys.stderr)
        if hook or args.what == "text":
            log.add(args.what, place, kind, "let through" if through else "stopped")
    if through:
        if passed:
            log.add(args.what, passed, "", "passed by hand")
        return print(f"{len(check.found)} found and let through by hand. The log keeps that.", file=sys.stderr)
    print(f"{len(check.found)} found. Nothing may be published like this.", file=sys.stderr)
    return 1


if __name__ == "__main__":
    sys.exit(main())
