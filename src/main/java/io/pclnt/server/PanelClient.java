package io.pclnt.server;

import com.google.gson.Gson;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.net.*;
import java.net.http.*;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.util.*;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Communicates only with the specific PCL-NT endpoint supplied by the user. */
public final class PanelClient implements AutoCloseable {
    public record Peer(URI uri, String fingerprint, X509Certificate certificate) {}
    private final HttpClient client;
    private final URI base;
    private volatile String token;

    public static URI endpoint(String host, int port) {
        host = host.strip().replaceFirst("(?i)^https://", "").replaceFirst("/$", "");
        if (host.isBlank() || port < 1 || port > 65535 || !host.matches("[a-zA-Z0-9.\\-:\\[\\]]+"))
            throw new IllegalArgumentException("请输入主机名或 IP，并单独填写端口");
        try {
            var uri = new URI("https", null, host, port, "/", null, null);
            if (uri.getHost() == null || uri.getPort() != port) throw new URISyntaxException(host, "地址无效");
            return uri;
        } catch (URISyntaxException e) { throw new IllegalArgumentException("请分别输入主机地址和端口"); }
    }

    public static Peer probe(URI uri) throws Exception {
        var cert = PanelTls.probe(uri.getHost(), uri.getPort());
        return new Peer(uri, PanelTls.fingerprint(cert), cert);
    }

    public PanelClient(Peer peer) throws Exception {
        base = peer.uri;
        client = HttpClient.newBuilder().sslContext(PanelTls.trust(peer.certificate))
                .connectTimeout(Duration.ofSeconds(7)).version(HttpClient.Version.HTTP_1_1)
                .followRedirects(HttpClient.Redirect.NEVER).build();
    }

    private String request(String path, String form) throws Exception {
        return new String(requestBytes(path, form), UTF_8);
    }

    private byte[] requestBytes(String path, String form) throws Exception {
        var req = HttpRequest.newBuilder(base.resolve("/api/" + path)).timeout(Duration.ofSeconds(14));
        if (token != null) req.header("Authorization", "Bearer " + token);
        if (form != null) req.header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form));
        var res = client.send(req.build(), HttpResponse.BodyHandlers.ofInputStream());
        try (var stream = res.body()) {
            if (res.statusCode() == 401) throw new IOException(token == null ? "管理员密码错误" : "会话已过期，请重新连接");
            if (res.statusCode() == 429) throw new IOException("登录尝试过于频繁，请稍后重试");
            if (res.statusCode() != 200) throw new IOException("远程请求失败（HTTP " + res.statusCode() + "）");
            var bytes = stream.readNBytes(1048577);
            if (bytes.length > 1048576) throw new IOException("远程列表过大");
            return bytes;
        }
    }

    public byte[] icon(String id) throws Exception {
        if (!id.matches("[a-f0-9-]{36}")) throw new IOException("服务器标识无效");
        var bytes = requestBytes("servers?icon=" + id, null);
        // Older hosts return their JSON list for any query on this route.
        return io.pclnt.minecraft.LocalServers.Server.validIcon(bytes) ? bytes : null;
    }

    public void login(String password) throws Exception {
        token = JsonParser.parseString(request("login", "password=" + URLEncoder.encode(password, UTF_8)))
                .getAsJsonObject().get("token").getAsString();
        if (!token.matches("[a-zA-Z0-9_-]{43}")) throw new IOException("远程会话无效");
    }

    public List<PanelHost.Item> list() throws Exception {
        var result = new Gson().fromJson(request("servers", null), PanelHost.Item[].class);
        if (result == null || result.length > 1000) throw new IOException("服务器列表无效");
        for (var item : result) {
            if (item == null || !item.id().matches("[a-f0-9-]{36}") || item.name().length() > 512
                    || item.type().length() > 128 || item.version().length() > 256 || item.state().length() > 32)
                throw new IOException("服务器数据无效");
        }
        return List.of(result);
    }

    public void action(String id, String action) throws Exception {
        request("action", "id=" + URLEncoder.encode(id, UTF_8) + "&action=" + URLEncoder.encode(action, UTF_8));
    }

    @Override public void close() {
        try { if (token != null) request("logout", ""); }
        catch (Exception ignored) { /* an unavailable host will expire the session */ }
        finally { token = null; client.shutdownNow(); }
    }
}
