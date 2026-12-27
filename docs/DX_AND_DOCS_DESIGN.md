# GhostDroid DX 检讨与信息架构设计蓝图

> 面向开发者与技术用户的零摩擦使用、配置与接入体验设计（不把用户当小白，直给本质、消除概念割裂）。

## 1. 现状深度检讨（Current UX/DX Critique）

当前仓库最大的 DX 问题不是“文案不够温柔”，而是**文档、代码实现、UI 心智三者存在多处事实冲突与品牌漂移**，导致熟悉技术的用户也会反复踩坑。

### 1.1 事实冲突与品牌漂移（P0，必须先修）

| 位置 | 现状 | 问题本质 |
| --- | --- | --- |
| `docs/ROADMAP_V04.md` vs `LanMcpServer.kt` | Roadmap 写 LAN 模式是 `zero on-device HTTP server bloat`（仅 `NsdManager` 发现）；但实际代码 `LanMcpServer.kt` 启动了本机 `ServerSocket` Streamable HTTP 服务（`:8765/mcp`），UI 也宣传「无需电脑中继」 | **架构口径自相矛盾**。必须统一为「手机直出零依赖 `:8765/mcp`」。 |
| `GhostTheme.kt` (`PairingCodeDialog`) | 提示文案写「在 **Hub 管理面板**生成配对码（如 `GH7-K2P`）」 | **引用了不存在的 UI**。当前 `hub/src/` 没有 Web 管理面板，用户部署完 Hub 后会满世界找 Dashboard 入口。 |
| `README.md` vs `OnboardingScreen.kt` | `README.md` Quick Start 只教 `POST /pair` 生成 `adbgw://pair?...`，没提 LAN 直连和 6 位短码；而引导页默认要 6 位配对码，把 `adbgw://pair` 藏在「旧版 URI」里 | **照 README 操作第一步就卡住**。 |
| 品牌名漂移 | `hub/wrangler.toml`（`adb-gateway-hub`）、`deploy/vps/adb-gw-hub.service`、`skill/adb-gateway/SKILL.md` 仍混用旧名 | 同一个产品叫两个名字，搜索与排障成本高。 |
| `README.md` / `SKILL.md` vs `CapabilityConfig.kt` | README 和 SKILL 只列了 v0.3 的 9 个工具；App 已扩展到 `app_functions_*`、`notifications_read`、`clipboard`、`location_get`、`sensors_read`、`camera_capture`、`contacts_search`、`sms_compose` | **能力目录过期**，Agent 读取 `SKILL.md` 后不知道优先走 `AppFunctions`。 |

### 1.2 配对心智割裂（多套凭证同时裸露）

当前系统内外同时暴露了 4 类凭证（6 位配对码、`adbgw://pair?...`、WS URL + `DEVICE_ENROLL_TOKEN`、LAN Bearer Token），外加服务端 `HUB_AUTH_TOKEN`。UI 里缺少一句话讲透它们的边界：**谁是一次性搬运工、谁是手机长期凭证、谁该填进 Cursor / Claude Code**。

### 1.3 服务端部署体验断层

- `deploy/vps/deploy-vps.sh` 未交互询问 `PUBLIC_WS_URL`，把 `wss://mcp.yourdomain.com/agent/ws` 原样写进环境文件。
- 缺少 `npm run pair` 一键脚手架：部署完成后应直接输出「健康检查结果 + 6 位短码 + 可直接粘贴的 AI 客户端 JSON」。

## 2. 信息分层与承载媒介架构

核心原则：**App 只负责「10 秒内做决策、拿地址、看状态」；服务端部署与多客户端配置交给官网 Docs；AI 行为策略只写给 AI 看（`SKILL.md`）。**

