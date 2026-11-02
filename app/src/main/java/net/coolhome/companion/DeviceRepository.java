package net.coolhome.companion;

import android.os.*;
import java.util.*;
import java.util.concurrent.*;
import net.coolhome.core.*;
import org.json.*;

/** One owned stream, poll fallback and serialized command lane for one selected AC. */
public final class DeviceRepository implements AutoCloseable {
  public interface Listener {
    void changed(StateStore.Snapshot state, ModelProfile profile, String message);
  }

  private final String pk, dk, token, id;
  private final Listener listener;
  private final Handler main = new Handler(Looper.getMainLooper());
  private final ScheduledExecutorService work = Executors.newSingleThreadScheduledExecutor();
  private final StateStore store = new StateStore(SystemClock::elapsedRealtime, 90000, 18000);
  private final NetworkMonitor network;
  private long streamGeneration;
  private boolean routeAvailable = true;
  private final QuecReadClient reads;
  private final QuecControlClient writes;
  private QuecMqttStream events;
  private ModelProfile profile;
  private final Map<String, ModelProfile.Observation> observations = new LinkedHashMap<>();
  private final Map<String, ScheduledFuture<?>> dispatchJobs = new ConcurrentHashMap<>();
  private final Set<Long> pendingReads = new LinkedHashSet<>();
  private final Map<Long, Long> readIssued = new LinkedHashMap<>();
  private final Map<String, Object> desired = new ConcurrentHashMap<>();
  private final Set<String> preparing = ConcurrentHashMap.newKeySet();
  private long session, revision, lastEventTimestamp = -1, nextReadId = System.currentTimeMillis();
  private volatile boolean closed;
  private boolean ready, active = true;
  private String message = "Reading device capabilities…";
  private static final Set<String> OPTIONAL_BOOL =
      new HashSet<>(
          Arrays.asList("display", "eco", "strong_wind_switch", "silent_wind_switch", "sleep"));
  private static final Set<String> OPTIONAL_ENUM =
      new HashSet<>(Arrays.asList("fan_type", "horizontal"));

  public DeviceRepository(
      android.content.Context context, String token, String pk, String dk, Listener listener) {
    this.token = token;
    this.pk = pk;
    this.dk = dk;
    this.id = pk + ":" + dk;
    this.listener = listener;
    reads = new QuecReadClient(token);
    writes = new QuecControlClient(token);
    session = store.beginSession(id);
    network =
        new NetworkMonitor(
            context,
            available -> {
              if (!available) {
                reads.cancelRequests();
                writes.cancelRequests();
              }
              queue(() -> networkChanged(available));
            });
    work.execute(this::initialize);
    network.start();
    work.scheduleWithFixedDelay(this::tick, 1, 1, TimeUnit.SECONDS);
  }

  private void initialize() {
    if (closed || !active || !routeAvailable || events != null) return;
    if (initializationRetry != null) initializationRetry.cancel(false);
    try {
      profile = ModelProfile.fromTsl(reads.tsl(pk));
      Map<String, ModelProfile.Observation> cache =
          profile.decodeAttributes(reads.attributes(pk, dk));
      observations.putAll(cache);
      updateCapabilities();
      for (ModelProfile.Observation o : cache.values())
        if (o.valid)
          store.restoreCache(id, Collections.singletonMap(o.code, o.value), o.reportedAtMs);
      JSONObject user = reads.userInfo().getJSONObject("data");
      String uid = user.getString("uid");
      message = "Connecting to device feedback…";
      publish();
      final long stream = ++streamGeneration;
      events =
          new QuecMqttStream(
              token,
              uid,
              pk,
              dk,
              new QuecEventStream.Listener() {
                public void onCloud(boolean connected) {
                  queue(
                      () -> {
                        if (stream != streamGeneration) return;
                        store.setCloud(
                            connected ? StateStore.Cloud.CONNECTED : StateStore.Cloud.DISCONNECTED);
                        if (connected) {
                          pendingReads.clear();
                          readIssued.clear();
                          session = store.beginSession(id);
                          lastEventTimestamp = -1;
                          revision = 0;
                          ready = false;
                          message = "Cloud connected · awaiting AC feedback";
                        } else {
                          pendingReads.clear();
                          readIssued.clear();
                          desired.clear();
                          for (ScheduledFuture<?> job : dispatchJobs.values()) job.cancel(false);
                          dispatchJobs.clear();
                          session = store.beginSession(id);
                          ready = false;
                          message = "Cloud connection lost · last-known state only";
                        }
                        publish();
                      });
                }

                public void onMessage(JSONObject event) {
                  queue(
                      () -> {
                        if (stream == streamGeneration) event(event);
                      });
                }

                public void onError(String error) {
                  queue(
                      () -> {
                        if (stream != streamGeneration) return;
                        message = error;
                        publish();
                      });
                }
              });
      initialFailures = 0;
      events.start();
    } catch (Exception e) {
      message = "Device refresh unavailable: " + safe(e);
      publish();
      if (!closed && active && routeAvailable) {
        initialFailures = Math.min(5, initialFailures + 1);
        initializationRetry =
            work.schedule(this::initialize, Math.min(30, 1 << initialFailures), TimeUnit.SECONDS);
      }
    }
  }

