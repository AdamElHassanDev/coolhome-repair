package net.coolhome.core;

import java.util.*;
import java.util.concurrent.*;

/**
 * Plain JVM regression suite; run with tools/test-core.sh. No Android runtime, network or hardware
 * needed.
 */
public final class StateStoreTest {
  static int passed;

  interface Test {
    void run() throws Exception;
  }

  static final class Clock implements StateStore.TimeSource {
    long now = 1000;

    public long nowMs() {
      return now;
    }
  }

  static final class Fixture {
    final Clock c = new Clock();
    final StateStore s = new StateStore(c, 5000, 2000);
    final long epoch;

    Fixture() {
      s.setCapabilities("a", caps());
      s.setCloud(StateStore.Cloud.CONNECTED);
      epoch = s.beginSession("a");
      report(1, "power", false);
    }

    void report(long rev, String field, Object value) {
      s.report(
          "a",
          epoch,
          rev,
          map(field, value),
          1700000000000L + c.now,
          true,
          StateStore.Evidence.DEVICE_REPORTED);
    }
  }

  static Map<String, Capability> caps() {
    Map<String, Capability> m = new LinkedHashMap<>();
    m.put("power", Capability.bool(true, "verified test fixture schema"));
    m.put("target", Capability.number(true, 16, 30, 0.5, "verified test fixture schema"));
    m.put("room", Capability.number(false, -40, 80, null, "verified test fixture schema"));
    m.put(
        "mode",
        Capability.enumeration(
            true, Arrays.asList("cool", "heat", "fan"), "verified test fixture schema"));
    m.put("gear", Capability.candidate(Capability.Kind.ENUM, "no verified model evidence"));
    return m;
  }

  static Map<String, Object> map(String key, Object val) {
    Map<String, Object> m = new LinkedHashMap<>();
    m.put(key, val);
    return m;
  }

  static void eq(Object expected, Object actual) {
    if (!Objects.equals(expected, actual))
      throw new AssertionError("Expected " + expected + " but was " + actual);
  }

  static void yes(boolean v) {
    if (!v) throw new AssertionError("Expected true");
  }

  static void rejected(Runnable r) {
    try {
      r.run();
    } catch (IllegalArgumentException | IllegalStateException e) {
      return;
    }
    throw new AssertionError("Expected rejection");
  }

  static void test(String name, Test t) throws Exception {
    try {
      t.run();
      passed++;
      System.out.println("PASS " + name);
    } catch (Throwable e) {
      System.err.println("FAIL " + name);
      throw e;
    }
  }

  static StateStore.Command last(StateStore s, String id) {
    List<StateStore.Command> cs = s.snapshot(id).commands;
    return cs.get(cs.size() - 1);
  }

