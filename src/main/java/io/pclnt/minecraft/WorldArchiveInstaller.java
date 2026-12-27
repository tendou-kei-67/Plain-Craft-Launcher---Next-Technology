package io.pclnt.minecraft;

import io.pclnt.minecraft.CommunityResources.File;
import io.pclnt.minecraft.CommunityResources.Kind;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.CREATE_NEW;
import static java.nio.file.StandardOpenOption.WRITE;

/** Downloads and installs Java Edition saves from community ZIP archives. */
public final class WorldArchiveInstaller {
    private static final long MAX_EXTRACTED_BYTES = 8L * 1024 * 1024 * 1024;
    private static final int MAX_ENTRIES = 100_000;
    private static final int MAX_WORLDS = 32;
    private static final System.Logger LOG = System.getLogger(WorldArchiveInstaller.class.getName());

    private WorldArchiveInstaller() {}

    /** Import only validated worlds, publishing whole folders without overwriting existing saves. */
    public static List<Path> importLocal(Path source, Path destination, boolean bedrock)
            throws IOException, InterruptedException {
        if (!Files.isDirectory(destination, NOFOLLOW_LINKS) || source.getFileName() == null)
            throw new IOException("存档目录不可用");
        var saves = destination.toRealPath();
        String name = source.getFileName().toString();
        try (var staging = new Staging(saves)) {
            Map<Path, String> prepared;
            if (Files.isRegularFile(source, NOFOLLOW_LINKS)) {
                prepared = prepare(source, staging.directory, name.replaceFirst("(?i)[.](zip|mcworld)$", ""), bedrock);
            } else {
                if (!Files.isDirectory(source, NOFOLLOW_LINKS) || saves.startsWith(source.toRealPath())
                        || !Files.isRegularFile(source.resolve("level.dat"), NOFOLLOW_LINKS))
                    throw new IOException("请选择包含 level.dat 的存档文件夹");
                Path world = Files.createDirectory(staging.directory.resolve("save"));
                WorldSave.withSaveLock(source, () -> {
                    try (var paths = Files.walk(source)) {
                        for (var it = paths.iterator(); it.hasNext();) {
                            if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("导入已取消");
                            var entry = it.next();
                            if (entry.equals(source) || entry.equals(source.resolve("session.lock"))) continue;
                            var target = world.resolve(source.relativize(entry));
                            if (Files.isDirectory(entry, NOFOLLOW_LINKS)) Files.createDirectory(target);
                            else if (Files.isRegularFile(entry, NOFOLLOW_LINKS)) Files.copy(entry, target, NOFOLLOW_LINKS);
                            else throw new IOException("存档中包含链接或特殊文件");
                        }
                    }
                    return null;
                });
                validateWorld(world, bedrock);
                prepared = Map.of(world, ResourceDestination.suggestedName(Kind.WORLD, name));
            }
            for (var label : prepared.values()) {
                if (label.startsWith(".") || label.length() > 74 || label.matches(
                        "(?i)mods|plugins|config|libraries|versions|logs|resourcepacks|datapacks|crash-reports|backups|cache|worlds"))
                    throw new IOException("请更换存档名称后再导入：" + label);
            }
            return publish(prepared, saves);
        }
    }

    private static void validateWorld(Path world, boolean bedrock) throws IOException {
        if (bedrock) {
            if (!Files.isDirectory(world.resolve("db"), NOFOLLOW_LINKS) || Files.size(world.resolve("level.dat")) < 8)
                throw new IOException("无法识别基岩版存档");
        } else WorldSave.read(world);
    }

    public static List<Path> install(CommunityResources resources, File file, Path archiveName)
            throws IOException, InterruptedException {
        Path filename = archiveName.getFileName();
        String suggested = filename.toString().replaceFirst("(?i)\\.zip$", "");
        Path saves = Files.createDirectories(archiveName.toAbsolutePath().getParent()).toRealPath();
        try (var staging = new Staging(saves)) {
            Path archive = staging.directory.resolve("world.zip");
            TaskIo.stage("world-download", "下载世界文件", 0, 1);
            resources.download(file, archive);
            TaskIo.stage("world-download", "下载世界文件", 1, 1);
            TaskIo.stage("world-install", "安装世界", 0, 1);
            var prepared = prepare(archive, staging.directory, suggested, false);
            checkInterrupted();
            var installed = publish(prepared, saves);
            TaskIo.stage("world-install", "安装世界", 1, 1);
            return installed;
        }
    }

