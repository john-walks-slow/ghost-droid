/**
 * Runtime-agnostic MCP Streamable HTTP router (JSON-RPC 2.0) for GhostDroid Hub v0.9.0.
 * Zero Node-only imports — runs identically on Node/VPS and Cloudflare Workers.
 *
 * Unified Architecture (v0.9.0):
 *  - Per-device endpoints (`/d/:device/mcp`, `?device=`, `X-GhostDroid-Device`):
 *    100% transparent HTTP-over-WSS passthrough directly to the phone's GhostHttpEngine.
 *  - Multi-device Hub root (`/mcp`):
 *    Delegates `initialize`, `tools/list`, and `tools/call` straight to the target phone's
 *    GhostHttpEngine over WSS (so native image blocks, schemas, and error codes remain
 *    single-source-of-truth on Android), while adding `list_devices` and live `device_id`
 *    routing across all connected phones.
 *  - Automatically falls back to legacy `rpc_req` for pre-v0.9.0 Android agents.
 */
import type {
  DeviceBridge,
  DeviceMeta,
  HubRuntimeConfig,
  HttpProxyResponse,
  JsonRpcRequest,
  JsonRpcResponse,
} from "./protocol.js";

export const SERVER_INFO = { name: "ghostdroid-hub", version: "0.9.0" } as const;
export const MCP_INSTRUCTIONS =
  "GhostDroid v0.9.0 controls real Android devices via Shizuku (UID 2000). Use list_devices to inspect connected phones, or connect directly to a specific phone at /d/<deviceId>/mcp. When multiple devices are connected on /mcp, pass device_id in tool arguments. Use /blob with file_transfer for zero-Base64 binary file transfers.";
export const SUPPORTED_PROTOCOL_VERSIONS = ["2025-06-18", "2025-03-26", "2024-11-05"] as const;
export const DEFAULT_PROTOCOL_VERSION = "2025-03-26";

const LONG_RUNNING_TOOLS = new Set(["sms", "notifications", "camera", "audio", "file_transfer"]);

export const LIST_DEVICES_TOOL = {
  name: "list_devices",
  description:
    "List all Android devices currently connected to the Hub over Reverse WSS (including model, Android version, appVersion, and per-device direct MCP/REST URLs).",
  inputSchema: { type: "object", properties: {}, additionalProperties: false },
} as const;

/** Fallback static tool definitions used only when zero devices are connected or a legacy agent fails tools_list. */
export const MCP_TOOLS = [
  LIST_DEVICES_TOOL,
  {
    name: "observe",
    description:
      "Single-call Mobile ACI observation: returns snapshotId, foreground app, screenHash, compact UI nodes, and Set-of-Mark screenshot.",
    inputSchema: {
      type: "object",
      properties: {
        device_id: { type: "string", description: "Target device alias (e.g. phone, tablet). Omit if only 1 device." },
        display: { type: "string", enum: ["virtual", "main"], default: "virtual" },
      },
    },
  },
  {
    name: "act",
    description: "Execute a semantic or compound UI action (tap_id, type_into, tap, swipe, keyevent, open_app).",
    inputSchema: {
      type: "object",
      properties: {
        device_id: { type: "string" },
        type: { type: "string" },
      },
      required: ["type"],
    },
  },
  {
    name: "shell",
    description: "Execute a UID 2000 shell command on a connected Android device via Shizuku.",
    inputSchema: {
      type: "object",
      properties: {
        device_id: { type: "string" },
        command: { type: "string" },
      },
      required: ["command"],
    },
  },
] as const;

export function buildAgentInstructions(_runtime: HubRuntimeConfig): string {
  return MCP_INSTRUCTIONS;
}

function resolveConfirmed(args: Record<string, unknown>, runtime: HubRuntimeConfig): boolean {
  if (typeof args.confirmed === "boolean") return args.confirmed;
  return runtime.guardrailMode === "off";
}

