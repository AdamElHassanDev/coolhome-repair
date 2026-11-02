#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
if [[ -z "${JAVA_HOME:-}" && -x "$HOME/.local/share/JetBrains/Toolbox/apps/android-studio/jbr/bin/javac" ]]; then
 export JAVA_HOME="$HOME/.local/share/JetBrains/Toolbox/apps/android-studio/jbr"
fi
./gradlew :app:assembleDebug :app:assembleDebugAndroidTest :app:lintDebug
./tools/test-core.sh
mkdir -p deliverables
cp app/build/outputs/apk/debug/app-debug.apk deliverables/coolhome-repair.apk
cp app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk deliverables/coolhome-repair-tests.apk
