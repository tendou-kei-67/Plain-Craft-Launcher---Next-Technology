package io.pclnt.minecraft;

import com.google.gson.*;
import java.io.*;
import java.net.*;
import java.net.http.*;
import java.nio.ByteBuffer;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.jar.*;
import javax.net.ssl.SSLSession;

public final class LiteLoaderRegression {
    static void check(boolean value, String message) { if (!value) throw new AssertionError(message); }
    public static void main(String[] args) throws Exception {
        var index = JsonParser.parseString(Files.readString(Path.of(args[0],"versions.json"))).getAsJsonObject();
        var release = LiteLoaderInstaller.parse(index,"1.12.2").getFirst();
        var legacy = LiteLoaderInstaller.parse(index,"1.7.10").getFirst();
        check(release.preview() && !legacy.preview() && legacy.artifact().getPath().endsWith("/1.7.10/liteloader-1.7.10.jar"), "Release/legacy artifact parsing");
        check(DownloadMirrors.sources(URI.create("https://dl.liteloader.com/versions/versions.json")).getFirst().toString()
                .equals("https://bmclapi2.bangbang93.com/maven/com/mumfrey/liteloader/versions.json"), "LiteLoader metadata mirror");
        byte[] bytes = Files.readAllBytes(Path.of(args[0],"liteloader-1.12.2-SNAPSHOT.jar"));
        Path root = Files.createTempDirectory(Path.of("target"),"liteloader-regression-").toAbsolutePath();
        try (var http = new Fixture(bytes)) {
            var vanilla = new VanillaInstaller(http,root);
            var installer = new LiteLoaderInstaller(http,vanilla);
            check(installer.releases("1.20.1").isEmpty() && http.requests == 0, "Unsupported game requested LiteLoader metadata");
            var base = vanilla.instance("1.12.2");
            VanillaInstaller.publishVersion(base,JsonParser.parseString("{\"id\":\"1.12.2\",\"libraries\":[]}").getAsJsonObject());
            jar(VanillaInstaller.clientJar(base));
            for (var item : release.libraries()) jar(root.resolve("libraries").resolve(VanillaInstaller.mavenPath(VanillaInstaller.string(item.getAsJsonObject(),"name"))));
            http.hash = VanillaInstaller.fileHash(root.resolve("libraries/org/ow2/asm/asm-all/5.2/asm-all-5.2.jar"),"SHA-1");
            var installed = installer.installOn("1.12.2",base,release,ignored -> true,"",(done,total) -> {});
            check(vanilla.installed().contains(installed) && vanilla.describe(installed).loaders().contains("LiteLoader"), "LiteLoader instance not recognized");
            var profile = VanillaInstaller.readJson(VanillaInstaller.versionJson(installed));
            var libraries = profile.getAsJsonArray("libraries");
            var artifact = libraries.get(libraries.size()-1).getAsJsonObject().getAsJsonObject("downloads").getAsJsonObject("artifact");
            Path target = vanilla.libraryPath(artifact);
            check(VanillaInstaller.fileHash(target,"MD5").equalsIgnoreCase(release.md5()) && artifact.has("sha1") && artifact.get("size").getAsLong() == bytes.length,
                    "Downloaded LiteLoader did not retain verified checksum metadata");
            int count = http.requests;
            installer.installOn("1.12.2",base,release,ignored -> true,"",(done,total) -> {});
            check(count == http.requests, "Verified LiteLoader cache downloaded again");
            Files.writeString(target,"corrupt");
            vanilla.repair(installed,(done,total) -> {});
            check(Arrays.equals(Files.readAllBytes(target),bytes), "SHA-1 repair failed");
            String original = Files.readString(VanillaInstaller.versionJson(installed));
            Files.writeString(target,"keep-on-failure"); http.bytes = "wrong body".getBytes();
            try {
                installer.installOn("1.12.2",base,release,ignored -> true,"",(done,total) -> {});
                throw new AssertionError("Invalid MD5 accepted");
            } catch (IOException expected) { }
            check(Files.readString(target).equals("keep-on-failure") && Files.readString(VanillaInstaller.versionJson(installed)).equals(original),
                    "Failed download replaced existing files or profile");
            try (var paths = Files.walk(root)) { check(paths.noneMatch(path -> path.toString().endsWith(".part")), "Temporary download leaked"); }
        }
        System.out.println("LiteLoader index/legacy alias, mirrors, MD5, SHA-1 repair, verified cache and failed-install preservation passed");
    }
    static void jar(Path path) throws IOException {
        Files.createDirectories(path.getParent());
        try (var out = new JarOutputStream(Files.newOutputStream(path))) { out.putNextEntry(new JarEntry("fixture.txt")); out.write(1); out.closeEntry(); }
    }
    static final class Fixture extends RegressionHttpClient {
        byte[] bytes; String hash; int requests;
        Fixture(byte[] bytes) { this.bytes = bytes; }
        @Override public <T> CompletableFuture<HttpResponse<T>> sendAsync(HttpRequest request, HttpResponse.BodyHandler<T> handler) {
            boolean checksum = request.uri().getPath().endsWith(".sha1");
            if (!checksum) requests++;
            byte[] content = checksum ? hash.getBytes(java.nio.charset.StandardCharsets.UTF_8) : bytes;
            var headers = HttpHeaders.of(Map.of("Content-Length",List.of(Integer.toString(content.length))),(a,b) -> true);
            var subscriber = handler.apply(new HttpResponse.ResponseInfo() {
                public int statusCode() { return 200; }
                public HttpHeaders headers() { return headers; }
                public Version version() { return Version.HTTP_1_1; }
            });
            subscriber.onSubscribe(new java.util.concurrent.Flow.Subscription() { public void request(long n) {} public void cancel() {} });
            subscriber.onNext(List.of(ByteBuffer.wrap(content))); subscriber.onComplete();
            return subscriber.getBody().toCompletableFuture().thenApply(body -> new HttpResponse<T>() {
                public int statusCode() { return 200; }
                public HttpRequest request() { return request; }
                public Optional<HttpResponse<T>> previousResponse() { return Optional.empty(); }
                public HttpHeaders headers() { return headers; }
                public T body() { return body; }
                public Optional<SSLSession> sslSession() { return Optional.empty(); }
                public URI uri() { return request.uri(); }
                public Version version() { return Version.HTTP_1_1; }
            });
        }
    }
}
