#!/bin/sh
# Installiert bzw. aktualisiert den Mesh-Node auf einem Server mit Node.js ≥ 22 und systemd.
#   ./deploy/install.sh [ssh-host]   (Standard: messenger)
# Code nach /opt/meshup_relay, Daten (Schlüssel, Verzeichnis, Statistik, Postfach) nach /opt/meshup_relay/data – dem
# Systembenutzer meshup-relay, 0700. Vor einem Neustart auf offene Tunnel prüfen: curl -s 127.0.0.1:47481
set -eu
HOST="${1:-messenger}"
cd "$(dirname "$0")/.."
ssh "$HOST" 'id meshup-relay >/dev/null 2>&1 || useradd --system --no-create-home --home-dir /opt/meshup_relay --shell /usr/bin/nologin meshup-relay
install -d -m 0755 /opt/meshup_relay /opt/meshup_relay/src
install -d -m 0700 -o meshup-relay -g meshup-relay /opt/meshup_relay/data'
scp -q package.json README.md "$HOST":/opt/meshup_relay/
scp -q src/*.js "$HOST":/opt/meshup_relay/src/
scp -q deploy/meshup-relay.service "$HOST":/etc/systemd/system/meshup-relay.service
# Caddy (deploy/meshup-fcm.caddy: /fcm/*, /ws, /stats) und die DNAT-Regeln für 47480 liegen auf dem Router – siehe README,
# „Betrieb auf messenger“.
[ "${NO_RESTART:-}" = 1 ] && { ssh "$HOST" 'systemctl daemon-reload'; exit 0; }
ssh "$HOST" 'systemctl daemon-reload && systemctl enable meshup-relay >/dev/null 2>&1 && systemctl restart meshup-relay && sleep 1 && systemctl --no-pager --lines=4 status meshup-relay'
