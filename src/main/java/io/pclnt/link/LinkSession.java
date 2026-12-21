package io.pclnt.link;

import com.google.gson.JsonParser;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

/** One worker owns a room, its EasyTier process and all of its short-lived CLI children. */
public final class LinkSession {
    private static final String SERVER = "10.114.114.114";
    private static final String LOOPBACK = "127.0.0.1";
    public record Status(String invite, int clientPort, int players, double ping, boolean relay, String nat, String remoteNat,
                         boolean nodeConnected) {
        public String address() { return "localhost:" + clientPort; }
        @Override public String toString() { return players + " players, " + ping + " ms"; }
    }

    public static void run(Path cache, LinkRoom room, String custom, boolean latency,
                           Consumer<LinkProgress> progress, Consumer<Status> update) throws IOException, InterruptedException {
        try (var tools = new EasyTier(cache)) {
            progress.accept(LinkProgress.stage("正在检查联机模块版本……"));
            tools.prepare(progress);
            progress.accept(LinkProgress.stage("正在获取节点列表……"));
            var nodes = LinkNodes.resolve(room, custom);
            int rpc = freePort(Set.of(room.port()));
            int client = freePort(Set.of(room.port(), rpc));
            progress.accept(LinkProgress.stage("正在启动联机模块……"));
            var builder = command(tools, room, nodes, latency, rpc, client);
            if (Thread.interrupted()) throw new InterruptedException();
            var process = builder.start();
            var shutdown = new Thread(process::destroyForcibly, "Stop EasyTier");
            try {
                Runtime.getRuntime().addShutdownHook(shutdown);
                var diagnostics = new Diagnostics();
                Thread.startVirtualThread(() -> diagnostics.read(process));
                monitor(tools, room, nodes, rpc, client, process, diagnostics, progress, update);
            } finally {
                process.destroyForcibly();
                try { Runtime.getRuntime().removeShutdownHook(shutdown); } catch (IllegalStateException ignored) {}
                process.waitFor(3, TimeUnit.SECONDS);
            }
        }
    }

    private static int freePort(Set<Integer> excluded) throws IOException {
        for (int i = 0; i < 15; i++) {
            try (var socket = new ServerSocket(0, 1, InetAddress.getByName(LOOPBACK));
                 var udp = new DatagramSocket(socket.getLocalPort(), InetAddress.getByName(LOOPBACK))) {
                if (!excluded.contains(udp.getLocalPort())) return udp.getLocalPort();
            } catch (BindException ignored) {}
        }
        throw new IOException("找不到可用的本机端口。");
    }

    static ProcessBuilder command(EasyTier tools, LinkRoom room, LinkNodes nodes, boolean latency, int rpc, int client) {
        String port = room.host() ? Integer.toString(room.port()) : "0";
        var args = new ArrayList<>(List.of(tools.binary("core"), "--no-tun", "--bind-device=false", "--disable-upnp", "--private-mode=true",
                "--network-name=" + room.network(), "--rpc-portal=127.0.0.1:" + rpc, "--rpc-portal-whitelist=127.0.0.1/32",
                "--hostname=" + (room.host() ? "Server-" : "Client-") + UUID.randomUUID().toString().substring(0, 6),
                "--tcp-whitelist=" + port, "--udp-whitelist=" + port));
        // A loopback-only discovery service is also useful for testing without contacting STUN servers.
        boolean local = nodes.peers().stream().allMatch(p -> LOOPBACK.equals(URI.create(p).getHost()));
        if (local) args.addAll(List.of("--stun-servers", "--stun-servers-v6", "--listeners=tcp://127.0.0.1:0"));
        else args.addAll(List.of("--listeners", "tcp://0.0.0.0:0", "udp://0.0.0.0:0"));
        if (room.host()) args.add("--ipv4=" + SERVER);
        else {
            args.add("--dhcp");
            args.add("--port-forward");
            for (String ip : List.of(LOOPBACK, "[::1]")) {
                for (String protocol : List.of("tcp", "udp"))
                    args.add(protocol + "://" + ip + ":" + client + "/" + SERVER + ":" + room.port());
            }
        }
        if (latency) args.add("--latency-first");
        args.add("--peers");
        args.addAll(nodes.peers());
        var builder = new ProcessBuilder(args).redirectErrorStream(true);
        builder.environment().keySet().removeIf(key -> key.startsWith("ET_"));
        builder.environment().put("ET_NETWORK_SECRET", room.secret());
        return builder;
    }

    /** Retain only a diagnosis, never peer data, process arguments or the network secret. */
    static final class Diagnostics {
        private volatile boolean handshake, dns, refused, timeout;

        void read(Process process) {
            try (var input = process.inputReader(StandardCharsets.UTF_8)) {
                String line;
                while ((line = input.readLine()) != null) accept(line);
            } catch (IOException ignored) { /* Process terminated. */ }
        }

