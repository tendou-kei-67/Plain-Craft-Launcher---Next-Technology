package io.pclnt.minecraft;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.pclnt.minecraft.CommunityResources.Kind;
import java.awt.Desktop;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Locale;
import java.util.Objects;
import java.util.jar.Manifest;
import java.util.zip.ZipFile;
import org.tomlj.Toml;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

public final class LocalMods {
    private static final int MAX_METADATA = 256 * 1024;
    private static final List<String> METADATA = List.of("fabric.mod.json", "quilt.mod.json", "META-INF/neoforge.mods.toml",
            "META-INF/mods.toml", "mcmod.info", "litemod.json");

    public enum State { ENABLED, DISABLED, UNAVAILABLE }
    public record Component(String id, String name, String version, String description, String icon) {}
    public record Archive(Path path, long size, FileTime created, FileTime modified, Object fileKey,
                          State state, List<Component> components, String problem) {
        public String fileName() { return path.getFileName().toString(); }
        public String name() {
            return components.isEmpty() ? "未识别资源" : components.getFirst().name();
        }
        public List<String> ids() {
            return components.stream().map(Component::id).filter(id -> !id.isBlank()).distinct().toList();
        }
        public String version() {
            return components.stream().map(Component::version).filter(version -> !version.isBlank()).distinct()
                    .collect(java.util.stream.Collectors.joining(" / "));
        }
        public String description() { return components.isEmpty() ? "" : components.getFirst().description(); }
        public String icon() { return components.isEmpty() ? "" : components.getFirst().icon(); }
        public boolean unpacked() { return fileKey instanceof DirectoryKey; }
    }
    private record DirectoryKey(Object key) {}
    public record Failure(Path path, IOException cause) {}
    public record Batch(int changed, List<Failure> failures) {}

    private LocalMods() {}

    public static Path folder(Path game, boolean create) throws IOException {
        return folder(game, Kind.MOD, create);
    }

    public static Path folder(Path game, Kind kind, boolean create) throws IOException {
        if (kind == Kind.DATAPACK && !game.toAbsolutePath().normalize().equals(game.toRealPath()))
            throw new IOException("存档路径已更改，请刷新后重试");
        var path = game.toRealPath().resolve(switch (kind) {
            case MOD -> "mods";
            case DATAPACK -> "datapacks";
            case RESOURCEPACK -> "resourcepacks";
            case SHADER -> "shaderpacks";
            default -> throw new IllegalArgumentException("Unsupported resource type");
        });
        if (create && !Files.exists(path, NOFOLLOW_LINKS)) Files.createDirectories(path);
        if (Files.exists(path, NOFOLLOW_LINKS) && (!Files.isDirectory(path, NOFOLLOW_LINKS) || !path.equals(path.toRealPath()))) {
            throw new IOException("无法安全打开模组目录：" + path);
        }
        return path;
    }

    public static List<Archive> scan(Path game) throws IOException, InterruptedException {
        return scan(game, Kind.MOD);
    }

    public static List<Archive> scan(Path game, Kind kind) throws IOException, InterruptedException {
        var directory = folder(game, kind, false);
        if (!Files.isDirectory(directory, NOFOLLOW_LINKS)) return List.of();
        var result = new ArrayList<Archive>();
        try (var paths = Files.newDirectoryStream(directory)) {
            for (var path : paths) {
                if (Thread.interrupted()) throw new InterruptedException();
                if (path.getFileName().toString().startsWith(".pcl-")) continue;
                try {
                    if (kind != Kind.MOD && Files.isDirectory(path, NOFOLLOW_LINKS)) result.add(readDirectory(path, kind));
                    else if (supported(path, kind) && Files.isRegularFile(path, NOFOLLOW_LINKS)) result.add(readArchive(path, kind));
                } catch (java.nio.file.NoSuchFileException removed) {
                    // The file was moved between listing and opening it.
                }
            }
        }
        return List.copyOf(result);
    }

