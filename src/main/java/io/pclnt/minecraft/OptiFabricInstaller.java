package io.pclnt.minecraft;

import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.function.BiConsumer;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.zip.ZipFile;

import static io.pclnt.minecraft.VanillaInstaller.*;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** PCL-CE's Fabric + OptiFine installation, with OptiFabric downloaded as a separate mod. */
public final class OptiFabricInstaller {
    private static final Pattern GAME = Pattern.compile("1\\.(\\d{1,2})(?:\\.(\\d{1,2}))?(?:-(?:pre|rc)\\d+)?");
    private static final Pattern FINE_NAME = Pattern.compile("(?i)(?:preview_)?OptiFine_(1\\.\\d+(?:\\.\\d+)?(?:-(?:pre|rc)\\d+)?)_(HD_U_[\\w.]+)\\.jar");
    private static final Pattern BRIDGE_NAME = Pattern.compile("(?i)optifabric-[\\w.+-]+\\.jar");
    private final CommunityResources resources;

    public OptiFabricInstaller(CommunityResources resources) { this.resources = resources; }

    public static boolean supportsCombination(String game) {
        var match = GAME.matcher(game);
        if (!match.matches()) return false;
        int minor = Integer.parseInt(match.group(1));
        int patch = match.group(2) == null ? 0 : Integer.parseInt(match.group(2));
        return minor < 20 || minor == 20 && patch <= 4;
    }

    public static boolean needsOrigins(String game) {
        return game.matches("1\\.1[45](?:\\.\\d+)?(?:-(?:pre|rc)\\d+)?");
    }

    public List<CommunityResources.File> releases(String game) throws IOException, InterruptedException {
        if (!supportsCombination(game) || needsOrigins(game)) return List.of();
        return resources.optiFabricFiles(game).stream().filter(file -> eligible(file, game))
                .sorted(Comparator.comparing(CommunityResources.File::published).reversed()).toList();
    }

    public static String version(CommunityResources.File file) {
        return file.name().toLowerCase(Locale.ROOT).replaceFirst("^optifabric-v?", "").replaceFirst("\\.jar$", "");
    }

    private static boolean eligible(CommunityResources.File file, String game) {
        return file.gameVersions().contains(game) && BRIDGE_NAME.matcher(file.name()).matches()
                && file.size() > 0 && file.sha1().matches("(?i)[0-9a-f]{40}") && file.url() != null
                && "https".equalsIgnoreCase(file.url().getScheme()) && file.url().getHost() != null
                && file.url().getHost().toLowerCase(Locale.ROOT).endsWith(".forgecdn.net");
    }

    public Instance install(VanillaInstaller installer, OptiFineInstaller optiFine, VanillaCatalog.Version game,
                            FabricMeta.Loader loader, boolean legacy, Modrinth.Release api,
                            OptiFineInstaller.Release fine, CommunityResources.File bridge,
                            Predicate<Instance> isolated, BiConsumer<Integer, Integer> progress)
            throws IOException, InterruptedException {
        if (!supportsCombination(game.id()) || bridge != null && (legacy || needsOrigins(game.id()) || !eligible(bridge, game.id()))) {
            throw new IOException("所选 OptiFine、Fabric 和 OptiFabric 版本不兼容");
        }
        var cache = Files.createDirectories(installer.root().resolve(".pcl-nt-cache"));
        var temporary = Files.createTempDirectory(cache, "optifabric-");
        try {
            try (var prepared = new Prepared(temporary, optiFine.checkedFileName(game, fine), bridge)) {
                TaskIo.stage("optifine-download", "下载 OptiFine 主文件", 0, 1);
                optiFine.downloadAsMod(game, fine, prepared.finePath());
                TaskIo.stage("optifine-download", "下载 OptiFine 主文件", 1, 1);
                if (bridge != null) {
                    TaskIo.stage("optifabric-download", "下载 OptiFabric", 0, 1);
                    resources.download(bridge, prepared.bridgePath());
                    if (!bridgeVersion(prepared.bridgePath()).equalsIgnoreCase(version(bridge))) {
                        throw new IOException("下载的 OptiFabric 模组版本无效");
                    }
                    TaskIo.stage("optifabric-download", "下载 OptiFabric", 1, 1);
                }
                TaskIo.stage("optifine-install", "安装 OptiFine", 0, 1);
                var installed = installer.installFabric(game, loader, api, isolated, progress, legacy, prepared);
                TaskIo.stage("optifine-install", "安装 OptiFine", 1, 1);
                return installed;
            }
        } finally { Files.deleteIfExists(temporary); }
    }

    record Prepared(Path directory, String fineFile, CommunityResources.File bridge) implements AutoCloseable {
        Path finePath() { return directory.resolve(fineFile); }
        Path bridgePath() { return bridge == null ? null : directory.resolve(bridge.name()); }
        List<Path> files() { return bridge == null ? List.of(finePath()) : List.of(finePath(), bridgePath()); }
        String suffix() { return "-OptiFine_" + fineVersion(fineFile, ""); }

        @Override public void close() throws IOException {
            for (var path : files()) Files.deleteIfExists(path);
        }
    }

    static String fineVersion(String name, String game) {
        var match = FINE_NAME.matcher(name);
        return match.matches() && (game.isEmpty() || game.equals(match.group(1))) ? match.group(2) : "";
    }

    static boolean isFineMod(Path jar) {
        if (!Files.isRegularFile(jar, NOFOLLOW_LINKS)) return false;
        try (var archive = new ZipFile(jar.toFile())) {
            return archive.getEntry("optifine/Installer.class") != null || archive.getEntry("optifine/OptiFineTweaker.class") != null;
        } catch (IOException error) { return false; }
    }

    static String bridgeVersion(Path jar) {
        if (!Files.isRegularFile(jar, NOFOLLOW_LINKS)) return "";
        try (var archive = new ZipFile(jar.toFile())) {
            var entry = archive.getEntry("fabric.mod.json");
            if (entry == null || entry.getSize() <= 0 || entry.getSize() > 64 * 1024) return "";
            try (var input = archive.getInputStream(entry)) {
                var mod = JsonParser.parseString(new String(input.readNBytes(64 * 1024), StandardCharsets.UTF_8)).getAsJsonObject();
                return string(mod, "id").equals("optifabric") ? string(mod, "version").replaceFirst("^[vV]", "") : "";
            }
        } catch (IOException | RuntimeException invalid) { return ""; }
    }
}
