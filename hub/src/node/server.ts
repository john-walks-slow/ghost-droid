/**
 * Node/VPS self-hosted Hub for Android ADB Gateway v0.3.
 * Single process serving:
 *   - WS   /agent/ws  (Reverse WebSocket connections from Android devices)
 *   - POST /mcp       (Streamable HTTP MCP endpoint for AI clients)
 *   - POST /pair      (Mint adbgw://pair?... URI for onboarding a new Android device)
 *   - GET  /health    (Liveness + connected device count)
 */
import crypto from "node:crypto";
if (!globalThis.crypto) { (globalThis as unknown as { crypto: unknown }).crypto = crypto.webcrypto; }
import fs from "node:fs";
import http from "node:http";
import os from "node:os";
import nodePath from "node:path";
import { WebSocket, WebSocketServer } from "ws";
import {
  BLOB_MAX_BYTES,
  BLOB_TTL_MS,
  BLOB_TTL_SECONDS,
  generateBlobId,
  isValidBlobId,
  sanitizeFilename,
} from "../core/blob.js";
import { handleDirectDeviceMcp, handleMcpRpc, SERVER_INFO } from "../core/mcp.js";
import {
  PAIRING_TTL_SECONDS,
  createPairingRecord,
  formatPairingCode,
  generatePairingCode,
  isRateLimited,
  isValidPairingCode,
  normalizePairingCode,
  recordFailedAttempt,
  type PairingCodeRecord,
  type PairingRateLimitRecord,
} from "../core/pairing.js";
import {
  buildPairingUri,
  DeviceRpcError,
  type AgentInboundMessage,
  type DeviceBridge,
  type DeviceMeta,
  type HttpProxyRequest,
  type HttpProxyRequestMessage,
  type HttpProxyResponse,
  type HubRuntimeConfig,
  type JsonRpcRequest,
  type RpcRequestMessage,
  type RpcSurface,
} from "../core/protocol.js";
import {
  buildWwwAuthenticateHeader,
  handleOAuthRequest,
  renderHubHomeHtml,
  verifyClientBearerToken,
  type OAuthAuthCodeRecord,
  type OAuthClientRecord,
  type OAuthStorage,
} from "../core/oauth.js";
import { handleRestRequest, REST_CORS_HEADERS } from "../core/rest.js";

export interface NodeHubOptions {
  host?: string;
  port?: number;
  hubAuthToken: string;
  deviceEnrollToken: string;
  publicWsUrl?: string;
  runtime?: HubRuntimeConfig;
  now?: () => number;
}

interface PendingRpc {
  resolve: (value: unknown) => void;
  reject: (reason: Error) => void;
  timer: NodeJS.Timeout;
}

interface ConnectedAgent {
  ws: WebSocket;
  meta: DeviceMeta;
}

interface BlobMeta {
  id: string;
  filename: string;
  contentType: string;
  size: number;
  expiresAt: number;
  filePath: string;
}

function safeEqual(a: string, b: string): boolean {
  const ab = Buffer.from(a);
  const bb = Buffer.from(b);
  if (ab.length !== bb.length) return false;
  return crypto.timingSafeEqual(ab, bb);
}

export class NodeHub implements DeviceBridge {
  private readonly agents = new Map<string, ConnectedAgent>();
  private readonly pending = new Map<string, PendingRpc>();
  private readonly sessions = new Set<string>();
  private readonly pairingCodes = new Map<string, PairingCodeRecord>();
  private readonly pairRateLimits = new Map<string, PairingRateLimitRecord>();
  private readonly blobs = new Map<string, BlobMeta>();
  private readonly oauthClients = new Map<string, OAuthClientRecord>();
  private readonly oauthCodes = new Map<string, OAuthAuthCodeRecord>();
  private readonly blobDir = nodePath.join(os.tmpdir(), "ghostdroid-blobs");
  public readonly server: http.Server;
  private readonly wss: WebSocketServer;
  private readonly opts: Required<Omit<NodeHubOptions, "publicWsUrl">> & { publicWsUrl?: string };

