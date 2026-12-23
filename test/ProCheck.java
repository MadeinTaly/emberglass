package app.emberglass;

/** Runnable check of the professional math: ./test/run.sh (plain JDK, no Android). */
public class ProCheck {
    static void near(String what, double got, double want, double tol) {
        if (Math.abs(got - want) > tol) throw new AssertionError(what + ": got " + got + ", want " + want);
    }

    public static void main(String[] a) {
        // dew point: 20 C / 50 % -> 9.3 C; 20 C / 65 % -> 13.2 C (psychrometric tables)
        near("dew 20/50", Pro.dewPoint(20, 50), 9.3, 0.1);
        near("dew 20/65", Pro.dewPoint(20, 65), 13.2, 0.1);
        // at 100 % RH the dew point is the air temperature
        near("dew at saturation", Pro.dewPoint(15, 100), 15, 1e-9);
        // mold limit (80 % at the surface) is warmer than the dew point: 20 C / 50 % -> 12.6 C
        near("mold 20/50", Pro.moldLimit(20, 50), 12.6, 0.1);
        // EN ISO 13788 example shape: Ti 20, Te 0, surface 14 -> fRsi 0.70
        near("fRsi", Pro.fRsi(14, 20, 0), 0.70, 1e-9);
        // required fRsi for 20 C / 50 % inside, 0 C outside: (12.6 - 0) / 20 = 0.63
        near("fRsi,min", Pro.fRsi(Pro.moldLimit(20, 50), 20, 0), 0.63, 0.01);
        if (Pro.envelopeValid(20, 15)) throw new AssertionError("5 K across the envelope is not enough");
        // NETA bands
        int[][] sim = {{0, 0}, {2, 1}, {10, 2}, {16, 4}};
        for (int[] s : sim) if (Pro.severity(s[0] + 0.5, false) != s[1]) throw new AssertionError("similar " + s[0]);
        int[][] amb = {{5, 1}, {15, 2}, {30, 3}, {45, 4}};
        for (int[] s : amb) if (Pro.severity(s[0], true) != s[1]) throw new AssertionError("ambient " + s[0]);
        near("material", Pro.materialEmissivity("Oxidised copper 0.65"), 0.65, 1e-6);
        // Magnus round trips: the dew point saturates at the air's vapour pressure, the mold limit at 80 %
        near("es(0)", Pro.es(0), 6.112, 1e-12);
        near("es(20)", Pro.es(20), 23.37, 0.05);   // WMO table: 23.39 hPa
        near("dew round trip", Pro.es(Pro.dewPoint(23, 40)), 0.40 * Pro.es(23), 1e-9);
        near("mold round trip", 0.8 * Pro.es(Pro.moldLimit(23, 40)), 0.40 * Pro.es(23), 1e-9);
        near("dew below 0", Pro.dewPoint(5, 50), -4.6, 0.1);
        if (!(Pro.moldLimit(20, 90) > 20)) throw new AssertionError("above 80 % RH even air-temperature surfaces exceed 80 %");
        // surface RH: the air's own RH at air temperature, 100 at the dew point, 80 at the mold limit, 70 at the watch limit
        near("surfaceRh at air temp", Pro.surfaceRh(20, 20, 55), 55, 1e-9);
        near("surfaceRh at dew", Pro.surfaceRh(Pro.dewPoint(20, 50), 20, 50), 100, 1e-6);
        near("surfaceRh at mold limit", Pro.surfaceRh(Pro.moldLimit(20, 50), 20, 50), 80, 1e-6);
        if (!(Pro.surfaceRh(5, 20, 50) > 100)) throw new AssertionError("surfaceRh is not clamped");
        if (!(Pro.watchLimit(20, 50) > Pro.moldLimit(20, 50))) throw new AssertionError("watch limit is warmer than the mold limit");
        near("surfaceRh at watch limit", Pro.surfaceRh(Pro.watchLimit(20, 50), 20, 50), 70, 1e-6);
        // load: unchanged at 100 %, 50 % -> 2^1.6 = 3.03, linear in dT (negative too)
        near("load 100", Pro.fullLoadRise(12, 100), 12, 1e-12);
        near("load 50", Pro.fullLoadRise(10, 50), 30.3, 0.05);
        near("load negative", Pro.fullLoadRise(-10, 50), -30.3, 0.05);
        // fRsi is undefined (NaN, not Infinity) without an inside-outside difference
        if (!Double.isNaN(Pro.fRsi(15, 20, 20))) throw new AssertionError("fRsi with Ti == Te must be NaN");
        near("fRsi at outside temp", Pro.fRsi(0, 20, 0), 0, 1e-12);
        if (!Pro.envelopeValid(20, 10)) throw new AssertionError("10 K is enough");
        // NETA MTS Table 100.18 band edges: ambient 1-10 / 11-20 / 21-40 / >40, similar 1-3 / 4-15 / >15
        double[][] ambEdge = {{0.9, 0}, {1, 1}, {10, 1}, {10.5, 2}, {20, 2}, {21, 3}, {40, 3}, {41, 4}};
        for (double[] e : ambEdge) if (Pro.severity(e[0], true) != (int) e[1]) throw new AssertionError("ambient edge " + e[0]);
        double[][] simEdge = {{0.9, 0}, {1, 1}, {3, 1}, {4, 2}, {15, 2}, {16, 4}, {-5, 0}};
        for (double[] e : simEdge) if (Pro.severity(e[0], false) != (int) e[1]) throw new AssertionError("similar edge " + e[0]);
        if (Pro.severity(Double.NaN, true) != 0 || Pro.severity(Double.NaN, false) != 0) throw new AssertionError("NaN dT is not major");
        for (String m : Pro.MATERIALS) {
            float e = Pro.materialEmissivity(m);
            if (!(e > 0 && e <= 1)) throw new AssertionError("emissivity " + m);
        }
        // TIFF structure, checked by a minimal reader (also odd-length and inline short strings)
        TiffCheck.validate(Tiff.float32(3, 2, new float[]{-1.5f, 0, 1, 2, 3, 400.25f}, "{}", "Emberglass", "2026:11:16 17:00:00"),
                3, 2, new float[]{-1.5f, 0, 1, 2, 3, 400.25f}, "{}");
        TiffCheck.validate(Tiff.float32(2, 1, new float[]{7, 8}, "odd length", "x", "bad date"), 2, 1, new float[]{7, 8}, "odd length");
        // radiometric TIFF: float32 temperatures + JSON description, read back by tools in test/run.sh
        float[] t = new float[6 * 4];
        for (int i = 0; i < t.length; i++) t[i] = 20.5f + i * 0.25f;
        byte[] tif = Tiff.float32(6, 4, t, "{\"unit\":\"C\"}", "Emberglass test", "2026:11:16 17:00:00");
        if (tif[0] != 'I' || tif[2] != 42) throw new AssertionError("tiff header");
        TiffCheck.validate(tif, 6, 4, t, "{\"unit\":\"C\"}");
        try { java.nio.file.Files.write(java.nio.file.Paths.get(a.length > 0 ? a[0] : "check.tif"), tif); }
        catch (java.io.IOException e) { throw new AssertionError(e); }
        checkFmt();
        System.out.println("ProCheck ok");
    }

