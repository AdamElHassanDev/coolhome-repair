# Cloud automation restoration

## Verified account findings

Authorized read-only account inspection found a family context and two enabled existing automations, Summer Evening and Summer Morning, with complete detail payloads. The active account requires `fid`: an unscoped automation query returns code 100007 and an unscoped scene query code 5971, both explaining that family mode requires a family identifier. These errors do not mean the automation backend was removed. The family-scoped scene list is empty. Private snapshots are under `research/private/` and are excluded from redistribution. No agent changed, disabled, deleted or executed these rules.

The existing rules use daily time conditions and device actions. Their JSON demonstrates mode, target temperature, fan, Turbo, power, temperature unit and Quiet fields. An action property's `value` is the wire value; `subName` is presentation text. Preserve unknown fields and identifiers instead of rebuilding the rule from visible labels.

## Separation of responsibilities

- `QuecReadClient` permits only fixed-host read endpoints, authenticates with the authorized account session and validates response envelopes. Its family and rule reads are cloud configuration evidence, not hardware execution confirmation.
- `AutomationRepository` discovers every accessible family page, then enumerates all automation and scene pages in each family, fetching each full detail. If no families exist it uses personal context. It preserves raw list/detail responses and unknown JSON fields, then re-reads listings and family membership to detect concurrent changes. It rejects conflicting pagination, wrong page numbers, changing totals, missing identifiers/details, duplicates and malformed envelopes. Partial results have `complete:false` and per-section errors. Caps are 200 pages, 5,000 items and 20 MiB; cancellation is explicit. `atomicSnapshot:false` acknowledges that the backend provides no transactional snapshot.
- `AutomationActivity` presents family-scoped cloud rules and backup status with the classic Scene visual identity. It offers inspection, local drafting, duplicate-based creation, editing, enable/disable and deletion. A new rule starts from a fully backed-up existing rule, carrying its known conditions/actions; it never invents an AC command mapping. Creation strips the source `automationId` and top-level action/condition row `id` fields, while retaining nested TSL property `id` values. Editing preserves existing row identities. No empty-account visual builder is claimed.
- `QuecSceneClient` separately implements manual scene create/edit/delete. Execution is a separate explicit method; configuration operations never execute a scene. `SceneDraft` converts only verified ordinary-device actions from an existing rule into documented scene metadata, rejecting delays, groups, nested scenes and repeated-device action ordering. It preserves TSL property identities and converts boolean, enum and numeric values into the types used by the official scene value popups.
- `QuecAutomationClient` is separate from reads. It implements only the four APK-verified automation write operations, fixed-host HTTPS, normal platform certificate verification, bounded response/body sizes, raw account authorization, redirects disabled, connection/read timeouts, and no automatic retries. It has no firmware operations.

## User-confirmed write sequence

1. The user edits a local deep copy. Standard fields expose name, scheduled time, weekday checkboxes, timezone offset and existing writable action properties from the per-product TSL. Enum labels retain exact vendor values. Numeric values obey min/max/step; temperature also obeys conservative panel limits. Device and property identities remain fixed in the advanced JSON editor.
2. A concrete review dialog names the operation and automation, describes all retained triggers/actions and explains the consequence. Existing automations are never changed by viewing, refreshing, inspecting or exporting. Only the positive **Confirm operation** button starts a write.
3. Immediately before sending, the application obtains a fresh complete backup and compares the target's full detail plus enabled status with the inspected baseline. A changed or incomplete baseline blocks the write and asks for refresh/review.
4. The before-state backup is durably written via `AtomicFile` in private app storage. If this fails no cloud mutation is sent. Files contain configuration, not the account token. Android backup is disabled.
5. The application sends exactly one request. Connection loss after submission is ambiguous, so it never automatically retries. A failed receipt means **not confirmed**, not “failed to execute.” Refresh is required before deciding what to do next.
6. The receipt is saved and another complete configuration backup is obtained. Enabled status is checked in list metadata; deletion is checked by absence from a complete listing; edits are checked against changed field values; creation uses the returned automation ID and reads that rule. The UI distinguishes confirmed cloud configuration from incomplete verification. Even confirmed cloud configuration does not prove future physical AC execution.

Internal backup files are timestamped in `files/automation-backups/`; user-initiated export uses Android's document picker. Existing backups are preserved. The backup is a recovery reference, not a promise that automatic restoration is safe or supported.

## Data model evidence from V1.2.5

