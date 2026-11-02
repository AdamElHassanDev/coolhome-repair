package net.coolhome.core;

public final class TargetTemperatureIntentTest {
  public static void main(String[] args) {
    TargetTemperatureIntent i = new TargetTemperatureIntent();
    eq(19.5, i.adjust(19, .5, 16, 31));
    eq(20, i.adjust(19, .5, 16, 31));
    eq(20.5, i.adjust(19, .5, 16, 31));
    i.reconcile(19.5, true);
    eq(20.5, i.desired());
    eq(21, i.adjust(19.5, .5, 16, 31));
    i.reconcile(21d, false);
    if (i.desired() != null) throw new AssertionError("Matching report must clear intent");
    i.adjust(19, .5, 16, 31);
    i.reconcile(19d, false);
    eq(19.5, i.adjust(19, .5, 16, 31));
    i.reconcile(19d, false);
    eq(31, i.adjust(31, .5, 16, 31));
    if (i.desired() != null) throw new AssertionError("Bound must not create a redundant request");
    eq(16, i.adjust(16, -.5, 16, 31));
    System.out.println(
        "5 target-intent regression scenarios passed: rapid taps, intermediate feedback,"
            + " confirmation, rejection and limits.");
  }

  static void eq(double wanted, Double actual) {
    if (actual == null || Math.abs(wanted - actual) > 1e-7)
      throw new AssertionError("Unexpected target intent");
  }
}
