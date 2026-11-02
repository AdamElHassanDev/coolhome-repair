# Final verification — 2026-11-02

## Test environment

Authorized Samsung SM-A057F, Android15, ADB. Current official app verified from Play as V1.2.5 /12871 (`com.android.vending` installer). Independent repair package `net.coolhome.companion`, version0.4.0. One actual account-bound `pe12je` Wall Split was discovered. The physical marketing model number remains unknown.

## Automated checks

| Check | Result / scope |
|---|---|
| JVM state reducer |33 tests plus5 target-intent regression scenarios passed: cache/confirmed/pending separation, field validation, revisions/sessions, supersession, timeout, multiple devices, lifecycle/backoff, rapid relative target taps and intermediate feedback |
| JVM model adapter |15 tests passed: TSL types/ranges, unit bounds, malformed/null values, enums, candidate gating |
| JVM automation/scene integration |109 assertions passed: pagination, complete/partial backups, consistency, typed action mapping, cloned-ID safety, payloads, confirmation prerequisites and constraints |
| Android instrumentation default |61 methods passed.59 are synthetic; guarded live device and visual-gallery methods do no work by default |
| Explicit live read-only Android UI test |Passed on actual account/device; confirms responding state, valid room/target and last-confirmed timestamp. Final100-second observation also checks an unchanged target stays available despite partial temperature events |
| Android build/lint |Build passed; lint0errors. Warnings mainly English-only strings, original asset placement/dynamic resources, dependency update notices and intentional synchronous durable preference clearing |
| Source archive rebuild |Fresh archive extracted outside the workspace, public OEM configuration imported from the official APK, and all33 Android build tasks completed successfully |

Reports: `deliverables/*-results.txt`. Standard mock tests do not use account credentials or change any device/cloud rule. The isolated session-vault tests use a separate namespace and cannot overwrite the actual account token.

## Actual AC observations

Authenticated MQTT3.1.1 over verified TLS WebSocket `iot-mqtt.elboni.net:8443/ws/v2` accepted CONNECT and SUBSCRIBE. Explicit READ-ATTR generated SENDACK followed by MATTR READRESP with matching read ID and actual property values. Unsolicited MATTR room-temperature reports also arrived. SENDACK was deliberately excluded from authoritative property state.

Target19°C was briefly set to19.5°C through the installed controller, confirmed from device feedback, then restored to19°C and confirmed again. Power stayed off. Room readings updated around22–22.5°C. A prior identical-target submission was accepted by the server but was not misrepresented as proof of a changed setting.

The final installed build also passed a rapid-command UI test: three rapid+ taps changed19→20.5°C, confirmed from device feedback; three rapid− taps restored19°C and were confirmed again. Power stayed off throughout. The target-intent reducer keeps the latest requested target across intermediate reports, preventing a delayed earlier response from changing the meaning of the next relative tap.

The read-only UI test also runs from the app’s encrypted persisted session after APK reinstall, demonstrating that an update/restart did not require saving or re-entering the password.

## Connectivity test

`tools/probe-network-ui.py` temporarily disabled only the authorized test phone’s Wi-Fi (initially enabled). Controls were disabled and the UI said cloud unavailable; it did not falsely report the AC offline. Wi-Fi was restored in a finally block. The app automatically reconnected and received fresh AC feedback. Separate physical AC mains/Wi-Fi-module offline/recovery was not tested; reducer tests cover those events.

Foreground subscriptions close on background, reconnect/resume refreshes the state, and partial room reports cannot suppress the periodic full-control-property refresh. Reads are correlated and expire; setting commands are not automatically retried or cached for offline execution.

## Existing configurations preserved

Family-scoped lists returned two enabled automations. Both full details were backed up and compared equal on readback after device tests:

* Summer Morning:08:00 every day, originalUTC+03:00, Cool19°C/high fan/power on and original other flags.
* Summer Evening:18:00 every day, originalUTC+03:00, Cool24°C/high fan/power on and original other flags.

