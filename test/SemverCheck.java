package app.emberglass;

/** Runnable check of the release order (Semver.java): ./test/run.sh (plain JDK). */
public class SemverCheck {
    public static void main(String[] args) {
        lt("1.9.0", "1.10.0");
        lt("1.9.0", "1.9.1");
        lt("0.3.0-beta.1", "0.3.0-beta.2");
        lt("0.3.0-beta.9", "0.3.0-beta.10");
        lt("0.3.0-beta.9", "0.3.0");
        eq("v1.9.0", "1.9.0");
        eq("0.6", "0.6.0");
        System.out.println("SemverCheck ok");
    }

    static void lt(String a, String b) {
        if (Semver.compare(a, b) >= 0 || Semver.compare(b, a) <= 0) throw new AssertionError(a + " < " + b);
    }

    static void eq(String a, String b) {
        if (Semver.compare(a, b) != 0 || Semver.compare(b, a) != 0) throw new AssertionError(a + " == " + b);
    }
}
