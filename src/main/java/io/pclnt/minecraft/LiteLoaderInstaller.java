package io.pclnt.minecraft;

import com.google.gson.*;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.*;
import java.time.Instant;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Predicate;
import java.util.zip.ZipFile;

/** LiteLoader profiles follow the original PCL component metadata and LaunchWrapper installation. */
public final class LiteLoaderInstaller {
    private static final URI INDEX = URI.create("https://dl.liteloader.com/versions/versions.json");
    private static final URI REPOSITORY = URI.create("https://dl.liteloader.com/versions/");
    private final HttpClient client;
    private final VanillaInstaller vanilla;

    public record Release(String game, String version, String tweakClass, String md5, URI artifact,
                          boolean preview, Instant published, JsonArray libraries) {
        public Release { libraries = libraries.deepCopy(); }
        @Override public JsonArray libraries() { return libraries.deepCopy(); }
    }

    public LiteLoaderInstaller(HttpClient client, VanillaInstaller vanilla) {
        this.client = client;
        this.vanilla = vanilla;
    }

    public static boolean supported(String game) {
        return game.matches("1\\.(?:7|8|9|10|11|12)(?:\\.[0-9]+)?");
    }

    public List<Release> releases(String game) throws IOException, InterruptedException {
        if (!supported(game)) return List.of();
        var releases = DownloadMirrors.read(client, INDEX, body -> parse(JsonParser.parseString(body).getAsJsonObject(), game));
        if (releases == null) throw new IOException("找不到 LiteLoader 版本列表");
        return releases;
    }

    static List<Release> parse(JsonObject index, String game) throws IOException {
        try {
            if (!(index.get("versions") instanceof JsonObject versions)) throw new IOException("LiteLoader 版本列表格式无效");
            if (!(versions.get(game) instanceof JsonObject metadata)) return List.of();
            var channel = metadata.get("artefacts") instanceof JsonObject stable ? stable : metadata.getAsJsonObject("snapshots");
            if (channel == null || !(channel.get("com.mumfrey:liteloader") instanceof JsonObject files)
                    || !(files.get("latest") instanceof JsonObject latest)) return List.of();
            String version = VanillaInstaller.fileName(VanillaInstaller.string(latest, "version"));
            String file = VanillaInstaller.fileName(VanillaInstaller.string(latest, "file"));
            String tweak = VanillaInstaller.string(latest, "tweakClass");
            String md5 = VanillaInstaller.string(latest, "md5");
            if (!file.endsWith(".jar") || !md5.matches("(?i)[a-f0-9]{32}") || !tweak.matches("[\\w.$]+"))
                throw new IOException("LiteLoader 版本缺少有效的文件或校验信息");
            boolean ivy = metadata.get("repo") instanceof JsonObject repo && "ivy".equals(VanillaInstaller.string(repo,"type"));
            // Legacy releases are mirrored under the Minecraft version rather than the _04 revision.
            URI artifact = REPOSITORY.resolve("com/mumfrey/liteloader/" + (ivy ? game : version) + "/" + file);
            var libraries = VanillaInstaller.array(latest, "libraries").deepCopy();
            for (var entry : libraries) {
                var library = entry.getAsJsonObject();
                String repository = VanillaInstaller.string(library, "url");
                if (repository.isBlank() && VanillaInstaller.string(library,"name").startsWith("org.ow2.asm:")) {
                    repository = "https://repo.maven.apache.org/maven2/";
                    library.addProperty("url",repository);
                }
                if (repository.startsWith("http://")) library.addProperty("url", "https://" + repository.substring(7));
            }
            long timestamp = latest.has("timestamp") ? latest.get("timestamp").getAsLong() : 0;
            return List.of(new Release(game, version, tweak, md5, artifact,
                    "snapshot".equalsIgnoreCase(VanillaInstaller.string(latest,"stream")), Instant.ofEpochSecond(timestamp), libraries));
        } catch (RuntimeException malformed) {
            throw new IOException("LiteLoader 版本列表格式无效", malformed);
        }
    }

    public VanillaInstaller.Instance install(VanillaCatalog.Version game, Release lite,
            ForgeInstaller.Release forge, OptiFineInstaller.Release optiFine, Predicate<VanillaInstaller.Instance> isolated,
            BiConsumer<Integer,Integer> progress) throws IOException, InterruptedException {
        if (!game.id().equals(lite.game()) || !supported(game.id()) || !lite.md5().matches("(?i)[a-f0-9]{32}"))
            throw new IOException("LiteLoader 与所选 Minecraft 版本不匹配");
        if (forge != null && forge.distribution() != ForgeInstaller.Distribution.FORGE)
            throw new IOException("LiteLoader 与此加载器不兼容");
        VanillaInstaller.Instance base;
        if (optiFine != null) {
            var opti = new OptiFineInstaller(client, vanilla);
            base = forge == null ? opti.install(game, optiFine, progress) : opti.installWithForge(game, optiFine, forge, progress);
        } else base = forge == null ? vanilla.install(game, progress) : new ForgeInstaller(client, vanilla).install(game, forge, progress);
        return installOn(game.id(), base, lite, isolated,
                optiFine != null && forge != null ? optiFine.file() : "", progress);
    }