    private static Archive readArchive(Path path, Kind kind) throws IOException {
        var attrs = Files.readAttributes(path, BasicFileAttributes.class, NOFOLLOW_LINKS);
        String name = path.getFileName().toString();
        var state = activeName(name).equals(name) ? State.ENABLED : State.DISABLED;
        try (var zip = new ZipFile(path.toFile())) {
            if (kind != Kind.MOD) {
                String data = entry(zip, "pack.mcmeta");
                var info = packInfo(kind, data, zip.getEntry("pack.png") != null);
                return new Archive(path, attrs.size(), attrs.creationTime(), attrs.lastModifiedTime(), attrs.fileKey(),
                        state, List.of(info), "");
            }
            var components = List.<Component>of();
            for (var entry : METADATA) {
                String contents = entry(zip, entry);
                if (contents == null) continue;
                components = entry.endsWith(".toml") ? toml(zip, contents) : json(contents, entry);
                if (!components.isEmpty()) break;
            }
            return new Archive(path, attrs.size(), attrs.creationTime(), attrs.lastModifiedTime(), attrs.fileKey(),
                    state, List.copyOf(components), "");
        } catch (IOException | RuntimeException unreadable) {
            return new Archive(path, attrs.size(), attrs.creationTime(), attrs.lastModifiedTime(), attrs.fileKey(),
                    State.UNAVAILABLE, List.of(), Objects.requireNonNullElse(unreadable.getMessage(), "无法读取模组元数据"));
        }
    }

    private static Archive readDirectory(Path path, Kind kind) throws IOException {
        var attrs = Files.readAttributes(path, BasicFileAttributes.class, NOFOLLOW_LINKS);
        var metadata = path.resolve("pack.mcmeta");
        boolean disabled = !Files.exists(metadata, NOFOLLOW_LINKS)
                && Files.isRegularFile(path.resolve("pack.mcmeta.disabled"), NOFOLLOW_LINKS);
        if (disabled) metadata = path.resolve("pack.mcmeta.disabled");
        var key = new DirectoryKey(attrs.fileKey());
        try {
            String data = null;
            if (Files.isRegularFile(metadata, NOFOLLOW_LINKS)) {
                try (var in = Files.newInputStream(metadata, NOFOLLOW_LINKS)) {
                    data = readMetadata(in, "pack.mcmeta");
                }
            }
            var info = packInfo(kind, data, Files.isRegularFile(path.resolve("pack.png"), NOFOLLOW_LINKS));
            return new Archive(path, attrs.size(), attrs.creationTime(), attrs.lastModifiedTime(), key,
                    disabled ? State.DISABLED : State.ENABLED, List.of(info), "");
        } catch (IOException | RuntimeException unreadable) {
            return new Archive(path, attrs.size(), attrs.creationTime(), attrs.lastModifiedTime(), key,
                    State.UNAVAILABLE, List.of(), Objects.requireNonNullElse(unreadable.getMessage(), "无法读取资源元数据"));
        }
    }

    private static Component packInfo(Kind kind, String data, boolean icon) {
        var pack = data == null ? null : JsonParser.parseString(data).getAsJsonObject().getAsJsonObject("pack");
        String description = pack == null ? "" : text(pack.get("description"), 0);
        String name = pack == null ? "" : field(pack, "name");
        if (name.isBlank()) name = kind == Kind.SHADER ? "未识别光影包" : kind == Kind.DATAPACK ? "未识别数据包" : "未识别资源包";
        return new Component("", name, "", description, icon ? "pack.png" : "");
    }

    private static String text(JsonElement entry, int depth) {
        if (entry == null || entry.isJsonNull() || depth > 12) return "";
        if (entry.isJsonPrimitive()) return entry.getAsString();
        if (entry instanceof JsonObject object) return field(object, "text") + text(object.get("extra"), depth + 1);
        return entry.getAsJsonArray().asList().stream().map(item -> text(item, depth + 1)).collect(java.util.stream.Collectors.joining());
    }

