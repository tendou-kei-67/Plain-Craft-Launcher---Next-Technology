package io.pclnt.minecraft;

import com.google.gson.*;
import java.io.IOException;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.*;
import java.util.regex.Pattern;

/** Server distributions are offered only after resolving an artifact for the chosen game. */
public final class ServerCatalog {
    static final String AGENT = "PCL-NT/0.0.1 (https://github.com/tendou-kei-67/Plain-Craft-Launcher---Next-Technology)";
    private static final String FABRIC = "https://meta.fabricmc.net/v2/versions/";
    private final HttpClient client;
    private final DownloadPreferences preferences;
    public ServerCatalog(HttpClient client, DownloadPreferences preferences) {
        this.client = client;
        this.preferences = preferences;
    }

    public enum Kind {
        VANILLA("原版","Grass"), FABRIC("Fabric","Fabric"), FORGE("Forge","Anvil"),
        NEO("NeoForge","NeoForge"), PAPER("Paper","Paper"), PURPUR("Purpur","Purpur"),
        FOLIA("Folia","Folia"), BDS("基岩版 BDS","Cobblestone");
        public final String title, icon;
        Kind(String title,String icon) { this.title=title; this.icon=icon; }
    }
    public record Game(String id, VanillaCatalog.Version javaVersion, URI bedrock) {}
    public record Core(Kind kind,String version,String build,URI url,String hash,long size) {
        public boolean installer() { return kind==Kind.FORGE || kind==Kind.NEO; }
        @Override public String toString() { return kind.title+(build.isEmpty()?"":"  "+build); }
    }
    private JsonElement json(String url) throws IOException,InterruptedException {
        var req=preferences.configure(HttpRequest.newBuilder(URI.create(url))).timeout(Duration.ofSeconds(22))
                .header("User-Agent",AGENT).build();
        var response=client.send(req,HttpResponse.BodyHandlers.ofString());
        if(response.statusCode()==404) return JsonNull.INSTANCE;
        if(response.statusCode()!=200) throw new IOException("HTTP "+response.statusCode());
        return JsonParser.parseString(response.body());
    }
    public List<Game> games(boolean bedrock) throws IOException,InterruptedException {
        if(!bedrock) return VanillaCatalog.load(client,preferences).versions().stream()
                .filter(v->v.id().matches("[0-9A-Za-z][0-9A-Za-z._-]*"))
                .sorted(Comparator.comparing(v->v.category()!=VanillaCatalog.Category.RELEASE))
                .map(v->new Game(v.id(),v,null)).toList();
        String os=com.sun.jna.Platform.isWindows()?"win":com.sun.jna.Platform.isLinux()?"linux":"";
        if(os.isEmpty() || !Set.of("amd64","x86_64").contains(System.getProperty("os.arch")))
            throw new IOException("官方基岩版服务端需要 Windows 或 Linux x64");
        var links=json("https://net-secondary.web.minecraft-services.net/api/v1.0/download/links")
                .getAsJsonObject().getAsJsonObject("result").getAsJsonArray("links");
        var pattern=Pattern.compile("https://www[.]minecraft[.]net/bedrockdedicatedserver/bin-"+os+
                "(-preview)?/bedrock-server-([0-9.]+)[.]zip");
        var result=new ArrayList<Game>();
        for(var entry:links){
            String url=entry.getAsJsonObject().get("downloadUrl").getAsString();
            var match=pattern.matcher(url);
            if(match.matches())result.add(new Game(match.group(2)+(match.group(1)==null?"":" 预览版"),null,URI.create(url)));
        }
        if(result.isEmpty())throw new IOException("未找到当前系统对应的基岩版服务端");
        return result;
    }
    private static String number(String s) throws IOException {
        if(!s.matches("[0-9][0-9A-Za-z._+-]*"))throw new IOException("构建版本号异常");
        return s;
    }
    public Core resolve(Kind kind,Game game) throws IOException,InterruptedException {
        String id=game.id;
        if(game.bedrock!=null)return kind==Kind.BDS?new Core(kind,id,"",game.bedrock,"",-1):null;
        if(kind==Kind.BDS)return null;
        if(kind==Kind.VANILLA){
            var version=game.javaVersion;
            return DownloadMirrors.read(client,version.metadata(),DownloadMirrors.sources(version.metadata(),preferences.versions()),preferences,body->{
                var digest=java.util.HexFormat.of().formatHex(sha1(body));
                if(!version.sha1().equalsIgnoreCase(digest))throw new IOException("原版版本信息校验失败");
                var downloads=JsonParser.parseString(body).getAsJsonObject().getAsJsonObject("downloads");
                if(downloads==null || !downloads.has("server"))return null;
                var server=downloads.getAsJsonObject("server");
                return new Core(kind,id,"",URI.create(server.get("url").getAsString()),server.get("sha1").getAsString(),server.get("size").getAsLong());
            });
        }
        if(kind==Kind.FABRIC){
            var list=json(FABRIC+"loader/"+id+"?limit=5");
            if(list.isJsonNull()||list.getAsJsonArray().isEmpty())return null;
            var loaders=list.getAsJsonArray().asList().stream().map(v->v.getAsJsonObject().getAsJsonObject("loader")).toList();
            String loader=number(loaders.stream().filter(v->v.get("stable").getAsBoolean()).findFirst().orElse(loaders.getFirst()).get("version").getAsString());
            String installer=number(json(FABRIC+"installer").getAsJsonArray().asList().stream().map(JsonElement::getAsJsonObject)
                    .filter(v->v.get("stable").getAsBoolean()).findFirst().orElseThrow().get("version").getAsString());
            return new Core(kind,id,loader,URI.create(FABRIC+"loader/"+id+"/"+loader+"/"+installer+"/server/jar"),"",-1);
        }
        if(!id.matches("[0-9]+\\.[0-9]+(?:\\.[0-9]+)?"))return null;
        if(kind==Kind.FORGE || kind==Kind.NEO){
            if(kind==Kind.NEO && id.matches("1\\.(?:[0-9]|1[0-9])(?:\\..*)?|1\\.20"))return null;
            var distribution=kind==Kind.FORGE?ForgeInstaller.Distribution.FORGE:ForgeInstaller.Distribution.NEOFORGE;
            var releases=ForgeInstaller.listReleases(client,distribution,id);
            if(releases.isEmpty())return null;
            var release=releases.stream().filter(r->!r.version().contains("beta")).findFirst().orElse(releases.getFirst());
            String coordinate=number(release.coordinate());
            String artifact=kind==Kind.FORGE || id.equals("1.20.1")?"forge":"neoforge";
            return new Core(kind,id,release.version(),URI.create(ForgeInstaller.repository(distribution,id)+coordinate+"/"+artifact+"-"+coordinate+"-installer.jar"),"",-1);
        }
        if(kind==Kind.PURPUR){
            String base="https://api.purpurmc.org/v2/purpur/"+id+"/";
            var response=json(base+"latest");
            if(response.isJsonNull())return null;
            var info=response.getAsJsonObject();
            if(!info.has("result") || !info.get("result").getAsString().equals("SUCCESS"))return null;
            String build=number(info.get("build").getAsString());
            return new Core(kind,id,build,URI.create(base+build+"/download"),info.get("md5").getAsString(),-1);
        }
        var builds=json("https://fill.papermc.io/v3/projects/"+kind.name().toLowerCase(Locale.ROOT)+"/versions/"+id+"/builds");
        if(builds.isJsonNull())return null;
        for(var item:builds.getAsJsonArray()){
            var build=item.getAsJsonObject();
            if(!"STABLE".equals(build.get("channel").getAsString()))continue;
            var file=build.getAsJsonObject("downloads").getAsJsonObject("server:default");
            if(file==null)continue;
            var uri=URI.create(file.get("url").getAsString());
            if(!"fill-data.papermc.io".equals(uri.getHost()))throw new IOException("Paper 下载地址异常");
            return new Core(kind,id,number(build.get("id").getAsString()),uri,
                    file.getAsJsonObject("checksums").get("sha256").getAsString(),file.get("size").getAsLong());
        }
        return null;
    }
    private static byte[] sha1(String body){
        try{return java.security.MessageDigest.getInstance("SHA-1").digest(body.getBytes(java.nio.charset.StandardCharsets.UTF_8));}
        catch(java.security.NoSuchAlgorithmException impossible){throw new AssertionError(impossible);}
    }
}
