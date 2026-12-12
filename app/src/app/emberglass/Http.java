package app.emberglass;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Plain-JDK protocol helpers for {@link Web}: bounded HTTP request parsing, query decoding,
 * RFC 6455 framing and origin checks. No Android types, so test/HttpCheck.java can run it.
 */
final class Http {
    private Http() { }

    static final int MAX_LINE = 8192, MAX_HEADERS = 64;

    /** Malformed or oversized request; answered with 400 (or 431) and the connection closed. */
    static final class BadRequest extends IOException {
        final int code;
        BadRequest(int code, String msg) { super(msg); this.code = code; }
    }

    static final class Request {
        String method, target, path;
        /** Header names in lower case; the first occurrence wins. */
        final Map<String, String> headers = new HashMap<>();
        Map<String, String> args;
        String header(String name) { return headers.get(name); }
    }

    /**
     * Reads the request line and headers. Null if the client closed before sending anything.
     * Lines are limited to {@link #MAX_LINE} bytes, headers to {@link #MAX_HEADERS}, and the whole
     * head must arrive before {@code deadline} (System.currentTimeMillis()) - against slowloris.
     */
    static Request read(InputStream in, long deadline) throws IOException {
        String line = readLine(in, deadline);
        while (line != null && line.isEmpty()) line = readLine(in, deadline);   // RFC 7230 3.5: ignore leading CRLF
        if (line == null) return null;
        String[] parts = line.split(" ");
        if (parts.length != 3 || !parts[2].startsWith("HTTP/1.")) throw new BadRequest(400, "bad request line");
        Request r = new Request();
        r.method = parts[0];
        r.target = parts[1];
        if (!r.target.startsWith("/")) throw new BadRequest(400, "bad target");
        for (int n = 0; ; n++) {
            String h = readLine(in, deadline);
            if (h == null) throw new EOFException("end of stream in headers");
            if (h.isEmpty()) break;
            if (n >= MAX_HEADERS) throw new BadRequest(431, "too many headers");
            int c = h.indexOf(':');
            if (c <= 0) continue;   // obsolete folding or junk: ignore
            String k = h.substring(0, c).trim().toLowerCase(Locale.ROOT);
            if (!r.headers.containsKey(k)) r.headers.put(k, h.substring(c + 1).trim());
        }
        int q = r.target.indexOf('?');
        r.path = q < 0 ? r.target : r.target.substring(0, q);
        r.args = query(q < 0 ? "" : r.target.substring(q + 1));
        return r;
    }

    /** One CRLF- (or LF-) terminated ISO-8859-1 line without the terminator; null at end of stream before any byte. */
    static String readLine(InputStream in, long deadline) throws IOException {
        StringBuilder b = new StringBuilder();
        while (true) {
            if (System.currentTimeMillis() > deadline) throw new SocketTimeoutException("request head too slow");
            int c = in.read();
            if (c < 0) {
                if (b.length() == 0) return null;
                throw new EOFException("end of stream in line");
            }
            if (c == '\n') break;
            if (b.length() >= MAX_LINE) throw new BadRequest(431, "line too long");
            b.append((char) c);
        }
        int n = b.length();
        if (n > 0 && b.charAt(n - 1) == '\r') b.setLength(n - 1);
        return b.toString();
    }

    /** application/x-www-form-urlencoded query; malformed escapes are kept literally instead of throwing. */
    static Map<String, String> query(String q) {
        Map<String, String> m = new HashMap<>();
        for (String kv : q.split("&")) {
            if (kv.isEmpty()) continue;
            int e = kv.indexOf('=');
            String k = decode(e < 0 ? kv : kv.substring(0, e));
            if (!m.containsKey(k)) m.put(k, e < 0 ? "" : decode(kv.substring(e + 1)));   // first wins
        }
        return m;
    }

