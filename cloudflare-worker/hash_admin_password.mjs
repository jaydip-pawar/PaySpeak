#!/usr/bin/env node
/**
 * Generates a salted PBKDF2-SHA256 hash string for Cloudflare Worker secret ADMIN_PASSWORD_HASH.
 * Format: pbkdf2-sha256$<iterations>$<saltHex>$<hashHex>
 *
 * Usage (interactive prompt, password never echoed or stored in shell history):
 *   node cloudflare-worker/hash_admin_password.mjs
 */
import crypto from "node:crypto";
import readline from "node:readline";

const ITERATIONS = 100_000;
const SALT_BYTES = 16;
const KEY_BYTES = 32;

function hashPassword(password) {
  const salt = crypto.randomBytes(SALT_BYTES);
  const derived = crypto.pbkdf2Sync(password, salt, ITERATIONS, KEY_BYTES, "sha256");
  return `pbkdf2-sha256$${ITERATIONS}$${salt.toString("hex")}$${derived.toString("hex")}`;
}

function readHidden(promptText) {
  return new Promise((resolve) => {
    const rl = readline.createInterface({
      input: process.stdin,
      output: process.stdout,
      terminal: true,
    });
    const origWrite = rl._writeToOutput.bind(rl);
    rl._writeToOutput = (str) => {
      if (str.includes("\n") || str.includes("\r")) origWrite(str);
      else if (rl.stdoutMuted) origWrite("*");
      else origWrite(str);
    };
    rl.stdoutMuted = false;
    rl.question(promptText, (answer) => {
      rl.close();
      process.stdout.write("\n");
      resolve(answer);
    });
    rl.stdoutMuted = true;
  });
}

const pw = await readHidden("Enter new PaySpeak Admin Password: ");
if (!pw || pw.length < 12) {
  console.error("ERROR: Choose a password of at least 12 characters.");
  process.exit(1);
}
const confirm = await readHidden("Confirm Admin Password: ");
if (pw !== confirm) {
  console.error("ERROR: Passwords do not match.");
  process.exit(1);
}
console.log("\nCopy this value and run:");
console.log("  npx wrangler secret put ADMIN_LOGIN_ID");
console.log("  npx wrangler secret put ADMIN_PASSWORD_HASH\n");
console.log(hashPassword(pw));
