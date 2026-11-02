# Coolhome Repair — personal Android build 0.4.0

An independently implemented controller for the authorized Philips Coolhome account and its `pe12je` Wall Split product. The installed app is **Coolhome Repair**, package `net.coolhome.companion`. The official `com.philipsch.androidpr` application stays separate.

The app retains the classic white/teal Coolhome dial, original control icons, device cards and Home Page / Scene / Statistics / Me navigation. It is a reconstruction, **not a byte-for-byte copy of every vendor screen**, and cannot retain the official signing identity. A vendor-APK restoration was attempted but blocked by its Google Play licensing checks; none of those checks was bypassed.

## Interface refresh

Version 0.4.0 restyles every page, editor and dialog with a consistent Coolhome palette, compact dial, rounded cards and clearer navigation. See [page coverage and visual review](docs/ui-refresh.md).

## Working functionality

* Genuine MQTT-v2 device feedback, separate cloud/network/device connectivity, validated room and target temperatures, last-confirmed timestamps, pending requests and explicit errors.
* Reported state, cached state and requested settings are separate. Server acceptance and SENDACK do not prove execution. Retained/stale/out-of-order/wrong-device responses cannot become fresh state.
* Supported model controls: power, Celsius target 16–31 in 0.5° steps, vendor-declared modes/fan presets, vertical/horizontal airflow, Eco, Turbo, Quiet, simple Sleep and display. Writes require current device feedback; optional controls require advertised schema plus a genuine property response. Not every control has been physically exercised.
* Serialized/coalesced commands, no offline command caching, no automatic setting retries, bounded read timeouts, foreground subscriptions, reconnect refresh and Android network monitoring. Full reads periodically refresh unchanged control properties even while partial room-temperature events arrive.
* Family-scoped cloud automation and scene listing, full configuration inspection/backups, template-based creation, editing, enable/disable/delete, and explicitly confirmed scene execution requests. Every configuration change requires a concrete confirmation, durable private before-state backup and backend readback. Unverified maintenance/diagnostic writes are blocked.
* Encrypted access-token persistence using Android Keystore AES/GCM. Passwords are not saved. Normal account authentication uses verified HTTPS and the APK-observed protocol.

## Actual verification

The app was installed and signed in on the authorized Samsung SM-A057F. Live device reads and unsolicited room-temperature reports work. Target **19 → 19.5 → 19°C** was confirmed through the actual AC feedback path while power remained off. The original target was restored. Phone Wi-Fi loss disabled controls without falsely declaring the AC offline; Wi-Fi restoration automatically recovered device feedback.

The final build also passed three rapid temperature-up taps (19→20.5°C) followed by three rapid down taps (20.5→19°C), with both results confirmed by AC feedback and power remaining off.

Two existing enabled cloud rules, **Summer Morning** and **Summer Evening**, were recovered and backed up. Their configurations were re-read and remained unchanged. A newly created temporary **manual scene** was created, read, renamed, read again and deleted, with absence confirmed; it was never executed. No existing automation was modified, disabled, deleted or executed.

See [results and capability matrix](docs/RESULTS.md), [verification](docs/validation.md), and the machine-readable test logs in `deliverables/`.

## Important limits

* **Gear Control is not unlocked.** No gear property/command exists in this account’s current product TSL or actual panel. Support on the physical AC remains unverified; another Philips model’s advertising is not sufficient evidence.
* Live watts, compressor frequency, humidity/outdoor-temperature measurements and functioning kWh metering were not established. Shared-schema zero defaults are not shown as genuine energy measurements. Statistics therefore does not fabricate charts.
* Cloud sleep-curve editing, separate legacy cron-job/countdown editing, a local/background automation engine and a full visual multi-condition builder are not implemented. Existing opaque conditions/actions are preserved; advanced JSON editing is constrained to supported actions.
* Creation uses existing verified device-action templates. Group/delay/nested-scene conversions are rejected. Scene configuration CRUD was live-tested only on our temporary record; existing automation mutations and scene execution were tested with mocks only.
* The physical marketing model number is not reported. Other product keys remain read-only until a matching control profile is verified. Fahrenheit target edits are not enabled. Only the Celsius target change, not every mode or advanced setting, was hardware-tested.
* Access tokens persist encrypted, but refresh-token renewal is not implemented. Sign out and sign in again if the cloud expires the session.
* This is a personal debug-signed build, not a Play release. APK-analysis/layout assets remain proprietary vendor material; redistribution rights have not been established.