  private void networkChanged(boolean available) {
    routeAvailable = available;
    if (!available) {
      ++streamGeneration;
      if (events != null) {
        events.close();
        events = null;
      }
      ready = false;
      store.setCloud(StateStore.Cloud.DISCONNECTED);
      session = store.beginSession(id);
      desired.clear();
      pendingReads.clear();
      readIssued.clear();
      for (ScheduledFuture<?> job : dispatchJobs.values()) job.cancel(false);
      dispatchJobs.clear();
      message = "Phone network unavailable · AC state unknown";
      if (active) publish();
    } else if (active && events == null) {
      message = "Network restored · refreshing AC feedback";
      publish();
      initialize();
    }
  }

  private void queue(Runnable r) {
    if (!closed)
      try {
        work.execute(
            () -> {
              if (!closed) r.run();
            });
      } catch (RejectedExecutionException ignored) {
      }
  }

  private void updateCapabilities() {
    if (profile == null) return;
    ModelProfile.Observation unit = observations.get("temp_unit");
    if ("pe12je".equals(pk) && unit != null && unit.valid && "0".equals(unit.value))
      profile =
          profile.verifyCelsiusRange(
              16, 31, 0.5, "Actual product panel pe12je v2.0.5 module933; temp_unit=0");
    Map<String, Capability> caps = new LinkedHashMap<>(profile.capabilities());
    ModelProfile.Property u = profile.properties.get("temp_unit");
    if (u != null)
      caps.put(
          "temp_unit",
          Capability.enumeration(
              false, u.enums.keySet(), "Device-reported temperature unit; never writable"));
    ModelProfile.Property curve = profile.properties.get("diy_sleep_switch");
    if (curve != null && "BOOL".equals(curve.dataType))
      caps.put(
          "diy_sleep_switch",
          Capability.bool(
              false,
              "Device-reported sleep-curve status; never automatically disables a cloud task"));
    if (!"pe12je".equals(pk)) {
      for (Map.Entry<String, Capability> entry : new ArrayList<>(caps.entrySet())) {
        Capability cap = entry.getValue();
        if (!cap.writable) continue;
        if (cap.kind == Capability.Kind.BOOLEAN)
          caps.put(entry.getKey(), Capability.bool(false, "Unverified product model; read only"));
        else if (cap.kind == Capability.Kind.ENUM)
          caps.put(
              entry.getKey(),
              Capability.enumeration(false, cap.values, "Unverified product model; read only"));
        else if (cap.kind == Capability.Kind.NUMBER && cap.minimum != null && cap.maximum != null)
          caps.put(
              entry.getKey(),
              Capability.number(
                  false,
                  cap.minimum,
                  cap.maximum,
                  cap.step,
                  "Unverified product model; read only"));
      }
    }
    store.setCapabilities(id, caps);
  }

  private void event(JSONObject envelope) {
    try {
      if ("subscribe_resp".equals(envelope.optString("cmd"))) {
        requestRead();
        return;
      }
      if (profile == null) return;
      expireReads();
      DeviceFeedback.Feedback f =
          DeviceFeedback.parse(
              envelope, pk, dk, pendingReads, lastEventTimestamp, System.currentTimeMillis());
      if (f == null) return;
      lastEventTimestamp = f.timestamp;
      if (f.readId > 0) {
        pendingReads.remove(f.readId);
        readIssued.remove(f.readId);
      }
      if (!f.propertyReport) {
        if (f.online != null)
          store.connectivity(
              id,
              session,
              ++revision,
              f.online ? StateStore.Connectivity.ONLINE : StateStore.Connectivity.OFFLINE);
        if (Boolean.FALSE.equals(f.online)) {
          ready = false;
          pendingReads.clear();
          readIssued.clear();
          message = "AC reported offline";
        } else if (Boolean.TRUE.equals(f.online) && pendingReads.isEmpty()) {
          lastReadAt = 0;
          requestRead();
        }
        publish();
        return;
      }
      JSONArray rows = new JSONArray();
      for (Map.Entry<String, Object> e : f.raw.entrySet())
        rows.put(
            new JSONObject()
                .put("code", e.getKey())
                .put("value", e.getValue())
                .put("createTime", f.timestamp));
      Map<String, ModelProfile.Observation> decoded = profile.decodeRows(rows);
      observations.putAll(decoded);
      Set<String> verifiedBool = new LinkedHashSet<>();
      Map<String, Set<String>> verifiedEnum = new LinkedHashMap<>();
      for (String code : f.raw.keySet()) {
        ModelProfile.Observation o = decoded.get(code);
        if (o == null || !o.valid) continue;
        if (OPTIONAL_BOOL.contains(code)) verifiedBool.add(code);
        if (OPTIONAL_ENUM.contains(code)) {
          ModelProfile.Property p = profile.properties.get(code);
          if (p != null) verifiedEnum.put(code, new LinkedHashSet<>(p.enums.keySet()));
        }
      }
      if (!verifiedBool.isEmpty() || !verifiedEnum.isEmpty())
        profile =
            profile.verifyModelControls(
                verifiedBool,
                verifiedEnum,
                "Product TSL plus actual matching device READRESP/report; advanced setting"
                    + " execution still verified per command");
      updateCapabilities();
      Map<String, Object> values = new LinkedHashMap<>();
      for (Map.Entry<String, ModelProfile.Observation> e : decoded.entrySet())
        values.put(e.getKey(), e.getValue().value);
      store.report(
          id, session, ++revision, values, f.timestamp, true, StateStore.Evidence.DEVICE_REPORTED);

      ready = true;
      message = "AC feedback received";
      publish();
    } catch (Exception e) {
      message = "Malformed device event ignored";
      publish();
    }
  }

