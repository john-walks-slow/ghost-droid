/**
 * Lightweight, zero-dependency MCP OAuth 2.1 + PKCE (S256) implementation
 * using standard Web Crypto API (compatible with Cloudflare Workers & Node 20+).
 *
 * Implements:
 * - RFC 9728 Protected Resource Metadata (/.well-known/oauth-protected-resource*)
 * - RFC 8414 Authorization Server Metadata (/.well-known/oauth-authorization-server)
 * - RFC 7591 Dynamic Client Registration (POST /oauth/register)
 * - OAuth 2.1 Authorization Code + PKCE S256 (GET/POST /oauth/authorize, POST /oauth/token)
 * - Stateless HMAC-SHA256 signed access & refresh tokens keyed by HUB_AUTH_TOKEN
 *   (rotating HUB_AUTH_TOKEN automatically invalidates all previously issued tokens).
 */

export const OAUTH_ACCESS_TOKEN_TTL_SECONDS = 30 * 24 * 60 * 60; // 30 days
export const OAUTH_REFRESH_TOKEN_TTL_SECONDS = 90 * 24 * 60 * 60; // 90 days
export const OAUTH_AUTH_CODE_TTL_MS = 5 * 60 * 1000; // 5 minutes

export interface OAuthClientRecord {
  clientId: string;
  clientName: string;
  redirectUris: string[];
  createdAt: number;
}

export interface OAuthAuthCodeRecord {
  code: string;
  clientId: string;
  redirectUri: string;
  codeChallenge: string;
  scope: string;
  resource?: string;
  expiresAt: number;
  used: boolean;
}

export interface OAuthStorage {
  getClient(clientId: string): Promise<OAuthClientRecord | null>;
  putClient(record: OAuthClientRecord): Promise<void>;
  getAuthCode(code: string): Promise<OAuthAuthCodeRecord | null>;
  putAuthCode(record: OAuthAuthCodeRecord): Promise<void>;
  deleteAuthCode(code: string): Promise<void>;
}

interface SignedTokenPayload {
  typ: "access" | "refresh";
  cid: string;
  scp: string;
  iat: number;
  exp: number;
}

function base64UrlEncode(bytes: Uint8Array): string {
  let bin = "";
  for (let i = 0; i < bytes.length; i++) {
    bin += String.fromCharCode(bytes[i]);
  }
  return btoa(bin).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/g, "");
}

function base64UrlDecode(str: string): Uint8Array | null {
  try {
    const padded = str.replace(/-/g, "+").replace(/_/g, "/") + "===".slice((str.length + 3) % 4);
    const bin = atob(padded);
    const bytes = new Uint8Array(bin.length);
    for (let i = 0; i < bin.length; i++) {
      bytes[i] = bin.charCodeAt(i);
    }
    return bytes;
  } catch {
    return null;
  }
}

export function randomBase64Url(numBytes = 24): string {
  const bytes = new Uint8Array(numBytes);
  globalThis.crypto.getRandomValues(bytes);
  return base64UrlEncode(bytes);
}

export function timingSafeStringEqual(a: string, b: string): boolean {
  const enc = new TextEncoder();
  const ab = enc.encode(a);
  const bb = enc.encode(b);
  const maxLen = Math.max(ab.length, bb.length);
  let diff = ab.length ^ bb.length;
  for (let i = 0; i < maxLen; i++) {
    diff |= (ab[i] ?? 0) ^ (bb[i] ?? 0);
  }
  return diff === 0;
}

async function importHmacKey(secret: string): Promise<CryptoKey> {
  const enc = new TextEncoder();
  return globalThis.crypto.subtle.importKey(
    "raw",
    enc.encode(`ghostdroid-oauth-v1:${secret}`),
    { name: "HMAC", hash: "SHA-256" },
    false,
    ["sign", "verify"]
  );
}

async function signToken(prefix: string, payload: SignedTokenPayload, secret: string): Promise<string> {
  const enc = new TextEncoder();
  const body = base64UrlEncode(enc.encode(JSON.stringify(payload)));
  const key = await importHmacKey(secret);
  const sigBuf = await globalThis.crypto.subtle.sign("HMAC", key, enc.encode(`${prefix}.${body}`));
  const sig = base64UrlEncode(new Uint8Array(sigBuf));
  return `${prefix}.${body}.${sig}`;
}