No existing rule was changed, disabled, deleted or executed. Time zones were not automatically changed. `deliverables/Coolhome-configuration-backup.json` is the app-generated complete backup for the returned family:2automation details,0manual scenes, including verification reads. Separate cron jobs/cloud sleep profiles are outside that backup scope.

## Live scene CRUD

Only a new uniquely named temporary **manual scene**, with no trigger and a single existing-target19°C action, was used. It was never executed. Creation returned200, detail identity was checked, renaming returned200 and was read back, deletion returned200 and absence was confirmed. Original automation configurations remained unchanged.

An initial overly long test name returned5993 (“scene name cannot exceed20characters”) without creating a scene. The client/editor now enforce the observed20-character backend limit. New automation action-row IDs are stripped while TSL property IDs remain preserved, preventing a copied template from reusing existing database row identities.

Automation mutation endpoints and scene execution are mock-tested only. Their UI requires explicit per-operation confirmation, a fresh durable before-state backup, stale-configuration checks and backend readback. Server scene-execution acceptance is not shown as confirmed hardware execution.

## Constraints / unvalidated acceptance criteria

Not physically exercised: power cycles, every mode/fan/airflow/Eco/Quiet/Sleep/display setting, multiple real ACs, real AC offline/recovery, long-term firmware behavior, account expiration recovery and every legacy schedule type. No firmware, safety protection, maintenance/inspection mode or undocumented raw command was changed.

Not implemented: local/background automation execution, full visual multi-condition builder, dedicated legacy cron/countdown/cloud-sleep-curve editors, refresh-token renewal and Fahrenheit target edits. Gear Control, watts/compressor telemetry, outdoor/humidity measurements and working energy metering remain unverified/unavailable through the actual product interface. Other product keys are read-only pending a verified profile. See `RESULTS.md` for the complete capability matrix.

Historical failed restoration and early unauthenticated work are retained in `validation-history.md`; they are not the final delivery status.

### Supplemental scheduling check

The actual product panel’s v2 timer-list route returned0timers, and its sleep-curve-list route returned an empty list. Their successful raw responses were appended to the backup under `supplementalDeviceScheduleDiscovery`, separate from the app-generated automation/scene completeness flag. Family-scoped device listing also returned the same one device. No further legacy/sleep configuration was found for this account/device. Dedicated editors remain outside the implemented scope.

One subsequent fast live smoke attempt was obscured by the phone’s keyguard. The test harness now wakes the device, dismisses only an unsecured keyguard, and keeps the test activity awake; a secure locked phone must be manually unlocked. A subsequent fast live smoke passed on the final controller. This was not treated as a device-state failure or bypassed with credentials.

## Interface refresh validation (0.4.0)

All production activities and shared dialogs were restyled. The optional read-only gallery successfully opened and captured19 pages/dialogs, including the empty login preview, all four primary tabs, all diagnostic tabs, both routine lists, routine details, automation and scene editors, the live AC controller, mode/fan pickers, More and advanced capability details. No save/run/delete/toggle/control action was submitted. Screenshots were visually inspected, then account row sizing, AC image scaling and dialog button spacing were corrected. The final gallery was rerun.

The standard Android suite passed61 methods (59 synthetic and2 default opt-out methods). A separately enabled live read-only check passed after the refresh. Android build and lint passed with0errors; existing warnings remain. No device protocol, control payload or core state code changed. See `ui-refresh.md`, `deliverables/ui-gallery-results.txt` and `deliverables/ui-build-results.txt`.

An8-page anonymized Philips engineering report is available at `output/pdf/Philips-Coolhome-Technical-Report.pdf`. Its functional test section explicitly records the earlier0.3lineage; it does not re-label those bounded hardware tests as all-controls validation or official-app runtime reproduction. All8PDF pages were rendered and visually checked.