function resolveDisplayParam(args: Record<string, unknown>, runtime: HubRuntimeConfig): { display: string; displayId?: number } {
  const explicitId =
    typeof args.display_id === "number"
      ? args.display_id
      : typeof args.displayId === "number"
        ? args.displayId
        : undefined;
  const display = typeof args.display === "string" ? args.display : runtime.preferredDisplay;
  return { display, displayId: explicitId };
}

function injectDeviceIdSchema(tool: Record<string, unknown>, devices: DeviceMeta[]): Record<string, unknown> {
  const schema = tool.inputSchema;
  if (!schema || typeof schema !== "object") return tool;
  const schemaObj = schema as Record<string, unknown>;
  const props = (schemaObj.properties && typeof schemaObj.properties === "object"
    ? { ...(schemaObj.properties as Record<string, unknown>) }
    : {}) as Record<string, unknown>;

  const deviceProp: Record<string, unknown> = {
    type: "string",
    description:
      devices.length > 1
        ? `Target device alias (required when multiple devices are online: ${devices.map((d) => d.deviceId).join(", ")}).`
        : "Target device alias (e.g. phone, tablet). Omit if only 1 device is connected.",
  };
  if (devices.length > 1) {
    deviceProp.enum = devices.map((d) => d.deviceId);
  }
  props.device_id = deviceProp;

  return {
    ...tool,
    inputSchema: {
      ...schemaObj,
      properties: props,
    },
  };
}

function resolveTargetDeviceMeta(bridge: DeviceBridge, explicitDeviceId: string | undefined): DeviceMeta {
  const devices = bridge.listDevices();
  const cleanId = explicitDeviceId?.trim();
  if (cleanId) {
    const found = devices.find((d) => d.deviceId === cleanId);
    if (!found) {
      const online = devices.map((d) => d.deviceId).join(", ") || "none";
      throw new Error(`Device '${cleanId}' is not connected. Online: ${online}`);
    }
    return found;
  }
  if (devices.length === 0) {
    throw new Error("No Android devices are currently connected.");
  }
  if (devices.length > 1) {
    const ids = devices.map((d) => d.deviceId).join(", ");
    throw new Error(
      `AMBIGUOUS_DEVICE: Multiple devices connected (${ids}). Pass device_id in tool arguments, call list_devices, or connect directly to /d/<deviceId>/mcp.`
    );
  }
  return devices[0];
}

/**
 * Pure transparent HTTP-over-WSS passthrough for per-device MCP endpoints (`/d/:device/mcp`, `?device=`, `X-GhostDroid-Device`).
 * Zero Hub JSON-RPC re-implementation: the phone's GhostHttpEngine handles the entire MCP request verbatim.
 */
export async function handleDirectDeviceMcp(
  bridge: DeviceBridge,
  deviceId: string,
  method: string,
  bodyText: string,
  headers: Record<string, string>,
  runtime: HubRuntimeConfig
): Promise<HttpProxyResponse> {
  const target = resolveTargetDeviceMeta(bridge, deviceId);
  if (target.httpProxy && bridge.proxyHttp) {
    let timeoutMs = 60_000;
    if (method === "POST" && bodyText.trim()) {
      try {
        const parsed = JSON.parse(bodyText) as JsonRpcRequest;
        const toolName = String(parsed.params?.name ?? "");
        if (parsed.method === "tools/call" && LONG_RUNNING_TOOLS.has(toolName)) {
          timeoutMs = 130_000;
        }
      } catch {
        // Let GhostHttpEngine return standard JSON-RPC -32700 Parse error
      }
    }
    return bridge.proxyHttp(
      target.deviceId,
      {
        method,
        path: "/mcp",
        headers,
        body: bodyText,
      },
      timeoutMs
    );
  }

  // Graceful fallback for legacy pre-v0.9.0 Android agents
  if (method === "DELETE") {
    return { status: 204, body: "" };
  }
  if (method !== "POST") {
    return { status: 405, contentType: "application/json; charset=utf-8", body: JSON.stringify({ error: "Use POST" }) };
  }
  let rpc: JsonRpcRequest;
  try {
    rpc = JSON.parse(bodyText) as JsonRpcRequest;
  } catch {
    return {
      status: 400,
      contentType: "application/json; charset=utf-8",
      body: JSON.stringify({ jsonrpc: "2.0", id: null, error: { code: -32700, message: "Parse error" } }),
    };
  }
  if (rpc.method === "tools/call" && rpc.params && typeof rpc.params === "object") {
    const args = (rpc.params.arguments && typeof rpc.params.arguments === "object"
      ? { ...(rpc.params.arguments as Record<string, unknown>) }
      : {}) as Record<string, unknown>;
    if (!args.device_id) args.device_id = target.deviceId;
    rpc = { ...rpc, params: { ...rpc.params, arguments: args } };
  }
  const resp = await handleMcpRpc(bridge, rpc, runtime);
  if (!resp) return { status: 202, body: "" };
  return {
    status: 200,
    contentType: "application/json; charset=utf-8",
    body: JSON.stringify(resp),
  };
}