  constructor(options: NodeHubOptions) {
    this.opts = {
      host: options.host ?? "127.0.0.1",
      port: options.port ?? 8765,
      hubAuthToken: options.hubAuthToken,
      deviceEnrollToken: options.deviceEnrollToken,
      publicWsUrl: options.publicWsUrl,
      runtime: options.runtime ?? { guardrailMode: "off", preferredDisplay: "virtual" },
      now: options.now ?? (() => Date.now()),
    };

    this.server = http.createServer((req, res) => {
      void this.handleHttp(req, res);
    });
    this.wss = new WebSocketServer({ noServer: true, maxPayload: 32 * 1024 * 1024 });

    this.server.on("upgrade", (req, socket, head) => {
      const url = new URL(req.url ?? "/", `http://${req.headers.host ?? "localhost"}`);
      if (url.pathname !== "/agent/ws") {
        socket.write("HTTP/1.1 404 Not Found\r\n\r\n");
        socket.destroy();
        return;
      }
      this.wss.handleUpgrade(req, socket, head, (ws) => {
        this.attachAgentSocket(ws);
      });
    });
  }

  listDevices(): DeviceMeta[] {
    return Array.from(this.agents.values()).map((a) => ({ ...a.meta }));
  }

  invokeDevice(
    deviceId: string | undefined,
    method: string,
    params: Record<string, unknown>,
    timeoutMs = 30_000,
    surface?: RpcSurface
  ): Promise<unknown> {
    const target = this.resolveAgent(deviceId);
    const reqId = crypto.randomUUID();
    const frame: RpcRequestMessage = {
      type: "rpc_req",
      id: reqId,
      method,
      params,
      ...(surface ? { surface } : {}),
    };

    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => {
        this.pending.delete(reqId);
        reject(new Error(`RPC timeout (${timeoutMs}ms) on device '${target.meta.deviceId}' for '${method}'`));
      }, timeoutMs);

