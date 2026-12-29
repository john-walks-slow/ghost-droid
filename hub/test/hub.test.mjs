import test from "node:test";
import assert from "node:assert/strict";
import { randomFillSync } from "node:crypto";
import { WebSocket } from "ws";
import { NodeHub } from "../dist/node/server.js";
import {
  PAIRING_ALPHABET,
  formatPairingCode,
  generatePairingCode,
  isValidPairingCode,
  normalizePairingCode,
} from "../dist/core/pairing.js";
import {
  BLOB_CHUNK_BYTES,
  BLOB_MAX_BYTES,
  BLOB_TTL_MS,
  BLOB_TTL_SECONDS,
  generateBlobId,
  isValidBlobId,
  sanitizeFilename,
} from "../dist/core/blob.js";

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
    assert.equal(health.version, "0.9.1");
    assert.equal(health.pairing_code_enabled, true);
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
    assert.equal(initJson.result.serverInfo.name, "ghostdroid-hub");
    assert.equal(initJson.result.serverInfo.version, "0.9.0");
    assert.ok(initJson.result.instructions.includes("GhostDroid v0.9.0"));
    assert.ok(initJson.result.instructions.includes("file_transfer"));
    assert.ok(initJson.result.instructions.includes("/blob"));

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

test("v0.4 Pairing helpers: Crockford Base32 generation, formatting, and normalization", () => {
  assert.equal(PAIRING_ALPHABET.length, 32);
  for (const excluded of ["I", "L", "O", "U"]) {
    assert.equal(PAIRING_ALPHABET.includes(excluded), false, `Alphabet must exclude ${excluded}`);
  }

  for (let i = 0; i < 100; i++) {
    const code = generatePairingCode((b) => randomFillSync(b));
    assert.equal(code.length, 6);
    assert.equal(isValidPairingCode(code), true);
    const formatted = formatPairingCode(code);
    assert.match(formatted, /^[0-9A-HJKMNP-TV-Z]{3}-[0-9A-HJKMNP-TV-Z]{3}$/);
  }

  assert.equal(normalizePairingCode("gh7-k2p"), "GH7K2P");
  assert.equal(normalizePairingCode("  GH7 K2P  "), "GH7K2P");
  assert.equal(normalizePairingCode("oOiIlL"), "001111");
  assert.equal(normalizePairingCode("a0b-i1l"), "A0B111");
  assert.equal(isValidPairingCode(normalizePairingCode("o0i-1l2")), true);
  assert.equal(isValidPairingCode(normalizePairingCode("GH7-K2")), false);
  assert.equal(isValidPairingCode(normalizePairingCode("GH7-K2U")), false);
});

