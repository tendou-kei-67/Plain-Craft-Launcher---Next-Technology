package io.pclnt.minecraft;

import com.google.gson.JsonParser;
import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.zip.ZipFile;
import javax.net.ssl.SSLSession;

public final class ModpackExportRegression {
    public static void main(String[] args) throws Exception {
        var work = Files.createTempDirectory(Path.of("target"), "modpack-export-regression-").toAbsolutePath();
        var game = work.resolve(".minecraft");
        var root = Files.createDirectories(game.resolve("versions/Fixture"));
        file(root, "Fixture.json", """
                {"id":"Fixture","clientVersion":"1.20.1","type":"release","mainClass":"fixture.Main",
                 "libraries":[{"name":"net.fabricmc:fabric-loader:0.16.14"}]}
                """);
        file(root, "mods/hosted.jar", "hosted");
        file(root, "mods/archive.jar.disabled", "disabled");
        file(root, "config/jei/world/items.ini", "private");
        file(root, "config/normal.json", "{}");
        file(root, "config/ignore.log", "ignored");
        file(root, "resourcepacks/[1.19-1.21] Fixture.zip", "resource");
        file(root, "shaderpacks/Selected.zip", "shader");
        file(root, "shaderpacks/Selected.zip.txt", "settings");
        file(root, "shaderpacks/Other.zip", "shader");
        file(root, "shaderpacks/Other.zip.txt", "settings");
        file(root, "saves/A World/level.dat", "world");
        file(root, "saves/A World/session.lock", "lock");
        file(root, "servers.dat", "servers");
        var note = file(work, "Read me.txt", "additional");
        var launcher = file(work, "PCL-NT-Fixture-Windows-x64.jar", "not executed");
        var launcherData = Files.createDirectory(work.resolve("launcher-data"));
        file(launcherData, "Pictures/cover.png", "custom");
        file(launcherData, "Accounts.ini", "private");
        file(launcherData, "appearance.properties", "UiDarkMode=1\nLoginLegacyName=do-not-share\n");
        var runtime = Files.createDirectories(root.resolve("runtime/fixture"));
        file(runtime, "bin/java.exe", "runtime fixture");

        var instance = new VanillaInstaller.Instance("Fixture", root);
        var installer = new VanillaInstaller(HttpClient.newHttpClient(), game);
        var exporter = new ModpackExport(installer);
        var packInstaller = new ModpackInstaller(HttpClient.newHttpClient(), installer, null);
        var inventory = ModpackExportOptions.scan(root, true, false);
        require(inventory.stream().anyMatch(item -> item.title().equals("Mod") && item.children().stream()
                .anyMatch(child -> child.title().equals("已禁用的 Mod") && !child.checked())), "disabled Mods");
        require(inventory.stream().anyMatch(item -> item.title().equals("资源包") && item.children().size() == 1), "pack children");
        require(inventory.stream().anyMatch(item -> item.title().equals("单人游戏存档") && !item.checked()
                && item.children().getFirst().title().equals("A World")), "world children");

        var rules = List.of("mods/", "!mods/*.disabled", "config/", "!config/jei/world/", "!*.log",
                "resourcepacks/[[]1.19-1.21] Fixture.zip", "shaderpacks/Selected.zip", "shaderpacks/Selected.zip.txt",
                "saves/A World/");
        var output = work.resolve("fixture.mrpack");
        var config = new ModpackExportConfig("Fixture pack", "1.2.3", true, false, false, false, true, output.toString(),
                rules, List.of(note.toString()), LauncherRelease.ARCH_X64);
        var saved = work.resolve("export_config.txt");
        config.write(saved);
        var loaded = ModpackExportConfig.read(saved);
        require(loaded.name().equals(config.name()) && loaded.packPath().equals(output.toString())
                && loaded.modrinthOnly() && loaded.launcherPlatform() == LauncherRelease.ARCH_X64
                && loaded.extraPaths().equals(List.of(note.toString())), "config round trip");
        String hash = CommunityResources.sha1(root.resolve("mods/hosted.jar"));
        try (var catalogHttp = new Hosted(hash)) {
            var catalog = new CommunityResources(catalogHttp, "");
            exporter.write(instance, root, new ModpackExport.Request(loaded, output, null, null, runtime, "sample"),
                    catalog, failure -> { throw new AssertionError(failure); }, (file, progress) -> {});
        }
        try (var zip = new ZipFile(output.toFile())) {
            var index = JsonParser.parseString(new String(zip.getInputStream(zip.getEntry("modrinth.index.json")).readAllBytes(),
                    StandardCharsets.UTF_8)).getAsJsonObject();
            var hosted = index.getAsJsonArray("files").get(0).getAsJsonObject();
            require(hosted.get("path").getAsString().equals("mods/hosted.jar")
                    && hosted.getAsJsonObject("hashes").get("sha512").getAsString().length() == 128, "hosted index");
            for (var path : List.of("Read me.txt", "overrides/config/normal.json",
                    "overrides/resourcepacks/[1.19-1.21] Fixture.zip", "overrides/shaderpacks/Selected.zip.txt",
                    "overrides/saves/A World/level.dat", "overrides/runtime/fixture/bin/java.exe"))
                require(zip.getEntry(path) != null, "missing " + path);
            for (var path : List.of("mods/hosted.jar", "mods/archive.jar.disabled", "config/jei/world/items.ini",
                    "config/ignore.log", "shaderpacks/Other.zip.txt", "saves/A World/session.lock"))
                require(zip.getEntry("overrides/" + path) == null, "unexpected " + path);
        }
        require(packInstaller.inspect(output).loaderVersion().equals("0.16.14"), "inspect direct");

        var wrapped = work.resolve("fixture.zip");
        var offline = new ModpackExportConfig("Wrapped", "1.0.0", false, true, true, true, true, "",
                rules, List.of(note.toString(), work.resolve("missing.txt").toString()), LauncherRelease.WINDOWS_X64);
        require(!offline.modrinthOnly(), "embed disables Modrinth-only");
        var warnings = exporter.write(instance, root, new ModpackExport.Request(offline, wrapped, launcher, launcherData, null, ""),
                null, failure -> false, (file, progress) -> {});
        require(warnings.size() == 1 && packInstaller.inspect(wrapped).name().equals("Wrapped"), "inspect wrapper");
        try (var zip = new ZipFile(wrapped.toFile())) {
            for (var path : List.of(launcher.getFileName().toString(), "modpack.mrpack", "PCL-NT-data/Pictures/cover.png", "Read me.txt"))
                require(zip.getEntry(path) != null, "missing " + path);
            var portable = new java.util.Properties();
            try (var input = zip.getInputStream(zip.getEntry("PCL-NT-data/appearance.properties"))) {
                portable.load(input);
            }
            require(portable.size() == 1 && "1".equals(portable.getProperty("UiDarkMode"))
                    && zip.getEntry("PCL-NT-data/Accounts.ini") == null, "portable appearance excludes account data");
        }
        installWrapped(work, game, root, installer, exporter, offline, launcher);
        try (var catalogHttp = new Hosted(null)) {
            var bytes = Files.readAllBytes(output);
            var catalog = new CommunityResources(catalogHttp, "");
            try {
                exporter.write(instance, root, new ModpackExport.Request(loaded, output, null, null, runtime, ""),
                        catalog, failures -> false, (file, progress) -> {});
                throw new AssertionError("failed request should require confirmation");
            } catch (IOException expected) {
                require(java.util.Arrays.equals(bytes, Files.readAllBytes(output)), "preserve existing output");
            }
        }
        System.out.println("Modpack export inventory, config, hosted assets and archive regression passed");
    }

