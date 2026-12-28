/**
 * Runtime-agnostic MCP Streamable HTTP core (JSON-RPC 2.0) for GhostDroid Hub v0.8.0.
 * Zero Node-only imports — runs identically on Node/VPS and Cloudflare Workers.
 *
 * Dynamically discovers and proxies all device tools (full parity with REST API v1),
 * injects multi-device `device_id` targeting, and unpacks base64 images into native MCP image blocks.
 */
import type { DeviceBridge, HubRuntimeConfig, JsonRpcRequest, JsonRpcResponse } from "./protocol.js";

export const SERVER_INFO = { name: "ghostdroid-hub", version: "0.8.0" } as const;
export const MCP_INSTRUCTIONS =
  "GhostDroid controls a real Android device via Shizuku (UID 2000). Follow a 3-tier strategy: (1) On Android 16+, check app_functions_list first and prefer app_functions_call for direct semantic actions; (2) Otherwise use off-screen virtual display by default (display='virtual') with observe + act/type/key/launch so the user's main screen stays undisturbed, even while locked; (3) Switch to display='main' only when observe reports secureSurface=true or the user explicitly asks. v0.8.0 ACI tools (full parity across MCP and REST API v1 at /api/v1/devices/:device/tools/:tool and /api/v1/tools/:tool): UI (observe, act, type, key, launch, display), Media & Sensors (camera, audio, sensors), Comms & PIM (notifications, sms [list|wait|send with OTP auto-extraction], calls, calendar, alarm, contacts_search, clipboard, location_get), Files & System (file_transfer, shell, device_info, app_functions_*). Zero-token binary file transfer (use the Hub's temporary /blob relay for APKs, photos, or large files; blobs auto-expire after 10 minutes, max 64 MB): (a) PC -> Remote Phone: 1) curl -T app.apk -H \"Authorization: Bearer <HUB_AUTH_TOKEN>\" \"<HUB_ORIGIN>/blob?filename=app.apk\" -> get url; 2) file_transfer(action=\"download\", url=<url>, path=\"/sdcard/Download/app.apk\"); 3) shell(\"pm install -r /sdcard/Download/app.apk\"). (b) Remote Phone -> PC: 1) file_transfer(action=\"upload\", path=\"/sdcard/DCIM/...\", url=\"<HUB_ORIGIN>/blob?filename=...\", headers={\"Authorization\": \"Bearer <HUB_AUTH_TOKEN>\"}) -> get url; 2) curl -o local.jpg <url>. Error recovery: if a tool returns CAPABILITY_DISABLED, do not bypass via shell—tell the user which capability toggle to enable in GhostDroid Settings; if PERMISSION_MISSING is returned, tell the user which permission to grant; if HUMAN_TAKEOVER_ACTIVE is returned, pause mutating actions until the user hands control back.";
export const SUPPORTED_PROTOCOL_VERSIONS = ["2025-06-18", "2025-03-26", "2024-11-05"] as const;
export const DEFAULT_PROTOCOL_VERSION = "2025-03-26";

const LONG_RUNNING_TOOLS = new Set(["sms", "notifications", "camera", "audio", "file_transfer"]);

export const LIST_DEVICES_TOOL = {
  name: "list_devices",
  description: "List all Android devices currently connected to the Hub over Reverse WSS (auto-registered on connect).",
  inputSchema: { type: "object", properties: {}, additionalProperties: false },
} as const;

