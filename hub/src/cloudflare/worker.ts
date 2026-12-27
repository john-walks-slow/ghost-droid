/**
 * Cloudflare Workers + Hibernatable Durable Object Hub for Android ADB Gateway v0.3.2.
 * Uses state.acceptWebSocket() + serializeAttachment() so WebSockets survive DO hibernation
 * with zero idle disconnects and zero wasted CPU billing.
 */
import { handleMcpRpc, SERVER_INFO } from "../core/mcp.js";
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
  type AgentInboundMessage,
  type DeviceBridge,
  type DeviceMeta,
  type HubRuntimeConfig,
  type JsonRpcRequest,
  type RpcRequestMessage,
} from "../core/protocol.js";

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

  constructor(private readonly state: DurableObjectState, private readonly env: Env) {
    // Allow Cloudflare edge to auto-reply to lightweight pings without even waking DO if needed
    try {
      this.state.setWebSocketAutoResponse(new WebSocketRequestResponsePair('{"type":"ping"}', '{"type":"pong"}'));
    } catch {
      // Ignore if unsupported
    }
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
    timeoutMs = 30_000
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
    const frame: RpcRequestMessage = { type: "rpc_req", id: reqId, method, params };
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

  async fetch(request: Request): Promise<Response> {
    const url = new URL(request.url);
    const path = url.pathname.replace(/\/+$/, "") || "/";

    if (request.method === "OPTIONS") {
      return new Response(null, {
        status: 204,
        headers: {
          "Access-Control-Allow-Origin": "*",
          "Access-Control-Allow-Methods": "GET, POST, DELETE, OPTIONS",
          "Access-Control-Allow-Headers": "Authorization, Content-Type, Accept, Mcp-Session-Id",
        },
      });
    }

    if (path === "/health" && request.method === "GET") {
      const rt = this.runtime();
      return Response.json({
        status: "ok",
        service: SERVER_INFO.name,
        version: "0.4.0",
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
      const token = this.env.DEVICE_ENROLL_TOKEN || this.env.HUB_AUTH_TOKEN;
      const wsUrl = `wss://${url.host}/agent/ws`;
      return Response.json({
        ok: true,
        ws_url: wsUrl,
        device_token: token,
        device_name: resolvedName,
        hub_url: url.origin,
      });
    }

    const auth = request.headers.get("Authorization") ?? "";
    if (!auth.startsWith("Bearer ") || auth.slice(7).trim() !== this.env.HUB_AUTH_TOKEN) {
      return Response.json({ error: "Unauthorized" }, { status: 401, headers: { "WWW-Authenticate": "Bearer" } });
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
      const token = this.env.DEVICE_ENROLL_TOKEN || this.env.HUB_AUTH_TOKEN;
      return Response.json({ deviceName: name, hubWsUrl: wsUrl, pairingUri: buildPairingUri(wsUrl, token, name) });
    }

    if (path === "/mcp") {
      if (request.method === "DELETE") return new Response(null, { status: 204 });
      if (request.method !== "POST") return Response.json({ error: "Use POST" }, { status: 405 });
      const rpc = (await request.json()) as JsonRpcRequest;
      const resp = await handleMcpRpc(this, rpc, this.runtime());
      if (!resp) return new Response(null, { status: 202 });
      return Response.json(resp, {
        headers: {
          "Access-Control-Allow-Origin": "*",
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

    const expectedToken = this.env.DEVICE_ENROLL_TOKEN || this.env.HUB_AUTH_TOKEN;
    if (msg.type === "register") {
      if (msg.token !== expectedToken) {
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
        appVersion: msg.appVersion || "0.3.2",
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
      else pending.reject(new Error(msg.error || msg.errorCode || "Device RPC failed"));
    }
  }

  webSocketClose(ws: WebSocket, code: number, reason: string): void {
    try { ws.close(code, reason); } catch {}
  }

  webSocketError(ws: WebSocket): void {
    try { ws.close(1011, "WebSocket error"); } catch {}
  }
}
