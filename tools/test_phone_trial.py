"""Host checks for the one-shot isolated phone test. No emulator or credential access."""
import subprocess
import unittest
from unittest.mock import DEFAULT, Mock, call, patch

import phone_trial as trial


class TrialTests(unittest.TestCase):
    def test_only_the_address_of_the_sign_in_is_allowed(self):
        use = b'123: 1a00 |0010: const-string v0, "http://127.0.0.1:" // string@0d9b'
        sign_in = b"1: |[1] dev.airhand.phone.ChatGptSignIn.<init>:(Ljava/lang/String;I)V"
        safe = [sign_in, use]
        self.assertTrue(trial.address_constants(safe))
        for why, lines in {
                "missing": [], "missing there": [sign_in], "twice": safe + [use],
                "twice in the class": safe + [b"2: |[2] dev.airhand.phone.ChatGptSignIn.start:()V", use],
                "elsewhere in the class": [b"2: |[2] dev.airhand.phone.ChatGptSignIn.start:()V", use],
                "in another class": [b"3: |[3] dev.airhand.phone.PhoneService.<init>:()V", use],
                "in another class too": safe + [b"3: |[3] dev.airhand.phone.PhoneService.bridge:()V", use],
                "in a library": safe + [b"4: |[4] com.google.common.net.InetAddresses.<clinit>:()V", use.replace(b"http://", b"").replace(b"1:", b"1")],
                "the plain number": [sign_in, use.replace(b"http://", b"").replace(b".1:", b".1")],
                "with a port": [sign_in, use.replace(b".1:", b".1:7777")],
                "with more before it": [sign_in, use.replace(b"http:", b"ws:")],
                "a longer number": [sign_in, use.replace(b".1:", b".10:")]}.items():
            self.assertFalse(trial.address_constants(lines), why)
        with self.assertRaises(RuntimeError):
            trial.check_loopback(b"127.0.0.1 127.0.0.1")

    @patch("phone_trial.check_device")
    @patch("phone_trial.shell")
    @patch("phone_trial.adb")
    def test_guard(self, adb, shell, device):
        adb.return_value = ""
        shell.side_effect = ["0", "  Accounts: 0", "true"]
        trial.guard()
        device.assert_called_once()
        for accounts in ["Accounts: 1", "Accounts: 0\nAccounts: 0", "unavailable"]:
            shell.side_effect = ["0", accounts]
            with self.assertRaises(RuntimeError):
                trial.guard()
        shell.side_effect = ["0", "Accounts: 0", "true"]
        adb.return_value = "tcp:7777"
        with self.assertRaises(RuntimeError):
            trial.guard()
        adb.return_value = ""
        with patch("smoke.AVD", "Airhand_Lab2"), patch("smoke.SERIAL", "emulator-5586"):
            shell.side_effect = ["0", "  Accounts: 0", "true"]
            trial.guard()
        with patch("smoke.AVD", "Airhand_Lab2"), patch("smoke.SERIAL", "emulator-5582"):
            shell.side_effect = ["0", "  Accounts: 0", "true"]
            with self.assertRaises(RuntimeError):
                trial.guard()

    @patch("phone_trial.clean", return_value=True)
    @patch("phone_trial.guard")
    @patch("phone_trial.adb", return_value="Success")
    @patch("phone_trial.shell")
    def test_install_guards_the_device_and_refuses_an_unfinished_trial(self, shell, adb, guard, clean):
        shell.return_value = "/data/user/0/" + trial.PACKAGE
        trial.install()
        guard.assert_called_once()
        self.assertEqual([call("run-as", trial.PACKAGE, "pwd"),
                          call("run-as", trial.PACKAGE, "mkdir", "-p", "no_backup", "cache")], shell.call_args_list[-2:])
        self.assertEqual(2, adb.call_count)
        clean.return_value = False
        with self.assertRaises(RuntimeError):
            trial.install()

    def test_no_key_in_audit_error(self):
        key = ("sk-" + "x"*32).encode()
        for blob in [key, key.decode().encode("utf-16le")]:
            with self.assertRaises(RuntimeError) as error:
                trial.check_content(blob, key)
            self.assertNotIn("xxxx", str(error.exception))
        with self.assertRaises(RuntimeError):
            trial.check_content(key)
        trial.check_content(b"ordinary text", key)

    def test_result_requires_android_success(self):
        raw = "INSTRUMENTATION_RESULT: passed=envelope\nINSTRUMENTATION_CODE: -1\n"
        trial.check_ok(trial.results(raw), raw, "envelope")
        with self.assertRaises(RuntimeError):
            trial.check_ok(trial.results(raw), raw, "direct")
        with self.assertRaises(RuntimeError):
            trial.check_ok(trial.results(raw), raw.replace("-1", "0"), "envelope")

    def test_no_release_on_uncertain_usage(self):
        ledger = Mock()
        for counts in ("", "0,0,0,0", "2,200,40,123", "1,230,777,999", "1,0,1,2", "1,123,1,-2"):
            self.assertFalse(trial.settle(ledger, "trial", {"usage": counts}))
        ledger.settle.assert_not_called()

    @patch("builtins.print")
    def test_settle_one_conservative_decision(self, output):
        ledger = Mock()
        ledger.settle.return_value = 800
        self.assertTrue(trial.settle(ledger, "abc", {"usage": "1,200,30,1620"}))
        ledger.settle.assert_called_once_with("abc", {
            "input_tokens": 200, "output_tokens": 30,
            "input_tokens_details": {"cache_write_tokens": 200}})
        output.assert_called_once()


