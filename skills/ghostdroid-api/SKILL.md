---
name: ghostdroid-api
description: Control a real Android device via GhostDroid v0.7.0 REST API v1 (LAN direct or remote Hub relay). Use when inspecting UI screens, tapping/typing, launching apps, capturing camera/audio/sensors, reading notifications/SMS/calls/calendar/contacts, setting alarms, accessing clipboard or GPS location, running Shizuku shell commands, or transferring binary files with zero Base64 overhead.
---

# GhostDroid REST API v1 (`ghostdroid-api`)

Use `scripts/gd.sh` to control a real Android device running GhostDroid (Shizuku UID 2000) identically over **LAN** (`http://<phone-ip>:8765`) or **Cloudflare/Node Hub** (`https://adb-gw.elsewhere.dpdns.org`).

## 1. Environment Setup

```bash
export GHOSTDROID_URL="https://adb-gw.elsewhere.dpdns.org"   # or http://192.168.1.42:8765 (LAN)
export GHOSTDROID_TOKEN="<HUB_OR_DEVICE_BEARER_TOKEN>"
# Optional: required when >1 device is online on the Hub (or passed via ?device= / X-GhostDroid-Device)
export GHOSTDROID_DEVICE="phone"
```

- When `GHOSTDROID_DEVICE` is set, `gd.sh` calls `/api/v1/devices/$GHOSTDROID_DEVICE/tools/...`.
- When unset, `gd.sh` calls `/api/v1/tools/...` (works on LAN and single-device Hubs automatically).

## 2. Quick CLI Usage (`scripts/gd.sh`)

```bash
scripts/gd.sh health
scripts/gd.sh devices
scripts/gd.sh tools
scripts/gd.sh call observe '{"display":"virtual","include_screenshot":true,"annotate_som":true}'
scripts/gd.sh call sms '{"action":"list","limit":5}'
scripts/gd.sh pull /sdcard/DCIM/Camera/photo.jpg ./photo.jpg
scripts/gd.sh push ./app-release.apk /sdcard/Download/app-release.apk
```

## 3. v0.7.0 ACI Tool Cheatsheet

Follow the 3-tier strategy: (1) check `app_functions_list` on Android 16+ first; (2) default to `display="virtual"` so the user's main screen stays undisturbed; (3) use `display="main"` only when `secureSurface=true` or explicitly requested.

| Category | Tool | Key Parameters / Notes |
| --- | --- | --- |
| **UI** | `observe` | `display` (`virtual`\|`main`), `include_screenshot`, `annotate_som`, `quality`, `max_width`, `if_none_match` |
| **UI** | `act` | `type` (`tap_id`, `type_into`, `tap`, `long_press`, `swipe`, `text`, `keyevent`, `open_app`, `open_uri`, `wait_for_element`, `scroll_to_text`), `snapshotId`, `elementId`, `display` |
| **UI** | `type` | Text input helper (supports `clearFirst`, `submit`, `display`) |
| **UI** | `key` | Send Android keyevent (e.g. `KEYCODE_HOME`, `KEYCODE_BACK`, `KEYCODE_ENTER`) |
| **UI** | `launch` | Launch app by `packageName` / `activity` or URI on target `display` |
| **UI** | `display` | Create, list, or destroy virtual displays (`virtual_display` alias) |
| **Media** | `camera` | Capture photo/preview (`facing`: `back`\|`front`, resolution/quality) |
| **Media** | `audio` | Record or manage audio capture |
| **Sensors** | `sensors` | Read device sensor values (accelerometer, gyroscope, light, battery, etc.) |
| **Comms** | `notifications` | List, filter, wait for, or dismiss notifications |
| **Comms** | `sms` | `action`: `"list"` \| `"wait"` \| `"send"` (auto-extracts OTP codes) |
| **Comms** | `calls` | Call log / phone call actions |
| **PIM** | `calendar` | Query or manage calendar events |
| **PIM** | `alarm` | Set, list, or dismiss alarms/timers |
| **PIM** | `contacts_search` | Search contacts by name, phone, or email |
| **Device** | `clipboard` | Get or set clipboard text |
| **Device** | `location_get` | Fetch current GPS/network location |
| **Files** | `file_transfer` | Stream files via HTTP (`action`: `"upload"` \| `"download"`, `path`, `url`, `headers`) |
| **System** | `shell` | Execute UID 2000 Shizuku shell command (`command`, `timeout_sec`) |
| **Android 16+** | `app_functions_list` / `app_functions_call` | Direct semantic app actions without UI driving |

## 4. Zero-Base64 Binary File Transfer

Avoid `push_file` / `pull_file` (Base64 inflates payloads and wastes context tokens). Use `gd.sh pull` / `gd.sh push`:

- **LAN mode** (`http://192.168.x.x:8765`, `10.x.x.x`, `172.16-31.x.x`, `*.local`, `localhost`):
  - Pull: `GET /files?path=<remote_path>` directly from the phone.
  - Push: `PUT /files?path=<remote_path>` directly to the phone.
- **Hub mode** (remote `https://...`):
  - Pull: `file_transfer(action="upload", path=<remote>, url="<HUB>/blob?filename=<name>", headers={"Authorization":"Bearer <TOKEN>"})` -> `curl -o <local> <blob_url>`.
  - Push: `curl -T <local> -H "Authorization: Bearer <TOKEN>" "<HUB>/blob?filename=<name>"` -> `file_transfer(action="download", url=<blob_url>, path=<remote>)`.
  - Blobs auto-expire after 10 minutes (max 64 MB).

## 5. Error Codes

| HTTP | Code | Meaning / Action |
| --- | --- | --- |
| `400` | `INVALID_PARAMS` / `AMBIGUOUS_DEVICE` | Fix params, or set `GHOSTDROID_DEVICE` when multiple phones are online |
| `401` | `UNAUTHORIZED` | Check `GHOSTDROID_TOKEN` |
| `403` | `CAPABILITY_DISABLED` | Do **not** bypass via `shell`; ask user to enable the capability toggle in GhostDroid Settings |
| `404` | `UNKNOWN_TOOL` | Run `scripts/gd.sh tools` to inspect enabled tools |
| `503` | `API_DISABLED` | Ask user to enable the REST API toggle in GhostDroid Settings |
| `503` | `DEVICE_OFFLINE` | Target Android device is not connected |
| `504` | `TIMEOUT` | Device RPC timed out (60s default; 130s for `sms`, `notifications`, `camera`, `audio`, `file_transfer`) |
