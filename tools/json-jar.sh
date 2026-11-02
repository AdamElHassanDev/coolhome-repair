#!/usr/bin/env bash
# Locked JVM-only JSON dependency for offline tests. Android uses its platform JSON implementation.
set -euo pipefail
cd "$(dirname "$0")/.."
if [[ -n "${JSON_JAR:-}" ]]; then test -f "$JSON_JAR"; printf '%s\n' "$JSON_JAR"; exit; fi
jar_path=$(find "$HOME/.gradle/caches/modules-2/files-2.1/org.json/json/20180813" -name 'json-20180813.jar' -print -quit 2>/dev/null || true)
if [[ -z "$jar_path" ]]; then
 jar_path="$PWD/build/test-dependencies/json-20180813.jar"
 if [[ ! -f "$jar_path" ]]; then
  mkdir -p "$(dirname "$jar_path")"
  curl --fail --silent --show-error --location --proto '=https' https://repo.maven.apache.org/maven2/org/json/json/20180813/json-20180813.jar -o "$jar_path"
 fi
fi
printf '%s  %s\n' '518080049ba83181914419d11a25d9bc9833a2d729b6a6e7469fa52851356da8' "$jar_path" | sha256sum --check --status
printf '%s\n' "$jar_path"
