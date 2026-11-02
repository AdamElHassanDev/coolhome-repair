# Coolhome APK investigation and personal UI restoration

Investigation date: 2026-11-02. Hardware/account validation: **not performed**. The connected Samsung test phone does not contain the user's installed Coolhome application. No existing automation was accessed, modified, disabled, or deleted.

## Artifacts and provenance

Public APKPure downloads were obtained for Android V1.2.0, V1.2.4 and V1.2.5. Each XAPK is retained under `research/apks/`. APKCombo's domain did not resolve from this environment, despite historical indexed listings being accessible through search. APKPure supplied the reachable alternative.

- [APKPure version history](https://apkpure.net/philips-coolhome/com.philipsch.androidpr/versions): lists V1.2.5 (12871), V1.2.4 (12870), V1.2.3 (12869), V1.2.1 (12868), V1.2.0 (12816), V1.1.0 (11816), V1.0.0 (10813).
- Actual latest downloaded base manifest: package `com.philipsch.androidpr`, versionName `V1.2.5`, versionCode `12871`, minSdk 24, targetSdk 36. This establishes the downloaded artifact's identity, not that every region/account is offered that version by Play.
- Latest base signing certificate SHA-256: `aaa51493eca15246aba88b1ef7b75bbc15eb3e44521adb99b39e5386fd921fe8`. SHA-1 `5c77ab5541bac0825a0895f10bb142fa583bcabc` matches the public mirror's certificate listing. Mirror provenance and matching historical certificates do not independently prove the signing key's ownership.
- [Google Play listing](https://play.google.com/store/apps/details?id=com.philipsch.androidpr) and [vendor privacy policy](https://iot.elboni.net/privacy.html) identify Elboni and describe scenes, sleep schedules, online status, firmware versions and Bluetooth/Wi-Fi provisioning. These descriptions establish intended features, not currently working APIs.

## Architecture established from the APK

This is a native Android Quectel/Quec OEM application, with Philips-specific business modules and React Native panel hosting. It is not demonstrated to be Tuya, Midea or Gree's protocol solely because the AC shares consumer features.

Evidence:

- `assets/config/enboli_app_config.yml`: Elboni API/bootstrap configuration, Quec OEM configuration, tabs, dynamically hosted panel metadata.
- `com/quectel/app/device/`, `com/quectel/sdk/iot/`, `com/quectel/sdk/scene/`, `com/quectel/sdk/automate/`: device, IoT channel, scenes and automation implementations.
- `com/philipsch/smart/rnplugin/quecrndevicemodule/`: native React Native bridge, including DPS read/write, subscriptions, WebSocket and device connection events.
- `assets/list/*-panel.zip`: bundled generic/default panels; an actual product's control panel may be fetched remotely using `appQueryProductPanel`. The bundled panels alone do not establish the commands supported by a particular AC.
- `GlobalConfig` contains HTTPS service prefixes; OEM configuration points to `https://iot-api.elboni.net` and `https://iot-bootstrap.elboni.net`. WebSocket and Bluetooth channel implementations coexist. Not every channel has been shown usable on the user's device.

The application has separately named events for device connection/online state, DPS changes, and WebSocket open/error, allowing a replacement to avoid conflating cloud reachability with device reachability.

## Historical removal: direct evidence

Diff of `assets/config/enboli_app_config.yml` from V1.2.0 and V1.2.5 shows that latest's `appTabBarConfig` comments out the entire `smart_scene` and `smart_analyze` tab definitions. The device and account tabs remain. The latest APK still contains:

- `CreateSceneActivity`, `SceneLogActivity`, `SceneLogDetailActivity`
- `PhilipschFamilySceneTabActivity`
- `EditAutoActivity`, automation effective-time and log screens
- Scene repository/service models and automation REST interfaces

This is strong evidence of a navigation/configuration removal. It is **not** evidence the backend is still enabled for the user's account. The Android public changelog says the scene/statistics sections were removed. The [official iOS history](https://apps.apple.com/ro/app/philips-coolhome/id6743380203) separately confirms removal of those two tabs in version 1.2.5; Android and iOS version dates must not be interchanged.

Scene/automation activities are non-exported in the original manifest. An ordinary companion cannot directly launch them across application boundaries. The exported MainActivity's `agoo://.../thirdpush` route and tab-position argument do not create tabs omitted from configuration. No component export or security check was changed.

## Authenticated interfaces found in code

These paths are static-code findings, **not live successful requests**. All operations require legitimate authentication and account authorization.

`TokenInterceptor` sends the raw access token as `Authorization` (no literal Bearer prefix added), plus language, a UUID request header, and app information. Login calls the OEM's email/password endpoint, encrypting the password with a per-request key derived from randomness and signing the request with its configured OEM user-domain material. A companion must use a legitimately obtained session or an authorized SDK configuration; extracting the original app's private session or bypassing signing is not an integration strategy.

| Operation | Method/path | Evidence |
|---|---|---|
| Device list | GET `/v2/binding/enduserapi/userDeviceList` | `IDevServiceImpl.queryUserDeviceListV2` |
| Product thing model | GET `/v2/binding/enduserapi/productTSL?pk=...` | `IDevServiceImpl.queryProductTSL` |
| Device reported/business attributes | GET `/v2/binding/enduserapi/getDeviceBusinessAttributes` | `IDevServiceImpl.queryBusinessAttributes`; pk, dk, optional gateway keys, codeList/type filters |
| Submit device controls | POST `/v2/binding/enduserapi/batchControlDevice` | `IDevServiceImpl.batchControlDevice`; form `json` containing BatchParam |
| Automation list | GET `/v2/cep/enduserapi/automation/list` | `IAutomationApi`; page/pageSize plus context query map |
| Automation details | GET `/v2/cep/enduserapi/automation/detail` | `automationId` plus context |
| Create/edit | POST `/v2/cep/enduserapi/automation/save`, `/edit` | JSON models |
| Enable/disable | POST `/v2/cep/enduserapi/automation/status` | form automationId/status plus context |
| Delete | DELETE `/v2/cep/enduserapi/automation/del` | automationId plus context; requires user confirmation and backup |
| Published automation abilities | GET `/v2/cep/enduserapi/automation/ability/published` | productKey/type |
| Logs | GET `/v2/cep/enduserapi/automation/log/list`, `/log/detail` | IAutomationApi |

Control BatchParam includes `data` (a JSON string generated from TSL codes), `deviceList` (objects containing `productKey`, `deviceKey`, optional gateway keys), `type`, and optional cache/data format controls. Do not substitute the query-key names pk/dk into deviceList. `Dps2HttpDataConverter` resolves numerical property IDs to product TSL codes. Exact type semantics, payload scaling, writable values and feedback need the actual model's thing model and hardware validation before writes.

The scene API supports list/details/create/edit/delete, execution, test execution, common-scene management, execution logs and automation TSL. Test execution is a real command operation and must not be used on live automations without permission.

## State reliability observations and limits

The official implementation has both cached product models and cached business attributes. `queryBusinessAttributesWithCache` can return stored attributes when network connectivity is absent, without the response itself conveying a fresh physical-device observation. `IotChannelController.writeDpsByHttp` considers API response code 200 a successful request callback; that alone does not prove that the physical AC changed state. UI callers must still await device feedback.

These are concrete architectural opportunities for stale display or optimistic success if downstream code treats all callbacks identically. They are **not established root causes** of every observed user problem. There are no device traces, authenticated response samples, actual product panels, or measured event ordering from this user's ACs. A malformed temperature decoder or firmware issue cannot yet be attributed to a specific layer. JADX sometimes mis-decompiles control flow; suspicious inverted conditions in generated Java must not be treated as confirmed source bugs without bytecode/runtime verification.

No product-specific Gear Control command was established in the bundled native classes or generic assets. Absence there is not proof of hardware absence: actual AC panels and TSL are product-specific remote resources. Candidate capabilities must remain unverified until that evidence is acquired.

## Personal restored application

`tools/build_restored.py` provides a reproducible local personal-use transformation of the latest downloaded APK:

1. Decode resources while retaining original DEX bytecode.
2. Merge the downloaded language/density resource splits and native ABI libraries into a standalone package, preserving resource IDs.
3. Uncomment only the original Scenes and Statistics tab configuration.
4. Assign separate application ID `net.coolhome.restored`, unique provider authorities and custom permission names; label it `Coolhome Restored`.
5. Rebuild, align and sign with a new local personal signing key.

The original vendor program code remains proprietary; this is a personal binary restoration, not vendor source code or a claim of redistribution rights. It does not implement the replacement's state engine inside the vendor application. It does not change TLS, certificate validation, authentication algorithms, firmware or security mechanisms. Install testing is coordinated by the main agent.

A separately signed package cannot inherit official app sessions, private storage, updates, certificate-dependent integrations, push registration, or all sharing/file-provider assumptions. It requires a fresh login and may encounter OEM/package/signature restrictions. No such restriction will be bypassed. Scenes/Statistics visibility after login and backend operations remain unverified until actually tested. Backend pagination, configuration backups and explicit confirmation are required before editing an existing rule.

### Build verification performed

The standalone restoration APK passed Android `apksigner verify` and installed successfully on the authorized Samsung SM-A057F using `adb install --no-incremental -r`. An initial install attempt exposed the original manifest's `extractNativeLibs=false` assumption about APK alignment; the rebuild sets `extractNativeLibs=true` to let Android safely extract native libraries. This packaging fix does not affect device firmware or protocol validation. All six original DEX files are byte-for-byte unchanged (SHA-256 comparison), and 23 native libraries are included. Detailed hashes are in `docs/restored-build-verification.json`. Installation proves package validity, not account/backend/device functionality.

### Runtime blocker: restored binary is not a usable login application

The main agent's launch test reached a blocking “Something went wrong” Google Play dialog before login. This exact dialog text is present in `com/pairip/licensecheck/LicenseActivity.java`, in its error-dialog path. `LicenseClient` starts that activity when license checking fails; `LicenseResponseHelper` verifies signed license responses. This establishes that the displayed blocker originates in the bundled Google Play license client, rather than a missing AC device or a failed cloud login. It does not establish the precise remote error without the corresponding signed response or detailed logs. A changed package/certificate and sideloaded installation are material compatibility differences. **The restored binary installed but could not be validated as usable.** No license check, signed response, package identity check or certificate validation was removed, intercepted or spoofed. Historical APKs containing the same license code are not a demonstrated remedy.

## Independently implemented account sign-in

`app/src/main/java/net/coolhome/companion/QuecAuthClient.java` implements ordinary OEM email/password authentication using fresh Java code and platform HTTPS/cryptography. It does not load or modify the vendor's application code, claim the vendor's Android package/certificate identity, reuse a private account session, disable license checks, or modify certificate validation. The underlying API can still reject a third-party client; that rejection must remain visible and must not be bypassed.

The protocol is established by static APK evidence:

- `IUserServiceImpl.emailPwdLogin`: POST to `/v2/enduser/enduserapi/emailPwdLogin`, with form fields `email`, `pwd`, `random`, `userDomain`, `signature`. No country field is passed in this method.
- `RandomUtil.randomLen16`: fresh 16-character alphanumeric random string.
- `Md5Utils.md5By16`: uppercase hexadecimal MD5(random), characters 8 through 23.
- `AESUtils.Encrypt` and `JceEncryptionConstants.SYMMETRIC_CIPHER_METHOD`: AES/CBC/PKCS5Padding with that ASCII 16-character key; IV is the last eight key characters followed by the first eight.
- `AESUtils.Encrypt`: Android `Base64.DEFAULT` output, including its newline wrapping and trailing LF; these exact bytes participate in the signature.
- `SHA256Util.getSHA256StrJava`: lowercase hexadecimal SHA-256 of email + encrypted-password Base64 + random + the configured OEM user-domain material.
- `LoginSuccess`: successful response code 200, then `data.accessToken.token` and optional `data.refreshToken.token`.

The newly authored client validates TLS using the Android platform defaults, disables redirects, limits connection/read duration, bounds declared and streamed response length, supports cancellation, rejects malformed sessions, and does not log or persist account credentials or response bodies. Password input remains caller-owned and should be erased by the login UI after use. Access/refresh token Strings are returned to the caller. SessionHolder now encrypts only the access token through Android Keystore AES/GCM for app-restart continuity; passwords and refresh tokens are not persisted. No refresh workflow is claimed or implemented. See session-security.md.

`tools/extract-auth-config.py` reads the public downloaded APK's unencrypted Europe OEM configuration and prepares a local, gitignored `app/src/main/assets/quec-auth.properties`. It prints no configuration values and reads no user's credentials or private phone storage. The config contains application protocol material, not an authenticated account session. This extraction does not make the OEM secret user-specific or grant account access. All configured regions currently use the same OEM domain/host in the inspected config; that does not establish region routing for all user accounts.

`QuecAuthClientTest` contains synthetic-only transport and crypto checks: an AES ciphertext generated independently with OpenSSL, a signature generated independently with Python hashlib, exact endpoint/form behavior, no package-certificate spoofing, rejected/malformed login responses, redirect rejection, cancellation, declared/streamed response bounds, and endpoint allowlisting. Compilation passed with the installed Android Studio JBR. The main agent coordinates actual instrumentation runs and records their results. **No real email/password was available and no real account login was validated.** This client is an implementation candidate based on observed protocol, not proof the service accepts it.

## Final integration status

The failed re-signed vendor APK is archived under `research/failed-restoration/`, outside the final installable deliverables. The official app was preserved. The independent0.3.0 app now recreates the classic control layout with actual vendor icon assets and its own authentication, MQTT-v2 feedback, state reducer and guarded cloud automation/scene management. It does not load vendor DEX or remove licensing checks. Live device reads, a bounded target change/restoration, phone-network loss/recovery and temporary manual sceneCRUD were verified; existing automation configurations stayed unchanged. See `RESULTS.md` and `validation.md` for authoritative current results rather than the earlier investigation-stage limits above.