/** Fallback static tool definitions used only when no device is connected or a legacy agent does not support tools_list. */
export const MCP_TOOLS = [
  LIST_DEVICES_TOOL,
  {
    name: "observe",
    description:
      "Single-call Mobile ACI observation: returns snapshotId, foreground app, screenHash, compact UI nodes (id, center, 0..1000 normCenter), and Set-of-Mark screenshot. Pass display='virtual' (default, auto-creates/reuses off-screen virtual display) or 'main' (displayId=0).",
    inputSchema: {
      type: "object",
      properties: {
        device_id: { type: "string", description: "Target device alias (e.g. phone, tablet). Omit if only 1 device." },
        display: { type: "string", enum: ["virtual", "main"], default: "virtual" },
        display_id: { type: "integer" },
        include_screenshot: { type: "boolean", default: true },
        annotate_som: { type: "boolean", default: true },
        quality: { type: "integer", default: 70 },
        max_width: { type: "integer", default: 720 },
        if_none_match: { type: "string" },
      },
    },
  },
  {
    name: "act",
    description:
      "Execute a semantic or compound UI action (tap_id, type_into, tap, long_press, swipe, text, keyevent, open_app, open_uri, wait_for_element, scroll_to_text) with post-action settle and stuck detection.",
    inputSchema: {
      type: "object",
      properties: {
        device_id: { type: "string" },
        display: { type: "string", enum: ["virtual", "main"], default: "virtual" },
        display_id: { type: "integer" },
        type: { type: "string" },
        snapshotId: { type: "string" },
        elementId: { type: "integer" },
        coordSpace: { type: "string", enum: ["device_px", "normalized_1000"], default: "device_px" },
        x: { type: "integer" },
        y: { type: "integer" },
        text: { type: "string" },
        query: { type: "string" },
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
        timeout_sec: { type: "integer", default: 30 },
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

function injectDeviceIdSchema(tool: Record<string, unknown>): Record<string, unknown> {
  const schema = tool.inputSchema;
  if (!schema || typeof schema !== "object") return tool;
  const schemaObj = schema as Record<string, unknown>;
  const props = (schemaObj.properties && typeof schemaObj.properties === "object"
    ? { ...(schemaObj.properties as Record<string, unknown>) }
    : {}) as Record<string, unknown>;
  if (!("device_id" in props)) {
    props.device_id = {
      type: "string",
      description: "Target device alias (e.g. phone, tablet). Omit if only 1 device is connected.",
    };
  }
  return {
    ...tool,
    inputSchema: {
      ...schemaObj,
      properties: props,
    },
  };
}

/** Unpack any base64 image field into a native MCP image content block while keeping compact metadata in text. */
function formatToolResult(res: unknown): { content: Array<Record<string, unknown>> } {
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
  try {
    const raw = (await bridge.invokeDevice(devices[0].deviceId, "tools_list", {}, 15_000, "mcp")) as Record<string, unknown>;
    const rawTools = Array.isArray(raw?.tools) ? raw.tools : null;
    if (rawTools && rawTools.length > 0) {
      const normalized = rawTools
        .filter((t): t is Record<string, unknown> => Boolean(t && typeof t === "object" && typeof (t as Record<string, unknown>).name === "string"))
        .map((t) => injectDeviceIdSchema(t));
      return [LIST_DEVICES_TOOL as unknown as Record<string, unknown>, ...normalized];
    }
  } catch {
    // Legacy or offline agent: fall back gracefully to static core tools
  }
  return MCP_TOOLS as unknown as Array<Record<string, unknown>>;
}

export async function handleToolCall(
  bridge: DeviceBridge,
  name: string,
  args: Record<string, unknown>,
  runtime: HubRuntimeConfig
): Promise<{ content: Array<Record<string, unknown>> }> {
  if (name === "list_devices") {
    return {
      content: [{ type: "text", text: JSON.stringify(bridge.listDevices(), null, 2) }],
    };
  }

  const deviceId = typeof args.device_id === "string" ? args.device_id : undefined;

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
    return formatToolResult(res);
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

  if (name === "virtual_display" || name === "display") {
    const payload: Record<string, unknown> = { ...args };
    delete payload.device_id;
    if (typeof args.display_id === "number" && payload.displayId === undefined) {
      payload.displayId = args.display_id;
      delete payload.display_id;
    }
    if (typeof args.density_dpi === "number" && payload.densityDpi === undefined) {
      payload.densityDpi = args.density_dpi;
      delete payload.density_dpi;
    }
    if (typeof args.system_decorations === "boolean" && payload.systemDecorations === undefined) {
      payload.systemDecorations = args.system_decorations;
      delete payload.system_decorations;
    }
    const res = await bridge.invokeDevice(deviceId, "display", payload, 30_000, "mcp");
    return { content: [{ type: "text", text: JSON.stringify(res) }] };
  }

  if (name === "screenshot") {
    const { display, displayId } = resolveDisplayParam(args, runtime);
    const res = await bridge.invokeDevice(
      deviceId,
      "screenshot",
      {
        display,
        displayId,
        quality: args.quality ?? 75,
        maxWidth: args.max_width ?? args.maxWidth ?? 1080,
        format: args.format ?? "webp",
        region: args.region,
      },
      45_000,
      "mcp"
    );
    return formatToolResult(res);
  }

  if (name === "shell") {
    const timeoutSec =
      typeof args.timeout_sec === "number"
        ? args.timeout_sec
        : typeof args.timeoutMs === "number"
          ? Math.ceil(args.timeoutMs / 1000)
          : 30;
    const res = await bridge.invokeDevice(
      deviceId,
      "shell",
      {
        command: String(args.command ?? ""),
        timeoutMs: timeoutSec * 1000,
        confirmed: resolveConfirmed(args, runtime),
      },
      (timeoutSec + 5) * 1000,
      "mcp"
    );
    return { content: [{ type: "text", text: JSON.stringify(res, null, 2) }] };
  }

  // Dynamic passthrough for ALL remaining v0.7/v0.8 device tools (full parity with REST API v1)
  const payload: Record<string, unknown> = { ...args };
  delete payload.device_id;
  if (typeof args.display_id === "number" && payload.displayId === undefined) {
    payload.displayId = args.display_id;
    delete payload.display_id;
  }
  if ((name === "type" || name === "key" || name === "launch") && typeof payload.display !== "string" && payload.displayId === undefined) {
    payload.display = runtime.preferredDisplay;
  }

  const timeoutMs = LONG_RUNNING_TOOLS.has(name) ? 130_000 : 60_000;
  const res = await bridge.invokeDevice(deviceId, name, payload, timeoutMs, "mcp");
  return formatToolResult(res);
}

export async function handleMcpRpc(
  bridge: DeviceBridge,
  req: JsonRpcRequest,
  runtime: HubRuntimeConfig
): Promise<JsonRpcResponse | null> {
  const reqId = req.id ?? null;
  const method = req.method ?? "";
  const params = req.params ?? {};

  if (method === "notifications/initialized" || (req.id === undefined && method.startsWith("notifications/"))) {
    return null;
  }
  if (method === "initialize") {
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
      const result = await handleToolCall(bridge, toolName, toolArgs, runtime);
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
