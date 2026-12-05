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
javac --release 8 -cp "$json_jar" -d build/automation-tests app/src/main/java/net/coolhome/companion/{TokenSource,QuecReadClient,QuecAutomationClient,QuecSceneClient,SceneDraft,AutomationActionPolicy,AutomationRepository}.java app/src/testOffline/java/net/coolhome/companion/AutomationOfflineTest.java
java -cp "build/automation-tests:$json_jar" net.coolhome.companion.AutomationOfflineTest
# Routine mutation pipeline (backup → guard → single send → readback). SessionHolder needs android.jar to compile only.
android_jar=$(ls -d "${ANDROID_HOME:-$HOME/Android/Sdk}"/platforms/android-*/android.jar 2>/dev/null | sort -V | tail -1)
mkdir -p build/routine-tests
javac --release 17 -nowarn -cp "$json_jar:$android_jar" -d build/routine-tests app/src/main/java/net/coolhome/companion/{RoutineOperations,AutomationRepository,AutomationActionPolicy,SceneDraft,SessionHolder,SessionVault,QuecAuthClient,TokenSource,QuecReadClient}.java app/src/testOffline/java/net/coolhome/companion/RoutineOperationsOfflineTest.java
java -cp "build/routine-tests:$json_jar" net.coolhome.companion.RoutineOperationsOfflineTest
# Scenes and automations built from scratch: request bodies (official app V1.2.5 shapes), AC rules, template-less pipeline.
javac --release 17 -nowarn -cp "$json_jar:$android_jar" -d build/routine-tests app/src/main/java/net/coolhome/companion/{RoutineOperations,AutomationRepository,AutomationActionPolicy,SceneDraft,SessionHolder,SessionVault,QuecAuthClient,TokenSource,QuecReadClient,QuecAutomationClient,QuecSceneClient}.java app/src/testOffline/java/net/coolhome/companion/RoutineCreateOfflineTest.java
java -cp "build/routine-tests:$json_jar" net.coolhome.companion.RoutineCreateOfflineTest
# Engine features: delays, device groups, official resets, "is not", active hours, default name, test runs, run history.
javac --release 17 -nowarn -cp "$json_jar:$android_jar" -d build/routine-tests app/src/main/java/net/coolhome/companion/{RoutineOperations,AutomationRepository,AutomationActionPolicy,SceneDraft,SessionHolder,SessionVault,QuecAuthClient,TokenSource,QuecReadClient,QuecAutomationClient,QuecSceneClient}.java app/src/testOffline/java/net/coolhome/companion/RoutineEngineOfflineTest.java
java -cp "build/routine-tests:$json_jar" net.coolhome.companion.RoutineEngineOfflineTest
# Device rename request shape (matches the official app).
javac --release 17 -nowarn -cp "$json_jar" -d build/routine-tests app/src/main/java/net/coolhome/companion/{TokenSource,QuecDeviceClient}.java app/src/testOffline/java/net/coolhome/companion/DeviceRenameOfflineTest.java
java -cp "build/routine-tests:$json_jar" net.coolhome.companion.DeviceRenameOfflineTest
# Session renewal: refresh request shape and 5032 handling (matches the official app V1.2.5).
javac --release 17 -nowarn -cp "$json_jar:$android_jar" -d build/routine-tests app/src/main/java/net/coolhome/companion/{TokenSource,QuecAuthClient,QuecReadClient}.java app/src/testOffline/java/net/coolhome/companion/SessionRefreshOfflineTest.java
java -cp "build/routine-tests:$json_jar" net.coolhome.companion.SessionRefreshOfflineTest
okhttp_cp=$( { find "$HOME/.gradle/caches/modules-2/files-2.1/com.squareup.okhttp3/okhttp" -name "okhttp-4.*.jar" ! -name "*sources*" | sort | tail -n 1; find "$HOME/.gradle/caches/modules-2/files-2.1/com.squareup.okio/okio-jvm" -name "okio-jvm-*.jar" ! -name "*sources*" | sort -V | tail -n 1; find "$HOME/.gradle/caches/modules-2/files-2.1/org.jetbrains.kotlin/kotlin-stdlib" -name "kotlin-stdlib-2.*.jar" ! -name "*sources*" | sort -V | tail -n 1; } | paste -sd: -)
javac --release 17 -nowarn -cp "$json_jar:$okhttp_cp" -d build/routine-tests core/src/main/java/net/coolhome/core/Capability.java app/src/main/java/net/coolhome/companion/{TokenSource,QuecPaas,QuecTimerClient,QuecSleepClient,PanelBodies,ModelProfile,DeviceFeedback}.java app/src/testOffline/java/net/coolhome/companion/PanelSchedulesOfflineTest.java
java -cp "build/routine-tests:$json_jar:$okhttp_cp" net.coolhome.companion.PanelSchedulesOfflineTest
javac --release 17 -nowarn -cp "$json_jar:$android_jar:$okhttp_cp" -d build/routine-tests app/src/main/java/net/coolhome/companion/{TokenSource,QuecAuthClient,QuecAccountClient}.java app/src/testOffline/java/net/coolhome/companion/AccountOfflineTest.java
java -cp "build/routine-tests:$json_jar:$okhttp_cp" net.coolhome.companion.AccountOfflineTest
# Homes, rooms, sharing, removal, messages, offline reminder and run logs (official app V1.2.5 request shapes).
javac --release 17 -nowarn -cp "$json_jar:$okhttp_cp" -d build/routine-tests app/src/main/java/net/coolhome/companion/{TokenSource,QuecPaas,QuecHttp,QuecDeviceClient,QuecHomeClient}.java app/src/testOffline/java/net/coolhome/companion/HouseholdOfflineTest.java
java -cp "build/routine-tests:$json_jar:$okhttp_cp" net.coolhome.companion.HouseholdOfflineTest
javac --release 17 -nowarn -cp "$json_jar" -d build/routine-tests app/src/main/java/net/coolhome/companion/pairing/QuecBleCodec.java app/src/testOffline/java/net/coolhome/companion/BlePairingOfflineTest.java
java -cp "build/routine-tests:$json_jar" net.coolhome.companion.BlePairingOfflineTest
# QR encoder for share codes: ISO 18004 vectors and an independent decoder.
javac --release 17 -nowarn -d build/routine-tests app/src/main/java/net/coolhome/companion/QrCode.java app/src/testOffline/java/net/coolhome/companion/QrCodeOfflineTest.java
java -cp build/routine-tests net.coolhome.companion.QrCodeOfflineTest
# QR decoder for scanning share codes: rendered camera-like images, Reed–Solomon, all modes.
javac --release 17 -nowarn -d build/routine-tests app/src/main/java/net/coolhome/companion/{QrCode,QrDecoder}.java app/src/testOffline/java/net/coolhome/companion/QrDecoderOfflineTest.java
java -cp build/routine-tests net.coolhome.companion.QrDecoderOfflineTest
