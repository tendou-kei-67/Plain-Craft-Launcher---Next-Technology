package io.pclnt.minecraft;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.io.IOException;
import java.net.URI;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.charset.StandardCharsets;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

public final class ModpackExport {
    public enum Content {
        MODS("模组", "mods"), DISABLED_MODS("已禁用的模组", "mods"),
        MOD_SETTINGS("模组设置", "config", "defaultconfigs", "kubejs", "scripts"),
        RESOURCE_PACKS("资源包", "resourcepacks"), SHADERS("光影包", "shaderpacks"),
        GAME_SETTINGS("游戏本体设置", "options.txt", "optionsof.txt", "optionsshaders.txt"),
        SAVES("存档", "saves"), SCREENSHOTS("截图", "screenshots");

        private final String label;
        private final List<String> paths;

        Content(String label, String... paths) {
            this.label = label;
            this.paths = List.of(paths);
        }

        @Override public String toString() { return label; }
    }

    private final VanillaInstaller installer;

    public ModpackExport(VanillaInstaller installer) {
        this.installer = installer;
    }

    public record Request(ModpackExportConfig config, Path output, Path launcher, Path launcherData, Path javaHome,
                          String summary) {}

    @FunctionalInterface public interface ContinueOffline {
        boolean confirm(List<String> failures) throws InterruptedException;
    }

    private record ExportFile(Path source, String entry, BasicFileAttributes attributes) {}

    private static final Set<String> ROOT_CACHES = Set.of("assets", "versions", "libraries", ".pcl-nt-cache");
    private static final Set<String> CACHES = Set.of("structurecachev1", ".fabric", ".git", "avatar-cache", "cosmetic-cache");
    private static final String LAUNCHER_DATA = "PCL-NT-data";
    private static final String LAUNCHER_README = "PCL-NT 使用说明.txt";
    private static final List<String> LAUNCHER_CUSTOM = List.of("Pictures", "Musics", "Custom.xaml", "Logo.png");
    private static final Set<String> PORTABLE_APPEARANCE = Set.of("UiDarkMode", "UiLightColor", "UiDarkColor",
            "UiLauncherTransparent", "UiLauncherLogo", "UiBackgroundOpacity", "UiBackgroundBlur", "UiBackgroundSuit",
            "UiBackgroundColorful", "UiLogoType", "UiLogoLeft", "UiLogoText", "UiCustomType", "UiCustomPreset");
    private static final Set<String> PORTABLE_PCL_SETTINGS = Set.of("Logo", "LogoCustom", "CustomInfo", "DisplayType",
            "VersionArgumentTitle", "VersionArgumentInfo", "VersionRamType", "VersionRamCustom",
            "VersionArgumentJavaRange", "VersionAdvanceDisableModUpdate");

    public boolean hasStandaloneOptiFine(VanillaInstaller.Instance instance) throws IOException {
        var libraries = VanillaInstaller.array(installer.launchVersion(instance).metadata(), "libraries");
        return libraries.asList().stream().map(item -> VanillaInstaller.string(item.getAsJsonObject(), "name"))
                .anyMatch(name -> name.toLowerCase(Locale.ROOT).startsWith("optifine:optifine:"));
    }

