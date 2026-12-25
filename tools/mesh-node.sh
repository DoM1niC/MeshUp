#!/bin/sh
# Holt den Mesh-Node für die Tests (MailboxNodeTest, desktop/test, desktop/tools/*-e2e.js): den Nightly-Build aus
# https://git.3dns.eu/dom1nic/meshup_node nach build/mesh-node. Nicht nötig, wenn das Repo meshup_node daneben liegt und gebaut
# ist (go build -o build/meshup-node ./cmd/meshup-node) – die Tests nehmen es zuerst.
set -eu
cd "$(dirname "$0")/.."
FROM="${MESHUP_NODE_RELEASE:-https://git.3dns.eu/dom1nic/meshup_node/releases/download/nightly}"
case "$(uname -s)-$(uname -m)" in
Darwin-arm64) NAME=meshup-node-darwin-arm64 ;;
Linux-x86_64) NAME=meshup-node-linux-amd64 ;;
Linux-aarch64) NAME=meshup-node-linux-arm64 ;;
*) echo "Für $(uname -sm) gibt es keinen fertigen Node – bitte aus meshup_node bauen." >&2; exit 1 ;;
esac
rm -rf build/mesh-node.neu
mkdir -p build/mesh-node.neu
cd build/mesh-node.neu
for file in "$NAME" SHA256SUMS; do curl -fsSL --retry 3 -o "$file" "$FROM/$file"; done
if command -v sha256sum >/dev/null; then SUM=sha256sum; else SUM="shasum -a 256"; fi
grep " $NAME\$" SHA256SUMS | $SUM -c -
mv "$NAME" meshup-node
chmod 755 meshup-node
rm SHA256SUMS
cd ..
rm -rf mesh-node
mv mesh-node.neu mesh-node
mesh-node/meshup-node --version