async function verifySignedToken(
  token: string,
  expectedPrefix: string,
  expectedTyp: "access" | "refresh",
  secret: string,
  nowSec = Math.floor(Date.now() / 1000)
): Promise<SignedTokenPayload | null> {
  const parts = token.split(".");
  if (parts.length !== 3) return null;
  const [prefix, body, sig] = parts;
  if (prefix !== expectedPrefix || !body || !sig) return null;

  const sigBytes = base64UrlDecode(sig);
  if (!sigBytes) return null;

  const enc = new TextEncoder();
  const key = await importHmacKey(secret);
  const valid = await globalThis.crypto.subtle.verify(
    "HMAC",
    key,
    sigBytes as BufferSource,
    enc.encode(`${prefix}.${body}`)
  );
  if (!valid) return null;

  const payloadBytes = base64UrlDecode(body);
  if (!payloadBytes) return null;
  try {
    const payload = JSON.parse(new TextDecoder().decode(payloadBytes)) as SignedTokenPayload;
    if (payload.typ !== expectedTyp) return null;
    if (typeof payload.exp !== "number" || nowSec >= payload.exp) return null;
    return payload;
  } catch {
    return null;
  }
}

export async function verifyPkceS256(codeVerifier: string, expectedChallenge: string): Promise<boolean> {
  if (!codeVerifier || !expectedChallenge) return false;
  const digest = await globalThis.crypto.subtle.digest("SHA-256", new TextEncoder().encode(codeVerifier));
  const computed = base64UrlEncode(new Uint8Array(digest));
  return timingSafeStringEqual(computed, expectedChallenge);
}

/**
 * Dual-track Bearer authorization:
 * Accepts either the static HUB_AUTH_TOKEN OR an HMAC-signed OAuth 2.1 access token.
 */
export async function verifyClientBearerToken(
  providedToken: string,
  hubAuthToken: string,
  nowSec = Math.floor(Date.now() / 1000)
): Promise<boolean> {
  const token = providedToken.trim();
  if (!token || !hubAuthToken) return false;
  if (timingSafeStringEqual(token, hubAuthToken)) return true;
  if (token.startsWith("gd_oa.")) {
    const payload = await verifySignedToken(token, "gd_oa", "access", hubAuthToken, nowSec);
    return payload !== null;
  }
  return false;
}

export function buildWwwAuthenticateHeader(origin: string, resourcePath = "/mcp"): string {
  const cleanPath = resourcePath.startsWith("/") ? resourcePath : `/${resourcePath}`;
  const metaPath =
    cleanPath === "/mcp"
      ? "/.well-known/oauth-protected-resource"
      : `/.well-known/oauth-protected-resource${cleanPath}`;
  return `Bearer resource_metadata="${origin}${metaPath}"`;
}

export function buildProtectedResourceMetadata(origin: string, resourcePath = "/mcp"): Record<string, unknown> {
  const cleanPath = resourcePath.startsWith("/") ? resourcePath : `/${resourcePath}`;
  return {
    resource: `${origin}${cleanPath}`,
    authorization_servers: [origin],
    bearer_methods_supported: ["header"],
    scopes_supported: ["mcp"],
  };
}

export function buildAuthorizationServerMetadata(origin: string): Record<string, unknown> {
  return {
    issuer: origin,
    authorization_endpoint: `${origin}/oauth/authorize`,
    token_endpoint: `${origin}/oauth/token`,
    registration_endpoint: `${origin}/oauth/register`,
    response_types_supported: ["code"],
    grant_types_supported: ["authorization_code", "refresh_token"],
    code_challenge_methods_supported: ["S256"],
    token_endpoint_auth_methods_supported: ["none", "client_secret_post", "client_secret_basic"],
    scopes_supported: ["mcp"],
  };
}

