package app.tvfiles;

import android.content.Context;
import android.os.Build;
import android.os.StatFs;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Tiny HTTP/1.1 server for the "Receive from phone" screen.
 * - Listens only on the TV's LAN IPv4 address, and drops connections whose source is not a private/link-local address.
 * - Every request needs a session cookie, obtained with the PIN shown on the TV or the token inside the QR code.
 *   5 wrong PINs lock that phone out; 20 wrong PINs in total rotate the PIN.
 * - Host header must be the TV's address (blocks DNS-rebinding pages); the cookie is SameSite=Strict (blocks CSRF).
 * - Runs only while the screen is open (the activity stops it in onStop) and after 10 idle minutes.
 */
final class WebServer {
    interface Events {
        void onUploadProgress(String name, long done, long total);
        void onUploadDone(String name, File file);
        void onUploadFailed(String name, String why);
        void onPaired(String ip);
        void onSecretsRotated();
    }

    private static final int MAX_PIN_FAILS_PER_IP = 5, MAX_PIN_FAILS_TOTAL = 20;

    private final Context ctx;
    private final InetAddress bind;
    private final Events events;
    volatile File dest;
    volatile String token, pin;
    volatile long lastActivity = System.currentTimeMillis();
    final AtomicInteger activeUploads = new AtomicInteger();

    private final SecureRandom rnd = new SecureRandom();
    private final Set<String> sessions = ConcurrentHashMap.newKeySet();
    private final Map<String, Integer> pinFails = new ConcurrentHashMap<>();
    private final AtomicInteger totalFails = new AtomicInteger();
    private final Set<Socket> open = ConcurrentHashMap.newKeySet();
    private ServerSocket server;
    private ExecutorService pool;
    private int port;
    private volatile boolean running;

    WebServer(Context ctx, InetAddress bind, File dest, Events events) {
        this.ctx = ctx.getApplicationContext();
        this.bind = bind;
        this.dest = dest;
        this.events = events;
    }

    /** New PIN + QR token; signs out every phone. */
    void rotateSecrets() {
        byte[] b = new byte[18];
        rnd.nextBytes(b);
        token = Base64.getUrlEncoder().withoutPadding().encodeToString(b);
        pin = String.format(Locale.ROOT, "%06d", rnd.nextInt(1_000_000));
        sessions.clear();
        pinFails.clear();
        totalFails.set(0);
    }

    void setSecrets(String token, String pin) { this.token = token; this.pin = pin; }

    int start(int preferredPort) throws IOException {
        if (token == null) rotateSecrets();
        IOException last = null;
        int[] ports = {preferredPort, preferredPort + 1, preferredPort + 2, preferredPort + 3, 0};
        for (int p : ports) {
            try {
                ServerSocket ss = new ServerSocket();
                ss.setReuseAddress(true);
                ss.bind(new InetSocketAddress(bind, p), 16);
                server = ss;
                break;
            } catch (IOException e) { last = e; }
        }
        if (server == null) throw last != null ? last : new IOException("bind failed");
        port = server.getLocalPort();
        running = true;
        lastActivity = System.currentTimeMillis();
        pool = Executors.newFixedThreadPool(4);
        Thread t = new Thread(this::acceptLoop, "http-accept");
        t.setDaemon(true);
        t.start();
        return port;
    }

    void stop() {
        running = false;
        try { if (server != null) server.close(); } catch (IOException ignored) { }
        for (Socket s : open) try { s.close(); } catch (IOException ignored) { }
        if (pool != null) pool.shutdownNow();
    }

    boolean isRunning() { return running; }

    private void acceptLoop() {
        while (running) {
            try {
                Socket s = server.accept();
                if (!allowedSource(s.getInetAddress())) { s.close(); continue; }
                open.add(s);
                pool.execute(() -> {
                    // Throwable, not Exception: one bad request must never take the whole app (and the server) down.
                    try { handle(s); } catch (Throwable ignored) {
                    } finally {
                        open.remove(s);
                        try { s.close(); } catch (IOException ignored) { }
                    }
                });
            } catch (IOException e) {
                if (!running) return;
            }
        }
    }

    /** LAN only: 10/8, 172.16/12, 192.168/16, 169.254/16 (and the TV itself). */
    static boolean allowedSource(InetAddress a) {
        return a instanceof Inet4Address && (a.isSiteLocalAddress() || a.isLinkLocalAddress() || a.isLoopbackAddress());
    }

    // ------------------------------------------------------------------ request handling

