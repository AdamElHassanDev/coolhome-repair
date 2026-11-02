#!/usr/bin/env bash
# Imports public APK client configuration; never accesses official app private storage or sessions.
set -euo pipefail
cd "$(dirname "$0")/.."
mkdir -p research/apks
base_apk=$(adb shell pm path com.philipsch.androidpr | tr -d '\r' | sed -n 's/^package://p' | awk '/\/base.apk$/ { print; exit }')
if [[ -z "$base_apk" ]]; then echo 'Install official Philips Coolhome through Play on an authorized ADB phone first.' >&2; exit 1; fi
adb pull "$base_apk" research/apks/current-official.apk
python3 tools/extract-auth-config.py research/apks/current-official.apk
