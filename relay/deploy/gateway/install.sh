#!/bin/sh
# Installiert bzw. aktualisiert das Bridge-Gateway auf einem Server mit Node.js ≥ 22 und systemd – Standard: messenger,
# neben meshup-bridge (deren Unit legt /run/meshup-bridge/link.sock mit der Gruppe meshup-link an).
#   ./deploy/gateway/install.sh [ssh-host]
#
# ENTWURF: Das Skript liegt nur im Repo und wurde nicht ausgeführt. Vorher prüfen:
#  - meshup-bridge läuft (oder wird gleich installiert) mit link.socket /run/meshup-bridge/link.sock, link.socket_group
#    meshup-link und link.token; dasselbe Token gehört nach /etc/meshup-gateway.env (MESHUP_GATEWAY_BRIDGE_TOKEN=…).
#  - Der Router-Relay ist von messenger aus erreichbar (sonst in der Unit --node auf die interne Adresse stellen).
# Danach koppeln:  ssh <host> meshup-gateway pair
set -eu
HOST="${1:-messenger}"
cd "$(dirname "$0")/../.."
ssh "$HOST" 'getent group meshup-link >/dev/null || groupadd --system meshup-link; mkdir -p /opt/meshup-gateway/src/mesh /opt/meshup-gateway/src/gateway
  id meshup-gateway >/dev/null 2>&1 || useradd --system --no-create-home --home-dir /opt/meshup-gateway/data --shell /usr/bin/nologin meshup-gateway
  install -d -m 0700 -o meshup-gateway -g meshup-gateway /opt/meshup-gateway/data'
scp -q package.json README.md "$HOST":/opt/meshup-gateway/
scp -q src/*.js "$HOST":/opt/meshup-gateway/src/
scp -q src/mesh/*.js "$HOST":/opt/meshup-gateway/src/mesh/
scp -q src/gateway/*.js "$HOST":/opt/meshup-gateway/src/gateway/
scp -q deploy/gateway/meshup-gateway.service "$HOST":/etc/systemd/system/meshup-gateway.service
scp -q deploy/gateway/meshup-gateway "$HOST":/usr/local/bin/meshup-gateway
ssh "$HOST" 'chmod 755 /usr/local/bin/meshup-gateway
  test -f /etc/meshup-gateway.env || install -m 600 /dev/null /etc/meshup-gateway.env
  systemctl daemon-reload && systemctl enable meshup-gateway >/dev/null 2>&1 && systemctl restart meshup-gateway
  sleep 1 && systemctl --no-pager --lines=8 status meshup-gateway'
echo "Koppeln: ssh $HOST meshup-gateway pair"
