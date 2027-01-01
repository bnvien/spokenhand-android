"""Interactive macOS-only credential enrollment. Never pass the secret on a command line."""
import getpass
import hmac
import subprocess
import sys
import warnings


# Each provider has its own Keychain item. Adding one never changes another.
PROVIDERS = {"openai": ("OpenAI", "sk-"), "gemini": ("Gemini", ""), "anthropic": ("Anthropic", "sk-ant-")}


def store_and_verify(value, provider="openai"):
    name, prefix = PROVIDERS[provider]
    if not value.startswith(prefix) or not 30 <= len(value) <= 512 or not all(
            33 <= ord(ch) <= 126 for ch in value):
        raise ValueError(f"Expected a single {name} secret key. Nothing was stored.")
    other = [label for key, (label, start) in PROVIDERS.items() if key != provider and
             value.startswith(("sk-ant-",) if key == "anthropic" else ("sk-proj-",) if key == "openai" else ())]
    if other:
        raise ValueError(f"This looks like a key for {other[0]}, not {name}. Nothing was stored.")
    if value.startswith("sk-proj-") and len(value) == 128:
        raise ValueError("This looks like a truncated project key. Copy the complete original.")
    # macOS security's -w prompt uses getpass(3), which drops bytes past 128.
    # Pass hex data via a private pipe, never a shell, argv, environment, log or file.
    secret = value.encode("ascii")
    command = (b"add-generic-password -U -a Airhand -s dev.airhand." + provider.encode("ascii") + b" -X "
               + secret.hex().encode("ascii") + b"\n")
    write = subprocess.run(["/usr/bin/security", "-i"], input=command,
                           stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=60)
    if write.returncode:
        raise RuntimeError("Keychain did not accept the update.")
    check = subprocess.run(
        ["/usr/bin/security", "find-generic-password", "-a", "Airhand", "-s", "dev.airhand." + provider, "-w"],
        stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, timeout=60)
    if check.returncode or not hmac.compare_digest(check.stdout.rstrip(b"\r\n"), secret):
        raise RuntimeError("The saved key could not be verified. No API call was made.")


def main():
    provider = sys.argv[1] if len(sys.argv) == 2 else "openai"
    if len(sys.argv) > 2 or provider not in PROVIDERS or not sys.stdin.isatty() or sys.platform != "darwin":
        raise SystemExit("Run this script in Mac Terminal with openai, gemini or anthropic. Never add the key itself.")
    name = PROVIDERS[provider][0]
    print(f"This saves or replaces only SpokenHand’s {name} key in macOS Keychain.")
    try:
        with warnings.catch_warnings():
            warnings.simplefilter("error", getpass.GetPassWarning)
            value = getpass.getpass(f"Paste the full {name} key here (hidden), then press Return: ")
        store_and_verify(value, provider)
    except (KeyboardInterrupt, EOFError, getpass.GetPassWarning):
        raise SystemExit("Cancelled. No key was entered.")
    except (ValueError, RuntimeError) as error:
        raise SystemExit(str(error)) from None
    except (OSError, subprocess.TimeoutExpired):
        raise SystemExit("Could not access Keychain. Check the item before retrying.") from None
    print("Full key saved and verified locally. No API call was made.")


if __name__ == "__main__":
    main()