    public List<String> write(VanillaInstaller.Instance instance, Path gameDirectory, Request request,
                              CommunityResources catalog, ContinueOffline continueOffline, BiConsumer<String, Double> progress)
            throws IOException, InterruptedException {
        var config = request.config();
        if (config.name().isBlank() || config.version().isBlank()) throw new IOException("整合包名称和版本号不能为空");
        if (config.includeLauncher() && (request.launcher() == null
                || !request.launcher().getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".jar")))
            throw new IOException("缺少 PCL-NT 发布版 JAR");
        var root = gameDirectory.toRealPath();
        var target = request.output().toAbsolutePath().normalize();
        var parent = target.getParent().toRealPath();
        target = parent.resolve(target.getFileName());
        boolean wrapper = config.includeLauncher();
        if (wrapper && !target.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".zip"))
            throw new IOException("附带启动器的整合包须保存为 .zip");
        var index = index(instance, config.name(), config.version());
        if (!request.summary().isBlank()) index.addProperty("summary", request.summary());

        TaskIo.stage("collect", "收集导出内容", 0, 1);
        if (!config.embedResources()) TaskIo.stage("lookup", "联网获取文件信息", -1, 1);
        TaskIo.stage("archive", "生成整合包", -1, 1);
        if (wrapper) TaskIo.stage("wrap", "打包 PCL 启动器", -1, 1);
        progress.accept("检查导出内容", .05);
        var rules = ModpackExportConfig.compile(config.rules());
        var files = new LinkedHashMap<String, ExportFile>();
        boolean bundledJava = config.includeJava() && request.javaHome() != null;
        boolean standaloneOptiFine = hasStandaloneOptiFine(instance);
        for (var file : scan(root, true)) {
            String name = file.entry();
            if (ModpackExportConfig.includes(rules, name) && !name.endsWith("/session.lock")
                    && !(standaloneOptiFine && name.toLowerCase(Locale.ROOT).matches("mods/optifine.*\\.jar"))) {
                add(files, new ExportFile(file.source(), "overrides/" + name, file.attributes()));
            }
        }
        if (bundledJava) {
            var versionRoot = instance.directory().toRealPath();
            var runtime = request.javaHome().toRealPath();
            if (!runtime.startsWith(versionRoot) || runtime.equals(versionRoot)) throw new IOException("Java 不在当前版本文件夹中");
            var prefix = "overrides/" + portable(versionRoot.relativize(runtime)) + "/";
            for (var file : scan(runtime, false)) {
                var key = (prefix + file.entry()).toLowerCase(Locale.ROOT);
                var previous = files.get(key);
                if (previous == null || !previous.source().equals(file.source())) {
                    add(files, new ExportFile(file.source(), prefix + file.entry(), file.attributes()));
                }
            }
        }
        var pclSettings = pclSettings(instance, request.summary(), bundledJava);
        var instanceIcon = instance.directory().resolve("PCL/Logo.png");
        if (Files.isDirectory(instanceIcon.getParent(), LinkOption.NOFOLLOW_LINKS)
                && Files.isRegularFile(instanceIcon, LinkOption.NOFOLLOW_LINKS)
                && !files.containsKey("overrides/pcl/logo.png")) {
            append(files, instanceIcon, "overrides/PCL/Logo.png", false);
        }
        var warnings = new ArrayList<String>();
        var topLevel = wrapper ? new LinkedHashMap<String, ExportFile>() : files;
        for (String value : config.extraPaths()) {
            var source = Path.of(value).normalize();
            if (!source.isAbsolute() || source.getFileName() == null) throw new IOException("追加内容须指定完整文件路径：" + value);
            boolean directory = value.endsWith("/") || value.endsWith("\\");
            if (directory ? !Files.isDirectory(source, LinkOption.NOFOLLOW_LINKS)
                    : !Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS)) {
                warnings.add("未找到追加内容：" + value);
                continue;
            }
            append(topLevel, source, source.getFileName().toString(), directory);
        }
        boolean portableLauncher = wrapper && config.includeLauncherCustom() && request.launcherData() != null;
        if (wrapper) append(topLevel, request.launcher(), request.launcher().getFileName().toString(), false);
        if (portableLauncher) {
            for (String name : LAUNCHER_CUSTOM) {
                var item = request.launcherData().resolve(name);
                if (Files.exists(item, LinkOption.NOFOLLOW_LINKS))
                    append(topLevel, item, LAUNCHER_DATA + "/" + name, Files.isDirectory(item, LinkOption.NOFOLLOW_LINKS));
            }
        }
        Path finalTarget = target;
        if (java.util.stream.Stream.concat(files.values().stream(), topLevel.values().stream())
                .anyMatch(file -> file.source().equals(finalTarget))) {
            throw new IOException("导出目标与输入文件相同，请选择其他位置");
        }
        if (files.containsKey("modrinth.index.json") || wrapper && (topLevel.containsKey("modpack.mrpack")
                || topLevel.containsKey(LAUNCHER_README.toLowerCase(Locale.ROOT)))
                || portableLauncher && topLevel.containsKey((LAUNCHER_DATA + "/appearance.properties").toLowerCase(Locale.ROOT)))
            throw new IOException("追加内容与整合包保留文件重名");

        TaskIo.stage("collect", "收集导出内容", 1, 1);
        progress.accept("查询已托管资源", .23);
        boolean lookUp = !config.embedResources() && catalog != null;
        if (!config.embedResources()) TaskIo.stage("lookup", "联网获取文件信息", 0, 1);
        var referenced = !lookUp ? Set.<String>of()
                : indexHosted(files, index, catalog, config.modrinthOnly(), continueOffline);
        if (!config.embedResources()) TaskIo.stage("lookup", "联网获取文件信息", 1, 1);
        progress.accept("生成整合包", .55);
        var pending = Files.createTempFile(parent, ".pcl-nt-export-", ".part");
        Path inner = null;
        try {
            if (wrapper) inner = Files.createTempFile(parent, ".pcl-nt-mrpack-", ".part");
            try (var zip = new ZipOutputStream(TaskIo.write(Files.newOutputStream(wrapper ? inner : pending)))) {
                zip.putNextEntry(new ZipEntry("modrinth.index.json"));
                zip.write(index.toString().getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
                zip.putNextEntry(new ZipEntry("overrides/PCL/Setup.ini"));
                zip.write(pclSettings.getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
                files.remove("overrides/pcl/setup.ini");
                writeEntries(zip, files, referenced, (file, fraction) -> {
                    TaskIo.stage("archive", "生成整合包", (int) (fraction * 100), 100);
                    progress.accept(file, .55 + fraction * (wrapper ? .28 : .44));
                });
            }
            TaskIo.stage("archive", "生成整合包", 1, 1);
            if (wrapper) {
                TaskIo.stage("wrap", "打包 PCL 启动器", 0, 1);
                try (var zip = new ZipOutputStream(TaskIo.write(Files.newOutputStream(pending)))) {
                    writeEntries(zip, topLevel, Set.of(), (file, fraction) -> {
                        TaskIo.stage("wrap", "打包 PCL 启动器", (int) (fraction * 75), 100);
                        progress.accept(file, .83 + fraction * .12);
                    });
                    writeLauncherInstructions(zip, request.launcher().getFileName().toString(), portableLauncher);
                    if (portableLauncher) writeAppearance(zip, request.launcherData());
                    writeEntry(zip, inner, "modpack.mrpack");
                }
                TaskIo.stage("wrap", "打包 PCL 启动器", 1, 1);
            }
            checkInterrupted();
            VanillaInstaller.replace(pending, target);
            progress.accept("导出完成", 1.0);
            return List.copyOf(warnings);
        } finally {
            Files.deleteIfExists(pending);
            if (inner != null) Files.deleteIfExists(inner);
        }
    }

    private static void writeLauncherInstructions(ZipOutputStream zip, String name, boolean portable) throws IOException {
        String command = "java " + (portable ? "-Dpclnt.dataDir=" + LAUNCHER_DATA + " " : "") + "-jar \"" + name + "\"";
        String instructions = "请解压整个 ZIP，在解压后的目录中使用对应架构的 Java 21 或更新版本运行：\r\n\r\n"
                + command + "\r\n\r\n打开 PCL-NT 后导入同目录的 modpack.mrpack。\r\n";
        zip.putNextEntry(new ZipEntry(LAUNCHER_README));
        zip.write(instructions.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }

    private static void writeAppearance(ZipOutputStream zip, Path directory) throws IOException {
        var path = directory.resolve("appearance.properties");
        var appearance = new Properties();
        if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) && Files.size(path) <= 1024 * 1024) {
            try (var input = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
                appearance.load(input);
            }
            appearance.keySet().retainAll(PORTABLE_APPEARANCE);
        }
        zip.putNextEntry(new ZipEntry(LAUNCHER_DATA + "/appearance.properties"));
        appearance.store(zip, "PCL-NT portable appearance");
        zip.closeEntry();
    }

    private static String pclSettings(VanillaInstaller.Instance instance, String summary, boolean java) throws IOException {
        var output = new LinkedHashMap<String, String>();
        var path = instance.directory().resolve("PCL/Setup.ini");
        if (Files.isDirectory(path.getParent(), LinkOption.NOFOLLOW_LINKS)
                && Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) && Files.size(path) < 1024 * 1024) {
            for (String line : Files.readAllLines(path, StandardCharsets.UTF_8)) {
                int colon = line.indexOf(':');
                if (colon > 0 && PORTABLE_PCL_SETTINGS.contains(line.substring(0, colon)))
                    output.put(line.substring(0, colon), line.substring(colon + 1));
            }
        }
        if (!summary.isBlank()) output.put("CustomInfo", summary.replaceAll("\\R", " "));
        output.put("IsStar", "False");
        if (java) output.put("VersionArgumentJavaV2", "2");
        var lines = new StringBuilder();
        output.forEach((key, value) -> lines.append(key).append(':').append(value).append("\r\n"));
        return lines.toString();
    }

    private static Set<String> indexHosted(Map<String, ExportFile> files, JsonObject index, CommunityResources catalog,
                                           boolean modrinthOnly, ContinueOffline continueOffline)
            throws IOException, InterruptedException {
        boolean curse = !modrinthOnly && catalog.canIdentifyCurseForge();
        var fingerprints = new LinkedHashMap<String, WorldDatapacks.Fingerprint>();
        for (var entry : files.entrySet()) {
            var file = entry.getValue();
            String name = entry.getKey();
            if (name.startsWith("overrides/") && name.matches("overrides/[^/]*(?:mods|packs|openloader|resource)[^/]*/.*"
                    + "\\.(?:zip|rar|jar|disabled|old)")) {
                fingerprints.put(name, WorldDatapacks.fingerprint(file.source(), file.attributes(), curse));
            }
        }
        var all = new ArrayList<>(new java.util.LinkedHashSet<>(fingerprints.values()));
        var failures = new ArrayList<String>();
        var downloads = new LinkedHashMap<String, List<URI>>();
        var sources = curse ? List.of(CommunityResources.Source.CURSEFORGE, CommunityResources.Source.MODRINTH)
                : List.of(CommunityResources.Source.MODRINTH);
        for (var source : sources) {
            try {
                for (int i = 0; i < all.size(); i += 80) {
                    var resolved = catalog.exportDownloads(source, all.subList(i, Math.min(i + 80, all.size())));
                    resolved.forEach((hash, urls) -> downloads.computeIfAbsent(hash, ignored -> new ArrayList<>()).addAll(urls));
                }
            } catch (IOException failure) {
                failures.add(source + "：" + failure.getMessage());
            }
        }
        if (!failures.isEmpty() && !continueOffline.confirm(List.copyOf(failures)))
            throw new IOException("已取消通过本地文件继续导出");
        var referenced = new HashSet<String>();
        for (var entry : fingerprints.entrySet()) {
            var urls = downloads.get(entry.getValue().sha1());
            if (urls == null || urls.isEmpty()) continue;
            var file = files.get(entry.getKey());
            var hashes = new JsonObject();
            hashes.addProperty("sha1", entry.getValue().sha1());
            hashes.addProperty("sha512", sha512(file.source()));
            ensureUnchanged(file);
            var addresses = new JsonArray();
            urls.stream().distinct().forEach(url -> addresses.add(url.toString()));
            var item = new JsonObject();
            item.addProperty("path", file.entry().substring("overrides/".length()));
            item.addProperty("fileSize", file.attributes().size());
            item.add("hashes", hashes);
            item.add("downloads", addresses);
            index.getAsJsonArray("files").add(item);
            referenced.add(entry.getKey());
        }
        return referenced;
    }

    private static String sha512(Path source) throws IOException, InterruptedException {
        try {
            var digest = MessageDigest.getInstance("SHA-512");
            try (var input = new DigestInputStream(Files.newInputStream(source), digest)) {
                var buffer = new byte[64 * 1024];
                while (input.read(buffer) >= 0) checkInterrupted();
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static void ensureUnchanged(ExportFile file) throws IOException {
        var current = Files.readAttributes(file.source(), BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!current.isRegularFile() || current.size() != file.attributes().size()
                || !current.lastModifiedTime().equals(file.attributes().lastModifiedTime())) {
            throw new IOException("导出期间文件已改变：" + file.entry());
        }
    }

    private static void append(Map<String, ExportFile> files, Path source, String entry, boolean directory)
            throws IOException, InterruptedException {
        if (directory) {
            for (var file : scan(source, false))
                add(files, new ExportFile(file.source(), entry + "/" + file.entry(), file.attributes()));
        } else {
            var path = source.toAbsolutePath().normalize();
            var attributes = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!attributes.isRegularFile()) throw new IOException("无法打包该文件：" + source);
            add(files, new ExportFile(path, entry, attributes));
        }
    }

    private static void add(Map<String, ExportFile> files, ExportFile file) throws IOException {
        ModpackInstaller.validateRelativePath(file.entry());
        if (files.putIfAbsent(file.entry().toLowerCase(Locale.ROOT), file) != null)
            throw new IOException("整合包文件重名：" + file.entry());
    }

    private static List<ExportFile> scan(Path root, boolean instance) throws IOException, InterruptedException {
        var files = new ArrayList<ExportFile>();
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override public FileVisitResult preVisitDirectory(Path directory, BasicFileAttributes attributes) {
                if (Thread.currentThread().isInterrupted()) return FileVisitResult.TERMINATE;
                if (!directory.equals(root) && instance) {
                    var name = directory.getFileName().toString().toLowerCase(Locale.ROOT);
                    if (CACHES.contains(name) || directory.getParent().equals(root) && ROOT_CACHES.contains(name))
                        return FileVisitResult.SKIP_SUBTREE;
                }
                return FileVisitResult.CONTINUE;
            }

            @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
                if (Thread.currentThread().isInterrupted()) return FileVisitResult.TERMINATE;
                if (attributes.isRegularFile()) files.add(new ExportFile(file, portable(root.relativize(file)), attributes));
                return FileVisitResult.CONTINUE;
            }
        });
        checkInterrupted();
        return files;
    }

    private static void writeEntries(ZipOutputStream zip, Map<String, ExportFile> files, Set<String> referenced,
                                     BiConsumer<String, Double> progress) throws IOException, InterruptedException {
        int done = 0;
        for (var entry : files.entrySet()) {
            var file = entry.getValue();
            if (!referenced.contains(entry.getKey())) {
                ensureUnchanged(file);
                writeEntry(zip, file.source(), file.entry());
                ensureUnchanged(file);
            }
            progress.accept(file.entry(), (double) ++done / files.size());
        }
    }

    private static void writeEntry(ZipOutputStream zip, Path source, String entry) throws IOException, InterruptedException {
        zip.putNextEntry(new ZipEntry(entry));
        TaskIo.currentFile(source);
        try (var input = TaskIo.read(Files.newInputStream(source, LinkOption.NOFOLLOW_LINKS))) {
            var buffer = new byte[64 * 1024];
            int count;
            while ((count = input.read(buffer)) != -1) {
                checkInterrupted();
                zip.write(buffer, 0, count);
            }
        }
        zip.closeEntry();
    }

    private static String portable(Path path) {
        return path.toString().replace(java.io.File.separatorChar, '/');
    }

    private static void checkInterrupted() throws InterruptedException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
    }

    public void write(VanillaInstaller.Instance instance, String name, String version, Set<Content> included, Path output)
            throws IOException, InterruptedException {
        write(instance, instance.directory(), name, version, included, output);
    }

    public void write(VanillaInstaller.Instance instance, Path gameDirectory, String name, String version,
                      Set<Content> included, Path output) throws IOException, InterruptedException {
        if (name.isBlank() || version.isBlank()) throw new IOException("整合包名称和版本号不能为空");
        var root = gameDirectory.toRealPath();
        var target = output.toAbsolutePath().normalize();
        var parent = target.getParent().toRealPath();
        for (var content : included) {
            if (content.paths.stream().anyMatch(path -> parent.startsWith(root.resolve(path))
                    || parent.resolve(target.getFileName()).equals(root.resolve(path)))) {
                throw new IOException("请选择导出内容目录以外的保存位置");
            }
        }
        var index = index(instance, name, version);
        var pending = Files.createTempFile(parent, ".pcl-nt-export-", ".part");
        try {
            try (var zip = new ZipOutputStream(Files.newOutputStream(pending))) {
                zip.putNextEntry(new ZipEntry("modrinth.index.json"));
                zip.write(index.toString().getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
                for (var content : Content.values()) {
                    if (!included.contains(content)) continue;
                    for (var path : content.paths) writeFiles(zip, root, root.resolve(path), content);
                }
            }
            VanillaInstaller.replace(pending, parent.resolve(target.getFileName()));
        } finally {
            Files.deleteIfExists(pending);
        }
    }

    private JsonObject index(VanillaInstaller.Instance instance, String name, String version) throws IOException {
        var installed = installer.launchVersion(instance);
        var dependencies = new JsonObject();
        String game = installed.gameVersion();
        dependencies.addProperty("minecraft", game);
        var info = installer.describe(instance);
        var metadata = installed.metadata();
        var arguments = metadata.getAsJsonObject("arguments");
        var gameArguments = arguments == null ? new JsonArray() : VanillaInstaller.array(arguments, "game");
        for (String loader : info.loaders()) {
            switch (loader) {
                case "Fabric" -> dependencies.addProperty("fabric-loader", libraryVersion(metadata, "net.fabricmc:fabric-loader:"));
                case "Forge" -> dependencies.addProperty("forge", loaderVersion(metadata, gameArguments,
                        "--fml.forgeVersion", "net.minecraftforge:forge:", "net.minecraftforge:fmlloader:", game));
                case "NeoForge" -> dependencies.addProperty("neoforge", loaderVersion(metadata, gameArguments,
                        "--fml.neoForgeVersion", "net.neoforged:neoforge:", "net.neoforged:forge:", game));
                case "OptiFine" -> { }
                default -> throw new IOException("暂不支持导出使用 " + loader + " 的实例");
            }
        }
        if (dependencies.size() > 2) throw new IOException("该实例包含多个加载器，无法导出为整合包");
        var index = new JsonObject();
        index.addProperty("formatVersion", 1);
        index.addProperty("game", "minecraft");
        index.addProperty("name", name);
        index.addProperty("versionId", version);
        index.add("dependencies", dependencies);
        index.add("files", new JsonArray());
        return index;
    }

    private static String loaderVersion(JsonObject metadata, JsonArray arguments, String flag,
                                        String primary, String alternate, String game) throws IOException {
        for (int i = 0; i + 1 < arguments.size(); i++) {
            if (arguments.get(i).isJsonPrimitive() && arguments.get(i + 1).isJsonPrimitive()
                    && flag.equals(arguments.get(i).getAsString())) return normalizeLoaderVersion(arguments.get(i + 1).getAsString(), primary, game);
        }
        String version = findLibraryVersion(metadata, primary);
        if (version.isEmpty()) version = findLibraryVersion(metadata, alternate);
        if (version.isEmpty() && primary.equals("net.minecraftforge:forge:"))
            version = findLibraryVersion(metadata, "net.minecraftforge:minecraftforge:");
        if (version.isBlank()) throw new IOException("无法读取加载器版本");
        return normalizeLoaderVersion(version, primary, game);
    }

    private static String normalizeLoaderVersion(String version, String primary, String game) {
        if (version.startsWith(game + "-")) version = version.substring(game.length() + 1);
        return primary.equals("net.minecraftforge:forge:") ? version.split("-", 2)[0] : version;
    }

    private static String libraryVersion(JsonObject metadata, String prefix) throws IOException {
        String version = findLibraryVersion(metadata, prefix);
        if (version.isBlank()) throw new IOException("无法读取加载器版本");
        return version;
    }

    private static String findLibraryVersion(JsonObject metadata, String prefix) {
        for (var entry : VanillaInstaller.array(metadata, "libraries")) {
            String coordinate = VanillaInstaller.string(entry.getAsJsonObject(), "name");
            if (coordinate.startsWith(prefix)) return coordinate.substring(prefix.length()).split(":", 2)[0];
        }
        return "";
    }

    private static void writeFiles(ZipOutputStream zip, Path root, Path directory, Content category)
            throws IOException, InterruptedException {
        if (!Files.exists(directory, LinkOption.NOFOLLOW_LINKS)) return;
        try (var paths = Files.walk(directory)) {
            var iterator = paths.iterator();
            while (iterator.hasNext()) {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                var path = iterator.next();
                if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) continue;
                var relative = root.relativize(path);
                String basename = path.getFileName().toString().toLowerCase(Locale.ROOT);
                if (basename.equals("session.lock")) continue;
                if (category == Content.MODS || category == Content.DISABLED_MODS) {
                    if (relative.getNameCount() != 2 || basename.startsWith("optifine")) continue;
                    boolean disabled = basename.matches(".+\\.(jar|zip|litemod)\\.(disabled|old)");
                    if (category == Content.DISABLED_MODS ? !disabled : !basename.matches(".+\\.(jar|zip|litemod)")) continue;
                }
                for (var piece : relative) ResourceDestination.suggestedName(CommunityResources.Kind.MODPACK, piece.toString());
                String name = relative.toString().replace(java.io.File.separatorChar, '/');
                zip.putNextEntry(new ZipEntry("overrides/" + name));
                Files.copy(path, zip);
                zip.closeEntry();
            }
        }
    }
}
