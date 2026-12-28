/**
 * Runtime-agnostic REST API v1 router for GhostDroid Hub v0.9.0.
 * Zero Node-only imports — runs identically on Node/VPS and Cloudflare Workers.
 *
 * Unified Architecture (v0.9.0):
 *  - Device-scoped REST requests (`/api/v1/tools`, `/api/v1/tools/:tool`,
 *    `/api/v1/devices/:device/tools`, `/api/v1/devices/:device/tools/:tool`)
 *    proxy directly to the target phone's GhostHttpEngine over WSS (`http_req`/`http_res`).
 *  - `GET /api/v1/devices` lists all connected devices with ready-to-use `mcpUrl` and `apiUrl`.
 *  - Automatically falls back to legacy `rpc_req` for pre-v0.9.0 Android agents.
 */
import { DeviceRpcError, type DeviceBridge, type DeviceMeta } from "./protocol.js";

export const REST_API_VERSION = "0.9.0";
export const REST_SERVICE_NAME = "ghostdroid-hub";

export const REST_CORS_HEADERS: Record<string, string> = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Methods": "GET, POST, PUT, DELETE, OPTIONS",
  "Access-Control-Allow-Headers": "Authorization, Content-Type, Accept, Mcp-Session-Id, X-GhostDroid-Device",
  "Access-Control-Expose-Headers": "Mcp-Session-Id",
};

const LONG_RUNNING_TOOLS = new Set(["sms", "notifications", "camera", "audio", "file_transfer"]);
const DEFAULT_TOOL_TIMEOUT_MS = 60_000;
const LONG_TOOL_TIMEOUT_MS = 130_000;

export interface RestRequestContext {
  method: string;
  path: string;
  url: URL;
  isAuthorized: boolean;
  deviceHeader?: string | null;
  readBodyText: () => Promise<string>;
}

export interface RestResponse {
  status: number;
  body: unknown;
  headers?: Record<string, string>;
}

function errorResponse(status: number, code: string, message: string, extraHeaders?: Record<string, string>): RestResponse {
  return {
    status,
    body: { ok: false, error: { code, message } },
    headers: { ...REST_CORS_HEADERS, ...extraHeaders },
  };
}

function okResponse(body: Record<string, unknown>): RestResponse {
  return {
    status: 200,
    body: { ok: true, ...body },
    headers: { ...REST_CORS_HEADERS },
  };
}

export function resolveToolTimeoutMs(tool: string): number {
  return LONG_RUNNING_TOOLS.has(tool) ? LONG_TOOL_TIMEOUT_MS : DEFAULT_TOOL_TIMEOUT_MS;
}

export function mapRpcErrorToRest(err: unknown): RestResponse {
  const message = err instanceof Error ? err.message : String(err);
  const code = err instanceof DeviceRpcError ? err.code : undefined;
  const upperCode = code?.toUpperCase() ?? "";
  const lowerMsg = message.toLowerCase();

  if (
    upperCode === "API_DISABLED" ||
    message.includes("API_DISABLED") ||
    (lowerMsg.includes("rest api") && lowerMsg.includes("disabled"))
  ) {
    return errorResponse(503, "API_DISABLED", message);
  }

  if (upperCode === "CAPABILITY_DISABLED" || message.includes("CAPABILITY_DISABLED")) {
    return errorResponse(403, "CAPABILITY_DISABLED", message);
  }

  if (
    upperCode === "UNKNOWN_TOOL" ||
    upperCode === "-32601" ||
    message.includes("UNKNOWN_TOOL") ||
    lowerMsg.includes("unknown tool") ||
    lowerMsg.includes("method not found")
  ) {
    return errorResponse(404, "UNKNOWN_TOOL", message);
  }

  if (upperCode === "INVALID_PARAMS" || upperCode === "-32602") {
    return errorResponse(400, "INVALID_PARAMS", message);
  }

  if (
    upperCode === "DEVICE_OFFLINE" ||
    lowerMsg.includes("is not connected") ||
    lowerMsg.includes("no android devices")
  ) {
    return errorResponse(503, "DEVICE_OFFLINE", message);
  }

  if (upperCode === "TIMEOUT" || lowerMsg.includes("rpc timeout") || lowerMsg.includes("proxy timeout")) {
    return errorResponse(504, "TIMEOUT", message);
  }

  if (err instanceof DeviceRpcError) {
    return errorResponse(422, code || "TOOL_ERROR", message);
  }

  return errorResponse(500, "INTERNAL_ERROR", message);
}

function resolveTargetDevice(
  bridge: DeviceBridge,
  explicitDevice: string | undefined,
  ctx: RestRequestContext
): { deviceId: string; meta?: DeviceMeta } | { error: RestResponse } {
  const devices = bridge.listDevices();
  const candidate = (
    explicitDevice ||
    ctx.url.searchParams.get("device") ||
    ctx.deviceHeader ||
    ""
  ).trim();

  if (candidate) {
    const meta = devices.find((d) => d.deviceId === candidate);
    return { deviceId: candidate, meta };
  }

  if (devices.length === 0) {
    return { error: errorResponse(503, "DEVICE_OFFLINE", "No Android devices are currently connected.") };
  }
  if (devices.length > 1) {
    const ids = devices.map((d) => d.deviceId).join(", ");
    return {
      error: errorResponse(
        400,
        "AMBIGUOUS_DEVICE",
        `Multiple devices connected (${ids}). Specify ?device=<id>, X-GhostDroid-Device header, or /api/v1/devices/<id>/...`
      ),
    };
  }
  return { deviceId: devices[0].deviceId, meta: devices[0] };
}

function decodeSegment(raw: string): string {
  try {
    return decodeURIComponent(raw);
  } catch {
    return raw;
  }
}