    private static void installWrapped(Path work, Path game, Path root, VanillaInstaller installer, ModpackExport exporter,
                                       ModpackExportConfig offline, Path launcher) throws Exception {
        var versionFile = file(game, "versions/LocalVanilla/LocalVanilla.json",
                "{\"id\":\"LocalVanilla\",\"clientVersion\":\"1.20.1\",\"mainClass\":\"fixture.Main\",\"libraries\":[]}");
        var vanilla = new VanillaInstaller.Instance("LocalVanilla", versionFile.getParent());
        var output = work.resolve("install-wrapped.zip");
        exporter.write(vanilla, root, new ModpackExport.Request(offline, output, launcher, null, null, ""),
                null, failure -> false, (file, progress) -> {});
        var clientFile = file(game, "versions/1.20.1/1.20.1.jar", "client fixture");
        String metadata = """
                {"id":"1.20.1","mainClass":"fixture.Main","libraries":[],"downloads":{"client":{
                "url":"https://piston-data.mojang.com/fixture/client.jar","sha1":"%s","size":%d}}}
                """.formatted(CommunityResources.sha1(clientFile), Files.size(clientFile));
        var cached = file(work, "vanilla.json", metadata);
        String hash = CommunityResources.sha1(cached);
        file(game, ".pcl-nt-cache/" + hash + ".json", metadata);
        try (var http = new Hosted(null) {
            @Override @SuppressWarnings("unchecked")
            public <T> CompletableFuture<HttpResponse<T>> sendAsync(HttpRequest request, HttpResponse.BodyHandler<T> handler) {
                require(request.uri().getPath().endsWith("version_manifest_v2.json"), "vanilla catalog route");
                String catalog = """
                        {"latest":{"release":"1.20.1","snapshot":"1.20.1"},"versions":[{"id":"1.20.1",
                        "url":"https://piston-meta.mojang.com/fixture/vanilla.json","sha1":"%s",
                        "releaseTime":"2023-06-12T00:00:00Z","type":"release"}]}
                        """.formatted(hash);
                return CompletableFuture.completedFuture(response(request, (T) catalog));
            }
        }) {
            var installed = new ModpackInstaller(http, installer, null).install(output, "Imported fixture", java.util.Set.of(),
                    (done, total) -> {});
            for (var path : List.of("config/normal.json", "mods/hosted.jar", "shaderpacks/Selected.zip",
                    "saves/A World/level.dat", "PCL/Setup.ini")) {
                require(Files.exists(installed.directory().resolve(path)), "missing re-imported " + path);
            }
            require(!Files.exists(installed.directory().resolve(launcher.getFileName())),
                    "launcher stays outside imported game files");
        }
    }