  public static void main(String[] args) throws Exception {
    test(
        "reported values remain independent of commands",
        () -> {
          Fixture f = new Fixture();
          StateStore.Command c = f.s.submit("a", "power", true);
          f.s.submitted(c.id);
          eq(false, f.s.snapshot("a").fields.get("power").value);
          eq(StateStore.CommandStatus.SUBMITTED, last(f.s, "a").status);
        });
    test(
        "new matching feedback confirms",
        () -> {
          Fixture f = new Fixture();
          f.s.submit("a", "power", true);
          f.report(2, "power", true);
          eq(StateStore.CommandStatus.CONFIRMED, last(f.s, "a").status);
          eq(true, f.s.snapshot("a").fields.get("power").value);
        });
    test(
        "mismatching feedback remains pending",
        () -> {
          Fixture f = new Fixture();
          f.s.submit("a", "power", true);
          f.report(2, "power", false);
          yes(last(f.s, "a").isPending());
        });
    test(
        "duplicate report cannot confirm",
        () -> {
          Fixture f = new Fixture();
          f.s.submit("a", "power", true);
          f.report(1, "power", true);
          yes(last(f.s, "a").isPending());
          eq(false, f.s.snapshot("a").fields.get("power").value);
        });
    test(
        "out-of-order responses cannot overwrite",
        () -> {
          Fixture f = new Fixture();
          f.report(4, "target", 24.0);
          f.report(3, "target", 27.0);
          eq(24.0, f.s.snapshot("a").fields.get("target").value);
        });
    test(
        "NaN Infinity and numeric strings rejected",
        () -> {
          Fixture f = new Fixture();
          for (Object bad :
              Arrays.asList(Double.NaN, Double.POSITIVE_INFINITY, "NaN", "undefined", "23", null)) {
            f.report(++revision, "room", bad);
            eq(null, f.s.snapshot("a").fields.get("room").value);
            eq(StateStore.Freshness.INVALID, f.s.snapshot("a").fields.get("room").freshness);
          }
        });
    test(
        "malformed value retains explicit last-known cache",
        () -> {
          Fixture f = new Fixture();
          f.report(2, "room", 23.5);
          f.report(3, "room", Double.NaN);
          StateStore.Field v = f.s.snapshot("a").fields.get("room");
          eq(null, v.value);
          eq(23.5, v.cachedValue);
        });
    test(
        "target and room temperatures are distinct",
        () -> {
          Fixture f = new Fixture();
          f.report(2, "room", 28);
          f.report(3, "target", 22);
          eq(28.0, f.s.snapshot("a").fields.get("room").value);
          eq(22.0, f.s.snapshot("a").fields.get("target").value);
        });
    test(
        "read-only telemetry cannot be commanded",
        () -> {
          Fixture f = new Fixture();
          rejected(() -> f.s.submit("a", "room", 24));
        });
    test(
        "unknown and candidate controls cannot be commanded",
        () -> {
          Fixture f = new Fixture();
          rejected(() -> f.s.submit("a", "gear", "50%"));
          rejected(() -> f.s.submit("a", "compressorFrequency", 50));
        });
    test(
        "range step and enum validation",
        () -> {
          Fixture f = new Fixture();
          for (Object n : Arrays.asList(15, 31, 23.25, Double.NaN, "23"))
            rejected(() -> f.s.submit("a", "target", n));
          rejected(() -> f.s.submit("a", "mode", "dry"));
          f.s.submit("a", "target", 23.5);
        });
    test(
        "command times out without fabricated execution",
        () -> {
          Fixture f = new Fixture();
          f.s.submit("a", "power", true);
          f.c.now += 2000;
          f.s.tick();
          eq(StateStore.CommandStatus.TIMED_OUT, last(f.s, "a").status);
          eq(false, f.s.snapshot("a").fields.get("power").value);
        });
    test(
        "late feedback updates state but cannot retroactively succeed",
        () -> {
          Fixture f = new Fixture();
          f.s.submit("a", "power", true);
          f.c.now += 2001;
          f.report(2, "power", true);
          eq(StateStore.CommandStatus.TIMED_OUT, last(f.s, "a").status);
          eq(true, f.s.snapshot("a").fields.get("power").value);
        });
    test(
        "rapid same-field commands supersede safely",
        () -> {
          Fixture f = new Fixture();
          f.s.submit("a", "target", 22);
          f.s.submit("a", "target", 24);
          eq(StateStore.CommandStatus.SUPERSEDED, f.s.snapshot("a").commands.get(0).status);
          f.report(2, "target", 22);
          yes(last(f.s, "a").isPending());
          f.report(3, "target", 24);
          eq(StateStore.CommandStatus.CONFIRMED, last(f.s, "a").status);
        });
    test(
        "independent commands coexist",
        () -> {
          Fixture f = new Fixture();
          f.s.submit("a", "target", 23);
          f.s.submit("a", "mode", "cool");
          f.report(2, "mode", "cool");
          eq(StateStore.CommandStatus.PENDING, f.s.snapshot("a").commands.get(0).status);
          eq(StateStore.CommandStatus.CONFIRMED, last(f.s, "a").status);
        });
    test(
        "cloud disconnection does not assert device offline",
        () -> {
          Fixture f = new Fixture();
          f.s.setCloud(StateStore.Cloud.DISCONNECTED);
          eq(StateStore.Connectivity.ONLINE, f.s.snapshot("a").connectivity);
          rejected(() -> f.s.submit("a", "power", true));
        });
    test(
        "local route can work without cloud",
        () -> {
          Fixture f = new Fixture();
          f.s.setCloud(StateStore.Cloud.DISCONNECTED);
          f.s.setLocal(StateStore.Cloud.CONNECTED);
          f.s.submit("a", "power", true);
        });
    test(
        "explicit offline separate from freshness expiration",
        () -> {
          Fixture f = new Fixture();
          f.s.connectivity("a", f.epoch, 2, StateStore.Connectivity.OFFLINE);
          eq(StateStore.Connectivity.OFFLINE, f.s.snapshot("a").connectivity);
          eq(StateStore.Freshness.STALE, f.s.snapshot("a").fields.get("power").freshness);
        });
    test(
        "missing heartbeat means unknown rather than offline",
        () -> {
          Fixture f = new Fixture();
          f.c.now += 5000;
          eq(StateStore.Connectivity.UNKNOWN, f.s.snapshot("a").connectivity);
          eq(StateStore.Freshness.STALE, f.s.snapshot("a").fields.get("power").freshness);
        });
    test(
        "offline event fails pending with unknown outcome",
        () -> {
          Fixture f = new Fixture();
          f.s.submit("a", "power", true);
          f.s.connectivity("a", f.epoch, 2, StateStore.Connectivity.OFFLINE);
          eq(StateStore.CommandStatus.FAILED, last(f.s, "a").status);
        });
    test(
        "session replacement rejects old callbacks and clears authority",
        () -> {
          Fixture f = new Fixture();
          f.s.submit("a", "power", true);
          long next = f.s.beginSession("a");
          yes(next > f.epoch);
          f.report(100, "power", true);
          eq(StateStore.Connectivity.UNKNOWN, f.s.snapshot("a").connectivity);
          eq(null, f.s.snapshot("a").fields.get("power").value);
          eq(false, f.s.snapshot("a").fields.get("power").cachedValue);
          eq(StateStore.CommandStatus.CANCELLED, last(f.s, "a").status);
        });
    test(
        "device restart can reset revisions in a new session",
        () -> {
          Fixture f = new Fixture();
          f.report(100, "power", true);
          long next = f.s.beginSession("a");
          yes(
              f.s.report(
                  "a",
                  next,
                  0,
                  map("power", false),
                  1234,
                  true,
                  StateStore.Evidence.DEVICE_REPORTED));
          eq(false, f.s.snapshot("a").fields.get("power").value);
        });
    test(
        "cache restoration never proves online or current",
        () -> {
          Clock c = new Clock();
          StateStore s = new StateStore(c, 5000, 2000);
          s.setCapabilities("a", caps());
          s.restoreCache("a", map("room", 26), 1234);
          eq(StateStore.Connectivity.UNKNOWN, s.snapshot("a").connectivity);
          eq(StateStore.Freshness.UNAVAILABLE, s.snapshot("a").fields.get("room").freshness);
          eq(26.0, s.snapshot("a").fields.get("room").cachedValue);
        });
    test(
        "cloud shadow cannot confirm or prove connectivity",
        () -> {
          Fixture f = new Fixture();
          f.s.submit("a", "power", true);
          f.s.report(
              "a", f.epoch, 2, map("power", true), 2000, true, StateStore.Evidence.CLOUD_SHADOW);
          yes(last(f.s, "a").isPending());
          eq(false, f.s.snapshot("a").fields.get("power").value);
        });
    test(
        "multiple devices isolated",
        () -> {
          Fixture f = new Fixture();
          f.s.setCapabilities("b", caps());
          long e = f.s.beginSession("b");
          f.s.report(
              "b", e, 1, map("power", true), 2000, true, StateStore.Evidence.DEVICE_REPORTED);
          eq(false, f.s.snapshot("a").fields.get("power").value);
          eq(true, f.s.snapshot("b").fields.get("power").value);
        });
    test(
        "withdrawn capability cancels unsafe pending command",
        () -> {
          Fixture f = new Fixture();
          f.s.submit("a", "target", 23);
          Map<String, Capability> m = caps();
          m.remove("target");
          f.s.setCapabilities("a", m);
          eq(StateStore.CommandStatus.CANCELLED, last(f.s, "a").status);
          yes(!f.s.snapshot("a").fields.containsKey("target"));
        });
    test(
        "capability schema changes invalidate incompatible current and cached values",
        () -> {
          Fixture f = new Fixture();
          f.report(2, "room", 40);
          f.report(3, "room", 41);
          Map<String, Capability> m = caps();
          m.put("room", Capability.number(false, -20, 35, null, "changed verified schema"));
          f.s.setCapabilities("a", m);
          eq(null, f.s.snapshot("a").fields.get("room").value);
          eq(null, f.s.snapshot("a").fields.get("room").cachedValue);
          eq(StateStore.Freshness.INVALID, f.s.snapshot("a").fields.get("room").freshness);
        });
    test(
        "superseded commands cannot become confirmed by late feedback",
        () -> {
          Fixture f = new Fixture();
          f.s.submit("a", "power", true);
          f.s.submit("a", "power", false);
          f.report(2, "power", true);
          eq(StateStore.CommandStatus.SUPERSEDED, f.s.snapshot("a").commands.get(0).status);
          eq(StateStore.CommandStatus.PENDING, last(f.s, "a").status);
        });
    test(
        "snapshots immutable and detached",
        () -> {
          Fixture f = new Fixture();
          StateStore.Snapshot old = f.s.snapshot("a");
          try {
            old.fields.clear();
            throw new AssertionError("mutable");
          } catch (UnsupportedOperationException expected) {
          }
          f.report(2, "power", true);
          eq(false, old.fields.get("power").value);
        });
    test(
        "concurrent updates serialize without corruption",
        () -> {
          Fixture f = new Fixture();
          ExecutorService pool = Executors.newFixedThreadPool(4);
          List<Future<?>> results = new ArrayList<>();
          for (int i = 2; i < 502; i++) {
            final int rev = i;
            results.add(pool.submit(() -> f.report(rev, "target", 16 + (rev % 29) * 0.5)));
          }
          for (Future<?> v : results) v.get();
          pool.shutdown();
          eq(501L, f.s.snapshot("a").fields.get("target").revision);
        });
    test(
        "polling single-flight and cancellation",
        () -> {
          SyncPolicy p = new SyncPolicy(1000, 8000);
          p.activate(true, true, 0);
          long t = p.start(0);
          yes(t >= 0);
          eq(-1L, p.start(1));
          p.activate(false, true, 2);
          yes(!p.complete(t, true, 3, 0));
          p.activate(true, true, 4);
          yes(p.start(4) >= 0);
        });
    test(
        "polling backoff capped and reset on reconnect",
        () -> {
          SyncPolicy p = new SyncPolicy(1000, 8000);
          p.activate(true, true, 0);
          long now = 0;
          for (int i = 0; i < 10; i++) {
            long t = p.start(now);
            yes(t >= 0);
            yes(p.complete(t, false, now, 1));
            yes(p.nextAtMs() - now <= 8000);
            now = p.nextAtMs();
          }
          p.activate(true, false, now);
          p.activate(true, true, now + 1);
          yes(p.start(now + 1) >= 0);
        });
    test(
        "device events defer fallback polling",
        () -> {
          SyncPolicy p = new SyncPolicy(1000, 8000);
          p.activate(true, true, 0);
          p.event(0);
          eq(-1L, p.start(999));
          yes(p.start(1000) >= 0);
        });
    System.out.println("\n" + passed + " tests passed; no hardware tests performed.");
  }

  static long revision = 1;
}
