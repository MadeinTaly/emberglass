package app.emberglass;

import android.opengl.GLES30;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.ShortBuffer;

/**
 * Draws the relief: the temperature field as terrain, its cut sides showing the color scale, a sheet of glass at the
 * threshold and a soft shadow. No vertex data: every position comes from gl_VertexID and the field texture.
 * GL thread only; the constructor throws when a driver refuses a shader.
 */
final class ReliefGl {
    private static final int N = 192, W = Thermal.W, H = Thermal.H;
    private static final float BASE = 0.11f;

    private static final String HEAD = "#version 300 es\nprecision highp float; precision highp int;\n"
            + "uniform highp sampler2D uField; uniform highp sampler2D uCurve; uniform sampler2D uLut;\n"
            + "uniform mat4 uM; uniform mat3 uR; uniform vec2 uHalf, uSize, uO, uA, uB; uniform vec3 uZones, uDewC, uMoldC, uWatchC;\n"
            + "uniform float uAmp, uTilt, uGz, uBase; uniform int uGlass, uBld, uEq;\n"
            + "vec4 field(vec2 q) { return textureLod(uField, uO + q.x * uA + q.y * uB, 0.0); }\n"
            + "float height(vec2 q) { return clamp(field(q).g, -0.08, 1.6); }\n";

    private static final String COLOR = "vec3 lut(float i) { return texture(uLut, vec2((clamp(i, 0.0, 1.0) * 255.0 + 0.5) / 256.0, 0.5)).rgb; }\n"
            + "vec3 zones(vec3 c, float t) { if (uBld == 0) return c;\n"
            + "  float g = dot(c, vec3(0.333)), w = max(fwidth(t), 0.002); c = mix(vec3(0.33, 0.36, 0.38), vec3(0.62, 0.65, 0.67), g);\n"
            + "  c = mix(c, uWatchC * (0.45 + 0.4 * g), 0.22 * (1.0 - smoothstep(uZones.z - w, uZones.z + w, t)));\n"
            + "  c = mix(c, uMoldC * (0.55 + 0.35 * g), 0.94 * (1.0 - smoothstep(uZones.y - w, uZones.y + w, t)));\n"
            + "  return mix(c, uDewC * (0.60 + 0.35 * g), 0.96 * (1.0 - smoothstep(uZones.x - w, uZones.x + w, t))); }\n";

    private static final String TERRAIN_VS = HEAD + "out vec2 vQ; out float vZ;\n"
            + "void main() { vQ = vec2(float(gl_VertexID % " + N + "), float(gl_VertexID / " + N + ")) / " + (N - 1) + ".0;\n"
            + "  vZ = height(vQ) * uAmp; gl_Position = uM * vec4((vQ.x - 0.5) * 2.0 * uHalf.x, (0.5 - vQ.y) * 2.0 * uHalf.y, vZ, 1.0); }\n";

    private static final String TERRAIN_FS = HEAD + COLOR + "in vec2 vQ; in float vZ; out vec4 o;\n"
            + "void main() { vec4 f = field(vQ); vec2 e = 1.5 / uSize;\n"
            + "  float gx = (height(vQ + vec2(e.x, 0.0)) - height(vQ - vec2(e.x, 0.0))) * uAmp / (4.0 * e.x * uHalf.x);\n"
            + "  float gy = (height(vQ + vec2(0.0, e.y)) - height(vQ - vec2(0.0, e.y))) * uAmp / (4.0 * e.y * uHalf.y);\n"
            + "  vec3 n = normalize(uR * vec3(-gx, gy, 1.0)), l = normalize(vec3(-0.55, 0.62, 0.62)), c = zones(lut(f.a), f.g);\n"
            + "  float d = dot(n, l) * 0.5 + 0.5, sp = pow(max(dot(n, normalize(l + vec3(0.0, 0.1, 1.0))), 0.0), 42.0);\n"
            + "  float ao = clamp(1.0 - (f.b - f.g) * 1.7, 0.5, 1.08), rim = pow(1.0 - clamp(n.z, 0.0, 1.0), 3.0);\n"
            + "  c = mix(c, c * (0.34 + 1.15 * d * d) * ao + vec3(1.0, 0.97, 0.93) * sp * 0.16 + c * rim * 0.25, uTilt);\n"
            + "  if (uGlass == 1) { float z = height(vQ) * uAmp - uGz, aa = max(fwidth(z), 1e-5);\n"
            + "    if (uBld == 0) c = mix(c, mix(c * 0.62, vec3(0.62, 0.70, 0.74) * (0.3 + 0.5 * d), 0.24), 1.0 - smoothstep(-0.004, 0.0, z));\n"
            + "    float line = (1.0 - smoothstep(0.7, 1.9, abs(z) / aa)) * smoothstep(0.0002, 0.0012, aa); c = mix(c, vec3(1.0), line * 0.9 * uTilt); }\n"
            + "  o = vec4(c, 1.0); }\n";