    static List<Component> json(String source, String descriptor) {
        JsonElement root = JsonParser.parseString(source);
        if (descriptor.equals("quilt.mod.json")) {
            var quilt = root.getAsJsonObject().getAsJsonObject("quilt_loader");
            if (quilt == null) return List.of();
            var metadata = quilt.get("metadata");
            String name = metadata instanceof JsonObject info ? field(info, "name") : "";
            var info = metadata instanceof JsonObject value ? value : new JsonObject();
            return List.of(component(field(quilt, "id"), name, field(quilt, "version"), field(info, "description"), iconPath(info)));
        }
        if (root instanceof JsonObject object && object.has("modList")) root = object.get("modList");
        var entries = root.isJsonArray() ? root.getAsJsonArray().asList() : List.of(root);
        var components = new ArrayList<Component>();
        for (var element : entries) {
            if (!(element instanceof JsonObject mod)) continue;
            String name = field(mod, "name");
            String id = field(mod, "id");
            if (id.isBlank()) id = field(mod, "modid");
            if (id.isBlank() && descriptor.equals("litemod.json")) id = name;
            String icon = iconPath(mod);
            if (icon.isBlank()) icon = field(mod, "logoFile");
            if (!id.isBlank() || !name.isBlank()) components.add(component(id, name, field(mod, "version"),
                    field(mod, "description"), icon));
        }
        return components;
    }

    static List<Component> toml(ZipFile zip, String source) throws IOException {
        var result = Toml.parse(source);
        if (result.hasErrors()) throw new IOException(result.errors().getFirst().toString());
        var values = result.getArray("mods");
        if (values == null) return List.of();
        var components = new ArrayList<Component>();
        for (int i = 0; i < values.size(); i++) {
            var mod = values.getTable(i);
            String id = mod.getString("modId", () -> "");
            String name = mod.getString("displayName", () -> "");
            String version = mod.getString("version", () -> "");
            if (version.equals("${file.jarVersion}")) {
                String manifest = entry(zip, "META-INF/MANIFEST.MF");
                if (manifest != null) {
                    var attributes = new Manifest(new ByteArrayInputStream(manifest.getBytes(StandardCharsets.UTF_8)));
                    String jarVersion = attributes.getMainAttributes().getValue("Implementation-Version");
                    if (jarVersion != null) version = jarVersion;
                }
            }
            if (!id.isBlank() || !name.isBlank()) components.add(component(id, name, version,
                    mod.getString("description", () -> ""), mod.getString("logoFile", () -> "")));
        }
        return components;
    }

    private static Component component(String id, String name, String version, String description, String icon) {
        return new Component(id, name.isBlank() ? id : name, version, description, icon);
    }

    private static String iconPath(JsonObject mod) {
        var icon = mod.get("icon");
        if (icon instanceof JsonObject sizes) return sizes.entrySet().stream()
                .filter(entry -> entry.getKey().matches("[0-9]{1,4}") && entry.getValue().isJsonPrimitive())
                .min(java.util.Comparator.comparingInt(entry -> Math.abs(Integer.parseInt(entry.getKey()) - 64)))
                .map(entry -> entry.getValue().getAsString()).orElse("");
        return field(mod, "icon");
    }

    public static void export(List<Archive> archives, Path target, boolean csv) throws IOException {
        export(archives, Map.of(), target, csv);
    }

    public static void export(List<Archive> archives, Map<Archive, CommunityResources.InstalledResource> matches, Path target,
                              boolean csv) throws IOException {
        try (var out = Files.newBufferedWriter(target)) {
            if (csv) out.write("\ufeff文件名,资源名称,资源版本,Mod ID,状态,文件大小（字节）,文件路径,简介,来源,项目链接\n");
            for (var mod : archives) {
                String status = switch (mod.state()) {
                    case ENABLED -> "已启用";
                    case DISABLED -> "已禁用";
                    case UNAVAILABLE -> "错误";
                };
                var identified = matches.get(mod);
                var project = identified == null ? null : identified.project();
                String description = mod.description().isBlank() && project != null ? project.summary() : mod.description();
                var columns = List.of(mod.fileName(), project == null ? mod.name() : project.localizedTitle(), mod.version(),
                        String.join(" / ", mod.ids()), status, Long.toString(mod.size()), mod.path().toString(), description,
                        project == null ? "" : project.source().toString(),
                        project == null || project.website() == null ? "" : project.website().toString());
                if (csv) out.write(columns.stream().map(LocalMods::csvField).collect(java.util.stream.Collectors.joining(",")));
                else out.write(String.join("    |    ", columns).replaceAll("\\R", " "));
                out.newLine();
            }
        }
    }

