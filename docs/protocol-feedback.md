# Device feedback and command protocol

This report separates static APK evidence from live observations. No firmware modifications, authentication bypass, TLS overrides or undocumented property writes are part of these transports. The main agent maintains the live-device validation record; static findings below must not be presented as successful hardware tests.

## Why the original UI can show NaN and requested state

The actual downloaded product panel (`research/product-panel/index.android.bundle`) provides direct JavaScript evidence:

- Module 1305's preceding Power/Status view helper obtains `roomTemp?.attributeValue` and formats `Number(value) + unit` with no finite/missing guard. An absent property therefore renders `NaN°C`. A blank string can become fabricated zero. Indoor temperature is treated as Celsius before optional Fahrenheit display conversion.
- Module 934's `parseTemperature` returns zero for missing values and otherwise converts through `Number` without a finite guard.
- Module 1373 temporarily replaces the displayed temperature with the requested target before feedback arrives. An 800ms debounce batches changes, and a `temp_set` event releases the local pending flag. The timeout reference starts at zero and the inspected module never assigns it the command start time; its once-per-second check therefore cannot reliably measure elapsed command time. These are observable code patterns, not a complete attribution of all device/cloud defects.
- Module 804 initializes a Zustand model from combined TSL/attributes and then consumes reported properties. It explicitly recognizes a subset of property codes plus Boolean names ending `_more`. It does not implement every property in the cloud's broad product schema. In particular `load_power_consumption` and Gear Control are absent from the actual panel's controls. It does not branch on the reported `device_id=2048` in the inspected panel.

Module 933 establishes the original target controls' bounds: **16–31°C in 0.5°C increments**, or 61–88°F in 1°F increments. The product schema's upper bound 88 must not become an 88°C target. Module 934 disables target adjustment in Auto/Fan or Eco. Module 1330 turns Eco into a multi-setting operation (including 27°C and auto fan), not compressor Gear Control. The new client must not silently equate those features.

## HTTP submission

APK evidence: `IDevServiceImpl.batchControlDevice`, `Dps2HttpDataConverter`, `BatchParam`, `BatchControlDevice`, and `HttpServiceManagerImpl.request`.

POST `https://iot-api.elboni.net/v2/binding/enduserapi/batchControlDevice` with normal account `Authorization`, JSON content type and a JSON request body:

```json
{
  "data": "[{\"switch\":true}]",
  "deviceList": [{"productKey":"<authorized product>","deviceKey":"<authorized device>","gatewayProductKey":"","gatewayDeviceKey":""}],
  "type": 2,
  "isCache": 2,
  "isCover": 2,
  "dataFormat": 2
}
```

The native helper internally passes a map entry named `json`; the HTTP implementation turns that into the entire application/json body. It is **not** a form field called json. Native Boolean and numeric values should retain their types rather than becoming the literal strings `true` and `23.5`.

Quectel's [published React Native module reference](https://www.npmjs.com/package/%40quec/rn-device-module?activeTab=code) establishes type 1 raw, 2 property, 3 service; cache flag 1 enabled and 2 disabled. The client explicitly disables cloud queuing to prevent an old command executing when an offline AC later reconnects. HTTP 200 or application code 200 is a submission acknowledgement. It does not confirm the physical state. Per-device failures in the body must also be inspected.

`QuecControlClient` enables only the ordinary reversible subset requested for this implementation: power, Celsius target, mode, fan preset, standard vertical/horizontal airflow, Eco, Turbo, Quiet, Sleep and display. Broker-level model validation remains mandatory. It excludes maintenance, cleaning/sterilization, inspection, firmware, voice, temperature-unit changes and unverified power-management writes. No automatic write retry is performed.

## True read versus cloud shadow

`getDeviceBusinessAttributes` returns a stored per-property value plus its `createTime`. Fetching it now does not turn that stored property into a new physical observation. Property timestamps should be retained independently. Likewise device-list `onlineStatus` is a cloud-reported status, not proof the compressor or MCU is currently responding.