| 承载媒介 | 目标读者 | 严格边界（放什么） | 明确不放什么 |
| --- | --- | --- | --- |
| **App 内 UI** | 正在拿手机操作的开发者 | Shizuku 状态与授权、三大模式一句话定位、通道开关与一键复制配置、能力开关（风险与权限状态）、实时日志与人工接管 | 长篇部署命令、多个 AI 客户端完整配置对比、架构原理长文 |
| **官网 Docs** (`docs.ghostdroid.dev`) | 首次接入 / 部署 Hub / 排障的开发者 | Quickstart 分流器（LAN / CF Worker / VPS / Cloud）、服务端部署向导、5 大 AI 客户端专属配置模板、安全与凭证模型、Troubleshooting 故障自查表 | 给 AI 模型看的 tool-call prompt 细节 |
| **GitHub `README.md`** | 评估项目的工程师 | 30 秒价值主张、3 条最小跑通路径、APK/Docs/`SKILL.md` 入口、真实工具矩阵 | 冗长的各客户端 JSON 列表、与代码脱节的旧 Roadmap |
| **`skill/adb-gateway/SKILL.md`** | AI Agent（LLM 上下文） | 端点约定、三层执行策略（`AppFunctions` → 虚拟屏 → 主屏）、完整工具目录、标准错误恢复协议 | APK 安装教程、Cloudflare 部署命令、营销文案 |

## 3. App 内微文案与三大模式说明规范

语气准则：**平视开发者，少形容词，多因果。**

### 3.1 三大连接模式对比（统一口径）

| 维度 | 局域网直连（LAN Direct） | 自托管远程 Hub（Self-Hosted Hub） | GhostDroid Cloud（规划中） |
| --- | --- | --- | --- |
| **网络路径** | AI → `http://<手机IP>:8765/mcp` | AI → `https://<你的域名>/mcp` ← 手机出站 `wss://` | AI → `https://cloud.ghostdroid.dev/mcp` ← 手机出站 `wss://` |
| **需要电脑中继/VPS** | 不需要（手机直跑零依赖 `/mcp`） | 需要 Cloudflare Workers（免费额度）或自有 VPS | 不需要，开箱即用 |
| **跨公网 / 蜂窝网络** | 否（仅同 Wi-Fi） | 是 | 是 |
| **多设备聚合** | 单机单端点 | 支持（多设备共用一个 `/mcp`） | 支持 |
| **鉴权凭证** | 本机生成的 `LAN Bearer Token` | 6 位短码换 `Device Token`；AI 用 `HUB_AUTH_TOKEN` | 账号登录 + 作用域 API Key |
| **适合谁** | 本地调试、单机、不想折腾云端 | 长期跨网远程、多设备、数据全自控 | 零运维、多端随手连 |

### 3.2 消除配对困惑的 1 句话微文案（放进配对弹窗与引导页）

> **配对码只是一次性搬运工**：6 位短码（5 分钟有效、用完即废）会自动把 Hub 地址与长期 `Device Token` 写入本机；AI 客户端连 Hub 时请填 `HUB_AUTH_TOKEN`，不要填配对码。

### 3.3 统一旧版入口与命名

- 把「旧版 URI」与「手动配置」统一折叠为 **`高级：粘贴配对链接或手动填写 WSS / Token`**（自托管极客继续用固定链接/Token 一样顺手）。
- 把 `重新打开新手引导` 统一改为 **`重新运行设置向导`**。
- 修正 `PairingCodeDialog` 中「Hub 管理面板」措辞为 **`在终端执行 POST /pair/code（或 npm run pair）获取 6 位配对码`**。

## 4. AI 客户端（Agent 侧）零摩擦接入体验

### 4.1 5 大主流客户端一键配置模板

- **Cursor**（`.cursor/mcp.json`）：
  ```json
  {
    "mcpServers": {
      "ghostdroid": {
        "url": "http://<PHONE_IP>:8765/mcp",
        "headers": { "Authorization": "Bearer <LAN_BEARER_TOKEN>" }
      }
    }
  }
  ```
- **Claude Code**（一条命令注册）：
  ```bash
  claude mcp add --transport http ghostdroid https://<YOUR_HUB>/mcp \
    --header "Authorization: Bearer <HUB_AUTH_TOKEN>"
  ```
