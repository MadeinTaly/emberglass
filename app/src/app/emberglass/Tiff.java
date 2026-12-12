package app.emberglass;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/**
 * Radiometric photo as a baseline TIFF: one 32-bit float sample per pixel = temperature in °C,
 * with the measurement metadata as JSON in ImageDescription. Opens in ImageJ/Fiji, MATLAB
 * (imread), Python (tifffile, Pillow), QGIS and GDAL without any vendor software.
 * Pure Java, checked by test/ProCheck.java.
 */
final class Tiff {
    private Tiff() { }

    static byte[] float32(int w, int h, float[] celsius, String description, String software, String dateTime) {
        if (w <= 0 || h <= 0 || celsius.length < w * h) throw new IllegalArgumentException("bad image size");
        byte[] desc = z(description), soft = z(software), date = z(dateTime.length() == 19 ? dateTime : "1970:01:01 00:00:00");
        int tags = 17;
        int ifd = 8, ifdSize = 2 + tags * 12 + 4;
        // values that do not fit in 4 bytes go after the IFD, each on a word (even) boundary (TIFF 6.0)
        int resOff = ifd + ifdSize;                          // XResolution, YResolution: 2 RATIONALs
        int descOff = resOff + 16;
        int softOff = even(descOff + (desc.length > 4 ? desc.length : 0));
        int dateOff = even(softOff + (soft.length > 4 ? soft.length : 0));
        int dataOff = (dateOff + (date.length > 4 ? date.length : 0) + 3) & ~3;
        ByteBuffer b = ByteBuffer.allocate(dataOff + w * h * 4).order(ByteOrder.LITTLE_ENDIAN);
        b.put((byte) 'I').put((byte) 'I').putShort((short) 42).putInt(ifd);
        b.putShort((short) tags);
        // tags in ascending order: type 2 ASCII, 3 SHORT, 4 LONG, 5 RATIONAL
        tag(b, 256, 4, 1, w);                       // ImageWidth
        tag(b, 257, 4, 1, h);                       // ImageLength
        tag(b, 258, 3, 1, 32);                      // BitsPerSample
        tag(b, 259, 3, 1, 1);                       // Compression: none
        tag(b, 262, 3, 1, 1);                       // Photometric: black is zero
        ascii(b, 270, desc, descOff);               // ImageDescription (JSON)
        tag(b, 273, 4, 1, dataOff);                 // StripOffsets
        tag(b, 277, 3, 1, 1);                       // SamplesPerPixel
        tag(b, 278, 4, 1, h);                       // RowsPerStrip: one strip
        tag(b, 279, 4, 1, w * h * 4);               // StripByteCounts
        tag(b, 282, 5, 1, resOff);                  // XResolution (baseline: required)
        tag(b, 283, 5, 1, resOff + 8);              // YResolution
        tag(b, 284, 3, 1, 1);                       // PlanarConfiguration
        tag(b, 296, 3, 1, 1);                       // ResolutionUnit: none
        ascii(b, 305, soft, softOff);               // Software
        ascii(b, 306, date, dateOff);               // DateTime "YYYY:MM:DD HH:MM:SS"
        tag(b, 339, 3, 1, 3);                       // SampleFormat: IEEE float
        b.putInt(0);                                // no next IFD
        b.putInt(1).putInt(1).putInt(1).putInt(1);  // 1/1 pixel per unit, x and y
        if (desc.length > 4) { b.position(descOff); b.put(desc); }
        if (soft.length > 4) { b.position(softOff); b.put(soft); }
        if (date.length > 4) { b.position(dateOff); b.put(date); }
        b.position(dataOff);
        for (int i = 0; i < w * h; i++) b.putFloat(celsius[i]);
        return b.array();
    }

    private static int even(int off) { return (off + 1) & ~1; }

    /** ASCII value: inline when it fits in the 4-byte value field, otherwise at off. */
    private static void ascii(ByteBuffer b, int id, byte[] v, int off) {
        if (v.length > 4) { tag(b, id, 2, v.length, off); return; }
        b.putShort((short) id).putShort((short) 2).putInt(v.length);
        for (int i = 0; i < 4; i++) b.put(i < v.length ? v[i] : 0);
    }

    private static void tag(ByteBuffer b, int id, int type, int count, int value) {
        b.putShort((short) id).putShort((short) type).putInt(count);
        if (type == 3 && count == 1) b.putShort((short) value).putShort((short) 0);   // SHORT is left-justified
        else b.putInt(value);
    }

    private static byte[] z(String s) {   // ASCII with a terminating NUL; non-ASCII becomes '?'
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        byte[] u = s.getBytes(StandardCharsets.US_ASCII);
        o.write(u, 0, u.length);
        o.write(0);
        return o.toByteArray();
    }
}
