/**
 * Cloudflare Workers + Hibernatable Durable Object Hub for Android ADB Gateway v0.3.2.
 * Uses state.acceptWebSocket() + serializeAttachment() so WebSockets survive DO hibernation
 * with zero idle disconnects and zero wasted CPU billing.
 */
import {
  BLOB_CHUNK_BYTES,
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

interface Env {
  HUB: DurableObjectNamespace;
  HUB_AUTH_TOKEN: string;
  DEVICE_ENROLL_TOKEN?: string;
  ADB_GW_GUARDRAIL_MODE?: string;
  ADB_GW_PREFERRED_DISPLAY?: string;
}

export default {
  async fetch(request: Request, env: Env): Promise<Response> {
    const id = env.HUB.idFromName("global-hub");
    const stub = env.HUB.get(id);
    return stub.fetch(request);
  },
};

export class HubDurableObject implements DeviceBridge {
  private readonly pending = new Map<
    string,
    { resolve: (v: unknown) => void; reject: (e: Error) => void; timer: ReturnType<typeof setTimeout> }
  >();
  private blobTablesReady = false;

  constructor(private readonly state: DurableObjectState, private readonly env: Env) {
    // Allow Cloudflare edge to auto-reply to lightweight pings without even waking DO if needed
    try {
      this.state.setWebSocketAutoResponse(new WebSocketRequestResponsePair('{"type":"ping"}', '{"type":"pong"}'));
    } catch {
      // Ignore if unsupported
    }
  }

  private ensureBlobTables(): void {
    if (this.blobTablesReady) return;
    const sql = this.state.storage.sql;
    sql.exec(
      `CREATE TABLE IF NOT EXISTS blobs (
        id TEXT PRIMARY KEY,
        filename TEXT NOT NULL,
        content_type TEXT NOT NULL,
        size INTEGER NOT NULL,
        expires_at INTEGER NOT NULL
      )`
    );
    sql.exec(
      `CREATE TABLE IF NOT EXISTS blob_chunks (
        blob_id TEXT NOT NULL,
        seq INTEGER NOT NULL,
        data BLOB NOT NULL,
        PRIMARY KEY (blob_id, seq)
      )`
    );
    this.blobTablesReady = true;
  }

  private purgeExpiredBlobs(now = Date.now()): void {
    this.ensureBlobTables();
    const sql = this.state.storage.sql;
    sql.exec(
      "DELETE FROM blob_chunks WHERE blob_id IN (SELECT id FROM blobs WHERE expires_at <= ?)",
      now
    );
    sql.exec("DELETE FROM blobs WHERE expires_at <= ?", now);
  }

  private deleteBlobData(blobId: string): void {
    this.ensureBlobTables();
    const sql = this.state.storage.sql;
    sql.exec("DELETE FROM blob_chunks WHERE blob_id = ?", blobId);
    sql.exec("DELETE FROM blobs WHERE id = ?", blobId);
  }

  private async scheduleBlobAlarm(): Promise<void> {
    this.ensureBlobTables();
    const rows = this.state.storage.sql
      .exec("SELECT MIN(expires_at) AS next_expiry FROM blobs")
      .toArray() as Array<{ next_expiry: number | null }>;
    const nextExpiry = rows[0]?.next_expiry;
    if (typeof nextExpiry === "number" && nextExpiry > 0) {
      try {
        await this.state.storage.setAlarm(nextExpiry);
      } catch {
        // Ignore if alarm scheduling is unavailable
      }
    }
  }

  async alarm(): Promise<void> {
    this.purgeExpiredBlobs();
    await this.scheduleBlobAlarm();
  }

  private extractToken(request: Request, url: URL): string {
    const auth = request.headers.get("Authorization") ?? "";
    if (auth.startsWith("Bearer ")) {
      return auth.slice(7).trim();
    }
    return url.searchParams.get("token")?.trim() ?? "";
  }

  private oauthStorage(): OAuthStorage {
    const storage = this.state.storage;
    return {
      getClient: async (clientId) => (await storage.get<OAuthClientRecord>(`oauth_client:${clientId}`)) ?? null,
      putClient: async (record) => {
        await storage.put(`oauth_client:${record.clientId}`, record);
      },
      getAuthCode: async (code) => (await storage.get<OAuthAuthCodeRecord>(`oauth_code:${code}`)) ?? null,
      putAuthCode: async (record) => {
        await storage.put(`oauth_code:${record.code}`, record);
      },
      deleteAuthCode: async (code) => {
        await storage.delete(`oauth_code:${code}`);
      },
    };
  }

  private async isAuthorizedClient(request: Request): Promise<boolean> {
    const auth = request.headers.get("Authorization") ?? "";
    if (!auth.startsWith("Bearer ")) return false;
    return verifyClientBearerToken(auth.slice(7).trim(), this.env.HUB_AUTH_TOKEN);
  }

  private async isAuthorizedForBlob(request: Request, url: URL): Promise<boolean> {
    const token = this.extractToken(request, url);
    if (!token) return false;
    if (await verifyClientBearerToken(token, this.env.HUB_AUTH_TOKEN)) return true;
    if (this.env.DEVICE_ENROLL_TOKEN && token === this.env.DEVICE_ENROLL_TOKEN) return true;
    return false;
  }

  private runtime(): HubRuntimeConfig {
    const gm = (this.env.ADB_GW_GUARDRAIL_MODE ?? "off").toLowerCase();
    const pd = (this.env.ADB_GW_PREFERRED_DISPLAY ?? "virtual").toLowerCase();
    return {
      guardrailMode: gm === "standard" || gm === "strict" ? gm : "off",
      preferredDisplay: pd === "main" ? "main" : "virtual",
    };
  }

  private getRegisteredSockets(): Array<{ ws: WebSocket; meta: DeviceMeta }> {
    const result: Array<{ ws: WebSocket; meta: DeviceMeta }> = [];
    for (const ws of this.state.getWebSockets()) {
      const att = ws.deserializeAttachment() as DeviceMeta | null;
      if (att && att.deviceId) {
        result.push({ ws, meta: att });
      }
    }
    return result;
  }

  listDevices(): DeviceMeta[] {
    return this.getRegisteredSockets().map((entry) => ({ ...entry.meta }));
  }

  invokeDevice(
    deviceId: string | undefined,
    method: string,
    params: Record<string, unknown>,
    timeoutMs = 30_000,
    surface?: RpcSurface
  ): Promise<unknown> {
    const sockets = this.getRegisteredSockets();
    const target = deviceId ? sockets.find((s) => s.meta.deviceId === deviceId) : sockets[0];
    if (!target) {
      const online = sockets.map((s) => s.meta.deviceId).join(", ") || "none";
      throw new Error(
        deviceId ? `Device '${deviceId}' is not connected. Online: ${online}` : "No Android devices connected."
      );
    }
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
        reject(new Error(`RPC timeout (${timeoutMs}ms) on '${target.meta.deviceId}' for '${method}'`));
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
    const sockets = this.getRegisteredSockets();
    const target = deviceId ? sockets.find((s) => s.meta.deviceId === deviceId) : sockets[0];
    if (!target) {
      const online = sockets.map((s) => s.meta.deviceId).join(", ") || "none";
      throw new Error(
        deviceId ? `Device '${deviceId}' is not connected. Online: ${online}` : "No Android devices connected."
      );
    }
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
        reject(new Error(`HTTP proxy timeout (${timeoutMs}ms) on '${target.meta.deviceId}' for '${req.method} ${req.path}'`));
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

  async fetch(request: Request): Promise<Response> {
    const url = new URL(request.url);
    const path = url.pathname.replace(/\/+$/, "") || "/";

    if (request.method === "OPTIONS") {
      return new Response(null, {
        status: 204,
        headers: REST_CORS_HEADERS,
      });
    }

    if (path === "/" && request.method === "GET") {
      return new Response(
        renderHubHomeHtml(url.origin, this.getRegisteredSockets().length, "0.9.1"),
        { status: 200, headers: { "Content-Type": "text/html; charset=utf-8", "Cache-Control": "no-store" } }
      );
    }

    const oauthResp = await handleOAuthRequest(
      {
        method: request.method,
        path,
        origin: url.origin,
        url,
        headers: request.headers,
        readBodyText: () => request.text(),
      },
      this.oauthStorage(),
      this.env.HUB_AUTH_TOKEN
    );
    if (oauthResp) {
      return new Response(oauthResp.body, {
        status: oauthResp.status,
        headers: oauthResp.headers,
      });
    }

    if (path === "/api/v1" || path.startsWith("/api/v1/")) {
      const isAuthorized = await this.isAuthorizedClient(request);
      const resp = await handleRestRequest(this, {
        method: request.method,
        path,
        url,
        isAuthorized,
        deviceHeader: request.headers.get("X-GhostDroid-Device"),
        readBodyText: () => request.text(),
      });
      if (resp) {
        return Response.json(resp.body, { status: resp.status, headers: resp.headers });
      }
    }

    if (path === "/health" && request.method === "GET") {
      const rt = this.runtime();
      return Response.json({
        status: "ok",
        service: SERVER_INFO.name,
        version: "0.9.1",
        oauth2_enabled: true,
        pairing_code_enabled: true,
        runtime: "cloudflare-workers-hibernatable",
        connectedDevices: this.getRegisteredSockets().length,
        guardrailMode: rt.guardrailMode,
        preferredDisplay: rt.preferredDisplay,
      });
    }

    if (path === "/agent/ws" && request.headers.get("Upgrade") === "websocket") {
      const pair = new WebSocketPair();
      const [client, server] = Object.values(pair);
      this.state.acceptWebSocket(server);
      return new Response(null, { status: 101, webSocket: client });
    }

    if (path === "/pair/redeem" && request.method === "POST") {
      const now = Date.now();
      const clientIp =
        request.headers.get("CF-Connecting-IP") ||
        request.headers.get("X-Forwarded-For")?.split(",")[0]?.trim() ||
        "unknown";
      const rlKey = `pair_rl:${clientIp}`;
      const rlRecord = await this.state.storage.get<PairingRateLimitRecord>(rlKey);
      if (isRateLimited(rlRecord, now)) {
        return Response.json(
          { ok: false, error: "Too many failed pairing attempts. Please try again later." },
          { status: 429 }
        );
      }

      let body: { code?: string; device_name?: string } = {};
      try {
        body = (await request.json()) as typeof body;
      } catch {
        await this.state.storage.put(rlKey, recordFailedAttempt(rlRecord, now));
        return Response.json({ ok: false, error: "Invalid JSON" }, { status: 400 });
      }

      const normalized = normalizePairingCode(typeof body.code === "string" ? body.code : "");
      if (!isValidPairingCode(normalized)) {
        await this.state.storage.put(rlKey, recordFailedAttempt(rlRecord, now));
        return Response.json({ ok: false, error: "Invalid pairing code format" }, { status: 400 });
      }

      const pairKey = `pair:${normalized}`;
      const record = await this.state.storage.get<PairingCodeRecord>(pairKey);
      if (!record) {
        await this.state.storage.put(rlKey, recordFailedAttempt(rlRecord, now));
        return Response.json({ ok: false, error: "Invalid or unknown pairing code" }, { status: 404 });
      }
      if (record.used) {
        await this.state.storage.put(rlKey, recordFailedAttempt(rlRecord, now));
        return Response.json({ ok: false, error: "Pairing code has already been used" }, { status: 400 });
      }
      if (now > record.expiresAt) {
        await this.state.storage.delete(pairKey);
        await this.state.storage.put(rlKey, recordFailedAttempt(rlRecord, now));
        return Response.json({ ok: false, error: "Pairing code has expired" }, { status: 400 });
      }

      await this.state.storage.put(pairKey, { ...record, used: true });
      const resolvedName =
        (typeof body.device_name === "string" ? body.device_name.trim() : "") ||
        record.deviceName ||
        "phone";
      const token = this.env.HUB_AUTH_TOKEN || this.env.DEVICE_ENROLL_TOKEN || "";
      const wsUrl = `wss://${url.host}/agent/ws`;
      return Response.json({
        ok: true,
        ws_url: wsUrl,
        device_token: token,
        device_name: resolvedName,
        hub_url: url.origin,
      });
    }

    // Temporary Binary Blob Relay (streaming SQLite-backed, 10-min TTL, max 64 MB)
    if (path === "/blob" && (request.method === "PUT" || request.method === "POST")) {
      if (!(await this.isAuthorizedForBlob(request, url))) {
        return Response.json(
          { error: "Unauthorized" },
          { status: 401, headers: { "WWW-Authenticate": "Bearer" } }
        );
      }

      const contentLengthHeader = request.headers.get("Content-Length");
      if (contentLengthHeader) {
        const declaredLen = Number(contentLengthHeader);
        if (Number.isFinite(declaredLen) && declaredLen > BLOB_MAX_BYTES) {
          return Response.json(
            { ok: false, error: `Payload exceeds maximum size of ${BLOB_MAX_BYTES} bytes` },
            { status: 413 }
          );
        }
      }

      const now = Date.now();
      this.purgeExpiredBlobs(now);

      const blobId = generateBlobId();
      const filename = sanitizeFilename(url.searchParams.get("filename"));
      const contentType = request.headers.get("Content-Type")?.trim() || "application/octet-stream";
      const expiresAt = now + BLOB_TTL_MS;
      const sql = this.state.storage.sql;

      let totalBytes = 0;
      let seq = 0;
      let pendingBuf = new Uint8Array(BLOB_CHUNK_BYTES);
      let pendingLen = 0;

      const flushChunk = (chunk: Uint8Array): void => {
        if (chunk.byteLength === 0) return;
        sql.exec(
          "INSERT INTO blob_chunks (blob_id, seq, data) VALUES (?, ?, ?)",
          blobId,
          seq++,
          chunk
        );
      };

      try {
        if (request.body) {
          const reader = request.body.getReader();
          while (true) {
            const { done, value } = await reader.read();
            if (done) break;
            if (!value || value.byteLength === 0) continue;

            totalBytes += value.byteLength;
            if (totalBytes > BLOB_MAX_BYTES) {
              try { await reader.cancel(); } catch {}
              this.deleteBlobData(blobId);
              return Response.json(
                { ok: false, error: `Payload exceeds maximum size of ${BLOB_MAX_BYTES} bytes` },
                { status: 413 }
              );
            }

            let offset = 0;
            while (offset < value.byteLength) {
              const space = BLOB_CHUNK_BYTES - pendingLen;
              const copyLen = Math.min(space, value.byteLength - offset);
              pendingBuf.set(value.subarray(offset, offset + copyLen), pendingLen);
              pendingLen += copyLen;
              offset += copyLen;
              if (pendingLen === BLOB_CHUNK_BYTES) {
                flushChunk(pendingBuf.slice(0, pendingLen));
                pendingLen = 0;
              }
            }
          }
        }
        if (pendingLen > 0) {
          flushChunk(pendingBuf.slice(0, pendingLen));
        }

        sql.exec(
          "INSERT INTO blobs (id, filename, content_type, size, expires_at) VALUES (?, ?, ?, ?, ?)",
          blobId,
          filename,
          contentType,
          totalBytes,
          expiresAt
        );
      } catch (err) {
        this.deleteBlobData(blobId);
        return Response.json(
          { ok: false, error: `Failed to store blob: ${err instanceof Error ? err.message : String(err)}` },
          { status: 500 }
        );
      }

      await this.scheduleBlobAlarm();

      return Response.json(
        {
          ok: true,
          id: blobId,
          filename,
          bytes: totalBytes,
          expires_in_sec: BLOB_TTL_SECONDS,
          url: `${url.origin}/blob/${blobId}`,
        },
        { headers: { "Access-Control-Allow-Origin": "*" } }
      );
    }

    if (path.startsWith("/blob/")) {
      const blobId = path.slice("/blob/".length);
      if (!isValidBlobId(blobId)) {
        return Response.json({ error: "Not found" }, { status: 404 });
      }

      if (request.method === "GET") {
        const now = Date.now();
        this.purgeExpiredBlobs(now);
        const rows = this.state.storage.sql
          .exec("SELECT id, filename, content_type, size, expires_at FROM blobs WHERE id = ?", blobId)
          .toArray() as Array<{
            id: string;
            filename: string;
            content_type: string;
            size: number;
            expires_at: number;
          }>;
        const meta = rows[0];
        if (!meta) {
          return Response.json({ error: "Blob not found or expired" }, { status: 404 });
        }
        if (now >= meta.expires_at) {
          this.deleteBlobData(blobId);
          return Response.json({ error: "Blob not found or expired" }, { status: 404 });
        }

        const safeName = sanitizeFilename(meta.filename);
        const sql = this.state.storage.sql;
        let nextSeq = 0;

        const stream = new ReadableStream<Uint8Array>({
          pull(controller) {
            const chunkRows = sql
              .exec(
                "SELECT seq, data FROM blob_chunks WHERE blob_id = ? AND seq >= ? ORDER BY seq ASC LIMIT 1",
                blobId,
                nextSeq
              )
              .toArray() as Array<{ seq: number; data: ArrayBuffer | Uint8Array }>;
            if (chunkRows.length === 0) {
              controller.close();
              return;
            }
            const row = chunkRows[0];
            nextSeq = row.seq + 1;
            const bytes =
              row.data instanceof Uint8Array ? row.data : new Uint8Array(row.data);
            controller.enqueue(bytes);
          },
        });

        return new Response(stream, {
          status: 200,
          headers: {
            "Content-Type": meta.content_type || "application/octet-stream",
            "Content-Length": String(meta.size),
            "Content-Disposition": `attachment; filename="${safeName}"`,
            "Cache-Control": "no-store",
            "Access-Control-Allow-Origin": "*",
          },
        });
      }

      if (request.method === "DELETE") {
        if (!(await this.isAuthorizedForBlob(request, url))) {
          return Response.json(
            { error: "Unauthorized" },
            { status: 401, headers: { "WWW-Authenticate": "Bearer" } }
          );
        }
        this.ensureBlobTables();
        const existing = this.state.storage.sql
          .exec("SELECT id FROM blobs WHERE id = ?", blobId)
          .toArray() as Array<{ id: string }>;
        if (existing.length === 0) {
          return Response.json({ error: "Blob not found or expired" }, { status: 404 });
        }
        this.deleteBlobData(blobId);
        return Response.json(
          { ok: true, id: blobId },
          { headers: { "Access-Control-Allow-Origin": "*" } }
        );
      }

      return Response.json({ error: "Method not allowed" }, { status: 405 });
    }

    if (!(await this.isAuthorizedClient(request))) {
      const wwwAuth =
        path === "/mcp" || /^\/d\/[^/]+\/mcp$/.test(path)
          ? buildWwwAuthenticateHeader(url.origin, path)
          : "Bearer";
      return Response.json(
        { error: "Unauthorized" },
        { status: 401, headers: { ...REST_CORS_HEADERS, "WWW-Authenticate": wwwAuth } }
      );
    }

    if (path === "/pair/code" && request.method === "POST") {
      const body = (await request.json().catch(() => ({}))) as { device_name?: string };
      const now = Date.now();
      let code = generatePairingCode();
      for (let i = 0; i < 8; i++) {
        const existing = await this.state.storage.get<PairingCodeRecord>(`pair:${code}`);
        if (!existing || existing.used || now > existing.expiresAt) break;
        code = generatePairingCode();
      }
      const record = createPairingRecord(
        typeof body.device_name === "string" ? body.device_name : undefined,
        now,
        code
      );
      await this.state.storage.put(`pair:${record.code}`, record);
      const wsUrl = `wss://${url.host}/agent/ws`;
      return Response.json({
        ok: true,
        code: record.code,
        formatted_code: formatPairingCode(record.code),
        expires_in: PAIRING_TTL_SECONDS,
        hub_url: url.origin,
        redeem_url: `${url.origin}/pair/redeem`,
        ws_url: wsUrl,
      });
    }

    if (path === "/pair" && request.method === "POST") {
      const body = (await request.json().catch(() => ({}))) as { name?: string };
      const name = (body.name || "phone").trim();
      const wsUrl = `wss://${url.host}/agent/ws`;
      const token = this.env.HUB_AUTH_TOKEN || this.env.DEVICE_ENROLL_TOKEN || "";
      return Response.json({ deviceName: name, hubWsUrl: wsUrl, pairingUri: buildPairingUri(wsUrl, token, name) });
    }

    // Per-device direct MCP endpoint: /d/:device/mcp (100% transparent HTTP-over-WSS passthrough)
    const directMcpMatch = path.match(/^\/d\/([^/]+)\/mcp$/);
    const pinnedDevice = directMcpMatch
      ? decodeURIComponent(directMcpMatch[1])
      : path === "/mcp"
        ? (url.searchParams.get("device") ?? request.headers.get("X-GhostDroid-Device") ?? "").trim()
        : "";

    if (directMcpMatch || (path === "/mcp" && pinnedDevice)) {
      try {
        const bodyText = request.method === "POST" ? await request.text() : "";
        const forwardHeaders: Record<string, string> = {};
        const sid = request.headers.get("Mcp-Session-Id");
        if (sid) forwardHeaders["mcp-session-id"] = sid;
        const accept = request.headers.get("Accept");
        if (accept) forwardHeaders["accept"] = accept;
        const proxied = await handleDirectDeviceMcp(
          this,
          pinnedDevice,
          request.method,
          bodyText,
          forwardHeaders,
          this.runtime()
        );
        const respHeaders: Record<string, string> = {
          ...REST_CORS_HEADERS,
          ...(proxied.headers ?? {}),
        };
        if (!respHeaders["Mcp-Session-Id"]) {
          respHeaders["Mcp-Session-Id"] = sid ?? crypto.randomUUID();
        }
        if (proxied.status === 204 || proxied.status === 202) {
          return new Response(null, { status: proxied.status, headers: respHeaders });
        }
        respHeaders["Content-Type"] = proxied.contentType ?? "application/json; charset=utf-8";
        return new Response(proxied.body, { status: proxied.status, headers: respHeaders });
      } catch (err) {
        const msg = err instanceof Error ? err.message : String(err);
        return Response.json(
          { jsonrpc: "2.0", id: null, error: { code: -32000, message: msg } },
          { status: 503, headers: REST_CORS_HEADERS }
        );
      }
    }

    if (path === "/mcp") {
      if (request.method === "DELETE") return new Response(null, { status: 204, headers: REST_CORS_HEADERS });
      if (request.method !== "POST") return Response.json({ error: "Use POST" }, { status: 405, headers: REST_CORS_HEADERS });
      const rpc = (await request.json()) as JsonRpcRequest;
      const resp = await handleMcpRpc(this, rpc, this.runtime(), url.origin);
      if (!resp) return new Response(null, { status: 202, headers: REST_CORS_HEADERS });
      return Response.json(resp, {
        headers: {
          ...REST_CORS_HEADERS,
          "Mcp-Session-Id": request.headers.get("Mcp-Session-Id") ?? crypto.randomUUID(),
        },
      });
    }

    return Response.json({ error: "Not found" }, { status: 404 });
  }

  webSocketMessage(ws: WebSocket, message: string | ArrayBuffer): void {
    const raw = typeof message === "string" ? message : new TextDecoder().decode(message);
    let msg: AgentInboundMessage;
    try {
      msg = JSON.parse(raw) as AgentInboundMessage;
    } catch {
      return;
    }

    const validEnrollTokens = [this.env.HUB_AUTH_TOKEN, this.env.DEVICE_ENROLL_TOKEN]
      .map((t) => (t || "").trim())
      .filter(Boolean);
    if (msg.type === "register") {
      if (!validEnrollTokens.includes((msg.token || "").trim())) {
        ws.send(JSON.stringify({ type: "error", code: "UNAUTHORIZED", message: "Invalid token" }));
        ws.close(4003, "Unauthorized");
        return;
      }
      const devId = (msg.deviceId || "android").trim();
      // Close any older socket with the same deviceId
      for (const existing of this.state.getWebSockets()) {
        if (existing === ws) continue;
        const att = existing.deserializeAttachment() as DeviceMeta | null;
        if (att?.deviceId === devId) {
          try { existing.close(4009, "Replaced by newer connection"); } catch {}
        }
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
      ws.serializeAttachment(meta);
      ws.send(JSON.stringify({ type: "registered", ok: true, deviceId: devId }));
      return;
    }

    const att = ws.deserializeAttachment() as DeviceMeta | null;
    if (!att?.deviceId) return;

    if (msg.type === "ping") {
      const updated: DeviceMeta = {
        ...att,
        shizukuConnected: typeof msg.shizukuConnected === "boolean" ? msg.shizukuConnected : att.shizukuConnected,
        lastSeenAt: new Date().toISOString(),
      };
      ws.serializeAttachment(updated);
      ws.send(JSON.stringify({ type: "pong" }));
      return;
    }

    if (msg.type === "rpc_res") {
      const pending = this.pending.get(msg.id);
      if (!pending) return;
      clearTimeout(pending.timer);
      this.pending.delete(msg.id);
      if (msg.ok) pending.resolve(msg.result);
      else pending.reject(new DeviceRpcError(msg.error || msg.errorCode || "Device RPC failed", msg.errorCode));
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
  }

  webSocketClose(ws: WebSocket, code: number, reason: string): void {
    try { ws.close(code, reason); } catch {}
  }

  webSocketError(ws: WebSocket): void {
    try { ws.close(1011, "WebSocket error"); } catch {}
  }
}
