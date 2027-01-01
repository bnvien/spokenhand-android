import subprocess
import unittest
from unittest.mock import patch
from save_key import store_and_verify


class KeyTests(unittest.TestCase):
    @patch("save_key.subprocess.run")
    def test_full_length_via_private_pipe(self, run):
        fake = "sk-proj-" + "x" * 185
        run.side_effect = [subprocess.CompletedProcess([], 0),
                           subprocess.CompletedProcess([], 0, fake.encode() + b"\n")]
        store_and_verify(fake)
        write, read = run.call_args_list
        self.assertEqual(write.args[0], ["/usr/bin/security", "-i"])
        self.assertEqual(bytes.fromhex(write.kwargs["input"].split()[-1].decode()), fake.encode())
        self.assertEqual(write.kwargs["stderr"], subprocess.DEVNULL)
        self.assertEqual(read.kwargs["stdout"], subprocess.PIPE)

    @patch("save_key.subprocess.run")
    def test_missing_or_truncated_value_never_written(self, run):
        for value in ("", "sk-proj-" + "x"*120, "sk-" + "x"*170 + "\nheader"):
            with self.assertRaises(ValueError):
                store_and_verify(value)
        run.assert_not_called()

    @patch("save_key.subprocess.run")
    def test_incomplete_readback_fails_without_exposing_input(self, run):
        fake = "sk-proj-" + "x" * 180
        run.side_effect = [subprocess.CompletedProcess([], 0),
                           subprocess.CompletedProcess([], 0, fake[:128].encode())]
        with self.assertRaises(RuntimeError) as error:
            store_and_verify(fake)
        self.assertNotIn(fake[:128], str(error.exception))

    @patch("save_key.subprocess.run")
    def test_each_provider_has_its_own_item(self, run):
        for provider, fake in (("gemini", "AIza" + "x" * 35), ("anthropic", "sk-ant-" + "x" * 90)):
            run.side_effect = [subprocess.CompletedProcess([], 0),
                               subprocess.CompletedProcess([], 0, fake.encode() + b"\n")]
            store_and_verify(fake, provider)
            write, read = run.call_args_list[-2:]
            self.assertIn(b"-s dev.airhand." + provider.encode() + b" ", write.kwargs["input"])
            self.assertIn("dev.airhand." + provider, read.args[0])
            self.assertNotIn(fake, str(write.args) + str(read.args))

    @patch("save_key.subprocess.run")
    def test_a_key_for_another_provider_is_refused(self, run):
        for provider, fake in (("gemini", "sk-proj-" + "x" * 150), ("gemini", "sk-ant-" + "x" * 90),
                               ("openai", "sk-ant-" + "x" * 90), ("anthropic", "AIza" + "x" * 35)):
            with self.assertRaises(ValueError):
                store_and_verify(fake, provider)
        run.assert_not_called()
