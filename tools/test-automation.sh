#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
if [[ -n "${JAVA_HOME:-}" ]]; then export PATH="$JAVA_HOME/bin:$PATH"; fi
if ! command -v javac >/dev/null; then
 task_jdk="$HOME/.local/share/JetBrains/Toolbox/apps/android-studio/jbr"
 if [[ -x "$task_jdk/bin/javac" ]]; then export PATH="$task_jdk/bin:$PATH"; fi
fi
json_jar=$(./tools/json-jar.sh)
mkdir -p build/automation-tests
javac --release 8 -cp "$json_jar" -d build/automation-tests app/src/main/java/net/coolhome/companion/{QuecReadClient,QuecAutomationClient,QuecSceneClient,SceneDraft,AutomationActionPolicy,AutomationRepository}.java app/src/testOffline/java/net/coolhome/companion/AutomationOfflineTest.java
java -cp "build/automation-tests:$json_jar" net.coolhome.companion.AutomationOfflineTest
