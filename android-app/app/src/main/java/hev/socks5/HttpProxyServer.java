package hev.socks5;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;

public class HttpProxyServer {
    private static final int CONNECT_TIMEOUT_MS = 10_000;
    private static final int HEADER_TIMEOUT_MS = 15_000;
    private static final int MAX_HEADER_BYTES = 65_536;
    private static final int BUFFER_SIZE = 16_384;

    private volatile boolean running = false;
    private volatile int listenPort = 8080;
    private ServerSocket serverSocket;
    private ExecutorService pool;
    private final Set<Socket> activeSockets =
            Collections.newSetFromMap(new ConcurrentHashMap<>());

    public synchronized void start(int port) throws IOException {
        if (running) {
            return;
        }
        ServerSocket ss = new ServerSocket();
        try {
            ss.setReuseAddress(true);
            ss.bind(new InetSocketAddress("0.0.0.0", port));
        } catch (IOException e) {
            closeQuietly(ss);
            throw e;
        }

        this.listenPort = port;
        this.serverSocket = ss;
        this.running = true;
        this.pool = Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "proxyx-http");
            t.setDaemon(true);
            return t;
        });

        this.pool.submit(() -> {
            while (running) {
                try {
                    Socket client = ss.accept();
                    ExecutorService currentPool = pool;
                    if (currentPool == null || currentPool.isShutdown()) {
                        closeQuietly(client);
                        break;
                    }
                    try {
                        currentPool.submit(() -> handleClient(client));
                    } catch (RejectedExecutionException e) {
                        closeQuietly(client);
                    }
                } catch (IOException e) {
                    if (running) {
                        break;
                    }
                }
            }
        });
    }

    public synchronized void stop() {
        running = false;
        closeQuietly(serverSocket);
        serverSocket = null;
        for (Socket s : activeSockets) {
            closeQuietly(s);
        }
        activeSockets.clear();
        if (pool != null) {
            pool.shutdownNow();
            pool = null;
        }
    }

    public boolean isRunning() {
        return running;
    }

    public int getPort() {
        return listenPort;
    }

    private void handleClient(Socket client) {
        Socket upstream = null;
        activeSockets.add(client);
        try {
            client.setSoTimeout(HEADER_TIMEOUT_MS);
            InputStream clientIn = client.getInputStream();
            OutputStream clientOut = client.getOutputStream();

            byte[] rawHeader = readHeaderBytes(clientIn);
            if (rawHeader == null || rawHeader.length == 0) {
                return;
            }

            String headerText = new String(rawHeader, StandardCharsets.ISO_8859_1);
            String[] lines = headerText.split("\\n");
            if (lines.length == 0) {
                return;
            }

            String requestLine = stripTrailingCr(lines[0]).trim();
            String[] parts = requestLine.split("\\s+");
            if (parts.length < 3) {
                sendSimpleResponse(clientOut, "400 Bad Request");
                return;
            }

            String method = parts[0];
            String target = parts[1];
            String version = parts[2];

            client.setSoTimeout(0);

            if ("CONNECT".equalsIgnoreCase(method)) {
                HostPort hp = parseHostPort(target, 443);
                if (hp.host.isEmpty()) {
                    sendSimpleResponse(clientOut, "400 Bad Request");
                    return;
                }
                upstream = connectUpstream(hp.host, hp.port);
                activeSockets.add(upstream);
                clientOut.write("HTTP/1.1 200 Connection Established\r\n\r\n"
                        .getBytes(StandardCharsets.ISO_8859_1));
                clientOut.flush();
                relayBoth(client, upstream);
                return;
            }

            if (!target.regionMatches(true, 0, "http://", 0, 7)) {
                sendSimpleResponse(clientOut, "400 Bad Request");
                return;
            }

            String rest = target.substring(7);
            int pathIdx = -1;
            for (int i = 0; i < rest.length(); i++) {
                char c = rest.charAt(i);
                if (c == '/' || c == '?' || c == '#') {
                    pathIdx = i;
                    break;
                }
            }

            String authority = pathIdx >= 0 ? rest.substring(0, pathIdx) : rest;
            int atIdx = authority.lastIndexOf('@');
            if (atIdx >= 0) {
                authority = authority.substring(atIdx + 1);
            }

            String pathAndQuery = "/";
            if (pathIdx >= 0) {
                String tail = rest.substring(pathIdx);
                int hashIdx = tail.indexOf('#');
                if (hashIdx >= 0) {
                    tail = tail.substring(0, hashIdx);
                }
                if (tail.startsWith("?")) {
                    pathAndQuery = "/" + tail;
                } else if (!tail.isEmpty()) {
                    pathAndQuery = tail;
                }
            }

            HostPort hp = parseHostPort(authority, 80);
            if (hp.host.isEmpty()) {
                sendSimpleResponse(clientOut, "400 Bad Request");
                return;
            }

            StringBuilder rebuilt = new StringBuilder();
            rebuilt.append(method).append(' ')
                    .append(pathAndQuery).append(' ')
                    .append(version).append("\r\n");

            boolean hasHost = false;
            for (int i = 1; i < lines.length; i++) {
                String line = stripTrailingCr(lines[i]);
                if (line.isEmpty()) {
                    continue;
                }
                String lower = line.toLowerCase(Locale.US);
                if (lower.startsWith("proxy-connection:")
                        || lower.startsWith("proxy-authorization:")
                        || lower.startsWith("connection:")
                        || lower.startsWith("keep-alive:")) {
                    continue;
                }
                if (lower.startsWith("host:")) {
                    hasHost = true;
                }
                rebuilt.append(line).append("\r\n");
            }
            if (!hasHost) {
                rebuilt.append("Host: ").append(authority).append("\r\n");
            }
            rebuilt.append("Connection: close\r\n\r\n");

            upstream = connectUpstream(hp.host, hp.port);
            activeSockets.add(upstream);
            OutputStream upOut = upstream.getOutputStream();
            upOut.write(rebuilt.toString().getBytes(StandardCharsets.ISO_8859_1));
            upOut.flush();
            relayBoth(client, upstream);
        } catch (IOException e) {
            try {
                if (upstream == null && !client.isClosed()) {
                    sendSimpleResponse(client.getOutputStream(), "502 Bad Gateway");
                }
            } catch (IOException ignored) {
            }
        } finally {
            if (upstream != null) {
                activeSockets.remove(upstream);
                closeQuietly(upstream);
            }
            activeSockets.remove(client);
            closeQuietly(client);
        }
    }

    private Socket connectUpstream(String host, int port) throws IOException {
        Socket s = new Socket();
        s.connect(new InetSocketAddress(host, port), CONNECT_TIMEOUT_MS);
        return s;
    }

    private void relayBoth(Socket a, Socket b) {
        ExecutorService currentPool = pool;
        if (currentPool == null || currentPool.isShutdown()) {
            return;
        }
        Future<?> future;
        try {
            future = currentPool.submit(() -> pipe(a, b));
        } catch (RejectedExecutionException e) {
            return;
        }
        pipe(b, a);
        try {
            future.get();
        } catch (Exception ignored) {
        }
    }

    private void pipe(Socket src, Socket dst) {
        byte[] buf = new byte[BUFFER_SIZE];
        try {
            InputStream in = src.getInputStream();
            OutputStream out = dst.getOutputStream();
            int n;
            while ((n = in.read(buf)) != -1) {
                out.write(buf, 0, n);
                out.flush();
            }
            try {
                dst.shutdownOutput();
            } catch (IOException ignored) {
            }
        } catch (IOException e) {
            closeQuietly(src);
            closeQuietly(dst);
        }
    }

    private static byte[] readHeaderBytes(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(512);
        int b;
        int match = 0;
        int prev = -1;
        while ((b = in.read()) != -1) {
            out.write(b);
            if (out.size() > MAX_HEADER_BYTES) {
                throw new IOException("Header terlalu besar");
            }
            if (b == '\n') {
                if (prev == '\n' || match == 3) {
                    break;
                }
                match = (match == 1) ? 2 : 0;
            } else if (b == '\r') {
                match = (match == 2) ? 3 : 1;
            } else {
                match = 0;
            }
            prev = b;
        }
        return out.size() == 0 ? null : out.toByteArray();
    }

    private static String stripTrailingCr(String s) {
        return s.endsWith("\r") ? s.substring(0, s.length() - 1) : s;
    }

    private static void sendSimpleResponse(OutputStream out, String status) {
        try {
            String resp = "HTTP/1.1 " + status + "\r\nConnection: close\r\nContent-Length: 0\r\n\r\n";
            out.write(resp.getBytes(StandardCharsets.ISO_8859_1));
            out.flush();
        } catch (IOException ignored) {
        }
    }

    private static HostPort parseHostPort(String hp, int defaultPort) {
        String trimmed = hp.trim();
        if (trimmed.startsWith("[")) {
            int close = trimmed.indexOf(']');
            if (close > 0) {
                String host = trimmed.substring(1, close);
                int port = defaultPort;
                if (close + 1 < trimmed.length() && trimmed.charAt(close + 1) == ':') {
                    port = parsePortSafe(trimmed.substring(close + 2), defaultPort);
                }
                return new HostPort(host, port);
            }
        }
        int colon = trimmed.lastIndexOf(':');
        if (colon > 0 && colon == trimmed.indexOf(':')) {
            return new HostPort(
                    trimmed.substring(0, colon),
                    parsePortSafe(trimmed.substring(colon + 1), defaultPort)
            );
        }
        return new HostPort(trimmed, defaultPort);
    }

    private static int parsePortSafe(String s, int fallback) {
        try {
            int p = Integer.parseInt(s.trim());
            return (p > 0 && p <= 65535) ? p : fallback;
        } catch (Exception ignored) {
            return fallback;
        }
    }

    private static void closeQuietly(Socket s) {
        if (s != null) {
            try { s.close(); } catch (IOException ignored) {}
        }
    }

    private static void closeQuietly(ServerSocket s) {
        if (s != null) {
            try { s.close(); } catch (IOException ignored) {}
        }
    }

    private static final class HostPort {
        final String host;
        final int port;
        HostPort(String host, int port) {
            this.host = host;
            this.port = port;
        }
    }
}