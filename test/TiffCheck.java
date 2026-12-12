package app.emberglass;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/** Minimal baseline-TIFF reader used by ProCheck: checks the structure Tiff.float32 writes. */
final class TiffCheck {
    private TiffCheck() { }

    private static void check(boolean ok, String what) { if (!ok) throw new AssertionError("tiff: " + what); }

    static void validate(byte[] f, int w, int h, float[] want, String desc) {
        ByteBuffer b = ByteBuffer.wrap(f).order(ByteOrder.LITTLE_ENDIAN);
        check(f[0] == 'I' && f[1] == 'I' && b.getShort(2) == 42, "header");
        int ifd = b.getInt(4);
        check(ifd % 2 == 0 && ifd + 2 <= f.length, "IFD offset");
        int n = b.getShort(ifd) & 0xffff;
        check(ifd + 2 + n * 12 + 4 <= f.length, "IFD size");
        check(b.getInt(ifd + 2 + n * 12) == 0, "single IFD");
        int[] size = {0, 1, 1, 2, 4, 8};
        long[] val = new long[400];
        java.util.Arrays.fill(val, -1);
        String gotDesc = null;
        int last = -1;
        for (int k = 0; k < n; k++) {
            int e = ifd + 2 + k * 12;
            int id = b.getShort(e) & 0xffff, type = b.getShort(e + 2), count = b.getInt(e + 4);
            check(id > last, "tags ascending at " + id);
            last = id;
            check(type >= 1 && type <= 5 || type == 11, "type of " + id);
            int bytes = count * (type == 11 ? 4 : size[type]);
            int at = bytes <= 4 ? e + 8 : b.getInt(e + 8);
            if (bytes > 4) check(at % 2 == 0 && at + bytes <= f.length && at >= ifd + 2 + n * 12 + 4, "value offset of " + id);
            if (type == 2) {
                check(f[at + count - 1] == 0, "ASCII NUL of " + id);
                if (id == 270) gotDesc = new String(f, at, count - 1, StandardCharsets.US_ASCII);
            } else if (type == 3 && count == 1) val[id] = b.getShort(at) & 0xffff;
            else if (type == 4 && count == 1) val[id] = b.getInt(at) & 0xffffffffL;
            else if (type == 5) check(b.getInt(at + 4) != 0, "rational denominator of " + id);
            if (id < val.length && type == 5) val[id] = 1;
        }
        check(val[256] == w && val[257] == h, "size");
        check(val[258] == 32 && val[339] == 3 && val[277] == 1, "float32 samples");
        check(val[259] == 1, "uncompressed");
        check(val[262] == 1, "photometric");
        check(val[282] == 1 && val[283] == 1 && val[296] >= 1, "resolution tags (baseline)");
        check(val[278] >= h && val[279] == (long) w * h * 4, "one strip");
        long off = val[273];
        check(off % 4 == 0 && off + (long) w * h * 4 <= f.length, "strip offset");
        for (int i = 0; i < w * h; i++) check(b.getFloat((int) off + 4 * i) == want[i], "pixel " + i);
        check(desc.equals(gotDesc), "description " + gotDesc);
    }
}