      this.pending.set(reqId, { resolve, reject, timer });
      try {
        target.ws.send(JSON.stringify(frame));
      } catch (err) {
        clearTimeout(timer);
        this.pending.delete(reqId);
        reject(err instanceof Error ? err : new Error(String(err)));
      }
    });
  }

  proxyHttp(
    deviceId: string | undefined,
    req: HttpProxyRequest,
    timeoutMs = 60_000
  ): Promise<HttpProxyResponse> {
    const target = this.resolveAgent(deviceId);
    const reqId = crypto.randomUUID();
    const frame: HttpProxyRequestMessage = {
      type: "http_req",
      id: reqId,
      method: req.method,
      path: req.path,
      ...(req.query ? { query: req.query } : {}),
      ...(req.headers && Object.keys(req.headers).length > 0 ? { headers: req.headers } : {}),
      ...(req.body !== undefined ? { body: req.body } : {}),
    };
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => {
        this.pending.delete(reqId);
        reject(new Error(`HTTP proxy timeout (${timeoutMs}ms) on device '${target.meta.deviceId}' for '${req.method} ${req.path}'`));
      }, timeoutMs);
      this.pending.set(reqId, {
        resolve: (v) => resolve(v as HttpProxyResponse),
        reject,
        timer,
      });
      try {
        target.ws.send(JSON.stringify(frame));
      } catch (err) {
        clearTimeout(timer);
        this.pending.delete(reqId);
        reject(err instanceof Error ? err : new Error(String(err)));
      }
    });
  }

  private resolveAgent(deviceId?: string): ConnectedAgent {
    if (deviceId) {
      const found = this.agents.get(deviceId);
      if (!found) {
        const online = Array.from(this.agents.keys()).join(", ") || "none";
        throw new Error(`Device '${deviceId}' is not connected. Online devices: ${online}`);
      }
      return found;
    }
    const first = this.agents.values().next().value as ConnectedAgent | undefined;
    if (!first) {
      throw new Error("No Android devices are currently connected to the Hub.");
    }
    return first;
  }

  private attachAgentSocket(ws: WebSocket): void {
    let registeredId: string | null = null;

    const authTimeout = setTimeout(() => {
      if (!registeredId) {
        ws.close(4001, "Registration timeout");
      }
    }, 10_000);

    ws.on("message", (data) => {
      let msg: AgentInboundMessage;
      try {
        msg = JSON.parse(data.toString("utf-8")) as AgentInboundMessage;
      } catch {
        return;
      }

      if (msg.type === "register") {
        if (!safeEqual(msg.token ?? "", this.opts.deviceEnrollToken)) {
          ws.send(JSON.stringify({ type: "error", code: "UNAUTHORIZED", message: "Invalid device token" }));
          ws.close(4003, "Unauthorized");
          return;
        }
        const devId = (msg.deviceId || "android").trim();
        const existing = this.agents.get(devId);
        if (existing && existing.ws !== ws) {
          existing.ws.close(4009, "Replaced by newer connection");
        }
        const now = new Date().toISOString();
        const meta: DeviceMeta = {
          deviceId: devId,
          model: msg.model || "Android",
          androidVersion: msg.androidVersion || "unknown",
          shizukuConnected: Boolean(msg.shizukuConnected),
          appVersion: msg.appVersion || "0.9.0",
          httpProxy: Boolean(msg.httpProxy),
          connectedAt: now,
          lastSeenAt: now,
        };
        registeredId = devId;
        clearTimeout(authTimeout);
        this.agents.set(devId, { ws, meta });
        ws.send(JSON.stringify({ type: "registered", ok: true, deviceId: devId }));
        return;
      }

      if (!registeredId) return;
      const agent = this.agents.get(registeredId);
      if (agent) {
        agent.meta.lastSeenAt = new Date().toISOString();
      }

      if (msg.type === "ping") {
        if (agent && typeof msg.shizukuConnected === "boolean") {
          agent.meta.shizukuConnected = msg.shizukuConnected;
        }
        ws.send(JSON.stringify({ type: "pong" }));
        return;
      }

      if (msg.type === "rpc_res") {
        const pending = this.pending.get(msg.id);
        if (!pending) return;
        clearTimeout(pending.timer);
        this.pending.delete(msg.id);
        if (msg.ok) {
          pending.resolve(msg.result);
        } else {
          pending.reject(new DeviceRpcError(msg.error || msg.errorCode || "Device RPC failed", msg.errorCode));
        }
      }

      if (msg.type === "http_res") {
        const pending = this.pending.get(msg.id);
        if (!pending) return;
        clearTimeout(pending.timer);
        this.pending.delete(msg.id);
        pending.resolve({
          status: msg.status,
          contentType: msg.contentType,
          headers: msg.headers,
          body: msg.body,
        });
      }
    });

    ws.on("close", () => {
      clearTimeout(authTimeout);
      if (registeredId) {
        const current = this.agents.get(registeredId);
        if (current && current.ws === ws) {
          this.agents.delete(registeredId);
        }
      }
    });
  }

  private oauthStorage(): OAuthStorage {
    return {
      getClient: async (clientId) => this.oauthClients.get(clientId) ?? null,
      putClient: async (record) => {
        this.oauthClients.set(record.clientId, record);
      },
      getAuthCode: async (code) => this.oauthCodes.get(code) ?? null,
      putAuthCode: async (record) => {
        this.oauthCodes.set(record.code, record);
      },
      deleteAuthCode: async (code) => {
        this.oauthCodes.delete(code);
      },
    };
  }

  private async isAuthorizedClient(req: http.IncomingMessage): Promise<boolean> {
    const auth = req.headers.authorization ?? "";
    if (!auth.startsWith("Bearer ")) return false;
    return verifyClientBearerToken(
      auth.slice(7).trim(),
      this.opts.hubAuthToken,
      Math.floor(this.opts.now() / 1000)
    );
  }

  private async checkBearer(
    req: http.IncomingMessage,
    res: http.ServerResponse,
    currentPath?: string
  ): Promise<boolean> {
    if (!(await this.isAuthorizedClient(req))) {
      const isMcpPath = currentPath === "/mcp" || (!!currentPath && /^\/d\/[^/]+\/mcp$/.test(currentPath));
      const wwwAuth = isMcpPath && currentPath
        ? buildWwwAuthenticateHeader(this.resolveOrigin(req), currentPath)
        : "Bearer";
      this.sendJson(res, 401, { error: "Unauthorized: Bearer token required" }, { "WWW-Authenticate": wwwAuth });
      return false;
    }
    return true;
  }

  private async isAuthorizedForBlob(req: http.IncomingMessage, url: URL): Promise<boolean> {
    const auth = req.headers.authorization ?? "";
    const token = auth.startsWith("Bearer ")
      ? auth.slice(7).trim()
      : url.searchParams.get("token")?.trim() ?? "";
    if (!token) return false;
    if (await verifyClientBearerToken(token, this.opts.hubAuthToken, Math.floor(this.opts.now() / 1000))) {
      return true;
    }
    return safeEqual(token, this.opts.deviceEnrollToken);
  }

  private resolveOrigin(req: http.IncomingMessage): string {
    const host = req.headers.host ?? `${this.opts.host}:${this.opts.port}`;
    const forwardedProto = req.headers["x-forwarded-proto"];
    const proto =
      (typeof forwardedProto === "string" ? forwardedProto.split(",")[0].trim() : "") ||
      (this.opts.publicWsUrl?.startsWith("wss://") ? "https" : "http");
    return `${proto}://${host}`;
  }

  private deleteBlobEntry(blobId: string): void {
    const meta = this.blobs.get(blobId);
    if (meta) {
      this.blobs.delete(blobId);
      try {
        fs.unlinkSync(meta.filePath);
      } catch {
        // Ignore if already deleted
      }
    }
  }

  private purgeExpiredBlobs(now = this.opts.now()): void {
    for (const [id, meta] of this.blobs) {
      if (now >= meta.expiresAt) {
        this.deleteBlobEntry(id);
      }
    }
  }

  private sendJson(
    res: http.ServerResponse,
    status: number,
    payload: unknown,
    extraHeaders?: Record<string, string>
  ): void {
    const body = Buffer.from(JSON.stringify(payload), "utf-8");
    res.writeHead(status, {
      "Content-Type": "application/json; charset=utf-8",
      "Content-Length": String(body.length),
      "Access-Control-Allow-Origin": "*",
      "Access-Control-Expose-Headers": "Mcp-Session-Id",
      ...extraHeaders,
    });
    res.end(body);
  }

  private async readBody(req: http.IncomingMessage): Promise<string> {
    const chunks: Buffer[] = [];
    for await (const chunk of req) {
      chunks.push(typeof chunk === "string" ? Buffer.from(chunk) : chunk);
    }
    return Buffer.concat(chunks).toString("utf-8");
  }

  private async handleHttp(req: http.IncomingMessage, res: http.ServerResponse): Promise<void> {
    const url = new URL(req.url ?? "/", `http://${req.headers.host ?? "localhost"}`);
    const path = url.pathname.replace(/\/+$/, "") || "/";

    if (req.method === "OPTIONS") {
      res.writeHead(204, REST_CORS_HEADERS);
      res.end();
      return;
    }

    const origin = this.resolveOrigin(req);

    if (req.method === "GET" && path === "/") {
      const html = Buffer.from(renderHubHomeHtml(origin, this.agents.size, "0.9.1"), "utf-8");
      res.writeHead(200, {
        "Content-Type": "text/html; charset=utf-8",
        "Content-Length": String(html.length),
        "Cache-Control": "no-store",
      });
      res.end(html);
      return;
    }

    const nodeHeaders = new Headers();
    for (const [k, v] of Object.entries(req.headers)) {
      if (typeof v === "string") nodeHeaders.set(k, v);
      else if (Array.isArray(v)) nodeHeaders.set(k, v.join(", "));
    }
    const oauthResp = await handleOAuthRequest(
      {
        method: req.method ?? "GET",
        path,
        origin,
        url,
        headers: nodeHeaders,
        readBodyText: () => this.readBody(req),
      },
      this.oauthStorage(),
      this.opts.hubAuthToken,
      this.opts.now()
    );
    if (oauthResp) {
      const bodyBuf = Buffer.from(oauthResp.body, "utf-8");
      res.writeHead(oauthResp.status, {
        ...oauthResp.headers,
        "Content-Length": String(bodyBuf.length),
      });
      res.end(bodyBuf);
      return;
    }

    if (path === "/api/v1" || path.startsWith("/api/v1/")) {
      const isAuthorized = await this.isAuthorizedClient(req);
      const deviceHeader =
        typeof req.headers["x-ghostdroid-device"] === "string"
          ? req.headers["x-ghostdroid-device"]
          : undefined;
      const resp = await handleRestRequest(this, {
        method: req.method ?? "GET",
        path,
        url,
        isAuthorized,
        deviceHeader,
        readBodyText: () => this.readBody(req),
      });
      if (resp) {
        this.sendJson(res, resp.status, resp.body, resp.headers);
        return;
      }
    }

    if (req.method === "GET" && path === "/health") {
      this.sendJson(res, 200, {
        status: "ok",
        service: SERVER_INFO.name,
        version: "0.9.1",
        oauth2_enabled: true,
        pairing_code_enabled: true,
        transport: "streamable-http",
        connectedDevices: this.agents.size,
        guardrailMode: this.opts.runtime.guardrailMode,
        preferredDisplay: this.opts.runtime.preferredDisplay,
      });
      return;
    }

    if (req.method === "POST" && path === "/pair/code") {
      if (!(await this.checkBearer(req, res, path))) return;
      const raw = await this.readBody(req);
      let body: { device_name?: string } = {};
      try {
        body = raw ? (JSON.parse(raw) as typeof body) : {};
      } catch {
        this.sendJson(res, 400, { ok: false, error: "Invalid JSON" });
        return;
      }

      const now = this.opts.now();
      for (const [k, v] of this.pairingCodes) {
        if (v.used || now > v.expiresAt) this.pairingCodes.delete(k);
      }

      let code = generatePairingCode((b) => crypto.randomFillSync(b));
      for (let i = 0; i < 8 && this.pairingCodes.has(code); i++) {
        code = generatePairingCode((b) => crypto.randomFillSync(b));
      }
      const record = createPairingRecord(
        typeof body.device_name === "string" ? body.device_name : undefined,
        now,
        code
      );
      this.pairingCodes.set(record.code, record);

      const host = req.headers.host ?? `${this.opts.host}:${this.opts.port}`;
      const forwardedProto = req.headers["x-forwarded-proto"];
      const proto =
        (typeof forwardedProto === "string" ? forwardedProto.split(",")[0].trim() : "") ||
        (this.opts.publicWsUrl?.startsWith("wss://") ? "https" : "http");
      const origin = `${proto}://${host}`;
      const wsUrl = this.opts.publicWsUrl || `${proto === "https" ? "wss" : "ws"}://${host}/agent/ws`;

      this.sendJson(res, 200, {
        ok: true,
        code: record.code,
        formatted_code: formatPairingCode(record.code),
        expires_in: PAIRING_TTL_SECONDS,
        hub_url: origin,
        redeem_url: `${origin}/pair/redeem`,
        ws_url: wsUrl,
      });
      return;
    }

    if (req.method === "POST" && path === "/pair/redeem") {
      const now = this.opts.now();
      const forwardedFor = req.headers["x-forwarded-for"];
      const clientIp =
        (typeof forwardedFor === "string" ? forwardedFor.split(",")[0].trim() : "") ||
        req.socket.remoteAddress ||
        "unknown";
      const rlRecord = this.pairRateLimits.get(clientIp);
      if (isRateLimited(rlRecord, now)) {
        this.sendJson(res, 429, {
          ok: false,
          error: "Too many failed pairing attempts. Please try again later.",
        });
        return;
      }

      const raw = await this.readBody(req);
      let body: { code?: string; device_name?: string } = {};
      try {
        body = raw ? (JSON.parse(raw) as typeof body) : {};
      } catch {
        this.pairRateLimits.set(clientIp, recordFailedAttempt(rlRecord, now));
        this.sendJson(res, 400, { ok: false, error: "Invalid JSON" });
        return;
      }

      const normalized = normalizePairingCode(typeof body.code === "string" ? body.code : "");
      if (!isValidPairingCode(normalized)) {
        this.pairRateLimits.set(clientIp, recordFailedAttempt(rlRecord, now));
        this.sendJson(res, 400, { ok: false, error: "Invalid pairing code format" });
        return;
      }

      const record = this.pairingCodes.get(normalized);
      if (!record) {
        this.pairRateLimits.set(clientIp, recordFailedAttempt(rlRecord, now));
        this.sendJson(res, 404, { ok: false, error: "Invalid or unknown pairing code" });
        return;
      }
      if (record.used) {
        this.pairRateLimits.set(clientIp, recordFailedAttempt(rlRecord, now));
        this.sendJson(res, 400, { ok: false, error: "Pairing code has already been used" });
        return;
      }
      if (now > record.expiresAt) {
        this.pairingCodes.delete(normalized);
        this.pairRateLimits.set(clientIp, recordFailedAttempt(rlRecord, now));
        this.sendJson(res, 400, { ok: false, error: "Pairing code has expired" });
        return;
      }

      record.used = true;
      const host = req.headers.host ?? `${this.opts.host}:${this.opts.port}`;
      const forwardedProto = req.headers["x-forwarded-proto"];
      const proto =
        (typeof forwardedProto === "string" ? forwardedProto.split(",")[0].trim() : "") ||
        (this.opts.publicWsUrl?.startsWith("wss://") ? "https" : "http");
      const origin = `${proto}://${host}`;
      const wsUrl = this.opts.publicWsUrl || `${proto === "https" ? "wss" : "ws"}://${host}/agent/ws`;
      const resolvedName =
        (typeof body.device_name === "string" ? body.device_name.trim() : "") ||
        record.deviceName ||
        "phone";

      this.sendJson(res, 200, {
        ok: true,
        ws_url: wsUrl,
        device_token: this.opts.deviceEnrollToken,
        device_name: resolvedName,
        hub_url: origin,
      });
      return;
    }

    if (req.method === "POST" && path === "/pair") {
      if (!(await this.checkBearer(req, res, path))) return;
      const raw = await this.readBody(req);
      let body: { name?: string; publicWsUrl?: string } = {};
      try {
        body = raw ? (JSON.parse(raw) as typeof body) : {};
      } catch {
        this.sendJson(res, 400, { error: "Invalid JSON" });
        return;
      }
      const name = (body.name || "phone").trim();
      const wsUrl =
        body.publicWsUrl ||
        this.opts.publicWsUrl ||
        `ws://${req.headers.host ?? `${this.opts.host}:${this.opts.port}`}/agent/ws`;
      const uri = buildPairingUri(wsUrl, this.opts.deviceEnrollToken, name);
      this.sendJson(res, 200, { deviceName: name, hubWsUrl: wsUrl, pairingUri: uri });
      return;
    }

    const directMcpMatch = path.match(/^\/d\/([^/]+)\/mcp$/);
    const pinnedDevice = directMcpMatch
      ? decodeURIComponent(directMcpMatch[1])
      : path === "/mcp"
        ? (url.searchParams.get("device") ?? (typeof req.headers["x-ghostdroid-device"] === "string" ? req.headers["x-ghostdroid-device"] : "")).trim()
        : "";

    if (directMcpMatch || (path === "/mcp" && pinnedDevice)) {
      if (!(await this.checkBearer(req, res, path))) return;
      try {
        const bodyText = req.method === "POST" ? await this.readBody(req) : "";
        const forwardHeaders: Record<string, string> = {};
        if (typeof req.headers["mcp-session-id"] === "string") forwardHeaders["mcp-session-id"] = req.headers["mcp-session-id"];
        const proxied = await handleDirectDeviceMcp(
          this,
          pinnedDevice,
          req.method ?? "POST",
          bodyText,
          forwardHeaders,
          this.opts.runtime
        );
        const respHeaders: Record<string, string> = {
          ...REST_CORS_HEADERS,
          ...(proxied.headers ?? {}),
        };
        if (!respHeaders["Mcp-Session-Id"]) {
          respHeaders["Mcp-Session-Id"] = (typeof req.headers["mcp-session-id"] === "string" ? req.headers["mcp-session-id"] : null) ?? crypto.randomUUID();
        }
        if (proxied.status === 204 || proxied.status === 202) {
          res.writeHead(proxied.status, respHeaders);
          res.end();
          return;
        }
        respHeaders["Content-Type"] = proxied.contentType ?? "application/json; charset=utf-8";
        res.writeHead(proxied.status, respHeaders);
        res.end(proxied.body);
      } catch (err) {
        this.sendJson(res, 503, { jsonrpc: "2.0", id: null, error: { code: -32000, message: err instanceof Error ? err.message : String(err) } });
      }
      return;
    }

    if (path === "/mcp") {
      if (!(await this.checkBearer(req, res, path))) return;

      if (req.method === "DELETE") {
        const sid = req.headers["mcp-session-id"];
        if (typeof sid === "string") this.sessions.delete(sid);
        res.writeHead(204, { "Access-Control-Allow-Origin": "*" });
        res.end();
        return;
      }

      if (req.method !== "POST") {
        this.sendJson(res, 405, { error: "Use POST for Streamable HTTP MCP" });
        return;
      }

      let payload: unknown;
      try {
        payload = JSON.parse(await this.readBody(req));
      } catch (err) {
        this.sendJson(res, 400, {
          jsonrpc: "2.0",
          id: null,
          error: { code: -32700, message: `Parse error: ${String(err)}` },
        });
        return;
      }

      let sessionId = typeof req.headers["mcp-session-id"] === "string" ? req.headers["mcp-session-id"] : undefined;
      const extra: Record<string, string> = {};

      if (Array.isArray(payload)) {
        const responses = [];
        for (const item of payload) {
          if (item && typeof item === "object") {
            const rpc = item as JsonRpcRequest;
            if (rpc.method === "initialize" && !sessionId) {
              sessionId = crypto.randomUUID();
              this.sessions.add(sessionId);
            }
            const r = await handleMcpRpc(this, rpc, this.opts.runtime);
            if (r) responses.push(r);
          }
        }
        if (sessionId) extra["Mcp-Session-Id"] = sessionId;
        if (responses.length === 0) {
          res.writeHead(202, { "Access-Control-Allow-Origin": "*", ...extra });
          res.end();
        } else {
          this.sendJson(res, 200, responses, extra);
        }
        return;
      }

      if (!payload || typeof payload !== "object") {
        this.sendJson(res, 400, { jsonrpc: "2.0", id: null, error: { code: -32600, message: "Invalid Request" } });
        return;
      }

      const rpc = payload as JsonRpcRequest;
      if (rpc.method === "initialize" && !sessionId) {
        sessionId = crypto.randomUUID();
        this.sessions.add(sessionId);
      }
      if (sessionId) extra["Mcp-Session-Id"] = sessionId;

      const r = await handleMcpRpc(this, rpc, this.opts.runtime);
      if (!r) {
        res.writeHead(202, { "Access-Control-Allow-Origin": "*", ...extra });
        res.end();
      } else {
        this.sendJson(res, 200, r, extra);
      }
      return;
    }

    // Temporary Binary Blob Relay (streaming temp-file backed, 10-min TTL, max 64 MB)
    if (path === "/blob" && (req.method === "PUT" || req.method === "POST")) {
      if (!(await this.isAuthorizedForBlob(req, url))) {
        this.sendJson(res, 401, { error: "Unauthorized: Bearer token or ?token= required" }, { "WWW-Authenticate": "Bearer" });
        req.resume();
        return;
      }

      const contentLengthHeader = req.headers["content-length"];
      if (contentLengthHeader) {
        const declaredLen = Number(contentLengthHeader);
        if (Number.isFinite(declaredLen) && declaredLen > BLOB_MAX_BYTES) {
          this.sendJson(res, 413, { ok: false, error: `Payload exceeds maximum size of ${BLOB_MAX_BYTES} bytes` });
          req.resume();
          return;
        }
      }

      const now = this.opts.now();
      this.purgeExpiredBlobs(now);

      try {
        fs.mkdirSync(this.blobDir, { recursive: true });
      } catch (err) {
        this.sendJson(res, 500, { ok: false, error: `Failed to initialize blob storage: ${String(err)}` });
        req.resume();
        return;
      }

      const blobId = generateBlobId((b) => crypto.randomFillSync(b));
      const filename = sanitizeFilename(url.searchParams.get("filename"));
      const contentTypeHeader = req.headers["content-type"];
      const contentType =
        (typeof contentTypeHeader === "string" && contentTypeHeader.trim()) || "application/octet-stream";
      const filePath = nodePath.join(this.blobDir, `${blobId}.bin`);
      const expiresAt = now + BLOB_TTL_MS;

      let totalBytes = 0;
      let tooLarge = false;
      const writeStream = fs.createWriteStream(filePath);

      try {
        for await (const rawChunk of req) {
          const chunk = typeof rawChunk === "string" ? Buffer.from(rawChunk) : (rawChunk as Buffer);
          totalBytes += chunk.length;
          if (totalBytes > BLOB_MAX_BYTES) {
            tooLarge = true;
            break;
          }
          if (!writeStream.write(chunk)) {
            await new Promise<void>((resolve, reject) => {
              writeStream.once("drain", resolve);
              writeStream.once("error", reject);
            });
          }
        }
        await new Promise<void>((resolve, reject) => {
          writeStream.end((err?: Error | null) => (err ? reject(err) : resolve()));
        });
      } catch (err) {
        writeStream.destroy();
        try { fs.unlinkSync(filePath); } catch {}
        this.sendJson(res, 500, { ok: false, error: `Failed to store blob: ${String(err)}` });
        return;
      }

      if (tooLarge) {
        try { fs.unlinkSync(filePath); } catch {}
        this.sendJson(res, 413, { ok: false, error: `Payload exceeds maximum size of ${BLOB_MAX_BYTES} bytes` });
        req.resume();
        return;
      }

      this.blobs.set(blobId, { id: blobId, filename, contentType, size: totalBytes, expiresAt, filePath });
      const origin = this.resolveOrigin(req);

      this.sendJson(res, 200, {
        ok: true,
        id: blobId,
        filename,
        bytes: totalBytes,
        expires_in_sec: BLOB_TTL_SECONDS,
        url: `${origin}/blob/${blobId}`,
      });
      return;
    }

    if (path.startsWith("/blob/")) {
      const blobId = path.slice("/blob/".length);
      if (!isValidBlobId(blobId)) {
        this.sendJson(res, 404, { error: "Not found" });
        return;
      }

      if (req.method === "GET") {
        const now = this.opts.now();
        this.purgeExpiredBlobs(now);
        const meta = this.blobs.get(blobId);
        if (!meta || !fs.existsSync(meta.filePath)) {
          if (meta) this.deleteBlobEntry(blobId);
          this.sendJson(res, 404, { error: "Blob not found or expired" });
          return;
        }
        const safeName = sanitizeFilename(meta.filename);
        res.writeHead(200, {
          "Content-Type": meta.contentType || "application/octet-stream",
          "Content-Length": String(meta.size),
          "Content-Disposition": `attachment; filename="${safeName}"`,
          "Cache-Control": "no-store",
          "Access-Control-Allow-Origin": "*",
        });
        const readStream = fs.createReadStream(meta.filePath);
        readStream.on("error", () => {
          if (!res.headersSent) {
            this.sendJson(res, 500, { error: "Failed to read blob" });
          } else {
            res.destroy();
          }
        });
        readStream.pipe(res);
        return;
      }

      if (req.method === "DELETE") {
        if (!(await this.isAuthorizedForBlob(req, url))) {
          this.sendJson(res, 401, { error: "Unauthorized: Bearer token or ?token= required" }, { "WWW-Authenticate": "Bearer" });
          return;
        }
        if (!this.blobs.has(blobId)) {
          this.sendJson(res, 404, { error: "Blob not found or expired" });
          return;
        }
        this.deleteBlobEntry(blobId);
        this.sendJson(res, 200, { ok: true, id: blobId });
        return;
      }

      this.sendJson(res, 405, { error: "Method not allowed" });
      return;
    }

    this.sendJson(res, 404, { error: "Not found" });
  }

  listen(): Promise<{ host: string; port: number }> {
    return new Promise((resolve) => {
      this.server.listen(this.opts.port, this.opts.host, () => {
        const addr = this.server.address();
        const port = typeof addr === "object" && addr ? addr.port : this.opts.port;
        resolve({ host: this.opts.host, port });
      });
    });
  }

  close(): Promise<void> {
    for (const id of Array.from(this.blobs.keys())) {
      this.deleteBlobEntry(id);
    }
    return new Promise((resolve) => {
      for (const a of this.agents.values()) a.ws.close();
      this.agents.clear();
      this.wss.close(() => {
        this.server.close(() => resolve());
      });
    });
  }
}

