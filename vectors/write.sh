#!/bin/sh
# Schreibt die gemeinsamen Testvektoren neu – aus den Quellen der App (JDK und Android-SDK nötig):
#   vectors/kotlin.json        für das Gateway (Repo meshup_node, gateway/test/vectors) und den iOS-Kern
#   vectors/ios/kotlin-*.json  für den iOS-Kern (Repo meshup_ios, dort tools/shared.sh)
# Ohne MESHUP_WRITE_VECTORS vergleichen die Tests nur – so fällt in der Android-CI auf, wenn sich ein Format ändert.
# vectors/ios/ios-*.json schreibt der Swift-Kern, vectors/bridge-link.json die Bridge (meshup-bridge, pkg/link/testdata).
set -e
cd "$(dirname "$0")/.."
# Mehr Speicher für den Kotlin-Daemon: sonst bricht das Kompilieren der App-Tests mit „GC overhead limit exceeded“ ab.
MESHUP_WRITE_VECTORS=1 ./gradlew -q :app:testDebugUnitTest --tests 'eu.threedns.meshup.ios.*' --tests '*GatewayVectorsTest*' --rerun \
	-Pkotlin.daemon.jvmargs=-Xmx3g
git status --short -- vectors
