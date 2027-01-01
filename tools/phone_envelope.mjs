// Encrypt inside the Keychain reader. The parent only receives RSA ciphertext.
import { constants, createPublicKey, publicEncrypt } from "node:crypto";
import { execFileSync } from "node:child_process";
import { readFileSync } from "node:fs";

let value;
try {
  const [mode, nonce] = process.argv.slice(2);
  if (!["direct", "anthropic", "google", "envelope"].includes(mode) || !/^[0-9a-f]{32}$/.test(nonce)) throw Error();
  const key = createPublicKey({
    key: Buffer.from(readFileSync(0, "ascii").trim(), "base64"),
    format: "der", type: "spki"
  });
  if (key.asymmetricKeyType !== "rsa" || key.asymmetricKeyDetails.modulusLength !== 3072) throw Error();
  if (mode === "envelope") value = Buffer.from("sk-" + nonce);
  else value = execFileSync("/usr/bin/security", [
    "find-generic-password", "-a", "Airhand", "-s", { anthropic: "dev.airhand.anthropic", google: "dev.airhand.gemini" }[mode] ?? "dev.airhand.openai", "-w"
  ], { stdio: ["ignore", "pipe", "ignore"], timeout: 30000 });
  let n = value.length;
  while (n && (value[n - 1] === 10 || value[n - 1] === 13)) n--;
  const starts = { anthropic: ["sk-ant-"], google: ["AQ.", "AIza"] }[mode] ?? ["sk-"];
  if (n < 20 || n > 318 || n === 128 || !starts.some((s) => value.subarray(0, s.length).equals(Buffer.from(s)))) throw Error();
  process.stdout.write(publicEncrypt({
    key, padding: constants.RSA_PKCS1_OAEP_PADDING, oaepHash: "sha256"
  }, value.subarray(0, n)));
} catch {
  process.stderr.write("Could not seal the selected credential.\n");
  process.exitCode = 1;
} finally {
  value?.fill(0);
}
