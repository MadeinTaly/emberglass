package app.emberglass;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/**
 * Tiny HTTP server for the LAN.
 *   /          live page
 *   /stream    MJPEG
 *   /snapshot.jpg
 *   /temps     JSON statistics
 *   /raw       256x192 uint16 LE, celsius = v / 64 - 273.15
 *   /cmd?name=..&v=..
 * No authentication unless a PIN is set: anyone on the same network can watch and send commands.
 */
final class Web {
    interface Commands {
        String run(String name, String value) throws Exception;
        String statusJson();
        /** Bundled file from assets/, or null. */
        byte[] asset(String name);
        /** Required as ?pin= on every request when not empty. */
        String pin();
        /** False: the browser may watch but not send commands. */
        boolean remoteControl();
        /** Monitoring samples newer than `since` seconds, as JSON. */
        String history(double since);
        /** Current monitoring CSV, or null. */
        java.io.File logFile();
    }

    private final Thermal th;
    private final Commands cmds;
    private final byte[] page;
    private volatile ServerSocket server;

    /** Open connections, closed by stop() so streaming threads end with the server. */
    private final java.util.Set<Socket> clients = java.util.Collections.newSetFromMap(new java.util.concurrent.ConcurrentHashMap<Socket, Boolean>());
    /** Streams and sockets each hold a thread; beyond this new connections get 503. */
    static final int MAX_CLIENTS = 32;
    private final java.util.concurrent.Semaphore slots = new java.util.concurrent.Semaphore(MAX_CLIENTS);
    /** Connections from one address (a browser opens about 6; streams and polls share them). */
    static final int MAX_PER_ADDRESS = 8;
    private final Map<java.net.InetAddress, int[]> perAddress = new HashMap<>();
    /** Time for the whole request head, for any single read, and for any single write. */
    private static final int HEAD_MS = 10000, READ_MS = 10000, WRITE_MS = 10000;
    /** Output streams in the middle of a write, checked by the watchdog: a stalled client is dropped. */
    private final java.util.Set<Watched> writers = java.util.Collections.newSetFromMap(new java.util.concurrent.ConcurrentHashMap<Watched, Boolean>());

    /** Socket output that records when a write started, so the watchdog can close a client stuck in write(). */
    private static final class Watched extends java.io.FilterOutputStream {
        final Socket sock;
        volatile long since;   // ms when the current write began, 0 when not writing
        Watched(Socket sock) throws IOException { super(sock.getOutputStream()); this.sock = sock; }
        @Override public void write(int b) throws IOException { write(new byte[]{(byte) b}, 0, 1); }
        @Override public void write(byte[] b, int off, int len) throws IOException {
            since = System.currentTimeMillis();
            try { out.write(b, off, len); } finally { since = 0; }
        }
        @Override public void flush() throws IOException {
            since = System.currentTimeMillis();
            try { out.flush(); } finally { since = 0; }
        }
    }

    private boolean addressSlot(java.net.InetAddress a, boolean take) {
        synchronized (perAddress) {
            int[] n = perAddress.get(a);
            if (take) {
                if (n == null) perAddress.put(a, n = new int[1]);
                if (n[0] >= MAX_PER_ADDRESS) return false;
                n[0]++;
            } else if (n != null && --n[0] <= 0) perAddress.remove(a);
            return true;
        }
    }

    Web(Thermal th, Commands cmds, byte[] page) { this.th = th; this.cmds = cmds; this.page = page; }

