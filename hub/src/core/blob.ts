/**
 * Isomorphic Temporary Binary Blob Relay constants and helpers for GhostDroid v0.6.1.
 * Zero Node-only imports — runs identically on Node.js and Cloudflare Workers / Durable Objects.
 */

export const BLOB_TTL_MS = 10 * 60 * 1000;
export const BLOB_TTL_SECONDS = 10 * 60;
export const BLOB_MAX_BYTES = 64 * 1024 * 1024;
/** 512 KB chunk size keeps SQLite DO values well under the 2 MB per-value limit. */
export const BLOB_CHUNK_BYTES = 512 * 1024;
export const BLOB_ID_BYTES = 24;

const BLOB_ID_RE = /^[A-Za-z0-9_-]{32}$/;

function bytesToBase64Url(bytes: Uint8Array): string {
  let binary = "";
  for (let i = 0; i < bytes.length; i++) {
    binary += String.fromCharCode(bytes[i]);
  }
  return btoa(binary).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
}

/**
 * Generates a URL-safe random 24-byte base64url ID (32 characters, 192-bit entropy).
 * Acts as an unguessable short-lived capability token for GET /blob/:id.
 */
export function generateBlobId(fillRandomBytes?: (bytes: Uint8Array) => void): string {
  const bytes = new Uint8Array(BLOB_ID_BYTES);
  if (fillRandomBytes) {
    fillRandomBytes(bytes);
  } else {
    globalThis.crypto.getRandomValues(bytes);
  }
  return bytesToBase64Url(bytes);
}

/**
 * Validates that a blob ID is a well-formed 32-character base64url capability token.
 */
export function isValidBlobId(id: string): boolean {
  return BLOB_ID_RE.test(id);
}

/**
 * Sanitizes a user-supplied filename for safe use in Content-Disposition headers.
 * Strips directory components, control chars, quotes, and falls back to "blob.bin".
 */
export function sanitizeFilename(name: string | null | undefined): string {
  if (!name) return "blob.bin";
  // Strip any Unix or Windows path prefix
  const base = name.split(/[/\\]/).pop() ?? "";
  // Remove control characters, quotes, semicolons, and header-unsafe chars
  const cleaned = base
    .replace(/[\x00-\x1f\x7f"';<>:|?*]/g, "_")
    .trim()
    .replace(/^\.+/, "")
    .slice(0, 128)
    .trim();
  return cleaned || "blob.bin";
}