APK evidence (`WsSession.send`, `QuecWsChannelManager.sendDataTopic`) distinguishes `READ-ATTR` from `WRITE-ATTR`. To request current feedback, send a read through the authenticated event connection with `kv` containing a JSON-encoded array of verified property codes. A `send_ack`/`SENDACK` confirms transport progress; `MATTR/READRESP` or a subsequent report carries state. The two must remain separate.

## Legacy v1 JSON WebSocket

Public OEM configuration: `wss://iot-mqtt.elboni.net/ws/v1`. `WsManager` sends:

```json
{"cmd":"login","data":{"token":"<normal account access token>"}}
```

Login response code 1 indicates authenticated socket success. It then sends `subscribe` with an array of product/device objects and message types `ONLINE`, `STATUS`, `MATTR-REPORT`, `MATTR-READRESP`, event types and service output. Device subscription success is independent from the device's online state.

`QuecEventStream` implements this protocol with platform-validated OkHttp TLS, bounded payloads, login/subscription timeouts, generation filtering, orderly shutdown and bounded backoff. It preserves the original JSON envelope. The main agent observed that the v1 TLS/handshake endpoint timed out from this environment; a working v1 live event subscription has not been established.

## Current v2 MQTT over WebSocket

Public OEM configuration: `wss://iot-mqtt.elboni.net:8443/ws/v2`. Static evidence is `QuecMqttChannelManager.connect`, `QuecMqttClient.connect`, `MqttType`, `QuecMqttSubscribeManager`, and Paho's `MqttConnect` encoder bundled in the APK.

- WebSocket subprotocol: MQTT.
- MQTT protocol level 4 (MQTT 3.1.1), clean session, keepalive 40 seconds.
- Client ID: `qu_<authenticated uid>_<current epoch milliseconds>`.
- Username omitted; password is the normal access token as returned by account login. The original Paho encoder sets the password flag independently, yielding CONNECT flags 0x42. The implementation mirrors this observed OEM behavior, rather than inventing a username or a certificate identity.
- Device topic identifier: `qd` + productKey + deviceKey.
- Exact JSON subscriptions: `q/2/d/<device identifier>/ack_`, `bid_`, `loc_`, `onl_`, `ota_`, `bus_`, `inf_`. No wildcard subscription or other account/device topic is attempted.
- JSON reads publish to `q/1/d/<device identifier>/bus_` with `type: READ-ATTR`, the device keys, `kv` as a JSON-string code array, a unique positive `msgId`, `cacheTime:0`, `isCache:false`, and `isCover:false`.

`QuecMqttStream` independently implements the small required MQTT packet subset over OkHttp binary WebSocket messages. It handles partial and coalesced packets, length limits, CONNACK, SUBACK, QoS0/1 JSON messages, PUBACK, keepalive and cancellation. It does not issue setting writes. Normal payloads are delivered to the broker as `{cmd:message,data:<original vendor JSON>}` without discarding vendor timestamps or message IDs.

Metadata `_mqttRetained`, `_mqttDup`, `_mqttQos` and `_topic` preserve MQTT delivery semantics. **A retained message arriving after a new subscription is not automatically fresh device feedback.** The synthesized subscription envelope is only a local representation of a valid seven-topic SUBACK, never AC state. Cloud connectivity becomes true only after a successful MQTT CONNACK. Missing events or failed heartbeat mark the cloud channel unavailable; they do not themselves prove the AC is powered off.

The original `QuecMqttChannelManager` also caches its latest `onl_` payload and replays it when subscribing. A replacement must not label that cached online event as a new physical observation. `ONLINE` data values in SDK constants are 0 offline, 1 online, 2 reonline.

`QuecWebSocketAckMessageBean` includes `msgId`, `createdAt`, `sentAt`, `ackAt`, status and ticket. These timestamps describe command/transport progression; they must not overwrite property observation timestamps. `QuecWsDeviceStatusBean` includes event `createdAt`, packetId and device status fields. No globally monotonic device revision is established by this code alone. Where no reliable timestamp/causal identifier is present, keep that limitation explicit and refresh rather than manufacture an ordering guarantee.

## Validation and integration boundary

