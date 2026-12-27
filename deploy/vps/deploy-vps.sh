#!/usr/bin/env bash
set -euo pipefail

APP_DIR="/opt/adb-gw-hub"
CFG_DIR="/etc/adb-gw-hub"
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/../.." && pwd)"

id -u adb-gw >/dev/null 2>&1 || sudo useradd --system --no-create-home --shell /usr/sbin/nologin adb-gw
sudo mkdir -p "$APP_DIR" "$CFG_DIR"
sudo rsync -a --delete "$REPO_ROOT/hub/" "$APP_DIR/hub/"
sudo chown -R adb-gw:adb-gw "$APP_DIR"

(cd "$APP_DIR/hub" && sudo -u adb-gw npm ci --omit=dev || sudo -u adb-gw npm install)
(cd "$APP_DIR/hub" && sudo -u adb-gw npm run build)

if [ ! -f "$CFG_DIR/hub.env" ]; then
  HUB_TOK="$(openssl rand -hex 32)"
  DEV_TOK="$(openssl rand -hex 32)"
  sed -e "s/REPLACE_WITH_64_HEX_MCP_TOKEN/$HUB_TOK/"       -e "s/REPLACE_WITH_64_HEX_DEVICE_TOKEN/$DEV_TOK/"       "$SCRIPT_DIR/adb-gw-hub.env.example" | sudo tee "$CFG_DIR/hub.env" >/dev/null
  sudo chmod 600 "$CFG_DIR/hub.env"
  sudo chown adb-gw:adb-gw "$CFG_DIR/hub.env"
  echo "Generated $CFG_DIR/hub.env"
  echo "  HUB_AUTH_TOKEN     = $HUB_TOK"
  echo "  DEVICE_ENROLL_TOKEN= $DEV_TOK"
fi

sudo cp "$SCRIPT_DIR/adb-gw-hub.service" /etc/systemd/system/adb-gw-hub.service
sudo systemctl daemon-reload
sudo systemctl enable --now adb-gw-hub.service
sudo systemctl status adb-gw-hub.service --no-pager || true
echo "Done! Add mcp.yourdomain.com -> http://127.0.0.1:8765 to cloudflared ingress and reload cloudflared."