/** Legacy base64 image unpacker (only used when talking to pre-v0.9.0 devices without httpProxy). */
function formatToolResultLegacy(res: unknown): { content: Array<Record<string, unknown>> } {
  if (!res || typeof res !== "object" || Array.isArray(res)) {
    return { content: [{ type: "text", text: JSON.stringify(res) }] };
  }
  const obj = { ...(res as Record<string, unknown>) };
  let b64: string | undefined;
  let mime = "image/webp";

  if (typeof obj.screenshotBase64 === "string" && obj.screenshotBase64.length > 0) {
    b64 = obj.screenshotBase64;
    mime = typeof obj.screenshotMime === "string" ? obj.screenshotMime : "image/webp";
    delete obj.screenshotBase64;
    delete obj.screenshotMime;
  } else if (typeof obj.dataBase64 === "string" && obj.dataBase64.length > 0) {
    b64 = obj.dataBase64;
    mime = typeof obj.mimeType === "string" ? obj.mimeType : "image/webp";
    delete obj.dataBase64;
  } else if (typeof obj.base64 === "string" && obj.base64.length > 0) {
    b64 = obj.base64;
    mime = typeof obj.mime_type === "string" ? obj.mime_type : typeof obj.mimeType === "string" ? obj.mimeType : "image/jpeg";
    delete obj.base64;
  }

  const content: Array<Record<string, unknown>> = [{ type: "text", text: JSON.stringify(obj) }];
  if (b64) {
    content.push({ type: "image", data: b64, mimeType: mime });
  }
  return { content };
}

async function resolveDynamicToolsList(bridge: DeviceBridge): Promise<Array<Record<string, unknown>>> {
  const devices = bridge.listDevices();
  if (devices.length === 0) {
    return MCP_TOOLS as unknown as Array<Record<string, unknown>>;
  }
  const primary = devices.find((d) => d.httpProxy) ?? devices[0];
  try {
    let rawTools: unknown[] | null = null;
    if (primary.httpProxy && bridge.proxyHttp) {
      const proxyRes = await bridge.proxyHttp(
        primary.deviceId,
        {
          method: "POST",
          path: "/mcp",
          body: JSON.stringify({ jsonrpc: "2.0", id: 1, method: "tools/list", params: {} }),
        },
        15_000
      );
      if (proxyRes.status === 200 && proxyRes.body) {
        const parsed = JSON.parse(proxyRes.body) as JsonRpcResponse;
        const resultObj = parsed.result as Record<string, unknown> | undefined;
        if (Array.isArray(resultObj?.tools)) rawTools = resultObj.tools;
      }
    } else {
      const raw = (await bridge.invokeDevice(primary.deviceId, "tools_list", {}, 15_000, "mcp")) as Record<string, unknown>;
      if (Array.isArray(raw?.tools)) rawTools = raw.tools;
    }

    if (rawTools && rawTools.length > 0) {
      const normalized = rawTools
        .filter((t): t is Record<string, unknown> => Boolean(t && typeof t === "object" && typeof (t as Record<string, unknown>).name === "string"))
        .map((t) => injectDeviceIdSchema(t, devices));
      return [LIST_DEVICES_TOOL as unknown as Record<string, unknown>, ...normalized];
    }
  } catch {
    // Fall back gracefully to static core tools
  }
  return MCP_TOOLS as unknown as Array<Record<string, unknown>>;
}

