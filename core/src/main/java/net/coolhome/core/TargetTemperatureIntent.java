package net.coolhome.core;

/**
 * Keeps rapid relative taps based on the latest requested target while reports remain
 * authoritative.
 */
public final class TargetTemperatureIntent {
  private Double desired;

  public Double desired() {
    return desired;
  }

  public double adjust(double confirmed, double delta, double minimum, double maximum) {
    if (!Double.isFinite(confirmed)
        || !Double.isFinite(delta)
        || !Double.isFinite(minimum)
        || !Double.isFinite(maximum)
        || minimum > maximum) throw new IllegalArgumentException("Invalid target");
    double base = desired == null ? confirmed : desired;
    double next = Math.max(minimum, Math.min(maximum, base + delta));
    if (Math.abs(next - base) > 1e-7) desired = next;
    return next;
  }

  public void reconcile(Double reported, boolean outstanding) {
    if (desired != null
        && (reported != null && Math.abs(reported - desired) < 1e-7 || !outstanding))
      desired = null;
  }
}
