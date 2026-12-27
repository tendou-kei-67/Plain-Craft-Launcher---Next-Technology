package io.pclnt.minecraft;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.zip.ZipFile;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;

public final class ForgeInstaller {
    public enum Distribution {
        FORGE("Forge", "https://maven.minecraftforge.net/net/minecraftforge/forge/", "forge", "--installClient"),
        NEOFORGE("NeoForge", "https://maven.neoforged.net/releases/net/neoforged/neoforge/", "neoforge", "--install-client"),
        CLEANROOM("Cleanroom", "https://github.com/CleanroomMC/Cleanroom/releases/download/", "cleanroom", "--installClient");

        public final String title;
        final String repository;
        final String artifact;
        final String command;

        Distribution(String title, String repository, String artifact, String command) {
            this.title = title;
            this.repository = repository;
            this.artifact = artifact;
            this.command = command;
        }
    }

    public record Release(Distribution distribution, String version, String coordinate, String sha256, long size) {
        public Release(Distribution distribution, String version, String coordinate) {
            this(distribution, version, coordinate, "", -1);
        }
        public boolean matches(String game, String requested) {
            return version.equals(requested) || coordinate.equals(requested)
                    || coordinate.startsWith(game + "-") && coordinate.substring(game.length() + 1).equals(requested);
        }

        @Override public String toString() {
            return version;
        }
    }

    private final HttpClient client;
    private final VanillaInstaller vanilla;
    private static final String LEGACY_NEO_REPOSITORY = "https://maven.neoforged.net/releases/net/neoforged/forge/";

    public ForgeInstaller(HttpClient client, VanillaInstaller vanilla) {
        this.client = client;
        this.vanilla = vanilla;
    }

    public List<Release> releases(Distribution distribution, String game) throws IOException, InterruptedException {
        return listReleases(client,distribution,game);
    }

    static List<Release> listReleases(HttpClient client,Distribution distribution,String game) throws IOException,InterruptedException {
        if (distribution == Distribution.CLEANROOM) return CleanroomCatalog.releases(client, game);
        String neoPrefix = neoPrefix(game);
        if (distribution == Distribution.NEOFORGE && neoPrefix.isEmpty()) {
            return List.of();
        }
        var releases = DownloadMirrors.read(client, URI.create(repository(distribution, game) + "maven-metadata.xml"),
                body -> parseReleases(distribution, game, neoPrefix, body));
        if (releases == null) throw new IOException("找不到 " + distribution.title + " 版本列表");
        return releases;
    }

    static List<Release> parseReleases(Distribution distribution, String game, String neoPrefix, String body)
            throws IOException {
        try {
            var parser = DocumentBuilderFactory.newInstance();
            parser.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            parser.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            parser.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            var xml = parser.newDocumentBuilder().parse(new org.xml.sax.InputSource(new java.io.StringReader(body)));
            if (!xml.getDocumentElement().getTagName().equals("metadata")) {
                throw new IOException("Maven 版本列表格式无效");
            }
            var versions = xml.getElementsByTagName("version");
            var releases = new LinkedHashMap<String, Release>();
            for (int index = 0; index < versions.getLength(); index++) {
                String coordinate = versions.item(index).getTextContent().strip();
                if ((distribution == Distribution.FORGE || legacyNeo(distribution, game))
                        && coordinate.startsWith(game + "-")) {
                    String version = coordinate.substring(game.length() + 1);
                    // Old Forge uses Maven branch suffixes such as -1.7.10, -mc172 and -1.9.0.
                    if (version.matches("[0-9]+(?:\\.[0-9]+)*(?:-[A-Za-z0-9][A-Za-z0-9._-]*)?")) {
                        String number = version.split("-", 2)[0];
                        releases.putIfAbsent(number, new Release(distribution, number, coordinate));
                    }
                } else if (distribution == Distribution.NEOFORGE && !legacyNeo(distribution, game)
                        && coordinate.startsWith(neoPrefix)
                        && coordinate.matches("[0-9][0-9.]*(?:-beta)?")) {
                    releases.putIfAbsent(coordinate, new Release(distribution, coordinate, coordinate));
                }
            }
            return releases.values().stream().sorted((first, second) -> compareVersions(second.version(), first.version())).toList();
        } catch (javax.xml.parsers.ParserConfigurationException | org.xml.sax.SAXException e) {
            throw new IOException(distribution.title + " 版本列表格式无效", e);
        }
    }

