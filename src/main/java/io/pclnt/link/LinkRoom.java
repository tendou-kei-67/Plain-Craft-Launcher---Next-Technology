package io.pclnt.link;

import java.net.URI;
import java.security.SecureRandom;
import java.util.*;
import java.util.regex.Pattern;

/** PCL 2 invitation v2. The network secret must not appear in logs. */
public record LinkRoom(boolean host, String network, String secret, int port, int discovery) {
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Pattern CODE = Pattern.compile("P([0-9A-F]{4})-[A-Z0-9]{5}-([A-Z0-9]{5})(?:-(0[12])([0-9A-F]{3}))?");
    private static final Pattern WRAPPED = Pattern.compile("[【\\[]([^】\\]]{17,23})[】\\]]");

    public static LinkRoom create(int port) {
        checkPort(port);
        return new LinkRoom(true, "P%04X-%s".formatted(port, randomCode()), randomCode(), port, -1);
    }

    private static String randomCode() {
        var code = new StringBuilder();
        for (int i = 0; i < 5; i++) code.append("0123456789ABCDEFGH1JKLMN0PQRSTUVWXYZ".charAt(RANDOM.nextInt(36)));
        return code.toString();
    }

    public static LinkRoom join(String input) {
        String code = input.strip();
        var wrapped = WRAPPED.matcher(code);
        if (wrapped.find()) code = wrapped.group(1);
        code = code.toUpperCase(Locale.ROOT).replace('O', '0').replace('I', '1');
        var match = CODE.matcher(code);
        if (!match.matches()) throw new IllegalArgumentException("请输入有效的 PCL 邀请码。");
        int port = Integer.parseInt(match.group(1), 16);
        checkPort(port);
        return new LinkRoom(false, code.substring(0, 11), match.group(2), port,
                match.group(4) == null ? 94 : Integer.parseInt(match.group(4), 16));
    }

    private static void checkPort(int port) {
        if (port < 1024 || port > 65535) throw new IllegalArgumentException("端口号应在 1024 到 65535 之间。");
    }

    public String invite(int node) {
        return "%s-%s-02%03X".formatted(network, secret, node);
    }

    @Override public String toString() { return host ? "房主" : "加入者"; }

    public static List<String> customPeers(String input) {
        if (input.isBlank()) return List.of();
        var peers = new LinkedHashSet<String>();
        for (String item : input.split("[,，]")) {
            if (item.isBlank()) continue;
            URI uri = URI.create(item.strip());
            if (uri.getPort() == -1 && ("ws".equals(uri.getScheme()) || "wss".equals(uri.getScheme()))
                    && uri.getHost() != null && uri.getUserInfo() == null && uri.getQuery() == null
                    && uri.getFragment() == null && (uri.getPath().isEmpty() || uri.getPath().equals("/"))) {
                uri = URI.create(uri.getScheme() + "://" + uri.getHost() + (uri.getScheme().equals("wss") ? ":443" : ":80"));
            }
            if (uri.getScheme() == null || uri.getHost() == null || uri.getUserInfo() != null || uri.getPort() < 1 || uri.getPort() > 65535
                    || !Set.of("tcp", "udp", "ws", "wss", "wg", "quic").contains(uri.getScheme())
                    || uri.getQuery() != null || uri.getFragment() != null || !uri.getPath().isEmpty()) {
                throw new IllegalArgumentException("请检查自定义节点地址，格式为 tcp://主机:端口。");
            }
            peers.add(uri.toString());
        }
        if (peers.isEmpty()) throw new IllegalArgumentException("自定义节点为空。");
        return List.copyOf(peers);
    }
}