    private static Path file(Path root, String path, String contents) throws IOException {
        var file = root.resolve(path);
        Files.createDirectories(file.getParent());
        return Files.writeString(file, contents);
    }

    private static void require(boolean success, String label) {
        if (!success) throw new AssertionError(label);
    }

    private static class Hosted extends RegressionHttpClient {
        private final String hash;

        Hosted(String hash) { this.hash = hash; }

        @Override @SuppressWarnings("unchecked")
        public <T> HttpResponse<T> send(HttpRequest request, HttpResponse.BodyHandler<T> handler) throws IOException {
            require(request.uri().getPath().equals("/v2/version_files"), "lookup path");
            if (hash == null) throw new IOException("fixture unavailable");
            var response = """
                    {"%s":{"files":[{"url":"https://cdn.modrinth.com/data/fixture/hosted.jar","hashes":{"sha1":"%s"}}]}}
                    """.formatted(hash, hash);
            return response(request, (T) response);
        }

        static <T> HttpResponse<T> response(HttpRequest request, T body) {
            return new HttpResponse<>() {
                @Override public int statusCode() { return 200; }
                @Override public HttpRequest request() { return request; }
                @Override public Optional<HttpResponse<T>> previousResponse() { return Optional.empty(); }
                @Override public HttpHeaders headers() { return HttpHeaders.of(Map.of(), (key, value) -> true); }
                @Override public T body() { return body; }
                @Override public Optional<SSLSession> sslSession() { return Optional.empty(); }
                @Override public java.net.URI uri() { return request.uri(); }
                @Override public HttpClient.Version version() { return HttpClient.Version.HTTP_1_1; }
            };
        }
    }
}