## Build

Requirements: JDK 17–21, Android SDK platform/build-tools 36, Python 3, curl; internet for initial Gradle dependencies. Tested with Android Studio’s bundled JBR, Gradle 8.14.3 and Android plugin 8.13.2. Minimum Android version: 8.0 (API 26); tested device runs Android 15.

```bash
export JAVA_HOME=/path/to/android-studio/jbr
export ANDROID_HOME="$HOME/Android/Sdk"
printf 'sdk.dir=%s\n' "$ANDROID_HOME" > local.properties
# Local workspace already has this config. Fresh source archives require importing it:
./tools/import-oem-config.sh
./tools/build-companion.sh
adb install --no-incremental -r deliverables/coolhome-repair.apk
```

`import-oem-config.sh` pulls only the installed official app’s public base APK from an authorized ADB phone and extracts its client/OEM configuration. It does not access official private storage or sessions. Alternatively run `tools/extract-auth-config.py /path/to/original.apk`. Generated `app/src/main/assets/quec-auth.properties` contains OEM client configuration, not user account credentials; it is excluded from source archives and version control. The local APK includes it to perform normal authentication against the fixed HTTPS Elboni endpoint. Signing keys are not shipped in the source archive; retain your local key for compatible updates.

Source: `app/src/main/java/net/coolhome/companion/`; dependency-free state engine: `core/src/`. Code is formatted with google-java-format. `coolhome-source.zip` includes source, resources, Gradle wrapper, tests, scripts and reports, excluding private account snapshots, APK research binaries, local client configuration and signing keys.

## Tests

```bash
./tools/test-core.sh
./tools/test-model.sh
./tools/test-automation.sh
./gradlew :app:assembleDebug :app:assembleDebugAndroidTest :app:lintDebug
adb install --no-incremental -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell am instrument -w net.coolhome.companion.test/android.test.InstrumentationTestRunner
# Explicit read-only live test; requires a previously signed-in test app:
adb shell am instrument -w -e instrumentation.allowLive true \
  -e class net.coolhome.companion.LiveDeviceUiTest \
  net.coolhome.companion.test/android.test.InstrumentationTestRunner
```

The default Android suite includes two guarded methods (live-device and visual-gallery) which perform no live work without their explicit flags. Offline JSON tests resolve a checksum-pinned JVM-only library using `tools/json-jar.sh`; Android uses its platform JSON implementation. Never run live mutation probes against existing rules. The development probe scripts use getpass and private local snapshots; their cloud session tokens stay in process memory.

## Reports and backup

* [Results / capability matrix](docs/RESULTS.md)
* [Architecture and historical APK comparison](docs/apk-analysis.md)
* [State engine](docs/state-architecture.md), [feedback validation](docs/device-feedback.md), [protocol](docs/protocol-feedback.md)
* [Automation safety and backend verification](docs/automation-architecture.md)
* [Session security](docs/session-security.md), [feature research and primary citations](docs/capabilities-research.md)
* [Final test record and limits](docs/validation.md)
* `deliverables/Coolhome-configuration-backup.json` contains the complete accessible automation/scene backup for the returned family. It is private account configuration, not an account-token export. Separate cron jobs/sleep profiles are outside that backup’s scope.

Supplemental read-only discovery also checked the actual panel’s newer timer endpoint and sleep-profile endpoint: both returned0items for this AC. Those successful responses are appended to the backup separately from the app-generated automation/scene snapshot. Registration, pairing and password recovery remain available through the official app; the repair build uses an existing account and its bound devices.
