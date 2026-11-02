package net.coolhome.core;

import java.util.*;

/** Serialized, transport-independent AC state reducer. All public methods are thread-safe. */
public final class StateStore {
  public interface TimeSource {
    long nowMs();
  }

  public enum Cloud {
    UNKNOWN,
    CONNECTED,
    DISCONNECTED
  }

  public enum Connectivity {
    UNKNOWN,
    ONLINE,
    OFFLINE
  }

  public enum Freshness {
    CONFIRMED,
    STALE,
    INVALID,
    UNAVAILABLE
  }

  public enum CommandStatus {
    PENDING,
    SUBMITTED,
    CONFIRMED,
    FAILED,
    TIMED_OUT,
    SUPERSEDED,
    CANCELLED
  }

  public enum Evidence {
    DEVICE_REPORTED,
    CLOUD_SHADOW
  }

  public static final class Field {
    public final Object value;
    public final Freshness freshness;
    public final long revision, lastConfirmedAtMs;
    public final Object cachedValue;
    public final long cachedAtMs;

    private Field(
        Object value,
        Freshness freshness,
        long revision,
        long lastConfirmedAtMs,
        Object cachedValue,
        long cachedAtMs) {
      this.value = value;
      this.freshness = freshness;
      this.revision = revision;
      this.lastConfirmedAtMs = lastConfirmedAtMs;
      this.cachedValue = cachedValue;
      this.cachedAtMs = cachedAtMs;
    }
  }

  public static final class Command {
    public final String id, deviceId, field;
    public final Object desiredValue;
    public final CommandStatus status;
    public final long createdAtMs, deadlineAtMs;
    public final String error;

    private Command(MutableCommand c) {
      id = c.id;
      deviceId = c.deviceId;
      field = c.field;
      desiredValue = c.value;
      status = c.status;
      createdAtMs = c.created;
      deadlineAtMs = c.deadline;
      error = c.error;
    }

    public boolean isPending() {
      return status == CommandStatus.PENDING || status == CommandStatus.SUBMITTED;
    }
  }

  public static final class Snapshot {
    public final String deviceId;
    public final Connectivity connectivity;
    public final Cloud cloud, local;
    public final long lastConfirmedAtMs, session;
    public final Map<String, Field> fields;
    public final Map<String, Capability> capabilities;
    public final List<Command> commands;

    private Snapshot(
        String id,
        Connectivity connectivity,
        Cloud cloud,
        Cloud local,
        long confirmedAt,
        long session,
        Map<String, Field> fields,
        Map<String, Capability> capabilities,
        List<Command> commands) {
      this.deviceId = id;
      this.connectivity = connectivity;
      this.cloud = cloud;
      this.local = local;
      this.lastConfirmedAtMs = confirmedAt;
      this.session = session;
      this.fields = Collections.unmodifiableMap(fields);
      this.capabilities = Collections.unmodifiableMap(capabilities);
      this.commands = Collections.unmodifiableList(commands);
    }
  }

  private static final class Value {
    Object value, cached;
    long revision = -1, received = -1, confirmedAt = -1, cachedAt = -1;
    boolean valid;
  }

  private static final class Device {
    long session = 0, lastRevision = -1, lastFeedback = -1, lastConfirmedAt = -1;
    Connectivity connectivity = Connectivity.UNKNOWN;
    Map<String, Capability> capabilities = new LinkedHashMap<>();
    Map<String, Value> fields = new LinkedHashMap<>();
  }

  private static final class MutableCommand {
    String id, deviceId, field, error;
    Object value;
    long created, deadline, session, baseline;
    CommandStatus status = CommandStatus.PENDING;

    boolean pending() {
      return status == CommandStatus.PENDING || status == CommandStatus.SUBMITTED;
    }
  }