| Model | Exact fields relevant to restoration |
|---|---|
| `AutoListModel` | `list`, `total`, `page`, `pageSize`, `hasNextPage`, `hasPreviousPage`, `isFirstPage`, `isLastPage` |
| `QuecPageResponse` | `list`, `total`, `pageNum`, `pageSize`, `pages` |
| `AutoListItemModel` | `automationId`, `conditionType`, `name`, `nameType`, `status`, `triggerList`, `actionList` |
| `QuecAutomationModel` | `fid`, `automationId`, `conditionType`, `icon`, `name`, `nameType`, `precondition`, `conditions`, `actions` |
| `QuecAutomationTimeModel` | `type`, `time`, `dayOfWeek`, `timeZone` |
| `QuecAutomationPreconditionModel` | `effectTimeType`, `effectDateType`, `effectDate`, `startTime`, `endTime`, `regionName`, `location`, `timeZone` |
| `QuecAutomationConditionModel` | `type`, `icon`, `name`, `timer`, `productKey`, `deviceKey`, `property`, `sort`, `tempUnitValue` |
| `QuecAutomationActionModel` | `type`, `icon`, `name`, `productKey`, `deviceKey`, `sceneId`, `delayTime`, `property`, `sort`, `tempUnitValue` |
| `AutoProductTSLModel` | `id`, `code`, `name`, `dataType`, `compare`, `value`, `unit`, `subName` |
| `QuecSceneModel` | `fid`, `isCommon`, `sceneInfo` |
| `QuecSceneInfoModel` | `id`, `sceneId`, `name`, `icon`, `metaDataList`, `executeResult` |
| `QuecMetaDataModel` | device identity, `deviceType`, `gdid`, `tempUnit`, `actionList` |

Evidence is under `research/jadx-latest/sources/com/quectel/sdk/automate/` and `/sdk/scene/`. Details may contain additional fields, such as action IDs, that do not appear in the SDK model; the application keeps those fields when editing.

## Exact API methods

All paths below are on `https://iot-api.elboni.net` from the OEM configuration. The latest APK remains the endpoint evidence; support for each operation requires a successful authorized response.

| Purpose | HTTP method and path | Payload |
|---|---|---|
| Family discovery | GET `/v2/family/enduserapi/getFamilyList` | `page`, `pageSize`; optional role filter is intentionally not applied |
| Automation list | GET `/v2/cep/enduserapi/automation/list` | optional `fid`, `page`, `pageSize` |
| Automation detail | GET `/v2/cep/enduserapi/automation/detail` | `fid`, `automationId` |
| Create | POST `/v2/cep/enduserapi/automation/save` | JSON `SaveAutoModel`; no source automation ID |
| Edit | POST `/v2/cep/enduserapi/automation/edit` | full JSON detail with authoritative `fid` and automation ID |
| Enable/disable | POST `/v2/cep/enduserapi/automation/status` | query `fid`; URL-encoded body `automationId`, boolean `status` |
| Delete | DELETE `/v2/cep/enduserapi/automation/del` | query `fid`, `automationId` |
| Scene list/detail | GET `/v2/cep/enduserapi/selectSceneList`, `/selectSceneDetail` | `fid`, pagination or `sceneId` |
| Scene create/edit | POST `/v2/cep/enduserapi/sceneCreate`, `/sceneEdit` | Direct JSON `{fid,isCommon,sceneInfo}` |
| Scene delete | DELETE `/v2/cep/enduserapi/sceneDelete` | query `fid`, `sceneId` |
| Explicit manual run | POST `/v2/cep/enduserapi/sceneExecute` | URL-encoded form `fid`, `sceneId`; user confirmation each time |

Create-body evidence: `AutomateServiceImpl` constructs `SaveAutoModel(fid, null, conditionType, icon, name, nameType, precondition, conditions, actions)` and `IAutomationApi` declares `@Body SaveAutoModel` for the save POST. This is direct JSON, with no `json` form wrapper. SDK action/condition models do not contain row IDs; removing source row IDs for clone creation matches their serialization.

There are separate vendor cron-job endpoints: `getCronJobList`, `getCronJobInfo`, `addCornJob`, `setCronJob`, `batchDeleteCronJob`. List query fields are `pk`, `dk`, `type`, `page`, `pageSize` after the SDK converts product/device key names; detail uses `ruleId`. They must not be conflated with automation lists. Their type semantics and live responses are still being investigated. The current full backup scope is cloud automations and scenes; it does not claim to back up every cron schedule, sleep curve or firmware-local timer.

## Scene transport and conversion evidence

`SceneRepository` builds an internal map with a `json` key, but **that is not an HTTP form wrapper**. `HttpServiceManagerImpl` checks `map.containsKey("json")` and sends `RequestBody.create(map.get("json"), JSON)`; our scene client therefore sends direct JSON. Creation removes `sceneInfo.id`, `sceneInfo.sceneId` and display-only `executeResult` while keeping nested `actionList[].id` and `actionId`: those identify TSL properties. Edits retain existing identities and opaque fields.

