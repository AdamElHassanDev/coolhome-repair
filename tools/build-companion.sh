#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
if [[ -z "${JAVA_HOME:-}" && -x "$HOME/.local/share/JetBrains/Toolbox/apps/android-studio/jbr/bin/javac" ]]; then
 export JAVA_HOME="$HOME/.local/share/JetBrains/Toolbox/apps/android-studio/jbr"
fi
./gradlew :app:assembleRelease :app:assembleDebugAndroidTest :app:lintDebug
./tools/test-core.sh
./tools/test-model.sh
./tools/test-automation.sh
mkdir -p deliverables
# Release: minified, no debug-only demo mode; signed with the same key as earlier builds so it updates in place.
cp app/build/outputs/apk/release/app-release.apk deliverables/coolhome-repair.apk
cp app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk deliverables/coolhome-repair-tests.apk