    void start(int port) throws IOException {
        final ServerSocket ss = new ServerSocket(port);
        server = ss;
        Thread t = new Thread(() -> {
            while (!ss.isClosed()) {
                Socket s;
                try {
                    s = ss.accept();
                } catch (IOException e) {
                    if (ss.isClosed()) break;
                    try { Thread.sleep(200); } catch (InterruptedException ie) { break; }   // e.g. out of file descriptors: do not spin
                    continue;
                }
                final java.net.InetAddress from = s.getInetAddress();
                if (!Http.localPeer(from)) {   // only the local network (and Tailscale) may connect
                    try { s.close(); } catch (IOException ignored) { }
                    continue;
                }
                if (!addressSlot(from, true)) { busy(s); continue; }
                if (!slots.tryAcquire()) { addressSlot(from, false); busy(s); continue; }
                clients.add(s);
                if (ss.isClosed()) {   // stop() ran while this one was being accepted: it missed it in clients
                    clients.remove(s);
                    slots.release();
                    addressSlot(from, false);
                    try { s.close(); } catch (IOException ignored) { }
                    break;
                }
                try {
                    Thread h = new Thread(() -> {
                        try { handle(s); }
                        finally { clients.remove(s); slots.release(); addressSlot(from, false); }
                    }, "http");
                    h.setDaemon(true);
                    h.start();
                } catch (Throwable e) {   // OutOfMemoryError: unable to create native thread
                    clients.remove(s);
                    slots.release();
                    addressSlot(from, false);
                    try { s.close(); } catch (IOException ignored) { }
                }
            }
        }, "http-accept");
        t.setDaemon(true);
        t.start();
        Thread w = new Thread(() -> {   // write watchdog: SO_TIMEOUT covers reads only
            while (!ss.isClosed()) {
                try { Thread.sleep(2000); } catch (InterruptedException e) { return; }
                long now = System.currentTimeMillis();
                for (Watched o : writers) {
                    long since = o.since;
                    if (since != 0 && now - since > WRITE_MS) try { o.sock.close(); } catch (IOException ignored) { }
                }
            }
        }, "http-watchdog");
        w.setDaemon(true);
        w.start();
    }

    /** 503 for a connection over the limits; small enough to never block the accept thread. */
    private static void busy(Socket s) {
        try (Socket busy = s) {
            busy.setSoTimeout(1000);
            send(busy.getOutputStream(), 503, "text/plain", "too many connections".getBytes(StandardCharsets.UTF_8));
        } catch (IOException ignored) { }
    }

    void stop() {
        ServerSocket ss = server;
        try { if (ss != null) ss.close(); } catch (IOException ignored) { }
        for (Socket s : clients) try { s.close(); } catch (IOException ignored) { }
        synchronized (wsLock) {   // native zlib memory; a late client would just make a new one
            if (wsDeflater != null) { wsDeflater.end(); wsDeflater = null; }
        }
    }

    private final Http.PinThrottle pinThrottle = new Http.PinThrottle();

    private void handle(Socket sock) {
        try {
            sock.setTcpNoDelay(true);
            sock.setSoTimeout(READ_MS);
            InputStream in = new java.io.BufferedInputStream(sock.getInputStream());
            Watched out = new Watched(sock);
            writers.add(out);
            Http.Request req;
            try {
                req = Http.read(in, System.currentTimeMillis() + HEAD_MS);
            } catch (Http.BadRequest e) {
                send(out, e.code, "text/plain", e.getMessage().getBytes(StandardCharsets.UTF_8));
                return;
            }
            if (req == null) return;
            route(sock, in, out, req);
        } catch (IOException ignored) {
            // client went away, timed out or sent garbage
        } catch (RuntimeException e) {
            // never let one request kill the app: an uncaught exception on any thread ends the process
            Debug.log("web: " + e);
        } finally {
            writers.removeIf(w -> w.sock == sock);
            try { sock.close(); } catch (IOException ignored) { }
        }
    }