    VanillaInstaller.Instance installOn(String game, VanillaInstaller.Instance base, Release lite,
            Predicate<VanillaInstaller.Instance> isolated, String optiFineMod, BiConsumer<Integer,Integer> progress)
            throws IOException, InterruptedException {
        if (!game.equals(lite.game()) || !game.equals(vanilla.describe(base).gameVersion()))
            throw new IOException("LiteLoader 的前置实例版本不匹配");
        TaskIo.stage("liteloader-install", "安装 LiteLoader", 0, 1);
        var instance = vanilla.instance(base.id() + "-LiteLoader");
        var profile = profile(game, base.id(), instance.id(), lite);
        resolveLibraries(profile);
        TaskIo.stage("liteloader-install", "安装 LiteLoader", 1, 1);
        vanilla.installLibraries(profile, (done,total) -> {
            TaskIo.stage("liteloader-libraries", "下载 LiteLoader 支持库文件", total == 0 ? 1 : done, Math.max(1,total));
            progress.accept(done,total + 1);
        });
        var libraries = profile.getAsJsonArray("libraries");
        var artifact = libraries.get(libraries.size() - 1).getAsJsonObject().getAsJsonObject("downloads").getAsJsonObject("artifact");
        Path file = vanilla.libraryPath(artifact);
        try (var zip = new ZipFile(file.toFile())) {
            if (zip.getEntry(lite.tweakClass().replace('.', '/') + ".class") == null)
                throw new IOException("LiteLoader 文件缺少启动组件");
        }
        artifact.addProperty("sha1", VanillaInstaller.fileHash(file, "SHA-1"));
        artifact.addProperty("size", Files.size(file));
        if (!optiFineMod.isBlank()) copyOptiFine(base, instance, optiFineMod, isolated.test(instance));
        VanillaInstaller.publishVersion(instance, profile);
        progress.accept(1,1);
        return instance;
    }

    private void resolveLibraries(JsonObject profile) throws IOException, InterruptedException {
        for (var entry : profile.getAsJsonArray("libraries")) {
            var library = entry.getAsJsonObject();
            String repository = VanillaInstaller.string(library,"url");
            if (!repository.equals("https://repo.maven.apache.org/maven2/") || library.has("downloads")) continue;
            String path = VanillaInstaller.mavenPath(VanillaInstaller.string(library,"name"));
            URI url = URI.create(repository).resolve(path);
            String hash = DownloadMirrors.read(client,URI.create(url + ".sha1"),body -> {
                String value = body.strip();
                if (!value.matches("(?i)[a-f0-9]{40}")) throw new IOException("依赖库的 SHA-1 信息无效");
                return value;
            });
            if (hash == null) throw new IOException("找不到 LiteLoader 依赖库的校验信息");
            var artifact = new JsonObject(); artifact.addProperty("path",path); artifact.addProperty("url",url.toString());
            artifact.addProperty("sha1",hash);
            var downloads = new JsonObject(); downloads.add("artifact",artifact); library.add("downloads",downloads);
        }
    }

    static JsonObject profile(String game, String parent, String id, Release lite) throws IOException {
        var profile = new JsonObject();
        profile.addProperty("id", VanillaInstaller.fileName(id));
        profile.addProperty("inheritsFrom", VanillaInstaller.fileName(parent));
        profile.addProperty("jar", VanillaInstaller.fileName(game));
        profile.addProperty("clientVersion", game);
        profile.addProperty("mainClass", "net.minecraft.launchwrapper.Launch");
        profile.addProperty("type", "release");
        profile.addProperty("time", lite.published().toString());
        profile.addProperty("releaseTime", lite.published().toString());
        profile.addProperty("minimumLauncherVersion", 18);
        var arguments = new JsonObject();
        var gameArguments = new JsonArray(); gameArguments.add("--tweakClass"); gameArguments.add(lite.tweakClass());
        arguments.add("game", gameArguments); profile.add("arguments", arguments);
        var libraries = lite.libraries();
        String coordinate = "com.mumfrey:liteloader:" + VanillaInstaller.fileName(lite.version());
        var library = new JsonObject(); library.addProperty("name", coordinate);
        library.addProperty("url", REPOSITORY.toString());
        var artifact = new JsonObject(); artifact.addProperty("path", VanillaInstaller.mavenPath(coordinate));
        artifact.addProperty("url", lite.artifact().toString()); artifact.addProperty("md5", lite.md5());
        var downloads = new JsonObject(); downloads.add("artifact",artifact); library.add("downloads",downloads);
        libraries.add(library); profile.add("libraries",libraries);
        return profile;
    }

    private void copyOptiFine(VanillaInstaller.Instance base, VanillaInstaller.Instance target, String name, boolean isolated)
            throws IOException, InterruptedException {
        VanillaInstaller.fileName(name);
        Path source = base.directory().resolve("mods").resolve(name);
        if (!Files.isRegularFile(source)) throw new IOException("找不到组合安装的 OptiFine 文件");
        Path directory = Files.createDirectories(vanilla.gameDirectory(target, isolated).resolve("mods"));
        Path destination = directory.resolve(name);
        if (Files.exists(destination)) {
            if (Files.mismatch(source,destination) != -1) throw new IOException("模组文件夹已有内容不同的同名 OptiFine 文件");
            return;
        }
        Path pending = Files.createTempFile(directory,"optifine-",".part");
        try {
            if (Thread.interrupted()) throw new InterruptedException();
            try (var in = TaskIo.read(Files.newInputStream(source)); var out = TaskIo.write(Files.newOutputStream(pending))) {
                in.transferTo(out);
            }
            VanillaInstaller.replace(pending,destination);
        } finally { Files.deleteIfExists(pending); }
    }
}
