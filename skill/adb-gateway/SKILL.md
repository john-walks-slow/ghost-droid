---
name: adb-gateway
description: Control multiple remote Android devices (phone, tablet) through a unified Reverse-WSS + Streamable HTTP MCP Hub with Shizuku UID 2000, automatic off-screen Virtual Display, and 2026 Mobile ACI.
---

# Android ADB Gateway v0.3

Connect your AI client to the Hub Streamable HTTP MCP endpoint (`https://<hub>/mcp`, `Authorization: Bearer <HUB_AUTH_TOKEN>`).

## Core Workflow
1. Call `list_devices` to discover all online Android devices (auto-registered on connect, e.g., `phone`, `tablet`).
2. Call `observe(device_id="phone", display="virtual")` to capture a Set-of-Mark screenshot + compact UI nodes (`id`, `center`, `normCenter`, `snapshotId`, `screenHash`).
   - `display="virtual"` automatically creates and reuses an off-screen virtual display so the user's main screen is undisturbed.
   - Pass `display="main"` whenever an app requires Display 0 or returns `secureSurface=true`.
   - Pass `if_none_match=<previous screenHash>` to skip image transfer when unchanged.
3. Execute semantic actions via `act(device_id="phone", display="virtual", type=...)`:
   - `tap_id` (with `snapshotId` + `elementId`), `type_into` (auto-handles CJK via ADBKeyboard), `open_app`, `open_uri`, `scroll_to_text`, `wait_for_element`, `swipe`, `long_press`, `keyevent`.
4. Use `screenshot(region="x0,y0,x1,y1")` for native-resolution zoom, `shell` for UID 2000 commands, `push_file`/`pull_file` for file transfer, and `keepalive_tune` for Android 14–16 Phantom Process Killer bypass.