    private void route(Socket sock, InputStream in, OutputStream out, Http.Request req) throws IOException {
        String path = req.path;
        Map<String, String> args = req.args;
        if (!"GET".equals(req.method)) {
            send(out, 405, "text/plain", "GET only".getBytes(StandardCharsets.UTF_8));
            return;
        }
        String pin = cmds.pin();
        boolean fonts = path.startsWith("/fonts/");   // static, public, and requested without the PIN
        boolean pinOk = false;
        if (!pin.isEmpty() && !fonts) {
            java.net.InetAddress from = sock.getInetAddress();
            if (pinThrottle.locked(from, System.currentTimeMillis())) {
                send(out, 429, "text/plain", "too many wrong PINs, wait a minute".getBytes(StandardCharsets.UTF_8));
                return;
            }
            String given = args.get("pin");
            pinOk = java.security.MessageDigest.isEqual(pin.getBytes(StandardCharsets.UTF_8),
                    String.valueOf(given).getBytes(StandardCharsets.UTF_8));
            if (given != null) pinThrottle.result(from, pinOk, System.currentTimeMillis());   // the bare first visit is not a guess
            if (!pinOk) {
                send(out, 401, "text/html; charset=utf-8", PIN_PAGE);
                return;
            }
        }
        // DNS rebinding: a public name pointing at this phone is only served with the correct PIN
        if (!fonts && !pinOk && !Http.lanHost(req.header("host"))) {
            send(out, 403, "text/plain; charset=utf-8",
                    "Open this page by the phone's IP address, or set a PIN on the phone to use a host name.".getBytes(StandardCharsets.UTF_8));
            return;
        }
        boolean control = path.equals("/cmd") || path.startsWith("/debug/");
        if (control && !Http.trustedControl(req, pinOk)) {
            send(out, 403, "application/json",
                    "{\"ok\":false,\"error\":\"Commands are only accepted from the Emberglass page itself.\"}".getBytes(StandardCharsets.UTF_8));
            return;
        }
        String setting = String.valueOf(args.get("v"));
        if (path.equals("/cmd") && "set".equals(args.get("name"))
                && (setting.startsWith("webPin:") || setting.startsWith("remoteControl:"))) {
            send(out, 403, "application/json", "{\"ok\":false,\"error\":\"PIN and remote control can only be changed on the phone.\"}".getBytes(StandardCharsets.UTF_8));
            return;
        }
        if (path.equals("/cmd") && !cmds.remoteControl()) {
            send(out, 403, "application/json", "{\"ok\":false,\"error\":\"Control from the browser is off on the phone.\"}".getBytes(StandardCharsets.UTF_8));
            return;
        }
        switch (path) {
            case "/": sendPage(out); break;
            case "/stream": stream(sock, in, out); break;
            case "/ws": {
                String key = req.header("sec-websocket-key");
                String upgrade = req.header("upgrade");
                if (key == null || upgrade == null || !upgrade.equalsIgnoreCase("websocket") || !Http.validWsKey(key)) {
                    send(out, 400, "text/plain", "websocket only".getBytes(StandardCharsets.UTF_8));
                } else if (!"13".equals(req.header("sec-websocket-version"))) {
                    out.write(("HTTP/1.1 426 Upgrade Required\r\nSec-WebSocket-Version: 13\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
                            .getBytes(StandardCharsets.ISO_8859_1));
                    out.flush();
                } else if (!Http.sameOrigin(req.header("origin"), req.header("host"))) {
                    // cross-site WebSocket hijacking: browsers always send Origin on WebSockets
                    send(out, 403, "text/plain", "cross-origin websocket".getBytes(StandardCharsets.UTF_8));
                } else {
                    radiometric(sock, in, out, key);
                }
                break;
            }
            case "/history": {
                double since = 0;
                try { since = Double.parseDouble(String.valueOf(args.get("since"))); } catch (NumberFormatException ignored) { }
                if (Double.isNaN(since) || Double.isInfinite(since)) since = 0;
                send(out, 200, "application/json", cmds.history(since).getBytes(StandardCharsets.UTF_8));
                break;
            }
            case "/log.csv": {
                java.io.File f = cmds.logFile();
                if (f == null || !f.isFile()) { send(out, 404, "text/plain", "no monitoring log yet".getBytes(StandardCharsets.UTF_8)); break; }
                sendFile(out, "text/csv; charset=utf-8", f);
                break;
            }
            case "/snapshot.jpg": {
                th.wantJpeg();
                // the first fresh frame may predate the JPEG request; no second one = stalled: 503, not an old picture
                byte[] j = th.freshBitmap(1500) != null && th.freshBitmap(1500) != null ? th.jpeg : null;
                if (j == null) send(out, 503, "text/plain", "no frame yet".getBytes(StandardCharsets.UTF_8));
                else send(out, 200, "image/jpeg", j);
                break;
            }
            case "/temps": send(out, 200, "application/json", cmds.statusJson().getBytes(StandardCharsets.UTF_8)); break;
            case "/raw": {
                ByteBuffer b;
                synchronized (th.frameLock) {
                    b = ByteBuffer.allocate(th.raw.length * 2).order(ByteOrder.LITTLE_ENDIAN);
                    b.asShortBuffer().put(th.raw);
                }
                send(out, 200, "application/octet-stream", b.array());
                break;
            }
            case "/cmd": {
                String name = args.get("name"), v = args.get("v");
                if (name == null || !name.matches("[A-Za-z][A-Za-z0-9]{0,31}") || (v != null && v.length() > 256)) {
                    send(out, 400, "application/json", "{\"ok\":false,\"error\":\"bad command\"}".getBytes(StandardCharsets.UTF_8));
                    break;
                }
                String res;
                int code = 200;
                try {
                    res = cmds.run(name, v);
                    if (res == null) res = "{\"ok\":true}";
                } catch (Exception e) {
                    code = 500;
                    res = "{\"ok\":false,\"error\":" + Http.json(String.valueOf(e.getMessage())) + "}";
                }
                send(out, code, "application/json", res.getBytes(StandardCharsets.UTF_8));
                break;
            }
            case "/debug/state": case "/debug/log": case "/debug/screen": case "/debug/ui":
                debug(out, path, args);
                break;
            default: {
                byte[] a = path.startsWith("/fonts/") && path.endsWith(".woff2") && path.matches("/fonts/[A-Za-z0-9._-]+")
                        && !path.contains("..") ? cmds.asset(path.substring(1)) : null;
                if (a != null) sendCached(out, "font/woff2", a);
                else send(out, 404, "text/plain", "not found".getBytes(StandardCharsets.UTF_8));
            }
        }
    }

    /** Development channel (DEV=1 builds only): state, log, real screenshots, UI actions. */
    private void debug(OutputStream out, String path, Map<String, String> args) throws IOException {
        if (!Debug.on) { send(out, 404, "text/plain", "not found".getBytes()); return; }
        try {
            switch (path) {
                case "/debug/state": send(out, 200, "application/json", Debug.state((Engine) cmds).getBytes(StandardCharsets.UTF_8)); break;
                case "/debug/log": send(out, 200, "text/plain; charset=utf-8", Debug.log().getBytes(StandardCharsets.UTF_8)); break;
                case "/debug/screen": send(out, 200, "image/png", Debug.screen()); break;
                default: {
                    Debug.Ui ui = Debug.ui;
                    if (ui == null) throw new IllegalStateException("no visible activity");
                    send(out, 200, "text/plain", ui.run(String.valueOf(args.get("do"))).getBytes(StandardCharsets.UTF_8));
                }
            }
        } catch (Exception e) {
            send(out, 500, "text/plain", String.valueOf(e).getBytes(StandardCharsets.UTF_8));
        }
    }

    // --- radiometric WebSocket ----------------------------------------------------------
    // One binary message per published frame:
    //   u32 LE json length | status JSON | 768 B palette (RGB) | 512 B contrast curve (palette index per bin)
    //   | zlib-deflated u16 LE temperatures, (celsius + 100) * 100, 256x192 in sensor orientation.
    // The browser draws it with WebGL and reads the temperature under the cursor from it.

    private final Object wsLock = new Object();
    private long wsId = -1;
    private byte[] wsMsg;
    // scratch for building messages, only touched under wsLock (by whichever client thread builds the frame)
    private final byte[] wsU16 = new byte[Thermal.W * Thermal.H * 2];
    private final byte[] wsCurve = new byte[Thermal.CURVE_BINS];
    private byte[] wsZ = new byte[Thermal.W * Thermal.H];   // deflate output, grows if a frame compresses badly
    private java.util.zip.Deflater wsDeflater;

    /**
     * The message for the newest frame, built once and shared by all clients. The returned array is
     * new for every frame and never written after it is returned: clients send it without the lock.
     */
    private byte[] wsMessage() {
        synchronized (wsLock) {
            long id = th.published;
            if (id == wsId && wsMsg != null) return wsMsg;
            byte[] json = cmds.statusJson().getBytes(StandardCharsets.UTF_8);
            byte[] u16 = wsU16, curve = wsCurve;
            synchronized (th.frameLock) {
                for (int i = 0; i < th.view.length; i++) {
                    int q = Math.round((th.view[i] + 100f) * 100f);
                    q = q < 0 ? 0 : q > 65535 ? 65535 : q;
                    u16[2 * i] = (byte) q;
                    u16[2 * i + 1] = (byte) (q >> 8);
                }
                for (int i = 0; i < curve.length; i++) curve[i] = (byte) Math.max(0, Math.min(255, Math.round(th.viewCurve[i])));
            }
            java.util.zip.Deflater d = wsDeflater;
            if (d == null) wsDeflater = d = new java.util.zip.Deflater(1);   // fastest level: the phone's CPU matters more
            else d.reset();
            d.setInput(u16);
            d.finish();
            int zn = 0;
            while (!d.finished()) {
                if (zn == wsZ.length) wsZ = java.util.Arrays.copyOf(wsZ, wsZ.length * 2);
                zn += d.deflate(wsZ, zn, wsZ.length - zn);
            }
            int[] lut = th.lut();
            byte[] m = new byte[4 + json.length + 768 + curve.length + zn];
            ByteBuffer.wrap(m).order(ByteOrder.LITTLE_ENDIAN).putInt(json.length).put(json);
            int o = 4 + json.length;
            for (int c : lut) { m[o++] = (byte) (c >> 16); m[o++] = (byte) (c >> 8); m[o++] = (byte) c; }
            System.arraycopy(curve, 0, m, o, curve.length);
            System.arraycopy(wsZ, 0, m, o + curve.length, zn);
            wsMsg = m;
            wsId = id;
            return m;
        }
    }

    private void radiometric(Socket sock, InputStream in, OutputStream out, String key) throws IOException {
        out.write(("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
                + "Sec-WebSocket-Accept: " + Http.wsAccept(key) + "\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1));
        out.flush();
        long last = -1;
        try {
            while (true) {
                // the browser sends pongs and, when leaving, a close frame: answer and drain them
                while (in.available() > 0) {
                    Http.Frame f = Http.readFrame(in, 65536);
                    if (f.opcode == Http.OP_CLOSE) {
                        int code = f.payload.length >= 2 ? (f.payload[0] & 0xff) << 8 | (f.payload[1] & 0xff) : 1000;
                        out.write(Http.closeFrame(f.payload.length >= 2 ? code : 1000));
                        out.flush();
                        return;
                    }
                    if (f.opcode == Http.OP_PING) {
                        out.write(Http.frameHeader(Http.OP_PONG, f.payload.length));
                        out.write(f.payload);
                        out.flush();
                    }
                    // pong, text, binary, continuation: nothing to do with them
                }
                boolean idle;
                synchronized (th.frameLock) {   // never write to the socket while holding the frame lock
                    if (th.published == last) {
                        try { th.frameLock.wait(1000); } catch (InterruptedException e) { return; }
                    }
                    idle = th.published == last;
                }
                if (idle) { out.write(Http.frameHeader(Http.OP_PING, 0)); out.flush(); continue; }   // ping keeps the socket alive
                last = th.published;
                byte[] msg = wsMessage();
                out.write(Http.frameHeader(Http.OP_BINARY, msg.length));   // server frames are not masked
                out.write(msg);
                out.flush();
            }
        } catch (Http.WsError e) {
            try { out.write(Http.closeFrame(e.code)); out.flush(); } catch (IOException ignored) { }
        }
    }

    /** True when the client closed its side. It has nothing more to say after the request, so a timeout means it is there. */
    private static boolean gone(Socket sock, InputStream in) {
        try {
            sock.setSoTimeout(1);
            return in.read() < 0;
        } catch (java.net.SocketTimeoutException e) {
            return false;
        } catch (IOException e) {
            return true;
        }
    }

    private void stream(Socket sock, InputStream in, OutputStream out) throws IOException {
        out.write(("HTTP/1.1 200 OK\r\nCache-Control: no-cache\r\nConnection: close\r\n"
                + "Content-Type: multipart/x-mixed-replace; boundary=frame\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1));
        byte[] last = null;
        while (true) {
            byte[] j;
            th.wantJpeg();
            synchronized (th.frameLock) {
                if (th.jpeg == last || th.jpeg == null) try { th.frameLock.wait(2000); } catch (InterruptedException e) { return; }
                j = th.jpeg;
            }
            if (j == null || j == last) {
                // camera away: nothing is written, so only a read can tell that the client left;
                // otherwise its thread and connection slot would stay taken
                if (gone(sock, in)) return;
                continue;
            }
            last = j;
            // the part's closing CRLF goes with the next boundary: two writes (two packets with NODELAY) per frame
            out.write(("\r\n--frame\r\nContent-Type: image/jpeg\r\nContent-Length: " + j.length + "\r\n\r\n")
                    .getBytes(StandardCharsets.ISO_8859_1));
            out.write(j);
            out.flush();
        }
    }

    private static final byte[] PIN_PAGE = ("<!doctype html><meta name=viewport content='width=device-width'><title>Emberglass</title>"
            + "<body style='background:#0f0415;color:#f2ecf5;font:16px system-ui;display:grid;place-content:center;min-height:90vh'>"
            + "<form><label>PIN <input name=pin inputmode=numeric autofocus style='font:inherit;padding:8px'></label> "
            + "<button style='font:inherit;padding:8px 16px'>Open</button></form>").getBytes(StandardCharsets.UTF_8);

    private static String reason(int code) {
        switch (code) {
            case 200: return "OK";
            case 400: return "Bad Request";
            case 401: return "Unauthorized";
            case 403: return "Forbidden";
            case 404: return "Not Found";
            case 405: return "Method Not Allowed";
            case 429: return "Too Many Requests";
            case 431: return "Request Header Fields Too Large";
            case 503: return "Service Unavailable";
            default: return "Error";
        }
    }

    private static void head(OutputStream out, int code, String type, long length, String extra) throws IOException {
        out.write(("HTTP/1.1 " + code + " " + reason(code) + "\r\nContent-Type: " + type + "\r\nContent-Length: " + length
                + "\r\nX-Content-Type-Options: nosniff\r\n" + extra + "Connection: close\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1));
    }

    private static void send(OutputStream out, int code, String type, byte[] body) throws IOException {
        head(out, code, type, body.length, "Cache-Control: no-cache\r\n");
        out.write(body);
        out.flush();
    }

    /** The live page: the PIN travels in its URL, so keep it out of Referer headers to other sites. */
    private void sendPage(OutputStream out) throws IOException {
        head(out, 200, "text/html; charset=utf-8", page.length, "Cache-Control: no-cache\r\nReferrer-Policy: same-origin\r\n");
        out.write(page);
        out.flush();
    }

    private static void sendCached(OutputStream out, String type, byte[] body) throws IOException {
        head(out, 200, type, body.length, "Cache-Control: max-age=86400\r\n");
        out.write(body);
        out.flush();
    }

    /** Streams a file that may still be growing: exactly the length it had when opened. */
    private static void sendFile(OutputStream out, String type, java.io.File f) throws IOException {
        try (java.io.FileInputStream fin = new java.io.FileInputStream(f)) {
            long len = fin.getChannel().size();
            head(out, 200, type, len, "Cache-Control: no-cache\r\n");
            byte[] buf = new byte[16384];
            long left = len;
            while (left > 0) {
                int n = fin.read(buf, 0, (int) Math.min(buf.length, left));
                if (n < 0) break;   // shrank meanwhile: the client sees a short body and the close
                out.write(buf, 0, n);
                left -= n;
            }
            out.flush();
        }
    }
}
