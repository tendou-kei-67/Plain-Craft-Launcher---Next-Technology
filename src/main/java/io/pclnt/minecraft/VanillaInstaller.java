package io.pclnt.minecraft;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.FileStore;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BiConsumer;
import java.util.logging.Level;
import java.util.logging.Logger;

public final class VanillaInstaller {
    private static final Logger LOG = Logger.getLogger(VanillaInstaller.class.getName());
    private static final String LIBRARY_HOST = "https://libraries.minecraft.net/";
    private static final String ASSET_HOST = "https://resources.download.minecraft.net/";
    private final HttpClient client;
    private final Path root;
    private final Path assets;
    private final Path sourceRoot;
    private final java.util.function.Supplier<DownloadPreferences> preferences;
    final JavaRuntimeDownload runtimes;

    public VanillaInstaller(HttpClient client, Path root) {
        this(client, root, () -> DownloadPreferences.DEFAULTS);
    }

    public VanillaInstaller(HttpClient client, Path root, java.util.function.Supplier<DownloadPreferences> preferences) {
        this(client, root, preferences, ignored -> {}, ignored -> {});
    }

    public VanillaInstaller(HttpClient client, Path root, java.util.function.Supplier<DownloadPreferences> preferences,
                            java.util.function.Consumer<String> javaStatus, java.util.function.Consumer<String> javaManual) {
        this.client = client;
        this.root = root.toAbsolutePath().normalize();
        this.assets = this.root.resolve("assets");
        this.sourceRoot = this.root;
        this.preferences = preferences;
        this.runtimes = new JavaRuntimeDownload(this, client, preferences, javaStatus, javaManual);
    }

    private VanillaInstaller(VanillaInstaller parent, Path stagingRoot) {
        client = parent.client;
        root = stagingRoot.toAbsolutePath().normalize();
        assets = parent.assets;
        sourceRoot = parent.sourceRoot;
        preferences = parent.preferences;
        runtimes = parent.runtimes;
    }

    public VanillaInstaller stageInstance(Path stagingRoot) { return new VanillaInstaller(this, stagingRoot); }

    public record Instance(String id, Path directory) {}

    public record InstanceInfo(String gameVersion, String type, List<String> loaders) {}

    public static final class InsufficientSpace extends IOException {
        private InsufficientSpace(Path path, long required, long available) {
            super("游戏文件所在磁盘空间不足。位置 " + path + "，至少需要 " + diskSize(required)
                    + "，当前可用 " + diskSize(available) + "。");
        }

        private static String diskSize(long size) {
            if (size < 1024) return size + " 字节";
            if (size < 1024 * 1024) return String.format(Locale.ROOT, "%.1f KiB", size / 1024.0);
            return String.format(Locale.ROOT, "%.1f MiB", size / (1024.0 * 1024));
        }
    }

    public InstanceInfo describe(Instance instance) throws IOException {
        var version = launchVersion(instance);
        var loaders = new java.util.LinkedHashSet<String>();
        for (var entry : array(version.metadata(), "libraries")) {
            String coordinate = string(entry.getAsJsonObject(), "name");
            if (coordinate.startsWith("com.cleanroommc:cleanroom:")) loaders.add("Cleanroom");
            if (coordinate.startsWith("net.fabricmc:fabric-loader:")) loaders.add(legacyFabric(version.metadata()) ? "Legacy Fabric" : "Fabric");
            if (coordinate.startsWith("net.minecraftforge:forge:") || coordinate.startsWith("net.minecraftforge:minecraftforge:")
                    || coordinate.startsWith("net.minecraftforge:fmlloader:")) loaders.add("Forge");
            if (coordinate.startsWith("net.neoforged:neoforge:") || coordinate.startsWith("net.neoforged:forge:")
                    || coordinate.startsWith("net.neoforged.fancymodloader:loader:")) loaders.add("NeoForge");
            if (coordinate.startsWith("org.quiltmc:quilt-loader:")) loaders.add("Quilt");
            if (coordinate.startsWith("com.mumfrey:liteloader:")) loaders.add("LiteLoader");
            if (coordinate.toLowerCase(java.util.Locale.ROOT).startsWith("optifine:optifine:")) loaders.add("OptiFine");
        }
        if (version.metadata().get("pclntOptiMods") instanceof JsonObject mods && mods.keySet().stream()
                .anyMatch(name -> !OptiFabricInstaller.fineVersion(name, version.gameVersion()).isEmpty())) loaders.add("OptiFine");
        return new InstanceInfo(version.gameVersion(), string(version.metadata(), "type"), List.copyOf(loaders));
    }

    public ModRelations.Runtime modRuntime(Instance instance) throws IOException {
        var resolved = launchVersion(instance);
        var versions = new LinkedHashMap<String, String>();
        var loaders = new java.util.LinkedHashSet<String>();
        versions.put("minecraft", resolved.gameVersion());
        versions.put("java", "");
        for (var entry : array(resolved.metadata(), "libraries")) {
            var coordinate = string(entry.getAsJsonObject(), "name").split(":");
            if (coordinate.length < 3) continue;
            String artifact = coordinate[0] + ":" + coordinate[1];
            String version = coordinate[2];
            switch (artifact) {
                case "net.minecraftforge:forge", "net.minecraftforge:minecraftforge", "net.minecraftforge:fmlloader",
                        "com.cleanroommc:cleanroom" -> {
                    loaders.add("Forge");
                    String prefix = resolved.gameVersion() + "-";
                    versions.putIfAbsent("forge", version.startsWith(prefix) ? version.substring(prefix.length()) : version);
                    versions.put("mcp", "");
                }
                case "net.neoforged:neoforge", "net.neoforged:forge" -> {
                    loaders.add("NeoForge");
                    versions.put("neoforge", version);
                }
                case "net.neoforged.fancymodloader:loader" -> {
                    loaders.add("NeoForge");
                    versions.putIfAbsent("neoforge", "");
                }
                case "net.fabricmc:fabric-loader" -> {
                    loaders.add("Fabric");
                    versions.put("fabricloader", version);
                }
                case "org.quiltmc:quilt-loader" -> {
                    loaders.add("Quilt");
                    versions.put("quilt_loader", version);
                    versions.put("quilt", version);
                    versions.putIfAbsent("fabricloader", "");
                }
                case "com.mumfrey:liteloader" -> loaders.add("LiteLoader");
                default -> { }
            }
        }
        return new ModRelations.Runtime(List.copyOf(loaders), versions);
    }

