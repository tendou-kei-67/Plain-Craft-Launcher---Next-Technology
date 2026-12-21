package io.pclnt.server;

import com.google.gson.JsonParser;
import java.io.IOException;
import java.net.URI;
import java.net.http.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.zip.ZipInputStream;

/** Resolve PHP CLI only on explicit opt-in. No external php -S listener. */
public final class PhpRuntime {
    private static final boolean WINDOWS = java.io.File.separatorChar == '\\';
    private static final String BINARY = WINDOWS ? "php.exe" : "php";
    private static final String RELEASES = "https://downloads.php.net/~windows/releases/";

    private static boolean works(Path php) {
        if (!Files.isRegularFile(php) || !Files.isExecutable(php)) return false;
        try {
            var proc = new ProcessBuilder(php.toString(), "-n", "-r", "exit(PHP_VERSION_ID>=80200?0:1);")
                    .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
            if (!proc.waitFor(6, TimeUnit.SECONDS)) proc.destroyForcibly();
            else return proc.exitValue() == 0;
        } catch (IOException ignored) {
        } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        return false;
    }

    private static Path find(Path data) {
        var paths = new LinkedHashSet<Path>();
        String explicit = System.getenv("PCLNT_PHP");
        if (explicit != null && !explicit.isBlank()) paths.add(Path.of(explicit));
        paths.add(data.resolve("runtime/php").resolve(BINARY));
        if (WINDOWS) paths.add(Path.of("").toAbsolutePath().getRoot().resolve("PCL-NT-Tools/php-8.4/php.exe"));
        for (var part : System.getenv().getOrDefault("PATH", "").split(java.io.File.pathSeparator)) {
            try {
                Path base = Path.of(part.replace("\"", ""));
                if (base.isAbsolute()) paths.add(base.resolve(BINARY));
            } catch (InvalidPathException ignored) {}
        }
        if (!WINDOWS) for (var s : List.of("/usr/bin/php","/opt/homebrew/bin/php","/usr/local/bin/php")) paths.add(Path.of(s));
        return paths.stream().filter(PhpRuntime::works).findFirst().orElse(null);
    }

    public static Path ensure(Path data, Consumer<String> progress) throws Exception {
        Path found = find(data);
        if (found != null) return found;
        progress.accept("未检测到 PHP，正在安装 PHP CLI…");
        if (WINDOWS) installWindows(data.resolve("runtime"), progress);
        else {
            List<String> cmd;
            if (Files.isExecutable(Path.of("/usr/bin/apt-get")))
                cmd = List.of("/usr/bin/pkexec", "/usr/bin/apt-get", "install", "-y", "php-cli");
            else if (Files.isExecutable(Path.of("/usr/bin/pacman")))
                cmd = List.of("/usr/bin/pkexec", "/usr/bin/pacman", "-S", "--needed", "--noconfirm", "php");
            else if (System.getProperty("os.name").startsWith("Mac")) {
                String brew = Files.isExecutable(Path.of("/opt/homebrew/bin/brew")) ? "/opt/homebrew/bin/brew" : "/usr/local/bin/brew";
                cmd = List.of(brew, "install", "php");
            } else throw new IOException("此系统需安装 PHP CLI 8.2 或更新版本");
            progress.accept("正在安装 PHP，请在系统提示中授权…");
            var process = new ProcessBuilder(cmd).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.INHERIT).start();
            if (process.waitFor() != 0) throw new IOException("系统未完成 PHP 安装，请检查软件源或系统授权");
        }
        found = find(data);
        if (found == null) throw new IOException("PHP CLI 8.2+ 未能运行，请检查运行库或设置 PCLNT_PHP");
        return found;
    }

    private static void installWindows(Path runtime, Consumer<String> progress) throws Exception {
        Files.createDirectories(runtime);
        var download = Files.createTempFile(runtime, "php-", ".zip");
        try (var http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL)
                .connectTimeout(Duration.ofSeconds(15)).build()) {
            var meta = http.send(request("releases.json"), HttpResponse.BodyHandlers.ofString());
            if (meta.statusCode() != 200) throw new IOException("无法读取 PHP 官方版本信息");
            var zip = JsonParser.parseString(meta.body()).getAsJsonObject().getAsJsonObject("8.4")
                    .getAsJsonObject("nts-vs17-x64").getAsJsonObject("zip");
            var name = zip.get("path").getAsString();
            if (!name.matches("php-8\\.4\\.\\d+-nts-Win32-vs17-x64\\.zip")) throw new IOException("PHP 发布信息异常");
            var response = http.send(request(name), HttpResponse.BodyHandlers.ofFile(download));
            if (response.statusCode() != 200) throw new IOException("PHP 下载失败，HTTP " + response.statusCode());
            progress.accept("正在校验 PHP 安装包…");
            unpack(download, zip.get("sha256").getAsString(), runtime);
        } finally { Files.deleteIfExists(download); }
    }

    private static HttpRequest request(String file) {
        return HttpRequest.newBuilder(URI.create(RELEASES + file)).timeout(Duration.ofMinutes(10)).GET().build();
    }

    static void unpack(Path download, String digest, Path runtime) throws Exception {
        var hash = MessageDigest.getInstance("SHA-256");
        try (var input = Files.newInputStream(download)) {
            byte[] buffer = new byte[65536];
            for (int n; (n = input.read(buffer)) >= 0;) hash.update(buffer, 0, n);
        }
        if (!HexFormat.of().formatHex(hash.digest()).equalsIgnoreCase(digest)) throw new IOException("PHP 安装包校验失败");
        var stage = Files.createTempDirectory(runtime, "php-");
        try {
            try (var archive = new ZipInputStream(Files.newInputStream(download))) {
                for (var entry = archive.getNextEntry(); entry != null; entry = archive.getNextEntry()) {
                    if (!entry.getName().matches("(?i)php\\.exe|[a-z0-9_.-]+\\.dll|license\\.txt")) continue;
                    Files.copy(archive, stage.resolve(entry.getName()));
                }
            }
            if (!works(stage.resolve(BINARY))) throw new IOException("PHP 无法运行，请检查 Visual C++ x64 运行库");
            var destination = runtime.resolve("php");
            var old = runtime.resolve("php-old-" + UUID.randomUUID());
            if (Files.exists(destination)) Files.move(destination, old);
            try { Files.move(stage, destination); }
            catch (IOException failed) {
                if (Files.exists(old) && Files.notExists(destination)) Files.move(old,destination);
                throw failed;
            }
        } finally {
            if (Files.isDirectory(stage, LinkOption.NOFOLLOW_LINKS)) {
                try (var children = Files.newDirectoryStream(stage)) {
                    for (var child : children) Files.deleteIfExists(child);
                }
                Files.deleteIfExists(stage);
            }
        }
    }
}