  private long lastReadAt;
  private int initialFailures;
  private ScheduledFuture<?> initializationRetry;
  private String lastPublished = "";

  private void requestRead() {
    if (events == null || profile == null || !active) return;
    long now = SystemClock.elapsedRealtime();
    if (now - lastReadAt < 1500) return;
    long request = ++nextReadId;
    String[] codes = {
      "switch",
      "temp_set",
      "room_temp",
      "mode",
      "fan_speed",
      "temp_unit",
      "display",
      "fan_type",
      "horizontal",
      "eco",
      "strong_wind_switch",
      "silent_wind_switch",
      "sleep",
      "diy_sleep_switch"
    };
    pendingReads.add(request);
    readIssued.put(request, SystemClock.elapsedRealtime());
    if (events.requestRead(codes, request)) {
      lastReadAt = now;
      while (pendingReads.size() > 8) pendingReads.remove(pendingReads.iterator().next());
    } else {
      pendingReads.remove(request);
      readIssued.remove(request);
    }
  }

  private void expireReads() {
    long now = SystemClock.elapsedRealtime();
    Iterator<Long> iterator = pendingReads.iterator();
    while (iterator.hasNext()) {
      long id = iterator.next();
      Long issued = readIssued.get(id);
      if (issued == null || now - issued > 15000) {
        iterator.remove();
        readIssued.remove(id);
      }
    }
  }

  private void tick() {
    if (closed) return;
    store.tick();
    expireReads();
    boolean pending = false;
    for (StateStore.Command c : store.snapshot(id).commands)
      if (c.isPending()) {
        pending = true;
        break;
      }
    // Partial room-temperature reports must not defer refresh of unchanged control properties.
    if (active && SystemClock.elapsedRealtime() - lastReadAt >= (pending ? 2000 : 60000))
      requestRead();
    if (active) publish();
  }

  public void refresh() {
    queue(this::requestRead);
  }

  public void command(String code, Object value) {
    if (closed) return;
    if (code == null || value == null)
      throw new IllegalArgumentException("A setting value is required");
    desired.put(code, value);
    queue(() -> scheduleDispatch(code, 160));
  }

  public boolean isQueued(String code) {
    return desired.containsKey(code);
  }

  public boolean hasOutstanding(String code) {
    if (desired.containsKey(code) || preparing.contains(code)) return true;
    for (StateStore.Command c : store.snapshot(id).commands)
      if (code.equals(c.field) && c.isPending()) return true;
    return false;
  }

  private void scheduleDispatch(String code, long delay) {
    ScheduledFuture<?> old = dispatchJobs.remove(code);
    if (old != null) old.cancel(false);
    dispatchJobs.put(code, work.schedule(() -> dispatch(code), delay, TimeUnit.MILLISECONDS));
  }