        void accept(String line) {
            String value = line.toLowerCase(Locale.ROOT);
            if (value.contains("handshake") && (value.contains("timeout") || value.contains("error")
                    || value.contains("closed"))) handshake = true;
            if (value.contains("dns lookup") || value.contains("failed to lookup")) dns = true;
            if (value.contains("connectionrefused") || value.contains("connection refused")) refused = true;
            if (value.contains("connect timeout") || value.contains("timed out")) timeout = true;
        }

        String cause() {
            if (handshake) return "节点握手超时或被断开";
            if (refused) return "节点拒绝连接";
            if (dns) return "节点域名解析失败";
            if (timeout) return "连接节点超时";
            return "未连接到可用节点";
        }
    }

    private static void monitor(EasyTier tools, LinkRoom room, LinkNodes nodes, int rpc, int client,
                                Process core, Diagnostics diagnostics, Consumer<LinkProgress> progress, Consumer<Status> update)
            throws IOException, InterruptedException {
        long lastReady = System.nanoTime();
        boolean connected = false;
        String invite = room.host() ? room.invite(nodes.id()) : "";
        try (var socket = new DatagramSocket(0, InetAddress.getByName(LOOPBACK))) {
            while (true) {
                Thread.sleep(connected ? 1250 : 500);
                if (!core.isAlive()) throw new IOException("联机模块异常退出，退出码 " + core.exitValue() + "。请检查端口和系统权限。");
                Status state = null;
                try {
                    state = parse(query(tools, rpc), room.host(), invite, client);
                } catch (RuntimeException | IOException ignored) {
                    // RPC may still be starting. Never log raw peer output or the invitation.
                }
                if (state == null || state.ping() < 0) {
                    int elapsed = (int) TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - lastReady);
                    boolean waitingForHost = !room.host() && state != null && state.nodeConnected();
                    if (elapsed >= 30) {
                        if (state == null) throw new IOException("联机模块未响应，请检查本机 CLI 和 RPC 端口。");
                        if (waitingForHost) throw new IOException("已连接节点，但未找到房主。请确认房间仍开启、邀请码正确且双方有共同节点。");
                        throw new IOException(diagnostics.cause() + "（已尝试 " + nodes.peers().size()
                                + " 个节点）。请检查网络，或在「设置 → 联机」中更换节点。");
                    }
                    if (connected) update.accept(new Status(invite, client, 0, -1, false, "", "", waitingForHost));
                    else progress.accept(LinkProgress.waiting(state == null ? "正在等待联机模块……"
                            : waitingForHost ? "正在连接到房主……" : "正在连接到节点……", elapsed));
                    continue;
                }
                lastReady = System.nanoTime();
                connected = true;
                update.accept(state);
                if (!room.host()) {
                    byte[] data = ("[MOTD]PCL 联机房间[/MOTD][AD]" + client + "[/AD]").getBytes(StandardCharsets.UTF_8);
                    try { socket.send(new DatagramPacket(data, data.length, InetAddress.getByName(LOOPBACK), 4445)); }
                    catch (IOException ignored) { /* The local address can also be copied manually. */ }
                }
            }
        }
    }

    private static String query(EasyTier tools, int rpc) throws IOException, InterruptedException {
        var cli = new ProcessBuilder(tools.binary("cli"), "-o", "json", "-p", LOOPBACK + ":" + rpc, "peer")
                .redirectError(ProcessBuilder.Redirect.DISCARD).start();
        try (var stream = cli.getInputStream()) {
            var output = new ByteArrayOutputStream();
            var reader = Thread.startVirtualThread(() -> {
                try { stream.transferTo(output); } catch (IOException ignored) {}
            });
            if (!cli.waitFor(3, TimeUnit.SECONDS) || cli.exitValue() != 0) throw new IOException("CLI 调用失败");
            reader.join();
            return output.toString(StandardCharsets.UTF_8);
        } finally { cli.destroyForcibly(); }
    }

    static Status parse(String json, boolean host, String invite, int port) {
        int players = 1;
        double best = -1;
        boolean relay = false, nodeConnected = false;
        String nat = "", remote = "";
        for (var element : JsonParser.parseString(json).getAsJsonArray()) {
            var peer = element.getAsJsonObject();
            String cost = peer.get("cost").getAsString();
            String type = peer.has("nat_type") ? peer.get("nat_type").getAsString() : "";
            if (cost.equals("Local")) { nat = type; continue; }
            nodeConnected = true;
            boolean server = SERVER.equals(peer.get("ipv4").getAsString());
            if (server || peer.get("hostname").getAsString().startsWith("Client-")) players++;
            if (!host && !server) continue;
            double ping;
            try { ping = Double.parseDouble(peer.get("lat_ms").getAsString()); }
            catch (NumberFormatException e) { continue; }
            if (Double.isFinite(ping) && ping >= 0 && (best < 0 || ping < best)) {
                best = ping;
                remote = type;
                relay = cost.toLowerCase(Locale.ROOT).contains("relay");
            }
        }
        return new Status(invite, port, players, best, relay, nat, remote, nodeConnected);
    }
}
