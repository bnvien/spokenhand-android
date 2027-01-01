"""Every planted secret is invented and put together here, so that this file passes its own check."""
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

import check_private as c

HERE = Path(__file__).resolve().parent
KEY = "sk-" + "proj-" + "Ab1" * 9
PLANTED = [
    ("key", "key = " + KEY), ("key", "ghp" + "_" + "a1B2" * 9), ("key", "AKIA" + "ABCD" * 4), ("key", "AIza" + "x" * 35), ("key", "key=AQ" + "." + "aB3_-" * 10),
    ("private key", "-----BEGIN " + "RSA PRIVATE KEY-----"), ("private key", "-----BEGIN " + "PRIVATE KEY-----"),
    ("email address", "write to someone" + "@" + "mailhost.co"), ("home folder", "/Users" + "/someone/project"),
    ("home folder", "/home" + "/someone/x"), ("home folder", "C:" + "\\Users\\someone"),
    ("phone serial number", "id R" + "5CT12ABCDE"), ("phone serial number", "adb " + "-s 1A2B3C4D shell"),
    ("private network address", "http://192" + ".168.7.20:80"), ("private network address", "10" + ".1.2.3"), ("private network address", "100" + ".99.1.2"),
    ("link to tickets elsewhere", "https://github.com" + "/someone/Airhand/issues/12"), ("link to tickets elsewhere", "github.com" + "/users/someone/projects/2"),
]
CLEAN = ["pat@example.com", "this@ChatActivity.menu", "10.0.2.2", "version 10.1.2", "192.0.2.1", "adb -s emulator-5582 shell", "/Users/Shared/x",
         "https://github.com/microsoft/onnxruntime/blob/main/README.md", "task-force-" + "a" * 30, "R" + "0000000000", "airhand-dev@users.noreply.github.com", "noreply@github.com",
         "https://github.com" + "/our/airhand/issues/3", "def test_the_long_name_of_a_test_with_many_words_in_it():"]
OURS = "airhand-dev@users.noreply.github.com"
LIST = ["Quillon Marsh", "", "# a remark", "Đỗ Thúy Vân", "+1 (202) 555-0147", "ab", "the bakery behind the old mill"]


class TextTest(unittest.TestCase):
    def found(self, text, words=(), where="file"):
        check = c.Check(c.Words(words), "our/Airhand")
        check.text(where, text)
        return [(line, kind) for _, line, kind in check.found]

    def test_each_planted_secret_is_found_in_its_line(self):
        for kind, text in PLANTED:
            self.assertEqual([(2, kind)], self.found("one\n" + text + "\nthree"), kind)

    def test_ordinary_text_passes(self):
        for text in CLEAN:
            self.assertEqual([], self.found(text, LIST), text)

    def test_words_are_found_whatever_stands_between_the_letters(self):
        for text in ("Quillon Marsh", "QUILLON-MARSH", "quillonMarsh", "val quillon_marsh = 1", "Quillón  Marsh's", "// Quillon\n   // Marsh", "\"Quillon \" +\n \"Marsh\""):
            self.assertEqual([(1, "private word (line 1 of the list)")], self.found(text, LIST), text)
        self.assertEqual([(1, "private word (line 4 of the list)")], self.found("Do Thuy Van", LIST))
        self.assertEqual([(1, "private word (line 5 of the list)")], self.found("call +12025550147 now", LIST))
        self.assertEqual([(2, "private word (line 7 of the list)")], self.found("x\nThe bakery, behind\nthe old mill.", LIST))

    def test_a_word_inside_a_longer_word_is_not_it(self):
        for text in ("Quillons Marshland", "tranquillon marsh", "ab", "the bakery"):
            self.assertEqual([], self.found(text, LIST), text)

    def test_text_that_json_writes_with_escapes_is_read(self):
        self.assertEqual([(1, "private word (line 4 of the list)")], self.found(r'{"a":"\u0110\u1ed7 Th\u00fay\nV\u00e2n"}', LIST))
        self.assertEqual([(1, "home folder")], self.found(r'{"a":"\/Users' + r'\/someone"}'))

    def test_words_that_are_too_short_are_reported_and_left_out(self):
        self.assertEqual([6], c.Words(LIST).short)

    def test_large_and_binary_files(self):
        check = c.Check(c.Words([]), known=[c.hashlib.sha256(b"\0seen").hexdigest()])
        check.file("a.png", 1, b"\0new")
        check.file("b.png", 2, b"\0seen")
        check.file("c.txt", 3, b"a" * (c.MOST_BYTES + 1))
        self.assertEqual([("a.png", "binary file nobody has looked at (see: check_private.py allow)"), ("c.txt", "larger than 5 MB")], [(w, k) for w, _, k in check.found])