  private void dispatch(String code) {
    dispatchJobs.remove(code);
    if (!desired.containsKey(code)) return;
    for (StateStore.Command pending : store.snapshot(id).commands)
      if (pending.isPending()) {
        scheduleDispatch(code, 250);
        return;
      }
    preparing.add(code);
    Object requested = desired.remove(code);
    List<StateStore.Command> commands = new ArrayList<>();
    try {
      if (profile == null || !ready)
        throw new IllegalStateException("Wait for current AC feedback before changing a setting");
      StateStore.Snapshot current = store.snapshot(id);
      Map<String, Object> confirmed = new LinkedHashMap<>();
      for (Map.Entry<String, StateStore.Field> e : current.fields.entrySet())
        if (e.getValue().freshness == StateStore.Freshness.CONFIRMED)
          confirmed.put(e.getKey(), e.getValue().value);
      Map<String, Object> changes = new LinkedHashMap<>();
      changes.put(code, requested);
      if ((code.equals("eco") && Boolean.TRUE.equals(requested))
          || code.equals("fan_speed")
          || code.equals("strong_wind_switch")
          || code.equals("silent_wind_switch")
          || code.equals("sleep")) {
        if (Boolean.TRUE.equals(confirmed.get("diy_sleep_switch")))
          throw new IllegalStateException(
              "A sleep curve is active; no cloud automation was changed");
      }
      if (code.equals("eco") && Boolean.TRUE.equals(requested)) {
        if (!"1".equals(confirmed.get("mode")))
          throw new IllegalStateException("Eco is supported in cooling mode only");
        changes.put("temp_set", 27d);
        changes.put("fan_speed", "0");
        changes.put("strong_wind_switch", false);
        changes.put("silent_wind_switch", false);
        changes.put("sleep", false);
      }
      if (code.equals("fan_speed")) {
        if ("3".equals(confirmed.get("mode")) || Boolean.TRUE.equals(confirmed.get("eco")))
          throw new IllegalStateException("Fan speed is automatic during Dry or Eco mode");
        changes.put("strong_wind_switch", false);
        changes.put("silent_wind_switch", false);
      }
      if (code.equals("strong_wind_switch") && Boolean.TRUE.equals(requested)) {
        if (Boolean.TRUE.equals(confirmed.get("eco")))
          throw new IllegalStateException("Turn off Eco before enabling Turbo");
        changes.put("silent_wind_switch", false);
      }
      if (code.equals("silent_wind_switch") && Boolean.TRUE.equals(requested)) {
        if (Boolean.TRUE.equals(confirmed.get("eco")))
          throw new IllegalStateException("Turn off Eco before changing Quiet mode");
        changes.put("strong_wind_switch", false);
      }
      Map<String, Object> wire = new LinkedHashMap<>();
      for (Map.Entry<String, Object> change : changes.entrySet()) {
        Object typed = profile.validateCommand(change.getKey(), change.getValue(), confirmed);
        commands.add(store.submit(id, change.getKey(), typed));
        wire.put(
            change.getKey(),
            profile.properties.get(change.getKey()).dataType.equals("ENUM")
                ? Integer.valueOf(typed.toString())
                : typed);
      }
      preparing.remove(code);
      message = "Sending setting · awaiting device confirmation";
      publish();
      writes.submitProperties(pk, dk, wire);
      for (StateStore.Command c : commands) store.submitted(c.id);
      message = "Request accepted · waiting for AC feedback";
      lastReadAt = 0;
      requestRead();
      publish();
    } catch (Exception e) {
      preparing.remove(code);
      for (StateStore.Command c : commands)
        store.fail(c.id, "Submission failed or outcome unknown: " + safe(e));
      message = safe(e);
      publish();
    }
  }

  public void active(boolean value) {
    queue(
        () -> {
          active = value;
          if (value) {
            if (events == null) initialize();
            else {
              lastReadAt = 0;
              requestRead();
            }
          } else {
            desired.clear();
            for (ScheduledFuture<?> job : dispatchJobs.values()) job.cancel(false);
            dispatchJobs.clear();
            pendingReads.clear();
            readIssued.clear();
            ++streamGeneration;
            if (events != null) {
              events.close();
              events = null;
            }
            ready = false;
            store.setCloud(StateStore.Cloud.DISCONNECTED);
            session = store.beginSession(id);
          }
          if (active) publish();
        });
  }

  private void publish() {
    if (closed) return;
    StateStore.Snapshot s = store.snapshot(id);
    ModelProfile p = profile;
    String m = message;
    StringBuilder signature =
        new StringBuilder(m).append(s.cloud).append(s.connectivity).append(s.lastConfirmedAtMs);
    for (Map.Entry<String, StateStore.Field> e : s.fields.entrySet())
      signature
          .append(e.getKey())
          .append(e.getValue().value)
          .append(e.getValue().freshness)
          .append(e.getValue().cachedValue);
    for (StateStore.Command c : s.commands) signature.append(c.id).append(c.status).append(c.error);
    String key = signature.toString();
    if (key.equals(lastPublished)) return;
    lastPublished = key;
    main.post(
        () -> {
          if (!closed) listener.changed(s, p, m);
        });
  }

  private static String safe(Exception e) {
    String s = e.getMessage();
    return s == null ? "Request failed" : s;
  }

  @Override
  public void close() {
    closed = true;
    network.close();
    main.removeCallbacksAndMessages(null);
    if (events != null) events.close();
    reads.close();
    writes.close();
    work.shutdownNow();
    desired.clear();
  }
}