    private static Map<Path, String> prepare(Path archive, Path directory, String suggested, boolean bedrock)
            throws IOException, InterruptedException {
        try (var zip = new ZipFile(archive.toFile())) {
            if (zip.size() > MAX_ENTRIES) throw new IOException("世界压缩包包含过多文件");
            var files = new LinkedHashMap<String, ZipEntry>();
            var roots = new ArrayList<String>();
            var entries = zip.entries();
            while (entries.hasMoreElements()) {
                checkInterrupted();
                var entry = entries.nextElement();
                String name = entry.getName();
                if (entry.isDirectory() || name.startsWith("__MACOSX/")) continue;
                validatePath(name);
                if (files.putIfAbsent(name, entry) != null) throw new IOException("世界压缩包中存在重复文件：" + name);
                int separator = name.lastIndexOf('/') + 1;
                if (name.substring(separator).equals("level.dat")) roots.add(name.substring(0, separator));
            }
            if (roots.isEmpty()) throw new IOException("压缩包中没有找到世界存档（level.dat）");
            roots.sort(Comparator.comparingInt(String::length));
            // A nested copy or backup inside a save belongs to that save, not a second installation.
            var worlds = new ArrayList<String>();
            for (var root : roots) {
                if (worlds.stream().noneMatch(root::startsWith)) worlds.add(root);
            }
            if (worlds.size() > MAX_WORLDS) throw new IOException("压缩包中包含过多世界");
            var prepared = new LinkedHashMap<Path, String>();
            long remaining = MAX_EXTRACTED_BYTES;
            for (var root : worlds) {
                Path world = Files.createDirectory(directory.resolve("save-" + prepared.size()));
                remaining = extract(zip, files, root, world, remaining);
                validateWorld(world, bedrock);
                String label = root.isEmpty() ? suggested : Path.of(root.substring(0, root.length() - 1)).getFileName().toString();
                prepared.put(world, ResourceDestination.suggestedName(Kind.WORLD, label));
            }
            return prepared;
        }
    }

    private static void validatePath(String name) throws IOException {
        for (var part : name.split("/", -1)) ResourceDestination.suggestedName(Kind.WORLD, part);
    }

    private static long extract(ZipFile zip, Map<String, ZipEntry> files, String root, Path world, long remaining)
            throws IOException, InterruptedException {
        var buffer = new byte[64 * 1024];
        for (var entry : files.entrySet()) {
            checkInterrupted();
            String name = entry.getKey();
            if (!name.startsWith(root)) continue;
            String relative = name.substring(root.length());
            if (relative.equals("session.lock")) continue;
            if (entry.getValue().getSize() > remaining) throw new IOException("世界压缩包解压后超过大小限制");
            Path output = VanillaInstaller.resolve(world, relative);
            Files.createDirectories(output.getParent());
            TaskIo.currentFile(output);
            try (var input = TaskIo.read(zip.getInputStream(entry.getValue()));
                 var stream = TaskIo.write(Files.newOutputStream(output, CREATE_NEW, WRITE))) {
                for (int count; (count = input.read(buffer)) >= 0;) {
                    checkInterrupted();
                    remaining -= count;
                    if (remaining < 0) throw new IOException("世界压缩包解压后超过大小限制");
                    stream.write(buffer, 0, count);
                }
            }
        }
        return remaining;
    }

    private static List<Path> publish(Map<Path, String> prepared, Path saves) throws IOException, InterruptedException {
        var published = new LinkedHashMap<Path, Path>();
        try {
            for (var world : prepared.entrySet()) {
                checkInterrupted();
                Path target = saves.resolve(world.getValue());
                int suffix = 2;
                while (Files.exists(target, NOFOLLOW_LINKS)) target = saves.resolve(world.getValue() + " (" + suffix++ + ")");
                Files.move(world.getKey(), target);
                published.put(target, world.getKey());
            }
            return List.copyOf(published.keySet());
        } catch (IOException | InterruptedException failure) {
            for (var upload : published.sequencedEntrySet().reversed()) {
                try { Files.move(upload.getKey(), upload.getValue()); }
                catch (IOException rollback) { failure.addSuppressed(rollback); }
            }
            throw failure;
        }
    }

    private static void checkInterrupted() throws InterruptedException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException("已取消安装世界");
    }

    private static final class Staging implements AutoCloseable {
        private final Path directory;

        private Staging(Path saves) throws IOException {
            directory = Files.createTempDirectory(saves, ".pcl-world-");
        }

        @Override public void close() {
            TaskIo.stage("world-clean", "清理缓存", 0, 1);
            try (var paths = Files.walk(directory)) {
                for (var path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
                TaskIo.stage("world-clean", "清理缓存", 1, 1);
            } catch (IOException | java.io.UncheckedIOException failure) {
                LOG.log(System.Logger.Level.WARNING, "无法清理世界安装缓存 " + directory, failure);
            }
        }
    }
}
