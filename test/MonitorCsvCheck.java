package app.emberglass;

import java.util.List;
import java.util.TimeZone;

/** Plain-JDK check of the monitoring CSV helpers (MonitorCsv.java). */
public final class MonitorCsvCheck {
    private static int fails;

    private static void eq(Object got, Object want, String what) {
        if (!String.valueOf(got).equals(String.valueOf(want))) { fails++; System.out.println("FAIL " + what + ": got <" + got + "> want <" + want + ">"); }
    }

    public static void main(String[] a) {
        // quoting
        eq(MonitorCsv.field("plain"), "plain", "plain field");
        eq(MonitorCsv.field(""), "", "empty field");
        eq(MonitorCsv.field(null), "", "null field");
        eq(MonitorCsv.field("a,b"), "\"a,b\"", "comma quoted");
        eq(MonitorCsv.field("say \"hi\""), "\"say \"\"hi\"\"\"", "quotes doubled");
        eq(MonitorCsv.field("two\r\nlines"), "two  lines", "line breaks flattened");
        eq(MonitorCsv.split(MonitorCsv.field("x, \"y\"")).get(0), "x, \"y\"", "round trip");

        // header and rows have the same columns, for any region count
        for (int regions : new int[]{0, 1, 6}) {
            String header = MonitorCsv.header(regions);
            eq(header.endsWith("\n"), true, "header newline");
            List<String> h = MonitorCsv.split(header.substring(0, header.length() - 1));
            eq(h.size(), 2 + MonitorCsv.HEAD_COLS + 3 * regions + MonitorCsv.TAIL_COLS + 1, "header columns, regions=" + regions);
            eq(h.get(h.size() - 1), "event", "last column");
            String row = MonitorCsv.eventRow(90_500, 0, TimeZone.getTimeZone("UTC"), regions, "alarm: above 60, \"hot\"");
            eq(row.endsWith("\n") && row.indexOf('\n') == row.length() - 1, true, "one line per row");
            List<String> r = MonitorCsv.split(row.substring(0, row.length() - 1));
            eq(r.size(), h.size(), "event row columns, regions=" + regions);
            eq(r.get(r.size() - 1), "alarm: above 60, \"hot\"", "event text survives");
            eq(r.get(1), "90.5", "elapsed seconds");
        }

        // the skipped-snapshot event is a plain single field (no quoting needed, no separator)
        eq(MonitorCsv.field(MonitorCsv.SNAPSHOT_NO_FRAME), MonitorCsv.SNAPSHOT_NO_FRAME, "no-frame event");

        // timestamps carry their UTC offset
        eq(MonitorCsv.time(0, TimeZone.getTimeZone("UTC")), "1970-01-01T00:00:00Z", "UTC time");
        eq(MonitorCsv.time(0, TimeZone.getTimeZone("GMT+02:00")), "1970-01-01T02:00:00+02:00", "offset time");
        long summer = 1751328000000L;   // 2025-07-01T00:00:00Z
        eq(MonitorCsv.time(summer, TimeZone.getTimeZone("Europe/Rome")), "2025-07-01T02:00:00+02:00", "DST offset");

        // JSON text
        eq(MonitorCsv.jsonText("a\"b\\c\nd"), "a'b\\\\c d", "json escaping");

        if (fails > 0) { System.out.println(fails + " monitor CSV checks failed"); System.exit(1); }
        System.out.println("monitor CSV checks ok");
    }
}
