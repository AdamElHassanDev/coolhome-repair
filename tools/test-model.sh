#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
if [[ -n "${JAVA_HOME:-}" ]]; then export PATH="$JAVA_HOME/bin:$PATH"; fi
if ! command -v javac >/dev/null; then
  task_jdk="$HOME/.local/share/JetBrains/Toolbox/apps/android-studio/jbr"
  if [[ -x "$task_jdk/bin/javac" ]]; then export PATH="$task_jdk/bin:$PATH"; fi
fi
task_json="${MODEL_JSON_JAR:-}"
if [[ -z "$task_json" ]]; then task_json=$(find "$HOME/.gradle/caches/modules-2/files-2.1/org.json/json" -name '*.jar' -type f | head -1); fi
if [[ ! -f "$task_json" ]]; then echo 'Set MODEL_JSON_JAR to an org.json jar (tested with 20180813).' >&2; exit 1; fi
mkdir -p core/build/model-test-classes
javac --release 8 -cp "$task_json" -d core/build/model-test-classes core/src/main/java/net/coolhome/core/Capability.java app/src/main/java/net/coolhome/companion/ModelProfile.java app/src/test/java/net/coolhome/companion/ModelProfileTest.java
java -cp "core/build/model-test-classes:$task_json" net.coolhome.companion.ModelProfileTest