    private static final class Req {
        String method, path;
        final Map<String, String> query = new HashMap<>();
        final Map<String, String> headers = new HashMap<>();
        String ip;
        Socket sock;
        long contentLength = -1;
    }

    private void handle(Socket s) throws IOException {
        s.setSoTimeout(30_000);
        s.setTcpNoDelay(true);
        InputStream in = new BufferedInputStream(s.getInputStream(), 64 * 1024);
        OutputStream out = new BufferedOutputStream(s.getOutputStream(), 64 * 1024);
        Req r = parse(in);
        if (r == null) { send(out, 400, "text/plain", "Bad request"); return; }
        r.ip = s.getInetAddress().getHostAddress();
        r.sock = s;
        lastActivity = System.currentTimeMillis();

        String host = r.headers.getOrDefault("host", "");
        String me = bind.getHostAddress();
        if (!host.equals(me + ":" + port) && !host.equals(me)) { send(out, 403, "text/plain", "Wrong host"); return; }

        boolean authed = sessions.contains(cookie(r, "tvf"));
        String p = r.path;
        if (p.equals("/") && r.method.equals("GET")) {
            String t = r.query.get("t");
            if (t != null && token != null && constantEq(t, token)) {
                String sid = newSession();
                events.onPaired(r.ip);
                redirect(out, "/", sid);
                return;
            }
            sendAsset(out, authed ? "web/index.html" : "web/login.html");
            return;
        }
        if (p.equals("/login") && r.method.equals("POST")) { login(r, in, out); return; }
        if (p.equals("/favicon.ico")) { send(out, 204, "text/plain", ""); return; }
        if (!authed) { send(out, 401, "application/json", "{\"error\":\"Enter the PIN shown on the TV\"}"); return; }

        switch (p) {
            case "/api/info": info(out); return;
            case "/api/upload":
                if (r.method.equals("PUT") || r.method.equals("POST")) { upload(r, in, out); return; }
                break;
            case "/api/list": list(r, out); return;
            case "/api/dl": download(r, out); return;
        }
        send(out, 404, "text/plain", "Not found");
    }

    private Req parse(InputStream in) throws IOException {
        String line = readLine(in);
        if (line == null) return null;
        String[] parts = line.split(" ");
        if (parts.length < 3) return null;
        Req r = new Req();
        r.method = parts[0];
        String target = parts[1];
        int q = target.indexOf('?');
        r.path = q < 0 ? target : target.substring(0, q);
        if (q >= 0) {
            for (String kv : target.substring(q + 1).split("&")) {
                int eq = kv.indexOf('=');
                if (eq <= 0) continue;
                try { r.query.put(dec(kv.substring(0, eq)), dec(kv.substring(eq + 1))); } catch (IllegalArgumentException ignored) { }
            }
        }
        int count = 0;
        while ((line = readLine(in)) != null && !line.isEmpty()) {
            if (++count > 60) return null;
            int c = line.indexOf(':');
            if (c > 0) r.headers.put(line.substring(0, c).trim().toLowerCase(Locale.ROOT), line.substring(c + 1).trim());
        }
        if (line == null) return null;
        String cl = r.headers.get("content-length");
        if (cl != null) try { r.contentLength = Long.parseLong(cl); } catch (NumberFormatException e) { return null; }
        return r;
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream(128);
        int c;
        while ((c = in.read()) >= 0) {
            if (c == '\n') break;
            if (c != '\r') b.write(c);
            if (b.size() > 8192) throw new IOException("line too long");
        }
        if (c < 0 && b.size() == 0) return null;
        return b.toString("ISO-8859-1");
    }

    // The Charset overloads of URLDecoder/URLEncoder are API 33+; this TV runs Android 12, so use the String ones.
    private static String dec(String s) {
        try { return URLDecoder.decode(s, "UTF-8"); } catch (java.io.UnsupportedEncodingException e) { throw new IllegalArgumentException(e); }
    }

    private static String enc(String s) {
        try { return URLEncoder.encode(s, "UTF-8"); } catch (java.io.UnsupportedEncodingException e) { throw new IllegalArgumentException(e); }
    }

    private static String cookie(Req r, String name) {
        String all = r.headers.get("cookie");
        if (all == null) return "";
        for (String c : all.split(";")) {
            c = c.trim();
            if (c.startsWith(name + "=")) return c.substring(name.length() + 1);
        }
        return "";
    }

    private static boolean constantEq(String a, String b) {
        return java.security.MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
    }

