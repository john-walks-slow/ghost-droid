/**
 * Shared runtime-agnostic protocol definitions for Android ADB Gateway v0.3.
 * Used identically by Node/VPS Hub and Cloudflare Workers Durable Object Hub.
 */

export interface DeviceMeta {
  deviceId: string;
  model: string;
  androidVersion: string;
  shizukuConnected: boolean;
  appVersion: string;
  connectedAt: string;
  lastSeenAt: string;
}

export interface RegisterMessage {
  type: "register";
  deviceId: string;
  token: string;
  model?: string;
  androidVersion?: string;
  shizukuConnected?: boolean;
  appVersion?: string;
}

export interface PingMessage {
  type: "ping";
  shizukuConnected?: boolean;
}

export type RpcSurface = "mcp" | "api";

export interface RpcRequestMessage {
  type: "rpc_req";
  id: string;
  method: string;
  params: Record<string, unknown>;
  /** Defaults to "mcp" on the Android agent if omitted. */
  surface?: RpcSurface;
}

export interface RpcResponseMessage {
  type: "rpc_res";
  id: string;
  ok: boolean;
  result?: unknown;
  error?: string;
  errorCode?: string;
}

export class DeviceRpcError extends Error {
  constructor(message: string, public readonly code?: string) {
    super(message);
    this.name = "DeviceRpcError";
  }
}

export type AgentInboundMessage = RegisterMessage | PingMessage | RpcResponseMessage;

export interface HubRuntimeConfig {
  guardrailMode: "off" | "standard" | "strict";
  preferredDisplay: "virtual" | "main";
}

export interface DeviceBridge {
  listDevices(): DeviceMeta[];
  invokeDevice(
    deviceId: string | undefined,
    method: string,
    params: Record<string, unknown>,
    timeoutMs?: number,
    surface?: RpcSurface
  ): Promise<unknown>;
}

export interface JsonRpcRequest {
  jsonrpc?: string;
  id?: string | number | null;
  method?: string;
  params?: Record<string, unknown>;
}

export interface JsonRpcResponse {
  jsonrpc: "2.0";
  id: string | number | null;
  result?: unknown;
  error?: { code: number; message: string };
}

export function buildPairingUri(hubWsUrl: string, token: string, deviceName: string): string {
  const params = new URLSearchParams({
    v: "1",
    hub: hubWsUrl,
    token,
    name: deviceName,
  });
  return `adbgw://pair?${params.toString()}`;
}
