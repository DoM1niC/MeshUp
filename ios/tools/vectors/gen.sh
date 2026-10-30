#!/bin/sh
# Erzeugt ios/MeshUpCore/Tests/MeshUpCoreTests/Vectors/kotlin-extra.json aus den Klassen der Android-App.
# Braucht ein JDK (z. B. das von Android Studio) und das Android-SDK; baut vorher die Klassen der App.
set -e
cd "$(dirname "$0")/../../.."
: "${JAVA_HOME:=/Applications/Android Studio.app/Contents/jbr/Contents/Home}"
: "${ANDROID_HOME:=$HOME/Library/Android/sdk}"
export JAVA_HOME ANDROID_HOME
./gradlew -q :app:bundleDebugClassesToRuntimeJar :app:processDebugResources
G="$HOME/.gradle/caches/modules-2/files-2.1"
jar() { find "$G/$1" -name "$2" | grep -v sources | head -1; }
CP="app/build/intermediates/runtime_app_classes_jar/debug/bundleDebugClassesToRuntimeJar/classes.jar"
CP="$CP:app/build/intermediates/compile_and_runtime_r_class_jar/debug/processDebugResources/R.jar"
CP="$CP:$(jar org.jetbrains.kotlinx/kotlinx-serialization-cbor-jvm 'kotlinx-serialization-cbor-jvm-*.jar')"
CP="$CP:$(jar org.jetbrains.kotlinx/kotlinx-serialization-core-jvm 'kotlinx-serialization-core-jvm-*.jar')"
CP="$CP:$(jar org.jetbrains.kotlin/kotlin-stdlib 'kotlin-stdlib-2*.jar')"
CP="$CP:$(jar org.bouncycastle/bcprov-jdk18on 'bcprov-jdk18on-*.jar')"
OUT=$(mktemp -d)
"$JAVA_HOME/bin/javac" -cp "$CP" -d "$OUT" ios/tools/vectors/Gen.java
"$JAVA_HOME/bin/java" -cp "$CP:$OUT" Gen > ios/MeshUpCore/Tests/MeshUpCoreTests/Vectors/kotlin-extra.json
rm -rf "$OUT"
echo "ios/MeshUpCore/Tests/MeshUpCoreTests/Vectors/kotlin-extra.json geschrieben"
