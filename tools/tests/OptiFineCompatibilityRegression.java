package io.pclnt.minecraft;

import java.net.*;
import java.net.http.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import javax.net.ssl.SSLSession;

public final class OptiFineCompatibilityRegression {
    static void check(boolean value,String message) { if (!value) throw new AssertionError(message); }
    public static void main(String[] args) throws Exception {
        String html = Files.readString(Path.of(args[0],"optifine-downloads.html"));
        String mirror = Files.readString(Path.of(args[0],"optifine-versions.json"));
        try (var http = new Fixture(html,mirror)) {
            var opti = new OptiFineInstaller(http,new VanillaInstaller(http,Path.of("target/unused-opti-root")));
            var official = opti.releases("1.12.2").stream().filter(item -> item.file().equals("OptiFine_1.12.2_HD_U_G5.jar")).findFirst().orElseThrow();
            check("2847".equals(official.forgeVersion()),"Official Forge #revision not parsed");
            var forge = new ForgeInstaller.Release(ForgeInstaller.Distribution.FORGE,"14.23.5.2847","1.12.2-14.23.5.2847");
            check(official.supports(forge),"Expected Forge revision rejected");
            check(!official.supports(new ForgeInstaller.Release(ForgeInstaller.Distribution.FORGE,"14.23.5.2864","1.12.2-14.23.5.2864")),"Different Forge revision accepted");
            http.html = "<html></html>";
            var mirrored = opti.releases("1.12.2").stream().filter(item -> item.file().equals(official.file())).findFirst().orElseThrow();
            check(mirrored.forgeVersion().equals(official.forgeVersion()),"Mirror and official compatibility differ");
            var unrestricted = new OptiFineInstaller.Release(official.file(),official.version(),false,"");
            check(unrestricted.supports(forge),"Blank Forge requirement should be unrestricted");
            var unavailable = new OptiFineInstaller.Release(official.file(),official.version(),false,null);
            check(!unavailable.supports(forge),"N/A should not be compatible");
            check(OptiFineInstaller.forgeVersion("N/A") == null && OptiFineInstaller.forgeVersion("Forge 47.2.18").equals("47.2.18")
                    && OptiFineInstaller.forgeVersion("Forge #2847").equals("2847") && OptiFineInstaller.forgeVersion(" &nbsp; ").isEmpty(),"Compatibility field normalization");
            check(!unrestricted.supports(new ForgeInstaller.Release(ForgeInstaller.Distribution.FORGE,"14.23.5.2847","1.7.10-14.23.5.2847")),"Different Minecraft version accepted");
            check(!new OptiFineInstaller.Release("OptiFine_1.14.3_HD_U_F1.jar","HD U F1",false,"").supportsForge(),"Original Forge 1.13 through 1.14.3 exclusion lost");
        }
        System.out.println("Real OptiFine official/mirror Forge #revision, exact version, unrestricted/N-A semantics and Minecraft compatibility passed");
    }
    static final class Fixture extends RegressionHttpClient {
        String html; final String mirror;
        Fixture(String html,String mirror) { this.html = html; this.mirror = mirror; }
        @Override public <T> HttpResponse<T> send(HttpRequest request,HttpResponse.BodyHandler<T> handler) { return response(request,html); }
        @Override public <T> CompletableFuture<HttpResponse<T>> sendAsync(HttpRequest request,HttpResponse.BodyHandler<T> handler) {
            return CompletableFuture.completedFuture(response(request,mirror));
        }
        @SuppressWarnings("unchecked") static <T> HttpResponse<T> response(HttpRequest request,String value) {
            return new HttpResponse<T>() {
                public int statusCode(){return 200;} public HttpRequest request(){return request;}
                public Optional<HttpResponse<T>> previousResponse(){return Optional.empty();}
                public HttpHeaders headers(){return HttpHeaders.of(Map.of(),(a,b) -> true);}
                public T body(){return (T)value;} public Optional<SSLSession> sslSession(){return Optional.empty();}
                public URI uri(){return request.uri();} public Version version(){return Version.HTTP_1_1;}
            };
        }
    }
}