    private static int compareVersions(String first, String second) {
        var left = first.split("-", 2)[0].split("\\.");
        var right = second.split("-", 2)[0].split("\\.");
        for (int i = 0; i < Math.max(left.length, right.length); i++) {
            var a = i < left.length ? new java.math.BigInteger(left[i]) : java.math.BigInteger.ZERO;
            var b = i < right.length ? new java.math.BigInteger(right[i]) : java.math.BigInteger.ZERO;
            int difference = a.compareTo(b);
            if (difference != 0) return difference;
        }
        return Boolean.compare(!first.contains("-"), !second.contains("-"));
    }

    private static boolean legacyNeo(Distribution distribution, String game) {
        return distribution == Distribution.NEOFORGE && "1.20.1".equals(game);
    }

    static String repository(Distribution distribution, String game) {
        return legacyNeo(distribution, game) ? LEGACY_NEO_REPOSITORY : distribution.repository;
    }

    private static String neoPrefix(String game) {
        var segments = game.split("\\.");
        if (!game.matches("[0-9]+\\.[0-9]+(?:\\.[0-9]+)?")) {
            return "";
        }
        if (segments[0].equals("1")) {
            return segments[1] + "." + (segments.length == 3 ? segments[2] : "0") + ".";
        }
        return game + ".";
    }

    public VanillaInstaller.Instance install(VanillaCatalog.Version game, Release release,
                                             BiConsumer<Integer, Integer> progress)
            throws IOException, InterruptedException {
        var distribution = release.distribution();
        String coordinate = VanillaInstaller.fileName(release.coordinate());
        boolean cleanroom = distribution == Distribution.CLEANROOM;
        if (cleanroom && (!CleanroomCatalog.GAME.equals(game.id()) || !CleanroomCatalog.validTag(coordinate))) {
            throw new IOException("Cleanroom 仅支持 Minecraft " + CleanroomCatalog.GAME);
        }
        boolean legacyNeo = legacyNeo(distribution, game.id());
        String artifact = legacyNeo ? "forge" : distribution.artifact;
        String name = artifact + "-" + coordinate + "-installer.jar";
        var url = URI.create(repository(distribution, game.id()) + coordinate + "/" + name);
        var root = vanilla.root();
        var cache = root.resolve(".pcl-nt-cache").resolve("installers");
        var jar = cache.resolve(legacyNeo ? "neo-" + name : name);
        progress.accept(0, 0);
        TaskIo.stage("forge-download", "下载 " + distribution.title + " 主文件", 0, 1);
        if (cleanroom) vanilla.fetchRelease(url, jar, release.sha256(), release.size());
        else vanilla.fetchVerified(url, jar);
        TaskIo.stage("forge-download", "下载 " + distribution.title + " 主文件", 1, 1);
        TaskIo.stage("forge-analyze", "分析 " + distribution.title + " 支持库文件", 0, 1);
        var profile = installerProfile(jar, game.id());
        JsonObject expected = profile.version();
        String id = VanillaInstaller.string(expected, "id");
        String parent = VanillaInstaller.string(expected, "inheritsFrom");
        boolean standalone = cleanroom && parent.isEmpty() && expected.get("downloads") instanceof JsonObject downloads
                && downloads.get("client") instanceof JsonObject && game.id().equals(VanillaInstaller.string(profile.install(), "minecraft"));
        if ((!standalone && !game.id().equals(parent)) || id.equalsIgnoreCase(game.id())) {
            throw new IOException("安装器中的游戏版本与所选版本不一致");
        }
        if (cleanroom && !coordinate.equals(CleanroomCatalog.version(expected))) {
            throw new IOException("安装器中的 Cleanroom 版本与所选版本不一致");
        }
        var instance = vanilla.instance(id);
        TaskIo.stage("forge-analyze", "分析 " + distribution.title + " 支持库文件", 1, 1);
        var base = vanilla.install(game, (completed, total) -> progress.accept(completed, total + 1));
        if (profile.legacy()) {
            TaskIo.stage("forge-install", "安装 Forge（方式 B）", 0, 1);
            extractLegacy(jar, profile.install(), root.resolve("libraries"));
            TaskIo.stage("forge-install", "安装 Forge（方式 B）", 1, 1);
            vanilla.installLibraries(expected, (done, total) -> {
                TaskIo.stage("forge-libraries", "下载 Forge 支持库文件", done, total);
                progress.accept(done, total + 1);
            });
            VanillaInstaller.publishVersion(instance, expected);
            progress.accept(1, 1);
            return instance;
        }
        var baseProfile = VanillaInstaller.readJson(VanillaInstaller.versionJson(base));
        var javaVersion = baseProfile.getAsJsonObject("javaVersion");
        int required = javaVersion == null ? 8 : javaVersion.get("majorVersion").getAsInt();
        var cleanroomEntry = cleanroom ? cleanroomEntry(jar) : null;
        if (cleanroomEntry != null) required = cleanroomEntry.javaMajor();
        var executable = GameLaunch.javaExecutable(required, vanilla);
        var profileFile = root.resolve("launcher_profiles.json");
        if ((cleanroomEntry == null || !cleanroomEntry.clientMode()) && Files.notExists(profileFile)) {
            Files.writeString(profileFile, "{\"profiles\":{},\"settings\":{}}", java.nio.file.StandardOpenOption.CREATE_NEW);
        }
        var log = cache.resolve(distribution.artifact + "-" + coordinate + ".log");
        var temporary = Files.createDirectories(cache.resolve("tmp"));
        var versionFile = VanillaInstaller.versionJson(instance);
        byte[] original = Files.exists(versionFile) ? Files.readAllBytes(versionFile) : null;
        TaskIo.stage("forge-libraries", "下载 " + distribution.title + " 支持库文件", 0, 1);
        TaskIo.stage("forge-install", "安装 " + distribution.title + (distribution == Distribution.FORGE ? "（方式 A）" : ""), 0, 1);
        var command = new ArrayList<>(List.of(executable.toString(), "-Djava.awt.headless=true", "-Djava.io.tmpdir=" + temporary,
                "-jar", jar.toString()));
        if (cleanroomEntry != null && cleanroomEntry.clientMode()) {
            command.addAll(List.of("client", "--version", coordinate, "--dir", root.toString(), "--no-gui",
                    "--no-profile", "--no-provision-java", "--full"));
        } else {
            command.addAll(List.of(legacyNeo ? "--installClient" : distribution.command, root.toString()));
        }
        var process = new ProcessBuilder(command)
                .directory(cache.toFile()).redirectErrorStream(true).redirectOutput(log.toFile()).start();
        boolean success = false;
        try {
            if (!process.waitFor(12, TimeUnit.MINUTES)) {
                throw new IOException(distribution.title + " 安装超时。日志：" + log);
            }
            if (process.exitValue() != 0 || !Files.isRegularFile(versionFile)) {
                throw new IOException(distribution.title + " 安装失败。日志：" + log);
            }
            var installed = VanillaInstaller.readJson(versionFile);
            if (!id.equals(VanillaInstaller.string(installed, "id"))
                    || !parent.equals(VanillaInstaller.string(installed, "inheritsFrom"))) {
                throw new IOException("安装器生成了无效的版本配置。日志：" + log);
            }
            if (cleanroom) {
                String loader = CleanroomCatalog.version(installed);
                if (!loader.equals(coordinate)) throw new IOException("Cleanroom 安装器生成了不同加载器版本：" + loader);
                installed.addProperty("clientVersion", game.id());
                if (standalone) {
                    if (!expected.get("downloads").equals(installed.get("downloads"))) throw new IOException("Cleanroom 安装器生成了不同的客户端信息");
                    ensureStandaloneClient(installed, instance, baseProfile, base);
                }
                VanillaInstaller.publishVersion(instance, installed);
            }
            success = true;
            TaskIo.stage("forge-libraries", "下载 " + distribution.title + " 支持库文件", 1, 1);
            TaskIo.stage("forge-install", "安装 " + distribution.title + (distribution == Distribution.FORGE ? "（方式 A）" : ""), 1, 1);
            progress.accept(1, 1);
            return instance;
        } finally {
            if (process.isAlive()) {
                process.descendants().forEach(ProcessHandle::destroyForcibly);
                process.destroyForcibly();
                process.onExit().join();
            }
            if (!success) {
                if (original == null) {
                    Files.deleteIfExists(versionFile);
                } else {
                    Files.write(versionFile, original);
                }
            }
        }
    }

