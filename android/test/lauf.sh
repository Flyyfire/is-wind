#!/bin/bash
# lauf.sh <test.apk> <ergebnisordner>: im laufenden Emulator installieren und prüfen
mkdir -p "$2" /tmp/pw; O="$(realpath "$2")"; H="$(realpath "$(dirname "$0")")"
adb root; sleep 3; adb wait-for-device; adb uninstall de.iswind.app; adb install "$1" || exit 1
cd /tmp/pw; [ -d node_modules/playwright ] || { npm init -y >/dev/null; PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD=1 npm i playwright >/dev/null; }
cp "$H/pruefe.mjs" . && timeout 1100 node pruefe.mjs "$O" 2>&1 | tee "$O/lauf.txt"
