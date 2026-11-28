package io.pclnt.minecraft;

import java.awt.Desktop;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

public final class InstanceSchematics {
    private static final int MAX_NBT_BYTES = 128 * 1024 * 1024;

    public record Entry(Path path, boolean folder, long bytes, FileTime created, FileTime modified, Object fileKey) {
        public String name() { return path.getFileName().toString(); }
    }
    public record Listing(Path directory, boolean exists, List<Entry> entries) {}

    private InstanceSchematics() {}

    public static Path root(Path game) throws IOException { return game.toRealPath().resolve("schematics"); }

    public static Listing list(Path game, Path selected, boolean recursive) throws IOException {
        Path root = root(game);
        if (!Files.exists(root, NOFOLLOW_LINKS)) return new Listing(root, false, List.of());
        Path directory = directory(root, selected == null ? root : selected);
        var entries = new ArrayList<Entry>();
        try (var files = Files.walk(directory, recursive ? Integer.MAX_VALUE : 1)) {
            var iterator = files.iterator();
            while (iterator.hasNext()) {
                if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException();
                Path path = iterator.next();
                if (directory.equals(path)) continue;
                try {
                    var attrs = Files.readAttributes(path, BasicFileAttributes.class, NOFOLLOW_LINKS);
                    if (!attrs.isDirectory() && !(attrs.isRegularFile() && supported(path))) continue;
                    if (!path.equals(path.toRealPath())) continue;
                    entries.add(new Entry(path, attrs.isDirectory(), attrs.size(), attrs.creationTime(), attrs.lastModifiedTime(), attrs.fileKey()));
                } catch (java.nio.file.NoSuchFileException removed) {
                    // A folder or file removed during the scan can be left out.
                }
            }
        }
        return new Listing(directory, true, List.copyOf(entries));
    }

    private static Path directory(Path root, Path selected) throws IOException {
        Path absolute = selected.toAbsolutePath().normalize();
        if (!absolute.startsWith(root) || !Files.isDirectory(absolute, NOFOLLOW_LINKS) || !absolute.equals(absolute.toRealPath())) {
            throw new IOException("无法打开实例中的原理图目录");
        }
        return absolute;
    }

    public static List<String> install(Path game, Path selected, List<Path> sources) throws IOException {
        var folder = directory(root(game), selected);
        var failures = new ArrayList<String>();
        for (var source : sources.stream().distinct().toList()) {
            try {
                if (!supported(source) || !Files.isRegularFile(source, NOFOLLOW_LINKS)) throw new IOException("不支持的原理图文件");
                var target = folder.resolve(ResourceDestination.suggestedName(CommunityResources.Kind.WORLD, source.getFileName().toString()));
                if (Files.exists(target, NOFOLLOW_LINKS)) throw new IOException("已有同名文件");
                var temp = Files.createTempFile(folder, ".pcl-schematic-", ".part");
                try {
                    try (var input = Files.newInputStream(source, NOFOLLOW_LINKS);
                         var output = Files.newOutputStream(temp)) {
                        input.transferTo(output);
                    }
                    Files.move(temp, target);
                } finally {
                    Files.deleteIfExists(temp);
                }
            } catch (IOException failure) {
                failures.add(source.getFileName() + "：" + failure.getMessage());
            }
        }
        return List.copyOf(failures);
    }

    public static Path locate(Path game, Entry entry) throws IOException {
        var root = root(game);
        var path = entry.path().toAbsolutePath().normalize();
        if (root.equals(path) || !path.startsWith(root)) throw new IOException("原理图不在该实例中");
        directory(root, path.getParent());
        var attrs = Files.readAttributes(path, BasicFileAttributes.class, NOFOLLOW_LINKS);
        if (entry.folder() ? !attrs.isDirectory() : !attrs.isRegularFile() || !supported(path)
                || attrs.size() != entry.bytes() || !entry.modified().equals(attrs.lastModifiedTime())) {
            throw new IOException("原理图已被修改，请刷新列表");
        }
        if (!Objects.equals(entry.fileKey(), attrs.fileKey()) || !path.equals(path.toRealPath())) {
            throw new IOException("原理图已被移动或替换");
        }
        return path;
    }

    public static List<String> remove(Path game, List<Entry> selection, boolean permanently) {
        var failures = new ArrayList<String>();
        var removedFolders = new ArrayList<Path>();
        for (var entry : selection.stream().sorted(java.util.Comparator.comparingInt(item -> item.path().getNameCount())).toList()) {
            if (removedFolders.stream().anyMatch(parent -> entry.path().startsWith(parent))) continue;
            try {
                Path path = locate(game, entry);
                if (permanently && entry.folder()) {
                    deleteTree(path);
                } else if (permanently) Files.delete(path);
                else if (!Desktop.isDesktopSupported() || !Desktop.getDesktop().isSupported(Desktop.Action.MOVE_TO_TRASH)
                        || !Desktop.getDesktop().moveToTrash(path.toFile())) throw new IOException("系统无法将文件移入回收站");
                if (entry.folder()) removedFolders.add(path);
            } catch (IOException failure) {
                failures.add(entry.name() + "：" + failure.getMessage());
            }
        }
        return List.copyOf(failures);
    }

