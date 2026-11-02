# Authoritative AC state architecture

Implemented in `core/src/main/java/net/coolhome/core`, independent of Android and transport libraries. This is a new implementation, not a claim that the proprietary application's root cause has been proven. Hardware and authenticated backend validation remain separate acceptance work.

## State and evidence

`StateStore` is a synchronized reducer. Each device has a separate session generation, monotonic report revision, explicit device connectivity, property observations, capability schema and command history. `snapshot()` returns detached immutable data for rendering. UI code must never write a requested command into reported values.

`Field.value` is a canonical observation, with `CONFIRMED`, `STALE`, `INVALID`, or `UNAVAILABLE` freshness. A stale value may appear only as explicitly last-known information. `cachedValue` and `cachedAtMs` provide historical context and never prove reachability. Invalid incoming values invalidate the current property rather than silently continuing to show an older reading as current. Numeric strings, null, NaN, infinity, out-of-range measurements and invalid enum values are rejected. Room temperature and target temperature are distinct property keys and schemas.

`lastConfirmedAtMs` is the display timestamp of the last accepted device observation. Inject a monotonic receipt clock into the store (Android `SystemClock.elapsedRealtime`) for freshness and command deadlines; provide a wall timestamp as `observedAtMs` for human-readable display. If a backend supplies no observation timestamp, the adapter must label the wall timestamp as receipt time, not pretend it is the hardware sampling time.

Cloud connectivity is independent of device connectivity. Losing cloud access does not prove an AC is offline. Missing device heartbeats turn ONLINE into UNKNOWN after the configured freshness interval; only an ordered explicit device event declares OFFLINE. A verified local control route can remain available when cloud access is lost. Cached cloud shadows neither assert reachability nor confirm command execution.

## Commands

`submit()` validates a verified, writable capability, accepted range/step/enum and current device/route availability. It creates a separate pending intent; `submitted()` records only transport acceptance. A newer matching DEVICE_REPORTED observation confirms the desired behavior. Mismatching feedback remains authoritative and the intent remains pending until timeout, failure or matching feedback. Command IDs are internal intent identifiers and must not be mistaken for vendor request IDs.

Same-field rapid requests supersede older pending intents. Different fields can remain pending independently. The transport must serialize writes per device and skip superseded intents before dispatch. Already dispatched old requests cannot be retracted by a reducer. If a transport supports cancellation, invoke it when superseding and replacing sessions. Without hardware sequence IDs, serialize write/read reconciliation to limit conflicting executions.

Timeout, disconnect and cancellation have an unknown physical execution outcome. The store never retries a hardware command automatically. A reconnect must read/reconcile state before offering another write. Background or session replacement cancels pending intents and preserves previous observations only as cache; old callbacks cannot update the next session.

## Adapter integration

```java
StateStore state = new StateStore(SystemClock::elapsedRealtime, 30_000, 12_000);
state.setCapabilities(deviceId, verifiedModelSchema);
state.setCloud(StateStore.Cloud.CONNECTED);
long generation = state.beginSession(deviceId);
// A read or event whose provenance is genuinely device-reported:
state.report(deviceId, generation, reportRevision, decodedProperties,
             observationWallTimeMs, true, StateStore.Evidence.DEVICE_REPORTED);
StateStore.Command intent = state.submit(deviceId, "target", 23.5);
// Use the authorized vendor adapter to dispatch the command.
state.submitted(intent.id); // Request accepted, still awaiting matching feedback.
// Then refresh or await a device report; never echo intent as a report.
```

The adapter owns authentication, secure credential storage, decoding, TLS, subscriptions and source provenance. Never mark an HTTP success, echo, cached state or server queue acknowledgement as DEVICE_REPORTED. If the protocol cannot prove state provenance, expose it as cloud-shadow/cache and document that execution cannot be confirmed.

The store requires globally monotonic report revisions per device/session. Stale or duplicate revisions are discarded, and each field retains its source revision. If source revisions reset after restart, begin a new generation. For unversioned polling, allow exactly one in-flight read and assign adapter sequence numbers at request initiation. Do not assign arrival-order sequence numbers to concurrent unversioned reads: that would disguise stale responses as newer state. If independent event and polling streams have no comparable revision, serialize reconciliation or choose one authoritative stream; the reducer cannot recover causal order the backend does not expose.

`SyncPolicy` coordinates one polling fallback per device: immediate launch/resume/reconnect refresh, a single in-flight read, generation cancellation, capped exponential failure backoff, bounded jitter and event-driven deferral of polling. Lifecycle deactivation prevents additional polls. Transport code must implement real request timeout/cancellation; a callback token invalidates stale results but does not stop underlying network traffic itself. Authentication failures require re-authentication, not indefinite retries.

`Capability` requires verified evidence before allowing writes and holds model-specific range/step/enum schemas. Candidate controls, including unverified gear values, cannot be submitted. Raw protocol values need explicit adapter decoding before ingestion; the reducer does not guess encodings or convert arbitrary strings to measurements.

## Verification

Run `tools/test-core.sh` with a JDK on PATH, or set `JAVA_HOME`. The suite covers online/offline versus cloud loss, missing heartbeats, target/room separation, invalid readings, stale/out-of-order responses, matching confirmation, acknowledgement-only submission, timeout and late feedback, concurrent and rapid commands, multiple devices, cache restoration, restart/session replacement, capability withdrawal, unsupported controls, snapshot immutability, polling cancellation, backoff and event fallback.

33 JVM regression tests passed on 2026-11-02. These are deterministic engine tests using mock observations, not hardware or cloud integration tests. They do not establish actual device support, automation restoration or Gear Control availability.

## Android integration delivered

`DeviceRepository` serializes the selected device’s HTTP operations and feedback into the reducer. `QuecMqttStream` owns a single MQTT-v2 subscription; `DeviceFeedback` validates both raw and normalized envelopes, exact device identities, retained flags, timestamp order and pending read correlation. Read IDs expire after15seconds. SENDACK is never property execution feedback. `NetworkMonitor` tracks the phone’s validated network independently of MQTT/cloud and AC presence.

Normal field refresh is bounded to60seconds, so repeated partial room-temperature reports cannot let unchanged power/target/mode fields age out. While a setting is pending, explicit reads occur at a bounded2-second cadence until confirmation/timeout. Monotonic receipt clocks control freshness and scheduling; server timestamps are displayed as last-confirmed time. Commands are coalesced per field and serialized across the device; no offline command cache or automatic write retry is enabled. A reconnect clears old correlation IDs/generations before accepting fresh data. Background closes the subscription; resume starts a new feedback session.

`DeviceActivity` shows last-confirmed values and separate pending requests. Unknown/stale values are unavailable, rather than zero/off guesses. The disabled power toggle preserves its last-known value during connection loss. Optional controls require a schema declaration plus actual device property response; only the verified product profile enables writes. The displayed target never becomes the requested target until matching device feedback is accepted.