function loadRuntimeFromEnv(): HubRuntimeConfig {
  const gm = (process.env.ADB_GW_GUARDRAIL_MODE ?? "off").toLowerCase();
  const pd = (process.env.ADB_GW_PREFERRED_DISPLAY ?? "virtual").toLowerCase();
  return {
    guardrailMode: gm === "standard" || gm === "strict" ? gm : "off",
    preferredDisplay: pd === "main" ? "main" : "virtual",
  };
}

const isMain = process.argv[1] && new URL(import.meta.url).pathname === process.argv[1];
if (isMain) {
  const hubAuthToken = process.env.HUB_AUTH_TOKEN?.trim();
  const deviceEnrollToken = process.env.DEVICE_ENROLL_TOKEN?.trim() || hubAuthToken;
  if (!hubAuthToken || !deviceEnrollToken) {
    console.error("Error: HUB_AUTH_TOKEN must be set in environment.");
    process.exit(2);
  }
  const hub = new NodeHub({
    host: process.env.HUB_HOST ?? "127.0.0.1",
    port: Number(process.env.HUB_PORT ?? "8765"),
    hubAuthToken,
    deviceEnrollToken,
    publicWsUrl: process.env.PUBLIC_WS_URL,
    runtime: loadRuntimeFromEnv(),
  });
  hub.listen().then(({ host, port }) => {
    console.log(`[adb-gw-hub] Listening on http://${host}:${port} (WSS: /agent/ws, MCP: /mcp)`);
  });
}
