#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
if [[ -n "${JAVA_HOME:-}" ]]; then export PATH="$JAVA_HOME/bin:$PATH"; fi
if ! command -v javac >/dev/null; then
  task_jdk="$HOME/.local/share/JetBrains/Toolbox/apps/android-studio/jbr"
  if [[ -x "$task_jdk/bin/javac" ]]; then export PATH="$task_jdk/bin:$PATH"; fi
fi
mkdir -p core/build/test-classes
javac --release 8 -d core/build/test-classes $(find core/src/main/java core/src/test/java -name '*.java')
java -cp core/build/test-classes net.coolhome.core.StateStoreTest
java -cp core/build/test-classes net.coolhome.core.TargetTemperatureIntentTest
