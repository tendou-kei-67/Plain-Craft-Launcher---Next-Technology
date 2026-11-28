package io.pclnt.minecraft;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.GZIPOutputStream;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;
import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;

public final class InstanceServers {
    private static final int MAX_SERVERS = 10_000, MAX_BYTES = 16 * 1024 * 1024;

    public record Server(String name, String address, String icon) {}
    private record Stamp(long size, FileTime modified, Object fileKey) {
        static Stamp read(Path path) throws IOException {
            try {
                var attributes = Files.readAttributes(path, BasicFileAttributes.class, NOFOLLOW_LINKS);
                if (!attributes.isRegularFile()) throw new IOException("servers.dat 不是普通文件");
                return new Stamp(attributes.size(), attributes.lastModifiedTime(), attributes.fileKey());
            } catch (java.nio.file.NoSuchFileException missing) {
                return null;
            }
        }
    }
    private record Edit(int start, int end, byte[] value) {}

    private InstanceServers() {}

    public static Snapshot read(Path game) throws IOException {
        Path target = game.toRealPath().resolve("servers.dat");
        var before = Stamp.read(target);
        var document = before == null
                ? new JavaNbt.Nbt(new byte[]{10, 0, 0, 0}, new JavaNbt.Tag(10, 3, 4, java.util.Map.of()), JavaNbt.Compression.NONE)
                : JavaNbt.read(target, MAX_BYTES);
        if (!Objects.equals(before, Stamp.read(target))) throw new IOException("服务器列表已被其他程序修改，请刷新后重试");
        var list = document.root().child("servers");
        var entries = list == null ? List.<JavaNbt.Tag>of() : list.compounds(document.bytes(), MAX_SERVERS);
        var servers = new ArrayList<Server>();
        for (var entry : entries) {
            String name = Objects.requireNonNullElse(entry.string(document.bytes(), "name"), "Unknown");
            String address = Objects.requireNonNullElse(entry.string(document.bytes(), "ip"), "Unknown");
            String icon = Objects.requireNonNullElse(entry.string(document.bytes(), "icon"), "");
            servers.add(new Server(name, address, icon));
        }
        return new Snapshot(target, before, document, list, entries, List.copyOf(servers));
    }

    public static final class Snapshot {
        private final Path target;
        private final Stamp stamp;
        private final JavaNbt.Nbt document;
        private final JavaNbt.Tag list;
        private final List<JavaNbt.Tag> entries;
        private final List<Server> servers;

        private Snapshot(Path target, Stamp stamp, JavaNbt.Nbt document, JavaNbt.Tag list,
                         List<JavaNbt.Tag> entries, List<Server> servers) {
            this.target = target;
            this.stamp = stamp;
            this.document = document;
            this.list = list;
            this.entries = entries;
            this.servers = servers;
        }

        public List<Server> servers() { return servers; }

        public Snapshot add(String name, String address) throws IOException { return write(-1, name, address); }
        public Snapshot edit(int index, String name, String address) throws IOException { return write(index, name, address); }
        public Snapshot remove(int index) throws IOException { return write(index, null, null); }

        private Snapshot write(int index, String name, String address) throws IOException {
            if (index < -1 || index >= entries.size() || index == -1 && name == null) throw new IOException("无效的服务器索引");
            if (index == -1 && entries.size() == MAX_SERVERS) throw new IOException("服务器列表已满");
            if (name != null) {
                if (name.isBlank() || name.length() > 256) throw new IOException("请输入有效的服务器名称");
                address = MinecraftServerStatus.address(address).display();
            }
            var changed = new ByteArrayOutputStream();
            try (var out = new DataOutputStream(changed)) {
                if (list == null) {
                    out.write(document.bytes(), 0, document.root().end() - 1);
                    out.writeByte(9);
                    out.writeUTF("servers");
                } else {
                    out.write(document.bytes(), 0, list.start());
                }
                out.writeByte(10);
                out.writeInt(entries.size() + (index == -1 ? 1 : name == null ? -1 : 0));
                for (int i = 0; i < entries.size(); i++) {
                    var entry = entries.get(i);
                    if (i != index) out.write(document.bytes(), entry.start(), entry.end() - entry.start());
                    else if (name != null) editedEntry(out, entry, name, address);
                }
                if (index == -1) {
                    namedString(out, "name", name);
                    namedString(out, "ip", address);
                    out.writeByte(0);
                }
                int end = list == null ? document.root().end() - 1 : list.end();
                out.write(document.bytes(), end, document.bytes().length - end);
            }
            if (changed.size() > MAX_BYTES) throw new IOException("服务器列表过大");
            var temp = Files.createTempFile(target.getParent(), ".pcl-servers-", ".dat");
            try {
                try (var file = Files.newOutputStream(temp);
                     var output = switch (document.compression()) {
                         case NONE -> file;
                         case GZIP -> new GZIPOutputStream(file);
                         case ZLIB -> new DeflaterOutputStream(file);
                     }) {
                    changed.writeTo(output);
                }
                synchronized (InstanceServers.class) {
                    if (!Objects.equals(stamp, Stamp.read(target))) throw new IOException("服务器列表已被其他程序修改，请刷新后重试");
                    if (stamp == null) Files.move(temp, target);
                    else Files.move(temp, target, ATOMIC_MOVE, REPLACE_EXISTING);
                }
            } finally {
                Files.deleteIfExists(temp);
            }
            return read(target.getParent());
        }

        private void editedEntry(DataOutputStream out, JavaNbt.Tag entry, String name, String address) throws IOException {
            var edits = new ArrayList<Edit>();
            setString(edits, entry, "name", name);
            setString(edits, entry, "ip", address);
            edits.sort(Comparator.comparingInt(Edit::start));
            int cursor = entry.start();
            for (var edit : edits) {
                out.write(document.bytes(), cursor, edit.start() - cursor);
                out.write(edit.value());
                cursor = edit.end();
            }
            out.write(document.bytes(), cursor, entry.end() - cursor);
        }
    }

    private static void setString(List<Edit> edits, JavaNbt.Tag entry, String key, String value) throws IOException {
        var old = entry.child(key);
        var buffer = new ByteArrayOutputStream();
        try (var out = new DataOutputStream(buffer)) {
            if (old == null) namedString(out, key, value);
            else if (old.type() == 8) out.writeUTF(value);
            else throw new IOException("服务器字段类型无效：" + key);
        }
        int start = old == null ? entry.end() - 1 : old.start();
        edits.add(new Edit(start, old == null ? start : old.end(), buffer.toByteArray()));
    }

    private static void namedString(DataOutputStream out, String key, String value) throws IOException {
        out.writeByte(8);
        out.writeUTF(key);
        out.writeUTF(value);
    }
}
