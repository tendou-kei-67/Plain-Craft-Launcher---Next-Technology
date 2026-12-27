package io.pclnt.minecraft;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import java.util.function.Supplier;

import static io.pclnt.minecraft.VanillaInstaller.*;

/** Downloads the matching Mojang runtime into the selected game folder, never the instance staging area. */
final class JavaRuntimeDownload {
    private static final URI INDEX = URI.create("https://piston-meta.mojang.com/v1/products/java-runtime/2ec0cc96c44e5a76b9c8b7c39df7210883d12871/all.json");
    private static final ReentrantLock LOCK = new ReentrantLock();
    private final VanillaInstaller installer;
    private final HttpClient client;
    private final Supplier<DownloadPreferences> preferences;
    private final Consumer<String> status, manual;

    JavaRuntimeDownload(VanillaInstaller installer, HttpClient client, Supplier<DownloadPreferences> preferences,
                        Consumer<String> status, Consumer<String> manual) {
        this.installer = installer;
        this.client = client;
        this.preferences = preferences;
        this.status = status;
        this.manual = manual;
    }

    Path gameRoot() { return installer.root(); }

    static String platformKey(String os, String arch) {
        return switch (arch.toLowerCase(Locale.ROOT)) {
            case "amd64", "x86_64" -> switch (os) {
                case "windows" -> "windows-x64";
                case "osx" -> "mac-os";
                case "linux" -> "linux";
                default -> "";
            };
            case "aarch64", "arm64" -> switch (os) {
                case "windows" -> "windows-arm64";
                case "osx" -> "mac-os-arm64";
                default -> "";
            };
            case "x86", "i386", "i686" -> os.equals("windows") ? "windows-x86" : os.equals("linux") ? "linux-i386" : "";
            default -> "";
        };
    }

    static JsonObject select(JsonObject index, String platform, int major) {
        var components = index.getAsJsonObject(platform);
        if (components == null) return null;
        for (var component : components.entrySet()) {
            if (component.getKey().equals("minecraft-java-exe")) continue;
            for (var item : component.getValue().getAsJsonArray()) {
                var entry = item.getAsJsonObject();
                String version = string(entry.getAsJsonObject("version"), "name");
                if (version.matches(major + "(?:[.u-].*)?")) return entry.getAsJsonObject("manifest");
            }
        }
        return null;
    }

