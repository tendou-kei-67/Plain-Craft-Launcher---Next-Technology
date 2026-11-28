package io.pclnt.minecraft;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPInputStream;
import java.util.zip.InflaterInputStream;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** A bounded reader for Java Edition NBT, with byte offsets for edits that preserve unknown tags. */
final class JavaNbt {
    private JavaNbt() {}

    enum Compression { NONE, GZIP, ZLIB }
    record Nbt(byte[] bytes, Tag root, Compression compression) {}

    static Nbt read(Path path, int maximumSize) throws IOException {
        if (!Files.isRegularFile(path, NOFOLLOW_LINKS)) throw new IOException("找不到 " + path.getFileName());
        byte[] bytes;
        Compression compression;
        try (var buffered = new BufferedInputStream(Files.newInputStream(path, NOFOLLOW_LINKS))) {
            buffered.mark(2);
            int first = buffered.read(), second = buffered.read();
            buffered.reset();
            compression = first == 0x1f && second == 0x8b ? Compression.GZIP
                    : first == 0x78 && second >= 0 && ((first << 8) + second) % 31 == 0 ? Compression.ZLIB : Compression.NONE;
            try (var stream = switch (compression) {
                case GZIP -> new GZIPInputStream(buffered);
                case ZLIB -> new InflaterInputStream(buffered);
                case NONE -> buffered;
            }) {
                bytes = stream.readNBytes(maximumSize + 1);
            }
        }
        if (bytes.length > maximumSize) throw new IOException("NBT 文件过大");
        var reader = new Reader(bytes, 0);
        if (reader.in.readUnsignedByte() != 10) throw new IOException("无效的 NBT 根标签");
        reader.in.readUTF();
        return new Nbt(bytes, reader.tag(10, 0, true), compression);
    }

    record Tag(int type, int start, int end, Map<String, Tag> children) {
        Tag child(String name) { return children.get(name); }

        Integer integer(ByteBuffer bytes, String name) {
            var tag = child(name);
            if (tag == null) return null;
            return switch (tag.type) {
                case 1 -> (int) bytes.get(tag.start);
                case 2 -> (int) bytes.getShort(tag.start);
                case 3 -> bytes.getInt(tag.start);
                default -> null;
            };
        }

        Integer byteInt(ByteBuffer bytes, String name) {
            var tag = child(name);
            return tag != null && tag.type == 1 ? (int) bytes.get(tag.start) : null;
        }

        Long longValue(ByteBuffer bytes, String name) {
            var tag = child(name);
            return tag != null && tag.type == 4 ? bytes.getLong(tag.start) : null;
        }

        String string(byte[] bytes, String name) throws IOException {
            var tag = child(name);
            if (tag == null || tag.type != 8) return null;
            return new DataInputStream(new ByteArrayInputStream(bytes, tag.start, tag.end - tag.start)).readUTF();
        }

        List<Tag> compounds(byte[] bytes, int limit) throws IOException {
            if (type != 9) throw new IOException("NBT 标签不是列表");
            var reader = new Reader(bytes, start);
            int inner = reader.in.readUnsignedByte(), count = reader.in.readInt();
            if (count < 0 || count > limit || count > 0 && inner != 10) throw new IOException("无效的 NBT 复合标签列表");
            var list = new ArrayList<Tag>(count);
            for (int i = 0; i < count; i++) list.add(reader.tag(10, 0, true));
            if (bytes.length - reader.in.available() != end) throw new IOException("NBT 列表边界不匹配");
            return list;
        }
    }

    private static final class Reader {
        private final DataInputStream in;
        private final int length;
        private int tagCount;

        Reader(byte[] bytes, int start) {
            in = new DataInputStream(new ByteArrayInputStream(bytes, start, bytes.length - start));
            length = bytes.length;
        }

        Tag tag(int type, int depth, boolean index) throws IOException {
            if (depth > 64 || ++tagCount > 2_000_000) throw new IOException("NBT 结构过于复杂");
            int start = length - in.available();
            Map<String, Tag> children = Map.of();
            switch (type) {
                case 1 -> in.skipNBytes(1);
                case 2 -> in.skipNBytes(2);
                case 3, 5 -> in.skipNBytes(4);
                case 4, 6 -> in.skipNBytes(8);
                case 7 -> in.skipNBytes(arraySize(1));
                case 8 -> in.skipNBytes(in.readUnsignedShort());
                case 9 -> list(depth);
                case 10 -> children = compound(depth, index);
                case 11 -> in.skipNBytes(arraySize(4));
                case 12 -> in.skipNBytes(arraySize(8));
                default -> throw new IOException("无效的 NBT 标签类型 " + type);
            }
            return index ? new Tag(type, start, length - in.available(), children) : null;
        }

        private void list(int depth) throws IOException {
            int type = in.readUnsignedByte(), size = in.readInt();
            if (size <= 0) return;
            int width = switch (type) {
                case 1 -> 1;
                case 2 -> 2;
                case 3, 5 -> 4;
                case 4, 6 -> 8;
                default -> 0;
            };
            if (width != 0) {
                in.skipNBytes((long) size * width);
                return;
            }
            if (size > in.available() || type == 0 || type > 12) throw new IOException("无效的 NBT 列表");
            for (int i = 0; i < size; i++) tag(type, depth + 1, false);
        }

        private Map<String, Tag> compound(int depth, boolean index) throws IOException {
            Map<String, Tag> children = index ? new HashMap<>() : Map.of();
            for (int type; (type = in.readUnsignedByte()) != 0;) {
                if (index && depth < 3) {
                    String name = in.readUTF();
                    if (children.putIfAbsent(name, tag(type, depth + 1, true)) != null)
                        throw new IOException("NBT 中有重复标签：" + name);
                } else {
                    in.skipNBytes(in.readUnsignedShort());
                    tag(type, depth + 1, false);
                }
            }
            return children;
        }

        private long arraySize(int width) throws IOException {
            int length = in.readInt();
            if (length < 0) throw new IOException("无效的 NBT 数组");
            return (long) length * width;
        }
    }
}
