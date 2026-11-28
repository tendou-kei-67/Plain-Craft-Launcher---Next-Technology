package io.pclnt.minecraft;

import com.google.gson.JsonParser;
import io.pclnt.minecraft.CommunityResources.File;
import io.pclnt.minecraft.CommunityResources.Project;
import io.pclnt.minecraft.CommunityResources.ReleaseType;
import io.pclnt.minecraft.CommunityResources.Source;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Flow;
import javax.net.ssl.SSLSession;

public final class ModDependenciesRegression {
    private static final String GAME = "1.20.1";
    private static final HttpHeaders HEADERS = HttpHeaders.of(Map.of(), (key, value) -> true);

    public static void main(String[] args) throws Exception {
        var work = Files.createTempDirectory(Path.of("target"), "mod-dependencies-").toAbsolutePath();
        try (var http = new Catalog()) {
            var service = new CommunityResources(http, "fixture-key", http);
            var installer = new VanillaInstaller(http, work);
            var instance = installer.instance("renamed");
            Files.createDirectories(instance.directory());
            Files.writeString(instance.directory().resolve("renamed.json"), """
                    {"id":"1.20.1","mainClass":"fixture.Game","type":"release",
                     "libraries":[{"name":"net.fabricmc:fabric-loader:0.16.0"}]}
                    """);
            var mods = Files.createDirectory(instance.directory().resolve("mods"));
            Files.write(mods.resolve("renamed-installed.jar"), bytes("installed.jar"));
            Files.write(mods.resolve("second.jar.disabled"), bytes("second.jar"));
            var main = file("main.jar", List.of("first", "installed", "missing"), "1.19.2", "forge");
            var target = mods.resolve(main.name());
            var plan = ModDependencies.resolve(service, project(Source.MODRINTH, "root"), main, target, installer, instance, id -> true);
            check(plan.downloads().stream().map(entry -> entry.file().name()).toList().equals(List.of("second.jar", "stable.jar")),
                    "Wrong version, release priority, installed hash match, or dependency order: " + plan);
            check(plan.missing().size() == 1 && plan.missing().getFirst().project().equals("missing"), "Unresolved dependency was lost");
            check(http.requests.stream().filter(path -> path.endsWith("/second/version")).count() == 1
                    && http.requests.stream().noneMatch(path -> path.endsWith("/root/version") || path.endsWith("/optional/version")),
                    "Cycle or optional project was resolved");

            http.failDownload = "main.jar";
            expectFailure(() -> ModDependencies.download(service, main, target, plan.downloads()));
            check(!Files.exists(mods.resolve("second.jar")) && !Files.exists(mods.resolve("stable.jar"))
                    && !Files.exists(target) && stagingEmpty(mods), "Failed transaction left a partial installation");
            http.failDownload = "";
            Files.writeString(mods.resolve("stable.jar"), "keep existing mod");
            expectFailure(() -> ModDependencies.download(service, main, target, plan.downloads()));
            check(Files.readString(mods.resolve("stable.jar")).equals("keep existing mod") && stagingEmpty(mods),
                    "Conflicting mods were overwritten");
            Files.delete(mods.resolve("stable.jar"));
            http.beforeMain = () -> Files.writeString(target, "published by another task");
            expectFailure(() -> ModDependencies.download(service, main, target, plan.downloads()));
            check(Files.readString(target).equals("published by another task") && !Files.exists(mods.resolve("second.jar"))
                    && !Files.exists(mods.resolve("stable.jar")) && stagingEmpty(mods), "Publication collision did not roll back");
            http.beforeMain = null;
            Files.delete(target);
            ModDependencies.download(service, main, target, plan.downloads());
            check(CommunityResources.sha1(target).equals(main.sha1()) && Files.isRegularFile(mods.resolve("second.jar"))
                    && Files.isRegularFile(mods.resolve("stable.jar")) && stagingEmpty(mods), "Mod bundle failed to publish");
            var retry = ModDependencies.resolve(service, project(Source.MODRINTH, "root"), main, target, installer, instance, id -> true);
            check(retry.downloads().isEmpty(), "Locally installed bundle was offered twice");

            var cf = file("cf.jar", List.of("42"), GAME, "fabric");
            var curse = ModDependencies.resolve(service, project(Source.CURSEFORGE, "10"), cf, mods.resolve("cf.jar"),
                    installer, instance, id -> true);
            check(curse.missing().isEmpty() && curse.downloads().size() == 1
                    && curse.downloads().getFirst().file().name().equals("curse-fabric.jar"), "CurseForge tags were not interpreted");
        }
        System.out.println("Modrinth and CurseForge dependencies, instance compatibility, recursion, installed hashes, and rollback passed");
    }

