<p align="right"><a href="README.md">English</a> | <strong>简体中文</strong></p>

# GhostDroid

> **远程与局域网多设备 Android MCP / REST API 网关** —— 免 Root Shizuku (UID 2000) + 离屏虚拟显示器 + 反向 WebSocket + Streamable HTTP MCP（支持 OAuth 2.1）与 REST API。

让你的 AI Agent（**Claude.ai、ChatGPT、Claude Code、Cursor、Codex、Gemini CLI** 或自建 Agent）**无需 USB 线、免 Root、免无障碍服务**，即可通过公网或局域网操作真实 Android 手机和平板。

---

## 核心特性

- **一键部署远程中继（单一密钥）**：基于 **Cloudflare Workers**（免费版即可运行），只需设置一个 **`HUB_AUTH_TOKEN`**。无需 VPS、无需域名、无需手动配对脚本。
- **内置 OAuth 2.1，直连网页版 AI**：原生支持 **Claude.ai** 与 **ChatGPT** Custom Connector（OAuth 2.1 + PKCE S256 + RFC 9728 / RFC 8414 / RFC 7591 动态客户端注册），同时兼容命令行/IDE 客户端的 Bearer Token。
- **双传输模式**：支持 **远程中继**（反向 WebSocket `wss://`）跨公网连接，也支持 **局域网 / Tailscale** 直连（`_ghostdroid._tcp` / HTTP）。
- **15 项精细化设备能力**：屏幕/虚拟显示器、UI 感知与操作（Set-of-Mark + `0..1000` 归一化坐标）、Shell、文件传输、剪贴板、通知、短信、联系人、通话、日历、闹钟、定位、传感器、相机/音频及 Android **AppFunctions**。
- **离屏虚拟显示器与人工接管**：应用运行在独立的 UID 2000 虚拟屏幕中，支持实时画面预览与原子级人工接管（手动操作时自动暂停 AI 输入）。
- **同构 TypeScript Hub (`hub/`)**：一套代码同时运行于 **Cloudflare Workers + SQLite Durable Objects** 或 **自托管 Node.js 18+ / VPS**。

---

## 快速开始：远程中继模式（推荐）

只需 3 步，即可在任何地方（包括 **Claude.ai** 和 **ChatGPT** 网页端）使用你的 Android 设备。

### 第 1 步：一键部署 Hub 到 Cloudflare Workers

[![Deploy to Cloudflare](https://deploy.workers.cloudflare.com/button)](https://deploy.workers.cloudflare.com/?url=https://github.com/john-walks-slow/ghost-droid/tree/main/hub)

1. 点击上方 **Deploy to Cloudflare** 按钮（免费 Cloudflare 账号即可）。
2. 在配置页面填写 **`HUB_AUTH_TOKEN`**（自定义一个强密码/令牌即可，手机端和 AI 客户端共用这一个密钥）。
3. 等待部署完成，复制你的 Hub 地址（例如 `https://adb-gateway-hub.<你的子域>.workers.dev`）。
4. 在浏览器中打开该地址确认——你会看到实时状态页面，显示运行状态、已连接设备数量与 MCP 端点。

> **喜欢命令行部署？**
> ```bash
> cd hub && npm install
> npx wrangler secret put HUB_AUTH_TOKEN
> npx wrangler deploy
> ```

### 第 2 步：连接 Android 手机

1. 前往 [GitHub Releases](https://github.com/john-walks-slow/ghost-droid/releases/latest) 下载并安装最新 APK。
2. 打开 GhostDroid，授权 **Shizuku**（以及你计划开启的各项可选权限）。
3. 进入 **远程中继 → 配置**。
4. 直接粘贴你的 **`https://...workers.dev`** 地址（App 会自动转换为 `wss://.../agent/ws`），并填入同一个 **`HUB_AUTH_TOKEN`**。
5. 点击 **启动**。回到浏览器刷新你的 Hub 地址，即可看到设备已在线。

### 第 3 步：接入 AI 客户端

在 GhostDroid 中点击 **接入 ↗**，即可一键复制已填好地址与密钥的配置：

- **Claude.ai / ChatGPT 网页版（OAuth 2.1）**：
  1. 选择 **`Claude / ChatGPT 网页`** 选项卡，复制 MCP 地址（`https://...workers.dev/mcp`）。
  2. 在 Claude.ai 或 ChatGPT 中添加为 **Custom Connector**。
  3. 在弹出的授权页面中输入你的 **`HUB_AUTH_TOKEN`** 完成授权。
- **Claude Code / Cursor / Codex / Gemini CLI / REST API**：
  1. 在 **接入 ↗** 中选择对应的客户端选项卡。
  2. 复制已预填好 Token 的命令或 JSON 配置，直接粘贴到终端或 MCP 配置文件即可使用。

---

## 其他模式

### 局域网直连模式（同 Wi-Fi 或 Tailscale）

电脑与手机在同一局域网时无需部署云端 Hub（也同样适用于 **Tailscale** 组网）：

1. 在首页选择 **局域网 (LAN)**，点击 **启动**。
2. 点击 **MCP** 或 **REST API** 卡片上的 **接入 ↗**，复制开箱即用的客户端配置。

### 自托管 VPS / Node.js Hub

如果想在自己的服务器（`Node.js 18+`）上运行 Hub：

```bash
bash deploy/vps/deploy-vps.sh
```

或直接在 `hub/` 目录运行：

```bash
cd hub
npm install && npm run build
HUB_AUTH_TOKEN="your-strong-token" npm start
```

---

## 开源协议

MIT
