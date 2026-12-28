#!/usr/bin/env bash
set -euo pipefail

# GhostDroid REST API v1 CLI helper (LAN direct & Hub relay)
# Env vars:
#   GHOSTDROID_URL    Base URL, e.g. https://adb-gw.elsewhere.dpdns.org or http://192.168.1.42:8765
#   GHOSTDROID_TOKEN  Bearer token
#   GHOSTDROID_DEVICE Optional device ID (routes to /api/v1/devices/<id>/... when set)

usage() {
  cat <<'EOF'
Usage: gd.sh <command> [args...]

Commands:
  health                        Check /api/v1/health
  devices                       List connected devices (/api/v1/devices)
  tools                         List available API tools for the target device
  call <tool> [json_args]       Invoke a tool (json_args defaults to '{}')
  pull <remote_path> <local>    Download file (LAN /files or Hub /blob relay)
  push <local> <remote_path>    Upload file (LAN /files or Hub /blob relay)

Environment:
  GHOSTDROID_URL                Required base URL (no trailing slash needed)
  GHOSTDROID_TOKEN              Required Bearer token (except for health)
  GHOSTDROID_DEVICE             Optional device ID for multi-device Hubs
EOF
  exit 1
}

if [[ $# -lt 1 ]]; then
  usage
fi

CMD="$1"
shift

BASE_URL="${GHOSTDROID_URL:-}"
BASE_URL="${BASE_URL%/}"
TOKEN="${GHOSTDROID_TOKEN:-}"
DEVICE="${GHOSTDROID_DEVICE:-}"

if [[ -z "$BASE_URL" ]]; then
  echo "Error: GHOSTDROID_URL is required." >&2
  exit 2
fi

require_token() {
  if [[ -z "$TOKEN" ]]; then
    echo "Error: GHOSTDROID_TOKEN is required." >&2
    exit 2
  fi
}

json_get() {
  local expr="$1"
  if command -v jq >/dev/null 2>&1; then
    jq -r "$expr"
  elif command -v python3 >/dev/null 2>&1; then
    python3 -c '
import json, sys
expr = sys.argv[1].strip(".")
data = json.load(sys.stdin)
cur = data
for part in expr.split("."):
    if not part:
        continue
    if isinstance(cur, dict):
        cur = cur.get(part)
    else:
        cur = None
        break
if cur is None:
    print("")
elif isinstance(cur, (dict, list)):
    print(json.dumps(cur))
else:
    print(cur)
' "$expr"
  else
    echo "Error: jq or python3 is required." >&2
    exit 2
  fi
}

urlencode() {
  local value="$1"
  if command -v jq >/dev/null 2>&1; then
    printf '%s' "$value" | jq -sRr @uri
  elif command -v python3 >/dev/null 2>&1; then
    python3 -c 'import sys, urllib.parse; print(urllib.parse.quote(sys.argv[1], safe=""))' "$value"
  else
    printf '%s' "$value"
  fi
}

is_lan_mode() {
  if [[ -n "$DEVICE" ]]; then
    return 1
  fi
  local host="${BASE_URL#http://}"
  host="${host#https://}"
  host="${host%%/*}"
  host="${host%%:*}"
  if [[ "$host" == "localhost" || "$host" == "127.0.0.1" || "$host" == *.local ]]; then
    return 0
  fi
  if [[ "$host" =~ ^10\. ]] || [[ "$host" =~ ^192\.168\. ]] || [[ "$host" =~ ^172\.(1[6-9]|2[0-9]|3[0-1])\. ]]; then
    return 0
  fi
  return 1
}

tools_endpoint() {
  if [[ -n "$DEVICE" ]]; then
    printf '%s/api/v1/devices/%s/tools' "$BASE_URL" "$(urlencode "$DEVICE")"
  else
    printf '%s/api/v1/tools' "$BASE_URL"
  fi
}

tool_call_endpoint() {
  local tool="$1"
  if [[ -n "$DEVICE" ]]; then
    printf '%s/api/v1/devices/%s/tools/%s' "$BASE_URL" "$(urlencode "$DEVICE")" "$(urlencode "$tool")"
  else
    printf '%s/api/v1/tools/%s' "$BASE_URL" "$(urlencode "$tool")"
  fi
}

build_json_payload() {
  if command -v jq >/dev/null 2>&1; then
    jq -n "$@"
  else
    python3 -c '
import json, sys
out = {}
args = sys.argv[1:]
i = 0
while i < len(args):
    k, v = args[i], args[i+1]
    out[k] = v
    i += 2
print(json.dumps(out))
' "$@"
  fi
}

case "$CMD" in
  health)
    curl -fsS "${BASE_URL}/api/v1/health"
    echo
    ;;
  devices)
    require_token
    curl -fsS -H "Authorization: Bearer ${TOKEN}" "${BASE_URL}/api/v1/devices"
    echo
    ;;
  tools)
    require_token
    curl -fsS -H "Authorization: Bearer ${TOKEN}" "$(tools_endpoint)"
    echo
    ;;
  call)
    require_token
    if [[ $# -lt 1 ]]; then
      usage
    fi
    TOOL="$1"
    BODY="${2:-{}}"
    curl -fsS -X POST \
      -H "Authorization: Bearer ${TOKEN}" \
      -H "Content-Type: application/json" \
      -d "$BODY" \
      "$(tool_call_endpoint "$TOOL")"
    echo
    ;;
  pull)
    require_token
    if [[ $# -lt 2 ]]; then
      usage
    fi
    REMOTE_PATH="$1"
    LOCAL_PATH="$2"
    if is_lan_mode; then
      ENC_PATH="$(urlencode "$REMOTE_PATH")"
      curl -fsS -H "Authorization: Bearer ${TOKEN}" -o "$LOCAL_PATH" "${BASE_URL}/files?path=${ENC_PATH}"
    else
      FILENAME="$(basename "$REMOTE_PATH")"
      ENC_NAME="$(urlencode "$FILENAME")"
      BLOB_UPLOAD_URL="${BASE_URL}/blob?filename=${ENC_NAME}"
      if command -v jq >/dev/null 2>&1; then
        PAYLOAD="$(jq -n --arg path "$REMOTE_PATH" --arg url "$BLOB_UPLOAD_URL" --arg auth "Bearer ${TOKEN}" \
          '{action:"upload", path:$path, url:$url, headers:{Authorization:$auth}}')"
      else
        PAYLOAD="$(python3 -c '
import json, sys
print(json.dumps({"action":"upload","path":sys.argv[1],"url":sys.argv[2],"headers":{"Authorization":sys.argv[3]}}))
' "$REMOTE_PATH" "$BLOB_UPLOAD_URL" "Bearer ${TOKEN}")"
      fi
      RESP="$(curl -fsS -X POST \
        -H "Authorization: Bearer ${TOKEN}" \
        -H "Content-Type: application/json" \
        -d "$PAYLOAD" \
        "$(tool_call_endpoint "file_transfer")")"
      BLOB_URL="$(printf '%s' "$RESP" | json_get '.result.url')"
      if [[ -z "$BLOB_URL" ]]; then
        BLOB_URL="$(printf '%s' "$RESP" | json_get '.result.blobUrl')"
      fi
      if [[ -z "$BLOB_URL" ]]; then
        echo "Error: file_transfer upload did not return a blob URL: $RESP" >&2
        exit 3
      fi
      curl -fsS -o "$LOCAL_PATH" "$BLOB_URL"
    fi
    echo "Pulled ${REMOTE_PATH} -> ${LOCAL_PATH}"
    ;;
  push)
    require_token
    if [[ $# -lt 2 ]]; then
      usage
    fi
    LOCAL_PATH="$1"
    REMOTE_PATH="$2"
    if [[ ! -f "$LOCAL_PATH" ]]; then
      echo "Error: local file not found: $LOCAL_PATH" >&2
      exit 2
    fi
    if is_lan_mode; then
      ENC_PATH="$(urlencode "$REMOTE_PATH")"
      curl -fsS -X PUT -H "Authorization: Bearer ${TOKEN}" --upload-file "$LOCAL_PATH" "${BASE_URL}/files?path=${ENC_PATH}"
      echo
    else
      FILENAME="$(basename "$LOCAL_PATH")"
      ENC_NAME="$(urlencode "$FILENAME")"
      UPLOAD_RESP="$(curl -fsS -T "$LOCAL_PATH" -H "Authorization: Bearer ${TOKEN}" "${BASE_URL}/blob?filename=${ENC_NAME}")"
      BLOB_URL="$(printf '%s' "$UPLOAD_RESP" | json_get '.url')"
      if [[ -z "$BLOB_URL" ]]; then
        echo "Error: /blob upload did not return a url: $UPLOAD_RESP" >&2
        exit 3
      fi
      if command -v jq >/dev/null 2>&1; then
        PAYLOAD="$(jq -n --arg url "$BLOB_URL" --arg path "$REMOTE_PATH" '{action:"download", url:$url, path:$path}')"
      else
        PAYLOAD="$(python3 -c 'import json, sys; print(json.dumps({"action":"download","url":sys.argv[1],"path":sys.argv[2]}))' "$BLOB_URL" "$REMOTE_PATH")"
      fi
      curl -fsS -X POST \
        -H "Authorization: Bearer ${TOKEN}" \
        -H "Content-Type: application/json" \
        -d "$PAYLOAD" \
        "$(tool_call_endpoint "file_transfer")"
      echo
    fi
    echo "Pushed ${LOCAL_PATH} -> ${REMOTE_PATH}"
    ;;
  *)
    usage
    ;;
esac
