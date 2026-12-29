<p align="right"><strong>English</strong> | <a href="README.zh-CN.md">简体中文</a></p>

# GhostDroid

> **Remote & LAN Multi-Device Android MCP / REST API Gateway** — Non-root Shizuku (UID 2000) + Off-Screen Virtual Display + Reverse WebSocket + Streamable HTTP MCP (with OAuth 2.1) & REST API.

Let AI agents (**Claude.ai, ChatGPT, Claude Code, Cursor, Codex, Gemini CLI**, or custom agents) control real Android phones and tablets **over the internet or LAN — with no USB cables, Root, FRP, or Accessibility Services**.

---

## Highlights

- **One-Click Remote Relay (Single Secret)**: Deploy your own Hub to **Cloudflare Workers** (Free plan compatible) with a single secret (`HUB_AUTH_TOKEN`). No VPS, no domain, and no manual pairing scripts required.
- **Built-in OAuth 2.1 for Web AI**: Supports **Claude.ai** and **ChatGPT** Custom Connectors out of the box (OAuth 2.1 + PKCE S256 + RFC 9728 / RFC 8414 / RFC 7591 Dynamic Client Registration), alongside static Bearer tokens for CLI/IDE clients.
- **Dual Transport Modes**: Connect over the internet via **Remote Relay** (Reverse WebSocket `wss://`) or directly over **LAN / Tailscale** (`_ghostdroid._tcp` / HTTP).
- **15 Granular Capabilities**: Screen / Virtual Display, UI Observation & Actions (Set-of-Mark + `0..1000` normCenter), Shell, File Transfer, Clipboard, Notifications, SMS, Contacts, Calls, Calendar, Alarms, Location, Sensors, Camera/Audio, and Android **AppFunctions**.
- **Off-Screen Virtual Display & Human Takeover**: Runs apps in an isolated UID 2000 Virtual Display with live preview and atomic Human Takeover (pauses AI input whenever you touch the screen).
- **Isomorphic TypeScript Hub (`hub/`)**: Runs identically on **Cloudflare Workers + SQLite Durable Objects** or **self-hosted Node.js 18+ / VPS**.

---

## Quick Start: Remote Relay (Recommended)

Use your Android device from anywhere — including **Claude.ai** and **ChatGPT** web — in 3 simple steps.

### Step 1: Deploy Your Hub to Cloudflare Workers

[![Deploy to Cloudflare](https://deploy.workers.cloudflare.com/button)](https://deploy.workers.cloudflare.com/?url=https://github.com/john-walks-slow/ghost-droid/tree/main/hub)

1. Click **Deploy to Cloudflare** above (a free Cloudflare account is enough).
2. Set **`HUB_AUTH_TOKEN`** to any strong password/token you choose (you'll reuse this single token on your phone and AI clients).
3. Wait for the deployment to finish and copy your Hub URL (e.g. `https://adb-gateway-hub.<your-subdomain>.workers.dev`).
4. Open that URL in a browser to confirm — you should see the live status page with running status, connected device count, and your MCP endpoint.

> **Prefer CLI deploy?**
> ```bash
> cd hub && npm install
> npx wrangler secret put HUB_AUTH_TOKEN
> npx wrangler deploy
> ```

### Step 2: Connect Your Android Phone

1. Download and install the latest APK from [GitHub Releases](https://github.com/john-walks-slow/ghost-droid/releases/latest).
2. Open GhostDroid and authorize **Shizuku** (plus any optional permissions for the capabilities you want to enable).
3. Go to **远程中继 → 配置** (Remote Relay → Configure).
4. Paste your **`https://...workers.dev`** URL (GhostDroid automatically converts it to `wss://.../agent/ws`) and enter the same **`HUB_AUTH_TOKEN`**.
5. Tap **启动** (Start). Refresh your Hub URL in the browser and you'll see your phone online.

### Step 3: Connect Your AI Client

Tap **接入 ↗** in GhostDroid to copy ready-to-run settings with your Hub URL and token already filled in:

- **Claude.ai / ChatGPT Web (OAuth 2.1)**:
  1. Select the **`Claude / ChatGPT 网页`** chip and copy the MCP URL (`https://...workers.dev/mcp`).
  2. Add it as a **Custom Connector** in Claude.ai or ChatGPT.
  3. On the approval page that pops up, enter your **`HUB_AUTH_TOKEN`** to authorize.
- **Claude Code / Cursor / Codex / Gemini CLI / REST API**:
  1. Select your client tab inside **接入 ↗**.
  2. Copy the pre-filled command or JSON config and paste it into your terminal or MCP config file.

---

## Other Modes

### LAN Direct Mode (Same Wi-Fi or Tailscale)

No cloud Hub needed when your computer and phone are on the same network (also works smoothly over **Tailscale**):

1. Select **局域网 (LAN)** on the Home screen and tap **启动**.
2. Tap **接入 ↗** on the **MCP** or **REST API** card to copy the ready-to-paste client configuration.

### Self-Hosted VPS / Node.js Hub

If you prefer running the Hub on your own server (`Node.js 18+`):

```bash
bash deploy/vps/deploy-vps.sh
```

Or run directly from `hub/`:

```bash
cd hub
npm install && npm run build
HUB_AUTH_TOKEN="your-strong-token" npm start
```

---

## License

MIT