test("v0.4 NodeHub: /pair/code & /pair/redeem auth, normalization, replay, expiry, invalid, rate limit", async () => {
  let fakeNow = 1_700_000_000_000;
  const hub = new NodeHub({
    host: "127.0.0.1",
    port: 0,
    hubAuthToken: "hub-secret",
    deviceEnrollToken: "dev-enroll-secret",
    publicWsUrl: "wss://hub.example.com/agent/ws",
    now: () => fakeNow,
  });
  const { port } = await hub.listen();
  const baseUrl = `http://127.0.0.1:${port}`;
  const authHeaders = { "Content-Type": "application/json", Authorization: "Bearer hub-secret" };
  const jsonHeaders = { "Content-Type": "application/json" };

  try {
    // 1. Auth enforcement on POST /pair/code
    const noAuth = await fetch(`${baseUrl}/pair/code`, { method: "POST", headers: jsonHeaders });
    assert.equal(noAuth.status, 401);

    const badAuth = await fetch(`${baseUrl}/pair/code`, {
      method: "POST",
      headers: { "Content-Type": "application/json", Authorization: "Bearer wrong" },
    });
    assert.equal(badAuth.status, 401);

    // 2. Mint a short pairing code
    const mintRes = await fetch(`${baseUrl}/pair/code`, {
      method: "POST",
      headers: authHeaders,
      body: JSON.stringify({ device_name: "pixel-9-pro" }),
    });
    assert.equal(mintRes.status, 200);
    const mintJson = await mintRes.json();
    assert.equal(mintJson.ok, true);
    assert.equal(mintJson.code.length, 6);
    assert.equal(mintJson.formatted_code, `${mintJson.code.slice(0, 3)}-${mintJson.code.slice(3)}`);
    assert.equal(mintJson.expires_in, 300);
    assert.equal(mintJson.ws_url, "wss://hub.example.com/agent/ws");
    assert.ok(mintJson.redeem_url.endsWith("/pair/redeem"));

    // 3. Valid redeem WITHOUT Authorization header, using lowercase + space + visually ambiguous chars
    const mutatedCode = `${mintJson.code.slice(0, 3).toLowerCase()} ${mintJson.code.slice(3).toLowerCase()}`
      .replace(/0/g, "o")
      .replace(/1/g, "l");
    const redeemRes = await fetch(`${baseUrl}/pair/redeem`, {
      method: "POST",
      headers: jsonHeaders,
      body: JSON.stringify({ code: mutatedCode }),
    });
    assert.equal(redeemRes.status, 200);
    const redeemJson = await redeemRes.json();
    assert.equal(redeemJson.ok, true);
    assert.equal(redeemJson.device_token, "dev-enroll-secret");
    assert.equal(redeemJson.device_name, "pixel-9-pro");
    assert.equal(redeemJson.ws_url, "wss://hub.example.com/agent/ws");
    assert.ok(redeemJson.hub_url);

    // 4. Single-use replay rejection
    const replayRes = await fetch(`${baseUrl}/pair/redeem`, {
      method: "POST",
      headers: jsonHeaders,
      body: JSON.stringify({ code: mintJson.formatted_code }),
    });
    assert.equal(replayRes.status, 400);
    const replayJson = await replayRes.json();
    assert.equal(replayJson.ok, false);

    // 5. Expired code rejection (advance clock past 5 minutes)
    const expMint = await (await fetch(`${baseUrl}/pair/code`, {
      method: "POST",
      headers: authHeaders,
      body: JSON.stringify({ device_name: "tablet" }),
    })).json();
    fakeNow += 300_001;
    const expRes = await fetch(`${baseUrl}/pair/redeem`, {
      method: "POST",
      headers: jsonHeaders,
      body: JSON.stringify({ code: expMint.code }),
    });
    assert.equal(expRes.status, 400);
    const expJson = await expRes.json();
    assert.equal(expJson.ok, false);

    // 6. Invalid format & unknown code rejection
    const badFmtRes = await fetch(`${baseUrl}/pair/redeem`, {
      method: "POST",
      headers: jsonHeaders,
      body: JSON.stringify({ code: "BAD!" }),
    });
    assert.equal(badFmtRes.status, 400);
    assert.equal((await badFmtRes.json()).ok, false);

    const unknownRes = await fetch(`${baseUrl}/pair/redeem`, {
      method: "POST",
      headers: jsonHeaders,
      body: JSON.stringify({ code: "000-000" }),
    });
    assert.equal(unknownRes.status, 404);
    assert.equal((await unknownRes.json()).ok, false);

    // 7. Rate limit enforcement (20 failed attempts per IP/window)
    for (let i = 0; i < 18; i++) {
      const r = await fetch(`${baseUrl}/pair/redeem`, {
        method: "POST",
        headers: { ...jsonHeaders, "X-Forwarded-For": "203.0.113.10" },
        body: JSON.stringify({ code: "000-000" }),
      });
      assert.equal(r.status, 404);
    }
    for (let i = 0; i < 2; i++) {
      const r = await fetch(`${baseUrl}/pair/redeem`, {
        method: "POST",
        headers: { ...jsonHeaders, "X-Forwarded-For": "203.0.113.10" },
        body: JSON.stringify({ code: "000-000" }),
      });
      assert.equal(r.status, 404);
    }
    const rlRes = await fetch(`${baseUrl}/pair/redeem`, {
      method: "POST",
      headers: { ...jsonHeaders, "X-Forwarded-For": "203.0.113.10" },
      body: JSON.stringify({ code: "000-000" }),
    });
    assert.equal(rlRes.status, 429);
    assert.equal((await rlRes.json()).ok, false);
  } finally {
    await hub.close();
  }
});

test("v0.6.1 Blob helpers: constants, 192-bit base64url ID generation, validation, and filename sanitization", () => {
  assert.equal(BLOB_TTL_MS, 10 * 60 * 1000);
  assert.equal(BLOB_TTL_SECONDS, 600);
  assert.equal(BLOB_MAX_BYTES, 64 * 1024 * 1024);
  assert.equal(BLOB_CHUNK_BYTES, 512 * 1024);

  const seen = new Set();
  for (let i = 0; i < 100; i++) {
    const id = generateBlobId((b) => randomFillSync(b));
    assert.equal(id.length, 32);
    assert.equal(isValidBlobId(id), true);
    assert.equal(seen.has(id), false);
    seen.add(id);
  }

  assert.equal(isValidBlobId(""), false);
  assert.equal(isValidBlobId("short"), false);
  assert.equal(isValidBlobId("a".repeat(31) + "="), false);
  assert.equal(isValidBlobId("../etc/passwd"), false);

  assert.equal(sanitizeFilename(null), "blob.bin");
  assert.equal(sanitizeFilename(undefined), "blob.bin");
  assert.equal(sanitizeFilename(""), "blob.bin");
  assert.equal(sanitizeFilename("   "), "blob.bin");
  assert.equal(sanitizeFilename("app-release.apk"), "app-release.apk");
  assert.equal(sanitizeFilename("../../evil/path/photo.jpg"), "photo.jpg");
  assert.equal(sanitizeFilename("C:\\Users\\test\\doc.pdf"), "doc.pdf");
  assert.equal(sanitizeFilename('bad"name;\r\nX-Inject: 1.apk'), "bad_name___X-Inject_ 1.apk");
  assert.equal(sanitizeFilename(".hidden"), "hidden");
  assert.equal(sanitizeFilename("a".repeat(200) + ".bin").length, 128);
});