  private final TimeSource clock;
  private final long staleAfterMs, commandTimeoutMs;
  private final Map<String, Device> devices = new LinkedHashMap<>();
  private final Map<String, MutableCommand> commands = new LinkedHashMap<>();
  private Cloud cloud = Cloud.UNKNOWN, local = Cloud.UNKNOWN;
  private long nextCommand = 0;

  public StateStore(TimeSource clock, long staleAfterMs, long commandTimeoutMs) {
    this.clock = Objects.requireNonNull(clock);
    if (staleAfterMs <= 0 || commandTimeoutMs <= 0)
      throw new IllegalArgumentException("Timeouts must be positive");
    this.staleAfterMs = staleAfterMs;
    this.commandTimeoutMs = commandTimeoutMs;
  }

  private Device device(String id) {
    if (id == null || id.trim().isEmpty()) throw new IllegalArgumentException("Missing device ID");
    Device d = devices.get(id);
    if (d == null) {
      d = new Device();
      devices.put(id, d);
    }
    return d;
  }

  /**
   * Call when transport reconnects, reboot is detected, or a new read stream replaces an old one.
   * Returned generation MUST accompany every asynchronous callback.
   */
  public synchronized long beginSession(String id) {
    Device d = device(id);
    d.session++;
    d.lastRevision = -1;
    d.lastFeedback = -1;
    d.connectivity = Connectivity.UNKNOWN;
    for (Value v : d.fields.values()) {
      if (v.valid && v.value != null) {
        v.cached = v.value;
        v.cachedAt = v.confirmedAt;
      }
      v.value = null;
      v.valid = false;
      v.confirmedAt = -1;
      v.revision = -1;
      v.received = -1;
    }
    for (MutableCommand c : commands.values())
      if (c.deviceId.equals(id) && c.pending())
        finish(c, CommandStatus.CANCELLED, "Session replaced; execution outcome unknown");
    return d.session;
  }

  public synchronized void setCloud(Cloud value) {
    cloud = Objects.requireNonNull(value);
  }

  public synchronized void setLocal(Cloud value) {
    local = Objects.requireNonNull(value);
  }

  public synchronized void setCapabilities(String id, Map<String, Capability> capabilities) {
    Map<String, Capability> checked = new LinkedHashMap<>(Objects.requireNonNull(capabilities));
    for (Map.Entry<String, Capability> e : checked.entrySet()) {
      Objects.requireNonNull(e.getKey());
      Objects.requireNonNull(e.getValue());
    }
    Device d = device(id);
    d.capabilities = checked;
    for (MutableCommand c : commands.values())
      if (c.deviceId.equals(id) && c.pending()) {
        Capability cap = d.capabilities.get(c.field);
        if (cap == null || !cap.writable || cap.normalize(c.value) == null)
          finish(c, CommandStatus.CANCELLED, "Capability withdrawn");
      }
    d.fields.keySet().retainAll(checked.keySet());
    for (Map.Entry<String, Value> e : d.fields.entrySet()) {
      Capability cap = checked.get(e.getKey());
      Value v = e.getValue();
      Object current = cap.normalize(v.value), cache = cap.normalize(v.cached);
      if (v.valid && current == null) {
        v.value = null;
        v.valid = false;
        v.confirmedAt = -1;
      }
      if (v.cached != null && cache == null) {
        v.cached = null;
        v.cachedAt = -1;
      }
    }
  }

  /** Explicit absent/offline events must carry ordering just like property reports. */
  public synchronized boolean connectivity(
      String id, long session, long revision, Connectivity value) {
    Device d = device(id);
    if (session != d.session || revision <= d.lastRevision) return false;
    d.lastRevision = revision;
    d.connectivity = Objects.requireNonNull(value);
    d.lastFeedback = clock.nowMs();
    if (value == Connectivity.OFFLINE)
      for (MutableCommand c : commands.values())
        if (c.deviceId.equals(id) && c.pending())
          finish(c, CommandStatus.FAILED, "Device reported offline; execution outcome unknown");
    return true;
  }