    private static String csvField(String text) {
        String trimmed = text.stripLeading();
        if (!trimmed.isEmpty() && "=+-@".indexOf(trimmed.charAt(0)) >= 0) text = "'" + text;
        return "\"" + text.replace("\"", "\"\"") + "\"";
    }

    private static String field(JsonObject object, String key) {
        var value = object.get(key);
        return value != null && value.isJsonPrimitive() ? value.getAsString().strip() : "";
    }

    static String entry(ZipFile zip, String name) throws IOException {
        var entry = zip.getEntry(name);
        if (entry == null) return null;
        if (entry.getSize() > MAX_METADATA) throw new IOException("模组元数据过大：" + name);
        try (var input = zip.getInputStream(entry)) {
            return readMetadata(input, name);
        }
    }

    private static String readMetadata(java.io.InputStream input, String name) throws IOException {
        byte[] bytes = input.readNBytes(MAX_METADATA + 1);
        if (bytes.length > MAX_METADATA) throw new IOException("资源元数据过大：" + name);
        return new String(bytes, StandardCharsets.UTF_8);
    }

    public static byte[] icon(Archive archive) throws IOException {
        String icon = archive.icon();
        if (icon.isBlank() || icon.startsWith("/") || icon.contains("\\") || icon.contains("..") || icon.contains(":")) return null;
        attributes(archive.path(), archive);
        final int max = 1024 * 1024;
        if (archive.unpacked()) {
            var image = archive.path().resolve(icon).normalize();
            if (!Files.isRegularFile(image, NOFOLLOW_LINKS) || !image.equals(image.toRealPath())) return null;
            try (var stream = Files.newInputStream(image, NOFOLLOW_LINKS)) {
                var bytes = stream.readNBytes(max + 1);
                return bytes.length > max ? null : bytes;
            }
        }
        try (var zip = new ZipFile(archive.path().toFile())) {
            var entry = zip.getEntry(icon);
            if (entry == null || entry.getSize() > max) return null;
            try (var stream = zip.getInputStream(entry)) {
                var bytes = stream.readNBytes(max + 1);
                return bytes.length > max ? null : bytes;
            }
        }
    }

    public static WorldDatapacks.Fingerprint fingerprint(Archive archive, boolean curseForge)
            throws IOException, InterruptedException {
        return WorldDatapacks.fingerprint(archive.path(), attributes(archive.path(), archive), curseForge);
    }

    public static Batch setEnabled(Path game, List<Archive> archives, boolean enabled) throws IOException, InterruptedException {
        return setEnabled(game, Kind.MOD, archives, enabled);
    }

    public static Batch setEnabled(Path game, Kind kind, List<Archive> archives, boolean enabled) throws IOException, InterruptedException {
        return modify(game, kind, archives, (path, archive) -> {
            if (archive.state() != (enabled ? State.DISABLED : State.ENABLED)) return false;
            if (archive.unpacked()) {
                setPackDirectoryEnabled(path, enabled);
                return true;
            }
            String name = archive.fileName();
            if (!enabled && Files.exists(path.resolveSibling(name + ".old"), NOFOLLOW_LINKS)) {
                throw new java.nio.file.FileAlreadyExistsException(name + ".old");
            }
            Files.move(path, path.resolveSibling(enabled ? activeName(name) : name + ".disabled"));
            return true;
        });
    }

    // Minecraft still loads a directory with a .disabled suffix. Hide its pack descriptor instead.
    public static void setPackDirectoryEnabled(Path path, boolean enabled) throws IOException {
        Path source = path.resolve(enabled ? "pack.mcmeta.disabled" : "pack.mcmeta");
        if (!Files.isDirectory(path, NOFOLLOW_LINKS) || !Files.isRegularFile(source, NOFOLLOW_LINKS))
            throw new IOException("缺少资源描述文件");
        Files.move(source, path.resolve(enabled ? "pack.mcmeta" : "pack.mcmeta.disabled"));
    }