    private String newSession() {
        byte[] b = new byte[18];
        rnd.nextBytes(b);
        String sid = Base64.getUrlEncoder().withoutPadding().encodeToString(b);
        sessions.add(sid);
        return sid;
    }

    // ------------------------------------------------------------------ routes

    private void login(Req r, InputStream in, OutputStream out) throws IOException {
        if (r.contentLength < 0 || r.contentLength > 1024) { send(out, 400, "text/plain", "Bad request"); return; }
        byte[] body = readN(in, (int) r.contentLength);
        String given = "";
        for (String kv : new String(body, StandardCharsets.ISO_8859_1).split("&")) {
            if (kv.startsWith("pin=")) given = dec(kv.substring(4)).replaceAll("\\D", "");
        }
        int fails = pinFails.getOrDefault(r.ip, 0);
        if (fails >= MAX_PIN_FAILS_PER_IP) { redirect(out, "/?locked=1", null); return; }
        if (pin != null && constantEq(given, pin)) {
            pinFails.remove(r.ip);
            String sid = newSession();
            events.onPaired(r.ip);
            redirect(out, "/", sid);
            return;
        }
        pinFails.put(r.ip, fails + 1);
        if (totalFails.incrementAndGet() >= MAX_PIN_FAILS_TOTAL) {
            rotateSecrets();
            events.onSecretsRotated();
        }
        redirect(out, fails + 1 >= MAX_PIN_FAILS_PER_IP ? "/?locked=1" : "/?bad=1", null);
    }

    private void info(OutputStream out) throws IOException {
        File d = dest;
        send(out, 200, "application/json", "{\"dest\":" + js(d.getName()) + ",\"destPath\":" + js(d.getAbsolutePath())
                + ",\"tv\":" + js(Build.MODEL) + "}");
    }