class HookTest(unittest.TestCase):
    """The real hooks in a repository of their own, with an invented list."""

    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.repo = Path(self.temp.name, "work")
        (self.repo / "tools").mkdir(parents=True)
        shutil.copy(HERE / "check_private.py", self.repo / "tools")
        self.env = {k: v for k, v in os.environ.items() if not k.startswith(("GIT_", "AIRHAND_"))} | {"GIT_CONFIG_GLOBAL": os.devnull, "GIT_CONFIG_SYSTEM": os.devnull}
        self.git("init", "-q", "-b", "main")
        self.git("config", "user.name", "Airhand Development")
        self.git("config", "user.email", OURS)
        self.write(".gitignore", ".local/\n__pycache__/\n")
        self.write(".local/private-words.txt", "\n".join(word if len(word) > 2 else "" for word in LIST))
        self.assertIn("now run", self.tool("hooks").stdout)
        self.assertEqual(0, self.commit().returncode)
        subprocess.run(["git", "init", "-q", "--bare", self.temp.name + "/far"], check=True, env=self.env)
        self.git("remote", "add", "origin", self.temp.name + "/far")
        self.assertEqual(0, self.git("push", "-q", "origin", "main", ok=False).returncode)

    def git(self, *args, ok=True, **more):
        return subprocess.run(["git", *args], cwd=self.repo, env=self.env | more, capture_output=True, text=True, check=ok)

    def tool(self, *args, **more):
        return subprocess.run(["python3", "tools/check_private.py", *args], cwd=self.repo, env=self.env, capture_output=True, text=True, **more)

    def write(self, name, text):
        path = self.repo / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(text) if isinstance(text, bytes) else path.write_text(text)

    def commit(self, message="A clean change", *more, **env):
        self.git("add", "-A")
        return self.git("commit", "-q", "-m", message, *more, ok=False, **env)

    def stopped(self, done, *parts):
        self.assertNotEqual(0, done.returncode)
        for part in parts:
            self.assertIn(part, done.stderr)
        for secret in ("uillon", "someone", KEY):
            self.assertNotIn(secret, done.stderr)

    def test_a_clean_commit_passes(self):
        self.write("a.txt", "Text Ari Lane")
        done = self.commit()
        self.assertEqual((0, ""), (done.returncode, done.stderr))

    def test_each_secret_stops_the_commit(self):
        for number, (kind, text) in enumerate(PLANTED + [("private word (line 1 of the list)", "quillon marsh")]):
            self.write("a.txt", "first\n" + text)
            with self.subTest(number):
                self.stopped(self.commit(), "a.txt:2: " + kind)

    def test_only_what_is_staged_counts(self):
        self.write("a.txt", "fine")
        self.git("add", "-A")
        self.write("a.txt", KEY)
        self.assertEqual(0, self.git("commit", "-q", "-m", "x", ok=False).returncode)
        self.write("b.txt", KEY)
        self.git("add", "b.txt")
        self.write("b.txt", "fine")
        self.stopped(self.git("commit", "-q", "-m", "x", ok=False), "b.txt:1: key")

    def test_a_file_name_is_checked_and_not_repeated(self):
        self.write("notes/Quillon-Marsh.txt", "x")
        self.stopped(self.commit(), "name of file 1:1: private word (line 1 of the list)")

    def test_a_new_picture_needs_a_yes(self):
        self.write("a.png", b"\0\1\2")
        self.stopped(self.commit(), "a.png: binary file")
        self.assertEqual(0, self.tool("allow", "a.png").returncode)
        self.assertEqual(0, self.commit().returncode)

    def test_messages_and_addresses(self):
        self.write("a.txt", "fine")
        self.stopped(self.commit("Fix\n\nfor Quillon Marsh"), "commit message:3: private word")
        self.stopped(self.commit("x", GIT_AUTHOR_EMAIL="someone" + "@" + "mailhost.co"), "this commit's author: address")
        self.stopped(self.commit("x", GIT_COMMITTER_EMAIL="someone" + "@" + "mailhost.co"), "this commit's committer: address")
        self.stopped(self.commit("x", GIT_AUTHOR_NAME="Quillon Marsh"), "this commit's author: private word")
        for own in ("12+them" + "@users.noreply.github.com", "noreply@github.com"):
            self.write("a.txt", own)
            self.assertEqual(0, self.commit("x", GIT_AUTHOR_EMAIL=own).returncode)

    def test_the_account_may_be_the_author_and_nothing_else(self):
        """A private word that is the account's name passes before that account's own address, and nowhere else."""
        account = {"GIT_AUTHOR_NAME": "quillonmarsh", "GIT_COMMITTER_NAME": "quillonmarsh"}
        own, other = "12+quillonmarsh" + "@users.noreply.github.com", "12+them" + "@users.noreply.github.com"
        self.write("a.txt", "fine")
        self.stopped(self.commit("x", **account, GIT_AUTHOR_EMAIL=other, GIT_COMMITTER_EMAIL=other), "this commit's author: private word")
        self.stopped(self.commit("by quillonmarsh", **account, GIT_AUTHOR_EMAIL=own, GIT_COMMITTER_EMAIL=own), "commit message:1: private word")
        self.assertEqual(0, self.commit("x", **account, GIT_AUTHOR_EMAIL=own, GIT_COMMITTER_EMAIL=own).returncode)
        self.write("b.txt", "quillonmarsh")
        self.stopped(self.commit("x", **account, GIT_AUTHOR_EMAIL=own, GIT_COMMITTER_EMAIL=own), "b.txt:1: private word")

    def test_a_push_checks_every_commit_it_sends(self):
        self.write("a.txt", "fine\n" + KEY)
        self.commit("x", "--no-verify")
        self.write("a.txt", "fine")
        self.assertEqual(0, self.commit().returncode)
        self.stopped(self.git("push", "origin", "main", ok=False), "a.txt:2: key")
        self.git("reset", "-q", "--hard", "origin/main")
        self.write("a.txt", "fine")
        self.commit("by Quillon Marsh", "--no-verify")
        self.stopped(self.git("push", "origin", "main", ok=False), "message:1: private word")
        self.git("commit", "-q", "--amend", "-m", "x", "--no-verify", GIT_COMMITTER_EMAIL="someone" + "@" + "mailhost.co")
        self.stopped(self.git("push", "origin", "main", ok=False), "committer: address")
        self.git("commit", "-q", "--amend", "-m", "x")
        self.stopped(self.git("push", "origin", "main:quillon-marsh", ok=False), "name of branch or tag 1")
        self.git("tag", "-a", "v1", "-m", "for Quillon Marsh")
        self.stopped(self.git("push", "origin", "v1", ok=False), "tag 1, message")
        self.assertEqual(0, self.git("push", "-q", "origin", "main", ok=False).returncode)

    def test_a_merge_is_checked_too(self):
        self.git("switch", "-q", "-c", "side")
        self.write("side.txt", "side")
        self.commit()
        self.git("switch", "-q", "main")
        self.write("main.txt", "main")
        self.commit()
        self.git("merge", "-q", "--no-commit", "side", ok=False)
        self.write("side.txt", KEY)
        self.commit("Merge", "--no-verify")
        self.stopped(self.git("push", "origin", "main", ok=False), "side.txt:1: key")

    def log(self):
        path = self.repo / ".local/private-check.log"
        return [line.split("\t")[1:] for line in path.read_text().splitlines()] if path.exists() else []

    def test_a_clean_merge_passes_without_a_word_about_old_files(self):
        self.git("switch", "-q", "-c", "side")
        self.write("side.txt", KEY)
        self.commit("x", "--no-verify")
        self.git("switch", "-q", "main")
        self.write("main.txt", "main")
        self.commit()
        self.git("merge", "-q", "--no-verify", "--no-ff", "-m", "Merge", "side")
        done = self.tool("since", "HEAD~1")
        self.assertEqual(1, done.stderr.count("side.txt:1: key"), done.stderr)

    def test_a_list_of_public_files_decides_what_is_read(self):
        self.write("tools/public_files.txt", "public tools/\npublic .gitignore\npublic app/\nprivate notes/\nprivate app/own.txt\n")
        self.assertEqual(0, self.commit().returncode)
        self.write("notes/a.md", KEY)
        self.write("app/own.txt", KEY)
        self.assertEqual(0, self.commit().returncode)
        self.write("app/a.txt", KEY)
        self.stopped(self.commit(), "app/a.txt:1: key")
        self.write("app/a.txt", "fine")
        self.write("new.txt", "fine")
        self.stopped(self.commit(), "new.txt: on neither list: does it go public?")
        (self.repo / "new.txt").unlink()
        self.assertEqual(0, self.commit().returncode)
        self.write("notes/b.md", "x")
        self.stopped(self.commit("for Quillon Marsh"), "commit message:1")

    def test_the_hooks_also_run_in_worktrees_and_in_old_ones(self):
        for name, before in (("new", "HEAD"), ("old", None)):
            place = Path(self.temp.name, name)
            self.git("worktree", "add", "-q", "--detach", str(place), "HEAD")
            if before is None:
                shutil.rmtree(place / "tools")
            (place / "a.txt").write_text(KEY)
            subprocess.run(["git", "add", "-A"], cwd=place, env=self.env, check=True)
            done = subprocess.run(["git", "commit", "-q", "-m", "x"], cwd=place, env=self.env, capture_output=True, text=True)
            self.stopped(done, "a.txt:1: key")
            (place / "a.txt").write_text("Quillon Marsh")
            subprocess.run(["git", "add", "-A"], cwd=place, env=self.env, check=True)
            self.stopped(subprocess.run(["git", "commit", "-q", "-m", "x"], cwd=place, env=self.env, capture_output=True, text=True), "a.txt:1: private word")
        self.assertEqual(4, sum(row[0] == "staged" for row in self.log()))

    def test_the_log_and_its_summary(self):
        self.write("a.txt", KEY + "\nQuillon Marsh")
        self.commit()
        self.assertEqual([["staged", "a.txt:1", "key", "stopped"], ["staged", "a.txt:2", "private word (line 1 of the list)", "stopped"]], self.log()[-2:])
        done = self.commit(AIRHAND_LET_THROUGH="yes")
        self.assertEqual(0, done.returncode)
        self.assertIn("let through by hand", done.stderr)
        self.write("a.txt", "fine")
        self.commit("x", "--no-verify")
        self.stopped(self.git("push", "origin", "main", ok=False), "a.txt:1: key")
        self.assertEqual(1, sum(row[3] == "noticed" for row in self.log()))
        self.assertEqual(0, self.git("push", "-q", "origin", "main", ok=False, AIRHAND_LET_THROUGH="yes").returncode)
        text = (self.repo / ".local/private-check.log").read_text()
        for secret in ("uillon", KEY):
            self.assertNotIn(secret, text)
        told = self.tool("summary").stdout
        for part in ("Commits that passed: 2.", "Pushes that passed: 1.", "Findings that stopped something: 4\n", "Let through by hand: 4\n", "2 × private word", "made without the check at the commit"):
            self.assertIn(part, told)

    def test_everything_since_a_commit_or_a_date_is_checked_again_with_new_words(self):
        self.write("a.txt", "the orange boat house")
        self.commit()
        self.write("a.txt", "fine")
        self.commit()
        for start in ("HEAD~2", "2020-01-01"):
            self.assertEqual(0, self.tool("since", start).returncode)
        with (self.repo / ".local/private-words.txt").open("a") as words:
            words.write("\nOrange boat-house\n")
        for start in ("HEAD~2", "2020-01-01"):
            self.stopped(self.tool("since", start), "a.txt:1: private word (line 8 of the list)")
        self.stopped(self.tool("since", "yesterday"), "neither a commit nor a date")

    def test_folder_commit_and_text(self):
        for args in (("folder",), ("commit",)):
            done = self.tool(*args)
            self.assertEqual((0, "Nothing private found.\n"), (done.returncode, done.stdout), done.stderr)
        self.stopped(self.tool("text", input="Hello\nQuillon Marsh"), "text:2: private word")
        self.write("a.json", '{"a": "' + KEY + '"}')
        self.stopped(self.tool("folder"), "a.json:1: key")

    def test_a_missing_list_is_said_and_the_rest_still_runs(self):
        (self.repo / ".local/private-words.txt").unlink()
        self.write("a.txt", "Quillon Marsh")
        done = self.commit()
        self.assertEqual(0, done.returncode)
        self.assertIn("No list of private words", done.stderr)
        self.write("a.txt", KEY)
        self.stopped(self.commit(), "No list of private words", "a.txt:1: key")


if __name__ == "__main__":
    unittest.main()
