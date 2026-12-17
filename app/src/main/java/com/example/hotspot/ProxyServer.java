package com.example.hotspot;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * A small forward proxy: HTTPS via CONNECT tunnels, plain HTTP via request forwarding.
 *
 * It lets devices on the hotspot reach the internet through the phone's own connection without
 * any system tethering permission. Devices have to point their Wi-Fi proxy setting at it.
 *
 * Deliberately free of Android classes so it can be tested on a plain JVM; the Android side
 * supplies an {@link Outbound} that binds sockets to the phone's internet connection.
 */
public class ProxyServer {

    /** How the proxy reaches the outside world. */
    public interface Outbound {
        InetAddress[] resolve(String host) throws IOException;
        Socket connect(InetAddress addr, int port, int timeoutMs) throws IOException;
    }

    /** Plain JVM networking, used by tests. */
    public static class SystemOutbound implements Outbound {
        @Override public InetAddress[] resolve(String host) throws IOException {
            return InetAddress.getAllByName(host);
        }
        @Override public Socket connect(InetAddress addr, int port, int timeoutMs) throws IOException {
            Socket s = new Socket();
            try {
                s.connect(new InetSocketAddress(addr, port), timeoutMs);
                return s;
            } catch (IOException e) {
                s.close();
                throw e;
            }
        }
    }

    private static final int MAX_HEADER = 32 * 1024;
    private static final int IDLE_MS = 5 * 60 * 1000;
    private static final int CONNECT_MS = 15 * 1000;
    private static final int MAX_CONNECTIONS = 256;

    private final InetAddress bindAddr;
    private final int port;
    private final Outbound outbound;
    private final ExecutorService pool = Executors.newCachedThreadPool();
    private final Set<Socket> open = ConcurrentHashMap.newKeySet();
    private final AtomicLong bytes = new AtomicLong();
    private final AtomicInteger active = new AtomicInteger();
    private volatile ServerSocket server;
    private volatile boolean allowLocal;

    public ProxyServer(InetAddress bindAddr, int port, Outbound outbound) {
        this.bindAddr = bindAddr;
        this.port = port;
        this.outbound = outbound;
    }

    /** Tests only: allow targets on loopback/link-local addresses. */
    public void setAllowLocal(boolean allow) { allowLocal = allow; }

    public long bytesTransferred() { return bytes.get(); }
    public int activeConnections() { return active.get(); }

    public void start() throws IOException {
        ServerSocket s = new ServerSocket();
        s.setReuseAddress(true);
        s.bind(new InetSocketAddress(bindAddr, port));
        server = s;
        pool.execute(this::acceptLoop);
    }

    public void stop() {
        ServerSocket s = server;
        if (s != null) close(s);
        for (Socket c : open) close(c);
        pool.shutdownNow();
    }

    private void acceptLoop() {
        ServerSocket s = server;
        while (!s.isClosed()) {
            try {
                Socket c = s.accept();
                if (active.get() >= MAX_CONNECTIONS) { close(c); continue; }
                active.incrementAndGet();
                pool.execute(() -> handle(c));
            } catch (RejectedExecutionException e) {
                break;
            } catch (IOException e) {
                if (s.isClosed()) break;
            }
        }
    }

    private static class Denied extends IOException {
        Denied(String m) { super(m); }
    }

    private void handle(Socket client) {
        Socket remote = null;
        open.add(client);
        try {
            client.setSoTimeout(IDLE_MS);
            client.setTcpNoDelay(true);
            BufferedInputStream in = new BufferedInputStream(client.getInputStream(), 16 * 1024);
            OutputStream out = client.getOutputStream();

            String head = readHead(in);
            if (head == null) return;

            String host;
            int hostPort;
            boolean tunnel;
            String forward = null;
            try {
                String[] lines = head.split("\r\n");
                String[] rl = lines[0].split(" ");
                if (rl.length != 3) throw new IOException("bad request line");
                String method = rl[0], target = rl[1], version = rl[2];
                tunnel = method.equalsIgnoreCase("CONNECT");
                String[] hp;
                if (tunnel) {
                    hp = authority(target, 443);
                } else {
                    String auth, path;
                    if (target.regionMatches(true, 0, "http://", 0, 7)) {
                        String rest = target.substring(7);
                        int i = firstOf(rest, "/?#");
                        auth = i < 0 ? rest : rest.substring(0, i);
                        path = i < 0 ? "/" : rest.substring(i);
                        if (path.charAt(0) != '/') path = "/" + path;
                    } else if (target.startsWith("/")) {
                        auth = header(lines, "host");
                        if (auth == null) throw new IOException("no host");
                        path = target;
                    } else {
                        throw new IOException("unsupported target");
                    }
                    int at = auth.lastIndexOf('@');
                    if (at >= 0) auth = auth.substring(at + 1);
                    hp = authority(auth, 80);
                    forward = buildForward(lines, method, path, version);
                }
                host = hp[0];
                hostPort = Integer.parseInt(hp[1]);
            } catch (IOException | RuntimeException e) {
                reply(out, 400, "Bad Request");
                return;
            }

            try {
                remote = dial(host, hostPort);
            } catch (Denied e) {
                reply(out, 403, "Forbidden");
                return;
            } catch (IOException e) {
                reply(out, 502, "Bad Gateway");
                return;
            }
            open.add(remote);

            if (tunnel) {
                out.write("HTTP/1.1 200 Connection Established\r\n\r\n"
                        .getBytes(StandardCharsets.ISO_8859_1));
                out.flush();
            } else {
                remote.getOutputStream().write(forward.getBytes(StandardCharsets.ISO_8859_1));
            }
            relay(client, in, remote);
        } catch (IOException | RuntimeException e) {
            // Connection ended or was reset; nothing more to do.
        } finally {
            if (remote != null) { open.remove(remote); close(remote); }
            open.remove(client);
            close(client);
            active.decrementAndGet();
        }
    }