    static boolean legacyFabric(JsonObject profile) {
        if ("legacy-fabric".equals(string(profile, "pclntFabricFamily")) || string(profile, "id").startsWith("legacy-fabric-")) return true;
        return array(profile, "libraries").asList().stream().anyMatch(value -> value.isJsonObject()
                && string(value.getAsJsonObject(), "url").startsWith("https://maven.legacyfabric.net/"));
    }

    record Download(URI uri, Path target, String digest, long size, String algorithm) {
        Download(URI uri, Path target, String digest, long size) { this(uri, target, digest, size, "SHA-1"); }
        static Download of(JsonObject metadata, Path target) {
            boolean md5 = string(metadata, "sha1").isBlank() && !string(metadata, "md5").isBlank();
            return new Download(URI.create(string(metadata, "url")), target, string(metadata, md5 ? "md5" : "sha1"),
                    metadata.has("size") ? metadata.get("size").getAsLong() : -1, md5 ? "MD5" : "SHA-1");
        }
    }

    public Instance install(VanillaCatalog.Version version, BiConsumer<Integer, Integer> progress)
            throws IOException, InterruptedException {
        var instance = instance(version.id());
        if (!version.sha1().matches("[0-9a-f]{40}")) {
            throw new IOException("版本元数据缺少有效的 SHA-1");
        }
        Path manifest = sourceRoot.resolve(".pcl-nt-cache").resolve(version.sha1() + ".json");
        TaskIo.stage("vanilla-json", "下载原版 json 文件", 0, 1);
        fetch(new Download(version.metadata(), manifest, version.sha1(), -1));
        var metadata = readJson(manifest);
        if (!version.id().equals(string(metadata, "id"))) {
            throw new IOException("版本元数据与所选版本不一致");
        }
        if (preferences.get().upgradeAuthlib() && "1.16.5".equals(version.id())) upgradeAuthlib(metadata);
        TaskIo.stage("vanilla-json", "下载原版 json 文件", 1, 1);
        fetchAll(clientFiles(instance, metadata, false), progress, true);
        publishVersion(instance, metadata);
        return instance;
    }

    private static void upgradeAuthlib(JsonObject metadata) {
        final String oldName = "com.mojang:authlib:2.1.28";
        final String oldHash = "ad54da276bf59983d02d5ed16fc14541354c71fd";
        final String newPath = "com/mojang/authlib/2.3.31/authlib-2.3.31.jar";
        for (var entry : array(metadata, "libraries")) {
            if (!(entry instanceof JsonObject library) || !oldName.equals(string(library, "name"))
                    || !(library.get("downloads") instanceof JsonObject downloads)
                    || !(downloads.get("artifact") instanceof JsonObject artifact)
                    || !oldHash.equalsIgnoreCase(string(artifact, "sha1"))) continue;
            library.addProperty("name", "com.mojang:authlib:2.3.31");
            artifact.addProperty("path", newPath);
            artifact.addProperty("url", LIBRARY_HOST + newPath);
            artifact.addProperty("sha1", "bbd00ca33b052f73a6312254780fc580d2da3535");
            artifact.addProperty("size", 87662);
        }
    }

    public void repair(Instance instance, BiConsumer<Integer, Integer> progress)
            throws IOException, InterruptedException {
        if (!instance(instance.id()).equals(instance)) {
            throw new IOException("实例目录与当前游戏文件夹不匹配");
        }
        var version = launchVersion(instance);
        fetchAll(clientFiles(version.client(), version.metadata(), version.clientMetadata(), true), progress);
    }

    private List<Download> clientFiles(Instance client, JsonObject metadata, boolean repair)
            throws IOException, InterruptedException {
        return clientFiles(client, metadata, metadata, repair);
    }

    private List<Download> clientFiles(Instance client, JsonObject metadata, JsonObject clientMetadata, boolean repair)
            throws IOException, InterruptedException {
        var files = new LinkedHashMap<Path, Download>();
        var downloads = clientMetadata.getAsJsonObject("downloads");
        if (downloads == null || !downloads.has("client")) {
            if (!repair || !Files.isRegularFile(clientJar(client))) throw new IOException("缺少客户端文件的下载信息");
        } else {
            addDownload(files, Download.of(downloads.getAsJsonObject("client"), clientJar(client)));
        }
        var logging = metadata.getAsJsonObject("logging");
        if (logging != null && logging.has("client")) {
            var file = logging.getAsJsonObject("client").getAsJsonObject("file");
            addDownload(files, Download.of(file, assets.resolve("log_configs").resolve(fileName(string(file, "id")))));
        }
        addLibraries(files, metadata, repair);
        var assetIndex = assetIndex(metadata);
        if (assetIndex != null) {
            String id = fileName(string(assetIndex, "id"));
            var index = assets.resolve("indexes").resolve(id + ".json");
            fetch(Download.of(assetIndex, index), repair);
            var assets = readJson(index);
            var objects = assets.getAsJsonObject("objects");
            var seen = new java.util.HashSet<String>();
            for (var object : objects.entrySet()) {
                var asset = object.getValue().getAsJsonObject();
                String hash = string(asset, "hash");
                if (!hash.matches("[0-9a-f]{40}")) throw new IOException("无效的资源哈希");
                if (seen.add(hash)) {
                    String location = hash.substring(0, 2) + "/" + hash;
                    addDownload(files, new Download(URI.create(ASSET_HOST + location), this.assets.resolve("objects").resolve(location),
                            hash, asset.get("size").getAsLong()));
                }
            }
        }
        return List.copyOf(files.values());
    }

    void installLibraries(JsonObject metadata, BiConsumer<Integer, Integer> progress) throws IOException, InterruptedException {
        var files = new LinkedHashMap<Path, Download>();
        addLibraries(files, metadata, false);
        fetchAll(List.copyOf(files.values()), progress);
    }

