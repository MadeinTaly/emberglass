package app.emberglass;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/** Runnable check of the web server's protocol helpers (Http.java): ./test/run.sh (plain JDK). */
public class HttpCheck {
    static void eq(String what, Object got, Object want) {
        if (!String.valueOf(got).equals(String.valueOf(want))) throw new AssertionError(what + ": got " + got + ", want " + want);
    }

    static void yes(String what, boolean b) { if (!b) throw new AssertionError(what); }

    static InputStream in(String s) { return new ByteArrayInputStream(s.getBytes(StandardCharsets.ISO_8859_1)); }

    static long later() { return System.currentTimeMillis() + 5000; }

    interface Body { void run() throws IOException; }

    static <T extends IOException> T fails(String what, Class<T> type, Body b) {
        try { b.run(); } catch (IOException e) {
            if (type.isInstance(e)) return type.cast(e);
            throw new AssertionError(what + ": wrong exception " + e);
        }
        throw new AssertionError(what + ": no exception");
    }

    /** A masked client frame, as a browser sends it. */
    static byte[] clientFrame(int b0, byte[] payload) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        o.write(b0);
        int n = payload.length;
        if (n < 126) o.write(0x80 | n);
        else if (n < 65536) { o.write(0x80 | 126); o.write(n >> 8); o.write(n); }
        else { o.write(0x80 | 127); for (int i = 0; i < 8; i++) o.write((int) ((long) n >> (56 - 8 * i))); }
        byte[] mask = {0x12, 0x34, 0x56, 0x78};
        o.write(mask, 0, 4);
        for (int i = 0; i < n; i++) o.write(payload[i] ^ mask[i & 3]);
        return o.toByteArray();
    }

    public static void main(String[] a) throws Exception {
        // --- query decoding: malformed escapes must not throw (URLDecoder did, and killed the thread)
        Map<String, String> q = Http.query("name=set&v=alarmC%3A50.5&x=%zz&y=100%&z=%4&w=a+b&&flag&u=%C3%A4");
        eq("decoded", q.get("v"), "alarmC:50.5");
        eq("bad escape", q.get("x"), "%zz");
        eq("trailing %", q.get("y"), "100%");
        eq("short escape", q.get("z"), "%4");
        eq("plus", q.get("w"), "a b");
        eq("flag", q.get("flag"), "");
        eq("utf-8", q.get("u"), "ä");
        eq("first wins", Http.query("pin=1&pin=2").get("pin"), "1");
        // raw (unescaped) UTF-8 bytes arrive as ISO-8859-1 chars and decode back
        eq("raw utf-8", Http.decode("Ã¤%20"), "ä ");

        // --- request head
        Http.Request r = Http.read(in("\r\nGET /cmd?name=ffc HTTP/1.1\r\nHost: 192.168.1.5:8080\r\nX-A: 1\r\nx-a: 2\r\nSec-Fetch-Site: same-origin\r\n\r\n"), later());
        eq("method", r.method, "GET");
        eq("path", r.path, "/cmd");
        eq("arg", r.args.get("name"), "ffc");
        eq("host", r.header("host"), "192.168.1.5:8080");
        eq("first header wins", r.header("x-a"), "1");
        yes("same-origin fetch may control", Http.trustedControl(r, false));
        eq("empty connection", Http.read(in(""), later()), null);
        eq("bad request line", fails("line", Http.BadRequest.class, () -> Http.read(in("GET\r\n\r\n"), later())).code, 400);
        eq("absolute target", fails("target", Http.BadRequest.class, () -> Http.read(in("GET http://x/ HTTP/1.1\r\n\r\n"), later())).code, 400);
        StringBuilder big = new StringBuilder("GET / HTTP/1.1\r\nX: ");
        for (int i = 0; i < Http.MAX_LINE + 10; i++) big.append('a');
        eq("long header", fails("long", Http.BadRequest.class, () -> Http.read(in(big + "\r\n\r\n"), later())).code, 431);
        StringBuilder many = new StringBuilder("GET / HTTP/1.1\r\n");
        for (int i = 0; i <= Http.MAX_HEADERS; i++) many.append("H").append(i).append(": v\r\n");
        eq("many headers", fails("many", Http.BadRequest.class, () -> Http.read(in(many + "\r\n"), later())).code, 431);
        fails("cut off head", java.io.EOFException.class, () -> Http.read(in("GET / HTTP/1.1\r\nHost: x\r\n"), later()));
        fails("slow head", java.net.SocketTimeoutException.class, () -> Http.read(in("GET / HTTP/1.1\r\n\r\n"), System.currentTimeMillis() - 1));

        // --- CSRF / rebinding guard
        Http.Request x = Http.read(in("GET /cmd?name=ffc HTTP/1.1\r\nHost: 10.0.0.2:8080\r\nSec-Fetch-Site: cross-site\r\n\r\n"), later());
        yes("cross-site fetch refused", !Http.trustedControl(x, false));
        x = Http.read(in("GET /cmd HTTP/1.1\r\nHost: 10.0.0.2:8080\r\nOrigin: http://evil.example\r\n\r\n"), later());
        yes("foreign origin refused", !Http.trustedControl(x, false));
        x = Http.read(in("GET /cmd HTTP/1.1\r\nHost: rebind.evil.example:8080\r\nSec-Fetch-Site: same-origin\r\n\r\n"), later());
        yes("rebinding host refused", !Http.trustedControl(x, false));
        yes("public name allowed with a correct PIN", Http.trustedControl(x, true));
        x = Http.read(in("GET /cmd HTTP/1.1\r\nHost: cam.tail1234.ts.net:8080\r\nOrigin: http://evil.example\r\n\r\n"), later());
        yes("PIN does not lift the origin check", !Http.trustedControl(x, true));
        x = Http.read(in("GET /cmd HTTP/1.1\r\nHost: 10.0.0.2:8080\r\nSec-Fetch-Site: none\r\n\r\n"), later());
        yes("address bar allowed", Http.trustedControl(x, false));
        x = Http.read(in("GET /cmd HTTP/1.1\r\nHost: localhost:8080\r\n\r\n"), later());
        yes("curl allowed", Http.trustedControl(x, false));
        yes("same origin", Http.sameOrigin("http://10.0.0.2:8080", "10.0.0.2:8080"));
        yes("other port", !Http.sameOrigin("http://10.0.0.2:8081", "10.0.0.2:8080"));
        yes("null origin", !Http.sameOrigin("null", "10.0.0.2:8080"));
        yes("ipv6", Http.lanHost("[fe80::1]:8080"));
        yes("mdns", Http.lanHost("pixel.local"));
        yes("public name", !Http.lanHost("example.com"));

        // Referer for browsers without Fetch Metadata (no Sec-Fetch-Site, no Origin on GET)
        x = Http.read(in("GET /cmd HTTP/1.1\r\nHost: 10.0.0.2:8080\r\nReferer: http://evil.example/page\r\n\r\n"), later());
        yes("foreign referer refused", !Http.trustedControl(x, true));
        x = Http.read(in("GET /cmd HTTP/1.1\r\nHost: 10.0.0.2:8080\r\nReferer: http://10.0.0.2:8080/?pin=1\r\n\r\n"), later());
        yes("own referer allowed", Http.trustedControl(x, false));
        x = Http.read(in("GET /cmd HTTP/1.1\r\nHost: 10.0.0.2:8080\r\nSec-Fetch-Site: same-origin\r\nReferer: http://other/\r\n\r\n"), later());
        yes("fetch metadata wins over referer", Http.trustedControl(x, false));

        // --- peers
        String[] local = {"127.0.0.1", "::1", "10.1.2.3", "172.16.0.1", "172.31.255.1", "192.168.43.7", "169.254.1.1",
                "fe80::1", "fd12:3456::1", "fc00::1", "100.64.0.1", "100.127.255.254", "::ffff:192.168.1.2"};
        for (String h : local) yes("local peer " + h, Http.localPeer(java.net.InetAddress.getByName(h)));
        String[] remote = {"8.8.8.8", "172.32.0.1", "100.63.255.255", "100.128.0.1", "2a00:1450::1", "::ffff:8.8.8.8", "192.169.0.1"};
        for (String h : remote) yes("remote peer " + h, !Http.localPeer(java.net.InetAddress.getByName(h)));

        // --- PIN throttle (time passed in)
        Http.PinThrottle t = new Http.PinThrottle();
        long now = 1_000_000;
        for (int i = 0; i < Http.PinThrottle.FREE_PER_ADDRESS; i++) {
            yes("free try " + i, !t.locked("a", now));
            t.result("a", false, now);
        }
        yes("locked after free tries", t.locked("a", now + 500));
        yes("open again after 1 s", !t.locked("a", now + 1000));
        t.result("a", false, now + 1000);
        yes("2 s after the next one", t.locked("a", now + 2500) && !t.locked("a", now + 3000));
        yes("other address unaffected", !t.locked("b", now + 1000));
        t.result("a", true, now + 3000);
        yes("right PIN clears the address", !t.locked("a", now + 3000));
        // global: many addresses, one guess each
        Http.PinThrottle g = new Http.PinThrottle();
        g.result("good", true, now);
        for (int i = 0; i < Http.PinThrottle.FREE_GLOBAL; i++) g.result("x" + i, false, now);
        yes("fresh address locked globally", g.locked("fresh", now + 10));
        yes("known-good address still served", !g.locked("good", now + 10));
        yes("global backoff ends", !g.locked("fresh", now + 1000));
        yes("forgotten after 10 min", !g.locked("x0", now + Http.PinThrottle.FORGET_MS));
        // table full: a flood of new addresses does not wipe an attacker's own count
        Http.PinThrottle full = new Http.PinThrottle();
        full.result("good", true, now);
        for (int i = 0; i < Http.PinThrottle.FREE_PER_ADDRESS; i++) full.result("k0", false, now);
        for (int i = 1; i < Http.PinThrottle.MAX_TRACKED + 50; i++) full.result("k" + i, false, now + 1);
        yes("old entry kept when full", full.locked("k0", now + 500));
        yes("good address survives the flood", !full.locked("good", now + 500));

        // --- JSON escaping
        eq("json", Http.json("a\"b\\c\nd"), "\"a\\\"b\\\\c\\u000ad\"");

        // --- WebSocket: RFC 6455 section 1.3 example key
        eq("accept", Http.wsAccept("dGhlIHNhbXBsZSBub25jZQ=="), "s3pPLMBiTxaQ9kYGzzhZRbK+xOo=");
        yes("valid key", Http.validWsKey("dGhlIHNhbXBsZSBub25jZQ=="));
        yes("short key", !Http.validWsKey("abcd"));
        yes("junk key", !Http.validWsKey("not base64 !!"));
        eq("small header", java.util.Arrays.toString(Http.frameHeader(Http.OP_BINARY, 5)), "[-126, 5]");
        eq("16-bit header", java.util.Arrays.toString(Http.frameHeader(Http.OP_BINARY, 300)), "[-126, 126, 1, 44]");
        eq("64-bit header", java.util.Arrays.toString(Http.frameHeader(Http.OP_BINARY, 70000)), "[-126, 127, 0, 0, 0, 0, 0, 1, 17, 112]");
        eq("125 stays short", Http.frameHeader(Http.OP_PING, 125).length, 2);
        eq("65535 is 16-bit", Http.frameHeader(Http.OP_BINARY, 65535).length, 4);
        eq("65536 is 64-bit", Http.frameHeader(Http.OP_BINARY, 65536).length, 10);

        Http.Frame f = Http.readFrame(new ByteArrayInputStream(clientFrame(0x88, new byte[]{0x03, (byte) 0xe8, 'b', 'y', 'e'})), 1000);
        eq("close opcode", f.opcode, Http.OP_CLOSE);
        eq("close unmasked", new String(f.payload, 2, 3, StandardCharsets.UTF_8), "bye");
        byte[] mid = new byte[300];
        for (int i = 0; i < mid.length; i++) mid[i] = (byte) i;
        f = Http.readFrame(new ByteArrayInputStream(clientFrame(0x82, mid)), 1000);
        yes("16-bit payload", java.util.Arrays.equals(f.payload, mid));
        byte[] large = new byte[70000];
        large[69999] = 7;
        f = Http.readFrame(new ByteArrayInputStream(clientFrame(0x02, large)), 100000);
        yes("64-bit payload, not final", !f.fin && f.payload.length == 70000 && f.payload[69999] == 7);
        eq("too big", fails("big", Http.WsError.class, () -> Http.readFrame(new ByteArrayInputStream(clientFrame(0x82, large)), 65536)).code, 1009);
        eq("unmasked", fails("unmasked", Http.WsError.class, () -> Http.readFrame(new ByteArrayInputStream(new byte[]{(byte) 0x89, 0}), 10)).code, 1002);
        eq("long ping", fails("ping", Http.WsError.class, () -> Http.readFrame(new ByteArrayInputStream(clientFrame(0x89, new byte[126])), 1000)).code, 1002);
        eq("fragmented ping", fails("frag", Http.WsError.class, () -> Http.readFrame(new ByteArrayInputStream(clientFrame(0x09, new byte[1])), 1000)).code, 1002);
        eq("reserved bits", fails("rsv", Http.WsError.class, () -> Http.readFrame(new ByteArrayInputStream(clientFrame(0xc2, new byte[1])), 1000)).code, 1002);
        eq("bad opcode", fails("op", Http.WsError.class, () -> Http.readFrame(new ByteArrayInputStream(clientFrame(0x83, new byte[1])), 1000)).code, 1002);
        byte[] cut = clientFrame(0x82, mid);
        fails("truncated frame", java.io.EOFException.class, () -> Http.readFrame(new ByteArrayInputStream(cut, 0, cut.length - 1), 1000));
        System.out.println("http checks ok");
    }
}
