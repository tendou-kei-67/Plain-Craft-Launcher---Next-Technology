package io.pclnt.minecraft;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.jar.JarFile;

/** Selects the platform JAR from the public PCL-NT release. */
public enum LauncherRelease {
    WINDOWS_X64("Windows x64", "windows-x64"),
    MACOS_X64("macOS Intel", "macos-x64", "macos"),
    MACOS_ARM64("macOS Apple 芯片", "macos-arm64", "macos-aarch64", "macos"),
    UBUNTU_DEBIAN_X64("Ubuntu / Debian x64", "ubuntu-debian-x64", "ubuntu-debian", "linux-x64"),
    ARCH_X64("Arch Linux x64", "arch-linux-x64", "arch-linux", "linux-x64"),
    LINUX_ARM64("Linux ARM64", "linux-aarch64", "linux-arm64", "ubuntu-debian", "arch-linux");

    private static final String REPOSITORY = "tendou-kei-67/Plain-Craft-Launcher---Next-Technology";
    public static final String REPOSITORY_URL = "https://github.com/" + REPOSITORY;
    private static final URI LATEST = URI.create("https://api.github.com/repos/" + REPOSITORY + "/releases/latest");
    private static final String ASSETS = REPOSITORY_URL + "/releases/download/";
    private final String title;
    private final List<String> suffixes;

    LauncherRelease(String title, String... suffixes) {
        this.title = title;
        this.suffixes = List.of(suffixes);
    }

    @Override public String toString() { return title; }

    public static LauncherRelease current() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        boolean arm = List.of("arm64", "aarch64").contains(System.getProperty("os.arch", "").toLowerCase(Locale.ROOT));
        if (os.startsWith("mac")) return arm ? MACOS_ARM64 : MACOS_X64;
        if (!os.contains("linux")) return WINDOWS_X64;
        if (arm) return LINUX_ARM64;
        try {
            for (String line : Files.readAllLines(Path.of("/etc/os-release"))) {
                if (!(line.startsWith("ID=") || line.startsWith("ID_LIKE="))) continue;
                String value = line.substring(line.indexOf('=') + 1).replace("\"", "");
                if (List.of(value.split("\\s+")).contains("arch")) return ARCH_X64;
            }
        } catch (IOException ignored) {
            // Linux x64 releases share the same JavaFX target.
        }
        return UBUNTU_DEBIAN_X64;
    }

    record Asset(String name, URI url, String digest, long size) {}

    Asset select(JsonObject release) throws IOException {
        String tag = VanillaInstaller.string(release, "tag_name");
        if (!tag.matches("[A-Za-z0-9][A-Za-z0-9._-]*")) throw new IOException("PCL-NT 发布版本标签无效");
        var assets = VanillaInstaller.array(release, "assets");
        for (String suffix : suffixes) {
            for (var value : assets) {
                if (!(value instanceof JsonObject asset)) continue;
                String name = VanillaInstaller.string(asset, "name");
                if (!name.toLowerCase(Locale.ROOT).matches("pcl-nt-[a-z0-9][a-z0-9._-]*-" + suffix + "\\.jar")) continue;
                String url = ASSETS + tag + "/" + name;
                if (!url.equals(VanillaInstaller.string(asset, "browser_download_url"))) continue;
                var hash = VanillaInstaller.string(asset, "digest");
                long size = asset.has("size") ? asset.get("size").getAsLong() : -1;
                if (!hash.matches("sha256:[a-fA-F0-9]{64}") || size < 64 * 1024 || size > 128L * 1024 * 1024) continue;
                return new Asset(name, URI.create(url), hash.substring(7).toLowerCase(Locale.ROOT), size);
            }
        }
        throw new IOException("当前 PCL-NT Release 缺少 " + title + " 的可校验 JAR");
    }

    Path download(HttpClient client, VanillaInstaller installer, Path cache) throws IOException, InterruptedException {
        var asset = DownloadMirrors.read(client, LATEST, body -> select(JsonParser.parseString(body).getAsJsonObject()));
        if (asset == null) throw new IOException("未找到 PCL-NT 的公开发布版本");
        var jar = cache.resolve(asset.digest()).resolve(asset.name());
        installer.fetchRelease(asset.url(), jar, asset.digest(), asset.size());
        try (var file = new JarFile(jar.toFile(), false)) {
            var manifest = file.getManifest();
            String main = manifest == null ? "" : manifest.getMainAttributes().getValue("Main-Class");
            boolean universal = "io.pclnt.release.PlatformMain".equals(main);
            String architecture = this == MACOS_ARM64 || this == LINUX_ARM64 ? "arm64" : "x64";
            if (universal && file.getEntry("runtime/" + architecture + ".jar") == null)
                throw new IOException("PCL-NT 发布包缺少 " + architecture + " 运行库");
            if (!universal && !"io.pclnt.Main".equals(main)) throw new IOException("发布资产不是可运行的 PCL-NT JAR");
        }
        return jar;
    }
}
