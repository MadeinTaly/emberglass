package app.emberglass;

/**
 * Geometry of the relief view: the image as a slab whose height is the temperature. At tilt 0 it is exactly the
 * flat image. Pure math, checked by test/ReliefCheck.java; the pose is written by the UI thread and read by the GL thread.
 */
final class Relief {
    static final float AMP = 0.52f;   // height of the full color range; the short side of the slab is about 2
    private static final float DIST = 5.2f, NEAR = 1, FAR = 14;

    volatile float tilt, yaw = -0.5f, pitch = 0.98f, zoom = 1, amp = AMP, lift;

    /**
     * Column-major projection into m and rotation (row-major) into r, for a view and an image of the given
     * width/height ratios. The slab spans -imageRatio..imageRatio by -1..1.
     */
    void matrix(float viewRatio, float imageRatio, float[] m, float[] r) {
        float t = tilt, a = t * pitch, y = t * yaw;
        float ca = (float) Math.cos(a), sa = (float) Math.sin(a), cy = (float) Math.cos(y), sy = (float) Math.sin(y);
        float flat = Math.min(1, viewRatio / imageRatio);   // the whole image fits, as in the flat view
        float wide = imageRatio * 0.88f + 0.48f;            // half width of the slab turned by half a radian
        float k = flat * (1 - t) + Math.min(0.82f * viewRatio / wide, 0.78f) * zoom * t;
        r[0] = cy; r[1] = -sy; r[2] = 0;
        r[3] = sy * ca; r[4] = cy * ca; r[5] = sa;
        r[6] = -sy * sa; r[7] = -cy * sa; r[8] = ca;
        float fx = DIST * k / viewRatio, fy = DIST * k, c = (FAR + NEAR) / (NEAR - FAR), d = 2 * FAR * NEAR / (NEAR - FAR);
        for (int j = 0; j < 3; j++) {
            m[j * 4] = r[j] * fx;
            m[j * 4 + 1] = r[3 + j] * fy;
            m[j * 4 + 2] = r[6 + j] * c;
            m[j * 4 + 3] = -r[6 + j];
        }
        m[12] = 0;
        m[13] = lift * t * DIST;
        m[14] = -DIST * c + d;
        m[15] = DIST;
    }

    /** View pixel {x, y} of the image point (u, v), both 0..1 from the top left, at height z in slab units. */
    static void project(float[] m, float imageRatio, float u, float v, float z, float w, float h, float[] out) {
        float x = (u - 0.5f) * 2 * imageRatio, y = (0.5f - v) * 2;
        float q = m[3] * x + m[7] * y + m[11] * z + m[15];
        out[0] = ((m[0] * x + m[4] * y + m[8] * z + m[12]) / q * 0.5f + 0.5f) * w;
        out[1] = (0.5f - (m[1] * x + m[5] * y + m[9] * z + m[13]) / q * 0.5f) * h;
    }

    /** Box blur with radius r, clamped at the edges, rows then columns; dst may be src. */
    static void blur(float[] src, float[] dst, float[] tmp, int w, int h, int r) {
        float n = 1f / (2 * r + 1);
        for (int y = 0; y < h; y++) {
            int o = y * w;
            float s = src[o] * (r + 1);
            for (int i = 1; i <= r; i++) s += src[o + Math.min(i, w - 1)];
            for (int x = 0; x < w; x++) {
                tmp[o + x] = s * n;
                s += src[o + Math.min(w - 1, x + r + 1)] - src[o + Math.max(0, x - r)];
            }
        }
        for (int x = 0; x < w; x++) {
            float s = tmp[x] * (r + 1);
            for (int i = 1; i <= r; i++) s += tmp[Math.min(i, h - 1) * w + x];
            for (int y = 0; y < h; y++) {
                dst[y * w + x] = s * n;
                s += tmp[Math.min(h - 1, y + r + 1) * w + x] - tmp[Math.max(0, y - r) * w + x];
            }
        }
    }
}
