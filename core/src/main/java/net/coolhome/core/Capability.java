package net.coolhome.core;

import java.util.*;

/** Evidence belongs to a particular model/firmware. Candidates must never enable writes. */
public final class Capability {
  public enum Kind {
    BOOLEAN,
    NUMBER,
    ENUM,
    TEXT
  }

  public enum Confidence {
    VERIFIED,
    CANDIDATE,
    UNSUPPORTED
  }

  public final Kind kind;
  public final Confidence confidence;
  public final boolean writable;
  public final Double minimum, maximum, step;
  public final Set<String> values;
  public final String evidence;

  private Capability(
      Kind kind,
      Confidence confidence,
      boolean writable,
      Double min,
      Double max,
      Double step,
      Set<String> values,
      String evidence) {
    this.kind = Objects.requireNonNull(kind);
    this.confidence = Objects.requireNonNull(confidence);
    if (writable
        && (confidence != Confidence.VERIFIED || evidence == null || evidence.trim().isEmpty()))
      throw new IllegalArgumentException("Writes require verified, cited capability evidence");
    if (min != null && (!Double.isFinite(min) || max == null || !Double.isFinite(max) || max < min))
      throw new IllegalArgumentException("Invalid range");
    if (step != null && (!Double.isFinite(step) || step <= 0 || min == null))
      throw new IllegalArgumentException("Invalid step");
    this.writable = writable;
    this.minimum = min;
    this.maximum = max;
    this.step = step;
    this.values = Collections.unmodifiableSet(new LinkedHashSet<>(values));
    this.evidence = evidence == null ? "" : evidence;
  }

  public static Capability bool(boolean writable, String evidence) {
    return new Capability(
        Kind.BOOLEAN,
        Confidence.VERIFIED,
        writable,
        null,
        null,
        null,
        Collections.<String>emptySet(),
        evidence);
  }

  public static Capability number(
      boolean writable, double min, double max, Double step, String evidence) {
    return new Capability(
        Kind.NUMBER,
        Confidence.VERIFIED,
        writable,
        min,
        max,
        step,
        Collections.<String>emptySet(),
        evidence);
  }

  public static Capability enumeration(
      boolean writable, Collection<String> values, String evidence) {
    if (values == null || values.isEmpty() || values.contains(null))
      throw new IllegalArgumentException("Empty enum");
    return new Capability(
        Kind.ENUM,
        Confidence.VERIFIED,
        writable,
        null,
        null,
        null,
        new LinkedHashSet<>(values),
        evidence);
  }

  public static Capability text(String evidence) {
    return new Capability(
        Kind.TEXT,
        Confidence.VERIFIED,
        false,
        null,
        null,
        null,
        Collections.<String>emptySet(),
        evidence);
  }

  public static Capability candidate(Kind kind, String evidence) {
    return new Capability(
        kind,
        Confidence.CANDIDATE,
        false,
        null,
        null,
        null,
        Collections.<String>emptySet(),
        evidence);
  }

  /** Return canonical value or null. Strings are not silently coerced to booleans or numbers. */
  public Object normalize(Object value) {
    if (value == null || confidence != Confidence.VERIFIED) return null;
    switch (kind) {
      case BOOLEAN:
        return value instanceof Boolean ? value : null;
      case NUMBER:
        if (!(value instanceof Number)) return null;
        double n = ((Number) value).doubleValue();
        if (!Double.isFinite(n) || minimum != null && (n < minimum || n > maximum)) return null;
        if (step != null) {
          double ticks = (n - minimum) / step;
          if (Math.abs(ticks - Math.rint(ticks)) > 1e-7) return null;
        }
        return n;
      case ENUM:
        return value instanceof String && values.contains(value) ? value : null;
      case TEXT:
        if (!(value instanceof String)) return null;
        String s = ((String) value).trim();
        return s.isEmpty()
                || s.length() > 4096
                || s.equalsIgnoreCase("nan")
                || s.equalsIgnoreCase("undefined")
            ? null
            : s;
      default:
        return null;
    }
  }
}