class DirectTrialTests(unittest.TestCase):
    def setUp(self):
        # Stub the entire host boundary, including install, audit, credential handoff and adb.
        mocks = patch.multiple(trial, audit_apks=DEFAULT, install=DEFAULT, Usage=DEFAULT, approved_limits=DEFAULT,
                               subprocess=DEFAULT, offer=DEFAULT, envelope=DEFAULT, guard=DEFAULT,
                               clean=DEFAULT, audit_after=DEFAULT, shell=DEFAULT, adb=DEFAULT)
        self.host = mocks.start()
        self.addCleanup(mocks.stop)
        quiet = patch("builtins.print")
        self.output = quiet.start()
        self.addCleanup(quiet.stop)
        self.host["clean"].return_value = True
        self.ledger = self.host["Usage"].return_value
        self.ledger.settle.return_value = 800
        self.process = self.host["subprocess"]
        self.process.run.return_value.returncode = 0
        self.child = self.process.Popen.return_value

    def probe(self, code="-1", live=True, **changes):
        fields = dict(passed="direct" if live else "envelope", verified="place-and-locality" if live else None,
                      expired="refused", cleanup="removed", usage="1,200,30,842" if live else "0,0,0,0")
        fields.update(changes)
        raw = "".join(f"INSTRUMENTATION_RESULT: {key}={value}\n" for key, value in fields.items() if value is not None)
        self.child.poll.side_effect = [None, 0]
        self.child.communicate.return_value = (raw + f"INSTRUMENTATION_CODE: {code}\n", None)
        trial.trial(live)

    def test_one_call_is_reserved_before_transfer_and_audited(self):
        def transfer(*args, **kwargs):
            self.ledger.reserve.assert_called_once()
            return Mock(returncode=0)

        self.process.run.side_effect = transfer
        self.probe()
        nonce = self.ledger.reserve.call_args.args[0]
        self.assertEqual(trial.instrument("direct", nonce), self.process.Popen.call_args.args[0])
        self.ledger.reserve.assert_called_once_with(nonce, nonce, self.host["approved_limits"].return_value,
                                                    model=trial.DEFAULT_PLANNER)
        self.ledger.settle.assert_called_once()
        self.ledger.db.close.assert_called_once()
        self.host["audit_after"].assert_called_once_with(nonce, True)
        self.assertIn("PASS", str(self.output.call_args_list))

    def test_a_denied_reservation_sends_nothing(self):
        self.ledger.reserve.side_effect = RuntimeError("planning limit")
        with self.assertRaisesRegex(RuntimeError, "planning limit"):
            self.probe()
        self.process.run.assert_not_called()
        self.host["audit_after"].assert_called_once()

    def test_unconfirmed_usage_keeps_the_hold(self):
        for usage in (None, "1,0,0,0", "2,200,30,123", "1,200,999,120"):
            self.probe(usage=usage)
        self.ledger.settle.assert_not_called()

    def test_unverified_result_fails_and_hides_diagnostics(self):
        for problem in [dict(passed="envelope"), dict(code="0"), dict(verified="other"), dict(expired=""),
                        dict(cleanup=""), dict(passed=None, failure="private: text"), dict(passed=None, blocked="private error body")]:
            with self.subTest(problem=problem), self.assertRaises(RuntimeError):
                self.probe(**problem)
        self.assertNotIn("private", str(self.output.call_args_list))
        self.assertNotIn("PASS", str(self.output.call_args_list))

    def test_free_trial_uses_disposable_envelope_and_no_ledger(self):
        self.probe(live=False)
        self.host["Usage"].assert_not_called()
        self.host["approved_limits"].assert_not_called()
        nonce = self.host["envelope"].call_args.args[1]
        self.host["envelope"].assert_called_once_with("envelope", nonce, self.host["offer"].return_value)
        self.host["audit_after"].assert_called_once_with(nonce, False)
        self.assertIn("envelope", self.process.Popen.call_args.args[0])

    def test_interrupted_or_timed_out_probe_retains_hold_and_recovers_owned_files(self):
        for error in (KeyboardInterrupt(), subprocess.TimeoutExpired("adb", 65)):
            self.child.communicate.side_effect = error
            self.child.poll.side_effect = [None, None]
            self.host["clean"].side_effect = [False, True]
            self.process.check_output.return_value = (
                "INSTRUMENTATION_RESULT: passed=cleanup\nINSTRUMENTATION_CODE: -1\n")
            with self.assertRaises(type(error)):
                trial.trial(True)
            nonce = self.ledger.reserve.call_args.args[0]
            self.host["shell"].assert_called_with("am", "force-stop", trial.PACKAGE)
            self.process.check_output.assert_called_with(trial.instrument("cleanup", nonce), text=True, timeout=15)
            self.host["audit_after"].assert_called_with(nonce, True)
        self.assertEqual(2, self.ledger.reserve.call_count)
        self.assertEqual(2, self.process.Popen.call_count)
        self.assertEqual(2, self.host["audit_after"].call_count)
        self.ledger.settle.assert_not_called()

    def test_scan_runs_even_if_cleanup_fails(self):
        self.host["clean"].return_value = False
        self.process.check_output.side_effect = RuntimeError("cleanup failed")
        with self.assertRaisesRegex(RuntimeError, "cleanup failed"):
            self.probe()
        self.host["audit_after"].assert_called_once()
