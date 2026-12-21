package io.pclnt.link;

import java.io.*;
import java.net.URI;
import java.net.http.*;
import java.nio.file.*;
import java.security.*;
import java.time.Duration;
import java.util.*;
import java.util.function.Consumer;
import java.util.zip.ZipFile;

/** Pin the upstream archive. Re-extract only the required binaries into a private per-session directory. */
final class EasyTier implements AutoCloseable {
    static final String VERSION = "v2.6.4";
    // GitHub release asset digests, EasyTier/EasyTier v2.6.4.
    private static final Map<String, String> HASHES = Map.of(
            "windows-x86_64", "27af91e270e554709b048bd32327fefd2dfce5062ae1e8701af7550c6f525f84",
            "windows-arm64", "37023f8a3451c9234b17ee2089a03dc344ce90d803b5b359cb6c46682b0549b4",
            "linux-x86_64", "61b659eaedba658fa66fe47d17e1426cdd77e5d02fa15fed447bb4357c09dfd6",
            "linux-aarch64", "f533ec25a7ea714e09f645615012200278058525795cc3bb690ff011aec1a70f",
            "macos-x86_64", "89fc28a6e6995259d76ce3f11775220e8a21c760e94df91a6a9db30a69b6982e",
            "macos-aarch64", "4be1882d1aa36d31c1d6ba0596f2cf8a097e371f8da124212324b2e0f8df7e4b");
    private final Path cache;
    private Path work;
    private final String platform = platform(System.getProperty("os.name"), System.getProperty("os.arch"));
    private final String suffix = platform.startsWith("windows") ? ".exe" : "";

    EasyTier(Path cache) { this.cache = cache; }

    static String platform(String os, String arch) {
        String system = os.startsWith("Windows") ? "windows" : os.startsWith("Mac") ? "macos" : os.toLowerCase(Locale.ROOT);
        return system + "-" + switch (arch) {
            case "amd64", "x86_64" -> "x86_64";
            case "aarch64", "arm64" -> system.equals("windows") ? "arm64" : "aarch64";
            default -> arch;
        };
    }

    String binary(String name) { return work.resolve("easytier-" + name + suffix).toString(); }

    void prepare(Consumer<LinkProgress> status) throws IOException, InterruptedException {
        String hash = HASHES.get(platform);
        if (hash == null) throw new IOException("暂不支持此系统或架构：" + platform);
        Files.createDirectories(cache);
        String name = "easytier-" + platform + "-" + VERSION + ".zip";
        Path zip = cache.resolve(name);
        if (!verified(zip, hash)) {
            status.accept(LinkProgress.stage("正在请求联机模块……"));
            Path part = Files.createTempFile(cache, "download-", ".part");
            try (var http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(12))
                    .followRedirects(HttpClient.Redirect.NORMAL).build()) {
                var request = HttpRequest.newBuilder(URI.create("https://github.com/EasyTier/EasyTier/releases/download/"
                        + VERSION + "/" + name)).timeout(Duration.ofMinutes(6)).build();
                var result = http.send(request, LinkProgress.download(part, status));
                status.accept(LinkProgress.stage("正在校验联机模块……"));
                if (result.statusCode() != 200 || !verified(part, hash)) throw new IOException("下载或 SHA-256 校验失败");
                Files.move(part, zip, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException e) {
                throw new IOException("联机模块下载失败，请从 EasyTier 官方发布页下载 " + name + " 放入 " + cache + " 后重试。", e);
            } finally {
                Files.deleteIfExists(part);
            }
        }
        status.accept(LinkProgress.stage("正在解压联机模块……"));
        work = Files.createTempDirectory(cache, "room-");
        var required = new HashSet<>(List.of("easytier-core" + suffix, "easytier-cli" + suffix));
        if (!suffix.isEmpty()) required.add("Packet.dll");
        try (var archive = new ZipFile(zip.toFile())) {
            for (var entry : Collections.list(archive.entries())) {
                String file = entry.getName().substring(entry.getName().lastIndexOf('/') + 1);
                if (!required.remove(file)) continue;
                var target = work.resolve(file);
                try (var in = archive.getInputStream(entry)) { Files.copy(in, target); }
                if (suffix.isEmpty() && !target.toFile().setExecutable(true, true)) throw new IOException("无法设置联机模块执行权限。");
            }
        }
        if (!required.isEmpty()) throw new IOException("联机模块缺少文件：" + required);
    }

    private static boolean verified(Path path, String hash) throws IOException {
        if (!Files.isRegularFile(path) || Files.size(path) > 128L * 1024 * 1024) return false;
        try (var in = new DigestInputStream(Files.newInputStream(path), MessageDigest.getInstance("SHA-256"))) {
            in.transferTo(OutputStream.nullOutputStream());
            return HexFormat.of().formatHex(in.getMessageDigest().digest()).equals(hash);
        } catch (NoSuchAlgorithmException e) { throw new AssertionError(e); }
    }

    @Override public void close() {
        if (work == null) return;
        // Windows may briefly hold the executable and Packet.dll after process termination.
        boolean interrupted = Thread.interrupted();
        try {
            for (int attempt = 0; attempt < 8; attempt++) {
                try {
                    for (String name : List.of("cli", "core")) Files.deleteIfExists(Path.of(binary(name)));
                    Files.deleteIfExists(work.resolve("Packet.dll"));
                    Files.deleteIfExists(work);
                    return;
                } catch (IOException failure) {
                    if (attempt == 7) System.getLogger(EasyTier.class.getName()).log(System.Logger.Level.WARNING,
                            "联机模块临时目录清理失败：" + work, failure);
                    try { Thread.sleep(100); } catch (InterruptedException e) { interrupted = true; }
                }
            }
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }
}