    private static final String WALL_VS = HEAD + "out float vZ; out vec2 vQ; out vec3 vN;\n"
            + "void main() { int s = gl_VertexID / " + 2 * N + ", i = gl_VertexID % " + 2 * N + "; float a = float(i / 2) / " + (N - 1) + ".0;\n"
            + "  vQ = s == 0 ? vec2(a, 1.0) : s == 1 ? vec2(a, 0.0) : s == 2 ? vec2(0.0, a) : vec2(1.0, a);\n"
            + "  vN = s == 0 ? vec3(0.0, -1.0, 0.0) : s == 1 ? vec3(0.0, 1.0, 0.0) : s == 2 ? vec3(-1.0, 0.0, 0.0) : vec3(1.0, 0.0, 0.0);\n"
            + "  vZ = i % 2 == 0 ? height(vQ) * uAmp : -uBase;\n"
            + "  gl_Position = uM * vec4((vQ.x - 0.5) * 2.0 * uHalf.x, (0.5 - vQ.y) * 2.0 * uHalf.y, vZ, 1.0); }\n";

    /** The cut shows the scale: at each height the color of that temperature; the base is plain graphite. */
    private static final String WALL_FS = HEAD + COLOR + "in float vZ; in vec2 vQ; in vec3 vN; out vec4 o;\n"
            + "void main() { float t = vZ / max(uAmp, 1e-4), i = t;\n"
            + "  if (uEq == 1) i = texelFetch(uCurve, ivec2(clamp(int(t * " + Thermal.CURVE_BINS + ".0), 0, " + (Thermal.CURVE_BINS - 1) + "), 0), 0).r / 255.0;\n"
            + "  float d = dot(uR * vN, normalize(vec3(-0.55, 0.62, 0.62))) * 0.5 + 0.5;\n"
            + "  vec3 c = zones(lut(i), t) * (0.42 + 0.55 * d);\n"
            + "  c = mix(c, vec3(0.150, 0.165, 0.176) * (0.7 + 0.6 * d), 1.0 - smoothstep(-0.004, 0.004, vZ));\n"
            + "  c += 0.22 * (1.0 - smoothstep(0.0, 0.010, height(vQ) * uAmp - vZ));\n"
            + "  if (uGlass == 1) c = mix(c, vec3(1.0), 0.75 * (1.0 - smoothstep(0.6, 1.6, abs(vZ - uGz) / max(fwidth(vZ), 1e-5))));\n"
            + "  o = vec4(c, 1.0); }\n";

    // kinds: 0 shadow on the ground, 1 glass, 2 lower edge of the glass, 3 studio light behind everything
    private static final String QUAD_VS = "#version 300 es\nprecision highp float; precision highp int;\n"
            + "uniform mat4 uM; uniform vec2 uExt; uniform float uZq; uniform int uKind; out vec2 vP;\n"
            + "void main() { vec2 q = vec2(float(gl_VertexID & 1), float(gl_VertexID >> 1)) * 2.0 - 1.0; vP = q * uExt;\n"
            + "  gl_Position = uKind == 3 ? vec4(q, 0.0, 1.0) : uM * vec4(vP, uZq, 1.0); }\n";

    private static final String QUAD_FS = "#version 300 es\nprecision highp float; precision highp int;\n"
            + "in vec2 vP; out vec4 o; uniform vec2 uBox; uniform float uA, uShift; uniform vec3 uTint; uniform int uKind;\n"
            + "float box(vec2 p, vec2 b, float r) { vec2 q = abs(p) - b + r; return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - r; }\n"
            + "void main() {\n"
            + "  if (uKind == 3) { float d = length((vP - vec2(-0.32, 0.56)) * vec2(0.45, 0.59));\n"
            + "    vec3 c = d < 0.48 ? mix(vec3(0.263, 0.290, 0.310), vec3(0.173, 0.192, 0.204), d / 0.48) : mix(vec3(0.173, 0.192, 0.204), vec3(0.118, 0.129, 0.137), min(1.0, (d - 0.48) / 0.52));\n"
            + "    o = vec4(c, 1.0) * uA; return; }\n"
            + "  if (uKind == 0) { o = vec4(0.0, 0.0, 0.0, exp(-max(box(vP - vec2(0.05, -0.07), uBox, 0.05), 0.0) * 7.5) * 0.62 * uA); return; }\n"
            + "  float d = box(vP, uBox, 0.055), w = fwidth(d), in_ = 1.0 - smoothstep(-w, w, d); if (in_ <= 0.0) discard;\n"
            + "  if (uKind == 2) { o = vec4(uTint * 0.8, 1.0) * (1.0 - smoothstep(w * 0.6, w * 2.0, abs(d + w))) * 0.35 * uA; return; }\n"
            + "  float s = vP.x * 0.80 + vP.y * 0.60 + uShift;\n"
            + "  float sheen = smoothstep(-0.10, 0.10, s) * (1.0 - smoothstep(0.34, 0.60, s)) * 0.13 + smoothstep(0.70, 0.74, s) * (1.0 - smoothstep(0.80, 0.86, s)) * 0.09;\n"
            + "  float e = 1.0 - smoothstep(w * 0.8, w * 2.2, abs(d + w * 1.2)), a = (0.085 + sheen + exp(d * 16.0) * 0.10) * in_ + e * 0.8;\n"
            + "  o = vec4(mix(uTint, vec3(1.0), clamp(sheen * 4.0 + e, 0.0, 1.0)), 1.0) * clamp(a, 0.0, 0.95) * uA; }\n";