test("v0.6.1 NodeHub: /blob relay PUT/POST/GET/DELETE, auth modes, capability URL, and TTL expiry", async () => {
  let fakeNow = 1_700_000_000_000;
  const hub = new NodeHub({
    host: "127.0.0.1",
    port: 0,
    hubAuthToken: "hub-secret",
    deviceEnrollToken: "dev-enroll-secret",
    now: () => fakeNow,
  });
  const { port } = await hub.listen();
  const baseUrl = `http://127.0.0.1:${port}`;

  try {
    const payload = Buffer.alloc(1024 * 128 + 137);
    randomFillSync(payload);

    // 1. Unauthorized upload -> 401
    const unauthPut = await fetch(`${baseUrl}/blob?filename=test.apk`, {
      method: "PUT",
      body: payload,
    });
    assert.equal(unauthPut.status, 401);

    // 2. PUT upload with HUB_AUTH_TOKEN Bearer header
    const putRes = await fetch(`${baseUrl}/blob?filename=../dir/app.apk`, {
      method: "PUT",
      headers: {
        Authorization: "Bearer hub-secret",
        "Content-Type": "application/vnd.android.package-archive",
      },
      body: payload,
    });
    assert.equal(putRes.status, 200);
    const putJson = await putRes.json();
    assert.equal(putJson.ok, true);
    assert.equal(isValidBlobId(putJson.id), true);
    assert.equal(putJson.filename, "app.apk");
    assert.equal(putJson.bytes, payload.length);
    assert.equal(putJson.expires_in_sec, 600);
    assert.equal(putJson.url, `${baseUrl}/blob/${putJson.id}`);

    // 3. GET capability URL WITHOUT Authorization header returns exact bytes + headers
    const getRes = await fetch(putJson.url);
    assert.equal(getRes.status, 200);
    assert.equal(getRes.headers.get("content-type"), "application/vnd.android.package-archive");
    assert.equal(getRes.headers.get("content-length"), String(payload.length));
    assert.equal(getRes.headers.get("content-disposition"), 'attachment; filename="app.apk"');
    const downloaded = Buffer.from(await getRes.arrayBuffer());
    assert.deepEqual(downloaded, payload);

    // 4. POST upload using ?token= and DEVICE_ENROLL_TOKEN (simulating remote phone upload)
    const smallPayload = Buffer.from("hello-from-5g-phone");
    const postRes = await fetch(`${baseUrl}/blob?filename=log.txt&token=dev-enroll-secret`, {
      method: "POST",
      headers: { "Content-Type": "text/plain" },
      body: smallPayload,
    });
    assert.equal(postRes.status, 200);
    const postJson = await postRes.json();
    assert.equal(postJson.ok, true);
    assert.equal(postJson.bytes, smallPayload.length);
    assert.equal(postJson.filename, "log.txt");

    // 5. DELETE requires auth, then removes blob -> subsequent GET is 404
    const unauthDel = await fetch(putJson.url, { method: "DELETE" });
    assert.equal(unauthDel.status, 401);

    const delRes = await fetch(putJson.url, {
      method: "DELETE",
      headers: { Authorization: "Bearer hub-secret" },
    });
    assert.equal(delRes.status, 200);
    assert.equal((await delRes.json()).ok, true);

    const getAfterDel = await fetch(putJson.url);
    assert.equal(getAfterDel.status, 404);

    // 6. TTL expiry: advance clock by 10 minutes -> GET returns 404
    fakeNow += BLOB_TTL_MS;
    const getExpired = await fetch(postJson.url);
    assert.equal(getExpired.status, 404);

    // 7. Invalid / unknown blob ID -> 404
    const badId = await fetch(`${baseUrl}/blob/not-a-valid-id`);
    assert.equal(badId.status, 404);
  } finally {
    await hub.close();
  }
});

