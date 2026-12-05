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

  private final String pk, dk, id;
  private final TokenSource tokens;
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
  /** Product whose official panel (v2.0.5) was reverse-engineered; its rules are mirrored here. */
  static final String PANEL_PRODUCT = "pe12je";
  /**
   * Switches the official panel's "More" sheet offers for this product (module 1308), plus the
   * beep it writes on power-off. Enabled from that evidence; each change still needs AC feedback.
   */
  public static final Set<String> PANEL_BOOL =
      new HashSet<>(
          Arrays.asList(
              "health",
              "dry",
              "cleaning",
              "sterilize",
              "air_conditioning_buzzer",
              // Written by the panel's sleep-curve list when a curve is enabled/disabled (1718).
              "diy_sleep_switch",
              // Aux heat: More sheet, Heat mode with the AC on only (module 1308).
              "heat"));

  /**
   * The panel's custom More switches (module 804 S()): any read-write BOOL whose code ends in
   * "_more" is offered in the More sheet, usable while the AC is on.
   */
  public static boolean isCustomSwitch(ModelProfile.Property p) {
    return p != null
        && p.declaredWritable
        && "BOOL".equals(p.dataType)
        && QuecControlClient.isCustomSwitch(p.code);
  }
  /** Schema choice settings: become controls only once this AC itself reports a value. */
  public static final Set<String> EXTRA_ENUM =
      new HashSet<>(
          Arrays.asList(
              "temp_display_mode",
              "sound_source_location",
              "rwzone_set",
              "lwzone_set",
              "fresh_air_damper_setting"));
  /** Manual changes that, as in the official panel, stop a running sleep curve. */
  public static final Set<String> CURVE_STOPPERS =
      new HashSet<>(
          Arrays.asList(
              "temp_set", "mode", "fan_speed", "strong_wind_switch", "silent_wind_switch", "eco"));
  /** Other schema switches: become controls only once this AC itself reports a value. */
  public static final Set<String> EXTRA_BOOL =
      new HashSet<>(
          Arrays.asList(
              "child_lock",
              "3d_air",
              "new_trend",
              "wind_region",
              "voice_switch",
              "rwarea_rl_sweep",
              "rwarea_ud_sweep",
              "lwarea_rl_sweep",
              "lwarea_ud_sweep"));
  private long lastWideReadAt;

  /** The TSL countdown (FLOAT hours) and the AC's own remote-control countdown flags. */
  public static final String COUNTDOWN = "countdown";

  public static final Set<String> COUNTDOWN_FLAGS =
      new HashSet<>(
          Arrays.asList(
              "remote_control_countdown_switch_close", "remote_control_countdown_switch_open"));

  /** Codes the dedicated screens own; everything else declared RW goes to "More settings". */
  public static final Set<String> HANDLED;

  static {
    Set<String> h =
        new HashSet<>(
            Arrays.asList("switch", "mode", "fan_speed", "temp_set", "temp_unit", "room_temp"));
    h.addAll(PANEL_BOOL);
    h.addAll(OPTIONAL_BOOL);
    h.addAll(OPTIONAL_ENUM);
    h.addAll(EXTRA_ENUM);
    h.addAll(EXTRA_BOOL);
    h.addAll(COUNTDOWN_FLAGS);
    HANDLED = Collections.unmodifiableSet(h);
  }

  /** A generic "More settings" control (or the countdown): RW, inline type, not denied or handled. */
  public static boolean isGeneric(ModelProfile.Property p) {
    return ModelProfile.isGenericCandidate(p)
        && !HANDLED.contains(p.code)
        && !QuecControlClient.isCustomSwitch(p.code);
  }

  private static final String GENERIC_EVIDENCE =
      "Official universal TSL panel (quec-universal-panel module 1177): declared RW in the product"
          + " TSL and reported by this AC; each change still needs AC feedback";

  /** Last valid STRUCT reports (fault…), which the state store cannot hold. */
  private volatile Map<String, ModelProfile.Observation> structs = Collections.emptyMap();

  public Map<String, ModelProfile.Observation> structs() {
    return structs;
  }

  private void rememberStructs() {
    Map<String, ModelProfile.Observation> next = new LinkedHashMap<>();
    for (ModelProfile.Observation o : observations.values()) {
      ModelProfile.Property p = profile == null ? null : profile.properties.get(o.code);
      if (o.valid && p != null && "STRUCT".equals(p.dataType)) next.put(o.code, o);
    }
    structs = Collections.unmodifiableMap(next);
  }

  public DeviceRepository(
      android.content.Context context, String token, String pk, String dk, Listener listener) {
    this(context, TokenSource.fixed(token), pk, dk, listener);
  }

  public DeviceRepository(
      android.content.Context context,
      TokenSource tokens,
      String pk,
      String dk,
      Listener listener) {
    this.tokens = tokens;
    this.pk = pk;
    this.dk = dk;
    this.id = pk + ":" + dk;
    this.listener = listener;
    reads = new QuecReadClient(tokens);
    writes = new QuecControlClient(tokens);
    session = store.beginSession(id);
    network =
        new NetworkMonitor(
            context,
            new NetworkMonitor.Listener() {
              public void onNetwork(boolean available) {
                if (!available) {
                  reads.cancelRequests();
                  writes.cancelRequests();
                }
                queue(() -> networkChanged(available));
              }

              public void onSwitched() {
                // The old socket is bound to the network that just went away.
                queue(() -> reconnect(true));
              }
            });
    work.execute(this::initialize);
    network.start();
    work.scheduleWithFixedDelay(this::tick, 1, 1, TimeUnit.SECONDS);
  }

  private void initialize() {
    if (closed || !active || !routeAvailable || events != null) return;
    if (initializationRetry != null) initializationRetry.cancel(false);
    try {
      if (profile == null) loadProfile();
      if (uid == null) uid = reads.userInfo().getJSONObject("data").getString("uid");
      openStream();
      initialFailures = 0;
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

  private String uid;

  /** Model schema plus the cloud's cached values. All or nothing: a failure leaves no profile. */
  private void loadProfile() throws Exception {
    try {
      loadProfileSteps();
    } catch (Exception e) {
      profile = null;
      throw e;
    }
  }

  private void loadProfileSteps() throws Exception {
    {
      ModelProfile loaded = ModelProfile.fromTsl(reads.tsl(pk));
      profile = loaded;
      if (PANEL_PRODUCT.equals(pk)) {
        Set<String> panel = new LinkedHashSet<>();
        for (String code : PANEL_BOOL) {
          ModelProfile.Property p = profile.properties.get(code);
          if (p != null
              && p.declaredWritable
              && "BOOL".equals(p.dataType)
              && !ModelProfile.isDenied(code)) panel.add(code);
        }
        for (ModelProfile.Property p : profile.properties.values())
          if (isCustomSwitch(p) && !ModelProfile.isDenied(p.code)) panel.add(p.code);
        if (!panel.isEmpty())
          profile =
              profile.verifyModelControls(
                  panel,
                  Collections.emptyMap(),
                  "Official product panel pe12je v2.0.5 More sheet (module 1308); each change"
                      + " still needs AC feedback");
      }
      Map<String, ModelProfile.Observation> cache =
          profile.decodeAttributes(reads.attributes(pk, dk));
      observations.putAll(cache);
      rememberStructs();
      updateCapabilities();
      for (ModelProfile.Observation o : cache.values())
        if (o.valid)
          store.restoreCache(id, Collections.singletonMap(o.code, o.value), o.reportedAtMs);
    }
  }

  private void openStream() {
    {
      message = "Connecting…";
      publish();
      final long stream = ++streamGeneration;
      events =
          new QuecMqttStream(
              tokens,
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
                          lastReadAt = 0;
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
                          message = "Cloud connection lost · reconnecting";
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
      events.start();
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
      store.setCloud(StateStore.Cloud.UNKNOWN);
      message = "Network restored · reconnecting";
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
    String reportedUnit =
        unit != null && unit.valid && ("0".equals(unit.value) || "1".equals(unit.value))
            ? unit.value.toString()
            : null;
    if ("pe12je".equals(pk) && reportedUnit != null) {
      // Module 933 gives both branches (16–31 step 0.5 / 61–88 step 1); each is used only while
      // the AC itself reports that unit, and the unit toggle (1308) needs both.
      profile =
          profile.verifyCelsiusRange(
              16, 31, 0.5, "Actual product panel pe12je v2.0.5 module933; temp_unit=0");
      try {
        profile =
            profile
                .verifyFahrenheitRange(
                    61, 88, 1, "Actual product panel pe12je v2.0.5 module933; temp_unit=1")
                .verifyTemperatureUnitControl(
                    "Official product panel pe12je v2.0.5 More sheet unit toggle (module 1308);"
                        + " each change still needs AC feedback");
      } catch (IllegalArgumentException e) {
        // Schema without the °F envelope or a writable unit: unit stays read-only.
      }
    }
    Map<String, Capability> base = profile.capabilities(reportedUnit);
    Map<String, Capability> caps = new LinkedHashMap<>(base);
    // Values this AC reports but that have no verified control are still shown, read only.
    for (ModelProfile.Observation o : observations.values()) {
      Capability c = caps.get(o.code);
      if (!o.valid || c == null || c.confidence != Capability.Confidence.CANDIDATE) continue;
      Capability read = profile.readCapability(o.code);
      if (read != null) caps.put(o.code, read);
    }
    ModelProfile.Property u = profile.properties.get("temp_unit");
    if (u != null && !u.controlEnabled)
      caps.put(
          "temp_unit",
          Capability.enumeration(
              false, u.enums.keySet(), "Device-reported temperature unit; not verified writable"));
    ModelProfile.Property curve = profile.properties.get("diy_sleep_switch");
    if (curve != null && "BOOL".equals(curve.dataType) && !PANEL_PRODUCT.equals(pk))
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
    // Generic controls come from the official universal panel's rules, for every product.
    for (ModelProfile.Property p : profile.properties.values())
      if (p.controlEnabled && isGeneric(p) && base.get(p.code) != null)
        caps.put(p.code, base.get(p.code));
    store.setCapabilities(id, caps);
  }

  private void event(JSONObject envelope) {
    try {
      if ("subscribe_resp".equals(envelope.optString("cmd"))) {
        subscribedAt = SystemClock.elapsedRealtime();
        lastReadAt = 0;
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
      if (f.eventLevel != null) {
        onDeviceEvent(f);
        publish();
        return;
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
      for (Map.Entry<String, Object> e : f.nested.entrySet())
        rows.put(
            new JSONObject()
                .put("code", e.getKey())
                .put("value", e.getValue())
                .put("createTime", f.timestamp));
      for (Map.Entry<String, Object> e : f.raw.entrySet())
        rows.put(
            new JSONObject()
                .put("code", e.getKey())
                .put("value", e.getValue())
                .put("createTime", f.timestamp));
      Map<String, ModelProfile.Observation> decoded = profile.decodeRows(rows);
      observations.putAll(decoded);
      rememberStructs();
      Set<String> generic = new LinkedHashSet<>();
      for (String code : f.raw.keySet()) {
        ModelProfile.Observation o = decoded.get(code);
        ModelProfile.Property p = profile.properties.get(code);
        if (o != null && o.valid && isGeneric(p) && !p.controlEnabled) generic.add(code);
      }
      if (!generic.isEmpty()) {
        try {
          profile = profile.verifyGenericControls(generic, GENERIC_EVIDENCE);
        } catch (IllegalArgumentException e) {
          // A malformed number spec stays read-only.
        }
      }
      Set<String> verifiedBool = new LinkedHashSet<>();
      Map<String, Set<String>> verifiedEnum = new LinkedHashMap<>();
      for (String code : f.raw.keySet()) {
        ModelProfile.Observation o = decoded.get(code);
        if (o == null || !o.valid) continue;
        if (OPTIONAL_BOOL.contains(code) || EXTRA_BOOL.contains(code)) {
          ModelProfile.Property p = profile.properties.get(code);
          if (p != null
              && p.declaredWritable
              && "BOOL".equals(p.dataType)
              && !ModelProfile.isDenied(code)) verifiedBool.add(code);
        }
        if (OPTIONAL_ENUM.contains(code) || EXTRA_ENUM.contains(code)) {
          ModelProfile.Property p = profile.properties.get(code);
          if (p != null && !ModelProfile.isDenied(code))
            verifiedEnum.put(code, new LinkedHashSet<>(p.enums.keySet()));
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
      lastReportAt = SystemClock.elapsedRealtime();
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
    requestExtraRead(codes);
    requestWideRead(now, codes);
  }

  /**
   * A separate read, with each status read, of the other settings this AC has already reported
   * (More settings, countdown, energy, alarms, extra controls), so they stay fresh rather than
   * going stale between the 10-minute wide reads. Codes it never reported are never asked for here.
   */
  private void requestExtraRead(String[] main) {
    Set<String> skip = new HashSet<>(Arrays.asList(main));
    Set<String> extra = new LinkedHashSet<>();
    for (ModelProfile.Observation o : observations.values()) {
      ModelProfile.Property p = profile.properties.get(o.code);
      if (!o.valid || p == null || skip.contains(o.code) || ModelProfile.isDenied(o.code)) continue;
      if ((p.controlEnabled && isGeneric(p))
          || COUNTDOWN.equals(o.code)
          || COUNTDOWN_FLAGS.contains(o.code)
          || EXTRA_BOOL.contains(o.code)
          || EXTRA_ENUM.contains(o.code)
          || ENERGY.contains(o.code)
          || "STRUCT".equals(p.dataType)) extra.add(o.code);
    }
    if (extra.isEmpty()) return;
    long request = ++nextReadId;
    pendingReads.add(request);
    readIssued.put(request, SystemClock.elapsedRealtime());
    List<String> list = new ArrayList<>(extra);
    if (!events.requestRead(list.subList(0, Math.min(60, list.size())).toArray(new String[0]), request)) {
      pendingReads.remove(request);
      readIssued.remove(request);
    }
  }

  /** Live energy readings shown when reported (no official chart parameters are known). */
  public static final Set<String> ENERGY =
      new HashSet<>(Arrays.asList("load_power_consumption", "power", "electricity", "running_time"));

  /** The latest WARN/ERROR device event (e.g. TSL fault_event), as the AC sent it. */
  public static final class Alarm {
    public final String code, name, level;
    /** What it says: raised fault members etc., by TSL name (may be empty). */
    public final List<String> messages;
    public final long atMs;

    Alarm(String code, String name, String level, List<String> messages, long atMs) {
      this.code = code;
      this.name = name;
      this.level = level;
      this.messages = Collections.unmodifiableList(new ArrayList<>(messages));
      this.atMs = atMs;
    }
  }

  private volatile Alarm alarm;

  public Alarm alarm() {
    return alarm;
  }

  /**
   * A device event (MATTR INFO/WARN/ERROR). Outputs that are properties (fault_event outputs the
   * fault STRUCT, TSL $ref id 48) update that property's last report; WARN/ERROR also raise the
   * alarm banner. Events never confirm commands or change control state.
   */
  private void onDeviceEvent(DeviceFeedback.Feedback f) throws JSONException {
    for (ModelProfile.EventReport r : profile.decodeEvents(f.nested)) {
      JSONArray rows = new JSONArray();
      for (Map.Entry<String, Object> o : r.outputs.entrySet()) {
        ModelProfile.Property p = profile.properties.get(o.getKey());
        ModelProfile.Observation old = observations.get(o.getKey());
        if (!"STRUCT".equals(p.dataType) || old != null && old.reportedAtMs > f.timestamp) continue;
        rows.put(new JSONObject().put("code", o.getKey()).put("value", o.getValue()).put("createTime", f.timestamp));
      }
      if (rows.length() > 0) {
        observations.putAll(profile.decodeRows(rows));
        rememberStructs();
      }
      if (!"INFO".equals(f.eventLevel))
        alarm = new Alarm(r.event.code, r.event.name, f.eventLevel, profile.eventMessages(r), f.timestamp);
    }
  }

  /**
   * A separate read for every other property in the schema, so we learn what this AC really
   * supports without risking the main status read. Once per connection, then every 10 minutes.
   */
  private void requestWideRead(long now, String[] already) {
    if (lastWideReadAt != 0 && now - lastWideReadAt < 600000) return;
    Set<String> skip = new HashSet<>(Arrays.asList(already));
    List<String> wide = new ArrayList<>();
    for (ModelProfile.Property p : profile.properties.values())
      if (!skip.contains(p.code) && p.code.matches("[A-Za-z0-9_]{1,128}")) wide.add(p.code);
    if (wide.isEmpty()) return;
    long request = ++nextReadId;
    pendingReads.add(request);
    readIssued.put(request, SystemClock.elapsedRealtime());
    if (events.requestRead(wide.subList(0, Math.min(120, wide.size())).toArray(new String[0]), request))
      lastWideReadAt = now;
    else {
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
    supervise();
    if (active) publish();
  }

  private long lastReportAt, subscribedAt, lastKickAt, terminalAt;

  /**
   * Keeps the link healthy without the user leaving the app: rebuilds a stream that stopped,
   * asks a freshly connected AC for its state on a short ladder, and re-asks an AC that went
   * quiet. Never resends a command.
   */
  private void supervise() {
    if (closed || !active || !routeAvailable) return;
    long now = SystemClock.elapsedRealtime();
    if (events != null && events.isTerminal()) {
      ++streamGeneration;
      events.close();
      events = null;
      terminalAt = now;
      store.setCloud(StateStore.Cloud.DISCONNECTED);
      message = "Session expired · sign in again";
      publish();
      return;
    }
    if (events == null) {
      boolean waiting = initializationRetry != null && !initializationRetry.isDone();
      // After a lost session, try again at most every 30 s (a sign-in elsewhere may fix it).
      if (!waiting && now - terminalAt > 30000) initialize();
      return;
    }
    if (!events.isConnected()) return; // the stream's own backoff, or a kick, reconnects it
    boolean heard = lastReportAt > subscribedAt;
    if (!heard) {
      // Just connected: ask at once (subscribe), then every 3 s for 20 s, then every 20 s.
      long gap = now - subscribedAt < 20000 ? 3000 : 20000;
      if (now - lastReadAt >= gap) {
        lastReadAt = 0;
        requestRead();
      }
    } else if (now - lastReportAt > 75000 && now - lastReadAt >= 15000) {
      // Gone quiet: ask again before its values go stale (90 s).
      lastReadAt = 0;
      requestRead();
    }
  }

  /**
   * Reconnect now if not connected, else read now. Used by screen entry, Refresh/Retry, taps while
   * not live and network switches. [force] also replaces a connected stream (new network).
   */
  private void reconnect(boolean force) {
    if (closed || !active || !routeAvailable) return;
    long now = SystemClock.elapsedRealtime();
    if (!force && now - lastKickAt < 2000) return;
    lastKickAt = now;
    if (events != null && (force || events.isTerminal())) {
      ++streamGeneration;
      events.close();
      events = null;
      store.setCloud(StateStore.Cloud.UNKNOWN);
      session = store.beginSession(id);
      ready = false;
      desired.clear();
      pendingReads.clear();
      readIssued.clear();
      for (ScheduledFuture<?> job : dispatchJobs.values()) job.cancel(false);
      dispatchJobs.clear();
    }
    if (events == null) {
      if (initializationRetry != null) initializationRetry.cancel(false);
      initialFailures = 0;
      terminalAt = 0;
      message = "Connecting…";
      publish();
      initialize();
    } else if (events.isConnected()) {
      lastReadAt = 0;
      requestRead();
    } else events.reconnectNow();
  }

  /** Reconnects now if the link is down, otherwise asks the AC for its state now. */
  public void refresh() {
    queue(() -> reconnect(false));
  }

  public void command(String code, Object value) {
    if (closed) return;
    if (code == null || value == null)
      throw new IllegalArgumentException("A setting value is required");
    desired.put(code, value);
    // Not live: nudge the link back now. The command itself still waits for real feedback and is
    // never queued for later.
    if (events == null || !events.isConnected() || !ready) queue(() -> reconnect(false));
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
    // Changes go one at a time, except that a newer choice for the same setting replaces the
    // one still waiting (the store marks it superseded), so a choice can always be changed.
    for (StateStore.Command pending : store.snapshot(id).commands)
      if (pending.isPending() && !code.equals(pending.field)) {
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
      // Side effects validated outside the usual per-unit rules and sent, not tracked.
      Map<String, Object> presized = new LinkedHashMap<>();
      String unit = confirmed.get("temp_unit") == null ? null : confirmed.get("temp_unit").toString();
      if (code.equals("temp_unit")) {
        // Official More sheet (1308): temp_unit plus the target re-expressed in the new unit.
        // If the AC's target didn't fit its old unit (so isn't confirmed), use its own last report.
        Object target = confirmed.get("temp_set");
        ModelProfile.Observation reportedTarget = observations.get("temp_set");
        if (target == null && reportedTarget != null && reportedTarget.valid)
          target = reportedTarget.value;
        Map<String, Object> pair = PanelBodies.unitSwitch(profile, requested.toString(), target);
        presized.put("temp_set", pair.get("temp_set"));
        unit = requested.toString();
      }
      if (Boolean.TRUE.equals(confirmed.get("diy_sleep_switch"))) {
        // Official panel (1717): normal Sleep can't start while a curve runs.
        if (code.equals("sleep") && Boolean.TRUE.equals(requested))
          throw new IllegalStateException("A sleep curve is running. Stop it before using Sleep.");
        // Official panel (1330/1373): a manual change stops the curve and clears its flag.
        if (CURVE_STOPPERS.contains(code)) also(changes, "diy_sleep_switch", false);
      }
      panelRules(code, requested, confirmed, changes);
      if (code.equals("eco")) {
        // Official (1330): the Eco tile works in Cool mode only, both ways.
        if (!"1".equals(confirmed.get("mode")))
          throw new IllegalStateException("Eco is supported in cooling mode only");
        if (Boolean.TRUE.equals(requested)) {
          changes.put("silent_wind_switch", false);
          changes.put("strong_wind_switch", false);
          changes.put("fan_speed", "0");
          // parseTemperature(27, unit): 27 °C, or 80 °F from the panel's table.
          changes.put("temp_set", PanelBodies.inUnit(27, unit));
          changes.put("sleep", false);
          also(changes, "air_conditioning_buzzer", true);
          also(changes, "diy_sleep_switch", false);
        }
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
      // Module 1373 writes temp_unit beside every temp_set; done here for °F so °C is unchanged.
      // Sent, not tracked: the unit isn't changing, so it shouldn't show as a pending setting.
      if ("1".equals(unit)
          && changes.containsKey("temp_set")
          && !changes.containsKey("temp_unit")) {
        ModelProfile.Property u = profile.properties.get("temp_unit");
        if (u != null && u.controlEnabled) presized.put("temp_unit", 1);
      }
      for (String key : presized.keySet()) changes.remove(key);
      Map<String, Object> wire = new LinkedHashMap<>();
      for (Map.Entry<String, Object> change : changes.entrySet()) {
        Object typed = profile.validateCommand(change.getKey(), change.getValue(), confirmed);
        // Track (and await confirmation of) the setting asked for and any side effect the AC
        // reports; side effects it never reports are sent like the official app, not tracked.
        if (change.getKey().equals(code) || confirmed.containsKey(change.getKey()))
          commands.add(store.submit(id, change.getKey(), typed));
        String type = profile.properties.get(change.getKey()).dataType;
        wire.put(
            change.getKey(),
            type.equals("ENUM")
                ? Integer.valueOf(typed.toString())
                : type.equals("INT") ? (Object) Long.valueOf(Math.round(((Number) typed).doubleValue())) : typed);
      }
      // The unit switch's target belongs to the new unit's range, so the old unit's capability
      // can't track it; the AC's next report confirms it.
      for (Map.Entry<String, Object> extra : presized.entrySet()) wire.put(extra.getKey(), extra.getValue());
      preparing.remove(code);
      message = "Sending setting · awaiting device confirmation";
      publish();
      writes.submitProperties(pk, dk, wire, profile);
      for (StateStore.Command c : commands) store.submitted(c.id);
      message = "Request accepted · waiting for AC feedback";
      lastReadAt = 0;
      requestRead();
      publish();
    } catch (TokenSource.SessionExpiredException e) {
      // The cloud refused the request on the session alone: provably not applied.
      preparing.remove(code);
      for (StateStore.Command c : commands) store.fail(c.id, "Not applied: " + e.getMessage());
      message = e.getMessage();
      publish();
    } catch (Exception e) {
      preparing.remove(code);
      for (StateStore.Command c : commands)
        store.fail(c.id, "Submission failed or outcome unknown: " + safe(e));
      message = safe(e);
      publish();
    }
  }

  /** Mirrors the official panel (pe12je v2.0.5, modules 1268 and 1308) for power and the More sheet. */
  private void panelRules(
      String code, Object requested, Map<String, Object> confirmed, Map<String, Object> changes) {
    boolean on = Boolean.TRUE.equals(confirmed.get("switch"));
    boolean wantOn = Boolean.TRUE.equals(requested);
    String mode = confirmed.get("mode") == null ? null : confirmed.get("mode").toString();
    // Panel (1330/1308/1373): with the AC off only power, the display light, the unit toggle and
    // the off-only cleaning cycles stay usable.
    if (!on && !OFF_OK.contains(code))
      throw new IllegalStateException("Turn the AC on to change this setting");
    switch (code) {
      case "switch":
        if (wantOn) {
          // Official: "turn on and exit self-clean?" (the screen confirms first), then this list.
          also(changes, "dry", false);
          also(changes, "health", false);
          also(changes, "cleaning", false);
          also(changes, "sterilize", false);
        } else {
          also(changes, "health", false);
          also(changes, "sleep", false);
          also(changes, "air_conditioning_buzzer", true);
          also(changes, "diy_sleep_switch", false);
        }
        break;
      case "health":
        if (wantOn && !on) throw new IllegalStateException("Turn the AC on to use Health");
        if (wantOn) {
          // Module 1308: Health clears Self-clean/57 °C (after a confirm on screen); off → dry off.
          for (String other : new String[] {"cleaning", "sterilize"})
            if (Boolean.TRUE.equals(confirmed.get(other))) also(changes, other, false);
          if (!on) also(changes, "dry", false);
        }
        break;
      case "heat":
        if (!on || !"2".equals(mode))
          throw new IllegalStateException("Aux heat works in Heat mode while the AC is on");
        break;
      case "mode":
        if (!on) throw new IllegalStateException("Turn the AC on to change the mode");
        if (mode != null && mode.equals(requested.toString())) break;
        for (Map.Entry<String, Object> e :
            PanelBodies.modeSideEffects(requested.toString(), confirmed).entrySet())
          also(changes, e.getKey(), e.getValue());
        break;
      case "sleep":
        if (wantOn) {
          if ("0".equals(mode) || "4".equals(mode))
            throw new IllegalStateException("Sleep isn't available in Auto or Fan mode");
          // Module 1717: Sleep on also clears the curve flag and Eco.
          also(changes, "diy_sleep_switch", false);
          also(changes, "eco", false);
        }
        break;
      case "fan_speed":
        if (!on) throw new IllegalStateException("Turn the AC on to change the fan");
        // Module 1331: Auto fan is unavailable in Fan mode.
        if ("4".equals(mode) && "0".equals(requested.toString()))
          throw new IllegalStateException("Fan mode needs a set fan speed");
        break;
      case "strong_wind_switch":
      case "silent_wind_switch":
        if (wantOn && "0".equals(mode))
          throw new IllegalStateException("Turbo and Quiet aren't available in Auto mode");
        break;
      case "fan_type":
        // Module 1330: comfort airflow (2/8/9/10) is unavailable in Auto and Fan; plain swing
        // (0/1) stays usable.
        if (("0".equals(mode) || "4".equals(mode))
            && !"0".equals(requested.toString())
            && !"1".equals(requested.toString()))
          throw new IllegalStateException("Comfort airflow isn't available in Auto or Fan mode");
        break;
      case "dry":
        if (!on || !("1".equals(mode) || "3".equals(mode)))
          throw new IllegalStateException("Dry works in Cool or Dry mode while the AC is on");
        break;
      case "cleaning":
      case "sterilize":
        if (wantOn) {
          if (on)
            throw new IllegalStateException(
                ("cleaning".equals(code) ? "Self-clean" : "57 °C sterilising") + " runs while the AC is off");
          also(changes, "dry", false);
          String other = "cleaning".equals(code) ? "sterilize" : "cleaning";
          if (Boolean.TRUE.equals(confirmed.get(other))) also(changes, other, false);
          if (Boolean.TRUE.equals(confirmed.get("health"))) also(changes, "health", false);
        }
        break;
      default:
        break;
    }
  }

  /** Usable while the AC is off: panel 1330 disables its tiles when off; 1308 keeps display/unit (offline-only) and the off-only cleaning cycles; 1268 hides the dial. */
  public static final Set<String> OFF_OK =
      new HashSet<>(
          Arrays.asList(
              "switch",
              "display",
              "temp_unit",
              "cleaning",
              "sterilize",
              "air_conditioning_buzzer",
              "diy_sleep_switch",
              // Inferred: the countdown is how an AC that is off is told to turn on later.
              COUNTDOWN));

  /** Adds a side-effect write only if this model's control for it is enabled. */
  private void also(Map<String, Object> changes, String code, Object value) {
    ModelProfile.Property p = profile.properties.get(code);
    if (p != null && p.controlEnabled && !changes.containsKey(code)) changes.put(code, value);
  }

  public void active(boolean value) {
    queue(
        () -> {
          active = value;
          if (value) {
            if (events == null) {
              store.setCloud(StateStore.Cloud.UNKNOWN);
              message = "Connecting…";
              initialize();
            }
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
    for (ModelProfile.Observation o : structs.values())
      signature.append(o.code).append(o.reportedAtMs).append(o.value);
    Alarm a = alarm;
    if (a != null) signature.append(a.code).append(a.atMs);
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
