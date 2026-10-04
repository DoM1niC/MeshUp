#!/bin/sh
# Installiert bzw. aktualisiert den Mesh-Node auf einem Server mit Node.js ≥ 22 und systemd.
#   ./deploy/install.sh [ssh-host]   (Standard: router)
set -eu
HOST="${1:-router}"
cd "$(dirname "$0")/.."
ssh "$HOST" 'mkdir -p /opt/meshup_relay/src'
scp -q package.json README.md "$HOST":/opt/meshup_relay/
scp -q src/*.js "$HOST":/opt/meshup_relay/src/
scp -q deploy/meshup-relay.service "$HOST":/etc/systemd/system/meshup-relay.service
# Caddy (deploy/meshup-fcm.caddy: /fcm/* und /ws) legt das Skript nicht ab – siehe README, „Einrichten auf dem Router“.
ssh "$HOST" 'systemctl daemon-reload && systemctl enable meshup-relay >/dev/null 2>&1 && systemctl restart meshup-relay && sleep 1 && systemctl --no-pager --lines=4 status meshup-relay'
