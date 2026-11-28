package io.pclnt.ui;

import java.io.IOException;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** Clears generated files under registered Java Edition game folders. */
final class GameCleanup {
    private static final Set<String> GAME_JUNK_DIRECTORIES = Set.of("logs", "crash-reports", "natives", "natives-windows-x86_64");
    private static final Pattern JVM_CRASH_FILE = Pattern.compile("hs_err_pid[0-9]+(?:\\.[^.]+)?");

    record Result(long deleted, long skipped) {}

    private final Set<Path> visited = new HashSet<>();
    private long deleted;
    private long skipped;

    static Result run(List<Path> roots) {
        var cleanup = new GameCleanup();
        roots.forEach(cleanup::gameFolder);
        return new Result(cleanup.deleted, cleanup.skipped);
    }

    private void gameFolder(Path folder) {
        if (!Files.isDirectory(folder)) return;
        try {
            Path root = folder.toRealPath();
            if (root.getParent() == null) return;
            Path versions = root.resolve("versions");
            if (!isLocalDirectory(versions)) return;
            gameDirectory(root);
            deleteTree(root.resolve(".pcl-nt-cache"));
            try (var instances = Files.newDirectoryStream(versions)) {
                for (Path instance : instances) {
                    if (isLocalDirectory(instance)) gameDirectory(instance);
                }
            }
        } catch (IOException | java.nio.file.DirectoryIteratorException error) {
            skipped++;
        }
    }

    private void gameDirectory(Path directory) throws IOException {
        if (!visited.add(directory)) return;
        for (String name : GAME_JUNK_DIRECTORIES) deleteTree(directory.resolve(name));
        try (var children = Files.newDirectoryStream(directory)) {
            for (Path child : children) {
                String name = child.getFileName().toString().toLowerCase(Locale.ROOT);
                if (Files.isRegularFile(child, NOFOLLOW_LINKS) && (name.endsWith(".log")
                        || name.equals("wailaerroroutput.txt") || JVM_CRASH_FILE.matcher(name).matches())) {
                    deleteFile(child);
                }
            }
        }
    }

    private void deleteTree(Path directory) {
        try {
            if (!isLocalDirectory(directory)) return;
            Files.walkFileTree(directory, new SimpleFileVisitor<>() {
                @Override public FileVisitResult preVisitDirectory(Path path, BasicFileAttributes attributes) throws IOException {
                    return isLocalDirectory(path) ? FileVisitResult.CONTINUE : FileVisitResult.SKIP_SUBTREE;
                }

                @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
                    if (attributes.isRegularFile() && !attributes.isSymbolicLink()) deleteFile(file);
                    return FileVisitResult.CONTINUE;
                }

                @Override public FileVisitResult visitFileFailed(Path path, IOException error) {
                    skipped++;
                    return FileVisitResult.CONTINUE;
                }

                @Override public FileVisitResult postVisitDirectory(Path path, IOException error) {
                    if (error != null) {
                        skipped++;
                    } else {
                        try {
                            Files.deleteIfExists(path);
                        } catch (DirectoryNotEmptyException ignored) {
                            // Leave a directory in place if it still contains a link or an inaccessible file.
                        } catch (IOException failure) {
                            skipped++;
                        }
                    }
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException error) {
            skipped++;
        }
    }

    private void deleteFile(Path file) {
        try {
            if (file.toRealPath().equals(file) && Files.deleteIfExists(file)) deleted++;
        } catch (java.nio.file.NoSuchFileException ignored) {
            // A game log may already have been rotated or removed.
        } catch (IOException error) {
            skipped++;
        }
    }

    private static boolean isLocalDirectory(Path path) throws IOException {
        // NOFOLLOW_LINKS rejects symlinks. Checking the real path also rejects redirected junctions.
        return Files.isDirectory(path, NOFOLLOW_LINKS) && path.toRealPath().equals(path);
    }
}