    /** Fmt.fixed must print exactly what String.format(Locale.US, "%.Nf", float) prints. */
    static void checkFmt() {
        java.util.Random rnd = new java.util.Random(42);
        float[] special = {0f, -0f, 0.5f, 1.5f, 2.5f, -0.5f, 0.125f, 0.375f, 1.005f, 2.675f, 20.05f, 20.15f, -0.04f, -0.004f,
                0.0005f, 0.9999f, 99.995f, 600f, -40f, 1e8f, 3.4e38f, Float.MIN_VALUE, Float.NaN, Float.POSITIVE_INFINITY,
                Float.NEGATIVE_INFINITY, 273.15f, 36.6f, 0.95f, 23.45f, 23.55f};
        for (int n = 0; n < 400_000; n++) {
            float v;
            if (n < special.length) v = special[n];
            else if (n % 4 == 0) v = (rnd.nextInt(2_000_000) - 1_000_000) / 1000f + 0.0005f * (rnd.nextInt(3) - 1);   // near ties
            else if (n % 4 == 1) v = (rnd.nextInt(200_000) - 100_000) / 200f;   // exact .xx5 ties
            else if (n % 4 == 2) v = Float.intBitsToFloat(rnd.nextInt());
            else v = (float) (rnd.nextGaussian() * 100);
            if (Math.abs(v) >= 1e9f && !Float.isInfinite(v) && n % 4 == 2) continue;
            for (int d = 0; d <= 4; d++) {
                String want = String.format(java.util.Locale.US, "%." + d + "f", v);
                String got = Fmt.fixed(new StringBuilder(), v, d).toString();
                if (!want.equals(got)) throw new AssertionError("Fmt " + v + " %." + d + "f: got " + got + ", want " + want);
            }
        }
        if (!"null".equals(Fmt.fixedOrNull(new StringBuilder(), Float.NaN, 3).toString())) throw new AssertionError("Fmt null");

        // 32 frames of a wall at 20 C with one pixel reading 0.4 C high: only that pixel is corrected, the level stays
        double[] sum = {640, 640, 652.8, 640};
        float[] ff = new float[4];
        Pro.flatField(sum, 32, ff);
        for (int i = 0; i < 4; i++)
            if (Math.abs(sum[i] / 32 - ff[i] - 20.1) > 1e-4) throw new AssertionError("flat field " + i + ": " + ff[i]);
    }
}
