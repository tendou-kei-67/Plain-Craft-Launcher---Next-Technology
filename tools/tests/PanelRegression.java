package io.pclnt.server;

import java.net.*;
import java.net.http.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;
import static java.nio.charset.StandardCharsets.UTF_8;

public class PanelRegression {
    private static void check(boolean ok,String message) { if (!ok) throw new AssertionError(message); }

    public static void main(String[] args) throws Exception {
        Path dir=Files.createTempDirectory(Path.of("target"),"panel-local-").toAbsolutePath();
        if (args.length==2) {
            var runtime=Files.createDirectories(dir.resolve("runtime"));
            PhpRuntime.unpack(Path.of(args[0]),args[1],runtime);
            check(PhpRuntime.ensure(dir,System.out::println).startsWith(runtime),"PHP discovery");
        }
        String id=UUID.randomUUID().toString();
        String password="临时口令+"+UUID.randomUUID();
        String secret=PanelHost.passwordHash(password);
        var live=new AtomicBoolean();
        var managed=new AtomicBoolean();
        var controls=new PanelHost.Controls(){
            public String manage(String key,Map<String,String> args){
                if(!key.equals(id)||args.containsKey("password"))throw new AssertionError();
                managed.set(true);return "操作已完成";
            }
            public List<PanelHost.Item> list() {
                return List.of(new PanelHost.Item(id,"测试<实例>","Paper","1.21.4",25565,live.get()?"运行中":"未开启","mc.example.org"));
            }
            public byte[] icon(String key) throws Exception {
                return key.equals(id) ? new io.pclnt.minecraft.LocalServers.Server(dir,"Paper","","",25565,"").iconPng() : null;
            }
            public boolean action(String key,String action) { return key.equals(id) && live.compareAndSet(action.equals("stop"),action.equals("start")); }
            public List<String> tail(String key){return List.of("测试输出 <message>");}
        };
        int port;
        try(var host=new PanelHost(dir,new InetSocketAddress("127.0.0.1",0),secret,controls,System.out::println)) {
            port=host.port();
            var base=PanelClient.endpoint("127.0.0.1",host.port());
            var peer=PanelClient.probe(base);
            check(host.fingerprint().equals(peer.fingerprint()),"fingerprint");
            try(var client=new PanelClient(peer)) {
                client.login(password);
                check(client.list().size()==1,"client list");
                check(java.util.Arrays.equals(client.icon(id),controls.icon(id)),"remote launcher icon");
                client.action(id,"start");
                check(live.get() && client.list().getFirst().state().equals("运行中"),"start");
                client.action(id,"stop");
                check(!live.get(),"stop");
            }
            System.out.println("Verified PHP, certificate and PCL-NT client");
            var cookies=new CookieManager(null,CookiePolicy.ACCEPT_ALL);
            try(var web=HttpClient.newBuilder().sslContext(PanelTls.trust(peer.certificate())).cookieHandler(cookies).build()) {
                var plain=URI.create("http://127.0.0.1:"+host.port()+"/");
                for(String suffix:List.of("","?server="+id)) {
                    var upgrade=web.send(HttpRequest.newBuilder(plain.resolve("/"+suffix)).GET().build(),HttpResponse.BodyHandlers.ofString());
                    check(upgrade.statusCode()==302 && upgrade.headers().firstValue("Location").orElse("").equals(base+suffix),"HTTPS redirect");
                    check(upgrade.body().isEmpty() && upgrade.headers().firstValue("Set-Cookie").isEmpty(),"no plaintext login");
                    var page=web.send(HttpRequest.newBuilder(URI.create(upgrade.headers().firstValue("Location").orElseThrow())).GET().build(),HttpResponse.BodyHandlers.ofString());
                    check(page.statusCode()==200 && page.body().contains("管理员登录"),"redirect opens login form");
                }
                var forbidden=web.send(HttpRequest.newBuilder(plain.resolve("/api/action")).POST(HttpRequest.BodyPublishers.noBody()).build(),HttpResponse.BodyHandlers.discarding());
                check(forbidden.statusCode()==400 && forbidden.headers().firstValue("Location").isEmpty(),"never forward plaintext actions");
                System.out.println("HTTP to HTTPS on the same port, direct links and plaintext rejection OK");
                for(String agent:List.of("MSIE 8.0","Android Mobile","Desktop")){
                    var page=web.send(HttpRequest.newBuilder(base).header("User-Agent",agent).GET().build(),HttpResponse.BodyHandlers.ofString());
                    String mode=agent.startsWith("MSIE")?"legacy":agent.startsWith("Android")?"phone":"desktop";
                    check(page.statusCode()==200 && page.body().contains("class=\""+mode+"\"") && !page.body().contains("Paper"),"PHP "+mode+" "+page.statusCode());
                }
                for(String agent:List.of("MSIE 8.0","Mozilla/5.0 (Windows NT 6.1; Trident/7.0; rv:11.0) like Gecko","Unknown")){
                    var page=web.send(HttpRequest.newBuilder(base).header("User-Agent",agent).build(),HttpResponse.BodyHandlers.ofString());
                    check(page.statusCode()==200 && page.body().contains("data-ui=\"classic\"")
                            && page.body().contains("/Duke-A.png") && page.body().contains("/Duke-A.ico")
                            && !page.body().contains("/panel.js") && !page.body().contains("/panel.css"),"classic login "+agent);
                }
                for(String agent:List.of("Mozilla/5.0 Chrome/132.0.0.0 Safari/537.36 Edg/132.0","Mozilla/5.0 Firefox/120.0",
                        "Mozilla/5.0 (iPhone) Version/17.6 Mobile/15E148 Safari/604.1")){
                    var page=web.send(HttpRequest.newBuilder(base).header("User-Agent",agent).build(),HttpResponse.BodyHandlers.ofString());
                    check(page.statusCode()==200 && page.body().contains("data-ui=\"modern\"")
                            && page.body().contains("<h1>PCL-NT远程服务端控制台</h1>") && page.body().contains("<dialog ")
                            && page.body().contains("/pcl-icon-48.png") && page.body().contains("/panel.css")
                            && page.body().contains("内置 · 夏日菠萝") && page.body().contains("内置 · 雪地孤树")
                            && !page.body().contains("Paper") && !page.body().contains("Duke-A"),"modern login "+agent);
                    var nonce=Pattern.compile("<script nonce=\"([^\"]+)\" src=\"/panel.js\"").matcher(page.body());
                    check(nonce.find() && page.headers().firstValue("Content-Security-Policy").orElseThrow()
                            .contains("'nonce-"+nonce.group(1)+"'"),"modern page scripts");
                }
                for(String asset:List.of("panel.css","panel.js","detail.js","library.js","detail.css",
                        "snow-cabin.png","pineapple.png","snow-tree.png","Duke-A.png","Duke-A.ico","pcl-icon-48.png","favicon.ico")){
                    var request=HttpRequest.newBuilder(base.resolve("/"+asset));
                    var res=web.send(request.build(),HttpResponse.BodyHandlers.ofByteArray());
                    check(res.statusCode()==200 && res.body().length>100 && res.headers().firstValue("Set-Cookie").isEmpty(),"public "+asset);
                    if(asset.endsWith(".png"))check(res.headers().firstValue("Content-Type").orElseThrow().equals("image/png")
                            && java.nio.ByteBuffer.wrap(res.body()).getLong()==0x89504e470d0a1a0aL,"built-in PNG wallpaper");
                    if(asset.equals("Duke-A.ico"))check(res.body()[2]==1 && res.body()[6]==32 && res.body()[22]==40,"classic ICO");
                    var cached=web.send(request.header("If-None-Match",res.headers().firstValue("ETag").orElseThrow()).build(),
                            HttpResponse.BodyHandlers.discarding());
                    check(cached.statusCode()==304,"asset revalidation "+asset);
                }
                check(web.send(HttpRequest.newBuilder(base.resolve("/panel.php")).build(),HttpResponse.BodyHandlers.discarding())
                        .statusCode()==404,"no PHP source route");
                System.out.println("Verified classic and modern pages and bundled web assets");
                var deep = base.resolve("/?server="+id);
                var icon = HttpRequest.newBuilder(base.resolve("/?icon="+id)).GET().build();
                check(web.send(icon,HttpResponse.BodyHandlers.discarding()).statusCode()==401,"private icon");
                var prompt=web.send(HttpRequest.newBuilder(deep).GET().build(),HttpResponse.BodyHandlers.ofString());
                check(prompt.body().contains("action=\"/?server="+id+"\"") && !prompt.body().contains("测试输出"),"private deep link");
                check(prompt.headers().firstValue("Referrer-Policy").orElse("").equals("same-origin"),"browser must preserve form Origin");
                var origin = base.getScheme()+"://"+base.getRawAuthority();
                var form = HttpRequest.BodyPublishers.ofString("action=login&password="+URLEncoder.encode(password,UTF_8));
                for (var other : List.of("null","https://example.invalid", "http://"+base.getRawAuthority())) {
                    var rejected=web.send(HttpRequest.newBuilder(deep).header("Origin",other).POST(form).build(),HttpResponse.BodyHandlers.discarding());
                    check(rejected.statusCode()==403 && rejected.headers().firstValue("Set-Cookie").isEmpty(),"reject foreign origin");
                }
                var login=web.send(HttpRequest.newBuilder(deep).header("Origin",origin).POST(form).build(),HttpResponse.BodyHandlers.ofString());
                check(login.statusCode()==303 && login.headers().firstValue("Location").orElse("").equals("/?server="+id),"login");
                var home=web.send(HttpRequest.newBuilder(base).GET().build(),HttpResponse.BodyHandlers.ofString());
                check(home.body().contains("测试&lt;实例&gt;"),"logged in");
                check(login.headers().firstValue("Set-Cookie").orElseThrow().contains("; Secure"),"secure HTTPS cookie");
                check(!host.httpAllowed(),"default HTTPS only");
                host.allowHttp(true);
                var httpGet=HttpRequest.newBuilder(plain).header("User-Agent","MSIE 8.0").GET().build();
                var first=web.send(httpGet,HttpResponse.BodyHandlers.ofString());
                check(first.statusCode()==200&&first.body().contains("管理员登录")&&first.body().contains("class=\"legacy\""),"legacy HTTP login page");
                check(web.send(HttpRequest.newBuilder(plain.resolve("/api/login")).POST(form).build(),
                        HttpResponse.BodyHandlers.discarding()).statusCode()==403,"API stays HTTPS only");
                check(web.send(HttpRequest.newBuilder(plain).header("Origin",origin).POST(form).build(),
                        HttpResponse.BodyHandlers.discarding()).statusCode()==403,"reject mismatched protocol");
                var httpOrigin="http://"+plain.getRawAuthority();
                var httpLogin=web.send(HttpRequest.newBuilder(plain).header("Origin",httpOrigin).POST(form).build(),
                        HttpResponse.BodyHandlers.discarding());
                String header=httpLogin.headers().firstValue("Set-Cookie").orElseThrow();
                check(httpLogin.statusCode()==303 && header.startsWith("PCLHTTPSESSION=")&&!header.contains("; Secure")
                        &&header.contains("HttpOnly"),"HTTP session");
                var httpHome=web.send(httpGet,HttpResponse.BodyHandlers.ofString());
                var httpCsrf=Pattern.compile("name=\"csrf\" value=\"([^\"]+)\"").matcher(httpHome.body());
                check(httpHome.body().contains("Paper")&&httpCsrf.find(),"HTTP logged in");
                var httpAction=HttpRequest.newBuilder(plain).header("Origin",httpOrigin).POST(HttpRequest.BodyPublishers.ofString(
                        "action=start&id="+id+"&csrf="+httpCsrf.group(1))).build();
                check(web.send(httpAction,HttpResponse.BodyHandlers.discarding()).statusCode()==303&&live.get(),"HTTP action");
                live.set(false);
                check(web.send(HttpRequest.newBuilder(base).GET().build(),HttpResponse.BodyHandlers.ofString()).body().contains("Paper"),"HTTPS still usable");
                host.allowHttp(false);
                check(web.send(httpGet,HttpResponse.BodyHandlers.discarding()).statusCode()==302,"disable HTTP immediately");
                host.allowHttp(true);
                check(web.send(httpGet,HttpResponse.BodyHandlers.ofString()).body().contains("管理员登录"),"old HTTP session revoked");
                host.allowHttp(false);
                System.out.println("Dual HTTP/HTTPS, isolated sessions, origin checks and revocation OK");
                check(home.body().contains("远程服务器列表") && home.body().contains("连接地址 mc.example.org:25565")
                        && home.body().contains("class=\"manage\" href=\"?server="+id+"\"")
                        && home.body().contains("src=\"?icon="+id+"\""),"server list");
                var image=web.send(icon,HttpResponse.BodyHandlers.ofByteArray());
                check(image.statusCode()==200 && image.headers().firstValue("Content-Type").orElse("").equals("image/png")
                        && javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(image.body()))!=null,"server icon");
                var csrf=Pattern.compile("name=\"csrf\" value=\"([^\"]+)\"").matcher(home.body());
                check(csrf.find(),"form token");
                var action=web.send(HttpRequest.newBuilder(base).header("Origin",origin).POST(HttpRequest.BodyPublishers.ofString("action=start&id="+id+"&csrf="+csrf.group(1))).build(),HttpResponse.BodyHandlers.discarding());
                check(action.statusCode()==303 && live.get(),"web start");
                var logs=web.send(HttpRequest.newBuilder(base.resolve("/?server="+id)).GET().build(),HttpResponse.BodyHandlers.ofString());
                check(logs.body().contains("测试输出 &lt;message&gt;"),"console");
                var manage=base.resolve("/?server="+id+"&tab=players");
                var players=web.send(HttpRequest.newBuilder(manage).GET().build(),HttpResponse.BodyHandlers.ofString());
                check(players.body().contains("玩家列表") && !players.body().contains(password),"player page");
                String admin="action=manage&csrf="+csrf.group(1)+"&op=player&target=Alex&kind=kick&password=";
                var missing=web.send(HttpRequest.newBuilder(manage).POST(HttpRequest.BodyPublishers.ofString(admin.replace("&password=",""))).build(),HttpResponse.BodyHandlers.discarding());
                check(missing.statusCode()==403 && !managed.get(),"even loopback web management requires a password");
                var denied=web.send(HttpRequest.newBuilder(manage).POST(HttpRequest.BodyPublishers.ofString(admin+"wrong")).build(),HttpResponse.BodyHandlers.discarding());
                check(denied.statusCode()==403 && !managed.get(),"recheck administrator password");
                var accepted=web.send(HttpRequest.newBuilder(manage).POST(HttpRequest.BodyPublishers.ofString(admin+URLEncoder.encode(password,UTF_8))).build(),HttpResponse.BodyHandlers.discarding());
                check(accepted.statusCode()==303 && managed.get(),"administrator action");
                managed.set(false);
                var noConfirm=web.send(HttpRequest.newBuilder(manage).POST(HttpRequest.BodyPublishers.ofString(admin.replace("op=player","op=restore")+URLEncoder.encode(password,UTF_8))).build(),HttpResponse.BodyHandlers.discarding());
                check(noConfirm.statusCode()==400&&!managed.get(),"destructive action needs confirmation");
                var logout=web.send(HttpRequest.newBuilder(base).POST(HttpRequest.BodyPublishers.ofString("action=logout&csrf="+csrf.group(1))).build(),HttpResponse.BodyHandlers.discarding());
                check(logout.statusCode()==303,"logout");
                check(!web.send(HttpRequest.newBuilder(base).GET().build(),HttpResponse.BodyHandlers.ofString()).body().contains("Paper"),"after logout");
            }
        }
        try(var again=new ServerSocket()) {
            again.bind(new InetSocketAddress("127.0.0.1",port));
        }
        System.out.println("Local web login, desktop, IE8 markup, mobile, action, console, logout and port release OK");
    }
}