    public static Batch remove(Path game, Kind kind, List<Archive> archives, boolean permanently) throws IOException, InterruptedException {
        return modify(game, kind, archives, (path, archive) -> {
            if (permanently) deleteResource(path);
            else if (!Desktop.isDesktopSupported() || !Desktop.getDesktop().isSupported(Desktop.Action.MOVE_TO_TRASH)
                    || !Desktop.getDesktop().moveToTrash(path.toFile())) throw new IOException("系统无法将资源移入回收站");
            return true;
        });
    }

    public static Batch removeWithDependents(Path game, List<Archive> originals, List<Archive> affected,
                                             boolean deleteAffected, boolean permanently) throws IOException, InterruptedException {
        var directory = folder(game, Kind.MOD, false);
        for (var original : originals) {
            if (!directory.equals(original.path().getParent()) || original.unpacked() || !supported(original.path(), Kind.MOD)) {
                throw new IOException("资源不在当前实例的模组目录");
            }
            attributes(original.path(), original);
        }
        var disabled = setEnabled(game, affected, false);
        if (!disabled.failures().isEmpty()) return new Batch(0, disabled.failures());
        var targets = new ArrayList<>(originals);
        if (deleteAffected) {
            for (var item : affected) {
                var name = item.fileName() + ".disabled";
                var renamed = item.path().resolveSibling(name);
                var current = new Archive(renamed, item.size(), item.created(), item.modified(), item.fileKey(),
                        State.DISABLED, item.components(), item.problem());
                targets.add(current);
            }
        }
        return remove(game, Kind.MOD, targets, permanently);
    }

    private static void deleteResource(Path path) throws IOException {
        Files.walkFileTree(path, new java.nio.file.SimpleFileVisitor<>() {
            @Override public java.nio.file.FileVisitResult preVisitDirectory(Path directory,
                    java.nio.file.attribute.BasicFileAttributes attrs) throws IOException {
                if (!directory.equals(directory.toRealPath())) {
                    throw new IOException("无法删除指向其他位置的资源目录：" + directory);
                }
                return java.nio.file.FileVisitResult.CONTINUE;
            }

            @Override public java.nio.file.FileVisitResult visitFile(Path file, java.nio.file.attribute.BasicFileAttributes attrs)
                    throws IOException {
                Files.delete(file);
                return java.nio.file.FileVisitResult.CONTINUE;
            }

            @Override public java.nio.file.FileVisitResult postVisitDirectory(Path directory, IOException failure) throws IOException {
                if (failure != null) throw failure;
                Files.delete(directory);
                return java.nio.file.FileVisitResult.CONTINUE;
            }
        });
    }

    public static Batch install(Path game, List<Path> sources) throws IOException, InterruptedException {
        return install(game, Kind.MOD, sources);
    }

    public static Batch install(Path game, Kind kind, List<Path> sources) throws IOException, InterruptedException {
        var directory = folder(game, kind, true);
        return batch(sources, source -> {
            if (!supported(source, kind) || !Files.isRegularFile(source, NOFOLLOW_LINKS)) throw new IOException("不支持的资源文件");
            Path target = directory.resolve(source.getFileName());
            if (Files.exists(target, NOFOLLOW_LINKS)) throw new java.nio.file.FileAlreadyExistsException(target.toString());
            Path temporary = Files.createTempFile(directory, ".pcl-nt-mod-", ".part");
            try {
                try (var input = Files.newInputStream(source, NOFOLLOW_LINKS);
                     var output = Files.newOutputStream(temporary)) {
                    var buffer = new byte[64 * 1024];
                    for (int length; (length = input.read(buffer)) != -1;) {
                        if (Thread.interrupted()) throw new InterruptedException();
                        output.write(buffer, 0, length);
                    }
                }
                Files.move(temporary, target);
            } finally {
                Files.deleteIfExists(temporary);
            }
            return true;
        }, path -> path);
    }

    @FunctionalInterface private interface Change { boolean run(Path path, Archive archive) throws IOException; }
    @FunctionalInterface private interface Operation<T> { boolean run(T item) throws IOException, InterruptedException; }

    private static Batch modify(Path game, Kind kind, List<Archive> archives, Change change) throws IOException, InterruptedException {
        var directory = folder(game, kind, false);
        return batch(archives, archive -> {
            Path path = archive.path().toAbsolutePath().normalize();
            if (!directory.equals(path.getParent()) || !archive.unpacked() && !supported(path, kind)) {
                throw new IOException("资源不在当前实例目录");
            }
            attributes(path, archive);
            return change.run(path, archive);
        }, Archive::path);
    }

