# GhostDroid v0.4 Engineering & Product Blueprint

## 1. 6-Character Short Pairing Code Protocol (`#1`)
- **Format**: 6-char Crockford Base32 (`GH7-K2P`, 30-bit entropy, excludes `I/L/O/U`) + short QR URL.
- **Storage**: Dedicated SQLite-backed `PairingDO` (not Workers KV) for atomic single-use `DELETE ... RETURNING` with 5-minute TTL and automatic alarm cleanup.
- **Security**: 5 attempts/min/IP rate limit, constant-time hash comparison, exchanges into a permanent device-scoped token (`gdd_...`) stored only as SHA-256 in `TenantHubDO` with instant per-device revocation.

## 2. Smart Default Device Label (`#2`)
- Auto-resolve fallback chain: `Settings.Global.DEVICE_NAME` -> `ro.product.marketname` (HyperOS) / OEM market properties -> guarded `BluetoothAdapter.getName()` -> deduplicated `Build.MANUFACTURER + Build.MODEL`.
- Normalize to URL-safe slug (`xiaomi-15-pro`, `xiaomi-pad-7`); Hub keys devices by stable `deviceId` and auto-appends `-2`/`-3` on slug collisions.

## 3. GhostDroid Cloud Multi-Tenant Hosted Relay (`#3`)
- **Isolation**: 1 SQLite-backed Hibernatable Durable Object per user tenant (`env.HUB.idFromName(userId)`), edge auth before DO wake, `setWebSocketAutoResponse` for zero-cost keepalive pings.
- **Auth**: Phase 1 scoped API keys (`gd_live_...`); Phase 2 full MCP OAuth 2.1 + PKCE + Dynamic Client Registration.
- **Unit Economics**: ~$0.019/mo marginal Cloudflare COGS for typical active user (15k MCP calls/mo), ~$0.062/mo heavy user -> >97% infra gross margin at $7/mo Pro ($69/yr).
- **Billing**: Creem (MoR, 3.9% + $0.40, mainland China KYC + Alipay CNY payouts) + MIT self-host parity.
- **Privacy**: Zero-persistence RAM-only relay (no screenshots/XML logged or stored) + optional client-side X25519/AES-256-GCM E2EE roadmap.

## 4. Zero-Bloat LAN Direct Mode (`#4`)
- Reuse the exact same `WssAgentClient` with `NsdManager` discovering `_ghostdroid._tcp.` (API 34+ `registerServiceInfoCallback`; zero on-device HTTP server bloat).
- Note: When targeting Android 17 (API 37+), request `android.permission.ACCESS_LOCAL_NETWORK` before LAN discovery.

## 5. Virtual Display Live Preview & Atomic Human Takeover (`#5`)
- **Zero-Copy 30fps Live Preview**: Keep AI `VirtualDisplay` attached to `ImageReader.surface`; pass App `TextureView` `Surface` (`Parcelable`) over AIDL to Shizuku `UserService` to attach a lightweight mirror `VirtualDisplay` (`DisplayManager.createVirtualDisplay("GhostPreview", w, h, vdId, previewSurface)`), released immediately when preview closes.
- **Atomic Human Takeover**: Single `AtomicBoolean` lock inside `UserService`. While active, AI `act()` returns `takeoverActive: true`; Compose touch events map cleanly to VD coordinates and inject via `InputManagerGlobal.getInstance().injectInputEvent(..., ASYNC)` with `MotionEvent.setDisplayId(vdId)`.

## 6. Material 3 Expressive UI/UX Redesign (`#6`)
- **Navigation**: Adaptive `ShortNavigationBar` / `WideNavigationRail` with 3 tabs (`Console`, `Ghost View`, `Activity`) + modal Settings sheet (`SegmentedListItem`).
- **3-Step Guided Onboarding**: Shizuku UID 2000 one-tap check -> 6-char Pairing Code / QR / LAN auto-discover (raw WSS/Token hidden inside collapsed Advanced drawer) -> Live Handshake + Virtual Display probe.
- **Visual & Motion**: Dark-first Phantom Slate (`#0B0E14`) + Electric Cyan (`#38E8FF`) + Phantom Indigo (`#8C9BFF`) + Amber main-screen warning (`#FFBE4A`), `MaterialExpressiveTheme(motionScheme = MotionScheme.expressive())`, pulsing AI status halo, morphing Connect pill, shared-element transition into edge-to-edge Ghost View with floating translucent control pill.
