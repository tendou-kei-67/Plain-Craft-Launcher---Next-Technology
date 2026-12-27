package io.pclnt.server;

import java.io.*;
import java.net.*;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;

import static java.nio.charset.StandardCharsets.US_ASCII;

/**
 * One public port. TLS and optional legacy browser HTTP use separate loopback
 * servers. Without an HTTP backend, plain browser requests only get a redirect.
 */
final class PanelListener implements AutoCloseable {
    private final ServerSocket listener = new ServerSocket();
    private final Set<Socket> clients = ConcurrentHashMap.newKeySet();
    private final Map<SocketAddress,InetAddress> peers = new ConcurrentHashMap<>();
    private final ExecutorService workers;
    private volatile InetSocketAddress httpBackend;

    PanelListener(InetSocketAddress listen, ExecutorService workers) throws IOException {
        this.workers = workers;
        try {
            listener.bind(listen, 32);
        } catch (IOException e) {
            listener.close();
            throw e;
        }
    }

    int port() { return listener.getLocalPort(); }

    void httpBackend(InetSocketAddress address) {
        if (address != null && !address.getAddress().isLoopbackAddress()) throw new IllegalArgumentException("需要回环地址");
        httpBackend = address;
    }

    // Resolve the original IP for login throttling without trusting any HTTP headers.
    InetAddress peer(InetSocketAddress source) { return peers.get(source); }

    void start(InetSocketAddress backend) {
        if (!backend.getAddress().isLoopbackAddress()) throw new IllegalArgumentException("需要回环地址");
        workers.execute(() -> {
            while (!listener.isClosed()) {
                try {
                    Socket client = listener.accept();
                    if (clients.size() >= 64) {
                        client.close();
                        continue;
                    }
                    clients.add(client);
                    if (listener.isClosed()) {
                        closeClient(client);
                        return;
                    }
                    try { workers.execute(() -> serve(client, backend)); }
                    catch (RejectedExecutionException e) { closeClient(client); return; }
                } catch (IOException e) {
                    if (!listener.isClosed()) System.getLogger(getClass().getName())
                            .log(System.Logger.Level.WARNING,"远程控制台无法接受连接",e);
                }
            }
        });
    }

    private void serve(Socket client, InetSocketAddress backend) {
        try (client) {
            client.setSoTimeout(8000);
            var input = client.getInputStream();
            int first = input.read();
            boolean http = first >= 'A' && first <= 'Z';
            var plain = httpBackend;
            if (first == 0x16 || (http && plain != null)) {
                client.setSoTimeout(75000);
                relay(client, http ? plain : backend, first);
            } else if (http) {
                redirect(client, input, first);
            }
        } catch (IOException ignored) {
            // Browser preconnects, cancelled requests and idle connections can close at any time.
        } finally { clients.remove(client); }
    }

    private void relay(Socket client, InetSocketAddress backend, int first) throws IOException {
        try (var upstream = new Socket()) {
            upstream.connect(backend, 3000);
            upstream.setTcpNoDelay(true);
            client.setTcpNoDelay(true);
            var source = upstream.getLocalSocketAddress();
            peers.put(source,client.getInetAddress());
            try {
                upstream.getOutputStream().write(first);
                workers.execute(() -> {
                    try {
                        upstream.getInputStream().transferTo(client.getOutputStream());
                    } catch (IOException ignored) {
                    } finally { closeClient(client); }
                });
                client.getInputStream().transferTo(upstream.getOutputStream());
            } finally { peers.remove(source); }
        }
    }

    private static void redirect(Socket client, InputStream input, int first) throws IOException {
        // Consume a bounded header so closing the socket doesn't reset the browser's response.
        var header = new ByteArrayOutputStream();
        header.write(first);
        int last = 0;
        var in = new BufferedInputStream(input);
        while (last != 0x0d0a0d0a) {
            if (header.size() >= 16384) return;
            int b = in.read();
            if (b == -1) return;
            header.write(b);
            last = (last << 8) | b;
        }
        var line = header.toString(US_ASCII).split("\r\n",2)[0].split(" ",3);
        String response = "400 Bad Request\r\n";
        if (line.length == 3 && (line[0].equals("GET") || line[0].equals("HEAD"))) {
            // Use the destination of this socket, never an untrusted Host header or absolute request URI.
            String ip = client.getLocalAddress().getHostAddress();
            if (ip.contains(":")) ip = "[" + ip + "]";
            String path = line[1].matches("/\\?server=[0-9a-f-]{36}") ? line[1] : "/";
            response = "302 Found\r\nLocation: https://" + ip + ":" + client.getLocalPort() + path + "\r\n";
        }
        client.getOutputStream().write(("HTTP/1.1 " + response +
                "Cache-Control: no-store\r\nContent-Length: 0\r\nConnection: close\r\n\r\n").getBytes(US_ASCII));
    }

    private void closeClient(Socket client) {
        try { client.close(); } catch (IOException ignored) {}
        clients.remove(client);
    }

    @Override public void close() {
        try { listener.close(); } catch (IOException ignored) {}
        clients.forEach(this::closeClient);
    }
}