The transport implementation compiled with the existing project. Synthetic instrumentation checks cover exact CONNECT flags, fragmented login response handling, login rejection without subscription, retained-message metadata and original event timestamp preservation, wrong-device and old-generation event filtering, closed/unsubscribed read prevention, native JSON command types, disabled offline caching, unsupported values and cancellation. These tests make no vendor network requests or AC changes. The main agent records actual test execution and account/device observations separately.

The inspected SDK's MQTT JSON path and topic selection are implementation evidence for the protocol. Actual reception, physical acknowledgement causality and individual hardware settings still require the live integration test results. The [MQTT 3.1.1 specification](https://docs.oasis-open.org/mqtt/mqtt/v3.1.1/os/mqtt-v3.1.1-os.html) defines retained flags, packet lengths, acknowledgements and MQTT framing; the OEM-specific password-only CONNECT behavior is established by its bundled encoder, not claimed as a generic broker requirement.

### Live feedback established by the main agent

The main agent subsequently completed a normal authenticated Python MQTT-v2 connection using the user's authorized account: CONNACK success, SUBACK success, a non-retained `ONLINE` event, and an explicit property read. The read produced `SENDACK` followed by `MATTR` subtype `READRESP` with the matching request `msgId`; its `data.kv` is an object of property codes to typed values, and the original event includes epoch `createdAt`. The private event evidence is retained in `research/private/mqtt-events.json` and must not be shipped publicly because it identifies the user's devices. This validates the observed cloud feedback/read path. It does not validate an operating-setting change or compressor behavior.

The Android broker should require a matching read ID (or appropriately fresh, non-retained report) for confirmation and must ignore SENDACK as physical execution. A broker-generated local receipt timestamp can track network freshness, but must not replace the device/cloud event timestamp or turn retained data into a new measurement.

### Composite setting behavior in the original panel

Module 1330 supplies the following explicit groups (Boolean names abbreviated only in prose):

- Eco on: Eco true, Quiet false, Turbo false, fan Auto, target 27°C, Sleep false, buzzer true, DIY sleep switch false.
- Turbo on: Turbo true, Quiet false, DIY sleep switch false. Turbo off only resets Turbo and DIY sleep switch.
- Quiet on: Quiet true, Turbo false, DIY sleep switch false. Quiet off only resets Quiet and DIY sleep switch.
- Ordinary fan preset: requested fan speed, Turbo false, Quiet false, DIY sleep switch false.

The original UI first prompts to disable an enabled cloud sleep task before several of these changes. That backend mutation must not be silently reproduced: existing automations require explicit user confirmation and backup. The Sleep tile itself opens the cloud sleep-task list; no single universal “Sleep on” composite is established by this function.

`QuecControlClient.submitProperties` builds one JSON submission containing multiple independently validated property objects. This enables a broker to send a coherent supported subset after checking current mode and conflicting tasks. It does **not** claim an AC-level transaction or all-or-nothing execution. Each field remains pending until independently confirmed. Unsupported collateral settings such as maintenance/DIY-sleep changes remain blocked by the client allowlist. A compound payload regression test checks typed values, disabled caching and rejection of an unsafe extra field.

### Per-device submission acknowledgement validation

The main agent captured an actual no-op submission response with outer `code:200` and `data.successList`/`data.failureList`. Each success entry contains a nested `data` device identity and a ticket. The client now requires an empty failure array and exactly one success entry whose nested product/device keys match the requested AC. Missing arrays, malformed entries, an empty/duplicate success list or a different device produce an explicit **outcome unknown** error. An outer success with a per-device failure is rejected. None of these cloud acknowledgements is promoted into confirmed AC state.

Representative synthetic tests exercise the captured shape without copying private IDs or tickets, including outer-success/per-device-failure and malformed/ambiguous/mismatched responses. The client/test compilation passed after this change; the main agent runs the final device test suite.

The main agent also verified a reversible target-setting change through the actual Android app: 19°C → 19.5°C → 19°C, with reported device feedback and the AC remaining off. This validates target-setting synchronization in that tested condition and preserves the original target. It does not validate compressor operation, cooling/heating transitions or every exposed advanced control.