    static BasicFileAttributes attributes(Path path, Archive archive) throws IOException {
        var attrs = Files.readAttributes(path, BasicFileAttributes.class, NOFOLLOW_LINKS);
        Object key = archive.unpacked() ? new DirectoryKey(attrs.fileKey()) : attrs.fileKey();
        if (!(archive.unpacked() ? attrs.isDirectory() && path.equals(path.toRealPath()) : attrs.isRegularFile())
                || attrs.size() != archive.size() || !attrs.lastModifiedTime().equals(archive.modified())
                || !Objects.equals(key, archive.fileKey())) throw new IOException("资源文件已更改，请刷新后重试");
        return attrs;
    }

    public record Update(Archive archive, String currentHash, CommunityResources.File file) {}

    public static Batch update(Path game, Kind kind, List<Update> updates, CommunityResources catalog)
            throws IOException, InterruptedException {
        var directory = folder(game, kind, false);
        return batch(updates, update -> {
            var old = update.archive();
            var source = old.path();
            if (!directory.equals(source.getParent()) || old.unpacked() || !supported(source, kind)) {
                throw new IOException("只能更新当前实例中的资源压缩包");
            }
            attributes(source, old);
            if (!update.currentHash().equalsIgnoreCase(CommunityResources.sha1(source))) throw new IOException("资源内容已更改");
            String nextName = ResourceDestination.suggestedName(kind, update.file().name());
            var target = directory.resolve(nextName + (old.state() == State.DISABLED ? ".disabled" : ""));
            if (!source.equals(target) && Files.exists(target, NOFOLLOW_LINKS)) throw new IOException("已有同名资源");
            var staging = Files.createTempDirectory(directory, ".pcl-update-");
            var download = staging.resolve("download");
            var backup = staging.resolve("original");
            try {
                catalog.download(update.file(), download);
                attributes(source, old);
                if (!update.currentHash().equalsIgnoreCase(CommunityResources.sha1(source))) throw new IOException("资源内容已更改");
                if (Thread.interrupted()) throw new InterruptedException();
                Files.move(source, backup);
                try {
                    Files.move(download, target);
                } catch (IOException failure) {
                    try {
                        Files.move(backup, source);
                    } catch (IOException rollback) {
                        failure.addSuppressed(rollback);
                    }
                    throw failure;
                }
                try {
                    Files.deleteIfExists(backup);
                } catch (IOException cleanup) {
                    System.getLogger(LocalMods.class.getName()).log(System.Logger.Level.WARNING, "无法清理旧资源文件", cleanup);
                }
                return true;
            } finally {
                try {
                    Files.deleteIfExists(download);
                    if (!Files.exists(backup, NOFOLLOW_LINKS)) Files.deleteIfExists(staging);
                } catch (IOException cleanup) {
                    System.getLogger(LocalMods.class.getName()).log(System.Logger.Level.WARNING, "无法清理资源更新的临时目录", cleanup);
                }
            }
        }, update -> update.archive().path());
    }

    private static <T> Batch batch(List<T> entries, Operation<T> operation, java.util.function.Function<T, Path> path)
            throws InterruptedException {
        var failures = new ArrayList<Failure>();
        int changed = 0;
        for (var entry : entries.stream().distinct().toList()) {
            if (Thread.interrupted()) throw new InterruptedException();
            try {
                if (operation.run(entry)) changed++;
            } catch (IOException failure) {
                failures.add(new Failure(path.apply(entry), failure));
            }
        }
        return new Batch(changed, List.copyOf(failures));
    }

    private static boolean supported(Path path, Kind kind) {
        String name = activeName(path.getFileName().toString()).toLowerCase(Locale.ROOT);
        return name.endsWith(".zip") || kind == Kind.MOD && (name.endsWith(".jar") || name.endsWith(".litemod"));
    }

    private static String activeName(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".disabled")) return name.substring(0, name.length() - 9);
        if (lower.endsWith(".old")) return name.substring(0, name.length() - 4);
        return name;
    }
}
