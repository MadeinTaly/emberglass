package app.emberglass;

/** Checks the relief geometry: flat it must be exactly the letterboxed image, tilted it must stay in view and rise upwards. */
public final class ReliefCheck {
    public static void main(String[] a) {
        float[] m = new float[16], r = new float[9], p = new float[2];
        for (float[] c : new float[][]{{390, 520, 256, 192}, {390, 520, 192, 256}, {520, 390, 256, 192}, {300, 600, 192, 256}}) {
            float w = c[0], h = c[1], ratio = c[2] / c[3], k = Math.min(w / c[2], h / c[3]);
            Relief flat = new Relief();
            flat.matrix(w / h, ratio, m, r);
            for (float[] q : new float[][]{{0, 0}, {1, 0}, {0, 1}, {1, 1}, {0.3f, 0.7f}}) {
                Relief.project(m, ratio, q[0], q[1], 0, w, h, p);
                near(p[0], (w - c[2] * k) / 2 + q[0] * c[2] * k, 0.01f);
                near(p[1], (h - c[3] * k) / 2 + q[1] * c[3] * k, 0.01f);
            }
            Relief up = new Relief();
            up.tilt = 1;
            for (float yaw : new float[]{-0.5f, 0, 0.5f}) {
                up.yaw = yaw;
                up.matrix(w / h, ratio, m, r);
                for (float[] q : new float[][]{{0, 0}, {1, 0}, {0, 1}, {1, 1}}) {
                    Relief.project(m, ratio, q[0], q[1], 0, w, h, p);
                    check(p[0] > -0.03f * w && p[0] < 1.03f * w && p[1] > 0 && p[1] < h, "corner out of view: " + p[0] + "," + p[1] + " in " + w + "x" + h);
                }
                Relief.project(m, ratio, 0.5f, 0.5f, 0, w, h, p);
                float ground = p[1];
                Relief.project(m, ratio, 0.5f, 0.5f, up.amp, w, h, p);
                check(p[1] < ground - 0.03f * h, "warmer must be higher");
                for (int i = 0; i < 3; i++) near(r[i * 3] * r[i * 3] + r[i * 3 + 1] * r[i * 3 + 1] + r[i * 3 + 2] * r[i * 3 + 2], 1, 1e-4f);
            }
        }
        int w = 37, h = 23;
        float[] src = new float[w * h], out = new float[w * h], tmp = new float[w * h];
        java.util.Arrays.fill(src, 21.5f);
        Relief.blur(src, out, tmp, w, h, 9);
        for (float v : out) near(v, 21.5f, 1e-3f);
        java.util.Arrays.fill(src, 0);
        src[11 * w + 18] = 9;
        Relief.blur(src, out, tmp, w, h, 1);
        near(out[11 * w + 18], 1, 1e-4f);
        near(out[10 * w + 17], 1, 1e-4f);
        near(out[11 * w + 20], 0, 1e-4f);
        Relief.blur(src, src, tmp, w, h, 1);   // in place
        for (int i = 0; i < src.length; i++) near(src[i], out[i], 1e-6f);
        System.out.println("relief ok");
    }

    private static void near(float a, float b, float e) { check(Math.abs(a - b) <= e, a + " is not " + b); }

    private static void check(boolean ok, String why) { if (!ok) throw new AssertionError(why); }
}