export function isAllowedRedirectUri(raw: string): boolean {
  try {
    const u = new URL(raw);
    if (u.protocol === "https:") return true;
    if (u.protocol === "http:" && (u.hostname === "localhost" || u.hostname === "127.0.0.1")) {
      return true;
    }
    return false;
  } catch {
    return false;
  }
}

function escapeHtml(s: string): string {
  return s
    .replace(/&/g, "&amp;")
    .replace(/</g, "&lt;")
    .replace(/>/g, "&gt;")
    .replace(/"/g, "&quot;")
    .replace(/'/g, "&#39;");
}

export function renderAuthorizeHtml(params: {
  clientName: string;
  clientId: string;
  redirectUri: string;
  state: string;
  codeChallenge: string;
  codeChallengeMethod: string;
  scope: string;
  resource: string;
  error?: string;
}): string {
  const errHtml = params.error
    ? `<div class="err">${escapeHtml(params.error)}</div>`
    : "";
  return `<!DOCTYPE html>
<html lang="en">
<head>
  <meta charset="utf-8" />
  <meta name="viewport" content="width=device-width, initial-scale=1" />
  <title>Authorize GhostDroid MCP</title>
  <style>
    :root { color-scheme: light dark; }
    * { box-sizing: border-box; }
    body {
      margin: 0; min-height: 100vh; display: flex; align-items: center; justify-content: center;
      font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif;
      background: #f5f6f8; color: #1a1c1e; padding: 20px;
    }
    @media (prefers-color-scheme: dark) {
      body { background: #121316; color: #e3e2e6; }
      .card { background: #1e2025 !important; border-color: #2f3239 !important; }
      input { background: #14161a !important; color: #e3e2e6 !important; border-color: #3a3d45 !important; }
      .btn-deny { background: #2b2e35 !important; color: #e3e2e6 !important; }
    }
    .card {
      width: 100%; max-width: 400px; background: #fff; border: 1px solid #e1e3e8;
      border-radius: 20px; padding: 28px; box-shadow: 0 8px 30px rgba(0,0,0,0.06);
    }
    h1 { margin: 0 0 8px; font-size: 20px; font-weight: 600; }
    p { margin: 0 0 18px; font-size: 14px; line-height: 1.5; opacity: 0.8; }
    .client { font-weight: 600; color: #2563eb; }
    label { display: block; font-size: 13px; font-weight: 500; margin-bottom: 6px; }
    input[type="password"] {
      width: 100%; padding: 11px 12px; font-size: 15px; border: 1px solid #cfd4dc;
      border-radius: 12px; outline: none; margin-bottom: 16px;
    }
    input[type="password"]:focus { border-color: #2563eb; }
    .err {
      background: #fee2e2; color: #991b1b; padding: 10px 12px; border-radius: 10px;
      font-size: 13px; margin-bottom: 14px;
    }
    .actions { display: flex; gap: 10px; }
    button {
      flex: 1; padding: 11px 14px; font-size: 14px; font-weight: 600; border: none;
      border-radius: 12px; cursor: pointer;
    }
    .btn-allow { background: #2563eb; color: #fff; }
    .btn-deny { background: #e5e7eb; color: #1f2937; }
    .hint { margin-top: 14px; font-size: 12px; opacity: 0.65; }
  </style>
</head>
<body>
  <div class="card">
    <h1>Authorize GhostDroid Hub</h1>
    <p><span class="client">${escapeHtml(params.clientName)}</span> wants to access your connected Android device(s) via MCP.</p>
    ${errHtml}
    <form method="POST" action="/oauth/authorize">
      <input type="hidden" name="client_id" value="${escapeHtml(params.clientId)}" />
      <input type="hidden" name="redirect_uri" value="${escapeHtml(params.redirectUri)}" />
      <input type="hidden" name="state" value="${escapeHtml(params.state)}" />
      <input type="hidden" name="code_challenge" value="${escapeHtml(params.codeChallenge)}" />
      <input type="hidden" name="code_challenge_method" value="${escapeHtml(params.codeChallengeMethod)}" />
      <input type="hidden" name="scope" value="${escapeHtml(params.scope)}" />
      <input type="hidden" name="resource" value="${escapeHtml(params.resource)}" />
      <label for="token">Hub Access Key (HUB_AUTH_TOKEN / 访问密钥)</label>
      <input id="token" name="hub_token" type="password" placeholder="Enter your HUB_AUTH_TOKEN" autocomplete="current-password" autofocus />
      <div class="actions">
        <button class="btn-deny" type="submit" name="decision" value="deny">Deny</button>
        <button class="btn-allow" type="submit" name="decision" value="allow">Approve</button>
      </div>
    </form>
    <div class="hint">Rotating HUB_AUTH_TOKEN in Cloudflare immediately revokes all authorized clients.</div>
  </div>
</body>
</html>`;
}

export function renderHubHomeHtml(origin: string, connectedDevices: number, version: string): string {
  return `<!DOCTYPE html>
<html lang="en">
<head>
  <meta charset="utf-8" />
  <meta name="viewport" content="width=device-width, initial-scale=1" />
  <title>GhostDroid Hub</title>
  <style>
    :root { color-scheme: light dark; }
    body {
      margin: 0; min-height: 100vh; display: flex; align-items: center; justify-content: center;
      font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif;
      background: #f5f6f8; color: #1a1c1e; padding: 20px;
    }
    @media (prefers-color-scheme: dark) {
      body { background: #121316; color: #e3e2e6; }
      .card { background: #1e2025 !important; border-color: #2f3239 !important; }
      code { background: #14161a !important; }
    }
    .card {
      width: 100%; max-width: 480px; background: #fff; border: 1px solid #e1e3e8;
      border-radius: 20px; padding: 28px; box-shadow: 0 8px 30px rgba(0,0,0,0.06);
    }
    .badge {
      display: inline-block; padding: 4px 10px; border-radius: 999px; font-size: 12px;
      font-weight: 600; background: #dcfce7; color: #166534; margin-bottom: 12px;
    }
    h1 { margin: 0 0 8px; font-size: 22px; }
    p { margin: 0 0 14px; font-size: 14px; line-height: 1.55; opacity: 0.85; }
    code {
      display: block; padding: 10px 12px; border-radius: 10px; background: #f1f3f5;
      font-size: 13px; word-break: break-all; margin: 8px 0 16px;
    }
    a { color: #2563eb; text-decoration: none; font-weight: 500; }
  </style>
</head>
<body>
  <div class="card">
    <div class="badge">● Running · v${escapeHtml(version)}</div>
    <h1>GhostDroid Hub</h1>
    <p>Connected Android devices: <strong>${connectedDevices}</strong></p>
    <p>In the GhostDroid Android app, open <strong>远程中继 → 配置</strong> and paste this Hub URL along with your <code>HUB_AUTH_TOKEN</code>:</p>
    <code>${escapeHtml(origin)}</code>
    <p>MCP Endpoint (Bearer Token or OAuth 2.1):</p>
    <code>${escapeHtml(origin)}/mcp</code>
    <p><a href="https://github.com/john-walks-slow/ghost-droid" target="_blank" rel="noreferrer">GitHub &amp; Setup Guide ↗</a></p>
  </div>
</body>
</html>`;
}

export interface OAuthHttpRequest {
  method: string;
  path: string;
  origin: string;
  url: URL;
  headers: Headers;
  readBodyText: () => Promise<string>;
}

export interface OAuthHttpResponse {
  status: number;
  headers: Record<string, string>;
  body: string;
}

const OAUTH_CORS_HEADERS: Record<string, string> = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Methods": "GET, POST, OPTIONS",
  "Access-Control-Allow-Headers": "Authorization, Content-Type, Accept",
};

function jsonResp(status: number, data: unknown, extraHeaders: Record<string, string> = {}): OAuthHttpResponse {
  return {
    status,
    headers: {
      ...OAUTH_CORS_HEADERS,
      "Content-Type": "application/json; charset=utf-8",
      "Cache-Control": "no-store",
      ...extraHeaders,
    },
    body: JSON.stringify(data),
  };
}

function htmlResp(status: number, html: string): OAuthHttpResponse {
  return {
    status,
    headers: {
      "Content-Type": "text/html; charset=utf-8",
      "Cache-Control": "no-store",
    },
    body: html,
  };
}

function redirectResp(location: string): OAuthHttpResponse {
  return {
    status: 302,
    headers: {
      Location: location,
      "Cache-Control": "no-store",
    },
    body: "",
  };
}

/**
 * Handles all OAuth 2.1 discovery, registration, authorization, and token routes.
 * Returns null if the path is not an OAuth route.
 */
export async function handleOAuthRequest(
  req: OAuthHttpRequest,
  storage: OAuthStorage,
  hubAuthToken: string,
  nowMs = Date.now()
): Promise<OAuthHttpResponse | null> {
  const { method, path, origin, url } = req;

  // 1. RFC 9728 Protected Resource Metadata (exact or path-suffixed)
  if (
    method === "GET" &&
    (path === "/.well-known/oauth-protected-resource" ||
      path.startsWith("/.well-known/oauth-protected-resource/"))
  ) {
    const suffix = path.slice("/.well-known/oauth-protected-resource".length) || "/mcp";
    return jsonResp(200, buildProtectedResourceMetadata(origin, suffix));
  }

  // 2. RFC 8414 Authorization Server Metadata (+ OpenID alias)
  if (
    method === "GET" &&
    (path === "/.well-known/oauth-authorization-server" ||
      path === "/.well-known/openid-configuration")
  ) {
    return jsonResp(200, buildAuthorizationServerMetadata(origin));
  }

  // 3. RFC 7591 Dynamic Client Registration
  if (path === "/oauth/register") {
    if (method !== "POST") {
      return jsonResp(405, { error: "invalid_request", error_description: "Use POST" });
    }
    let body: Record<string, unknown>;
    try {
      body = JSON.parse(await req.readBodyText()) as Record<string, unknown>;
    } catch {
      return jsonResp(400, { error: "invalid_client_metadata", error_description: "Invalid JSON" });
    }

    const rawUris = body.redirect_uris;
    if (!Array.isArray(rawUris) || rawUris.length === 0) {
      return jsonResp(400, {
        error: "invalid_redirect_uri",
        error_description: "redirect_uris must be a non-empty array",
      });
    }
    const redirectUris: string[] = [];
    for (const u of rawUris) {
      if (typeof u !== "string" || !isAllowedRedirectUri(u)) {
        return jsonResp(400, {
          error: "invalid_redirect_uri",
          error_description: `Invalid redirect_uri: ${String(u)}`,
        });
      }
      redirectUris.push(u);
    }

    const clientName =
      typeof body.client_name === "string" && body.client_name.trim()
        ? body.client_name.trim().slice(0, 80)
        : "MCP Client";
    const clientId = `gd_client_${randomBase64Url(16)}`;
    const issuedAt = Math.floor(nowMs / 1000);

    await storage.putClient({
      clientId,
      clientName,
      redirectUris,
      createdAt: nowMs,
    });

    return jsonResp(201, {
      client_id: clientId,
      client_id_issued_at: issuedAt,
      client_name: clientName,
      redirect_uris: redirectUris,
      grant_types: ["authorization_code", "refresh_token"],
      response_types: ["code"],
      token_endpoint_auth_method: "none",
    });
  }

  // 4. OAuth 2.1 Authorization Endpoint (GET renders form, POST validates HUB_AUTH_TOKEN)
  if (path === "/oauth/authorize") {
    if (method === "GET") {
      const responseType = url.searchParams.get("response_type") ?? "";
      const clientId = url.searchParams.get("client_id") ?? "";
      const redirectUri = url.searchParams.get("redirect_uri") ?? "";
      const state = url.searchParams.get("state") ?? "";
      const codeChallenge = url.searchParams.get("code_challenge") ?? "";
      const codeChallengeMethod = (url.searchParams.get("code_challenge_method") ?? "S256").toUpperCase();
      const scope = url.searchParams.get("scope") ?? "mcp";
      const resource = url.searchParams.get("resource") ?? "";

      if (responseType !== "code") {
        return jsonResp(400, { error: "unsupported_response_type", error_description: "Only response_type=code is supported" });
      }
      if (!clientId || !redirectUri || !isAllowedRedirectUri(redirectUri)) {
        return jsonResp(400, { error: "invalid_request", error_description: "Missing or invalid client_id / redirect_uri" });
      }
      if (!codeChallenge || codeChallengeMethod !== "S256") {
        return jsonResp(400, { error: "invalid_request", error_description: "PKCE code_challenge with S256 is required" });
      }

      const client = await storage.getClient(clientId);
      if (client && !client.redirectUris.includes(redirectUri)) {
        return jsonResp(400, { error: "invalid_request", error_description: "redirect_uri not registered for client" });
      }

      return htmlResp(
        200,
        renderAuthorizeHtml({
          clientName: client?.clientName ?? clientId,
          clientId,
          redirectUri,
          state,
          codeChallenge,
          codeChallengeMethod,
          scope,
          resource,
        })
      );
    }

    if (method === "POST") {
      const raw = await req.readBodyText();
      const form = new URLSearchParams(raw);
      const clientId = form.get("client_id") ?? "";
      const redirectUri = form.get("redirect_uri") ?? "";
      const state = form.get("state") ?? "";
      const codeChallenge = form.get("code_challenge") ?? "";
      const codeChallengeMethod = (form.get("code_challenge_method") ?? "S256").toUpperCase();
      const scope = form.get("scope") ?? "mcp";
      const resource = form.get("resource") ?? "";
      const decision = form.get("decision") ?? "deny";
      const providedToken = (form.get("hub_token") ?? "").trim();

      if (!clientId || !redirectUri || !isAllowedRedirectUri(redirectUri) || !codeChallenge || codeChallengeMethod !== "S256") {
        return jsonResp(400, { error: "invalid_request", error_description: "Invalid authorization parameters" });
      }

      const client = await storage.getClient(clientId);
      if (client && !client.redirectUris.includes(redirectUri)) {
        return jsonResp(400, { error: "invalid_request", error_description: "redirect_uri mismatch" });
      }

      if (decision !== "allow") {
        const target = new URL(redirectUri);
        target.searchParams.set("error", "access_denied");
        if (state) target.searchParams.set("state", state);
        return redirectResp(target.toString());
      }

      if (!hubAuthToken || !timingSafeStringEqual(providedToken, hubAuthToken)) {
        return htmlResp(
          401,
          renderAuthorizeHtml({
            clientName: client?.clientName ?? clientId,
            clientId,
            redirectUri,
            state,
            codeChallenge,
            codeChallengeMethod,
            scope,
            resource,
            error: "Invalid HUB_AUTH_TOKEN. Please check your Hub Access Key and try again.",
          })
        );
      }

      const code = `gd_code_${randomBase64Url(24)}`;
      await storage.putAuthCode({
        code,
        clientId,
        redirectUri,
        codeChallenge,
        scope,
        ...(resource ? { resource } : {}),
        expiresAt: nowMs + OAUTH_AUTH_CODE_TTL_MS,
        used: false,
      });

      const target = new URL(redirectUri);
      target.searchParams.set("code", code);
      if (state) target.searchParams.set("state", state);
      return redirectResp(target.toString());
    }

    return jsonResp(405, { error: "invalid_request", error_description: "Use GET or POST" });
  }

  // 5. OAuth 2.1 Token Endpoint
  if (path === "/oauth/token") {
    if (method !== "POST") {
      return jsonResp(405, { error: "invalid_request", error_description: "Use POST" });
    }

    const raw = await req.readBodyText();
    const contentType = (req.headers.get("Content-Type") ?? "").toLowerCase();
    let params: Record<string, string> = {};
    if (contentType.includes("application/json")) {
      try {
        const parsed = JSON.parse(raw) as Record<string, unknown>;
        for (const [k, v] of Object.entries(parsed)) {
          if (typeof v === "string") params[k] = v;
        }
      } catch {
        return jsonResp(400, { error: "invalid_request", error_description: "Invalid JSON body" });
      }
    } else {
      const form = new URLSearchParams(raw);
      form.forEach((v, k) => {
        params[k] = v;
      });
    }

    // Support HTTP Basic client_id extraction if omitted from body
    if (!params.client_id) {
      const auth = req.headers.get("Authorization") ?? "";
      if (auth.startsWith("Basic ")) {
        try {
          const decoded = atob(auth.slice(6).trim());
          const colon = decoded.indexOf(":");
          if (colon > 0) params.client_id = decodeURIComponent(decoded.slice(0, colon));
        } catch {
          // Ignore malformed Basic header
        }
      }
    }

    const grantType = params.grant_type ?? "";
    const nowSec = Math.floor(nowMs / 1000);

    if (grantType === "authorization_code") {
      const code = params.code ?? "";
      const redirectUri = params.redirect_uri ?? "";
      const codeVerifier = params.code_verifier ?? "";
      const clientId = params.client_id ?? "";

      if (!code || !codeVerifier) {
        return jsonResp(400, { error: "invalid_request", error_description: "Missing code or code_verifier" });
      }

      const record = await storage.getAuthCode(code);
      if (!record || record.used || nowMs > record.expiresAt) {
        if (record) await storage.deleteAuthCode(code);
        return jsonResp(400, { error: "invalid_grant", error_description: "Invalid or expired authorization code" });
      }

      if (clientId && clientId !== record.clientId) {
        return jsonResp(400, { error: "invalid_grant", error_description: "client_id mismatch" });
      }
      if (redirectUri && redirectUri !== record.redirectUri) {
        return jsonResp(400, { error: "invalid_grant", error_description: "redirect_uri mismatch" });
      }

      const pkceOk = await verifyPkceS256(codeVerifier, record.codeChallenge);
      if (!pkceOk) {
        return jsonResp(400, { error: "invalid_grant", error_description: "PKCE verification failed" });
      }

      await storage.deleteAuthCode(code);

      const accessToken = await signToken(
        "gd_oa",
        {
          typ: "access",
          cid: record.clientId,
          scp: record.scope || "mcp",
          iat: nowSec,
          exp: nowSec + OAUTH_ACCESS_TOKEN_TTL_SECONDS,
        },
        hubAuthToken
      );
      const refreshToken = await signToken(
        "gd_rt",
        {
          typ: "refresh",
          cid: record.clientId,
          scp: record.scope || "mcp",
          iat: nowSec,
          exp: nowSec + OAUTH_REFRESH_TOKEN_TTL_SECONDS,
        },
        hubAuthToken
      );

      return jsonResp(200, {
        access_token: accessToken,
        token_type: "Bearer",
        expires_in: OAUTH_ACCESS_TOKEN_TTL_SECONDS,
        refresh_token: refreshToken,
        scope: record.scope || "mcp",
      });
    }

    if (grantType === "refresh_token") {
      const refreshToken = params.refresh_token ?? "";
      const payload = await verifySignedToken(refreshToken, "gd_rt", "refresh", hubAuthToken, nowSec);
      if (!payload) {
        return jsonResp(400, { error: "invalid_grant", error_description: "Invalid or expired refresh_token" });
      }

      const newAccessToken = await signToken(
        "gd_oa",
        {
          typ: "access",
          cid: payload.cid,
          scp: payload.scp || "mcp",
          iat: nowSec,
          exp: nowSec + OAUTH_ACCESS_TOKEN_TTL_SECONDS,
        },
        hubAuthToken
      );
      const newRefreshToken = await signToken(
        "gd_rt",
        {
          typ: "refresh",
          cid: payload.cid,
          scp: payload.scp || "mcp",
          iat: nowSec,
          exp: nowSec + OAUTH_REFRESH_TOKEN_TTL_SECONDS,
        },
        hubAuthToken
      );

      return jsonResp(200, {
        access_token: newAccessToken,
        token_type: "Bearer",
        expires_in: OAUTH_ACCESS_TOKEN_TTL_SECONDS,
        refresh_token: newRefreshToken,
        scope: payload.scp || "mcp",
      });
    }

    return jsonResp(400, { error: "unsupported_grant_type", error_description: `Unsupported grant_type: ${grantType}` });
  }

  return null;
}