  /**
   * Only DEVICE_REPORTED observations can become authoritative or confirm commands. observedAtMs is
   * a wall-clock display timestamp; receipt time determines freshness. revision must be a
   * device/server monotonic revision, or a serialized adapter observation sequence. A new session
   * is required if revisions reset. Never invent ordering for concurrent unversioned reads.
   */
  public synchronized boolean report(
      String id,
      long session,
      long revision,
      Map<String, Object> values,
      long observedAtMs,
      boolean online,
      Evidence evidence) {
    Objects.requireNonNull(evidence);
    Objects.requireNonNull(values);
    Device d = device(id);
    if (session != d.session || revision < 0 || revision <= d.lastRevision) return false;
    if (evidence == Evidence.CLOUD_SHADOW) {
      // Shadows are useful context, but are not proof of reachability or fresh execution.
      for (Map.Entry<String, Object> e : values.entrySet()) {
        Capability cap = d.capabilities.get(e.getKey());
        if (cap == null) continue;
        Object n = cap.normalize(e.getValue());
        if (n == null) continue;
        Value v = d.fields.get(e.getKey());
        if (v == null) {
          v = new Value();
          d.fields.put(e.getKey(), v);
        }
        if (observedAtMs >= v.cachedAt) {
          v.cached = n;
          v.cachedAt = observedAtMs;
        }
      }
      return true;
    }
    if (!connectivity(id, session, revision, online ? Connectivity.ONLINE : Connectivity.OFFLINE))
      return false;
    if (!online) return true;
    long now = clock.nowMs();
    for (Map.Entry<String, Object> e : values.entrySet()) {
      Capability cap = d.capabilities.get(e.getKey());
      if (cap == null) continue;
      Value v = d.fields.get(e.getKey());
      if (v == null) {
        v = new Value();
        d.fields.put(e.getKey(), v);
      }
      Object n = cap.normalize(e.getValue());
      if (v.valid && v.value != null) {
        v.cached = v.value;
        v.cachedAt = v.confirmedAt;
      }
      v.value = n;
      v.valid = n != null;
      v.revision = revision;
      v.received = now;
      v.confirmedAt = n == null ? -1 : observedAtMs;
      if (n != null) {
        d.lastConfirmedAt = observedAtMs;
        for (MutableCommand c : commands.values()) {
          if (c.pending()
              && c.deviceId.equals(id)
              && c.field.equals(e.getKey())
              && c.session == session
              && revision > c.baseline
              && Objects.equals(c.value, n)
              && now <= c.deadline) finish(c, CommandStatus.CONFIRMED, null);
        }
      }
    }
    return true;
  }

  /** Restore persisted observations as cache only. Credentials must not be stored here. */
  public synchronized void restoreCache(String id, Map<String, Object> values, long observedAtMs) {
    Device d = device(id);
    for (Map.Entry<String, Object> e : values.entrySet()) {
      Capability cap = d.capabilities.get(e.getKey());
      if (cap == null) continue;
      Object n = cap.normalize(e.getValue());
      if (n == null) continue;
      Value v = d.fields.get(e.getKey());
      if (v == null) {
        v = new Value();
        d.fields.put(e.getKey(), v);
      }
      if (observedAtMs >= v.cachedAt) {
        v.cached = n;
        v.cachedAt = observedAtMs;
      }
    }
  }