    Path obtain(int major) throws IOException {
        try {
            LOCK.lockInterruptibly();
            try {
                return install(major);
            } finally {
                LOCK.unlock();
            }
        } catch (InterruptedException cancelled) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("已取消下载 Java");
        } catch (InsufficientSpace full) {
            // The installer already offers to switch game folders for this error.
            throw full;
        } catch (IOException | RuntimeException failure) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("已取消下载 Java");
            String reason = "PCL 没能找到合适的 Java。";
            if (!(failure instanceof Unavailable)) reason += "\n自动下载 Java " + major + " 失败：" + failure.getMessage();
            manual.accept(reason + "\n请在网上搜索并手动安装 Java " + major
                    + "，然后在【设置 → 启动 → 高级选项 → Java 列表】中导入它。");
            throw new IOException("无法自动安装 Java " + major + "：" + failure.getMessage(), failure);
        }
    }

    private static final class Unavailable extends IOException {
        Unavailable() { super("Mojang 未提供适用于当前系统的版本"); }
    }

    private Path install(int major) throws IOException, InterruptedException {
        String platform = platformKey(platform(), System.getProperty("os.arch"));
        if (platform.isEmpty()) throw new Unavailable();
        var runtime = gameRoot().resolve("runtime");
        var target = runtime.resolve("pcl-nt-java-" + major + "-" + platform);
        var existing = executable(target);
        if (Files.isRegularFile(existing) && GameLaunch.probeJavaMajor(existing) == major) return existing;
        if (Thread.interrupted()) throw new InterruptedException();
        status.accept("未找到 Java " + major + "，正在尝试自动下载……");
        String step = "java-runtime-" + major;
        String label = "下载 Java " + major + " 文件";
        TaskIo.stage(step, label, 0, 1);
        var policy = preferences.get();
        var index = DownloadMirrors.read(client, INDEX, DownloadMirrors.sources(INDEX, policy.versions()), policy,
                body -> JsonParser.parseString(body).getAsJsonObject());
        var manifest = index == null ? null : select(index, platform, major);
        if (manifest == null) throw new Unavailable();
        Files.createDirectories(runtime);
        // Do not let concurrent Java scans pick up an incomplete installation.
        var pending = Files.createTempDirectory(runtime, ".pending-");
        try {
            var metadata = pending.resolve("manifest.json");
            installer.fetch(verified(manifest, metadata, true));
            var files = readJson(metadata).getAsJsonObject("files");
            Files.delete(metadata);
            var downloads = new ArrayList<Download>();
            var executables = new ArrayList<Path>();
            var links = new LinkedHashMap<Path, Path>();
            for (var entry : files.entrySet()) {
                if (Thread.interrupted()) throw new InterruptedException();
                var file = entry.getValue().getAsJsonObject();
                var path = resolve(pending, entry.getKey());
                switch (string(file, "type")) {
                    case "directory" -> Files.createDirectories(path);
                    case "file" -> {
                        downloads.add(verified(file.getAsJsonObject("downloads").getAsJsonObject("raw"), path, false));
                        if (file.has("executable") && file.get("executable").getAsBoolean()) executables.add(path);
                    }
                    case "link" -> {
                        var link = Path.of(string(file, "target"));
                        if (link.isAbsolute() || !path.getParent().resolve(link).normalize().startsWith(pending))
                            throw new IOException("Java 文件链接无效：" + entry.getKey());
                        links.put(path, link);
                    }
                    default -> throw new IOException("未知 Java 文件类型：" + entry.getKey());
                }
            }
            installer.fetchAll(downloads, (done, total) -> TaskIo.stage(step, label, done, total + 1));
            if (!platform.startsWith("windows")) {
                for (var path : executables) {
                    if (!path.toFile().setExecutable(true, true)) throw new IOException("无法设置执行权限：" + path);
                }
            }
            for (var link : links.entrySet()) {
                Files.createDirectories(link.getKey().getParent());
                Files.createSymbolicLink(link.getKey(), link.getValue());
            }
            if (Thread.interrupted()) throw new InterruptedException();
            if (GameLaunch.probeJavaMajor(executable(pending)) != major) throw new IOException("Java 版本或运行检查失败");
            if (Thread.interrupted()) throw new InterruptedException();
            if (Files.exists(target)) target = runtime.resolve(target.getFileName() + "-" + java.util.UUID.randomUUID());
            Files.move(pending, target);
            JavaInstallations.runtimeInstalled();
            TaskIo.stage(step, label, 1, 1);
            status.accept("已自动安装 Java " + major + "！");
            return executable(target);
        } finally {
            if (Files.exists(pending)) {
                try (var paths = Files.walk(pending)) {
                    for (var path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
                }
            }
        }
    }

    private static Path executable(Path root) {
        return root.resolve(switch (platform()) {
            case "windows" -> "bin/java.exe";
            case "osx" -> "jre.bundle/Contents/Home/bin/java";
            default -> "bin/java";
        });
    }

    private static Download verified(JsonObject info, Path path, boolean manifest) throws IOException {
        var file = Download.of(info, path);
        String base = manifest ? "https://piston-meta.mojang.com/v1/packages/" : "https://piston-data.mojang.com/v1/objects/";
        if (file.size() < 0 || !file.digest().matches("[a-f0-9]{40}") || !"SHA-1".equals(file.algorithm())
                || !file.uri().toString().startsWith(base + file.digest() + "/")) {
            throw new IOException("Java 下载清单校验失败：" + path.getFileName());
        }
        return file;
    }
}
