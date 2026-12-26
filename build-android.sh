#!/bin/sh
# Builds dist/StreamBoxAudio.apk (needs JDK 17 and the Android SDK via ANDROID_HOME)
set -e
cd "$(dirname "$0")/android"
chmod +x gradlew
./gradlew assembleDebug
mkdir -p ../dist
cp app/build/outputs/apk/debug/app-debug.apk ../dist/StreamBoxAudio.apk
echo "Done: dist/StreamBoxAudio.apk"
