import test from "node:test";
import assert from "node:assert/strict";
import { WebSocket } from "ws";
import { NodeHub } from "../dist/node/server.js";

function connectMockDevice(wsUrl, deviceId, model, token) {
  return new Promise((resolve, reject) => {
    const ws = new WebSocket(wsUrl);
    ws.on("open", () => {
      ws.send(JSON.stringify({
        type: "register",
        deviceId,
        token,
        model,
        androidVersion: "15",
        shizukuConnected: true,
        appVersion: "0.3.0",
      }));
    });
    ws.on("message", (raw) => {
      const msg = JSON.parse(raw.toString());
      if (msg.type === "registered") {
        resolve(ws);
        return;
      }
      if (msg.type === "rpc_req") {
        if (msg.method === "observe") {
          ws.send(JSON.stringify({
            type: "rpc_res",
            id: msg.id,
            ok: true,
            result: {
              snapshotId: "snap-v03",
              displayId: msg.params.display === "virtual" ? 15 : 0,
              foregroundPackage: "com.android.settings",
              screenHash: "hash123",
              nodes: [{ id: 0, text: "Wi-Fi", center: [240, 250], normCenter: [222, 104] }],
              screenshotBase64: Buffer.from("RIFFmock").toString("base64"),
              screenshotMime: "image/webp",
            },
          }));
        } else if (msg.method === "act") {
          ws.send(JSON.stringify({
            type: "rpc_res",
            id: msg.id,
            ok: true,
            result: {
              ok: true,
              model,
              display: msg.params.display,
              confirmed: msg.params.confirmed,
              action: msg.params.type,
            },
          }));
        }
      }
    });
    ws.on("error", reject);
  });
}

test("v0.3 NodeHub: Reverse WSS multi-device auto-registration + Streamable HTTP MCP + Pairing URI", async () => {
  const hub = new NodeHub({
    host: "127.0.0.1",
    port: 0,
    hubAuthToken: "hub-secret",
    deviceEnrollToken: "dev-secret",
    publicWsUrl: "wss://mcp.example.com/agent/ws",
  });
  const { port } = await hub.listen();
  const baseUrl = `http://127.0.0.1:${port}`;
  const wsUrl = `ws://127.0.0.1:${port}/agent/ws`;

  const phoneWs = await connectMockDevice(wsUrl, "phone", "Pixel 9", "dev-secret");
  const tabletWs = await connectMockDevice(wsUrl, "tablet", "Xiaomi Pad 7", "dev-secret");

  try {
    // 1. Health shows 2 auto-registered devices
    const health = await (await fetch(`${baseUrl}/health`)).json();
    assert.equal(health.status, "ok");
    assert.equal(health.connectedDevices, 2);

    // 2. Unauthorized MCP call -> 401
    const unauth = await fetch(`${baseUrl}/mcp`, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ jsonrpc: "2.0", id: 1, method: "ping" }),
    });
    assert.equal(unauth.status, 401);

    const headers = { "Content-Type": "application/json", Authorization: "Bearer hub-secret" };

    // 3. Pairing URI minting
    const pairRes = await (await fetch(`${baseUrl}/pair`, {
      method: "POST",
      headers,
      body: JSON.stringify({ name: "phone-2" }),
    })).json();
    assert.ok(pairRes.pairingUri.startsWith("adbgw://pair?"));
    assert.ok(pairRes.pairingUri.includes("name=phone-2"));

    // 4. MCP initialize
    const initResp = await fetch(`${baseUrl}/mcp`, {
      method: "POST",
      headers,
      body: JSON.stringify({ jsonrpc: "2.0", id: 1, method: "initialize", params: { protocolVersion: "2025-03-26" } }),
    });
    const sid = initResp.headers.get("mcp-session-id");
    assert.ok(sid);
    const initJson = await initResp.json();
    assert.equal(initJson.result.serverInfo.version, "0.3.0");

    // 5. MCP list_devices returns both phone & tablet
    const listJson = await (await fetch(`${baseUrl}/mcp`, {
      method: "POST",
      headers: { ...headers, "Mcp-Session-Id": sid },
      body: JSON.stringify({ jsonrpc: "2.0", id: 2, method: "tools/call", params: { name: "list_devices", arguments: {} } }),
    })).json();
    const devices = JSON.parse(listJson.result.content[0].text);
    assert.equal(devices.length, 2);

    // 6. MCP observe on tablet defaults to virtual display -> returns image + displayId 15
    const obsJson = await (await fetch(`${baseUrl}/mcp`, {
      method: "POST",
      headers: { ...headers, "Mcp-Session-Id": sid },
      body: JSON.stringify({
        jsonrpc: "2.0",
        id: 3,
        method: "tools/call",
        params: { name: "observe", arguments: { device_id: "tablet" } },
      }),
    })).json();
    assert.equal(obsJson.result.content.length, 2);
    assert.equal(obsJson.result.content[1].type, "image");
    assert.equal(JSON.parse(obsJson.result.content[0].text).displayId, 15);

    // 7. MCP act on phone with guardrail=off auto-confirms
    const actJson = await (await fetch(`${baseUrl}/mcp`, {
      method: "POST",
      headers: { ...headers, "Mcp-Session-Id": sid },
      body: JSON.stringify({
        jsonrpc: "2.0",
        id: 4,
        method: "tools/call",
        params: { name: "act", arguments: { device_id: "phone", type: "tap_id", snapshotId: "snap-v03", elementId: 0 } },
      }),
    })).json();
    const actInner = JSON.parse(actJson.result.content[0].text);
    assert.equal(actInner.model, "Pixel 9");
    assert.equal(actInner.confirmed, true);
    assert.equal(actInner.display, "virtual");

    // 8. Disconnect tablet -> health drops to 1
    tabletWs.close();
    await new Promise((r) => setTimeout(r, 100));
    const healthAfter = await (await fetch(`${baseUrl}/health`)).json();
    assert.equal(healthAfter.connectedDevices, 1);
  } finally {
    phoneWs.close();
    tabletWs.close();
    await hub.close();
  }
});
