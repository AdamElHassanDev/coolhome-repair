# MQTT feedback validation

`DeviceFeedback.parse()` validates authenticated MQTT envelopes before state reconciliation. It does not publish commands, open connections, mutate the pending-read set or infer properties from an acknowledgement.

The parser accepts the actual QuecMqttStream wrapper (`cmd: message`, `data: device envelope`) as well as raw recorded envelopes. It validates retained flags at both layers before unwrapping, then validates exact nested identities; outer identities, if supplied, must also match. A successful transport wrapper does not change SENDACK semantics.

The observed device path uses `MATTR` / `READRESP` with an exact pending `msgId`, millisecond `createdAt`, exact product/device keys and typed `data.kv` values. A matching read response can enter device-reported reconciliation. `SENDACK`, including a successful correlated acknowledgement, is always rejected as property confirmation. `ONLINE` is a separate presence event carrying `data.value` 0 or 1 and an empty property map; presence must not confirm pending setting changes.

Retained messages are rejected. The caller supplies the MQTT retained flag; JSON data alone cannot reconstruct it. Exact duplicate and out-of-order timestamps are rejected against the latest accepted device timestamp. The QoS duplicate flag alone is not rejected because a retransmitted message can be the first delivery received; timestamp and correlation checks still apply.

Unsolicited reports and presence events must be younger than 90 seconds. A still-correlated read response permits up to five minutes of wall-clock offset; timestamps more than five minutes into the future are rejected. The broker must expire read IDs on request timeout and remove each accepted ID. The parser cannot determine request age from a set that contains only IDs. A correlated cloud read is not a setting-write acknowledgement: the state reducer must still compare reported values against pending desired values.

Primitive property values remain typed and are then decoded with `ModelProfile`; missing or invalid values are not fabricated. Nested diagnostics require their own schema-aware decoder and are excluded from this control-property map.

Twenty synthetic instrumentation tests cover read correlation, SENDACK exclusion, identity, retention, duplicate/out-of-order events, age and clock offset, separate presence, stale offline events, malformed payloads, immutable typed values and nested diagnostics. Debug and instrumentation APKs compile. An independent read-only structure check of the accessible MQTT snapshot accepted its recorded presence/read-response events and rejected SENDACK at recorded event time; it made no new network request or hardware command. Device-side test execution is recorded separately by the root agent.