    private void upload(Req r, InputStream in, OutputStream out) throws IOException {
        String name = FileOps.cleanName(r.query.get("name"));
        if (name == null) name = "upload.bin";
        if (r.contentLength < 0) { send(out, 411, "application/json", "{\"error\":\"Length required\"}"); return; }
        File dir = dest;
        if (!dir.isDirectory() && !dir.mkdirs()) { send(out, 500, "application/json", "{\"error\":\"Destination folder missing\"}"); return; }
        long free;
        try { free = new StatFs(dir.getPath()).getAvailableBytes(); } catch (IllegalArgumentException e) { free = 0; }
        if (r.contentLength + 16L * 1024 * 1024 > free) {
            events.onUploadFailed(name, "not enough space");
            send(out, 507, "application/json", "{\"error\":\"Not enough space on the TV\"}");
            drainSome(r.sock, in, r.contentLength);   // after replying, so the client isn't left waiting
            return;
        }
        if ("100-continue".equalsIgnoreCase(r.headers.get("expect"))) {
            out.write("HTTP/1.1 100 Continue\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1));
            out.flush();
        }
        File tmp = new File(dir, ".tvf-" + Long.toHexString(rnd.nextLong()) + ".part");
        boolean ok = false;
        activeUploads.incrementAndGet();
        try (FileOutputStream fo = new FileOutputStream(tmp)) {
            byte[] buf = new byte[128 * 1024];
            long left = r.contentLength, done = 0, lastReport = 0;
            events.onUploadProgress(name, 0, r.contentLength);
            while (left > 0) {
                int n = in.read(buf, 0, (int) Math.min(buf.length, left));
                if (n < 0) throw new IOException("connection closed");
                fo.write(buf, 0, n);
                left -= n;
                done += n;
                long now = System.nanoTime();
                if (now - lastReport > 250_000_000L) {
                    lastReport = now;
                    lastActivity = System.currentTimeMillis();
                    events.onUploadProgress(name, done, r.contentLength);
                }
            }
            fo.getFD().sync();
            ok = true;
        } catch (IOException e) {
            events.onUploadFailed(name, e instanceof SocketException || "connection closed".equals(e.getMessage()) ? "cancelled" : e.getMessage());
            throw e;
        } finally {
            activeUploads.decrementAndGet();
            if (!ok) tmp.delete();
        }
        File target;
        synchronized (this) {
            target = FileOps.unique(dir, name);
            if (!tmp.renameTo(target)) { tmp.delete(); send(out, 500, "application/json", "{\"error\":\"Rename failed\"}"); return; }
        }
        lastActivity = System.currentTimeMillis();
        events.onUploadDone(name, target);
        send(out, 200, "application/json", "{\"ok\":true,\"name\":" + js(target.getName()) + "}");
    }

    private static void drainSome(Socket sock, InputStream in, long len) {
        // Read a little so the browser sees our reply instead of a connection reset; then close.
        try { sock.setSoTimeout(2000); in.skip(Math.min(len, 256 * 1024)); } catch (IOException ignored) { }
    }

    /** Folders the phone may browse: the storage volumes (internal storage, USB drives). */
    private List<Volumes.Vol> roots() { return Volumes.list(ctx); }

    private File allowed(String p) {
        if (p == null || p.isEmpty()) return null;
        try {
            File f = new File(p).getCanonicalFile();
            for (Volumes.Vol v : roots()) {
                String root = v.root.getCanonicalPath();
                String fp = f.getPath();
                if (fp.equals(root) || fp.startsWith(root + File.separator)) return f;
            }
        } catch (IOException ignored) { }
        return null;
    }

    private void list(Req r, OutputStream out) throws IOException {
        String p = r.query.get("p");
        StringBuilder b = new StringBuilder();
        if (p == null || p.isEmpty()) {
            b.append("{\"path\":\"\",\"name\":\"TV\",\"parent\":null,\"entries\":[");
            boolean first = true;
            for (Volumes.Vol v : roots()) {
                if (!first) b.append(',');
                first = false;
                b.append("{\"n\":").append(js(v.label)).append(",\"p\":").append(js(v.root.getAbsolutePath()))
                        .append(",\"d\":true,\"s\":0,\"m\":0}");
            }
            b.append("]}");
            send(out, 200, "application/json", b.toString());
            return;
        }
        File dir = allowed(p);
        if (dir == null || !dir.isDirectory()) { send(out, 404, "application/json", "{\"error\":\"Not found\"}"); return; }
        File[] kids = dir.listFiles();
        if (kids == null) kids = new File[0];
        Arrays.sort(kids, (a, c) -> {
            boolean da = a.isDirectory(), dc = c.isDirectory();
            if (da != dc) return da ? -1 : 1;
            return Kinds.natural(a.getName(), c.getName());
        });
        boolean isRoot = false;
        for (Volumes.Vol v : roots()) if (v.root.getCanonicalPath().equals(dir.getPath())) isRoot = true;
        b.append("{\"path\":").append(js(dir.getPath())).append(",\"name\":").append(js(dir.getName()))
                .append(",\"parent\":").append(isRoot ? "\"\"" : js(dir.getParent())).append(",\"entries\":[");
        boolean first = true;
        for (File k : kids) {
            if (k.getName().startsWith(".")) continue;
            if (!first) b.append(',');
            first = false;
            boolean d = k.isDirectory();
            b.append("{\"n\":").append(js(k.getName())).append(",\"p\":").append(js(k.getPath()))
                    .append(",\"d\":").append(d).append(",\"s\":").append(d ? 0 : k.length())
                    .append(",\"m\":").append(k.lastModified()).append('}');
        }
        b.append("]}");
        send(out, 200, "application/json", b.toString());
    }

    private void download(Req r, OutputStream out) throws IOException {
        File f = allowed(r.query.get("p"));
        if (f == null || !f.isFile()) { send(out, 404, "text/plain", "Not found"); return; }
        long len = f.length(), start = 0, end = len - 1;
        boolean partial = false;
        String range = r.headers.get("range");
        if (range != null && range.startsWith("bytes=") && !range.contains(",")) {
            String[] se = range.substring(6).split("-", -1);
            try {
                if (se[0].isEmpty()) { start = Math.max(0, len - Long.parseLong(se[1])); }
                else { start = Long.parseLong(se[0]); if (!se[1].isEmpty()) end = Math.min(end, Long.parseLong(se[1])); }
                partial = true;
            } catch (NumberFormatException ignored) { }
            if (partial && (start > end || start >= len)) {
                String h = "HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */" + len + "\r\nContent-Length: 0\r\nConnection: close\r\n\r\n";
                out.write(h.getBytes(StandardCharsets.ISO_8859_1));
                out.flush();
                return;
            }
        }
        String name = f.getName();
        String ascii = name.replaceAll("[^\\x20-\\x7E]", "_").replace("\"", "'");
        StringBuilder h = new StringBuilder();
        h.append(partial ? "HTTP/1.1 206 Partial Content\r\n" : "HTTP/1.1 200 OK\r\n");
        h.append("Content-Type: ").append(Kinds.mime(name)).append("\r\n");
        h.append("Content-Length: ").append(end - start + 1).append("\r\n");
        if (partial) h.append("Content-Range: bytes ").append(start).append('-').append(end).append('/').append(len).append("\r\n");
        h.append("Accept-Ranges: bytes\r\n");
        h.append("Content-Disposition: attachment; filename=\"").append(ascii).append("\"; filename*=UTF-8''")
                .append(enc(name).replace("+", "%20")).append("\r\n");
        h.append("Cache-Control: no-store\r\nX-Content-Type-Options: nosniff\r\nConnection: close\r\n\r\n");
        out.write(h.toString().getBytes(StandardCharsets.ISO_8859_1));
        if (r.method.equals("HEAD")) { out.flush(); return; }
        try (RandomAccessFile raf = new RandomAccessFile(f, "r")) {
            raf.seek(start);
            byte[] buf = new byte[128 * 1024];
            long left = end - start + 1, lastTouch = 0;
            while (left > 0) {
                int n = raf.read(buf, 0, (int) Math.min(buf.length, left));
                if (n < 0) break;
                out.write(buf, 0, n);
                left -= n;
                long now = System.nanoTime();
                if (now - lastTouch > 1_000_000_000L) { lastTouch = now; lastActivity = System.currentTimeMillis(); }
            }
        }
        out.flush();
    }

    // ------------------------------------------------------------------ responses

    private void sendAsset(OutputStream out, String name) throws IOException {
        byte[] body;
        try (InputStream a = ctx.getAssets().open(name)) {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            FileOps.copyStream(a, b, new byte[8192]);
            body = b.toByteArray();
        }
        String h = "HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: " + body.length + "\r\n"
                + "Content-Security-Policy: default-src 'self'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; img-src 'self' data:; form-action 'self'; frame-ancestors 'none'\r\n"
                + "X-Frame-Options: DENY\r\nReferrer-Policy: no-referrer\r\nCache-Control: no-store\r\nX-Content-Type-Options: nosniff\r\nConnection: close\r\n\r\n";
        out.write(h.getBytes(StandardCharsets.ISO_8859_1));
        out.write(body);
        out.flush();
    }

    private static void redirect(OutputStream out, String location, String sid) throws IOException {
        String h = "HTTP/1.1 303 See Other\r\nLocation: " + location + "\r\nContent-Length: 0\r\nCache-Control: no-store\r\n"
                + (sid != null ? "Set-Cookie: tvf=" + sid + "; Path=/; HttpOnly; SameSite=Strict\r\n" : "")
                + "Connection: close\r\n\r\n";
        out.write(h.getBytes(StandardCharsets.ISO_8859_1));
        out.flush();
    }

    private static void send(OutputStream out, int code, String type, String body) throws IOException {
        byte[] b = body.getBytes(StandardCharsets.UTF_8);
        String reason;
        switch (code) {
            case 200: reason = "OK"; break;
            case 204: reason = "No Content"; break;
            case 400: reason = "Bad Request"; break;
            case 401: reason = "Unauthorized"; break;
            case 403: reason = "Forbidden"; break;
            case 404: reason = "Not Found"; break;
            case 411: reason = "Length Required"; break;
            case 507: reason = "Insufficient Storage"; break;
            default: reason = "Error";
        }
        String h = "HTTP/1.1 " + code + " " + reason + "\r\nContent-Type: " + type + (type.startsWith("text/") ? "; charset=utf-8" : "")
                + "\r\nContent-Length: " + b.length + "\r\nCache-Control: no-store\r\nX-Content-Type-Options: nosniff\r\nConnection: close\r\n\r\n";
        out.write(h.getBytes(StandardCharsets.ISO_8859_1));
        out.write(b);
        out.flush();
    }

    private static byte[] readN(InputStream in, int n) throws IOException {
        byte[] b = new byte[n];
        int off = 0;
        while (off < n) {
            int r = in.read(b, off, n - off);
            if (r < 0) throw new IOException("short body");
            off += r;
        }
        return b;
    }

    static String js(String s) {
        if (s == null) return "null";
        StringBuilder b = new StringBuilder(s.length() + 2).append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': b.append("\\\""); break;
                case '\\': b.append("\\\\"); break;
                case '\n': b.append("\\n"); break;
                case '\r': b.append("\\r"); break;
                case '\t': b.append("\\t"); break;
                default:
                    if (c < 0x20 || c == '<' || c == '>' || c == '&' || c == 0x2028 || c == 0x2029) b.append(String.format("\\u%04x", (int) c));
                    else b.append(c);
            }
        }
        return b.append('"').toString();
    }
}