test("v0.7.0 NodeHub: REST API v1 endpoints, surface='api' forwarding, aliases, CORS, and error mapping", async () => {
  const seenFrames = [];

  function connectApiMockDevice(wsUrl, deviceId, model, token) {
    return new Promise((resolve, reject) => {
      const ws = new WebSocket(wsUrl);
      ws.on("open", () => {
        ws.send(JSON.stringify({
          type: "register",
          deviceId,
          token,
          model,
          androidVersion: "16",
          shizukuConnected: true,
          appVersion: "0.7.0",
        }));
      });
      ws.on("message", (raw) => {
        const msg = JSON.parse(raw.toString());
        if (msg.type === "registered") {
          resolve(ws);
          return;
        }
        if (msg.type === "rpc_req") {
          seenFrames.push({ deviceId, frame: msg });
          if (msg.method === "tools_list") {
            ws.send(JSON.stringify({
              type: "rpc_res",
              id: msg.id,
              ok: true,
              result: { tools: [{ name: "observe" }, { name: "sms" }, { name: "shell" }] },
            }));
          } else if (msg.method === "sms") {
            ws.send(JSON.stringify({
              type: "rpc_res",
              id: msg.id,
              ok: true,
              result: { ok: true, model, messages: [{ otp: "123456" }], receivedParams: msg.params },
            }));
          } else if (msg.method === "err_api_disabled") {
            ws.send(JSON.stringify({
              type: "rpc_res",
              id: msg.id,
              ok: false,
              errorCode: "API_DISABLED",
              error: "REST API server is disabled in GhostDroid Settings.",
            }));
          } else if (msg.method === "err_cap_disabled") {
            ws.send(JSON.stringify({
              type: "rpc_res",
              id: msg.id,
              ok: false,
              errorCode: "CAPABILITY_DISABLED",
              error: "Capability 'camera' is disabled.",
            }));
          } else if (msg.method === "err_unknown") {
            ws.send(JSON.stringify({
              type: "rpc_res",
              id: msg.id,
              ok: false,
              errorCode: "-32601",
              error: "Method not found",
            }));
          } else if (msg.method === "err_invalid") {
            ws.send(JSON.stringify({
              type: "rpc_res",
              id: msg.id,
              ok: false,
              errorCode: "-32602",
              error: "Missing required param 'action'",
            }));
          } else if (msg.method === "err_generic") {
            ws.send(JSON.stringify({
              type: "rpc_res",
              id: msg.id,
              ok: false,
              errorCode: "INTERNAL_FAIL",
              error: "Something went wrong",
            }));
          }
        }
      });
      ws.on("error", reject);
    });
  }

  const hub = new NodeHub({
    host: "127.0.0.1",
    port: 0,
    hubAuthToken: "hub-secret",
    deviceEnrollToken: "dev-secret",
  });
  const { port } = await hub.listen();
  const baseUrl = `http://127.0.0.1:${port}`;
  const wsUrl = `ws://127.0.0.1:${port}/agent/ws`;
  const authHeaders = {
    Authorization: "Bearer hub-secret",
    "Content-Type": "application/json",
  };

  let phoneWs;
  let tabletWs;

  try {
    // 1. Public health endpoint (no auth required)
    const healthRes = await fetch(`${baseUrl}/api/v1/health`);
    assert.equal(healthRes.status, 200);
    const healthJson = await healthRes.json();
    assert.deepEqual(healthJson, {
      ok: true,
      service: "ghostdroid-hub",
      version: "0.9.0",
      endpoints: { mcp: "/mcp", deviceMcp: "/d/:device/mcp", rest: "/api/v1", blob: "/blob" },
    });

    // 2. OPTIONS preflight includes X-GhostDroid-Device
    const optRes = await fetch(`${baseUrl}/api/v1/tools`, { method: "OPTIONS" });
    assert.equal(optRes.status, 204);
    assert.ok(optRes.headers.get("access-control-allow-headers")?.includes("X-GhostDroid-Device"));

    // 3. Auth required on /api/v1/devices
    const unauthRes = await fetch(`${baseUrl}/api/v1/devices`);
    assert.equal(unauthRes.status, 401);
    const unauthJson = await unauthRes.json();
    assert.equal(unauthJson.ok, false);
    assert.equal(unauthJson.error.code, "UNAUTHORIZED");

    // 4. Zero devices connected -> convenience routes return 503 DEVICE_OFFLINE
    const zeroToolsRes = await fetch(`${baseUrl}/api/v1/tools`, { headers: authHeaders });
    assert.equal(zeroToolsRes.status, 503);
    assert.equal((await zeroToolsRes.json()).error.code, "DEVICE_OFFLINE");

    const zeroCallRes = await fetch(`${baseUrl}/api/v1/tools/sms`, {
      method: "POST",
      headers: authHeaders,
      body: JSON.stringify({ action: "list" }),
    });
    assert.equal(zeroCallRes.status, 503);
    assert.equal((await zeroCallRes.json()).error.code, "DEVICE_OFFLINE");

    // 5. Connect 1 device -> GET /api/v1/devices + single-device auto-select works
    phoneWs = await connectApiMockDevice(wsUrl, "phone", "Pixel 10", "dev-secret");

    const devsRes = await fetch(`${baseUrl}/api/v1/devices`, { headers: authHeaders });
    assert.equal(devsRes.status, 200);
    const devsJson = await devsRes.json();
    assert.equal(devsJson.ok, true);
    assert.equal(devsJson.devices.length, 1);
    assert.equal(devsJson.devices[0].deviceId, "phone");
    assert.equal(devsJson.devices[0].model, "Pixel 10");

    // GET /api/v1/devices/phone/tools forwards surface: "api"
    const toolsRes = await fetch(`${baseUrl}/api/v1/devices/phone/tools`, { headers: authHeaders });
    assert.equal(toolsRes.status, 200);
    const toolsJson = await toolsRes.json();
    assert.equal(toolsJson.ok, true);
    assert.equal(toolsJson.device, "phone");
    assert.equal(toolsJson.tools.length, 3);
    assert.equal(seenFrames.at(-1).frame.method, "tools_list");
    assert.equal(seenFrames.at(-1).frame.surface, "api");

    // Convenience single-device GET /api/v1/tools
    const singleToolsRes = await fetch(`${baseUrl}/api/v1/tools`, { headers: authHeaders });
    assert.equal(singleToolsRes.status, 200);
    assert.equal((await singleToolsRes.json()).device, "phone");

    // Convenience single-device POST /api/v1/tools/sms
    const singleCallRes = await fetch(`${baseUrl}/api/v1/tools/sms`, {
      method: "POST",
      headers: authHeaders,
      body: JSON.stringify({ action: "list", limit: 5 }),
    });
    assert.equal(singleCallRes.status, 200);
    const singleCallJson = await singleCallRes.json();
    assert.equal(singleCallJson.ok, true);
    assert.equal(singleCallJson.device, "phone");
    assert.equal(singleCallJson.tool, "sms");
    assert.equal(singleCallJson.result.messages[0].otp, "123456");
    assert.equal(seenFrames.at(-1).frame.surface, "api");

    // Empty body treated as {}
    const emptyBodyRes = await fetch(`${baseUrl}/api/v1/devices/phone/tools/sms`, {
      method: "POST",
      headers: authHeaders,
    });
    assert.equal(emptyBodyRes.status, 200);
    const emptyBodyJson = await emptyBodyRes.json();
    assert.deepEqual(emptyBodyJson.result.receivedParams, {});
    assert.equal(seenFrames.at(-1).frame.surface, "api");

    // Invalid JSON -> 400 INVALID_JSON
    const badJsonRes = await fetch(`${baseUrl}/api/v1/devices/phone/tools/sms`, {
      method: "POST",
      headers: authHeaders,
      body: "{bad",
    });
    assert.equal(badJsonRes.status, 400);
    assert.equal((await badJsonRes.json()).error.code, "INVALID_JSON");

    // Error status mappings
    const apiDisRes = await fetch(`${baseUrl}/api/v1/devices/phone/tools/err_api_disabled`, {
      method: "POST",
      headers: authHeaders,
    });
    assert.equal(apiDisRes.status, 503);
    assert.equal((await apiDisRes.json()).error.code, "API_DISABLED");

    const capDisRes = await fetch(`${baseUrl}/api/v1/devices/phone/tools/err_cap_disabled`, {
      method: "POST",
      headers: authHeaders,
    });
    assert.equal(capDisRes.status, 403);
    assert.equal((await capDisRes.json()).error.code, "CAPABILITY_DISABLED");

    const unkRes = await fetch(`${baseUrl}/api/v1/devices/phone/tools/err_unknown`, {
      method: "POST",
      headers: authHeaders,
    });
    assert.equal(unkRes.status, 404);
    assert.equal((await unkRes.json()).error.code, "UNKNOWN_TOOL");

    const invRes = await fetch(`${baseUrl}/api/v1/devices/phone/tools/err_invalid`, {
      method: "POST",
      headers: authHeaders,
    });
    assert.equal(invRes.status, 400);
    assert.equal((await invRes.json()).error.code, "INVALID_PARAMS");

    const genRes = await fetch(`${baseUrl}/api/v1/devices/phone/tools/err_generic`, {
      method: "POST",
      headers: authHeaders,
    });
    assert.equal(genRes.status, 422);
    assert.equal((await genRes.json()).error.code, "INTERNAL_FAIL");

    // Offline explicit device -> 503 DEVICE_OFFLINE
    const offlineRes = await fetch(`${baseUrl}/api/v1/devices/missing/tools/sms`, {
      method: "POST",
      headers: authHeaders,
    });
    assert.equal(offlineRes.status, 503);
    assert.equal((await offlineRes.json()).error.code, "DEVICE_OFFLINE");

    // 6. Connect second device -> ambiguous convenience route returns 400, header/query disambiguate
    tabletWs = await connectApiMockDevice(wsUrl, "tablet", "Pad 7", "dev-secret");

    const ambigRes = await fetch(`${baseUrl}/api/v1/tools/sms`, {
      method: "POST",
      headers: authHeaders,
    });
    assert.equal(ambigRes.status, 400);
    const ambigJson = await ambigRes.json();
    assert.equal(ambigJson.error.code, "AMBIGUOUS_DEVICE");
    assert.ok(ambigJson.error.message.includes("phone"));
    assert.ok(ambigJson.error.message.includes("tablet"));

    const hdrRes = await fetch(`${baseUrl}/api/v1/tools/sms`, {
      method: "POST",
      headers: { ...authHeaders, "X-GhostDroid-Device": "tablet" },
      body: JSON.stringify({ action: "list" }),
    });
    assert.equal(hdrRes.status, 200);
    assert.equal((await hdrRes.json()).device, "tablet");

    const qryRes = await fetch(`${baseUrl}/api/v1/tools/sms?device=phone`, {
      method: "POST",
      headers: authHeaders,
      body: JSON.stringify({ action: "list" }),
    });
    assert.equal(qryRes.status, 200);
    assert.equal((await qryRes.json()).device, "phone");
  } finally {
    phoneWs?.close();
    tabletWs?.close();
    await hub.close();
  }
});

