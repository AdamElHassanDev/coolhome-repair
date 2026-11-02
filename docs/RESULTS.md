# Results — 2026-11-02

## Delivered application

`deliverables/coolhome-repair.apk`, package `net.coolhome.companion`, version0.4.0. Installed and signed in on the authorized Samsung test phone. The original Google Play application remains installed separately. Full maintainable implementation and personal-use reference assets are in `coolhome-source.zip`.

The working application recreates the classic Coolhome controls and navigation. It is not an in-place vendor patch or an exact copy of all vendor screens. The original APK’s identity/licensing could not be retained with a new signature, and no verification was removed. See the historical comparison and binary evidence in `apk-analysis.md`.

## What was fixed

The actual product panel code could execute `Number(roomTemp?.attributeValue)` without validating a missing value, producing `NaN`. Its generic parsing helper could also turn absent data into a fabricated zero. The replacement uses finite, typed, range-checked measurements and displays unavailable instead.

The latest app retains automation/scene SDKs but comments their tab configuration out. Authenticated family-scoped APIs still work. The account’s two existing rules were recovered intact; missing-family query errors were not mistaken for backend removal.

The current cloud supports MQTT3.1.1 over TLS WebSocket `:8443/ws/v2`. The old v1 endpoint timed out in this environment. MQTT connection, subscription, ONLINE, SENDACK and correlated MATTR READRESP were observed. The replacement accepts genuine property feedback; cloud connection and SENDACK cannot confirm a setting. Cache, pending commands, stale fields, network reachability and device presence remain distinct.

Live acceptance checks: target19→19.5→19°C with the AC kept off; continuing room-temperature reports; encrypted session surviving reinstall/restart; phone Wi-Fi loss and automatic reconnect; full cloud-rule backup; temporary manual scene create/read/edit/read/delete without execution. Existing automation configurations compared equal before and after.

## Capability matrix

“Advertised/reported” means the product schema and a genuine device read expose the property; it does not mean every setting or physical effect was exercised.

| Feature | Hardware evidence | API evidence | Implementation / confidence |
|---|---|---|---|
| Power | Actual read reports off; no power cycle performed | `switch` BOOL RW plus live READRESP | Implemented; waits for feedback; writes mock-tested |
| Target temperature | Actual19→19.5→19°C and rapid19→20.5→19°C feedback confirmed; power stayed off | `temp_set`, unit0; actual panel16–31°C step0.5 | Implemented and live-tested; no88°C conflation; intermediate feedback preserves latest rapid-tap intent |
| Room temperature | Actual live22/22.5°C readings | `room_temp` R plus READRESP/REPORT | Implemented, validated, timestamped |
| Modes | Current Cool reported; other modes not physically exercised | Product advertises Auto/Cool/Heat/Dry/Fan | Implemented, feedback required; model-specific physical support still needs verification |
| Fan presets | High reported | Auto0/Low1/Medium3/High5 declared | Implemented; setting changes not physically exercised |
| Vertical / horizontal airflow | Current off reported | `fan_type`/`horizontal` enums and actual responses | Implemented for verified interface; all positions not exercised |
| Eco / Turbo / Quiet | Current false reported | Actual panel + RW fields + device response | Implemented with documented conflict handling; Eco is not Gear Control |
| Simple Sleep / display | Current Sleep false/display true reported | RW fields and live response | Implemented; cloud sleep-curve editor remains absent |
| Gear / compressor capacity limits | Physical support unknown | No gear/power-limit property in actual TSL or panel | Not exposed; no raw/guessed commands sent |
| Watts / compressor frequency | Unknown | No measurement property found | Not implemented; no rated-watt substitution |
| kWh / runtime | Shared-schema seeded0, not verified metering | `load_power_consumption` kWh and `running_time` fields exist | Candidate only; no fabricated statistics |
| Outdoor temperature / humidity | No genuine measurement established | Display-mode/fault flags do not constitute measurements | Not exposed as telemetry |
| Firmware / diagnostic information | Wi-Fi module/version metadata accessible; generic fault struct exists | Device attributes / product TSL | Read-only inspector/report; no firmware or inspection commands |
| Self-clean / sterilize / maintenance | Hardware behavior unverified | Some shared-schema RW candidates | Intentionally blocked, including examination/maintenance writes |
| Existing cloud automation recovery | Two enabled Summer rules recovered | Family-scoped list/detail APIs verified | Implemented full backup/inspection; no existing mutation performed |
| Automation create/edit/status/delete | Existing configurations supply verified templates | Exact native SDK endpoints/payloads | Implemented with explicit confirmation, backup, stale checks and readback; mutation tests mocked |
| Manual scenes | None existed initially | Live temporary create/detail/edit/delete all200, cleanup verified | Implemented; test scene never executed. Run requires explicit confirmation and does not claim hardware execution from server acceptance |
| Weekday / recurring schedules | Existing daily08:00 and18:00 UTC+03 rules | Native timer types/weekdays verified | Editable cloud-automation schedules; no automatic timezone changes |
| Temperature / multi-condition rules | Platform models expose conditions; existing structures preserved | Automation models / property metadata | Advanced representation preserved; no full visual condition builder or live new condition test |
| Legacy countdown / cron / cloud sleep curves | Not evaluated end to end | Separate APIs/code exist | Dedicated editors not implemented; outside configuration backup scope |
| Local automations | No local host provisioned | Independent implementation would require an available execution host | Not implemented; existing cloud rules remain cloud-hosted |

## Advanced discovery conclusions

Philips advertises real Gear Control on at least the Ab1 FAC24VEAB1CBA1H/40, alongside CoolHome connectivity. That establishes a relevant discovery lead, not support on the account’s generically named Wall Split. No accepted gear values or authorized gear interface were found for the actual product. [Philips Ab1 specification](https://www.philips.com.lb/en/c-p/FAC24VEAB1CBA1H_40/ab1-wall-mounted-ac-hanging-air-conditioner)

The full shared TSL contains many features that the panel does not use, but old/default false/zero values cannot verify physical support. The app therefore separates candidates and blocks unverified maintenance functions. More fan levels, real watts, compressor frequency, humidity and power limits were not invented from other OEM products. Quectel is the verified platform; Tuya/Midea protocol assumptions were not used.

The strongest practical additions are reliable live state/confirmation, restored access to inaccessible cloud rules, complete accessible-rule backup and guarded scene management. No unsupported advanced feature is claimed as newly unlocked.

## Limits and next evidence

The physical model number is still unknown. Each additional product key needs a verified profile; other models stay read-only. Fahrenheit target editing, local automation execution, cloud sleep curves and dedicated legacy timers remain unimplemented. Access-token renewal requires reauthentication when expired. Full physical mode/fan/swing tests, real AC offline/recovery and long-term firmware behavior were not exercised. These limitations prevent calling this an exhaustive repair of every requested feature.

### Supplemental hidden-schedule discovery

The actual product panel uses a newer `/v2/cep/enduserapi/v2/getCronJobList` with `pk`, `dk` and `groupId=eblds`, rather than the legacy type-based list. Its authenticated response reported0timers. `/v2/cep/enduserapi/app-sleep-curve/list` reported0profiles. Both raw successful responses are included as clearly labeled supplemental discovery in the configuration backup. No missing legacy/sleep configurations were found for this AC at verification time; dedicated editors are still not implemented. Family-scoped device discovery independently confirmed the same single product/device as the binding list.
