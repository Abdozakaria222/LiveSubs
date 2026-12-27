package com.abdo.livesubs.core;

import static org.junit.Assert.*;

import com.abdo.livesubs.link.LinkClient;
import com.abdo.livesubs.link.LinkServer;

import org.junit.Test;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public class LinkTest {

    private static final class Screen implements LinkServer.Captions {
        final List<String> log = Collections.synchronizedList(new ArrayList<>());
        @Override public void connected(String p) { log.add("+" + p); }
        @Override public void partial(long id, String t) { log.add("P" + id + t); }
        @Override public void done(long id, String t) { log.add("D" + id + t); }
        @Override public void status(String t, int ms) { log.add("S" + ms + t); }
        @Override public void disconnected() { log.add("-"); }
    }

    private static void until(java.util.function.BooleanSupplier c) throws Exception {
        long end = System.currentTimeMillis() + 5000;
        while (!c.getAsBoolean() && System.currentTimeMillis() < end) Thread.sleep(5);
        assertTrue(c.getAsBoolean());
    }

    @Test public void phoneSendsLinesToTheReceiver() throws Exception {
        Screen screen = new Screen();
        LinkServer server = new LinkServer("T21 PRO MAX", screen, () -> "تقرير\nline 2");
        server.start(0);
        assertEquals("T21 PRO MAX", LinkClient.find(server.port(), 1500).values().iterator().next());

        boolean[] up = {false};
        LinkClient c = new LinkClient("127.0.0.1", server.port(), "My phone", new LinkClient.Events() {
            @Override public void connected() { up[0] = true; }
            @Override public void lost(String why) { }
        });
        until(() -> up[0]);
        c.partial(7, "لا أستطيع");
        c.done(7, "لا أستطيع\tأن أصدق\nذلك");
        c.status("القناة بالعربية", 3000);
        until(() -> screen.log.size() == 4);
        assertEquals("[+My phone, P7لا أستطيع, D7لا أستطيع أن أصدق ذلك, S3000القناة بالعربية]", screen.log.toString());

        HttpURLConnection h = (HttpURLConnection) new URL("http://127.0.0.1:" + server.port() + "/report.txt").openConnection();
        try (InputStream in = h.getInputStream()) {
            assertEquals("تقرير\nline 2", new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
        c.close();
        until(() -> screen.log.contains("-"));
        server.stop();
    }

    @Test public void clientComesBackWhenTheReceiverRestarts() throws Exception {
        Screen a = new Screen();
        LinkServer s1 = new LinkServer("x", a, null);
        s1.start(0);
        int port = s1.port();
        int[] n = {0, 0};
        LinkClient c = new LinkClient("127.0.0.1", port, "p", new LinkClient.Events() {
            @Override public void connected() { n[0]++; }
            @Override public void lost(String why) { n[1]++; }
        });
        until(() -> n[0] == 1);
        s1.stop();
        c.done(1, "أ");
        c.done(2, "ب");
        until(() -> { c.done(3, "ج"); return n[1] == 1; });
        Screen b = new Screen();
        LinkServer s2 = new LinkServer("x", b, null);
        s2.start(port);
        until(() -> n[0] == 2);
        c.done(9, "عدنا");
        until(() -> b.log.contains("D9عدنا"));
        c.close();
        s2.stop();
    }
}