    private static void deleteTree(Path root) throws IOException {
        var entries = new ArrayList<Path>();
        Files.walkFileTree(root, new java.nio.file.SimpleFileVisitor<>() {
            @Override public java.nio.file.FileVisitResult preVisitDirectory(Path directory, BasicFileAttributes attrs)
                    throws IOException {
                if (!directory.startsWith(root) || !directory.equals(directory.toRealPath())) {
                    throw new IOException("原理图内的文件夹指向外部路径：" + directory.getFileName());
                }
                entries.add(directory);
                return java.nio.file.FileVisitResult.CONTINUE;
            }

            @Override public java.nio.file.FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                entries.add(file);
                return java.nio.file.FileVisitResult.CONTINUE;
            }
        });
        for (var entry : entries.reversed()) {
            if (!entry.startsWith(root) || !entry.getParent().equals(entry.getParent().toRealPath())) {
                throw new IOException("原理图路径已经变更");
            }
            Files.delete(entry);
        }
    }

    public static Map<String, String> details(Path game, Entry entry) throws IOException {
        Path path = locate(game, entry);
        var metadata = new LinkedHashMap<String, String>();
        put(metadata, "文件名", entry.name());
        if (entry.folder()) {
            try (var children = Files.list(path)) {
                put(metadata, "原理图数量", children.filter(child -> Files.isRegularFile(child, NOFOLLOW_LINKS) && supported(child)).count());
            }
            return metadata;
        }
        put(metadata, "文件大小", entry.bytes() + " 字节");
        var nbt = JavaNbt.read(path, MAX_NBT_BYTES);
        var bytes = ByteBuffer.wrap(nbt.bytes());
        var root = nbt.root();
        String file = entry.name().toLowerCase(Locale.ROOT);
        if (file.endsWith(".schem") && root.child("Schematic") != null) root = root.child("Schematic");
        var description = root.child("Metadata");
        if (description != null) {
            put(metadata, "原始名称", description.string(nbt.bytes(), "Name"));
            put(metadata, "作者", description.string(nbt.bytes(), "Author"));
            put(metadata, "描述", description.string(nbt.bytes(), "Description"));
        }
        if (file.endsWith(".litematic")) {
            put(metadata, "文件类型", "Litematic");
            put(metadata, "原理图版本", root.integer(bytes, "Version"));
            put(metadata, "数据版本", root.integer(bytes, "MinecraftDataVersion"));
            if (description != null) {
                var size = description.child("EnclosingSize");
                if (size != null) dimensions(metadata, size.integer(bytes, "x"), size.integer(bytes, "y"), size.integer(bytes, "z"));
                put(metadata, "区域数量", description.integer(bytes, "RegionCount"));
                put(metadata, "总方块数", description.integer(bytes, "TotalBlocks"));
                put(metadata, "总体积", description.integer(bytes, "TotalVolume"));
                time(metadata, "创建时间", description.longValue(bytes, "TimeCreated"));
                time(metadata, "修改时间", description.longValue(bytes, "TimeModified"));
            }
        } else if (file.endsWith(".nbt")) {
            put(metadata, "文件类型", "原版结构");
            put(metadata, "作者", root.string(nbt.bytes(), "author"));
            put(metadata, "数据版本", root.integer(bytes, "DataVersion"));
            var size = root.child("size");
            if (size != null && size.type() == 9 && bytes.get(size.start()) == 3 && bytes.getInt(size.start() + 1) >= 3) {
                int offset = size.start() + 5;
                dimensions(metadata, bytes.getInt(offset), bytes.getInt(offset + 4), bytes.getInt(offset + 8));
            }
            var blocks = root.child("blocks");
            if (blocks != null && blocks.type() == 9) put(metadata, "总方块数", bytes.getInt(blocks.start() + 1));
            if (root.child("palette") != null || root.child("palettes") != null) put(metadata, "区域数量", 1);
        } else {
            boolean sponge = file.endsWith(".schem");
            put(metadata, "文件类型", sponge ? "Sponge Schematic" : "MCEdit/WorldEdit Schematic");
            if (sponge) {
                put(metadata, "Sponge 版本", root.integer(bytes, "Version"));
                put(metadata, "数据版本", root.integer(bytes, "DataVersion"));
            }
            dimensions(metadata, root.integer(bytes, "Width"), root.integer(bytes, "Height"), root.integer(bytes, "Length"));
            if (sponge && (root.child("Palette") != null || root.child("Blocks") != null)) put(metadata, "区域数量", 1);
        }
        return metadata;
    }

    private static void dimensions(Map<String, String> metadata, Integer x, Integer y, Integer z) {
        if (x == null || y == null || z == null || x < 0 || y < 0 || z < 0) return;
        put(metadata, "包围盒尺寸", x + " × " + y + " × " + z);
        try {
            put(metadata, "总体积", Math.multiplyExact((long) x * y, z));
        } catch (ArithmeticException tooLarge) {
            // Invalid sizes still display the stored dimensions.
        }
    }

    private static void time(Map<String, String> metadata, String key, Long millis) {
        if (millis != null) put(metadata, key, Instant.ofEpochMilli(millis).atZone(java.time.ZoneId.systemDefault())
                .format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")));
    }

    private static void put(Map<String, String> metadata, String key, Object value) {
        if (value != null && !value.toString().isBlank()) metadata.put(key, value.toString());
    }

    public static boolean supported(Path path) {
        String name = path.getFileName().toString().toLowerCase(Locale.ROOT);
        return name.endsWith(".litematic") || name.endsWith(".schem") || name.endsWith(".schematic") || name.endsWith(".nbt");
    }
}
