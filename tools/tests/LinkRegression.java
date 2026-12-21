package io.pclnt.link;

import java.net.*;
import java.nio.file.Path;
import java.util.concurrent.*;

public class LinkRegression {
    public static void main(String[] args) throws Exception {
        LinkRoom room = LinkRoom.create(25565);
        var joined = LinkRoom.join("邀请码【" + room.invite(94).toLowerCase() + "】");
        require(joined.port() == room.port() && joined.secret().equals(room.secret()) && joined.discovery() == 94);
        require(LinkRoom.join(room.invite(0).substring(0,17)).discovery() == 94);
        for (String code : new String[]{"", "P0000-ABCDE-ABCDE", "P1234-ABCDE-ABCDE-03000", "P1234-ABCDE-ABCDE-02000 --test"}) {
            try { LinkRoom.join(code); throw new AssertionError(); } catch (IllegalArgumentException expected) {}
        }
        String nodes = """
                {"data":{"items":[
                {"id":55,"address":"tcp://node.example:11010","is_active":true,"is_approved":true,"tags":["国内","MC中继"],"allow_relay":false,"usage_percentage":5,"health_percentage_24h":99},
                {"id":94,"address":"tcp://other.example:1111","is_active":true,"is_approved":true,"allow_relay":false}
                ]}}
                """;
        var selected = LinkNodes.choose(room, nodes);
        require(selected.id() == 55 && selected.peers().getFirst().equals("tcp://node.example:11010"));
        require(LinkNodes.choose(joined, nodes).id() == 94);
        var automatic = LinkNodes.resolve(LinkRoom.join(room.invite(0)), "");
        require(automatic.peers().size() >= 2 && automatic.peers().stream().anyMatch(p -> p.startsWith("https://")));
        require(selected.peers().containsAll(automatic.peers()));
        require(LinkNodes.resolve(room, "wss://node.example").peers().equals(java.util.List.of("wss://node.example:443")));
        var diagnostic = new LinkSession.Diagnostics();
        diagnostic.accept("wait handshake error: connection closed");
        require(diagnostic.cause().contains("握手"));
        var discoveryOnly = LinkSession.parse("""
                [{"cost":"Local","nat_type":"Unknown"},
                 {"cost":"p2p","hostname":"PublicServer","ipv4":"","lat_ms":"42.6"}]
                """, false, "", 1234);
        require(discoveryOnly.nodeConnected() && discoveryOnly.ping() < 0 && discoveryOnly.players() == 1);
        System.out.println("Invitation and discovery tests passed");
        downloadCounters();
        if (args.length == 0) return;
        Path cache = Path.of(args[0]).toAbsolutePath();
        long before = roomDirectories(cache);
        try (var tools = new EasyTier(cache); var endpoint = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
             var broadcast = new DatagramSocket(4445, InetAddress.getByName("127.0.0.1"))) {
            tools.prepare(System.out::println);
            int port;
            try (var listener = new ServerSocket(0)) { port = listener.getLocalPort(); }
            var discovery = new ProcessBuilder(tools.binary("core"), "--no-tun", "--disable-upnp",
                    "--stun-servers", "--stun-servers-v6", "--listeners=tcp://127.0.0.1:" + port, "--rpc-portal=0")
                    .redirectError(ProcessBuilder.Redirect.DISCARD).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
            try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
                try {
                    String peer = "tcp://127.0.0.1:" + port;
                    var host = start(workers, cache, LinkRoom.create(endpoint.getLocalPort()), peer);
                    var client = start(workers, cache, LinkRoom.join(host.invite()), peer);
                    require(client.players() == 2);
                    broadcast.setSoTimeout(5000);
                    var packet = new DatagramPacket(new byte[512], 512);
                    broadcast.receive(packet);
                    require(new String(packet.getData(), 0, packet.getLength(), java.nio.charset.StandardCharsets.UTF_8)
                            .endsWith("[AD]" + client.clientPort() + "[/AD]"));
                    System.out.println("LAN advertisement passed");
                    endpoint.setSoTimeout(7000);
                    try (var game = new Socket("127.0.0.1", client.clientPort())) {
                        game.setSoTimeout(7000);
                        game.getOutputStream().write(53);
                        try (var server = endpoint.accept()) {
                            server.setSoTimeout(7000);
                            require(server.getInputStream().read() == 53);
                            server.getOutputStream().write(77);
                            require(game.getInputStream().read() == 77);
                        }
                    }
                    System.out.println("EasyTier local TCP roundtrip passed");
                } finally {
                    workers.shutdownNow();
                    discovery.destroyForcibly().waitFor();
                }
            }
        }
        require(roomDirectories(cache) == before);
        System.out.println("Cleanup passed");
    }

    static void downloadCounters() throws Exception {
        var file = java.nio.file.Files.createTempFile(Path.of("target"), "link-progress-", ".part");
        try {
            for (long size : new long[]{50000L, -1L}) {
                var reports = new java.util.ArrayList<LinkProgress>();
                var download = new LinkProgress.Download(java.net.http.HttpResponse.BodySubscribers.ofFile(file),
                        size, reports::add);
                download.onSubscribe(new java.util.concurrent.Flow.Subscription() {
                    public void request(long n) {}
                    public void cancel() {}
                });
                Thread.sleep(275);
                download.onNext(java.util.List.of(java.nio.ByteBuffer.allocate(20000), java.nio.ByteBuffer.allocate(5000)));
                download.onNext(java.util.List.of(java.nio.ByteBuffer.allocate(25000)));
                download.onComplete();
                require(download.getBody().toCompletableFuture().get().equals(file));
                require(reports.getFirst().received() == 0 && reports.get(1).received() == 25000);
                require(reports.get(1).bytesPerSecond() > 0 && reports.getLast().received() == 50000);
                require(reports.getLast().total() == size && java.nio.file.Files.size(file) == 50000);
            }
        } finally { java.nio.file.Files.deleteIfExists(file); }
        System.out.println("Download counters passed");
    }

    static long roomDirectories(Path cache) throws Exception {
        try (var files = java.nio.file.Files.list(cache)) {
            return files.filter(f -> f.getFileName().toString().startsWith("room-")).count();
        }
    }

    static LinkSession.Status start(ExecutorService workers, Path cache, LinkRoom room, String node) throws Exception {
        var result = new CompletableFuture<LinkSession.Status>();
        workers.submit(() -> {
            try { LinkSession.run(cache, room, node, !room.host(), System.out::println, result::complete); }
            catch (Exception e) { result.completeExceptionally(e); }
        });
        var status = result.get(36, TimeUnit.SECONDS);
        System.out.println(room + " " + status);
        return status;
    }

    static void require(boolean condition) { if (!condition) throw new AssertionError(); }
}
