/**
 * Runtime-agnostic MCP Streamable HTTP core (JSON-RPC 2.0) for Android ADB Gateway v0.3.
 * Zero Node-only imports — runs identically on Node/VPS and Cloudflare Workers.
 */
import type { DeviceBridge, HubRuntimeConfig, JsonRpcRequest, JsonRpcResponse } from "./protocol.js";

export const SERVER_INFO = { name: "ghostdroid-hub", version: "0.5.1" } as const;
export const MCP_INSTRUCTIONS =
  "GhostDroid controls a real Android device via Shizuku (UID 2000). Follow a 3-tier strategy: (1) On Android 16+, check app_functions_list first and prefer app_functions_call for direct semantic actions; (2) Otherwise use off-screen virtual display by default (display='virtual') with observe + act/type/key/launch so the user's main screen stays undisturbed, even while locked; (3) Switch to display='main' only when observe reports secureSurface=true or the user explicitly asks. v0.7.0 ACI tools (also exposed with full parity over REST API v1 at /api/v1/devices/:device/tools/:tool and /api/v1/tools/:tool): UI (observe, act, type, key, launch, display), Media & Sensors (camera, audio, sensors), Comms & PIM (notifications, sms [list|wait|send with OTP auto-extraction], calls, calendar, alarm, contacts_search, clipboard, location_get), Files & System (file_transfer, shell, app_functions_*). Zero-token binary file transfer (use the Hub's temporary /blob relay instead of base64 push_file/pull_file for APKs, photos, or large files; blobs auto-expire after 10 minutes, max 64 MB): (a) PC -> Remote Phone (e.g. push & install APK): 1) curl -T app.apk -H \"Authorization: Bearer <HUB_AUTH_TOKEN>\" \"<HUB_ORIGIN>/blob?filename=app.apk\" -> get url; 2) file_transfer(action=\"download\", url=<url>, path=\"/sdcard/Download/app.apk\"); 3) shell(\"pm install -r /sdcard/Download/app.apk\"). (b) Remote Phone -> PC (e.g. pull photos/logs): 1) file_transfer(action=\"upload\", path=\"/sdcard/DCIM/...\", url=\"<HUB_ORIGIN>/blob?filename=...\", headers={\"Authorization\": \"Bearer <HUB_AUTH_TOKEN>\"}) -> get url; 2) curl -o local.jpg <url>. Error recovery: if a tool returns CAPABILITY_DISABLED, do not bypass via shell—tell the user which capability toggle to enable in GhostDroid Settings; if API_DISABLED is returned on /api/v1/*, tell the user to enable the REST API toggle; if HUMAN_TAKEOVER_ACTIVE is returned, pause mutating actions until the user hands control back.";
export const SUPPORTED_PROTOCOL_VERSIONS = ["2025-06-18", "2025-03-26", "2024-11-05"] as const;
export const DEFAULT_PROTOCOL_VERSION = "2025-03-26";