`PhilipschSceneDeviceListFragment` assigns `deviceType=1` to ordinary devices and `2` to device groups. `SceneDataUtils.getSelectDevice` transfers product/device keys and display metadata into `QuecMetaDataModel`. `SetActionDialog` transfers schema `id`, `code`, `dataType`, `type`, `subType`, `name`, value and presentation fields into `QuecSceneActionModel`. `SceneActionBoolEnumPop` supplies JSON booleans and integer enum values; `SceneActionNumberPop` supplies numeric values. `AutoConstants.ActionType` identifies automation type 2 as ordinary device property modification, 1 as delay, 3 as group and 4 as nested scene. The converter follows those verified mappings and rejects unsupported transformations rather than silently omitting actions.

Scene configuration is separate from scene execution: the original SDK has a distinct `sceneExecute` endpoint. The client has a separate `execute(fid, sceneId)` method using POST form fields `fid` and `sceneId`; its UI requires a fresh per-use confirmation and never invokes it during create/edit/list/delete. No execution testing is performed automatically. Creating a new, unreferenced scene does not alter existing automation references. Editing or deleting an existing scene can affect automations that reference it; the confirmation explains this consequence.

## Scheduling limits

The discovered existing timer payload uses a fixed UTC offset, not an IANA timezone. The UI calls this out and preserves it; it does not silently reinterpret weekdays, migrate timezone format or promise automatic daylight-saving adjustment. The APK's `TimerUtils.getDayOfWeekName` confirms 1=Monday through 7=Sunday. Its `getTimerModel` confirms repeat type 0=once (empty days), 1=daily (all seven days), 2=selected weekdays. The editor shows weekday checkboxes and updates the repeat type consistently. Device triggers, multi-condition match modes, preconditions, delays and scene actions remain intact; the simple editor does not pretend to be a complete visual builder for every backend rule type. Advanced JSON editing retains action identities and validates supported action values.

Scenes are listed, inspectable and editable. New scenes copy verified device actions from an existing automation; triggers are not copied, `isCommon` defaults false, and no command is issued when drafting. Create/edit/delete each require an explicit confirmation, fresh complete backup and cloud readback. Live validation of create/read/edit/delete succeeded on a newly created, temporary, unreferenced manual scene only. The returned identity was checked, an edited name was read back, and deletion was verified by absence from the full family-scoped list. The scene was never executed, and existing automations were unchanged. Run scene is a separate per-use confirmation showing every action. It revalidates stable controls, refreshes/backups the scene and checks for changes before requesting execution. A response is labeled “Execution requested; verify AC reported state”; reported failed-action counts are surfaced. There is no automatic execution or retry. There is no local automation daemon in this implementation; cloud rules continue only as permitted by the vendor backend and device connectivity.

## Stable-action safety policy

A generic `RW` TSL field is not sufficient to expose a hardware operation. `AutomationActionPolicy` restricts new/edited action values to the stable panel controls: `switch`, `temp_set`, `mode`, `fan_speed`, `fan_type`, `horizontal`, `eco`, `strong_wind_switch`, `silent_wind_switch`, `sleep`, `display`, `temp_unit`. All still require valid product schema ranges/enums. Examination, firmware, maintenance, sterilization and other experimental codes are blocked even when the product schema marks them writable.

Existing unknown action properties may remain byte-equivalent in a local edit; they are not editable, copied into a new rule/scene, or eligible for manual scene execution. New rule conversion accepts ordinary-device property actions only; unsupported action structures are retained unchanged on existing rule edits. The offline tests prove that a writable maintenance field cannot cross these gates. Scene names are limited to 20 characters (live backend code 5993); copied defaults and the editor enforce this locally. Automation names use the original popup layout's 30-character input limit, rather than an assumed wider bound.

## Verification

`tools/test-automation.sh` executes mocked, offline integration tests with no live credentials or vendor requests. It verifies multi-page detail backup, family scope and membership checks, preserved unknown fields, concurrent listing changes, incomplete details, malformed pagination, family failure and cancellation. Mocked HTTPS tests verify fixed host/TLS, payload preservation, correct create/edit/status/delete methods and formats, disabled redirects, connection release, closed sessions, header-injection rejection and absence of automatic mutation retries.

The current offline suite passes 109 assertions, including create-only stripping of rule/action/condition identities, preserved nested TSL property IDs, unchanged input configurations and retained edit identities. Android Java compilation passed. Automation create/edit/enable/disable/delete remains mocked-only: no existing rule was changed, and those controls require explicit user confirmation when invoked. Manual scene create/read/edit/delete was live-validated only against a new temporary unreferenced scene created for this test. Initial creation was rejected with code 5993 because the name exceeded 20 characters; no record was created on that rejected attempt. The implementation now validates the backend limit locally. The corrected short-name attempt returned code 200, its identity was read back, editing returned code 200 with the new name observed, and deletion returned code 200 with final absence confirmed. No scene execution was requested. Private evidence is `research/private/scene-crud-{before,create,read,edit,read-after-edit,delete,after}.json`; no private device identities are redistributed in this documentation. Existing automation configurations were read back unchanged. These cloud configuration checks are not hardware execution validation.
