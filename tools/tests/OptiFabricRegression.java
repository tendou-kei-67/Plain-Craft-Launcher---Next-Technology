package io.pclnt.minecraft;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.net.URI;
import java.net.http.*;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import javax.net.ssl.SSLSession;

import static io.pclnt.minecraft.VanillaInstaller.*;

public final class OptiFabricRegression {
    private static final String GAME = "1.20.1";
    private static final String BRIDGE = "optifabric-1.14.3.jar";
    private static final String FINE = "OptiFine_1.20.1_HD_U_I6.jar";
    private static final String FABRIC = "net.fabricmc:fabric-loader:0.16.14";
    private static final URI DOWNLOAD = URI.create("https://mediafilez.forgecdn.net/files/5025/647/" + BRIDGE);

    public static void main(String[] args) throws Exception {
        var sample = Path.of(args[0]).resolve(BRIDGE);
        check(OptiFabricInstaller.bridgeVersion(sample).equals("1.14.3"), "Official jar does not contain the expected mod");
        var sha1 = fileHash(sample, "SHA-1");
        try (var client = new RegressionHttpClient() {}) {
            var resources = resources(client, sha1, Files.size(sample));
            check(new OptiFabricInstaller(resources).releases("1.20.6").isEmpty(), "A newer game was queried");
            check(new OptiFabricInstaller(resources).releases("1.15.2").isEmpty(), "Origins was queried as OptiFabric");
            var releases = new OptiFabricInstaller(resources).releases(GAME);
            check(releases.size() == 2 && OptiFabricInstaller.version(releases.getFirst()).equals("1.14.3"),
                    "The newest compatible official file was not first");
            var root = Files.createTempDirectory(Path.of("target"), "optifabric-regression-");
            var installer = new VanillaInstaller(client, root);
            var stage = installer.stageInstance(root.resolve("stage"));
            var installed = installer.instance("ExistingFabric");
            var next = stage.instance("InstalledVariant");
            var files = Files.createDirectories(root.resolve("fixture-mods"));
            var fine = jar(files.resolve(FINE), "optifine/Installer.class", "fixture");
            var old = jar(files.resolve("optifabric-1.13.25.jar"), "fabric.mod.json", "{\"id\":\"optifabric\",\"version\":\"1.13.25\"}");
            var save = Files.createDirectories(installed.directory().resolve("saves/World")).resolve("level.dat");
            Files.writeString(save, "save");
            var userMod = Files.createDirectories(installed.directory().resolve("mods")).resolve("Other.jar");
            Files.writeString(userMod, "user file");
            InstanceMaintenance.publishFabricWithOptiFine(installer, installed, profile(installed.id()), true, List.of(fine, old));
            var candidate = profile(next.id());
            InstanceMaintenance.publishFabricWithOptiFine(stage, next, candidate, true, List.of(fine, sample));
            Files.writeString(clientJar(next), "new core");
            InstanceMaintenance.replaceCore(installer, installed, stage, next, true);
            var components = InstanceMaintenance.components(installer, installed);
            check(components.get("Fabric").equals("0.16.14") && components.get("OptiFine").equals("HD_U_I6")
                    && components.get("OptiFabric").equals(sha1), "Installed pair could not be restored");
            check(Files.notExists(userMod.resolveSibling(old.getFileName())) && Files.readString(userMod).equals("user file")
                    && Files.readString(save).equals("save"), "Replacement lost existing instance data or kept both bridges");
            try (var backups = Files.walk(installed.directory().resolve("PCLInstallBackups"))) {
                check(backups.anyMatch(path -> path.getFileName().equals(old.getFileName())), "Old bridge was not backed up");
            }
            // Simulate resetting without a CurseForge selection, then failing after the mod swap.
            var reset = stage.instance("ResetWithoutBridge");
            InstanceMaintenance.publishFabricWithOptiFine(stage, reset, profile(reset.id()), true, List.of(fine));
            Files.writeString(clientJar(reset), "reset core");
            InstanceMaintenance.replaceCore(installer, installed, stage, reset, true);
            check(InstanceMaintenance.components(installer, installed).get("OptiFabric").equals(sha1), "Reset discarded an unchanged bridge");
            var bad = stage.instance("FailingCore");
            InstanceMaintenance.publishFabricWithOptiFine(stage, bad, profile(bad.id()), true, List.of(fine, old));
            try {
                InstanceMaintenance.replaceCore(installer, installed, stage, bad, true);
                throw new AssertionError("Missing staged client unexpectedly installed");
            } catch (IOException expected) { }
            check(Files.readString(clientJar(installed)).equals("reset core")
                    && InstanceMaintenance.components(installer, installed).get("OptiFabric").equals(sha1), "Failed swap did not roll back");
        }
        System.out.println("PASS: OptiFabric pagination, compatibility, original JAR recognition, saved-world retention, reset and rollback");
    }