test("v0.9.0 Unified HTTP-over-WSS proxy & multi-device routing (/d/:device/mcp + root /mcp + REST)", async () => {
  const hubToken = "test-hub-v090";
  const hub = new NodeHub({
    host: "127.0.0.1",
    port: 0,
    hubAuthToken: hubToken,
    deviceEnrollToken: hubToken,
    runtime: { guardrailMode: "off", preferredDisplay: "virtual" },
  });
  const { port } = await hub.listen();

  const makeMockProxyAgent = (deviceId) =>
    new Promise((resolve, reject) => {
      const ws = new WebSocket(`ws://127.0.0.1:${port}/agent/ws`);
      ws.on("open", () => {
        ws.send(JSON.stringify({
          type: "register",
          deviceId,
          token: hubToken,
          model: `Mock ${deviceId}`,
          androidVersion: "17",
          shizukuConnected: true,
          appVersion: "0.9.0",
          httpProxy: true,
        }));
      });
      ws.on("message", (raw) => {
        const msg = JSON.parse(raw.toString("utf-8"));
        if (msg.type === "registered") {
          resolve(ws);
          return;
        }
        if (msg.type === "http_req") {
          if (msg.path === "/mcp" && msg.method === "POST") {
            const rpc = JSON.parse(msg.body);
            if (rpc.method === "initialize") {
              ws.send(JSON.stringify({
                type: "http_res",
                id: msg.id,
                status: 200,
                headers: { "Mcp-Session-Id": `sid-${deviceId}` },
                body: JSON.stringify({
                  jsonrpc: "2.0",
                  id: rpc.id,
                  result: {
                    protocolVersion: "2025-03-26",
                    capabilities: { tools: {} },
                    serverInfo: { name: "ghostdroid", version: "0.9.0" },
                    instructions: `Engine on ${deviceId}`,
                  },
                }),
              }));
              return;
            }
            if (rpc.method === "tools/list") {
              ws.send(JSON.stringify({
                type: "http_res",
                id: msg.id,
                status: 200,
                body: JSON.stringify({
                  jsonrpc: "2.0",
                  id: rpc.id,
                  result: {
                    tools: [
                      {
                        name: "camera",
                        description: "Capture photo",
                        inputSchema: { type: "object", properties: { action: { type: "string" } } },
                      },
                    ],
                  },
                }),
              }));
              return;
            }
            if (rpc.method === "tools/call") {
              ws.send(JSON.stringify({
                type: "http_res",
                id: msg.id,
                status: 200,
                body: JSON.stringify({
                  jsonrpc: "2.0",
                  id: rpc.id,
                  result: {
                    content: [
                      { type: "text", text: JSON.stringify({ ok: true, from: deviceId, tool: rpc.params.name }) },
                      { type: "image", data: "ZmFrZS1qcGVn", mimeType: "image/jpeg" },
                    ],
                    isError: false,
                  },
                }),
              }));
              return;
            }
          }
          if (msg.path === "/api/v1/tools" && msg.method === "GET") {
            ws.send(JSON.stringify({
              type: "http_res",
              id: msg.id,
              status: 200,
              body: JSON.stringify({ ok: true, device: deviceId, tools: [{ name: "camera" }] }),
            }));
            return;
          }
        }
      });
      ws.on("error", reject);
    });

  const wsPixel = await makeMockProxyAgent("pixel");
  const wsXiaomi = await makeMockProxyAgent("xiaomi");

  try {
    const authHeaders = {
      Authorization: `Bearer ${hubToken}`,
      "Content-Type": "application/json",
    };

    // 1. GET /api/v1/devices exposes per-device mcpUrl and apiUrl
    const devRes = await fetch(`http://127.0.0.1:${port}/api/v1/devices`, { headers: authHeaders });
    const devBody = await devRes.json();
    assert.equal(devRes.status, 200);
    assert.equal(devBody.devices.length, 2);
    const pixelMeta = devBody.devices.find((d) => d.deviceId === "pixel");
    assert.equal(pixelMeta.httpProxy, true);
    assert.equal(pixelMeta.mcpUrl, `http://127.0.0.1:${port}/d/pixel/mcp`);
    assert.equal(pixelMeta.apiUrl, `http://127.0.0.1:${port}/api/v1/devices/pixel`);

    // 2. Direct per-device MCP (/d/xiaomi/mcp) is 100% transparent passthrough
    const directRes = await fetch(`http://127.0.0.1:${port}/d/xiaomi/mcp`, {
      method: "POST",
      headers: authHeaders,
      body: JSON.stringify({ jsonrpc: "2.0", id: 10, method: "tools/call", params: { name: "camera", arguments: { action: "photo" } } }),
    });
    assert.equal(directRes.status, 200);
    const directBody = await directRes.json();
    assert.equal(directBody.result.content.length, 2);
    assert.equal(directBody.result.content[1].type, "image");
    assert.equal(JSON.parse(directBody.result.content[0].text).from, "xiaomi");

    // 3. Multi-device root /mcp tools/list injects live device_id enum
    const listRes = await fetch(`http://127.0.0.1:${port}/mcp`, {
      method: "POST",
      headers: authHeaders,
      body: JSON.stringify({ jsonrpc: "2.0", id: 11, method: "tools/list", params: {} }),
    });
    const listBody = await listRes.json();
    const camTool = listBody.result.tools.find((t) => t.name === "camera");
    assert.deepEqual(camTool.inputSchema.properties.device_id.enum.sort(), ["pixel", "xiaomi"]);

    // 4. Multi-device root /mcp routes tools/call by device_id & returns native image block from phone engine
    const callRes = await fetch(`http://127.0.0.1:${port}/mcp`, {
      method: "POST",
      headers: authHeaders,
      body: JSON.stringify({ jsonrpc: "2.0", id: 12, method: "tools/call", params: { name: "camera", arguments: { device_id: "pixel", action: "photo" } } }),
    });
    const callBody = await callRes.json();
    assert.equal(callBody.result.content[1].type, "image");
    assert.equal(JSON.parse(callBody.result.content[0].text).from, "pixel");

    // 5. Omitting device_id on multi-device root /mcp returns clear AMBIGUOUS_DEVICE error
    const ambRes = await fetch(`http://127.0.0.1:${port}/mcp`, {
      method: "POST",
      headers: authHeaders,
      body: JSON.stringify({ jsonrpc: "2.0", id: 13, method: "tools/call", params: { name: "camera", arguments: {} } }),
    });
    const ambBody = await ambRes.json();
    assert.equal(ambBody.result.isError, true);
    assert.match(ambBody.result.content[0].text, /AMBIGUOUS_DEVICE/);

    // 6. Per-device REST proxies directly to phone engine
    const restRes = await fetch(`http://127.0.0.1:${port}/api/v1/devices/pixel/tools`, { headers: authHeaders });
    const restBody = await restRes.json();
    assert.equal(restRes.status, 200);
    assert.equal(restBody.device, "pixel");
  } finally {
    wsPixel.close();
    wsXiaomi.close();
    await hub.close();
  }
});


