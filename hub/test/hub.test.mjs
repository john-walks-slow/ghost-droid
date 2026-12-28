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
    assert.equal(health.version, "0.4.0");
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
    assert.equal(initJson.result.serverInfo.version, "0.5.1");
    assert.ok(initJson.result.instructions.includes("GhostDroid controls a real Android device via Shizuku (UID 2000)."));
    assert.ok(initJson.result.instructions.includes("CAPABILITY_DISABLED"));
    assert.ok(initJson.result.instructions.includes("HUMAN_TAKEOVER_ACTIVE"));
    assert.ok(initJson.result.instructions.includes("sms"));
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