    public static CommunityResources resources(HttpClient client, String sha1, long length) {
        return new CommunityResources(client, "fixture", new RegressionHttpClient() {
            @Override public <T> HttpResponse<T> send(HttpRequest request, HttpResponse.BodyHandler<T> handler) {
                check(request.uri().getPath().equals("/v1/mods/322385/files") && request.uri().getQuery().contains("gameVersion=1.20.1"),
                        "Incorrect CurseForge project or game");
                check(request.headers().firstValue("x-api-key").orElseThrow().equals("fixture"), "API key not applied");
                boolean first = request.uri().getQuery().contains("index=0");
                String compatible = file(BRIDGE, "2024-01-12T12:00:00Z", GAME, DOWNLOAD.toString(), sha1, length);
                String older = file("optifabric-1.13.25.jar", "2023-07-13T12:00:00Z", GAME, DOWNLOAD.toString(), sha1, length);
                String otherGame = file("optifabric-2.0.jar", "2025-01-01T12:00:00Z", "1.21", DOWNLOAD.toString(), sha1, length);
                @SuppressWarnings("unchecked") T body = (T) (first
                        ? "{\"data\":[" + older + "],\"pagination\":{\"index\":0,\"resultCount\":1,\"totalCount\":3}}"
                        : "{\"data\":[" + compatible + "," + otherGame + "],\"pagination\":{\"index\":1,\"resultCount\":2,\"totalCount\":3}}");
                return answer(request, body);
            }
        });
    }

    private static String file(String name, String date, String game, String url, String hash, long length) {
        return """
                {"displayName":"%1$s","fileName":"%1$s","fileDate":"%2$s","gameVersions":["Fabric","%3$s"],
                 "downloadUrl":"%4$s","hashes":[{"value":"%5$s","algo":1}],"fileLength":%6$d,"releaseType":2}
                """.formatted(name, date, game, url, hash, length);
    }

    public static <T> HttpResponse<T> answer(HttpRequest request, T value) {
        return new HttpResponse<>() {
            public int statusCode() { return 200; }
            public HttpRequest request() { return request; }
            public Optional<HttpResponse<T>> previousResponse() { return Optional.empty(); }
            public HttpHeaders headers() { return HttpHeaders.of(Map.of(), (name, header) -> true); }
            public T body() { return value; }
            public Optional<SSLSession> sslSession() { return Optional.empty(); }
            public URI uri() { return request.uri(); }
            public HttpClient.Version version() { return HttpClient.Version.HTTP_1_1; }
        };
    }

    private static JsonObject profile(String id) {
        return JsonParser.parseString("""
                {"id":"%s","clientVersion":"1.20.1","type":"release","mainClass":"net.fabricmc.loader.impl.launch.knot.KnotClient",
                "libraries":[{"name":"%s"}]}
                """.formatted(id, FABRIC)).getAsJsonObject();
    }

    private static Path jar(Path file, String name, String content) throws IOException {
        try (var out = new ZipOutputStream(Files.newOutputStream(file))) {
            out.putNextEntry(new ZipEntry(name));
            out.write(content.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            out.closeEntry();
        }
        return file;
    }

    private static void check(boolean test, String message) { if (!test) throw new AssertionError(message); }
}
