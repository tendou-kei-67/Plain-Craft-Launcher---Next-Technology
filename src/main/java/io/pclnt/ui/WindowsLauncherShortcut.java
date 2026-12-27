package io.pclnt.ui;

import com.sun.jna.Native;
import com.sun.jna.win32.StdCallLibrary;
import io.pclnt.Main;
import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Base64;
import java.util.concurrent.TimeUnit;

final class WindowsLauncherShortcut {
    private static final int DESKTOP = 0x10;
    private static final int PROGRAMS = 0x02;
    private static final String NAME = "PCL-NT.lnk";
    private static final String CREATE_LINK = """
            $ErrorActionPreference = 'Stop'
            $shell = New-Object -ComObject WScript.Shell
            $link = $shell.CreateShortcut($env:PCLNT_LINK_FILE)
            $link.TargetPath = $env:PCLNT_LINK_JAVA
            $link.Arguments = $env:PCLNT_LINK_ARGS
            $link.WorkingDirectory = $env:PCLNT_LINK_WORKING_DIR
            $link.IconLocation = $env:PCLNT_LINK_ICON + ',0'
            $link.Description = 'PCL-NT'
            $link.Save()
            """;

    public interface Shell extends StdCallLibrary {
        int SHGetFolderPathW(com.sun.jna.Pointer window, int folder, com.sun.jna.Pointer token, int flags, char[] path);
    }

    record Locations(Path desktop, Path startMenu) {}

    private WindowsLauncherShortcut() {}

    static Locations locations() throws IOException {
        var shell = Native.load("shell32", Shell.class);
        return new Locations(folder(shell, DESKTOP).resolve(NAME), folder(shell, PROGRAMS).resolve(NAME));
    }

    static Path startupFile() throws IOException {
        return folder(Native.load("shell32",Shell.class),0x07).resolve("PCL-NT Startup.lnk");
    }

    private static Path folder(Shell shell, int id) throws IOException {
        char[] buffer = new char[260];
        if (shell.SHGetFolderPathW(null, id, null, 0, buffer) != 0) {
            throw new IOException("无法读取 Windows 快捷方式目录");
        }
        return Path.of(Native.toString(buffer));
    }

    static void create(Path destination, Path dataDirectory) throws IOException, InterruptedException {
        Path jar;
        try {
            jar = Path.of(Main.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        } catch (URISyntaxException | IllegalArgumentException failure) {
            throw new IOException("无法识别启动器 JAR 的位置", failure);
        }
        if (!Files.isRegularFile(jar)) {
            throw new IOException("请从打包后的 JAR 启动 PCL-NT，再创建快捷方式");
        }
        create(destination,dataDirectory,jar.getParent(),"-jar \""+jar+"\"");
    }

    static void create(Path destination, Path dataDirectory, Path workingDirectory, String arguments)
            throws IOException, InterruptedException {
        var java = Path.of(System.getProperty("java.home"), "bin", "javaw.exe");
        if (!Files.isRegularFile(java)) throw new IOException("找不到 javaw.exe");
        Files.createDirectories(dataDirectory);
        Path icon = dataDirectory.toAbsolutePath().resolve("PCL-NT.ico");
        try (var resource = Main.class.getResourceAsStream("/io/pclnt/ui/pcl-shortcut.ico")) {
            if (resource == null) throw new IOException("找不到 PCL-NT 快捷方式图标");
            Files.copy(resource, icon, StandardCopyOption.REPLACE_EXISTING);
        }
        var parent = Files.createDirectories(destination.toAbsolutePath().getParent());
        var staged = Files.createTempFile(parent, ".pcl-nt-shortcut-", ".lnk");
        try {
            Path powershell = Path.of(System.getenv().getOrDefault("SystemRoot", "C:\\Windows"),
                    "System32", "WindowsPowerShell", "v1.0", "powershell.exe");
            String script = Base64.getEncoder().encodeToString(CREATE_LINK.getBytes(StandardCharsets.UTF_16LE));
            var command = new ProcessBuilder(powershell.toString(), "-NoProfile", "-NonInteractive", "-EncodedCommand", script)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD);
            var environment = command.environment();
            environment.put("PCLNT_LINK_FILE", staged.toString());
            environment.put("PCLNT_LINK_JAVA", java.toString());
            environment.put("PCLNT_LINK_ARGS", arguments);
            environment.put("PCLNT_LINK_WORKING_DIR", workingDirectory.toString());
            environment.put("PCLNT_LINK_ICON", icon.toString());
            Process process = command.start();
            try {
                if (!process.waitFor(15, TimeUnit.SECONDS)) throw new IOException("创建快捷方式超时");
                if (process.exitValue() != 0 || Files.size(staged) == 0) throw new IOException("Windows 未能写入快捷方式");
            } finally {
                if (process.isAlive()) process.destroyForcibly();
            }
            Files.move(staged, destination.toAbsolutePath(), StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(staged);
        }
    }
}