    static String decode(String s) {
        if (s.indexOf('%') < 0 && s.indexOf('+') < 0) return s;
        ByteArrayOutputStream o = new ByteArrayOutputStream(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '+') o.write(' ');
            else if (c == '%' && i + 2 < s.length() && hex(s.charAt(i + 1)) >= 0 && hex(s.charAt(i + 2)) >= 0) {
                o.write(hex(s.charAt(i + 1)) << 4 | hex(s.charAt(i + 2)));
                i += 2;
            } else if (c < 0x100) o.write(c);   // the request line is read as ISO-8859-1: one char per byte
            else { byte[] u = String.valueOf(c).getBytes(StandardCharsets.UTF_8); o.write(u, 0, u.length); }
        }
        return new String(o.toByteArray(), StandardCharsets.UTF_8);
    }

    private static int hex(char c) {
        return c >= '0' && c <= '9' ? c - '0' : c >= 'a' && c <= 'f' ? c - 'a' + 10 : c >= 'A' && c <= 'F' ? c - 'A' + 10 : -1;
    }

    /** JSON string literal with quotes. */
    static String json(String s) {
        if (s == null) return "null";
        StringBuilder b = new StringBuilder(s.length() + 2).append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"' || c == '\\') b.append('\\').append(c);
            else if (c < 0x20 || c == 0x2028 || c == 0x2029) b.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
            else b.append(c);
        }
        return b.append('"').toString();
    }

    // --- origin checks ---------------------------------------------------------------------

    /** Host part of a Host header or authority, lower case, without port or IPv6 brackets. */
    static String hostName(String hostHeader) {
        String h = hostHeader.trim().toLowerCase(Locale.ROOT);
        if (h.startsWith("[")) {
            int e = h.indexOf(']');
            return e < 0 ? h : h.substring(1, e);
        }
        int c = h.lastIndexOf(':');
        return c < 0 ? h : h.substring(0, c);
    }

    /** True when the Origin header (scheme://host[:port]) names the same authority as the Host header. */
    static boolean sameOrigin(String origin, String host) {
        if (origin == null) return true;   // not a browser, or a same-origin GET
        if (host == null) return false;
        int s = origin.indexOf("://");
        if (s < 0) return false;   // includes "null" from sandboxed frames and file: pages
        String auth = origin.substring(s + 3);
        int slash = auth.indexOf('/');
        if (slash >= 0) auth = auth.substring(0, slash);
        return auth.equalsIgnoreCase(host.trim());
    }

    /**
     * Whether a Host header can be this phone on the LAN: an IP literal, a single-label name or a
     * local-only suffix. Anything else (a public DNS name) is what a DNS-rebinding page would send.
     */
    static boolean lanHost(String hostHeader) {
        if (hostHeader == null) return true;   // HTTP/1.0 clients
        String h = hostName(hostHeader);
        if (h.isEmpty()) return false;
        if (h.indexOf(':') >= 0) return true;                 // IPv6 literal
        if (h.matches("[0-9]{1,3}(\\.[0-9]{1,3}){3}")) return true;
        if (h.endsWith(".")) h = h.substring(0, h.length() - 1);
        if (h.indexOf('.') < 0) return true;                  // "localhost", "phone"
        for (String suf : new String[]{".local", ".lan", ".home", ".internal", ".localdomain", ".home.arpa", ".fritz.box", ".router", ".intranet"})
            if (h.endsWith(suf)) return true;
        return false;
    }

    /**
     * Cross-site request forgery and DNS rebinding guard for state-changing paths: another web page
     * the user has open must not be able to drive the camera with a plain GET. The page's own
     * fetch() calls are same-origin; typing a /cmd URL into the address bar is "none". The Host must
     * look like the LAN unless {@code pinVerified}: the request carried the correct, non-empty PIN.
     */
    static boolean trustedControl(Request req, boolean pinVerified) {
        String site = req.header("sec-fetch-site");
        if (site != null && !site.equalsIgnoreCase("same-origin") && !site.equalsIgnoreCase("none")) return false;
        String origin = req.header("origin");
        if (!sameOrigin(origin, req.header("host"))) return false;
        // browsers without Fetch Metadata: a cross-site link or form still carries a Referer (unless suppressed)
        String referer = req.header("referer");
        if (site == null && origin == null && referer != null && !sameOrigin(referer, req.header("host"))) return false;
        // a correct PIN is something a rebinding page cannot know: public names (Tailscale, dyndns) may then control
        return pinVerified || lanHost(req.header("host"));
    }

    /**
     * Peers allowed to connect at all: loopback, IPv4 private and link-local, IPv6 link-local and
     * unique-local (fc00::/7), and 100.64.0.0/10 (carrier-grade NAT, used by Tailscale). Anything
     * else - a global IPv6 address over the mobile network, say - is refused.
     */
    static boolean localPeer(java.net.InetAddress a) {
        if (a == null) return false;
        if (a.isLoopbackAddress() || a.isSiteLocalAddress() || a.isLinkLocalAddress()) return true;
        byte[] b = a.getAddress();
        if (b.length == 4) return (b[0] & 0xff) == 100 && (b[1] & 0xc0) == 64;
        return b.length == 16 && (b[0] & 0xfe) == 0xfc;
    }

    /**
     * Wrong-PIN throttle. Per address: 5 free tries, then 1 s, 2 s, 4 s ... up to 60 s between tries.
     * Globally (many addresses): 20 free failures, then the same backoff for every address that has
     * not given the right PIN recently, so a page already open keeps working during an attack.
     * Counts are forgotten 10 minutes after the last failure. At most 1024 addresses are tracked;
     * past that new ones only count globally (the table is never cleared wholesale).
     */
    static final class PinThrottle {
        static final int FREE_PER_ADDRESS = 5, FREE_GLOBAL = 20, MAX_TRACKED = 1024;
        static final long MAX_WAIT_MS = 60000, FORGET_MS = 600000;
        private final Map<Object, long[]> fails = new HashMap<>();   // {count, last failure ms}
        private final Map<Object, Long> good = new HashMap<>();      // last correct PIN ms
        private final long[] global = new long[2];

        private static boolean blocked(long[] f, int free, long now) {
            if (f == null || f[0] < free || now - f[1] >= FORGET_MS) return false;
            return now - f[1] < Math.min(MAX_WAIT_MS, 1000L << Math.min(16, f[0] - free));
        }

        private static void fail(long[] f, long now) {
            if (now - f[1] >= FORGET_MS) f[0] = 0;
            f[0]++;
            f[1] = now;
        }

        synchronized boolean locked(Object addr, long now) {
            if (blocked(fails.get(addr), FREE_PER_ADDRESS, now)) return true;
            Long g = good.get(addr);
            boolean trusted = g != null && now - g < FORGET_MS;
            return !trusted && blocked(global, FREE_GLOBAL, now);
        }

        synchronized void result(Object addr, boolean ok, long now) {
            if (ok) {
                fails.remove(addr);
                if (good.size() >= MAX_TRACKED && !good.containsKey(addr)) prune(now);
                if (good.size() < MAX_TRACKED || good.containsKey(addr)) good.put(addr, now);
                return;
            }
            good.remove(addr);
            fail(global, now);
            long[] f = fails.get(addr);
            if (f == null) {
                if (fails.size() >= MAX_TRACKED) prune(now);
                if (fails.size() >= MAX_TRACKED) return;   // only the global count for this one
                fails.put(addr, f = new long[2]);
            }
            fail(f, now);
        }

        /** Drops entries whose last failure is older than FORGET_MS. */
        private void prune(long now) {
            java.util.Iterator<long[]> it = fails.values().iterator();
            while (it.hasNext()) if (now - it.next()[1] >= FORGET_MS) it.remove();
            java.util.Iterator<Long> g = good.values().iterator();
            while (g.hasNext()) if (now - g.next() >= FORGET_MS) g.remove();
        }
    }

    // --- WebSocket (RFC 6455) --------------------------------------------------------------

    static final int OP_CONT = 0, OP_TEXT = 1, OP_BINARY = 2, OP_CLOSE = 8, OP_PING = 9, OP_PONG = 10;

    /** Protocol violation by the client; {@code code} is the close status to send. */
    static final class WsError extends IOException {
        final int code;
        WsError(int code, String msg) { super(msg); this.code = code; }
    }

    static final class Frame {
        boolean fin;
        int opcode;
        byte[] payload;
    }

    static String wsAccept(String key) {
        try {
            byte[] sha = java.security.MessageDigest.getInstance("SHA-1")
                    .digest((key.trim() + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").getBytes(StandardCharsets.ISO_8859_1));
            return java.util.Base64.getEncoder().encodeToString(sha);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** RFC 6455 4.1: the key is 16 random bytes, base64. */
    static boolean validWsKey(String key) {
        if (key == null) return false;
        try { return java.util.Base64.getDecoder().decode(key.trim()).length == 16; }
        catch (IllegalArgumentException e) { return false; }
    }

    /** Unmasked server frame header for a final frame of {@code len} bytes. */
    static byte[] frameHeader(int opcode, long len) {
        byte b0 = (byte) (0x80 | opcode);
        if (len < 126) return new byte[]{b0, (byte) len};
        if (len < 65536) return new byte[]{b0, 126, (byte) (len >> 8), (byte) len};
        byte[] h = new byte[10];
        h[0] = b0;
        h[1] = 127;
        for (int i = 0; i < 8; i++) h[2 + i] = (byte) (len >> (56 - 8 * i));
        return h;
    }

    /** Close frame with a status code. */
    static byte[] closeFrame(int code) {
        return new byte[]{(byte) 0x88, 2, (byte) (code >> 8), (byte) code};
    }

    /**
     * Reads one client frame and unmasks it. Client frames must be masked; control frames must be
     * final and at most 125 bytes; data payloads over {@code maxPayload} are refused (1009).
     */
    static Frame readFrame(InputStream in, int maxPayload) throws IOException {
        int b0 = readByte(in), b1 = readByte(in);
        Frame f = new Frame();
        f.fin = (b0 & 0x80) != 0;
        f.opcode = b0 & 0x0f;
        if ((b0 & 0x70) != 0) throw new WsError(1002, "reserved bits set");
        boolean control = (f.opcode & 0x8) != 0;
        if (f.opcode != OP_CONT && f.opcode != OP_TEXT && f.opcode != OP_BINARY
                && f.opcode != OP_CLOSE && f.opcode != OP_PING && f.opcode != OP_PONG) throw new WsError(1002, "bad opcode");
        if ((b1 & 0x80) == 0) throw new WsError(1002, "client frame not masked");
        long len = b1 & 0x7f;
        if (len == 126) len = (long) readByte(in) << 8 | readByte(in);
        else if (len == 127) {
            len = 0;
            for (int i = 0; i < 8; i++) len = len << 8 | readByte(in);
            if (len < 0) throw new WsError(1002, "bad length");
        }
        if (control && (!f.fin || len > 125)) throw new WsError(1002, "bad control frame");
        if (len > maxPayload) throw new WsError(1009, "frame too big");
        byte[] mask = new byte[4];
        readFully(in, mask);
        f.payload = new byte[(int) len];
        readFully(in, f.payload);
        for (int i = 0; i < f.payload.length; i++) f.payload[i] ^= mask[i & 3];
        return f;
    }

    private static int readByte(InputStream in) throws IOException {
        int c = in.read();
        if (c < 0) throw new EOFException();
        return c;
    }

    private static void readFully(InputStream in, byte[] b) throws IOException {
        for (int n = 0; n < b.length; ) {
            int r = in.read(b, n, b.length - n);
            if (r < 0) throw new EOFException();
            n += r;
        }
    }
}
