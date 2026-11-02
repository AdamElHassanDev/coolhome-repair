package net.coolhome.core;

/**
 * Lifecycle-aware polling coordinator. Own one per device and never schedule multiple independent
 * loops. Transport supplies cancellation; generation tokens prevent late callbacks from reviving
 * old work.
 */
public final class SyncPolicy {
  private final long intervalMs, maxBackoffMs;
  private boolean active, routeAvailable, inFlight;
  private long generation, nextAt;
  private int failures;

  public SyncPolicy(long intervalMs, long maxBackoffMs) {
    if (intervalMs <= 0 || maxBackoffMs < intervalMs)
      throw new IllegalArgumentException("Invalid polling intervals");
    this.intervalMs = intervalMs;
    this.maxBackoffMs = maxBackoffMs;
  }

  /** Launch/resume/reconnect/recovery refresh immediately. False invalidates outstanding work. */
  public synchronized void activate(boolean active, boolean routeAvailable, long nowMs) {
    boolean wasReady = this.active && this.routeAvailable;
    boolean ready = active && routeAvailable;
    this.active = active;
    this.routeAvailable = routeAvailable;
    if (!ready) {
      generation++;
      inFlight = false;
    }
    if (ready && !wasReady) {
      failures = 0;
      nextAt = nowMs;
    }
  }

  /** A valid device event refreshes the polling fallback deadline. */
  public synchronized void event(long nowMs) {
    failures = 0;
    nextAt = nowMs + intervalMs;
  }

  /** Returns -1 if no read should start. Otherwise capture this token in callbacks. */
  public synchronized long start(long nowMs) {
    if (!active || !routeAvailable || inFlight || nowMs < nextAt) return -1;
    inFlight = true;
    return ++generation;
  }

  /** False means a callback belongs to cancelled/replaced work. */
  public synchronized boolean complete(long token, boolean success, long nowMs, double jitter) {
    if (!inFlight || token != generation) return false;
    if (Double.isNaN(jitter) || jitter < 0 || jitter > 1)
      throw new IllegalArgumentException("Jitter must be 0..1");
    inFlight = false;
    failures = success ? 0 : Math.min(30, failures + 1);
    long delay = intervalMs;
    for (int i = 0; i < failures && delay < maxBackoffMs; i++)
      delay = delay > maxBackoffMs / 2 ? maxBackoffMs : delay * 2;
    // Bounded positive jitter only for failures; successful cadence remains stable.
    long extra = success ? 0 : (long) (delay * 0.2 * jitter);
    nextAt = nowMs + Math.min(maxBackoffMs, delay + extra);
    return true;
  }

  public synchronized void refresh(long nowMs) {
    nextAt = nowMs;
  }

  public synchronized long nextAtMs() {
    return nextAt;
  }

  public synchronized boolean inFlight() {
    return inFlight;
  }
}