export const MCP_TOOLS = [
  {
    name: "list_devices",
    description: "List all Android devices currently connected to the Hub over Reverse WSS (auto-registered on connect).",
    inputSchema: { type: "object", properties: {}, additionalProperties: false },
  },
  {
    name: "observe",
    description:
      "Single-call 2026 Mobile ACI observation: returns snapshotId, foreground app, screenHash, compact UI nodes (id, center, 0..1000 normCenter), and Set-of-Mark screenshot. Pass display='virtual' (default, auto-creates/reuses off-screen virtual display) or 'main' (displayId=0).",
    inputSchema: {
      type: "object",
      properties: {
        device_id: { type: "string", description: "Target device alias (e.g. phone, tablet). Omit if only 1 device or to use default." },
        display: { type: "string", enum: ["virtual", "main"], default: "virtual", description: "Preferred display target: virtual (off-screen, lazy-created) or main (display 0)." },
        display_id: { type: "integer", description: "Optional explicit displayId override." },
        include_screenshot: { type: "boolean", default: true },
        annotate_som: { type: "boolean", default: true },
        quality: { type: "integer", default: 70 },
        max_width: { type: "integer", default: 720 },
        if_none_match: { type: "string", description: "Previous screenHash to skip image transfer if screen unchanged." },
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
        type: {
          type: "string",
          enum: [
            "tap_id",
            "type_into",
            "tap",
            "long_press",
            "swipe",
            "text",
            "keyevent",
            "open_app",
            "open_uri",
            "wait_for_element",
            "scroll_to_text",
          ],
        },
        snapshotId: { type: "string" },
        elementId: { type: "integer" },
        coordSpace: { type: "string", enum: ["device_px", "normalized_1000"], default: "device_px" },
        x: { type: "integer" },
        y: { type: "integer" },
        x1: { type: "integer" },
        y1: { type: "integer" },
        x2: { type: "integer" },
        y2: { type: "integer" },
        durationMs: { type: "integer", default: 300 },
        text: { type: "string" },
        clearFirst: { type: "boolean", default: false },
        submit: { type: "boolean", default: false },
        keycode: { type: "string" },
        packageName: { type: "string" },
        activity: { type: "string" },
        uri: { type: "string" },
        query: { type: "string" },
        direction: { type: "string", enum: ["down", "up", "left", "right"], default: "down" },
        maxSwipes: { type: "integer", default: 5 },
        timeoutMs: { type: "integer", default: 8000 },
        confirmed: { type: "boolean" },
      },
      required: ["type"],
    },
  },
  {
    name: "virtual_display",
    description: "Explicitly create, list, or destroy off-screen virtual displays on a connected Android device.",
    inputSchema: {
      type: "object",
      properties: {
        device_id: { type: "string" },
        action: { type: "string", enum: ["create", "list", "destroy"] },
        display_id: { type: "integer", description: "Required when action=destroy" },
        name: { type: "string", default: "ai-agent-vd" },
        width: { type: "integer", default: 1080 },
        height: { type: "integer", default: 2400 },
        density_dpi: { type: "integer", default: 420 },
        system_decorations: { type: "boolean", default: false },
      },
      required: ["action"],
    },
  },
  {
    name: "screenshot",
    description: "Capture a screenshot (supports display='virtual'|'main', explicit display_id, and native-res region zoom 'x0,y0,x1,y1').",
    inputSchema: {
      type: "object",
      properties: {
        device_id: { type: "string" },
        display: { type: "string", enum: ["virtual", "main"], default: "virtual" },
        display_id: { type: "integer" },
        quality: { type: "integer", default: 75 },
        max_width: { type: "integer", default: 1080 },
        format: { type: "string", enum: ["webp", "jpeg", "png"], default: "webp" },
        region: { type: "string", description: "Optional crop 'x0,y0,x1,y1'" },
      },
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
        confirmed: { type: "boolean" },
      },
      required: ["command"],
    },
  },
  {
    name: "push_file",
    description: "Push base64-encoded file bytes to a connected Android device, optionally installing an APK.",
    inputSchema: {
      type: "object",
      properties: {
        device_id: { type: "string" },
        remote_path: { type: "string" },
        data_base64: { type: "string", description: "Base64-encoded file contents" },
        install: { type: "boolean", default: false },
      },
      required: ["remote_path", "data_base64"],
    },
  },
  {
    name: "pull_file",
    description: "Pull a file from a connected Android device as base64.",
    inputSchema: {
      type: "object",
      properties: {
        device_id: { type: "string" },
        remote_path: { type: "string" },
      },
      required: ["remote_path"],
    },
  },
  {
    name: "keepalive_tune",
    description: "Apply Android 14-16 Phantom Process Killer bypass via Shizuku on the target device.",
    inputSchema: {
      type: "object",
      properties: {
        device_id: { type: "string" },
      },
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
  const explicitId = typeof args.display_id === "number" ? args.display_id : undefined;
  const display = typeof args.display === "string" ? args.display : runtime.preferredDisplay;
  return { display, displayId: explicitId };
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
    const res = (await bridge.invokeDevice(deviceId, "observe", {
      display,
      displayId,
      includeScreenshot: args.include_screenshot ?? true,
      annotateSom: args.annotate_som ?? true,
      quality: args.quality ?? 70,
      maxWidth: args.max_width ?? 720,
      ifNoneMatch: args.if_none_match,
    })) as Record<string, unknown>;

    const b64 = typeof res.screenshotBase64 === "string" ? res.screenshotBase64 : undefined;
    const mime = typeof res.screenshotMime === "string" ? res.screenshotMime : "image/webp";
    const meta = { ...res };
    delete meta.screenshotBase64;
    delete meta.screenshotMime;

    const content: Array<Record<string, unknown>> = [{ type: "text", text: JSON.stringify(meta) }];
    if (b64) {
      content.push({ type: "image", data: b64, mimeType: mime });
    }
    return { content };
  }

  if (name === "act") {
    const { display, displayId } = resolveDisplayParam(args, runtime);
    const payload: Record<string, unknown> = { ...args, display, confirmed: resolveConfirmed(args, runtime) };
    delete payload.device_id;
    delete payload.display_id;
    if (displayId !== undefined) payload.displayId = displayId;
    const res = await bridge.invokeDevice(deviceId, "act", payload, 45_000);
    return { content: [{ type: "text", text: JSON.stringify(res) }] };
  }

  if (name === "virtual_display") {
    const res = await bridge.invokeDevice(deviceId, "virtual_display", {
      action: args.action,
      displayId: args.display_id,
      name: args.name ?? "ai-agent-vd",
      width: args.width ?? 1080,
      height: args.height ?? 2400,
      densityDpi: args.density_dpi ?? 420,
      systemDecorations: args.system_decorations ?? false,
    });
    return { content: [{ type: "text", text: JSON.stringify(res) }] };
  }

  if (name === "screenshot") {
    const { display, displayId } = resolveDisplayParam(args, runtime);
    const res = (await bridge.invokeDevice(deviceId, "screenshot", {
      display,
      displayId,
      quality: args.quality ?? 75,
      maxWidth: args.max_width ?? 1080,
      format: args.format ?? "webp",
      region: args.region,
    })) as Record<string, unknown>;

    const content: Array<Record<string, unknown>> = [];
    if (res.secureSurface) {
      content.push({
        type: "text",
        text: JSON.stringify({ secureSurface: true, displayId: res.displayId, warning: "FLAG_SECURE protected surface" }),
      });
    }
    if (typeof res.dataBase64 === "string") {
      content.push({
        type: "image",
        data: res.dataBase64,
        mimeType: typeof res.mimeType === "string" ? res.mimeType : "image/webp",
      });
    }
    return { content };
  }

  if (name === "shell") {
    const timeoutSec = typeof args.timeout_sec === "number" ? args.timeout_sec : 30;
    const res = await bridge.invokeDevice(
      deviceId,
      "shell",
      {
        command: String(args.command ?? ""),
        timeoutMs: timeoutSec * 1000,
        confirmed: resolveConfirmed(args, runtime),
      },
      (timeoutSec + 5) * 1000
    );
    return { content: [{ type: "text", text: JSON.stringify(res, null, 2) }] };
  }

  if (name === "push_file") {
    const res = await bridge.invokeDevice(
      deviceId,
      "push_file",
      {
        remotePath: String(args.remote_path ?? ""),
        dataBase64: String(args.data_base64 ?? ""),
        install: Boolean(args.install ?? false),
      },
      90_000
    );
    return { content: [{ type: "text", text: JSON.stringify(res) }] };
  }

  if (name === "pull_file") {
    const res = await bridge.invokeDevice(deviceId, "pull_file", {
      remotePath: String(args.remote_path ?? ""),
    });
    return { content: [{ type: "text", text: JSON.stringify(res) }] };
  }

  if (name === "keepalive_tune") {
    const res = await bridge.invokeDevice(deviceId, "keepalive_tune", {});
    return { content: [{ type: "text", text: JSON.stringify(res) }] };
  }

  throw new Error(`Unknown tool: ${name}`);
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
    return { jsonrpc: "2.0", id: reqId, result: { tools: MCP_TOOLS } };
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
