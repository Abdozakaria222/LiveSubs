package com.abdo.livesubs.link;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Supplier;

/**
 * The receiver's side of the home network link. One port serves two visitors: a phone that listens to the
 * television and sends finished Arabic lines, and a browser that wants to read the device report.
 * Only addresses inside the home network are answered. Plain Java so it can be tested off the device.
 */
public final class LinkServer {

    public static final int PORT = 8765;
    static final String HELLO = "LIVESUBS/1";
    static final byte[] ASK = "LIVESUBS?".getBytes(StandardCharsets.UTF_8);
    static final String ANSWER = "LIVESUBS!\t";

    public interface Captions {
        void connected(String phone);
        void partial(long id, String arabic);
        void done(long id, String arabic);
        void status(String text, int ms);
        void disconnected();
    }

    private final String name;
    private final Captions captions;            // null when only the report is offered
    private final Supplier<String> report;      // null when there is none
    private final ExecutorService pool = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "link");
        t.setDaemon(true);
        return t;
    });
    private final Set<Socket> open = ConcurrentHashMap.newKeySet();
    private volatile ServerSocket server;
    private volatile DatagramSocket udp;
    private volatile Socket phone;
    private int port;

    public LinkServer(String name, Captions captions, Supplier<String> report) {
        this.name = name.replaceAll("\\s+", " ");
        this.captions = captions;
        this.report = report;
    }

    public void start(int port) throws IOException {
        ServerSocket s = new ServerSocket();
        s.setReuseAddress(true);
        s.bind(new InetSocketAddress(port));
        server = s;
        this.port = s.getLocalPort();
        pool.execute(this::acceptLoop);
        if (captions != null) pool.execute(this::answerLoop);
    }

    public int port() { return port; }

    public void stop() {
        closeQuietly(server);
        DatagramSocket u = udp;
        if (u != null) u.close();
        for (Socket s : open) closeQuietly(s);
        pool.shutdownNow();
    }

    private void acceptLoop() {
        while (!server.isClosed()) {
            try {
                Socket s = server.accept();
                if (!isHome(s.getInetAddress())) { closeQuietly(s); continue; }
                open.add(s);
                pool.execute(() -> {
                    try { talk(s); } catch (IOException ignored) { } finally {
                        open.remove(s);
                        closeQuietly(s);
                    }
                });
            } catch (IOException e) {
                if (server.isClosed()) return;
            }
        }
    }

    /** Tells phones that are looking for a receiver where to find this one. */
    private void answerLoop() {
        try {
            DatagramSocket u = new DatagramSocket(null);
            u.setReuseAddress(true);
            u.setBroadcast(true);
            u.bind(new InetSocketAddress(port));
            udp = u;
            byte[] buf = new byte[64];
            byte[] reply = (ANSWER + name).getBytes(StandardCharsets.UTF_8);
            while (!u.isClosed()) {
                DatagramPacket p = new DatagramPacket(buf, buf.length);
                u.receive(p);
                String q = new String(p.getData(), 0, p.getLength(), StandardCharsets.UTF_8);
                if (q.equals("LIVESUBS?") && isHome(p.getAddress())) {
                    u.send(new DatagramPacket(reply, reply.length, p.getAddress(), p.getPort()));
                }
            }
        } catch (IOException ignored) { }       // the port is taken: the address can still be typed in
    }

    static boolean isHome(InetAddress a) {
        if (a.isLoopbackAddress() || a.isSiteLocalAddress() || a.isLinkLocalAddress()) return true;
        byte[] b = a.getAddress();
        return b.length == 16 && (b[0] & 0xfe) == 0xfc;         // IPv6 unique local
    }

    private void talk(Socket s) throws IOException {
        s.setSoTimeout(15_000);
        s.setTcpNoDelay(true);
        InputStream in = new BufferedInputStream(s.getInputStream());
        String first = line(in, 2000);
        if (first == null) return;
        if (first.startsWith("GET ")) http(first, in, s.getOutputStream());
        else if (first.startsWith(HELLO) && captions != null) follow(first, in, s);
    }

    // ------------------------------------------------------------------ phone

    private void follow(String hello, InputStream in, Socket s) throws IOException {
        Socket old = phone;
        phone = s;
        closeQuietly(old);                      // the newest phone wins
        String who = hello.length() > HELLO.length() + 1 ? hello.substring(HELLO.length() + 1) : "";
        s.getOutputStream().write("OK\n".getBytes(StandardCharsets.UTF_8));
        captions.connected(who);
        try {
            String l;
            while ((l = line(in, 4000)) != null) {
                String[] f = l.split("\t", 3);
                if (f.length < 3) continue;     // "K": still there
                long n;
                try { n = Long.parseLong(f[1]); } catch (NumberFormatException e) { continue; }
                switch (f[0]) {
                    case "P": captions.partial(n, f[2]); break;
                    case "D": captions.done(n, f[2]); break;
                    case "S": captions.status(f[2], (int) n); break;
                    default: break;
                }
            }
        } finally {
            if (phone == s) { phone = null; captions.disconnected(); }
        }
    }

    // ------------------------------------------------------------------ browser

    private void http(String request, InputStream in, OutputStream out) throws IOException {
        String h;
        while ((h = line(in, 8000)) != null && !h.isEmpty()) { }        // headers are not needed
        String path = request.split(" ")[1];
        if (path.startsWith("/report") && report != null) {
            byte[] body = report.get().getBytes(StandardCharsets.UTF_8);
            send(out, "200 OK", "text/plain; charset=utf-8", body, path.contains("download"));
        } else if (path.equals("/") && report != null) {
            send(out, "200 OK", "text/html; charset=utf-8", PAGE.getBytes(StandardCharsets.UTF_8), false);
        } else {
            send(out, "404 Not Found", "text/plain; charset=utf-8", "not found".getBytes(StandardCharsets.UTF_8), false);
        }
    }

    private static final String PAGE = "<!doctype html><html lang=ar dir=rtl><meta charset=utf-8>"
            + "<meta name=viewport content='width=device-width'><title>مترجم القنوات</title>"
            + "<style>body{font:17px/1.7 system-ui,sans-serif;margin:0;background:#0d1424;color:#e8edf7}"
            + "main{max-width:820px;margin:auto;padding:28px 18px}h1{font-size:24px}"
            + "a{display:inline-block;background:#f2b632;color:#111;padding:10px 20px;border-radius:8px;"
            + "text-decoration:none;font-weight:700}pre{direction:ltr;text-align:left;white-space:pre-wrap;"
            + "overflow-wrap:anywhere;background:#141d33;padding:16px;border-radius:8px;font-size:13px}</style>"
            + "<main><h1>تقرير الريسيفر</h1><p>يوضح هذا التقرير طرق التقاط الصوت المتاحة على جهازك.</p>"
            + "<p><a href='/report.txt?download' download='livesubs-report.txt'>تنزيل التقرير</a></p>"
            + "<pre id=r>جارٍ جمع البيانات…</pre></main>"
            + "<script>fetch('/report.txt').then(x=>x.text()).then(t=>r.textContent=t)</script></html>";

    private static void send(OutputStream out, String status, String type, byte[] body, boolean file) throws IOException {
        String h = "HTTP/1.1 " + status + "\r\nContent-Type: " + type + "\r\nContent-Length: " + body.length
                + "\r\nConnection: close\r\nCache-Control: no-store\r\nX-Content-Type-Options: nosniff\r\n"
                + (file ? "Content-Disposition: attachment; filename=\"livesubs-report.txt\"\r\n" : "") + "\r\n";
        out.write(h.getBytes(StandardCharsets.US_ASCII));
        out.write(body);
        out.flush();
    }

    /** One line without its end, or null at the end of the stream or when it is unreasonably long. */
    static String line(InputStream in, int max) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream(128);
        int c;
        while ((c = in.read()) >= 0) {
            if (c == '\n') {
                String s = new String(b.toByteArray(), StandardCharsets.UTF_8);
                return s.endsWith("\r") ? s.substring(0, s.length() - 1) : s;
            }
            if (b.size() >= max) return null;
            b.write(c);
        }
        return null;
    }

    static void closeQuietly(java.io.Closeable c) {
        if (c != null) try { c.close(); } catch (IOException ignored) { }
    }
}