    private void addLibraries(Map<Path, Download> files, JsonObject metadata, boolean repair) throws IOException {
        for (var library : array(metadata, "libraries")) {
            var entry = library.getAsJsonObject();
            if (!libraryApplies(entry)) {
                continue;
            }
            var libraryFiles = entry.getAsJsonObject("downloads");
            if (libraryFiles != null && libraryFiles.has("artifact")) {
                var artifact = libraryFiles.getAsJsonObject("artifact");
                addDownload(files, Download.of(artifact, libraryPath(artifact)));
            } else if (libraryFiles == null && !entry.has("natives")) {
                String path = mavenPath(string(entry, "name"));
                String repository = string(entry, "url");
                boolean installerGenerated = repair && repository.isEmpty()
                        && string(entry, "name").toLowerCase(Locale.ROOT).startsWith("optifine:optifine:");
                URI url = installerGenerated ? URI.create("")
                        : URI.create(repository.isEmpty() ? LIBRARY_HOST : repository).resolve(path);
                addDownload(files, new Download(url, resolve(root.resolve("libraries"), path),
                        string(entry, "sha1"), entry.has("size") ? entry.get("size").getAsLong() : -1));
            }
            var nativeFile = nativeDownload(entry);
            if (nativeFile != null) {
                addDownload(files, Download.of(nativeFile, libraryPath(nativeFile)));
            }
        }
    }

    static JsonObject assetIndex(JsonObject metadata) {
        if (metadata.get("assetIndex") instanceof JsonObject index
                && !string(index, "id").isBlank() && !string(index, "url").isBlank()) return index;
        String id = metadata.get("assetIndex") instanceof JsonObject index ? string(index, "id") : "";
        if (id.isBlank()) id = string(metadata, "assets");
        if (id.isBlank() && (string(metadata, "type").startsWith("old_")
                || string(metadata, "id").matches("1\\.[0-6](?:\\.[0-9]+)?(?:[-_].*)?"))) id = "legacy";
        String hash;
        int size;
        switch (id) {
            case "legacy" -> {
                hash = "770572e819335b6c0a053f8378ad88eda189fc14";
                size = 109634;
            }
            case "pre-1.6" -> {
                hash = "3d8e55480977e32acd9844e545177e69a52f594b";
                size = 74091;
            }
            default -> { return null; }
        }
        var fallback = new JsonObject();
        fallback.addProperty("id", id);
        fallback.addProperty("sha1", hash);
        fallback.addProperty("size", size);
        fallback.addProperty("url", "https://piston-meta.mojang.com/v1/packages/" + hash + "/" + id + ".json");
        return fallback;
    }

    private static void addDownload(Map<Path, Download> files, Download file) {
        files.putIfAbsent(file.target(), file);
    }

    public Instance installFabric(VanillaCatalog.Version version, FabricMeta.Loader loader,
                                  BiConsumer<Integer, Integer> progress) throws IOException, InterruptedException {
        return installFabric(version, loader, null, progress);
    }

    public Instance installFabric(VanillaCatalog.Version version, FabricMeta.Loader loader, Modrinth.Release api,
                                  BiConsumer<Integer, Integer> progress) throws IOException, InterruptedException {
        return installFabric(version, loader, api, instance -> true, progress);
    }

    public Instance installFabric(VanillaCatalog.Version version, FabricMeta.Loader loader, Modrinth.Release api,
                                  java.util.function.Predicate<Instance> isolated,
                                  BiConsumer<Integer, Integer> progress) throws IOException, InterruptedException {
        return installFabric(version, loader, api, isolated, progress, false);
    }

    public Instance installFabric(VanillaCatalog.Version version, FabricMeta.Loader loader, Modrinth.Release api,
                                  java.util.function.Predicate<Instance> isolated,
                                  BiConsumer<Integer, Integer> progress, boolean legacy) throws IOException, InterruptedException {
        return installFabric(version, loader, api, isolated, progress, legacy, null);
    }

