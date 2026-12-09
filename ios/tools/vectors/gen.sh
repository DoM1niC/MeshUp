#!/bin/sh
# Erzeugt die Testvektoren des iOS-Cores (ios/MeshUpCore/Tests/MeshUpCoreTests/Vectors/*.json) aus den Quellen der
# Android-App: die Tests in app/src/test/java/eu/threedns/meshup/ios/ schreiben sie mit MESHUP_WRITE_VECTORS (ohne die
# Variable vergleichen sie nur – so fällt in der Android-CI auf, wenn sich ein Format ändert).
# Braucht ein JDK (z. B. das von Android Studio) und das Android-SDK. Danach: cd ios/MeshUpCore && swift test
set -e
cd "$(dirname "$0")/../../.."
: "${JAVA_HOME:=/Applications/Android Studio.app/Contents/jbr/Contents/Home}"
: "${ANDROID_HOME:=$HOME/Library/Android/sdk}"
export JAVA_HOME ANDROID_HOME
# Mehr Speicher für den Kotlin-Daemon: sonst bricht das Kompilieren der App-Tests mit „GC overhead limit exceeded“ ab.
MESHUP_WRITE_VECTORS=1 ./gradlew -q :app:testDebugUnitTest --tests 'eu.threedns.meshup.ios.*' --rerun -Pkotlin.daemon.jvmargs=-Xmx3g
git status --short -- ios/MeshUpCore/Tests/MeshUpCoreTests/Vectors