export async function handleToolCall(
  bridge: DeviceBridge,
  name: string,
  args: Record<string, unknown>,
  runtime: HubRuntimeConfig,
  origin?: string
): Promise<{ content: Array<Record<string, unknown>>; isError?: boolean }> {
  if (name === "list_devices") {
    const enriched = bridge.listDevices().map((d) => ({
      ...d,
      ...(origin
        ? {
            mcpUrl: `${origin}/d/${encodeURIComponent(d.deviceId)}/mcp`,
            apiUrl: `${origin}/api/v1/devices/${encodeURIComponent(d.deviceId)}`,
          }
        : {}),
    }));
    return {
      content: [{ type: "text", text: JSON.stringify(enriched, null, 2) }],
    };
  }

  const explicitDeviceId = typeof args.device_id === "string" ? args.device_id : undefined;
  const target = resolveTargetDeviceMeta(bridge, explicitDeviceId);

  // Unified v0.9.0 path: forward tools/call directly to the phone's GhostHttpEngine
  if (target.httpProxy && bridge.proxyHttp) {
    const cleanArgs: Record<string, unknown> = { ...args };
    delete cleanArgs.device_id;
    const timeoutMs = LONG_RUNNING_TOOLS.has(name) ? 130_000 : 60_000;
    const proxyRes = await bridge.proxyHttp(
      target.deviceId,
      {
        method: "POST",
        path: "/mcp",
        body: JSON.stringify({
          jsonrpc: "2.0",
          id: 1,
          method: "tools/call",
          params: { name, arguments: cleanArgs },
        }),
      },
      timeoutMs
    );
    if (proxyRes.status !== 200) {
      let msg = proxyRes.body || `Device returned HTTP ${proxyRes.status}`;
      try {
        const parsed = JSON.parse(proxyRes.body) as Record<string, unknown>;
        if (typeof parsed.error === "string") msg = parsed.error;
      } catch {}
      return { content: [{ type: "text", text: msg }], isError: true };
    }
    const parsed = JSON.parse(proxyRes.body) as JsonRpcResponse;
    if (parsed.error) {
      return { content: [{ type: "text", text: parsed.error.message }], isError: true };
    }
    return (parsed.result as { content: Array<Record<string, unknown>>; isError?: boolean }) ?? {
      content: [{ type: "text", text: "{}" }],
    };
  }

  // Legacy pre-v0.9.0 RPC fallback
  const deviceId = target.deviceId;
  if (name === "observe") {
    const { display, displayId } = resolveDisplayParam(args, runtime);
    const res = await bridge.invokeDevice(
      deviceId,
      "observe",
      {
        display,
        displayId,
        includeScreenshot: args.include_screenshot ?? args.includeScreenshot ?? true,
        annotateSom: args.annotate_som ?? args.annotateSom ?? true,
        quality: args.quality ?? 70,
        maxWidth: args.max_width ?? args.maxWidth ?? 720,
        format: args.format ?? "webp",
        ifNoneMatch: args.if_none_match ?? args.ifNoneMatch,
      },
      60_000,
      "mcp"
    );
    return formatToolResultLegacy(res);
  }

  if (name === "act") {
    const { display, displayId } = resolveDisplayParam(args, runtime);
    const payload: Record<string, unknown> = { ...args, display, confirmed: resolveConfirmed(args, runtime) };
    delete payload.device_id;
    delete payload.display_id;
    if (displayId !== undefined) payload.displayId = displayId;
    const res = await bridge.invokeDevice(deviceId, "act", payload, 60_000, "mcp");
    return { content: [{ type: "text", text: JSON.stringify(res) }] };
  }

  const payload: Record<string, unknown> = { ...args };
  delete payload.device_id;
  if (typeof args.display_id === "number" && payload.displayId === undefined) {
    payload.displayId = args.display_id;
    delete payload.display_id;
  }
  const timeoutMs = LONG_RUNNING_TOOLS.has(name) ? 130_000 : 60_000;
  const res = await bridge.invokeDevice(deviceId, name, payload, timeoutMs, "mcp");
  return formatToolResultLegacy(res);
}

