# GhostDroid

> **Remote & LAN Multi-Device Android MCP / REST API Gateway** — Non-root Shizuku (UID 2000) + Off-Screen Virtual Display + Reverse WebSocket + Streamable HTTP MCP & REST API.

Give your AI agents (Claude, Cursor, Gemini, OpenCode, or cloud agents) real Android phones and tablets **over LAN or across the internet without USB cables, Root, FRP, or Accessibility Services**.

## Highlights (v0.8.0)
- **Dual Transport Modes**: Connect directly over **LAN** (`_ghostdroid._tcp` / HTTP) or across the internet via **Remote Relay** (zero-bloat Reverse WebSocket `wss://` to your own Cloudflare Workers or VPS Hub).
- **Dual Service Interfaces**: Independent toggles & granular capability controls for **MCP** (Streamable HTTP) and **REST API**, with one-tap client connection snippets.
- **15 Granular Device Capabilities & Unified Permission Matrix**: Screen/Virtual Display, UI Observation & Actions (Set-of-Mark + `0..1000` normCenter), Shell, File Transfer, Clipboard, Notifications, SMS, Contacts, Calls, Calendar, Alarms, Location, Sensors, Camera/Audio, and Android **AppFunctions** (with built-in debugger).
- **Off-Screen Virtual Display & Human Takeover**: Runs apps inside an isolated UID 2000 Virtual Display with live Surface preview and atomic Human Takeover (pauses AI input while you interact).
- **Material 3 Expressive Bento UI & Canonical Motion**: Non-blocking startup, Terracotta semantic warning palette, Pixel-native `EmphasizedDecelerate` subpage transitions with receding scrim, `Fade Through` tab switching, and compiled ART Baseline Profile release builds.
- **Isomorphic TypeScript Hub (`hub/`)**: Runs identically on **Cloudflare Workers + Hibernatable Durable Objects** OR **self-hosted Node 18+ / VPS**.

## Quick Start

### 1. Install GhostDroid Android App
Download the latest APK from [GitHub Releases](https://github.com/john-walks-slow/ghost-droid/releases/latest), install it on your Android device, and authorize **Shizuku** (plus any optional device permissions for the capabilities you enable).

### 2. Choose LAN or Remote Relay

#### Option A: LAN Direct Mode
1. Select **局域网 (LAN)** on the Home screen and tap **启动**.
2. Tap **接入 ↗** on either the **MCP** or **REST API** card to copy the ready-to-paste client configuration.

#### Option B: Deploy Remote Relay Hub to Cloudflare Workers (Zero VPS)
```bash
cd hub
npm install
npx wrangler secret put HUB_AUTH_TOKEN
npx wrangler secret put DEVICE_ENROLL_TOKEN
npx wrangler deploy
```

#### Option C: Self-Host Hub on VPS / Local Machine
```bash
bash deploy/vps/deploy-vps.sh
```

### 3. Pair Your Device (Remote Mode)
1. Mint a pairing URI from your Hub:
   ```bash
   curl -s -X POST https://<your-hub>/pair \
     -H "Authorization: Bearer <HUB_AUTH_TOKEN>" \
     -H "Content-Type: application/json" \
     -d '{"name":"phone"}'
   ```
2. Paste the `adbgw://pair?...` URI in GhostDroid → **远程中继 → 配置**, then tap **启动**.
3. Point any Streamable HTTP MCP client at `https://<your-hub>/mcp` with `Authorization: Bearer <HUB_AUTH_TOKEN>`.

## License
MIT
