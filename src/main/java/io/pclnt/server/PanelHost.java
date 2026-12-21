package io.pclnt.server;

import com.google.gson.Gson;
import com.sun.net.httpserver.*;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;
import static java.nio.charset.StandardCharsets.UTF_8;

/** HTTPS gateway. PHP is run in CLI mode and receives only the display model, never the admin password. */
public final class PanelHost implements AutoCloseable {
    public record Item(String id, String name, String type, String version, int port, String state, String address) {
        public Item(String id,String name,String type,String version,int port,String state) {
            this(id,name,type,version,port,state,"");
        }
    }
    public interface Controls {
        List<Item> list() throws Exception;
        default byte[] icon(String id) throws Exception { return null; }
        boolean action(String id, String action) throws Exception;
        List<String> tail(String id);
    }

    private static final Gson JSON = new Gson();
    private static final long TTL = TimeUnit.MINUTES.toMillis(30);
    private record Session(String csrf, long expires, boolean api) {}
    private final Map<String, Session> sessions = new ConcurrentHashMap<>();
    private final Semaphore slots = new Semaphore(8);
    private final Semaphore auth = new Semaphore(2);
    private final Map<InetAddress, Integer> attempts = new HashMap<>();
    private long reset;
    private final HttpsServer server;
    private final PanelListener listener;
    private final ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();
    private final Path php, script;
    private final String settingsIcon;
    private final Controls controls;
    private final String secret;
    private final PanelTls.Identity tls;
    private volatile boolean closed;

    public static String passwordHash(String password) throws Exception {
        if (password.isBlank() || password.length() < 8 || password.length() > 128)
            throw new IOException("管理员密码需为 8 至 128 个字符");
        String salt = PanelTls.token();
        return salt + "." + derive(password, salt);
    }

    private static String derive(String password, String salt) throws Exception {
        var spec = new PBEKeySpec(password.toCharArray(), salt.getBytes(UTF_8), 600000, 256);
        try {
            return Base64.getEncoder().encodeToString(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded());
        } finally { spec.clearPassword(); }
    }

