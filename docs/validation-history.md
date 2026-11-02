# Verification record

Date: 2026-11-02. Test device: ADB-connected Samsung SM-A057F. This is explicitly not the user's Coolhome-control phone.

## Automated

`tools/test-core.sh`: 33 passing JVM regression scenarios. See `core/build/test-results.txt` and `core/src/test/java/net/coolhome/core/StateStoreTest.java`. Covers reported/cached state separation, independent connectivity, invalid values, capability checks, ordering/session generations, pending/confirmed/failed/superseded/timeout commands, stale values, multiple devices, lifecycle/single-flight/backoff sync policy. No actual vendor/cloud/device data used.

`:app:assembleDebug`: built using Gradle 8.14.3, Android plugin 8.13.2, Android Studio JBR, SDK36. Companion is a native Android app without third-party UI dependencies.

Personal restored vendor build: Apktool decode/merge/build; zipalign; apksigner verify. Original latest vendor signer SHA256: `aaa51493eca15246aba88b1ef7b75bbc15eb3e44521adb99b39e5386fd921fe8`. V1.2.5 package/version verified with aapt. Our restored app uses a new personal signer and package.

## Hardware/account limits

No Coolhome account credentials or authorized session, AC product keys or models, device firmware or AC network connection were available. Consequently no authenticated discovery, state refresh, online/offline device transition, room temperature, command execution, scene backend operation, existing automation backup, energy telemetry or gear control was validated. No firmware changes, pairing resets or live rule mutations were attempted.

The companion read adapter is based on APK-observed endpoints; network availability, tenant permissions and envelope compatibility require account validation. UI startup and built-in tests do not validate cloud/backend execution. The vendor restoration only enables UI routes; it does not correct the vendor's underlying cache/state implementation.

## Acceptance status

| Area | Status |
|---|---|
| Separate app identities / preserve official storage | Implemented |
| Latest historical Android comparison | V1.2.0, V1.2.4, V1.2.5 obtained; latest code/assets inspected |
| Scenes/Statistics navigation | Config re-enabled, startup blocked by Play verification |
| New state engine | Implemented/tested independently; no live transport integration |
| Read-only device/schema/rule inspector and export | Implemented; authenticated cloud validation pending |
| Standard live AC controls | Vendor implementation retained in restored clone; unverified |
| Reliable live state and command acknowledgement | Not delivered; requires feedback transport integration |
| Automation CRUD | Vendor SDK/UI retained; authenticated verification pending; no live mutations |
| Safe automatic complete automation backup | Not implemented; manual paged captures/details supported |
| Gear Control and advanced control changes | Not enabled; actual model/API/feedback mapping required |
| Local automation / restart-safe background scheduler | Not implemented |
| Hardware end-to-end tests | Not performed |

## Actual startup findings

The restored clone installs, but cannot reach login: after the Android compatibility warning, Google Play verification displays “Something went wrong” and asks to check Play. The downloaded unmodified V1.2.4 also installs but redirects to Google Play with “Get this app from Play.” APK includes com.pairip.licensecheck. This establishes a Play distribution/licensing obstacle; the exact clone-specific failure cause is not proven. No licensing/signature/integrity check was removed or bypassed. **The restored APK is an experimental failed-startup artifact, not a usable controller.**

Companion installs and its Home UI renders on the Samsung phone. Its instrumented mock tests run on that phone; these are not device/cloud integration tests.

## Official Play verification

Using the authorized test phone, the unmodified historical app's “Get app” flow opened its Play listing. Updating through Play installed **V1.2.5 (12871)** with installerPackageName `com.android.vending`. This confirms the latest delivered version on this test phone. The user's AC-control phone's installed version remains unknown. This normal Play flow did not involve bypassing any verification.

Final companion build and Android lint passed. Lint has only warnings (English-only status strings, Gradle update availability and backup configuration); no errors. Core regression count is 33. Final instrumentation results are attached separately in deliverables/.

## Independent repair build 0.2.0

Installed `deliverables/coolhome-repair.apk`, package net.coolhome.companion, on Samsung test phone. LoginActivity renders its familiar Coolhome-style fields, eye toggle, country selector and consent. This is independently reconstructed UI, not exact vendor UI retention. ControllerActivity provides classic four-tab navigation and read-only discovery. It does not provide live control or complete automation editors.

18 instrumentation tests passed on the physical phone: 7 mocked normal-authentication tests plus 11 read API tests. These include an independent cryptographic test vector, exact login route/form encoding, false-success rejection, redirect/oversize/cancel handling. No real credentials were submitted. 33 state engine tests passed independently. Lint/build passed. The pre-login UI was verified through UIAutomator. Device integration and actual account login remain unverified. The earlier state-lab smoke tested the diagnostic activity with simulated data only.

## User-triggered login attempt

While the independent login screen was open, a user-triggered attempt returned vendor code 5586. Vendor bundled strings map this to wrong email/password with four attempts remaining. No successful session or device discovery occurred. The agent did not read, log, persist or retry the entered password. Mock-test success therefore does not establish successful live authentication. Original digest/encryption/Base64/form/signature implementations were rechecked against the APK; they match the implemented protocol, but the actual rejection cause remains unresolved. The client now shows the vendor retry allowance for codes 5583–5586; no automatic retries are performed.

A later fast live-UI run failed while the phone's keyguard obscured the app. It was a test-environment failure: a normal non-secure keyguard dismissal and test-only keep-screen-on handling were added. Secure locks are never bypassed; the opt-in test now explicitly requires a secure phone to be unlocked. Subsequent live smoke checks passed. A separate102.9-second read-only observation passed, including target freshness while partial room events continued.
