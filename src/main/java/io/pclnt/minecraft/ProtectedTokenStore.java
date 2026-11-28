package io.pclnt.minecraft;

import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.Structure;
import com.sun.jna.win32.StdCallLibrary;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.UUID;

/** Shared token-file storage: Windows DPAPI, owner-only files on Unix, and atomic replacement. */
public final class ProtectedTokenStore {
    private static final boolean WINDOWS = com.sun.jna.Platform.isWindows();
    private static final int MAX_BYTES = 64 * 1024;
    private final Path directory;

    ProtectedTokenStore(Path directory) { this.directory = directory; }

    byte[] read(UUID id) throws IOException {
        Path file = file(id);
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return null;
        if (!WINDOWS && Files.getPosixFilePermissions(file, LinkOption.NOFOLLOW_LINKS)
                .stream().anyMatch(permission -> permission != PosixFilePermission.OWNER_READ
                        && permission != PosixFilePermission.OWNER_WRITE)) {
            throw new IOException("账户会话文件权限不安全");
        }
        byte[] stored;
        try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            stored = input.readNBytes(MAX_BYTES + 1);
        }
        if (stored.length == 0 || stored.length > MAX_BYTES) throw new IOException("无效的账户会话文件");
        if (!WINDOWS) return stored;
        try {
            return protect(stored, false);
        } finally {
            Arrays.fill(stored, (byte) 0);
        }
    }

    void save(UUID id, byte[] token) throws IOException {
        if (token.length == 0 || token.length > MAX_BYTES - 1024) throw new IOException("无效的账户会话数据");
        Files.createDirectories(directory);
        if (Files.isSymbolicLink(directory)) throw new IOException("无效的账户会话目录");
        Path staged = WINDOWS ? Files.createTempFile(directory, "session-", ".tmp")
                : Files.createTempFile(directory, "session-", ".tmp", PosixFilePermissions.asFileAttribute(
                        EnumSet.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE)));
        try {
            Files.write(staged, WINDOWS ? protect(token, true) : token);
            try {
                Files.move(staged, file(id), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ignored) {
                Files.move(staged, file(id), StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(staged);
        }
    }

    void remove(UUID id) throws IOException { Files.deleteIfExists(file(id)); }

    private Path file(UUID id) { return directory.resolve(id + ".token"); }

    @Structure.FieldOrder({"size", "data"})
    public static class Blob extends Structure {
        public int size;
        public Pointer data;
    }

    private interface Crypt32 extends StdCallLibrary {
        boolean CryptProtectData(Blob input, Pointer description, Pointer entropy, Pointer reserved, Pointer prompt,
                                 int flags, Blob output);
        boolean CryptUnprotectData(Blob input, Pointer description, Pointer entropy, Pointer reserved, Pointer prompt,
                                   int flags, Blob output);
    }

    private interface Kernel32 extends StdCallLibrary {
        Pointer LocalFree(Pointer memory);
    }

    private static final class WindowsLibraries {
        static final Crypt32 CRYPT = Native.load("Crypt32", Crypt32.class);
        static final Kernel32 KERNEL = Native.load("Kernel32", Kernel32.class);
    }

    private static byte[] protect(byte[] bytes, boolean encrypt) throws IOException {
        try (var memory = new Memory(bytes.length)) {
            memory.write(0, bytes, 0, bytes.length);
            var input = new Blob();
            input.size = bytes.length;
            input.data = memory;
            var output = new Blob();
            int noUi = 1;
            boolean success = encrypt ? WindowsLibraries.CRYPT.CryptProtectData(input, null, null, null, null, noUi, output)
                    : WindowsLibraries.CRYPT.CryptUnprotectData(input, null, null, null, null, noUi, output);
            memory.clear();
            if (!success) throw new IOException("Windows 无法" + (encrypt ? "保护" : "读取") + "账户会话");
            try {
                return output.data.getByteArray(0, output.size);
            } finally {
                output.data.clear(output.size);
                WindowsLibraries.KERNEL.LocalFree(output.data);
            }
        }
    }
}