- **Cherry Studio**（GUI 表单）：类型选 `Streamable HTTP`，URL 填 `/mcp` 地址，Headers 填 `Authorization: Bearer <TOKEN>`。
- **Gemini CLI**（`~/.gemini/settings.json`）：使用 `"httpUrl"` 字段指向 `/mcp` 并附 `headers.Authorization`。
- **OpenClaw**：配置 Streamable HTTP 端点并加载 `skill/adb-gateway/SKILL.md`。

### 4.2 `SKILL.md` 三层决策与标准错误恢复协议

1. **Tier 1 — 原生语义优先（`AppFunctions`）**：Android 16+ 先调 `app_functions_list`，命中则直接调 `app_functions_call`，零 UI 渲染、最快最稳。
2. **Tier 2 — 离屏虚拟屏后台操作（默认）**：无原生函数时用 `observe(display="virtual")` + `act(display="virtual")`，锁屏照常执行、不打扰主屏。
3. **Tier 3 — 主屏兜底（最小侵入）**：仅当 `secureSurface=true`、系统强依赖 Display 0 或用户明确要求时切 `display="main"`。
4. **标准错误恢复**：
   - `CAPABILITY_DISABLED`：禁止用 `shell` 绕过，直接提示用户在 `设置 → 能力开关` 打开对应项。
   - `HUMAN_TAKEOVER_ACTIVE`：立即停止发送写操作，等用户结束接管再继续。
   - `secureSurface=true`：不盲点，提示用户切主屏或手动接管完成敏感步骤。

## 5. 服务端（Server 侧）3 条命令跑通向导

- **Cloudflare Workers（推荐默认，~3 分钟）**：
  1. `cd hub && npm install && npx wrangler secret put HUB_AUTH_TOKEN && npx wrangler secret put DEVICE_ENROLL_TOKEN`
  2. `npx wrangler deploy`
  3. `curl -sS -X POST "https://<YOUR_HUB>/pair/code" -H "Authorization: Bearer <HUB_AUTH_TOKEN>" -H "Content-Type: application/json" -d '{}'`（后续封装为 `npm run pair`，同时打印 6 位短码 + 客户端 MCP JSON）
- **VPS Node（国内直连 / 私有化备选）**：改造 `deploy-vps.sh` 交互询问 `PUBLIC_DOMAIN`，部署完直接输出 `/health` 校验和首条 `/pair/code` 命令。

## 6. 官网 Landing Page & Docs 站点结构草图

- **Landing Page**：5 秒价值主张 Hero → 30 秒分屏交互演示（左侧 `AppFunctions -> Virtual Display -> Human Takeover` 工具流，右侧主屏无打扰 vs 虚拟屏实时画面）→ Quickstart 三选一分流器（LAN / CF Worker / VPS）→ 4 条硬核安全可控事实。
- **Docs 目录（`docs.ghostdroid.dev`）**：`/getting-started`（overview / install-android / mode-lan-direct / mode-cf-workers / mode-vps-node）、`/clients`（cursor / claude-code / cherry-studio / gemini-cli / openclaw / skill-protocol）、`/concepts`（pairing-and-tokens / virtual-display / capabilities-safety）、`/reference`（mcp-tools / troubleshooting）。

## 7. 后续落地优先级

1. **P0（先清事实冲突）**：同步 `README.md`、`docs/ROADMAP_V04.md` 与 `PairingCodeDialog` 文案；统一品牌名为 `GhostDroid`。
2. **P1（补齐部署与 SKILL）**：升级 `skill/adb-gateway/SKILL.md`（三层策略 + 错误恢复）；新增 `npm run pair` 脚本并修复 `deploy-vps.sh` 域名交互。
3. **P2（多客户端复制器 & 官网 Docs）**：App 内支持按客户端切换复制格式，基于本蓝图搭建 `docs.ghostdroid.dev`。