  public synchronized Command submit(String id, String field, Object desiredValue) {
    tick();
    Device d = device(id);
    Capability cap = d.capabilities.get(field);
    if (cap == null || !cap.writable || cap.confidence != Capability.Confidence.VERIFIED)
      throw new IllegalArgumentException("Unsupported or unverified control: " + field);
    Object n = cap.normalize(desiredValue);
    if (n == null) throw new IllegalArgumentException("Invalid control value: " + field);
    if (currentConnectivity(d) != Connectivity.ONLINE
        || (cloud != Cloud.CONNECTED && local != Cloud.CONNECTED))
      throw new IllegalStateException("No current verified device connection");
    for (MutableCommand c : commands.values())
      if (c.deviceId.equals(id) && c.field.equals(field) && c.pending())
        finish(
            c,
            CommandStatus.SUPERSEDED,
            "Replaced by a newer request; earlier execution may still occur");
    MutableCommand c = new MutableCommand();
    c.id = Long.toString(++nextCommand);
    c.deviceId = id;
    c.field = field;
    c.value = n;
    c.created = clock.nowMs();
    c.deadline = c.created + commandTimeoutMs;
    c.session = d.session;
    c.baseline = d.lastRevision;
    commands.put(c.id, c);
    pruneCommands();
    return new Command(c);
  }

  /** Transport accepted the request. This must never update reported property values. */
  public synchronized void submitted(String id) {
    tick();
    MutableCommand c = commands.get(id);
    if (c != null && c.status == CommandStatus.PENDING) c.status = CommandStatus.SUBMITTED;
  }

  public synchronized void fail(String id, String reason) {
    MutableCommand c = commands.get(id);
    if (c != null && c.pending())
      finish(c, CommandStatus.FAILED, reason == null ? "Command failed" : reason);
  }

  public synchronized void cancel(String id) {
    MutableCommand c = commands.get(id);
    if (c != null && c.pending())
      finish(c, CommandStatus.CANCELLED, "Cancelled; execution outcome unknown");
  }

  public synchronized void tick() {
    long now = clock.nowMs();
    for (MutableCommand c : commands.values())
      if (c.pending() && now >= c.deadline)
        finish(
            c,
            CommandStatus.TIMED_OUT,
            "No matching device feedback before timeout; outcome unknown");
  }

  public synchronized Snapshot snapshot(String id) {
    tick();
    Device d = device(id);
    long now = clock.nowMs();
    Map<String, Field> fs = new LinkedHashMap<>();
    for (String key : d.capabilities.keySet()) {
      Value v = d.fields.get(key);
      if (v == null) {
        fs.put(key, new Field(null, Freshness.UNAVAILABLE, -1, -1, null, -1));
        continue;
      }
      Freshness f =
          v.received < 0
              ? Freshness.UNAVAILABLE
              : !v.valid
                  ? Freshness.INVALID
                  : now - v.received >= staleAfterMs || d.connectivity != Connectivity.ONLINE
                      ? Freshness.STALE
                      : Freshness.CONFIRMED;
      // Historical values remain available for explicit last-known display, never as fresh
      // telemetry.
      fs.put(key, new Field(v.value, f, v.revision, v.confirmedAt, v.cached, v.cachedAt));
    }
    List<Command> cs = new ArrayList<>();
    for (MutableCommand c : commands.values()) if (c.deviceId.equals(id)) cs.add(new Command(c));
    return new Snapshot(
        id,
        currentConnectivity(d),
        cloud,
        local,
        d.lastConfirmedAt,
        d.session,
        fs,
        new LinkedHashMap<>(d.capabilities),
        cs);
  }

  public synchronized Set<String> deviceIds() {
    return Collections.unmodifiableSet(new LinkedHashSet<>(devices.keySet()));
  }

  private Connectivity currentConnectivity(Device d) {
    if (d.connectivity == Connectivity.ONLINE
        && (d.lastFeedback < 0 || clock.nowMs() - d.lastFeedback >= staleAfterMs))
      return Connectivity.UNKNOWN;
    return d.connectivity;
  }

  private void finish(MutableCommand c, CommandStatus status, String error) {
    c.status = status;
    c.error = error;
  }

  private void pruneCommands() {
    if (commands.size() <= 256) return;
    Iterator<MutableCommand> i = commands.values().iterator();
    while (commands.size() > 256 && i.hasNext()) if (!i.next().pending()) i.remove();
  }
}
