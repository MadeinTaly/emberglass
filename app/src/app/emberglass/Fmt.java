package app.emberglass;

/**
 * Allocation-light number formatting for the per-frame JSON: the same text as
 * String.format(Locale.US, "%.Nf", float) (the float's exact value rounded half up,
 * "NaN" / "Infinity", sign kept on negative values that round to zero), without boxing or a Formatter.
 * Checked against String.format by test/ProCheck.java.
 */
final class Fmt {
    private Fmt() { }

    private static final long[] POW10 = {1, 10, 100, 1000, 10000};

    /** Appends v with d (0..4) decimals, like String.format(Locale.US, "%.df", v). */
    static StringBuilder fixed(StringBuilder b, float v, int d) {
        if (Float.isNaN(v)) return b.append("NaN");
        if (Float.isInfinite(v)) return b.append(v > 0 ? "Infinity" : "-Infinity");
        float a = Math.abs(v);
        long p = POW10[d];
        if (a >= 1e9f) return b.append(String.format(java.util.Locale.US, "%." + d + "f", v));   // rare: keep exact
        // a * p is exact in double (24-bit mantissa times at most 14 bits); the Formatter widens the float to
        // double and rounds its decimal value half up, i.e. the exact binary value with ties going up.
        double x = (double) a * p;
        double fl = Math.floor(x);
        long k = (long) fl + (x - fl >= 0.5 ? 1 : 0);
        if (v < 0 || (v == 0 && 1 / v < 0)) b.append('-');
        b.append(k / p);
        if (d > 0) {
            b.append('.');
            long f = k % p;
            for (long q = p / 10; q > 1 && f < q; q /= 10) b.append('0');
            b.append(f);
        }
        return b;
    }

    /** As fixed, or null for NaN (JSON has no NaN). */
    static StringBuilder fixedOrNull(StringBuilder b, float v, int d) {
        return Float.isNaN(v) ? b.append("null") : fixed(b, v, d);
    }
}