    private final int terrain, wall, quad, tex, ibo;
    private final float[] raw = new float[W * H], soft = new float[W * H], wide = new float[W * H], tmp = new float[W * H];
    private final float[] row = new float[W * 4], m = new float[16], r = new float[9], rt = new float[9];
    private final FloatBuffer px = ByteBuffer.allocateDirect(W * H * 16).order(ByteOrder.nativeOrder()).asFloatBuffer();

    ReliefGl() {
        terrain = ThermalView.link(TERRAIN_VS, TERRAIN_FS);
        wall = ThermalView.link(WALL_VS, WALL_FS);
        quad = ThermalView.link(QUAD_VS, QUAD_FS);
        int[] id = new int[1];
        GLES30.glGenTextures(1, id, 0);
        tex = id[0];
        GLES30.glActiveTexture(GLES30.GL_TEXTURE3);   // not over the palette, which is bound by now
        ThermalView.texture(tex, GLES30.GL_LINEAR);
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA16F, W, H, 0, GLES30.GL_RGBA, GLES30.GL_FLOAT, null);
        ShortBuffer ix = ByteBuffer.allocateDirect((N - 1) * (N - 1) * 12).order(ByteOrder.nativeOrder()).asShortBuffer();
        for (int y = 0; y < N - 1; y++)
            for (int x = 0; x < N - 1; x++) {
                int a = y * N + x;
                ix.put((short) a).put((short) (a + 1)).put((short) (a + N)).put((short) (a + 1)).put((short) (a + N + 1)).put((short) (a + N));
            }
        ix.flip();
        GLES30.glGenBuffers(1, id, 0);
        ibo = id[0];
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, ibo);
        GLES30.glBufferData(GLES30.GL_ELEMENT_ARRAY_BUFFER, ix.capacity() * 2, ix, GLES30.GL_STATIC_DRAW);
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, 0);
    }

    /** The field as the shaders want it: 0..1 of the color range, plain, smoothed, widely smoothed (for the shade in the valleys) and as palette index. */
    private void upload(Thermal th, float lo, float span) {
        synchronized (th.frameLock) { System.arraycopy(th.view, 0, raw, 0, raw.length); }
        Relief.blur(raw, soft, tmp, W, H, 1);
        Relief.blur(soft, soft, tmp, W, H, 1);
        Relief.blur(soft, soft, tmp, W, H, 1);
        Relief.blur(soft, wide, tmp, W, H, 9);
        px.clear();
        for (int y = 0, i = 0; y < H; y++) {
            for (int x = 0; x < row.length; x += 4, i++) {
                row[x] = (raw[i] - lo) / span;
                row[x + 1] = (soft[i] - lo) / span;
                row[x + 2] = (wide[i] - lo) / span;
                row[x + 3] = th.index(soft[i]) / 255f;
            }
            px.put(row);
        }
        px.flip();
        GLES30.glActiveTexture(GLES30.GL_TEXTURE3);
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex);
        GLES30.glTexSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, W, H, GLES30.GL_RGBA, GLES30.GL_FLOAT, px);
    }

    /** Draws over the whole viewport. The caller has the contrast curve in texture unit 1 and the palette in unit 2. */
    void draw(Thermal th, Relief pose, float glass, int w, int h) {
        float lo = th.viewLo, span = Math.max(th.viewHi - lo, 0.5f), tilt = pose.tilt;
        upload(th, lo, span);
        float ow = th.outW(), oh = th.outH(), ratio = ow / oh, amp = Math.max(1e-4f, pose.amp * tilt), gz = (glass - lo) / span * amp;
        boolean pane = !Float.isNaN(glass);
        pose.matrix(w / (float) h, ratio, m, r);
        for (int i = 0; i < 9; i++) rt[i] = r[i % 3 * 3 + i / 3];   // GL wants columns

        GLES30.glDisable(GLES30.GL_DEPTH_TEST);
        GLES30.glEnable(GLES30.GL_BLEND);
        GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA);
        GLES30.glDisableVertexAttribArray(0);
        GLES30.glDisableVertexAttribArray(1);
        quad(3, 0, 1, 1, ratio, 1, tilt, pose);
        quad(0, -BASE * tilt - 0.05f, ratio + 0.8f, 1.8f, ratio, 1, tilt, pose);
        GLES30.glDisable(GLES30.GL_BLEND);
        GLES30.glEnable(GLES30.GL_DEPTH_TEST);
        GLES30.glDepthMask(true);

        for (int p : new int[]{terrain, wall}) {
            GLES30.glUseProgram(p);
            GLES30.glUniform1i(at(p, "uCurve"), 1); GLES30.glUniform1i(at(p, "uLut"), 2); GLES30.glUniform1i(at(p, "uField"), 3);
            GLES30.glUniformMatrix4fv(at(p, "uM"), 1, false, m, 0);
            GLES30.glUniformMatrix3fv(at(p, "uR"), 1, false, rt, 0);
            float[] o = th.toSensorF(0, 0), a = th.toSensorF(ow, 0), b = th.toSensorF(0, oh);
            GLES30.glUniform2f(at(p, "uO"), o[0] / W, o[1] / H);
            GLES30.glUniform2f(at(p, "uA"), (a[0] - o[0]) / W, (a[1] - o[1]) / H);
            GLES30.glUniform2f(at(p, "uB"), (b[0] - o[0]) / W, (b[1] - o[1]) / H);
            GLES30.glUniform2f(at(p, "uHalf"), ratio, 1);
            GLES30.glUniform2f(at(p, "uSize"), ow, oh);
            GLES30.glUniform1f(at(p, "uAmp"), amp); GLES30.glUniform1f(at(p, "uTilt"), tilt);
            GLES30.glUniform1f(at(p, "uBase"), BASE * tilt); GLES30.glUniform1f(at(p, "uGz"), gz);
            GLES30.glUniform1i(at(p, "uGlass"), pane ? 1 : 0); GLES30.glUniform1i(at(p, "uBld"), th.buildingOn ? 1 : 0);
            GLES30.glUniform1i(at(p, "uEq"), th.viewEq ? 1 : 0);
            GLES30.glUniform3f(at(p, "uZones"), (th.dewC - lo) / span, (th.moldC - lo) / span, (th.watchC - lo) / span);
            ThermalView.u3(at(p, "uDewC"), Thermal.CONDENSATION_COLOR);
            ThermalView.u3(at(p, "uMoldC"), Thermal.MOLD_COLOR);
            ThermalView.u3(at(p, "uWatchC"), Thermal.WATCH_COLOR);
            if (p == terrain) {
                GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, ibo);
                GLES30.glDrawElements(GLES30.GL_TRIANGLES, (N - 1) * (N - 1) * 6, GLES30.GL_UNSIGNED_SHORT, 0);
                GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, 0);
            } else for (int s = 0; s < 4; s++) GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, s * 2 * N, 2 * N);
        }

        if (pane) {
            GLES30.glEnable(GLES30.GL_BLEND);
            GLES30.glDepthMask(false);
            quad(2, gz - 0.022f, ratio + 0.075f, 1.075f, ratio + 0.075f, 1.075f, tilt, pose);
            quad(1, gz, ratio + 0.075f, 1.075f, ratio + 0.075f, 1.075f, tilt, pose);
            GLES30.glDepthMask(true);
            GLES30.glDisable(GLES30.GL_BLEND);
        }
        GLES30.glDisable(GLES30.GL_DEPTH_TEST);   // as the flat view expects it
    }

    private void quad(int kind, float z, float ex, float ey, float bx, float by, float alpha, Relief pose) {
        GLES30.glUseProgram(quad);
        GLES30.glUniformMatrix4fv(at(quad, "uM"), 1, false, m, 0);
        GLES30.glUniform1i(at(quad, "uKind"), kind);
        GLES30.glUniform1f(at(quad, "uZq"), z);
        GLES30.glUniform2f(at(quad, "uExt"), ex, ey);
        GLES30.glUniform2f(at(quad, "uBox"), bx, by);
        GLES30.glUniform1f(at(quad, "uA"), alpha);
        GLES30.glUniform1f(at(quad, "uShift"), pose.yaw * 1.1f + 0.1f);
        GLES30.glUniform3f(at(quad, "uTint"), 0.80f, 0.90f, 0.95f);
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4);
    }

    private final java.util.Map<Integer, java.util.Map<String, Integer>> locations = new java.util.HashMap<>();

    private int at(int program, String name) {
        java.util.Map<String, Integer> of = locations.get(program);
        if (of == null) locations.put(program, of = new java.util.HashMap<>());
        Integer l = of.get(name);
        if (l == null) of.put(name, l = GLES30.glGetUniformLocation(program, name));
        return l;
    }
}