    Instance installFabric(VanillaCatalog.Version version, FabricMeta.Loader loader, Modrinth.Release api,
                           java.util.function.Predicate<Instance> isolated, BiConsumer<Integer, Integer> progress,
                           boolean legacy, OptiFabricInstaller.Prepared optiMods) throws IOException, InterruptedException {
        String family = legacy ? "Legacy Fabric" : "Fabric";
        TaskIo.stage("fabric-profile", "下载 " + family + " 安装配置", 0, 1);
        var profile = new FabricMeta(client, legacy).profile(version.id(), loader);
        String profileId = string(profile, "id");
        if (!version.id().replace("∞", "infinite").equals(string(profile, "inheritsFrom"))
                || profileId.equalsIgnoreCase(version.id())) {
            throw new IOException("Fabric 安装配置与所选 Minecraft 版本不一致");
        }
        profile.addProperty("inheritsFrom", version.id());
        if (legacy) {
            if (!profileId.startsWith("legacy-")) profileId = "legacy-" + profileId;
            profile.addProperty("pclntFabricFamily", "legacy-fabric");
        }
        if (optiMods != null) profileId += optiMods.suffix();
        profile.addProperty("id", profileId);
        var instance = instance(profileId);
        var dependencies = new ArrayList<Download>();
        for (var element : array(profile, "libraries")) {
            var library = element.getAsJsonObject();
            if (!libraryApplies(library)) continue;
            var natives = nativeDownload(library);
            if (natives != null) {
                var uri = fabricRepository(URI.create(string(natives, "url")), family);
                String sha1 = string(natives, "sha1");
                if (sha1.isBlank()) sha1 = remoteHash(uri);
                if (!sha1.matches("[0-9a-fA-F]{40}")) throw new IOException(family + " 原生依赖缺少有效的 SHA-1");
                dependencies.add(new Download(uri, libraryPath(natives), sha1, -1));
            }
            var downloads = library.getAsJsonObject("downloads");
            if (library.has("natives") && (downloads == null || !downloads.has("artifact"))) continue;
            String location = mavenPath(string(library, "name"));
            String repository = legacy ? string(library, "url") : "https://maven.fabricmc.net/";
            if (repository.isBlank()) repository = "https://maven.legacyfabric.net/";
            var uri = fabricRepository(URI.create(repository.endsWith("/") ? repository : repository + "/").resolve(location), family);
            String hash = string(library, "sha1");
            if (hash.isEmpty()) {
                hash = remoteHash(uri);
            }
            if (!hash.matches("[0-9a-fA-F]{40}")) {
                throw new IOException("Fabric 依赖缺少有效的 SHA-1：" + location);
            }
            library.addProperty("sha1", hash);
            dependencies.add(new Download(uri, resolve(root.resolve("libraries"), location), hash,
                    library.has("size") ? library.get("size").getAsLong() : -1));
        }
        int extra = dependencies.size() + (api == null ? 0 : 1);
        TaskIo.stage("fabric-profile", "下载 " + family + " 安装配置", 1, 1);
        int[] baseFiles = {0};
        install(version, (completed, total) -> {
            baseFiles[0] = total;
            progress.accept(completed, total + extra);
        });
        fetchAll(dependencies, (completed, total) -> {
            TaskIo.stage("fabric-libraries", "下载 " + family + " 支持库文件", total == 0 ? 1 : completed, Math.max(1, total));
            progress.accept(baseFiles[0] + completed, baseFiles[0] + extra);
        });
        if (api != null) {
            TaskIo.stage("fabric-api", "下载 " + family + " API", 0, 1);
            var file = api.file();
            if (!file.name().endsWith(".jar") || !file.sha1().matches("[0-9a-fA-F]{40}") || file.size() <= 0
                    || !"cdn.modrinth.com".equalsIgnoreCase(file.url().getHost())) {
                throw new IOException("Modrinth 返回了无效的 Fabric API 文件");
            }
            boolean independent = isolated.test(instance);
            var mods = gameDirectory(instance, independent).resolve("mods");
            var target = mods.resolve(independent ? (legacy ? "legacy-fabric-api-pclnt.jar" : "fabric-api-pclnt.jar") : fileName(file.name()));
            if (Files.isDirectory(mods)) {
                try (var files = Files.list(mods)) {
                    if (files.anyMatch(path -> !path.equals(target) && Files.isRegularFile(path)
                            && path.getFileName().toString().matches("(?i)fabric-api[+-].*\\.jar"))) {
                        throw new IOException("mods 文件夹已有其他 Fabric API，请先检查并移除冲突文件");
                    }
                }
            }
            if (!independent && Files.exists(target) && !matches(new Download(file.url(), target, file.sha1(), file.size()))) {
                throw new IOException("共享 mods 文件夹已有同名但内容不同的 Fabric API");
            }
            fetch(new Download(file.url(), target, file.sha1(), file.size()));
            TaskIo.stage("fabric-api", "下载 " + family + " API", 1, 1);
            progress.accept(baseFiles[0] + extra, baseFiles[0] + extra);
        }
        if (optiMods == null) publishVersion(instance, profile);
        else InstanceMaintenance.publishFabricWithOptiFine(this, instance, profile, isolated.test(instance), optiMods.files());
        return instance;
    }