    private static void ensureStandaloneClient(JsonObject metadata, VanillaInstaller.Instance target, JsonObject vanillaMetadata,
                                               VanillaInstaller.Instance vanilla) throws IOException {
        var client = metadata.getAsJsonObject("downloads").getAsJsonObject("client");
        String sha1 = VanillaInstaller.string(client, "sha1");
        if (!sha1.matches("[0-9a-fA-F]{40}")) throw new IOException("Cleanroom 客户端信息缺少有效的 SHA-1");
        var destination = VanillaInstaller.clientJar(target);
        if (Files.isRegularFile(destination) && sha1.equalsIgnoreCase(VanillaInstaller.fileHash(destination, "SHA-1"))) return;
        var vanillaClient = vanillaMetadata.getAsJsonObject("downloads").getAsJsonObject("client");
        if (!sha1.equalsIgnoreCase(VanillaInstaller.string(vanillaClient, "sha1"))) {
            throw new IOException("Cleanroom 安装器未生成所需的客户端 JAR");
        }
        // The vanilla install has already verified its JAR against this same hash.
        var pending = Files.createTempFile(destination.getParent(), "cleanroom-client-", ".part");
        try {
            Files.copy(VanillaInstaller.clientJar(vanilla), pending, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            VanillaInstaller.replace(pending, destination);
        } finally {
            Files.deleteIfExists(pending);
        }
    }

    private record CleanroomEntry(int javaMajor, boolean clientMode) {}

    private static CleanroomEntry cleanroomEntry(Path jar) throws IOException {
        try (var archive = new java.util.jar.JarFile(jar.toFile())) {
            var manifest = archive.getManifest();
            String main = manifest == null ? null : manifest.getMainAttributes().getValue("Main-Class");
            var entry = main == null ? null : archive.getJarEntry(main.replace('.', '/') + ".class");
            if (entry == null) throw new IOException("安装器缺少可执行入口");
            try (var input = new java.io.DataInputStream(archive.getInputStream(entry))) {
                if (input.readInt() != 0xcafebabe) throw new IOException("安装器入口格式无效");
                input.readUnsignedShort();
                return new CleanroomEntry(Math.max(8, input.readUnsignedShort() - 44), "com.cleanroommc.installer.Main".equals(main));
            }
        }
    }

    record InstallerProfile(JsonObject version, JsonObject install, boolean legacy) {}

    static InstallerProfile installerProfile(Path jar, String game) throws IOException {
        try (var zip = new ZipFile(jar.toFile())) {
            JsonObject install = readEntry(zip, "install_profile.json");
            JsonObject profile;
            var version = zip.getEntry("version.json");
            if (version != null) {
                profile = readEntry(zip, "version.json");
            } else if (install.get("versionInfo") instanceof JsonObject embedded) {
                profile = embedded.deepCopy();
            } else if (!VanillaInstaller.string(install, "json").isBlank()) {
                profile = readEntry(zip, VanillaInstaller.string(install, "json").replaceFirst("^/+", ""));
            } else {
                throw new IOException("安装器未提供版本配置（version.json 或 versionInfo）");
            }
            boolean legacy = install.has("install") || !install.has("processors");
            String parent = VanillaInstaller.string(profile, "inheritsFrom");
            String declared = install.get("install") instanceof JsonObject info
                    ? VanillaInstaller.string(info, "minecraft") : VanillaInstaller.string(install, "minecraft");
            if (!declared.isBlank() && !declared.equals(game) || !parent.isBlank() && !parent.equals(game)) {
                throw new IOException("安装器中的游戏版本与所选版本不一致");
            }
            if (legacy && parent.isBlank()) profile.addProperty("inheritsFrom", game);
            VanillaInstaller.fileName(VanillaInstaller.string(profile, "id"));
            return new InstallerProfile(profile, install, legacy);
        } catch (com.google.gson.JsonParseException | IllegalStateException e) {
            throw new IOException("安装器中的版本配置无效", e);
        }
    }

    private static JsonObject readEntry(ZipFile zip, String name) throws IOException {
        var entry = zip.getEntry(name);
        if (entry == null || entry.isDirectory()) throw new IOException("安装器缺少 " + name);
        try (var reader = new InputStreamReader(zip.getInputStream(entry), StandardCharsets.UTF_8)) {
            return JsonParser.parseReader(reader).getAsJsonObject();
        }
    }

    static void extractLegacy(Path jar, JsonObject profile, Path libraries) throws IOException, InterruptedException {
        try (var zip = new ZipFile(jar.toFile())) {
            if (profile.get("install") instanceof JsonObject install) {
                String path = VanillaInstaller.mavenPath(VanillaInstaller.string(install, "path"));
                extract(zip, VanillaInstaller.string(install, "filePath"), VanillaInstaller.resolve(libraries, path));
            } else {
                var entries = zip.entries();
                while (entries.hasMoreElements()) {
                    var entry = entries.nextElement();
                    if (!entry.isDirectory() && entry.getName().startsWith("maven/")) {
                        extract(zip, entry.getName(), VanillaInstaller.resolve(libraries, entry.getName().substring(6)));
                    }
                }
            }
        }
    }

    private static void extract(ZipFile zip, String name, Path target) throws IOException, InterruptedException {
        if (Thread.interrupted()) throw new InterruptedException();
        var entry = zip.getEntry(name);
        if (entry == null || entry.isDirectory()) throw new IOException("安装器缺少安装文件 " + name);
        Files.createDirectories(target.getParent());
        Path pending = Files.createTempFile(target.getParent(), "forge-", ".part");
        try {
            try (var in = TaskIo.read(zip.getInputStream(entry)); var out = TaskIo.write(Files.newOutputStream(pending))) {
                in.transferTo(out);
            }
            try {
                Files.move(pending, target, java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            } catch (java.nio.file.AtomicMoveNotSupportedException e) {
                Files.move(pending, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(pending);
        }
    }
}
