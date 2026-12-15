package app.emberglass;

/** Release tag order for the updater, checked by test/SemverCheck.java. */
final class Semver {
    private Semver() { }

    /** Semver-ish: 1.9.0 < 1.10.0, 0.3.0-beta.1 < 0.3.0-beta.2 < 0.3.0; a leading "v" is ignored. */
    static int compare(String a, String b) {
        String[] x = a.replaceFirst("^v", "").split("-", 2), y = b.replaceFirst("^v", "").split("-", 2);
        int c = parts(x[0], y[0]);
        if (c != 0) return c;
        if (x.length == 1 || y.length == 1) return y.length - x.length;   // a release beats its pre-releases
        return parts(x[1], y[1]);
    }

    private static int parts(String a, String b) {
        String[] x = a.split("\\."), y = b.split("\\.");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            String p = i < x.length ? x[i] : "0", q = i < y.length ? y[i] : "0";
            int c = p.matches("\\d+") && q.matches("\\d+") ? Long.compare(Long.parseLong(p), Long.parseLong(q)) : p.compareTo(q);
            if (c != 0) return Integer.signum(c);
        }
        return 0;
    }
}
