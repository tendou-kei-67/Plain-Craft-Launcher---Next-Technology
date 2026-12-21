package io.pclnt.link;

import com.google.gson.*;
import java.io.IOException;
import java.net.*;
import java.net.http.*;
import java.time.Duration;
import java.util.*;

record LinkNodes(int id, List<String> peers) {
    // Keep the original address for older clients. As in PCL-CE, EasyTier itself
    // resolves the HTTPS connector to the current WSS peer over port 443.
    private static final List<String> SHARED = List.of("https://etnode.zkitefly.eu.org/node2",
            "tcp://public.easytier.cn:11010", "tcp://public2.easytier.cn:54321");
    private static final URI DIRECTORY = URI.create("https://uptime.easytier.cn/api/nodes?page=1&per_page=1000");
    private record Node(int id, String address, boolean relay, double score) {}

    static LinkNodes resolve(LinkRoom room, String custom) throws IOException, InterruptedException {
        var configured = LinkRoom.customPeers(custom);
        if (!configured.isEmpty()) return new LinkNodes(0, configured);
        if (room.discovery() == 0) return new LinkNodes(0, SHARED);
        try (var http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build()) {
            var request = HttpRequest.newBuilder(DIRECTORY).timeout(Duration.ofSeconds(5)).build();
            var response = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) throw new IOException("节点目录暂不可用。");
            return choose(room, response.body());
        } catch (IOException | RuntimeException failure) {
            System.getLogger(LinkNodes.class.getName()).log(System.Logger.Level.INFO,
                    "联机目录不可用，改用共享节点（" + failure.getClass().getSimpleName() + "）");
            var backup = new LinkedHashSet<>(SHARED);
            if (room.discovery() == 94) backup.add("tcp://mc1.easytier.cn:55558");
            return new LinkNodes(room.host() ? 0 : room.discovery(), List.copyOf(backup));
        }
    }

    static LinkNodes choose(LinkRoom room, String json) throws IOException {
        var nodes = new ArrayList<Node>();
        var items = JsonParser.parseString(json).getAsJsonObject().getAsJsonObject("data").getAsJsonArray("items");
        for (var item : items) {
            try {
                var n = item.getAsJsonObject();
                int id = n.get("id").getAsInt();
                if (id < 1 || id > 4095 || !n.get("is_active").getAsBoolean() || !n.get("is_approved").getAsBoolean()) continue;
                var address = n.get("address").getAsString();
                if (!LinkRoom.customPeers(address).equals(List.of(address))) continue;
                var uri = URI.create(address);
                String host = uri.getHost().toLowerCase(Locale.ROOT);
                if (host.equals("localhost") || host.endsWith(".localhost") || host.endsWith(".local")
                        || host.contains(":") || host.matches("[0-9.]+") && local(host)) continue;
                boolean relay = n.get("allow_relay").getAsBoolean();
                if (id == room.discovery()) {
                    nodes.add(new Node(id, address, relay, 0));
                    continue;
                }
                var tags = n.getAsJsonArray("tags");
                if (!tags.contains(new JsonPrimitive("国内")) || !tags.contains(new JsonPrimitive("MC中继"))) continue;
                double load = n.get("usage_percentage").getAsDouble();
                if (load > 0) nodes.add(new Node(id, address, relay, load * (110 - n.get("health_percentage_24h").getAsDouble())));
            } catch (RuntimeException | UnknownHostException ignored) {
                // A malformed directory entry must not invalidate the other nodes.
            }
        }
        nodes.sort(Comparator.comparingDouble(Node::score));
        var chosen = nodes.stream().filter(n -> room.host() ? !n.relay : n.id == room.discovery())
                .findFirst().orElseThrow(() -> new IOException("没有可用的发现节点。"));
        var addresses = new LinkedHashSet<String>();
        addresses.add(chosen.address);
        // Hosts and clients need common connectors even when only one can access the directory.
        addresses.addAll(SHARED);
        if (!room.host()) nodes.stream().filter(Node::relay).limit(2).forEach(n -> addresses.add(n.address));
        return new LinkNodes(chosen.id, List.copyOf(addresses));
    }

    private static boolean local(String literal) throws UnknownHostException {
        var ip = InetAddress.getByName(literal);
        return ip.isAnyLocalAddress() || ip.isLoopbackAddress() || ip.isSiteLocalAddress()
                || ip.isLinkLocalAddress() || ip.isMulticastAddress();
    }
}