export async function handleMcpRpc(
  bridge: DeviceBridge,
  req: JsonRpcRequest,
  runtime: HubRuntimeConfig,
  origin?: string
): Promise<JsonRpcResponse | null> {
  const reqId = req.id ?? null;
  const method = req.method ?? "";
  const params = req.params ?? {};

  if (method === "notifications/initialized" || (req.id === undefined && method.startsWith("notifications/"))) {
    return null;
  }
  if (method === "initialize") {
    const devices = bridge.listDevices();
    const proxyDevice = devices.find((d) => d.httpProxy);
    if (proxyDevice && bridge.proxyHttp) {
      try {
        const proxyRes = await bridge.proxyHttp(
          proxyDevice.deviceId,
          {
            method: "POST",
            path: "/mcp",
            body: JSON.stringify({ jsonrpc: "2.0", id: reqId, method: "initialize", params }),
          },
          15_000
        );
        if (proxyRes.status === 200 && proxyRes.body) {
          const parsed = JSON.parse(proxyRes.body) as JsonRpcResponse;
          if (parsed.result && typeof parsed.result === "object") {
            const r = { ...(parsed.result as Record<string, unknown>) };
            if (devices.length > 1) {
              const list = devices.map((d) => d.deviceId).join(", ");
              r.instructions = `${String(r.instructions ?? "")} Multi-device Hub active (${devices.length} online: ${list}): call list_devices or pass device_id in tool arguments.`;
            }
            return { jsonrpc: "2.0", id: reqId, result: r };
          }
        }
      } catch {
        // Fall through to minimal Hub initialize response
      }
    }
    const requested = typeof params.protocolVersion === "string" ? params.protocolVersion : "";
    const negotiated = (SUPPORTED_PROTOCOL_VERSIONS as readonly string[]).includes(requested)
      ? requested
      : DEFAULT_PROTOCOL_VERSION;
    return {
      jsonrpc: "2.0",
      id: reqId,
      result: {
        protocolVersion: negotiated,
        capabilities: { tools: {} },
        serverInfo: SERVER_INFO,
        instructions: buildAgentInstructions(runtime),
      },
    };
  }
  if (method === "ping") {
    return { jsonrpc: "2.0", id: reqId, result: {} };
  }
  if (method === "tools/list") {
    const tools = await resolveDynamicToolsList(bridge);
    return { jsonrpc: "2.0", id: reqId, result: { tools } };
  }
  if (method === "tools/call") {
    try {
      const toolName = String(params.name ?? "");
      const toolArgs = (params.arguments && typeof params.arguments === "object"
        ? params.arguments
        : {}) as Record<string, unknown>;
      const result = await handleToolCall(bridge, toolName, toolArgs, runtime, origin);
      return { jsonrpc: "2.0", id: reqId, result };
    } catch (err) {
      const msg = err instanceof Error ? err.message : String(err);
      return {
        jsonrpc: "2.0",
        id: reqId,
        result: { content: [{ type: "text", text: `Error: ${msg}` }], isError: true },
      };
    }
  }
  return {
    jsonrpc: "2.0",
    id: reqId,
    error: { code: -32601, message: `Method not found: ${method}` },
  };
}
