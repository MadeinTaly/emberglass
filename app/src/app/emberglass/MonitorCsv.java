package app.emberglass;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

/** Pure CSV / JSON text helpers of the monitoring log (no Android dependencies, tested by test/MonitorCsvCheck). */
final class MonitorCsv {
    private MonitorCsv() { }

    /** Event logged when a time-lapse snapshot is skipped because no fresh frame arrived. */
    static final String SNAPSHOT_NO_FRAME = "snapshot skipped: no frame from the camera";

    /** Columns after elapsed_s and before the regions: max, min, center, spot, max_x, max_y. */
    static final int HEAD_COLS = 6;
    /** Columns after the regions and before the event: sensor_vtemp, alarm, rate, fRsi, dew. */
    static final int TAIL_COLS = 5;

    /** Header line (with '\n'); one name per column of a data or event row. */
    static String header(int regions) {
        StringBuilder h = new StringBuilder("time,elapsed_s,max_C,min_C,center_C,spot_C,max_x,max_y");
        for (int i = 1; i <= regions; i++) h.append(",r").append(i).append("_min_C,r").append(i).append("_max_C,r").append(i).append("_avg_C");
        return h.append(",sensor_vtemp,alarm,rate_C_per_min,fRsi_min,dew_C,event\n").toString();
    }

    /** ISO 8601 local time with the UTC offset, so rows stay unambiguous across DST changes. */
    static String time(long ms, TimeZone tz) {
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US);
        f.setTimeZone(tz);
        return f.format(new Date(ms));
    }

    /** "time,elapsed" prefix of every row. */
    static StringBuilder prefix(long nowMs, long startMs, TimeZone tz) {
        return new StringBuilder(time(nowMs, tz)).append(',').append(String.format(Locale.US, "%.1f", (nowMs - startMs) / 1000f));
    }

    /** A row with only the event column filled (with '\n'). */
    static String eventRow(long nowMs, long startMs, TimeZone tz, int regions, String event) {
        StringBuilder b = prefix(nowMs, startMs, tz);
        for (int i = 0; i < HEAD_COLS + 3 * regions + TAIL_COLS; i++) b.append(',');
        return b.append(',').append(field(event)).append('\n').toString();
    }

    /** RFC 4180: quote a field with a separator or quote; line breaks become spaces (one row per line). */
    static String field(String s) {
        if (s == null) return "";
        s = s.replace('\r', ' ').replace('\n', ' ');
        return s.indexOf(',') < 0 && s.indexOf('"') < 0 ? s : '"' + s.replace("\"", "\"\"") + '"';
    }

    /** Splits one RFC 4180 line (without '\n') into its fields; for the tests. */
    static List<String> split(String line) {
        List<String> r = new ArrayList<>();
        StringBuilder f = new StringBuilder();
        boolean q = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (q) {
                if (c == '"' && i + 1 < line.length() && line.charAt(i + 1) == '"') { f.append('"'); i++; }
                else if (c == '"') q = false;
                else f.append(c);
            } else if (c == '"') q = true;
            else if (c == ',') { r.add(f.toString()); f.setLength(0); }
            else f.append(c);
        }
        r.add(f.toString());
        return r;
    }

    /** Text for a JSON string literal: quotes become apostrophes, backslashes escaped, control chars spaces. */
    static String jsonText(String s) {
        StringBuilder b = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch == '"') b.append('\'');
            else if (ch == '\\') b.append("\\\\");
            else if (ch < 0x20) b.append(' ');
            else b.append(ch);
        }
        return b.toString();
    }
}
