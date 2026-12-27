/**
 * Isomorphic Crockford Base32 short pairing code generator, normalizer,
 * and rate-limit helpers for GhostDroid v0.4.
 * Works identically in Node.js (20+) and Cloudflare Workers / Durable Objects.
 */

export const PAIRING_ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ";
export const PAIRING_CODE_LENGTH = 6;
export const PAIRING_TTL_MS = 300_000;
export const PAIRING_TTL_SECONDS = 300;
export const PAIRING_MAX_FAILED_ATTEMPTS = 20;
export const PAIRING_RATE_WINDOW_MS = 300_000;

export interface PairingCodeRecord {
  code: string;
  deviceName?: string;
  createdAt: number;
  expiresAt: number;
  used: boolean;
}

export interface PairingRateLimitRecord {
  count: number;
  windowStart: number;
}

const VALID_CHAR_SET = new Set(PAIRING_ALPHABET.split(""));

/**
 * Generates a cryptographically random 6-character Crockford Base32 code.
 * Because PAIRING_ALPHABET has length 32 (divides 256 evenly), `byte & 31`
 * produces a uniform distribution with zero modulo bias.
 *
 * Accepts an optional `fillRandomBytes` function for runtimes (such as Node 18)
 * where `globalThis.crypto.getRandomValues` is not exposed globally.
 */
export function generatePairingCode(fillRandomBytes?: (bytes: Uint8Array) => void): string {
  const bytes = new Uint8Array(PAIRING_CODE_LENGTH);
  if (fillRandomBytes) {
    fillRandomBytes(bytes);
  } else {
    globalThis.crypto.getRandomValues(bytes);
  }
  let out = "";
  for (let i = 0; i < PAIRING_CODE_LENGTH; i++) {
    out += PAIRING_ALPHABET[bytes[i] & 31];
  }
  return out;
}

/**
 * Formats a normalized 6-character code for human display as `XXX-XXX`.
 */
export function formatPairingCode(code: string): string {
  const clean = normalizePairingCode(code);
  if (clean.length !== PAIRING_CODE_LENGTH) return clean;
  return `${clean.slice(0, 3)}-${clean.slice(3)}`;
}

/**
 * Normalizes user-entered pairing code:
 * trims whitespace, uppercases, strips hyphens/spaces, and maps
 * visually ambiguous characters (O -> 0, I -> 1, L -> 1).
 */
export function normalizePairingCode(raw: string): string {
  return raw
    .trim()
    .toUpperCase()
    .replace(/[-\s]+/g, "")
    .replace(/O/g, "0")
    .replace(/[IL]/g, "1");
}

/**
 * Checks whether a normalized code is exactly 6 Crockford Base32 characters.
 */
export function isValidPairingCode(normalizedCode: string): boolean {
  if (normalizedCode.length !== PAIRING_CODE_LENGTH) return false;
  for (let i = 0; i < normalizedCode.length; i++) {
    if (!VALID_CHAR_SET.has(normalizedCode[i])) return false;
  }
  return true;
}

export function createPairingRecord(
  deviceName?: string,
  now: number = Date.now(),
  code: string = generatePairingCode()
): PairingCodeRecord {
  const trimmedName = deviceName?.trim();
  return {
    code,
    ...(trimmedName ? { deviceName: trimmedName } : {}),
    createdAt: now,
    expiresAt: now + PAIRING_TTL_MS,
    used: false,
  };
}

export function isRateLimited(
  record: PairingRateLimitRecord | undefined,
  now: number = Date.now()
): boolean {
  if (!record) return false;
  if (now - record.windowStart >= PAIRING_RATE_WINDOW_MS) return false;
  return record.count >= PAIRING_MAX_FAILED_ATTEMPTS;
}

export function recordFailedAttempt(
  record: PairingRateLimitRecord | undefined,
  now: number = Date.now()
): PairingRateLimitRecord {
  if (!record || now - record.windowStart >= PAIRING_RATE_WINDOW_MS) {
    return { count: 1, windowStart: now };
  }
  return { count: record.count + 1, windowStart: record.windowStart };
}