export async function handleRestRequest(
  bridge: DeviceBridge,
  ctx: RestRequestContext
): Promise<RestResponse | null> {
  const { method, path } = ctx;
  if (path !== "/api/v1" && !path.startsWith("/api/v1/")) {
    return null;
  }

  if (path === "/api/v1/health" && method === "GET") {
    return okResponse({
      service: REST_SERVICE_NAME,
      version: REST_API_VERSION,
      endpoints: {
        mcp: "/mcp",
        deviceMcp: "/d/:device/mcp",
        rest: "/api/v1",
        blob: "/blob",
      },
    });
  }

  if (!ctx.isAuthorized) {
    return errorResponse(401, "UNAUTHORIZED", "Unauthorized: Bearer token required", {
      "WWW-Authenticate": "Bearer",
    });
  }

  if (path === "/api/v1/devices" && method === "GET") {
    const origin = ctx.url.origin;
    const devices = bridge.listDevices().map((d) => ({
      ...d,
      mcpUrl: `${origin}/d/${encodeURIComponent(d.deviceId)}/mcp`,
      apiUrl: `${origin}/api/v1/devices/${encodeURIComponent(d.deviceId)}`,
    }));
    return okResponse({ devices });
  }

  if (path === "/api/v1/tools" && method === "GET") {
    const resolved = resolveTargetDevice(bridge, undefined, ctx);
    if ("error" in resolved) return resolved.error;
    return invokeToolsList(bridge, resolved.deviceId, resolved.meta);
  }

  const deviceToolsMatch = path.match(/^\/api\/v1\/devices\/([^/]+)\/tools$/);
  if (deviceToolsMatch && method === "GET") {
    const deviceId = decodeSegment(deviceToolsMatch[1]);
    const meta = bridge.listDevices().find((d) => d.deviceId === deviceId);
    return invokeToolsList(bridge, deviceId, meta);
  }

  const deviceToolCallMatch = path.match(/^\/api\/v1\/devices\/([^/]+)\/tools\/([^/]+)$/);
  if (deviceToolCallMatch && method === "POST") {
    const deviceId = decodeSegment(deviceToolCallMatch[1]);
    const tool = decodeSegment(deviceToolCallMatch[2]);
    const meta = bridge.listDevices().find((d) => d.deviceId === deviceId);
    return invokeTool(bridge, deviceId, meta, tool, ctx);
  }

  const toolCallMatch = path.match(/^\/api\/v1\/tools\/([^/]+)$/);
  if (toolCallMatch && method === "POST") {
    const resolved = resolveTargetDevice(bridge, undefined, ctx);
    if ("error" in resolved) return resolved.error;
    const tool = decodeSegment(toolCallMatch[1]);
    return invokeTool(bridge, resolved.deviceId, resolved.meta, tool, ctx);
  }

  return errorResponse(404, "NOT_FOUND", `REST endpoint not found: ${method} ${path}`);
}

async function invokeToolsList(
  bridge: DeviceBridge,
  deviceId: string,
  meta?: DeviceMeta
): Promise<RestResponse> {
  if (meta?.httpProxy && bridge.proxyHttp) {
    try {
      const proxyRes = await bridge.proxyHttp(
        deviceId,
        { method: "GET", path: "/api/v1/tools" },
        DEFAULT_TOOL_TIMEOUT_MS
      );
      const parsed = proxyRes.body ? JSON.parse(proxyRes.body) : {};
      return {
        status: proxyRes.status,
        body: parsed,
        headers: { ...REST_CORS_HEADERS, ...(proxyRes.headers ?? {}) },
      };
    } catch (err) {
      return mapRpcErrorToRest(err);
    }
  }

  try {
    const raw = await bridge.invokeDevice(deviceId, "tools_list", {}, DEFAULT_TOOL_TIMEOUT_MS, "api");
    let tools: unknown = raw;
    if (raw && typeof raw === "object" && !Array.isArray(raw) && "tools" in raw) {
      tools = (raw as { tools: unknown }).tools;
    }
    return okResponse({ device: deviceId, tools });
  } catch (err) {
    return mapRpcErrorToRest(err);
  }
}

async function invokeTool(
  bridge: DeviceBridge,
  deviceId: string,
  meta: DeviceMeta | undefined,
  tool: string,
  ctx: RestRequestContext
): Promise<RestResponse> {
  const rawBody = await ctx.readBodyText();

  if (meta?.httpProxy && bridge.proxyHttp) {
    try {
      const proxyRes = await bridge.proxyHttp(
        deviceId,
        {
          method: "POST",
          path: `/api/v1/tools/${encodeURIComponent(tool)}`,
          body: rawBody,
        },
        resolveToolTimeoutMs(tool)
      );
      const parsed = proxyRes.body ? JSON.parse(proxyRes.body) : {};
      return {
        status: proxyRes.status,
        body: parsed,
        headers: { ...REST_CORS_HEADERS, ...(proxyRes.headers ?? {}) },
      };
    } catch (err) {
      return mapRpcErrorToRest(err);
    }
  }

  let params: Record<string, unknown> = {};
  if (rawBody.trim().length > 0) {
    let parsed: unknown;
    try {
      parsed = JSON.parse(rawBody);
    } catch (err) {
      return errorResponse(400, "INVALID_JSON", `Invalid JSON body: ${err instanceof Error ? err.message : String(err)}`);
    }
    if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) {
      return errorResponse(400, "INVALID_JSON", "Request body must be a JSON object.");
    }
    params = parsed as Record<string, unknown>;
  }

  try {
    const result = await bridge.invokeDevice(
      deviceId,
      tool,
      params,
      resolveToolTimeoutMs(tool),
      "api"
    );
    return okResponse({ device: deviceId, tool, result });
  } catch (err) {
    return mapRpcErrorToRest(err);
  }
}