    private Socket dial(String host, int dstPort) throws IOException {
        InetAddress[] addrs = outbound.resolve(host);
        IOException last = null;
        boolean denied = false;
        for (InetAddress a : addrs) {
            if (isBlocked(a, dstPort)) { denied = true; continue; }
            try {
                return outbound.connect(a, dstPort, CONNECT_MS);
            } catch (IOException e) {
                last = e;
            }
        }
        if (last != null) throw last;
        throw denied ? new Denied("blocked") : new IOException("no address");
    }

    private boolean isBlocked(InetAddress a, int dstPort) {
        if (a.equals(bindAddr) && dstPort == port) return true; // never proxy to ourselves
        if (allowLocal) return false;
        return a.isLoopbackAddress() || a.isAnyLocalAddress() || a.isLinkLocalAddress()
                || a.isMulticastAddress();
    }

    private void relay(Socket client, InputStream cin, Socket remote) throws IOException {
        remote.setSoTimeout(IDLE_MS);
        OutputStream rout = remote.getOutputStream();
        pool.execute(() -> {
            try {
                copy(cin, rout);
                remote.shutdownOutput();
            } catch (IOException ignored) { }
        });
        copy(remote.getInputStream(), client.getOutputStream());
    }

    private void copy(InputStream in, OutputStream out) throws IOException {
        byte[] buf = new byte[16 * 1024];
        int n;
        while ((n = in.read(buf)) != -1) {
            out.write(buf, 0, n);
            out.flush();
            bytes.addAndGet(n);
        }
    }

    /** Reads up to and including the blank line that ends the request head. */
    private static String readHead(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        String end = "\r\n\r\n";
        int state = 0, c;
        while ((c = in.read()) != -1) {
            b.write(c);
            if (b.size() > MAX_HEADER) throw new IOException("header too large");
            if (c == end.charAt(state)) state++;
            else state = (c == '\r') ? 1 : 0;
            if (state == 4) return new String(b.toByteArray(), StandardCharsets.ISO_8859_1);
        }
        if (b.size() == 0) return null;
        throw new IOException("truncated request");
    }

    private static String buildForward(String[] lines, String method, String path, String version) {
        StringBuilder sb = new StringBuilder();
        sb.append(method).append(' ').append(path).append(' ').append(version).append("\r\n");
        for (int i = 1; i < lines.length; i++) {
            String name = lines[i].substring(0, Math.max(0, lines[i].indexOf(':'))).trim().toLowerCase();
            if (name.equals("connection") || name.equals("proxy-connection")
                    || name.equals("keep-alive") || name.equals("proxy-authorization")) continue;
            sb.append(lines[i]).append("\r\n");
        }
        sb.append("Connection: close\r\n\r\n");
        return sb.toString();
    }

    private static String header(String[] lines, String lowerName) {
        for (int i = 1; i < lines.length; i++) {
            int c = lines[i].indexOf(':');
            if (c > 0 && lines[i].substring(0, c).trim().equalsIgnoreCase(lowerName)) {
                return lines[i].substring(c + 1).trim();
            }
        }
        return null;
    }

    /** Splits "host", "host:port" or "[v6]:port" into {host, port}. */
    private static String[] authority(String s, int defPort) throws IOException {
        String h = s;
        String p = String.valueOf(defPort);
        if (s.startsWith("[")) {
            int e = s.indexOf(']');
            if (e < 0) throw new IOException("bad authority");
            h = s.substring(1, e);
            String rest = s.substring(e + 1);
            if (rest.startsWith(":")) p = rest.substring(1);
        } else {
            int c = s.lastIndexOf(':');
            if (c >= 0 && s.indexOf(':') == c) {
                h = s.substring(0, c);
                p = s.substring(c + 1);
            }
        }
        int pn = Integer.parseInt(p);
        if (h.isEmpty() || pn < 1 || pn > 65535) throw new IOException("bad authority");
        return new String[] {h, String.valueOf(pn)};
    }

    private static int firstOf(String s, String chars) {
        for (int i = 0; i < s.length(); i++) if (chars.indexOf(s.charAt(i)) >= 0) return i;
        return -1;
    }

    private static void reply(OutputStream out, int code, String text) {
        try {
            out.write(("HTTP/1.1 " + code + " " + text
                    + "\r\nConnection: close\r\nContent-Length: 0\r\n\r\n")
                    .getBytes(StandardCharsets.ISO_8859_1));
            out.flush();
        } catch (IOException ignored) { }
    }

    private static void close(java.io.Closeable c) {
        try { c.close(); } catch (IOException ignored) { }
    }
}