test("OAuth 2.1 + PKCE S256 full flow, dual-track Bearer, and WWW-Authenticate discovery", async () => {
  const hub = new NodeHub({
    host: "127.0.0.1",
    port: 0,
    hubAuthToken: "super-secret-master-key",
    deviceEnrollToken: "super-secret-master-key",
  });
  const { port } = await hub.listen();
  const base = `http://127.0.0.1:${port}`;
  try {
    // 1. Landing page returns 200 HTML
    const homeRes = await fetch(`${base}/`);
    assert.equal(homeRes.status, 200);
    const homeHtml = await homeRes.text();
    assert.ok(homeHtml.includes("GhostDroid Hub"));

    // 2. Unauthenticated /mcp returns 401 with RFC 9728 resource_metadata
    const unauthRes = await fetch(`${base}/mcp`, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ jsonrpc: "2.0", id: 1, method: "initialize" }),
    });
    assert.equal(unauthRes.status, 401);
    const wwwAuth = unauthRes.headers.get("www-authenticate") || "";
    assert.ok(wwwAuth.includes("resource_metadata="), `Expected resource_metadata in ${wwwAuth}`);

    // 3. Discovery endpoints
    const prRes = await fetch(`${base}/.well-known/oauth-protected-resource`);
    assert.equal(prRes.status, 200);
    const pr = await prRes.json();
    assert.equal(pr.authorization_servers[0], base);

    const asRes = await fetch(`${base}/.well-known/oauth-authorization-server`);
    assert.equal(asRes.status, 200);
    const asMeta = await asRes.json();
    assert.equal(asMeta.registration_endpoint, `${base}/oauth/register`);

    // 4. Dynamic client registration
    const regRes = await fetch(`${base}/oauth/register`, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({
        client_name: "Claude Web Test",
        redirect_uris: ["https://claude.ai/api/mcp/auth_callback"],
      }),
    });
    assert.equal(regRes.status, 201);
    const reg = await regRes.json();
    assert.ok(reg.client_id.startsWith("gd_client_"));

    // 5. PKCE S256 challenge + Authorize POST with wrong then right HUB_AUTH_TOKEN
    const verifier = "test-pkce-verifier-0123456789abcdef0123456789abcdef";
    const digest = await globalThis.crypto.subtle.digest("SHA-256", new TextEncoder().encode(verifier));
    const challenge = Buffer.from(digest).toString("base64url");

    const badAuth = await fetch(`${base}/oauth/authorize`, {
      method: "POST",
      headers: { "Content-Type": "application/x-www-form-urlencoded" },
      redirect: "manual",
      body: new URLSearchParams({
        client_id: reg.client_id,
        redirect_uri: "https://claude.ai/api/mcp/auth_callback",
        state: "xyz123",
        code_challenge: challenge,
        code_challenge_method: "S256",
        scope: "mcp",
        decision: "allow",
        hub_token: "wrong-token",
      }),
    });
    assert.equal(badAuth.status, 401);

    const okAuth = await fetch(`${base}/oauth/authorize`, {
      method: "POST",
      headers: { "Content-Type": "application/x-www-form-urlencoded" },
      redirect: "manual",
      body: new URLSearchParams({
        client_id: reg.client_id,
        redirect_uri: "https://claude.ai/api/mcp/auth_callback",
        state: "xyz123",
        code_challenge: challenge,
        code_challenge_method: "S256",
        scope: "mcp",
        decision: "allow",
        hub_token: "super-secret-master-key",
      }),
    });
    assert.equal(okAuth.status, 302);
    const loc = new URL(okAuth.headers.get("location"));
    assert.equal(loc.searchParams.get("state"), "xyz123");
    const code = loc.searchParams.get("code");
    assert.ok(code && code.startsWith("gd_code_"));

    // 6. Exchange code -> access_token + refresh_token
    const tokRes = await fetch(`${base}/oauth/token`, {
      method: "POST",
      headers: { "Content-Type": "application/x-www-form-urlencoded" },
      body: new URLSearchParams({
        grant_type: "authorization_code",
        code,
        client_id: reg.client_id,
        redirect_uri: "https://claude.ai/api/mcp/auth_callback",
        code_verifier: verifier,
      }),
    });
    assert.equal(tokRes.status, 200);
    const tok = await tokRes.json();
    assert.ok(tok.access_token.startsWith("gd_oa."));
    assert.ok(tok.refresh_token.startsWith("gd_rt."));

    // 7. Call /mcp with OAuth access_token
    const mcpRes = await fetch(`${base}/mcp`, {
      method: "POST",
      headers: {
        "Content-Type": "application/json",
        Authorization: `Bearer ${tok.access_token}`,
      },
      body: JSON.stringify({ jsonrpc: "2.0", id: 2, method: "initialize" }),
    });
    assert.equal(mcpRes.status, 200);
    const mcpBody = await mcpRes.json();
    assert.ok(mcpBody.result?.serverInfo?.name);

    // 8. Refresh token works (JSON body)
    const refResJson = await fetch(`${base}/oauth/token`, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({
        grant_type: "refresh_token",
        refresh_token: tok.refresh_token,
      }),
    });
    assert.equal(refResJson.status, 200);
    const refTok = await refResJson.json();
    assert.ok(refTok.access_token.startsWith("gd_oa."));
  } finally {
    await hub.close();
  }
});