    private static URI fabricRepository(URI uri, String family) throws IOException {
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null || !java.util.Set.of(
                "maven.legacyfabric.net", "maven.fabricmc.net", "repo.maven.apache.org", "libraries.minecraft.net").contains(uri.getHost())) {
            throw new IOException(family + " 依赖的 Maven 地址无效");
        }
        return uri;
    }

    void fetchVerified(URI uri, Path target) throws IOException, InterruptedException {
        String hash = remoteHash(uri);
        if (!hash.matches("[0-9a-fA-F]{40}")) {
            throw new IOException("安装器缺少有效的 SHA-1");
        }
        fetch(new Download(uri, target, hash, -1));
    }

    void fetchRelease(URI uri, Path target, String sha256, long size) throws IOException, InterruptedException {
        if (size < 64 * 1024 || size > 128L * 1024 * 1024 || !sha256.isEmpty() && !sha256.matches("[0-9a-fA-F]{64}")) {
            throw new IOException("安装器缺少有效的发布信息");
        }
        fetch(new Download(uri, target, sha256, size, "SHA-256"), sha256.isEmpty());
    }

    public Path fetchLauncherRelease(LauncherRelease platform, Path cache) throws IOException, InterruptedException {
        return platform.download(client, this, cache);
    }

    void fetchFromOfficialSite(URI uri, Path target) throws IOException, InterruptedException {
        fetch(new Download(uri, target, "", -1));
    }

    private String remoteHash(URI uri) throws IOException, InterruptedException {
        var request = HttpRequest.newBuilder(URI.create(uri + ".sha1")).timeout(Duration.ofSeconds(25)).build();
        var response = client.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) {
            throw new IOException("无法获取文件校验值（HTTP " + response.statusCode() + "）");
        }
        return response.body().strip();
    }

    void fetchAll(List<Download> downloads, BiConsumer<Integer, Integer> progress)
            throws IOException, InterruptedException {
        fetchAll(downloads, progress, false);
    }

    private void fetchAll(List<Download> downloads, BiConsumer<Integer, Integer> progress, boolean stages)
            throws IOException, InterruptedException {
        checkDownloadSpace(downloads);
        progress.accept(0, downloads.size());
        var assetRoot = assets.resolve("objects");
        int assets = (int) downloads.stream().filter(file -> file.target().startsWith(assetRoot)).count();
        int libraries = downloads.size() - assets;
        int completedAssets = 0, completedLibraries = 0;
        if (stages) {
            TaskIo.stage("vanilla-libraries", "下载原版支持库文件", libraries == 0 ? 1 : 0, Math.max(1, libraries));
            TaskIo.stage("vanilla-assets", "下载原版资源文件", assets == 0 ? 1 : 0, Math.max(1, assets));
        }
        try (var workers = java.util.concurrent.Executors.newFixedThreadPool(preferences.get().concurrency(),
                Thread.ofVirtual().factory())) {
            var completions = new java.util.concurrent.ExecutorCompletionService<Download>(workers);
            var tasks = new ArrayList<java.util.concurrent.Future<Download>>();
            for (var file : downloads) {
                tasks.add(completions.submit(() -> {
                    fetch(file);
                    return file;
                }));
            }
            try {
                for (int completed = 1; completed <= tasks.size(); completed++) {
                    var file = completions.take().get();
                    if (stages) {
                        if (file.target().startsWith(assetRoot)) TaskIo.stage("vanilla-assets", "下载原版资源文件", ++completedAssets, assets);
                        else TaskIo.stage("vanilla-libraries", "下载原版支持库文件", ++completedLibraries, libraries);
                    }
                    progress.accept(completed, tasks.size());
                }
            } catch (ExecutionException e) {
                if (e.getCause() instanceof IOException failure) throw failure;
                throw new IOException(e.getCause().getMessage(), e.getCause());
            } finally {
                tasks.forEach(task -> task.cancel(true));
            }
        }
    }

    private void checkDownloadSpace(List<Download> files) throws IOException, InterruptedException {
        record Budget(Path location, long growth, long largestWrite) {}
        var stores = new LinkedHashMap<Path, FileStore>();
        var budgets = new LinkedHashMap<FileStore, Budget>();
        for (var file : files) {
            if (Thread.interrupted()) throw new InterruptedException();
            if (file.size() <= 0 || file.uri().toString().isEmpty()) continue;
            long existing = Files.isRegularFile(file.target()) ? Files.size(file.target()) : 0;
            // Same-sized files may already be present. The downloader still verifies their hashes.
            if (existing == file.size()) continue;
            Path location = existingParent(file.target());
            var store = stores.get(location);
            if (store == null) {
                store = Files.getFileStore(location);
                stores.put(location, store);
            }
            var earlier = budgets.getOrDefault(store, new Budget(location, 0, 0));
            budgets.put(store, new Budget(earlier.location(), earlier.growth() + file.size() - existing,
                    Math.max(earlier.largestWrite(), file.size())));
        }
        for (var entry : budgets.entrySet()) {
            var budget = entry.getValue();
            requireSpace(entry.getKey(), budget.location(), Math.max(budget.growth(), budget.largestWrite()));
        }
    }

    private static Path existingParent(Path file) throws IOException {
        for (Path directory = file.toAbsolutePath().getParent(); directory != null; directory = directory.getParent()) {
            if (Files.isDirectory(directory)) return directory;
        }
        throw new IOException("无法确定游戏文件的磁盘：" + file);
    }

    private static void checkWriteSpace(Path file, long required) throws IOException {
        var location = existingParent(file);
        requireSpace(Files.getFileStore(location), location, Math.max(1, required));
    }

    private static void requireSpace(FileStore store, Path location, long required) throws IOException {
        long available = store.getUsableSpace();
        if (available < required) throw new InsufficientSpace(location, required, available);
    }

    static void publishVersion(Instance instance, JsonObject metadata) throws IOException {
        Path versionJson = versionJson(instance);
        String json = metadata.toString();
        checkWriteSpace(versionJson, json.getBytes(java.nio.charset.StandardCharsets.UTF_8).length);
        Files.createDirectories(versionJson.getParent());
        Path pending = Files.createTempFile(versionJson.getParent(), "version-", ".part");
        try {
            Files.writeString(pending, json);
            replace(pending, versionJson);
        } finally {
            Files.deleteIfExists(pending);
        }
    }

    public List<Instance> installed() throws IOException {
        return instances().stream().filter(this::hasClient).toList();
    }

    public List<Instance> instances() throws IOException {
        var versions = root.resolve("versions");
        if (!Files.isDirectory(versions)) {
            return List.of();
        }
        try (var folders = Files.list(versions)) {
            return folders.filter(Files::isDirectory).map(path -> new Instance(path.getFileName().toString(), path))
                    .filter(instance -> Files.isRegularFile(versionJson(instance)))
                    .sorted(Comparator.comparing(Instance::id, String.CASE_INSENSITIVE_ORDER)).toList();
        }
    }

    private boolean hasClient(Instance instance) {
        try {
            return Files.isRegularFile(clientJar(launchVersion(instance).client()));
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    record LaunchVersion(JsonObject metadata, Instance client, JsonObject clientMetadata, String gameVersion) {}
    private record VersionProfile(Instance instance, JsonObject metadata, boolean patched) {
        VersionProfile(Instance instance, JsonObject metadata) { this(instance, metadata, false); }
    }

    LaunchVersion launchVersion(Instance instance) throws IOException {
        var chain = inheritance(instance);
        var merged = mergeProfiles(chain);
        var base = chain.getLast();
        var client = base.instance();
        var clientMetadata = base.metadata().deepCopy();
        var gameProfile = base;
        String jar = string(merged, "jar");
        if (!jar.isBlank() && !chain.getFirst().patched()) {
            var selected = instance(jar);
            if (Files.isRegularFile(versionJson(selected))) {
                var jarChain = inheritance(selected);
                client = selected;
                clientMetadata = mergeProfiles(jarChain);
                if (chain.size() == 1) {
                    gameProfile = jarChain.getLast();
                }
            } else {
                // PCL falls back to the current instance when the requested JAR has no version JSON.
                client = instance;
                clientMetadata = chain.getFirst().metadata().deepCopy();
            }
        }
        return new LaunchVersion(merged, client, clientMetadata, gameVersion(merged, gameProfile));
    }

    private static String gameVersion(JsonObject metadata, VersionProfile base) {
        String explicit = string(metadata, "clientVersion");
        if (!explicit.isBlank()) return explicit;
        if (!CleanroomCatalog.version(metadata).isBlank()) return CleanroomCatalog.GAME;
        var arguments = metadata.getAsJsonObject("arguments");
        if (arguments != null) {
            var game = array(arguments, "game");
            for (int i = 0; i + 1 < game.size(); i++) {
                if (game.get(i).isJsonPrimitive() && game.get(i + 1).isJsonPrimitive()
                        && "--fml.mcVersion".equals(game.get(i).getAsString())) return game.get(i + 1).getAsString();
            }
        }
        // PCL also identifies renamed instances from Forge/OptiFine coordinates and the client JAR.
        for (var element : array(metadata, "libraries")) {
            String name = string(element.getAsJsonObject(), "name");
            if (name.startsWith("net.minecraftforge:forge:") || name.startsWith("net.minecraftforge:fmlloader:")
                    || name.startsWith("net.neoforged:forge:") || name.toLowerCase(Locale.ROOT).startsWith("optifine:optifine:")) {
                var matcher = java.util.regex.Pattern.compile("^[^:]+:[^:]+:([0-9]+(?:\\.[0-9]+){1,2})[-_]").matcher(name);
                if (matcher.find()) return matcher.group(1);
            }
        }
        Path jar = clientJar(base.instance());
        if (Files.isRegularFile(jar)) {
            try (var zip = new java.util.zip.ZipFile(jar.toFile())) {
                var entry = zip.getEntry("version.json");
                if (entry != null && !entry.isDirectory() && entry.getSize() >= 0 && entry.getSize() <= 1024 * 1024) {
                    try (var reader = new java.io.InputStreamReader(zip.getInputStream(entry), java.nio.charset.StandardCharsets.UTF_8)) {
                        var version = JsonParser.parseReader(reader).getAsJsonObject();
                        String name = string(version, "name");
                        if (name.isBlank()) name = string(version, "id");
                        if (!name.isBlank() && name.length() < 32) return name;
                    }
                }
            } catch (IOException | RuntimeException unreadable) {
                LOG.log(Level.FINE, "Could not read embedded client version: " + jar, unreadable);
            }
        }
        String id = string(base.metadata(), "id");
        return id.isBlank() ? base.instance().id() : id;
    }

    private List<VersionProfile> inheritance(Instance first) throws IOException {
        var chain = new ArrayList<VersionProfile>();
        var visited = new java.util.HashSet<Path>();
        var current = first;
        while (true) {
            Path path = versionJson(current);
            if (!Files.isRegularFile(path)) throw new IOException("缺少前置版本 " + current.id() + " 的版本配置");
            if (!visited.add(path.toRealPath())) {
                throw new IOException("检测到版本循环继承：" + chain.stream().map(profile -> profile.instance().id())
                        .collect(java.util.stream.Collectors.joining(" → ")) + " → " + current.id());
            }
            var profile = normalizeProfile(current, readJson(path));
            var metadata = profile.metadata();
            chain.add(profile);
            String parent = string(metadata, "inheritsFrom");
            // Both PCL implementations treat a self reference as a standalone instance.
            if (parent.isBlank() || parent.equals(current.id())) return List.copyOf(chain);
            current = instance(parent);
        }
    }

    private static VersionProfile normalizeProfile(Instance instance, JsonObject raw) throws IOException {
        // McInstance.JsonObject only interprets patches as HMCL format when the outer time is absent.
        if (!raw.has("patches") || raw.has("time")) return new VersionProfile(instance, raw);
        if (!(raw.get("patches") instanceof JsonArray patches)) throw new IOException("HMCL patches 配置不是数组");
        var ordered = new ArrayList<JsonObject>();
        for (var entry : patches) {
            if (!(entry instanceof JsonObject patch)) throw new IOException("HMCL patches 项不是对象");
            if (patch.has("id") && !patch.get("id").isJsonNull()) ordered.add(patch);
        }
        if (ordered.isEmpty()) throw new IOException("HMCL 版本配置没有可用的 patches 项");
        ordered.sort(Comparator.comparingDouble(VanillaInstaller::patchPriority));
        String game = "";
        for (var patch : ordered) {
            if ("game".equals(string(patch, "id")) && !string(patch, "version").isBlank()) game = string(patch, "version");
        }
        var chain = new ArrayList<VersionProfile>();
        for (int i = ordered.size() - 1; i >= 0; i--) chain.add(new VersionProfile(instance, ordered.get(i)));
        var merged = mergeProfiles(chain);
        merged.addProperty("id", instance.id());
        merged.remove("inheritsFrom");
        if (string(merged, "clientVersion").isBlank() && !game.isBlank()) merged.addProperty("clientVersion", game);
        return new VersionProfile(instance, merged, true);
    }

    private static double patchPriority(JsonObject patch) {
        try {
            double priority = patch.has("priority") ? patch.get("priority").getAsDouble() : 0;
            return Double.isFinite(priority) ? priority : 0;
        } catch (RuntimeException invalid) {
            return 0;
        }
    }

    private static JsonObject mergeProfiles(List<VersionProfile> chain) {
        if (chain.size() == 1 && !CleanroomCatalog.version(chain.getFirst().metadata()).isBlank()) {
            // Standalone Cleanroom repeats each LWJGL coordinate for the Java artifact and platform classifiers.
            return chain.getFirst().metadata().deepCopy();
        }
        var merged = new JsonObject();
        for (int i = chain.size() - 1; i >= 0; i--) mergeJson(merged, chain.get(i).metadata());
        // PCL-2 puts child libraries first so Java 8 resolves duplicate classes in their favour.
        var libraries = new LinkedHashMap<String, JsonObject>();
        for (var profile : chain) {
            for (var element : array(profile.metadata(), "libraries")) {
                var library = element.getAsJsonObject();
                if (libraryApplies(library)) {
                    String[] parts = string(library, "name").split(":", -1);
                    String key = parts.length >= 3
                            ? parts[0] + ":" + parts[1] + (parts.length > 3 ? ":" + parts[3] : "")
                            : string(library, "name");
                    var selected = libraries.get(key);
                    if (selected == null) libraries.put(key, library.deepCopy());
                    else if (string(selected, "name").equals(string(library, "name"))) {
                        mergeLibraryFiles(selected, library);
                    }
                }
            }
        }
        var list = new JsonArray();
        libraries.values().forEach(list::add);
        merged.add("libraries", list);
        return merged;
    }

    // Some profiles (e.g. 1.15.2) repeat the same coordinate for Java and native files.
    // Keep the first applicable artifact and rules; only fill missing files of that exact version.
    private static void mergeLibraryFiles(JsonObject selected, JsonObject other) {
        if (other.has("downloads")) {
            var downloads = other.getAsJsonObject("downloads");
            if (!selected.has("downloads")) selected.add("downloads", downloads.deepCopy());
            else {
                var target = selected.getAsJsonObject("downloads");
                if (!target.has("artifact") && downloads.has("artifact")) {
                    target.add("artifact", downloads.get("artifact").deepCopy());
                }
                fillMissingEntries(target, downloads, "classifiers");
            }
        }
        fillMissingEntries(selected, other, "natives");
        if (!selected.has("extract") && other.has("extract")) {
            selected.add("extract", other.get("extract").deepCopy());
        }
    }

    private static void fillMissingEntries(JsonObject target, JsonObject source, String key) {
        if (!source.has(key)) return;
        if (!target.has(key)) target.add(key, new JsonObject());
        var entries = target.getAsJsonObject(key);
        source.getAsJsonObject(key).entrySet().forEach(entry -> {
            if (!entries.has(entry.getKey())) entries.add(entry.getKey(), entry.getValue().deepCopy());
        });
    }

    /** JsonCompat.Merge recursively merges objects, appends arrays and lets child scalar values win. */
    private static void mergeJson(JsonObject target, JsonObject child) {
        child.entrySet().forEach(entry -> {
            String key = entry.getKey();
            var source = entry.getValue();
            var previous = target.get(key);
            if (previous instanceof JsonObject object && source instanceof JsonObject incoming) mergeJson(object, incoming);
            else if (previous instanceof JsonArray array && source instanceof JsonArray incoming) array.addAll(incoming.deepCopy());
            else target.add(key, source.deepCopy());
        });
    }

    public Path gameDirectory(Instance instance, boolean isolated) {
        return isolated ? instance.directory() : root;
    }

    public Path root() {
        return root;
    }

    Instance instance(String id) throws IOException {
        return new Instance(id, root.resolve("versions").resolve(fileName(id)));
    }

    void fetch(Download file) throws IOException, InterruptedException {
        fetch(file, false);
    }

    private void fetch(Download file, boolean refresh) throws IOException, InterruptedException {
        if (!refresh && Files.isRegularFile(file.target()) && matches(file)) {
            return;
        }
        if (file.uri().toString().isEmpty()) {
            throw new IOException("缺少安装器生成的文件 " + file.target().getFileName() + "，请重新安装对应组件");
        }
        if (!"https".equalsIgnoreCase(file.uri().getScheme()) || file.uri().getHost() == null) {
            throw new IOException("下载地址必须使用 HTTPS");
        }
        checkWriteSpace(file.target(), file.size());
        Files.createDirectories(file.target().getParent());
        Path pending = Files.createTempFile(file.target().getParent(), "download-", ".part");
        IOException last = null;
        try {
            // Stage verified copies so an installer cannot write through to an existing instance.
            if (!refresh && !root.equals(sourceRoot) && !file.digest().isBlank()
                    && (file.target().startsWith(root.resolve("libraries")) || file.target().startsWith(root.resolve("versions")))) {
                var cached = sourceRoot.resolve(root.relativize(file.target()));
                if (Files.isRegularFile(cached) && (file.size() < 0 || Files.size(cached) == file.size())) {
                    Files.copy(cached, pending, StandardCopyOption.REPLACE_EXISTING);
                    if (matches(new Download(file.uri(), pending, file.digest(), file.size(), file.algorithm()))) {
                        replace(pending, file.target());
                        return;
                    }
                }
            }
            var policy = preferences.get();
            var sources = new ArrayList<>(file.digest().isBlank() ? List.of(file.uri())
                    : DownloadMirrors.sources(file.uri(), policy.files()));
            if (!DownloadMirrors.isMirror(file.uri()) && policy.protocol() == 0) sources.add(file.uri());
            for (int attempt = 0; attempt < sources.size(); attempt++) {
                var source = sources.get(attempt);
                try {
                    boolean mirror = DownloadMirrors.isMirror(source);
                    var request = policy.configure(HttpRequest.newBuilder(source));
                    if (source.getHost().endsWith(".papermc.io")) request.header("User-Agent", ServerCatalog.AGENT);
                    if (policy.protocol() == 0 && attempt == sources.size() - 1 && attempt > 0) {
                        request.version(HttpClient.Version.HTTP_1_1);
                    }
                    var response = download(request.build(), pending, file.target(), mirror ? 15 : 60);
                    if (response.statusCode() != 200) {
                        throw new IOException("HTTP " + response.statusCode());
                    }
                    if (!matches(new Download(file.uri(), pending, file.digest(), file.size(), file.algorithm()))) {
                        throw new IOException("文件校验失败");
                    }
                    replace(pending, file.target());
                    return;
                } catch (IOException e) {
                    last = e;
                    LOG.log(Level.FINE, "Download failed: " + source, e);
                }
            }
            throw new IOException("下载 " + file.target().getFileName() + " 失败：" + last.getMessage(), last);
        } finally {
            Files.deleteIfExists(pending);
        }
    }

    private HttpResponse<Path> download(HttpRequest request, Path pending, Path target, int pollSeconds)
            throws IOException, InterruptedException {
        var transfer = client.sendAsync(request, TaskIo.download(pending, target,
                java.nio.file.StandardOpenOption.WRITE, java.nio.file.StandardOpenOption.TRUNCATE_EXISTING));
        try {
            long size = 0;
            while (true) {
                try {
                    return transfer.get(TaskIo.limitedDownload() ? Math.max(120, pollSeconds) : pollSeconds, TimeUnit.SECONDS);
                } catch (TimeoutException e) {
                    long written = Files.size(pending);
                    if (written <= size) {
                        throw new IOException("文件传输超时", e);
                    }
                    size = written;
                }
            }
        } catch (ExecutionException e) {
            throw new IOException(e.getCause().getMessage(), e.getCause());
        } finally {
            transfer.cancel(true);
        }
    }

    private static boolean matches(Download file) throws IOException {
        if (file.size() >= 0 && Files.size(file.target()) != file.size()) {
            return false;
        }
        if (file.digest().isEmpty()) {
            return Files.size(file.target()) > 0;
        }
        if (!file.target().getFileName().toString().endsWith(".part")) TaskIo.currentFile(file.target());
        return file.digest().equalsIgnoreCase(fileHash(file.target(), file.algorithm()));
    }

    static String fileHash(Path path, String algorithm) throws IOException {
        try (InputStream input = TaskIo.read(Files.newInputStream(path));
                var digest = new DigestInputStream(input, MessageDigest.getInstance(algorithm))) {
            digest.transferTo(OutputStream.nullOutputStream());
            return HexFormat.of().formatHex(digest.getMessageDigest().digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static void replace(Path source, Path target) throws IOException {
        try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (java.nio.file.AtomicMoveNotSupportedException e) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    static JsonObject readJson(Path path) throws IOException {
        try (var reader = Files.newBufferedReader(path)) {
            return JsonParser.parseReader(reader).getAsJsonObject();
        } catch (RuntimeException e) {
            throw new IOException("无法读取 " + path.getFileName(), e);
        }
    }

    static Path versionJson(Instance instance) {
        return instance.directory().resolve(instance.id() + ".json");
    }

    static Path clientJar(Instance instance) {
        return instance.directory().resolve(instance.id() + ".jar");
    }

    static String string(JsonObject object, String key) {
        var value = object.get(key);
        return value == null || value.isJsonNull() ? "" : value.getAsString();
    }

    static JsonArray array(JsonObject object, String key) {
        var value = object.getAsJsonArray(key);
        return value == null ? new JsonArray() : value;
    }

    static Path resolve(Path base, String relative) throws IOException {
        Path path = base.resolve(relative).normalize();
        if (!path.startsWith(base) || path.equals(base)) {
            throw new IOException("无效的文件路径：" + relative);
        }
        return path;
    }

    static String fileName(String value) throws IOException {
        if (value.isBlank() || value.matches(".*[<>:\"/\\\\|?*\\p{Cntrl}].*")
                || value.endsWith(".") || value.endsWith(" ")) {
            throw new IOException("无效的文件名：" + value);
        }
        return value;
    }

    Path libraryPath(JsonObject artifact) throws IOException {
        return resolve(root.resolve("libraries"), string(artifact, "path"));
    }

    static String mavenPath(String coordinate) throws IOException {
        String[] parts = coordinate.split(":", -1);
        if (parts.length < 3 || parts.length > 4) {
            throw new IOException("无效的库名称：" + coordinate);
        }
        return parts[0].replace('.', '/') + "/" + parts[1] + "/" + parts[2] + "/" + parts[1] + "-"
                + parts[2] + (parts.length == 4 ? "-" + parts[3] : "") + ".jar";
    }

    static JsonObject nativeDownload(JsonObject library) throws IOException {
        var natives = library.getAsJsonObject("natives");
        var downloads = library.getAsJsonObject("downloads");
        if (natives == null) return null;
        String classifier = string(natives, platform()).replace("${arch}", System.getProperty("os.arch").contains("64") ? "64" : "32");
        if (classifier.isBlank()) return null;
        if (downloads == null) {
            String path = mavenPath(string(library, "name") + ":" + classifier);
            String repository = string(library, "url");
            var file = new JsonObject();
            file.addProperty("path", path);
            file.addProperty("url", URI.create(repository.isBlank() ? LIBRARY_HOST : repository).resolve(path).toString());
            return file;
        }
        if (!downloads.has("classifiers")) return null;
        var file = downloads.getAsJsonObject("classifiers").getAsJsonObject(classifier);
        if (file == null || !string(file, "path").isBlank()) return file;
        var artifact = file.deepCopy();
        artifact.addProperty("path", mavenPath(string(library, "name") + ":" + classifier));
        return artifact;
    }

    static String platform() {
        String os = System.getProperty("os.name").toLowerCase(Locale.ROOT);
        return os.startsWith("windows") ? "windows" : os.startsWith("mac") ? "osx" : "linux";
    }

    static boolean libraryApplies(JsonObject library) {
        if (library.has("clientreq") && !library.get("clientreq").getAsBoolean()) return false;
        if (!rulesAllow(library, Map.of())) {
            return false;
        }
        String[] coordinate = string(library, "name").split(":", -1);
        if (coordinate.length != 4 || !coordinate[3].startsWith("natives-")) {
            return true;
        }
        String classifier = coordinate[3];
        String arch = System.getProperty("os.arch").toLowerCase(Locale.ROOT);
        boolean arm = arch.equals("aarch64") || arch.equals("arm64");
        boolean x86 = arch.equals("x86") || arch.matches("i[3-6]86");
        if (classifier.endsWith("-arm64")) {
            return arm;
        }
        if (classifier.endsWith("-x86")) {
            return x86;
        }
        if (classifier.endsWith("-arm32")) {
            return arch.equals("arm");
        }
        return !arm && !x86 && !arch.equals("arm");
    }

    static boolean rulesAllow(JsonObject item, Map<String, Boolean> features) {
        if (!item.has("rules")) {
            return true;
        }
        boolean allowed = false;
        for (var element : array(item, "rules")) {
            var rule = element.getAsJsonObject();
            var os = rule.getAsJsonObject("os");
            if (os != null && ((os.has("name") && !platform().equals(string(os, "name")))
                    || (os.has("version") && !java.util.regex.Pattern.compile(string(os, "version"))
                            .matcher(System.getProperty("os.version")).find())
                    || (os.has("arch") && !architectureMatches(string(os, "arch"))))) {
                continue;
            }
            var required = rule.getAsJsonObject("features");
            if (required != null && !required.entrySet().stream().allMatch(
                    feature -> features.getOrDefault(feature.getKey(), false) == feature.getValue().getAsBoolean())) {
                continue;
            }
            allowed = "allow".equals(string(rule, "action"));
        }
        return allowed;
    }

    private static boolean architectureMatches(String rule) {
        String system = System.getProperty("os.arch");
        return switch (rule) {
            case "x64" -> system.equals("amd64") || system.equals("x86_64") || system.equals("x64");
            case "arm64" -> system.equals("aarch64") || system.equals("arm64");
            case "arm32" -> system.equals("arm") || system.equals("arm32");
            case "x86" -> system.equals("x86") || system.matches("i[3-6]86");
            default -> java.util.regex.Pattern.compile(rule).matcher(system).matches();
        };
    }
}
