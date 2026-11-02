# Capability discovery and integration evidence

Research date: 2026-11-02. This document records the initial, pre-account research stage. Later authorized account findings and implemented automation management are documented in [automation-architecture.md](automation-architecture.md); those supersede initial access limitations below. This report distinguishes manufacturer claims, APK implementation evidence, and actual device verification. The user's AC models, product keys, firmware and live account are not yet available. **No feature in this report has been hardware-validated.** The connected Samsung test phone has no existing Coolhome account installation. Support must remain unknown until the actual model and product TSL are retrieved.

## Gear control: substantive evidence, unresolved interface

Philips explicitly advertises **Gear Control** for the Lebanon-market wall unit **FAC24VEAB1CBA1H/40 (Ab1)**, alongside CoolHome Wi-Fi operation. Philips describes multiple power levels, but does not publish percentages or command values on that page. This establishes that power limitation exists in at least one relevant Philips product family; it does not establish its presence on the user's units or accessibility through their API. [Philips Ab1 product page](https://www.philips.com.lb/en/c-p/FAC24VEAB1CBA1H_40/ab1-wall-mounted-ac-hanging-air-conditioner)

Philips also lists Gear Control on central models including FAC12VBSACBA1TF/40, FAC24VESACBA1TF/40, FAC60VGSAGBA1TF/40 and FAC24VEIACBA1TQ/40 in its indexed Lebanon catalog. These are discovery leads; central AC support cannot be inherited by wall units. [Philips central AC catalog](https://www.philips.com.lb/en/c-m-ho/air-conditioning/central-air-conditioning/latest)

The official inverter Cb5 manual for FAC09CB-CB5KBA4H, FAC12CB-CB5KBA2H, FAC18CD-CB5KBA1H and FAC24CD-CB5KBA1H contains a GEAR LCD legend on printed page 16. It does not provide a gear operation procedure or power-level values. A universal remote illustration is insufficient proof of device support. Local research copy: `research/manuals/cb5-inverter.pdf` and extracted `cb5-inverter.txt`. [Philips inverter Cb5 manual](https://www.documents.philips.com/assets/20260325/a02d58c67ab64accb460b4180032cb01.pdf)

**Implementation gate:** obtain the user's exact model, firmware and product TSL; identify a semantically explicit gear/power-limit property and its enum/range; verify a read value; obtain authorization for a bounded reversible setting change; require actual reported feedback; record firmware-specific outcomes. Never convert a numeric enum into a percentage without evidence. Temperature/fan/Eco changes are not substitutes for gear control.

## Model differences and additional targets

The official FAC18FD-Cb5CCA1TH/FAC24FE-Cb5CCA1TH manual warns that the remote is universal and actual product functions prevail. Its documented candidate controls include quiet, display, comfort airflow, drying, cleaning, sterilization, holiday and assisted heating. Its Eco function uses a fixed 27°C target. Mode constraints matter: cleaning/sterilization require the off state; some fan choices vary by operating mode. The manual includes temperature steps of 0.5°C and differing cooling/heating bounds. These are documentation leads, not a device profile. [Philips Cb5 manual](https://www.documents.philips.com/assets/20260402/102dad342cd44b40896ab4200015a91d.pdf)

A different official datasheet identifies **FAC09CBCB5KBA4H/90** as a full DC inverter with four-way swing, self-clean and a filter reminder after 1,000 operating hours. Its rated 820 W input is a test specification, **not live watts telemetry**. [Philips product datasheet](https://www.documents.philips.com/assets/20260320/9e70316246904d31b92fb413008d5c67.pdf)

By contrast, the official FAC24FECB5CCA1TH/56 page identifies a non-inverter cooling unit. A shared Cb5 name or universal remote must never enable compressor-frequency control on all models. [Philips non-inverter Cb5](https://www.philips.ae/c-p/FAC24FECB5CCA1TH_56/cb5-wall-mounted-ac-hanging-air-conditioner)

## OEM ecosystem cross-reference

APK V1.2.5 identifies Quectel SDK classes and Elboni OEM configuration. Quectel's own platform material confirms its product offering includes device management, message subscription, custom/OEM applications and App SDKs. The platform documentation describes generating controls from the product's thing model. This supports using product metadata as the starting point for discovery, not guessing a Tuya or Midea protocol. [Quectel platform](https://www.quectel.com.cn/iotplatform/iot-platform), [Quectel quick start](https://www.quectel.com.cn/iotplatform/quick-start)

Midea separately documents power gears at 50/75/100% on its own equipment. That is **comparative evidence only**, with no established compatibility with these Philips devices. Do not reuse its commands or percentages. [Midea Gear Control](https://www.midea.com.ua/en/service/technology/gear-control)

The manufacturer's public documentation link `https://iot-cloud-docs.quectel.com.cn/document/page-0501` currently serves a JavaScript application; this investigation did not retrieve public App SDK API reference content from it. No speculative SDK signatures are used by the companion. Its read adapter follows endpoint/parameter evidence in the obtained APK and still requires authorized account credentials. Availability for that account remains untested.

## APK evidence for model-aware discovery

Evidence paths below are relative to `research/jadx-latest/sources/`; they describe V1.2.5 static code, not a live backend response.

| Evidence | Meaning |
|---|---|
| `com/quectel/app/device/constant/HttpUrl.java` | Product schema endpoint is binding `/enduserapi/productTSL`; device detail and account device-list endpoints are present. |
| `com/quectel/app/device/deviceservice/IDevServiceImpl.java` | `queryProductTSL` makes GET with `pk`. Device detail uses `pk`, `dk`; list uses `page`, `pageSize`, `isAssociation`, `secondItemCode`. |
| `com/quectel/app/device/utils/ObjectModelParse.java` | Properties contain `id`, `name`, `code`, `dataType`, optional `type`, `subType`, `desc`; numeric specifications carry `min`, `max`, `step`, optional `unit`. BOOL/ENUM specifications are value/name arrays. STRUCT/ARRAY may contain nested properties. |
| `com/quectel/app/device/bean/BooleanSpecs.java` | Enum value is a string; preserve vendor identifiers instead of using label order as a wire value. |
| `com/quectel/app/device/manager/DeviceModelRequestManager.java` | Combines product TSL and business attributes from separate cache-capable requests. Product capability metadata and measured state are distinct data. |

A noteworthy static behavior: `queryProductTSLWithCache` emits a nonempty cached schema immediately. When the later network result arrives it saves the new schema but suppresses its callback if a cache existed. Thus the current caller may retain an older capability description until a subsequent query. This is a plausible stale-capability issue; it is **not proof** of the user's online/offline or temperature root causes. A replacement should version schemas, expose refreshed metadata to current observers, and label cached state explicitly.

## Automation and scene evidence in the latest APK

The removed tabs do not imply code deletion. V1.2.5 retains:

- `com/quectel/sdk/automate/http/IAutomationApi.java`: automation list/detail, create/save, edit, status, delete, test and logs; read paths `/v2/cep/enduserapi/automation/list` and `/detail`. Detail uses `automationId`; pagination uses `page`/`pageSize` and optional family map.
- `com/quectel/sdk/scene/repository/SceneHttpUrl.java`: scene create/edit/delete/execute, detail/list/common scenes, logs, and `/automation/ability/published`.
- `com/quectel/sdk/scene/repository/SceneRepository.java`: scene list GET accepts optional `fid`, `page`, `pageSize`; detail accepts optional `fid` and `sceneId`.

Static endpoint presence is high-confidence evidence that interfaces remain compiled into this APK; it is not evidence that the server accepts them today. A valid account response and configuration backup must precede any restoration claim. Scene testing/execution can operate equipment and is not a read-only discovery action. Existing automation modification, disablement or deletion still requires explicit user confirmation.

## Read-only adapter

`app/src/main/java/net/coolhome/companion/QuecReadClient.java` implements account device pages, per-product TSL, device details, automation pages/details and scene pages/details. All requests use the OEM host from `assets/config/enboli_app_config.yml`: `https://iot-api.elboni.net`. GlobalConfig supplies `/v2/binding` and `/v2/cep` prefixes. The original request implementation sends the access token directly in the `Authorization` header.

The adapter uses normal platform TLS, disallows redirects, restricts paths, performs GET only, bounds response size, validates HTTP and JSON envelope status, sets connection/read timeouts, and closes in-flight connections on logout/cancellation. Tokens are never logged or written to disk. Call it on a worker thread. Pages are intentionally explicit; callers must continue until the vendor total/end-of-list condition, and must not report page 1 as a complete backup. Family-scoped overloads are provided. **Cloud response success and cloud online flags are not confirmed device execution or current hardware reachability.**

## Capability matrix and confidence

“Unverified” means insufficient evidence, not unsupported. “Read adapter” means implemented inspection only; no live-account validation yet.

| Feature | Hardware evidence | API evidence | Implemented / limitation | Confidence |
|---|---|---|---|---|
| Gear / capacity limit | Explicit Philips Ab1 and central product claims; user's units unknown | Product-specific property not yet identified | Gate closed; no guessed gears | High for cited models; unknown for user |
| Live watts / kWh | No telemetry evidence | No verified property | Unavailable until schema/report verified; never display rated watts as measured | Unknown |
| Compressor frequency | Inverter existence does not prove exposed telemetry | No verified property | Unavailable | Unknown |
| Power, modes, target | Standard controls documented; actual modes vary | TSL/details inspection implemented | Requires exact model schema and control transport | High as model-dependent candidates |
| Room / outdoor temperature | No user sensor report acquired | Generic property read exists; field decoding pending | No fabricated measurements | Unknown |
| Fan / swing / comfort airflow | Cited manuals and datasheet | Product-specific fields unverified | Schema inspection only; no percent fan guessing | Medium as candidates |
| Quiet, sleep, display | Cited manual | Per-model fields unverified | Capability-gated candidates | Medium |
| Self-clean / coil drying | Cited manuals and datasheet | Fields unverified | Consequential operations must remain gated | Medium |
| Health / UV / sterilization | Universal manual candidates, model dependent | Fields unverified | No automatic activation | Low for unknown unit |
| Holiday / low-temp heating | Manual lead only; cooling-only models differ | No verified property | No assumed frost setpoint | Low for unknown unit |
| Filter maintenance | 1,000-hour reminder on cited model | Counter/reset field unverified | No invented remaining life | High for cited model; unknown user/API |
| Error diagnostics / firmware | SDK/model metadata can describe identity; no live report | Device detail read adapter | Raw evidence inspection only | Medium API presence |
| Existing cloud automations | Not a hardware feature | Latest APK list/detail/edit/status APIs retained | Read adapter; no live changes or complete backup claim | High static / unknown backend |
| Scenes / multi-device actions | Cloud code retained | Latest scene list/detail/execute retained | Read adapter; no scene execution | High static / unknown backend |
| Temperature automations | Depends on reported sensor | Published abilities endpoint retained | Trigger semantics and live eligibility pending | Medium platform lead |
| Recurring / rich schedules | Requires account payloads and execution environment | Automation and scene model interfaces retained | Cannot claim working restored scheduling from endpoint names | Medium lead |
| Local automation | Requires verified device transport and persistent runtime | No verified local interface for user's units | No background execution claim | Unknown |

No hardware capability was unlocked or validated by this research alone. The newly identified useful targets are actual gear support on named Philips families, comfort airflow, coil drying, display control, filter reminders and retained cloud scene/automation interfaces. Each needs the per-device validation described above before promotion to a functioning control.