    public PanelHost(Path data, InetSocketAddress listen, String secret, Controls controls, Consumer<String> status) throws Exception {
        if (secret == null || !secret.matches("[A-Za-z0-9_-]{43}\\.[A-Za-z0-9+/]{43}=")) throw new IOException("请重新设置管理员密码");
        this.secret = secret;
        this.controls = controls;
        Files.createDirectories(data);
        php = PhpRuntime.ensure(data, status);
        status.accept("正在准备 HTTPS 证书…");
        tls = PanelTls.identity(data);
        try (var in = PanelHost.class.getResourceAsStream("/io/pclnt/ui/reference-icons/lucide/settings.svg")) {
            settingsIcon = in == null ? "" : new String(in.readAllBytes(), UTF_8);
        }
        script = Files.createTempFile(data, "panel-", ".php");
        try (var in = PanelHost.class.getResourceAsStream("/io/pclnt/server/panel.php")) {
            if (in == null) throw new IOException("缺少远程控制台网页");
            Files.copy(in, script, StandardCopyOption.REPLACE_EXISTING);
            listener = new PanelListener(listen, workers);
        } catch (Exception e) {
            Files.deleteIfExists(script);
            throw e;
        }
        try {
            server = HttpsServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(),0),32);
            server.setHttpsConfigurator(new HttpsConfigurator(tls.context()) {
                public void configure(HttpsParameters p) {
                    var params = getSSLContext().getDefaultSSLParameters();
                    params.setProtocols(new String[]{"TLSv1.3", "TLSv1.2"});
                    p.setSSLParameters(params);
                }
            });
            server.createContext("/", this::handle);
            server.setExecutor(workers);
            server.start();
            listener.start(server.getAddress());
        } catch (Exception e) {
            listener.close();
            workers.shutdownNow();
            Files.deleteIfExists(script);
            throw e;
        }
    }

    public int port() { return listener.port(); }
    public String fingerprint() { return tls.fingerprint(); }
    public List<String> addresses() {
        return (tls.ips().isEmpty() ? List.of("127.0.0.1") : tls.ips()).stream()
                .map(ip -> "https://" + ip + ":" + port()).toList();
    }

    private synchronized boolean permit(InetAddress ip) {
        long now = System.currentTimeMillis();
        if (now >= reset) { attempts.clear(); reset = now + 60000; }
        return attempts.size() < 512 && attempts.merge(ip, 1, Integer::sum) <= 10;
    }

    private static void send(HttpExchange x, int code, String type, String body) throws IOException {
        x.getResponseHeaders().set("Content-Type", type + "; charset=UTF-8");
        var bytes = body.getBytes(UTF_8);
        x.sendResponseHeaders(code, bytes.length);
        x.getResponseBody().write(bytes);
    }

    private static void reject(HttpExchange x, int code, String text) throws IOException {
        send(x, code, "text/plain", text);
    }

    private static String panelPath(HttpExchange x) {
        String query = x.getRequestURI().getRawQuery();
        return query != null && query.matches("server=[0-9a-f-]{36}") ? "/?" + query : "/";
    }

    private static void redirect(HttpExchange x) throws IOException {
        x.getResponseHeaders().set("Location", panelPath(x));
        x.sendResponseHeaders(303, -1);
    }

    private static String cookie(HttpExchange x) {
        String cookies = x.getRequestHeaders().getFirst("Cookie");
        if (cookies != null) for (var item : cookies.split(";")) {
            if (item.strip().startsWith("PCLSESSION=")) return item.strip().substring(11);
        }
        return "";
    }

    private void handle(HttpExchange x) throws IOException {
        try (x) {
            var headers = x.getResponseHeaders();
            headers.set("Cache-Control", "no-store");
            headers.set("X-Content-Type-Options", "nosniff");
            headers.set("X-Frame-Options", "DENY");
            // no-referrer makes browsers send Origin: null even on the console's own form POSTs.
            headers.set("Referrer-Policy", "same-origin");
            headers.set("Content-Security-Policy", "default-src 'none'; img-src 'self'; style-src 'unsafe-inline'; form-action 'self'; base-uri 'none'; frame-ancestors 'none'");
            if (closed || !slots.tryAcquire()) { reject(x, 503, "服务繁忙"); return; }
            try {
                var peer = listener.peer(x.getRemoteAddress());
                if (peer == null) { reject(x,403,"请使用控制台地址访问"); return; }
                route(x,peer);
            } catch (Exception e) {
                if (x.getResponseCode() == -1) reject(x, 500, "控制台请求失败，请稍后重试");
                System.getLogger(getClass().getName()).log(System.Logger.Level.WARNING, "控制台请求失败 " + e.getClass().getSimpleName());
            } finally { slots.release(); }
        }
    }

    private void route(HttpExchange x, InetAddress peer) throws Exception {
        String path = x.getRequestURI().getRawPath();
        boolean api = path.startsWith("/api/");
        boolean post = "POST".equals(x.getRequestMethod());
        if (!Set.of("/", "/api/login", "/api/servers", "/api/action", "/api/logout").contains(path)) {
            reject(x, 404, "页面不存在"); return;
        }
        if ((!post && !"GET".equals(x.getRequestMethod())) || api && post == path.equals("/api/servers")) {
            reject(x, 405, "请求方法不支持"); return;
        }
        var form = new HashMap<String,String>();
        if (post) {
            byte[] bytes = x.getRequestBody().readNBytes(4097);
            if (bytes.length > 4096) { reject(x, 413, "请求过大"); return; }
            if (!api) {
                String origin = x.getRequestHeaders().getFirst("Origin");
                if (origin != null && !origin.equalsIgnoreCase("https://" + x.getRequestHeaders().getFirst("Host"))) {
                    reject(x, 403, "来源不匹配，请重新打开启动器中复制的控制台地址后再提交。"); return;
                }
            }
            try {
                for (String part : new String(bytes, UTF_8).split("&")) {
                    String[] pair = part.split("=", 2);
                    if (pair.length == 2) form.put(pair[0], URLDecoder.decode(pair[1], UTF_8));
                }
            } catch (IllegalArgumentException e) { reject(x, 400, "无效表单"); return; }
        }
        String action = form.getOrDefault("action", "");
        String bearer = x.getRequestHeaders().getFirst("Authorization");
        String token = api ? (bearer != null && bearer.startsWith("Bearer ") ? bearer.substring(7) : "") : cookie(x);
        long now = System.currentTimeMillis();
        sessions.values().removeIf(s -> s.expires <= now);
        if (post && (path.equals("/api/login") || !api && action.equals("login"))) {
            String password = form.getOrDefault("password", "");
            if (!permit(peer) || sessions.size() >= 128 || !auth.tryAcquire()) {
                reject(x, 429, "尝试过于频繁，请稍后重试"); return;
            }
            boolean valid;
            try {
                var parts = secret.split("\\.");
                valid = password.length() <= 128 && MessageDigest.isEqual(parts[1].getBytes(UTF_8), derive(password, parts[0]).getBytes(UTF_8));
            } finally { auth.release(); }
            if (!valid) {
                if (api) reject(x, 401, "管理员密码错误");
                else render(x, null, "管理员密码错误，请重试。", 401);
                return;
            }
            sessions.remove(token);
            String next = PanelTls.token();
            sessions.put(next, new Session(PanelTls.token(), now + TTL, api));
            if (api) send(x, 200, "application/json", JSON.toJson(Map.of("token", next)));
            else {
                headersCookie(x, next);
                redirect(x);
            }
            return;
        }
        var session = sessions.get(token);
        String query = x.getRequestURI().getRawQuery();
        if (!api && !post && query != null && query.startsWith("icon=")) {
            if (session == null || session.api) { reject(x,401,"请重新登录"); return; }
            byte[] png = query.matches("icon=[a-f0-9-]{36}") ? controls.icon(query.substring(5)) : null;
            if (png == null) { reject(x,404,"未找到服务器图标"); return; }
            x.getResponseHeaders().set("Content-Type","image/png");
            x.sendResponseHeaders(200,png.length);
            x.getResponseBody().write(png);
            return;
        }
        if (session == null || session.api != api) {
            if (api) reject(x, 401, "请重新登录");
            else render(x, null, post ? "登录已过期，请重新登录。" : "", 200);
            return;
        }
        sessions.replace(token, session, new Session(session.csrf, now + TTL, api));
        if (post) {
            if (!api && !session.csrf.equals(form.get("csrf"))) { reject(x, 403, "请刷新页面后重试"); return; }
            if (path.equals("/api/logout") || !api && action.equals("logout")) {
                sessions.remove(token);
                if (!api) headersCookie(x, "");
            } else if (!Set.of("start", "stop").contains(action) || closed ||
                    !controls.action(form.getOrDefault("id", ""), action)) {
                reject(x, 409, "实例不存在或状态已变化，请刷新后再试"); return;
            }
            if (api) send(x, 200, "application/json", "{\"ok\":true}");
            else redirect(x);
        } else if (api) send(x, 200, "application/json", JSON.toJson(controls.list()));
        else render(x, session, "", 200);
    }

    private void headersCookie(HttpExchange x, String token) {
        x.getResponseHeaders().add("Set-Cookie", "PCLSESSION=" + token + "; Path=/; Secure; HttpOnly; SameSite=Strict"
                + (token.isEmpty() ? "; Max-Age=0" : ""));
    }

    private void render(HttpExchange x, Session session, String error, int code) throws Exception {
        String selected = "";
        List<Item> items = session == null ? List.of() : controls.list();
        String query = x.getRequestURI().getRawQuery();
        if (query != null) for (var item : items) if (query.equals("server=" + item.id)) selected = item.id;
        String host = "";
        try {
            var uri = new URI("https://" + x.getRequestHeaders().getFirst("Host"));
            host = Objects.toString(uri.getHost(),"");
        } catch (URISyntaxException ignored) {}
        var model = Map.of("csrf", session == null ? "" : session.csrf, "error", error, "servers", items, "path",panelPath(x),
                "host",host,"settingsIcon",settingsIcon,
                "selected", selected, "log", selected.isEmpty() ? List.of() : controls.tail(selected),
                "agent", Objects.toString(x.getRequestHeaders().getFirst("User-Agent"), ""));
        var process = new ProcessBuilder(php.toString(), "-n", "-d", "display_errors=0", script.toString())
                .redirectError(ProcessBuilder.Redirect.DISCARD).start();
        // Limit both pipe I/O and execution time, including a PHP process stalled before reading stdin.
        var watchdog = Thread.startVirtualThread(() -> {
            try {
                if (!process.waitFor(10, TimeUnit.SECONDS)) process.destroyForcibly();
            } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        });
        try {
            try (var input = process.getOutputStream()) { input.write(JSON.toJson(model).getBytes(UTF_8)); }
            var page = process.getInputStream().readNBytes(4 * 1024 * 1024);
            if (page.length >= 4 * 1024 * 1024 || !process.waitFor(10, TimeUnit.SECONDS) || process.exitValue() != 0)
                throw new IOException("PHP 渲染失败");
            send(x, code, "text/html", new String(page, UTF_8));
        } finally {
            watchdog.interrupt();
            if (process.isAlive()) process.destroyForcibly();
        }
    }

    @Override public void close() {
        closed = true;
        listener.close();
        server.stop(0);
        sessions.clear();
        workers.shutdownNow();
        try { Files.deleteIfExists(script); } catch (IOException ignored) {}
    }
}
