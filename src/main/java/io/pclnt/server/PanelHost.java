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
        default Map<String,String> backgrounds(){return Map.of();}
        default byte[] background(String key)throws IOException{return null;}
        default Object inspect(String id,Map<String,String> args)throws Exception{throw new IOException("服务端不支持该操作");}
        default String upload(String id,Map<String,String> args,InputStream input)throws Exception{throw new IOException("服务端不支持上传");}
        List<Item> list() throws Exception;
        default byte[] icon(String id) throws Exception { return null; }
        boolean action(String id, String action) throws Exception;
        List<String> tail(String id);
        default Map<String,Object> view(String id,String tab)throws Exception{return Map.of();}
        default String manage(String id,Map<String,String> form)throws Exception{throw new IOException("服务器不支持此操作");}
    }

    private static final Gson JSON = new Gson();
    private static final long TTL = TimeUnit.MINUTES.toMillis(30);
    private record Session(String csrf, long expires, boolean api) {}
    private final Map<String, Session> sessions = new ConcurrentHashMap<>();
    private volatile HttpServer httpServer;
    private final Map<String,String> notices=new ConcurrentHashMap<>();
    private final Semaphore slots = new Semaphore(8);
    private final Semaphore auth = new Semaphore(2);
    private final Map<InetAddress, Integer> attempts = new HashMap<>();
    private long reset;
    private final HttpsServer server;
    private final PanelListener listener;
    private final ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();
    private final Path php, script;
    private final PanelAssets assets;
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

    public static boolean verify(String secret,String password)throws Exception{
        if(secret==null || password==null || password.length()>128)return false;
        var parts=secret.split("\\.");
        return parts.length==2 && MessageDigest.isEqual(parts[1].getBytes(UTF_8), derive(password, parts[0]).getBytes(UTF_8));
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
        assets = new PanelAssets();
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
            server.createContext("/", x -> handle(x, sessions));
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
    public boolean httpAllowed() { return httpServer != null; }

    public synchronized void allowHttp(boolean allow) throws IOException {
        if (closed) throw new IOException("远程访问已关闭");
        if (allow == httpAllowed()) return;
        if (allow) {
            // A fresh session store for each opt-in, never shared with HTTPS or API clients.
            var browserSessions = new ConcurrentHashMap<String, Session>();
            var backend = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 32);
            backend.createContext("/", x -> handle(x, browserSessions));
            backend.setExecutor(workers);
            backend.start();
            httpServer = backend;
            listener.httpBackend(backend.getAddress());
        } else {
            stopHttp();
        }
    }

    private void stopHttp() {
        listener.httpBackend(null);
        if (httpServer != null) httpServer.stop(0);
        httpServer = null;
    }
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
        return query != null && query.matches("server=[0-9a-f-]{36}(&tab=(overview|manage|players|backup|settings))?") ? "/?" + query : "/";
    }

    private static void redirect(HttpExchange x) throws IOException {
        x.getResponseHeaders().set("Location", panelPath(x));
        x.sendResponseHeaders(303, -1);
    }

    private static String cookiePrefix(HttpExchange x) {
        return x instanceof HttpsExchange ? "PCLSESSION=" : "PCLHTTPSESSION=";
    }

    private static String cookie(HttpExchange x) {
        String cookies = x.getRequestHeaders().getFirst("Cookie");
        String prefix = cookiePrefix(x);
        if (cookies != null) for (var item : cookies.split(";")) {
            if (item.strip().startsWith(prefix)) return item.strip().substring(prefix.length());
        }
        return "";
    }

    private void handle(HttpExchange x, Map<String,Session> store) throws IOException {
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
                if (!assets.serve(x)) route(x,peer,store);
            } catch (Exception e) {
                if (x.getResponseCode() == -1) reject(x, 500, "控制台请求失败，请稍后重试");
                System.getLogger(getClass().getName()).log(System.Logger.Level.WARNING, "控制台请求失败 " + e.getClass().getSimpleName());
            } finally { slots.release(); }
        }
    }

    private void route(HttpExchange x, InetAddress peer, Map<String,Session> sessions) throws Exception {
        String path = x.getRequestURI().getRawPath();
        boolean api = path.startsWith("/api/");
        if (api && !(x instanceof HttpsExchange)) {
            reject(x,403,"启动器远程接口仅支持 HTTPS"); return;
        }
        boolean post = "POST".equals(x.getRequestMethod());
        if (!Set.of("/", "/api/login", "/api/servers", "/api/action", "/api/logout").contains(path)) {
            reject(x, 404, "页面不存在"); return;
        }
        if ((!post && !"GET".equals(x.getRequestMethod())) || api && post == path.equals("/api/servers")) {
            reject(x, 405, "请求方法不支持"); return;
        }
        var form = new HashMap<String,String>();
        boolean upload=post && !api && "application/x-pcl-upload".equals(x.getRequestHeaders().getFirst("Content-Type"));
        if (post) {
            int max=api||panelPath(x).equals("/")?4096:131072;
            if (!api) {
                String origin = x.getRequestHeaders().getFirst("Origin");
                if (origin != null && !origin.equalsIgnoreCase(scheme(x) + x.getRequestHeaders().getFirst("Host"))) {
                    reject(x, 403, "来源不匹配，请重新打开启动器中复制的控制台地址后再提交。"); return;
                }
            }
            // Uploads prefix the stream with a small form, authenticated before processing any files.
            int length=upload?new DataInputStream(x.getRequestBody()).readInt():max+1;
            if(upload&&(length<=0||length>4096)){reject(x,400,"无效上传参数");return;}
            byte[] bytes = x.getRequestBody().readNBytes(length);
            if (bytes.length > max || upload && bytes.length!=length) { reject(x, 413, "请求过大"); return; }
            try {
                for (String part : new String(bytes, UTF_8).split("&")) {
                    String[] pair = part.split("=", 2);
                    if (pair.length == 2) form.put(pair[0], URLDecoder.decode(pair[1], UTF_8));
                }
            } catch (IllegalArgumentException e) { reject(x, 400, "无效表单"); return; }
        }
        String action = form.getOrDefault("action", "");
        if(upload && (!action.equals("manage")||!"upload".equals(form.get("op")))) {reject(x,400,"无效上传操作");return;}
        boolean asynchronous=!api && post && "1".equals(x.getRequestHeaders().getFirst("X-PCL-Panel"));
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
                valid=verify(secret,password);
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
        if (!api && !post && ("backupIcon=1".equals(query)||"face=Steve".equals(query)||"face=Alex".equals(query))){
            if(session==null || session.api){reject(x,401,"请重新登录");return;}
            boolean skin=query.startsWith("face=");
            String file=skin?"skins/"+query.substring(5)+".png":"reference-icons/default-server.png";
            try(var in=PanelHost.class.getResourceAsStream("/io/pclnt/ui/"+file)){
                if(in==null){reject(x,404,"图标不可用");return;}
                byte[] png=in.readAllBytes();
                if(skin){
                    var img=javax.imageio.ImageIO.read(new ByteArrayInputStream(png));
                    var out=new ByteArrayOutputStream();
                    javax.imageio.ImageIO.write(img.getSubimage(8,8,8,8),"png",out);png=out.toByteArray();
                }
                x.getResponseHeaders().set("Content-Type","image/png");
                x.sendResponseHeaders(200,png.length);
                x.getResponseBody().write(png);
            }
            return;
        }
        if (!post && query != null && query.startsWith("icon=")) {
            if (session == null || session.api != api) { reject(x,401,"请重新登录"); return; }
            byte[] png = query.matches("icon=[a-f0-9-]{36}") ? controls.icon(query.substring(5)) : null;
            if (png == null) { reject(x,404,"未找到服务器图标"); return; }
            x.getResponseHeaders().set("Content-Type","image/png");
            x.sendResponseHeaders(200,png.length);
            x.getResponseBody().write(png);
            return;
        }
        if(!api && !post && query!=null && query.startsWith("background=")){
            if(session==null || session.api){reject(x,401,"请重新登录");return;}
            var image=controls.background(query.substring(11));
            if(image==null){reject(x,404,"背景不可用");return;}
            x.getResponseHeaders().set("Content-Type","image/jpeg");
            x.sendResponseHeaders(200,image.length);
            x.getResponseBody().write(image);
            return;
        }
        if (session == null || session.api != api) {
            if(asynchronous){reject(x,401,"请重新登录");return;}
            if (api) reject(x, 401, "请重新登录");
            else render(x, null, post ? "登录已过期，请重新登录。" : "", 200);
            return;
        }
        sessions.replace(token, session, new Session(session.csrf, now + TTL, api));
        if (post) {
            if (!api && !session.csrf.equals(form.get("csrf"))) { reject(x, 403, "请刷新页面后重试"); return; }
            if(asynchronous && action.equals("inspect")){
                if(panelPath(x).equals("/")){reject(x,400,"无效实例");return;}
                try {
                    var result=controls.inspect(query.substring(7,43),Map.copyOf(form));
                    send(x,200,"application/json",JSON.toJson(result));
                }catch(IOException e){reject(x,400,Objects.toString(e.getMessage(),"读取失败"));}
                return;
            }
            if(!api && action.equals("manage")){
                if(closed || panelPath(x).equals("/")){reject(x,400,"无效实例");return;}
                String id=query.substring(7,43);
                if(!permit(peer)||!auth.tryAcquire()){reject(x,429,"请稍后再试");return;}
                boolean valid;
                try {valid=verify(secret,form.remove("password"));} finally {auth.release();}
                if(!valid){reject(x,403,"请返回并重新输入管理员密码");return;}
                if(Set.of("restore","removeBackup","trash","allowSwitch","forceStop","forceRestart","trashSelected","upload","installProject","applyUpdates").contains(form.getOrDefault("op",""))
                        && !"true".equals(form.get("confirm"))){reject(x,400,"请确认操作");return;}
                String message;
                try {message=upload?controls.upload(id,Map.copyOf(form),x.getRequestBody()):controls.manage(id,Map.copyOf(form));}
                catch(Exception e){
                    message=e instanceof IOException?"未完成："+e.getMessage():"操作未完成，请检查输入和服务器状态";
                    if(asynchronous){reject(x,400,message);return;}
                }
                if(asynchronous){send(x,200,"application/json",JSON.toJson(Map.of("message",message)));return;}
                notices.put(session.csrf,message);
                redirect(x);return;
            }
            if (path.equals("/api/logout") || !api && action.equals("logout")) {
                sessions.remove(token);
                if (!api) headersCookie(x, "");
            } else if (!Set.of("start", "stop").contains(action) || closed ||
                    !controls.action(form.getOrDefault("id", ""), action)) {
                reject(x, 409, "实例不存在或状态已变化，请刷新后再试"); return;
            }
            if (api || asynchronous) send(x, 200, "application/json", "{\"ok\":true}");
            else redirect(x);
        } else if (api) send(x, 200, "application/json", JSON.toJson(controls.list()));
        else render(x, session, "", 200);
    }

    private static String scheme(HttpExchange x) {
        return x instanceof HttpsExchange ? "https://" : "http://";
    }

    private void headersCookie(HttpExchange x, String token) {
        x.getResponseHeaders().add("Set-Cookie", cookiePrefix(x) + token + "; Path=/"
                + (x instanceof HttpsExchange ? "; Secure" : "") + "; HttpOnly; SameSite=Strict"
                + (token.isEmpty() ? "; Max-Age=0" : ""));
    }

    private void render(HttpExchange x, Session session, String error, int code) throws Exception {
        String selected = "";
        List<Item> items = session == null ? List.of() : controls.list();
        String query = x.getRequestURI().getRawQuery();
        String tab="overview";
        if (!panelPath(x).equals("/")) for (var item : items) if(query.substring(7,43).equals(item.id)){
            selected=item.id;
            if(query.contains("&tab="))tab=query.substring(query.indexOf("&tab=")+5);
        }
        String host = "";
        try {
            var uri = new URI(scheme(x) + x.getRequestHeaders().getFirst("Host"));
            host = Objects.toString(uri.getHost(),"");
        } catch (URISyntaxException ignored) {}
        var model = new HashMap<String,Object>(Map.of("csrf", session == null ? "" : session.csrf, "error", error, "servers", items, "path",panelPath(x),
                "host",host,"settingsIcon",settingsIcon,
                "selected", selected, "log", selected.isEmpty() ? List.of() : controls.tail(selected),
                "agent", Objects.toString(x.getRequestHeaders().getFirst("User-Agent"), "")));
        model.put("tab",tab);
        model.put("https", x instanceof HttpsExchange);
        if(!selected.isEmpty())model.put("symbols",assets.symbols);
        if(session!=null)model.put("backgrounds",controls.backgrounds());
        if(session!=null)model.put("notice",Objects.toString(notices.remove(session.csrf),""));
        if(!selected.isEmpty())try{model.put("view",controls.view(selected,tab));}
        catch(Exception e){model.put("notice","读取失败，请检查实例配置和目录权限");}
        String nonce=PanelTls.token();
        model.put("nonce",nonce);
        var headers=x.getResponseHeaders();
        headers.set("Vary", "User-Agent");
        headers.set("Content-Security-Policy", "default-src 'none'; img-src 'self' data:; style-src 'self' 'unsafe-inline'; "
                + "script-src 'nonce-"+nonce+"'; connect-src 'self'; form-action 'self'; base-uri 'none'; frame-ancestors 'none'");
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

    @Override public synchronized void close() {
        closed = true;
        listener.close();
        stopHttp();
        server.stop(0);
        sessions.clear();
        notices.clear();
        workers.shutdownNow();
        try { Files.deleteIfExists(script); } catch (IOException ignored) {}
    }
}
