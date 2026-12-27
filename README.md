# GhostDroid

> **Remote Multi-Device Android MCP Hub** — Non-root Shizuku (UID 2000) + Off-Screen Virtual Display + Reverse WebSocket + Streamable HTTP MCP.

Give your AI agents (Claude, Cursor, Gemini, OpenCode, or cloud agents) real Android phones and tablets **across the internet without USB cables, Root, FRP, or Accessibility Services**.

## Why GhostDroid?
- **Off-Screen Virtual Display & Lock-Screen Execution**: Runs apps inside an isolated UID 2000 Virtual Display (`FLAG_ALWAYS_UNLOCKED` + `FLAG_STEAL_TOP_FOCUS_DISABLED`) verified on Android 16 & Android 17 — works even while the physical screen is locked/asleep without disturbing Display 0.
- **Zero-Bloat Reverse WebSocket (`wss://`)**: No bundled `frpc`, no port forwarding, no manual `devices.json`. Devices connect outbound to a single Hub and auto-register on connect.
- **Isomorphic TypeScript Hub (`hub/`)**: One zero-bloat core runs identically on **Cloudflare Workers + Hibernatable Durable Objects** (free/paid tier, zero VPS) OR **self-hosted Node 18+ / VPS** (with Cloudflare Tunnel / Caddy).
- **2026 Mobile ACI (9 High-Density Tools)**: `list_devices`, `observe` (Set-of-Mark + `0..1000` normCenter + `screenHash`), `act` (semantic `tap_id`, `type_into` CJK, `scroll_to_text`, `wait_for_element`), `virtual_display`, `screenshot`, `shell`, `push_file`, `pull_file`, `keepalive_tune`.
- **Multi-Device Native**: Pair your phone and tablet to the same Hub; switch targets via `device_id`.

## Quick Start

### Option A: Deploy Hub to Cloudflare Workers (Zero VPS)
```bash
cd hub
npm install
npx wrangler secret put HUB_AUTH_TOKEN
npx wrangler secret put DEVICE_ENROLL_TOKEN
npx wrangler deploy
```

### Option B: Self-Host on VPS / Local Machine
```bash
bash deploy/vps/deploy-vps.sh
```

### Pair Your Android Device
1. Install the GhostDroid APK (`android/`), grant **Shizuku** permission.
2. Mint a pairing URI from your Hub:
   ```bash
   curl -s -X POST https://<your-hub>/pair \
     -H "Authorization: Bearer <HUB_AUTH_TOKEN>" \
     -H "Content-Type: application/json" \
     -d '{"name":"phone"}'
   ```
3. Paste the `adbgw://pair?...` URI in GhostDroid and toggle ON.
4. Point any Streamable HTTP MCP client at `https://<your-hub>/mcp` with `Authorization: Bearer <HUB_AUTH_TOKEN>`.

## Roadmap (v0.4)
See [`docs/ROADMAP_V04.md`](docs/ROADMAP_V04.md) for the full v0.4 engineering & design specification:
- 6-char Crockford Base32 short pairing codes (`PairingDO`)
- Auto-detected friendly device slugs (`ro.product.marketname` / `Settings.Global.DEVICE_NAME`)
- Zero-bloat LAN direct mode (`NsdManager` `_ghostdroid._tcp`)
- Live Virtual Display Preview (30fps zero-copy AIDL `Surface` mirror) & Atomic Human Takeover
- Material 3 Expressive UI/UX redesign (`ShortNavigationBar`, Ghost View, 3-step guided onboarding)
- GhostDroid Cloud multi-tenant SaaS architecture

## License
MIT
