package com.abdo.livesubs.link;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/** The phone's side: finds the receiver, keeps a connection open and sends every line the moment it is ready. */
public final class LinkClient {

    public interface Events {
        void connected();
        void lost(String why);
    }

    private final String host;
    private final int port;
    private final String me;
    private final Events events;
    private final LinkedBlockingQueue<String> queue = new LinkedBlockingQueue<>(200);
    private volatile boolean running = true;
    private volatile Socket socket;

    public LinkClient(String host, int port, String me, Events events) {
        this.host = host;
        this.port = port;
        this.me = me.replaceAll("[\\s\\t]+", " ");
        this.events = events;
        Thread t = new Thread(this::loop, "link-client");
        t.setDaemon(true);
        t.start();
    }

    public void partial(long id, String ar) { put("P\t" + id + "\t" + one(ar)); }
    public void done(long id, String ar) { put("D\t" + id + "\t" + one(ar)); }
    public void status(String s, int ms) { put("S\t" + ms + "\t" + one(s)); }

    private static String one(String s) { return s.replace('\n', ' ').replace('\r', ' ').replace('\t', ' '); }

    private void put(String l) { while (!queue.offer(l)) queue.poll(); }

    private void loop() {
        boolean told = false;
        while (running) {
            try (Socket s = new Socket()) {
                socket = s;
                s.connect(new InetSocketAddress(host, port), 4000);
                s.setTcpNoDelay(true);
                s.setSoTimeout(5000);
                OutputStream out = s.getOutputStream();
                InputStream in = s.getInputStream();
                write(out, LinkServer.HELLO + " " + me);
                if (!"OK".equals(LinkServer.line(in, 100))) throw new IOException("not a receiver");
                queue.clear();                          // old lines are of no use any more
                events.connected();
                told = false;
                while (running) {
                    String l = queue.poll(4, TimeUnit.SECONDS);
                    write(out, l == null ? "K" : l);
                }
            } catch (InterruptedException e) {
                return;
            } catch (IOException e) {
                if (running && !told) { told = true; events.lost(String.valueOf(e.getMessage())); }
                try { Thread.sleep(1500); } catch (InterruptedException x) { return; }
            }
        }
    }

    private static void write(OutputStream out, String l) throws IOException {
        out.write((l + "\n").getBytes(StandardCharsets.UTF_8));
        out.flush();
    }

    public void close() {
        running = false;
        LinkServer.closeQuietly(socket);
    }

    /** Asks around the home network. @return address to name, possibly empty */
    public static Map<String, String> find(int port, int ms) {
        Map<String, String> found = new LinkedHashMap<>();
        try (DatagramSocket u = new DatagramSocket()) {
            u.setBroadcast(true);
            u.setSoTimeout(300);
            long end = System.currentTimeMillis() + ms, ask = 0;
            byte[] buf = new byte[256];
            while (System.currentTimeMillis() < end) {
                if (System.currentTimeMillis() > ask) {
                    ask = System.currentTimeMillis() + 700;
                    shout(u, port);
                }
                DatagramPacket p = new DatagramPacket(buf, buf.length);
                try { u.receive(p); } catch (SocketTimeoutException e) { continue; }
                String a = new String(p.getData(), 0, p.getLength(), StandardCharsets.UTF_8);
                if (a.startsWith(LinkServer.ANSWER)) {
                    found.put(p.getAddress().getHostAddress(), a.substring(LinkServer.ANSWER.length()));
                }
            }
        } catch (IOException ignored) { }
        return found;
    }

    private static void shout(DatagramSocket u, int port) throws IOException {
        for (NetworkInterface n : Collections.list(NetworkInterface.getNetworkInterfaces())) {
            if (!n.isUp()) continue;
            for (InterfaceAddress a : n.getInterfaceAddresses()) {
                InetAddress b = a.getBroadcast();
                if (b == null) b = n.isLoopback() && a.getAddress().getAddress().length == 4 ? a.getAddress() : null;
                if (b == null) continue;
                try { u.send(new DatagramPacket(LinkServer.ASK, LinkServer.ASK.length, b, port)); }
                catch (IOException ignored) { }
            }
        }
    }

    /** This device's address on the home network, or null. */
    public static String myAddress() {
        try {
            String fallback = null;
            for (NetworkInterface n : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!n.isUp() || n.isLoopback()) continue;
                for (InetAddress a : Collections.list(n.getInetAddresses())) {
                    if (a.getAddress().length != 4 || !a.isSiteLocalAddress()) continue;
                    if (n.getName().startsWith("wlan") || n.getName().startsWith("eth")) return a.getHostAddress();
                    fallback = a.getHostAddress();
                }
            }
            return fallback;
        } catch (IOException e) {
            return null;
        }
    }
}
