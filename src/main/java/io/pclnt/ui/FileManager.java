package io.pclnt.ui;

import java.awt.Desktop;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

final class FileManager {
    private FileManager() {}

    static void reveal(Path file) throws IOException {
        var path = file.toAbsolutePath().normalize();
        if (Files.isDirectory(path)) {
            open(path);
        } else if (com.sun.jna.Platform.isWindows()) {
            var explorer = Path.of(System.getenv().getOrDefault("SystemRoot", "C:\\Windows"), "explorer.exe");
            new ProcessBuilder(explorer.toString(), "/select," + path).start();
        } else if (com.sun.jna.Platform.isMac()) {
            new ProcessBuilder("/usr/bin/open", "-R", path.toString()).start();
        } else if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE_FILE_DIR)) {
            Desktop.getDesktop().browseFileDirectory(path.toFile());
        } else {
            open(path.getParent());
        }
    }

    static void open(Path directory) throws IOException {
        var path = directory.toAbsolutePath().normalize();
        if (!Files.isDirectory(path)) throw new IOException("文件夹不存在：" + path);
        var os = System.getProperty("os.name").toLowerCase(Locale.ROOT);
        if (os.startsWith("windows")) {
            var explorer = Path.of(System.getenv().getOrDefault("SystemRoot", "C:\\Windows"), "explorer.exe");
            new ProcessBuilder(explorer.toString(), path.toString()).start();
        } else if (os.startsWith("mac")) {
            new ProcessBuilder("/usr/bin/open", path.toString()).start();
        } else if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.OPEN)) {
            Desktop.getDesktop().open(path.toFile());
        } else {
            new ProcessBuilder("xdg-open", path.toString()).start();
        }
    }
}