    private static boolean stagingEmpty(Path folder) throws IOException {
        try (var files = Files.list(folder)) {
            return files.noneMatch(path -> path.getFileName().toString().startsWith(".pcl-mods-"));
        }
    }

    private static Project project(Source source, String id) {
        return new Project(source, id, id, "", null, null, List.of(GAME), List.of(), 0, "", id);
    }

    private static File file(String name, List<String> dependencies, String game, String loader) throws Exception {
        return new File(name, name, URI.create("https://fixture.invalid/" + name), bytes(name).length,
                hash(name), List.of(game), List.of(loader), ReleaseType.RELEASE, name, dependencies);
    }

    private static byte[] bytes(String name) { return name.getBytes(StandardCharsets.UTF_8); }

    private static String hash(String name) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-1").digest(bytes(name)));
    }

    @FunctionalInterface private interface DownloadAction { void run() throws Exception; }

    private static void expectFailure(DownloadAction action) throws Exception {
        try {
            action.run();
        } catch (IOException expected) {
            return;
        }
        throw new AssertionError("Expected a checked download failure");
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    public static final class Catalog extends RegressionHttpClient {
        final List<String> requests = new ArrayList<>();
        private final boolean quickSearch;
        private final java.util.concurrent.atomic.AtomicInteger downloaded = new java.util.concurrent.atomic.AtomicInteger();
        String failDownload = "";
        DownloadAction beforeMain;

        public Catalog() { this(false); }

        public Catalog(boolean quickSearch) { this.quickSearch = quickSearch; }

        public int downloads() { return downloaded.get(); }

        @Override @SuppressWarnings("unchecked")
        public <T> CompletableFuture<HttpResponse<T>> sendAsync(HttpRequest request, HttpResponse.BodyHandler<T> handler) {
            String path = request.uri().getPath();
            requests.add(path);
            try {
                if (!request.uri().getHost().equals("fixture.invalid")) {
                    String body;
                    if (path.endsWith("/search")) {
                        body = quickSearch ? """
                                {"hits":[{"project_id":"first","slug":"first","title":"Quick Download Fixture",
                                 "project_type":"mod","versions":["1.20.1"],"display_categories":["fabric"]}],"total_hits":1}
                                """ : "{\"hits\":[],\"total_hits\":0}";
                    } else if (path.endsWith("/projects")) {
                        String ids = request.uri().getQuery().substring("ids=".length());
                        String id = JsonParser.parseString(ids).getAsJsonArray().get(0).getAsString();
                        body = """
                                [{"id":"%s","slug":"%s","title":"%s","project_type":"mod","game_versions":["1.20.1"]}]
                                """.formatted(id, id, id);
                    } else {
                        check(quickSearch || request.uri().getQuery().contains(GAME), "Target game version was not sent");
                        body = switch (path.split("/")[path.split("/").length - 2]) {
                            case "first" -> "[" + release("beta.jar", "beta", GAME, "fabric", "2026-11-25", "")
                                    + "," + release("old.jar", "release", "1.19.2", "fabric", "2026-11-24", "")
                                    + "," + release("forge.jar", "release", GAME, "forge", "2026-11-23", "")
                                    + "," + release("stable.jar", "release", GAME, "fabric", "2026-11-22", """
                                            [{"project_id":"second","dependency_type":"required"},
                                             {"project_id":"optional","dependency_type":"optional"}]
                                            """) + "]";
                            case "second" -> "[" + release("second.jar", "release", GAME, "fabric", "2026-11-21", """
                                            [{"project_id":"root","dependency_type":"required"},
                                             {"project_id":"first","dependency_type":"required"}]
                                            """) + "]";
                            case "installed" -> "[" + release("installed.jar", "release", GAME, "fabric", "2026-11-20", "") + "]";
                            case "missing" -> "[]";
                            default -> throw new AssertionError(request.uri());
                        };
                    }
                    return CompletableFuture.completedFuture(response(request, 200, (T) body));
                }
                String name = path.substring(1);
                downloaded.incrementAndGet();
                if (name.equals("main.jar") && beforeMain != null) beforeMain.run();
                int status = name.equals(failDownload) ? 503 : 200;
                var subscriber = handler.apply(new HttpResponse.ResponseInfo() {
                    @Override public int statusCode() { return status; }
                    @Override public HttpHeaders headers() { return HEADERS; }
                    @Override public java.net.http.HttpClient.Version version() { return java.net.http.HttpClient.Version.HTTP_1_1; }
                });
                subscriber.onSubscribe(new Flow.Subscription() {
                    @Override public void request(long n) {}
                    @Override public void cancel() {}
                });
                subscriber.onNext(List.of(ByteBuffer.wrap(bytes(name))));
                subscriber.onComplete();
                return subscriber.getBody().toCompletableFuture().thenApply(body -> response(request, status, body));
            } catch (Exception failure) {
                return CompletableFuture.failedFuture(failure);
            }
        }

        @Override @SuppressWarnings("unchecked")
        public <T> HttpResponse<T> send(HttpRequest request, HttpResponse.BodyHandler<T> handler) {
            check("fixture-key".equals(request.headers().firstValue("x-api-key").orElse("")), "Missing test API key");
            String path = request.uri().getPath();
            if (path.endsWith("/mods")) {
                return response(request, 200, (T) """
                        {"data":[{"id":42,"name":"Curse project","slug":"curse","classId":6}]}
                        """);
            }
            check(path.endsWith("/mods/42/files") && request.uri().getQuery().contains("gameVersion=" + GAME), "Wrong CurseForge request");
            return response(request, 200, (T) """
                    {"data":[{"id":1,"fileName":"curse-forge.jar","fileLength":1,
                      "downloadUrl":"https://fixture.invalid/curse-forge.jar","gameVersions":["1.20.1","Forge"],"releaseType":1},
                      {"id":2,"fileName":"curse-fabric.jar","fileLength":1,
                      "downloadUrl":"https://fixture.invalid/curse-fabric.jar","gameVersions":["1.20.1","Fabric"],"releaseType":1}],
                      "pagination":{"index":0,"resultCount":2,"totalCount":2}}
                    """);
        }

        private static String release(String name, String channel, String game, String loader, String date, String dependencies)
                throws Exception {
            return """
                    {"id":"%s","name":"%s","version_type":"%s","game_versions":["%s"],"loaders":["%s"],
                     "date_published":"%sT00:00:00Z","dependencies":%s,
                     "files":[{"filename":"%s","url":"https://fixture.invalid/%s","size":%d,"hashes":{"sha1":"%s"}}]}
                    """.formatted(name, name, channel, game, loader, date, dependencies.isBlank() ? "[]" : dependencies,
                    name, name, bytes(name).length, hash(name));
        }
    }

    private static <T> HttpResponse<T> response(HttpRequest request, int status, T body) {
        return new HttpResponse<>() {
            @Override public int statusCode() { return status; }
            @Override public HttpRequest request() { return request; }
            @Override public Optional<HttpResponse<T>> previousResponse() { return Optional.empty(); }
            @Override public HttpHeaders headers() { return HEADERS; }
            @Override public T body() { return body; }
            @Override public Optional<SSLSession> sslSession() { return Optional.empty(); }
            @Override public URI uri() { return request.uri(); }
            @Override public java.net.http.HttpClient.Version version() { return java.net.http.HttpClient.Version.HTTP_1_1; }
        };
    }
}
