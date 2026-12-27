package io.pclnt.minecraft;

import io.pclnt.minecraft.VanillaInstaller.Instance;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

public final class GameCrashReport {
    private static final System.Logger LOG = System.getLogger(GameCrashReport.class.getName());
    private static final int MAX_FILE_BYTES = 24 * 1024 * 1024;
    private static final String OUTPUT_NAME = "游戏崩溃前的输出.txt";
    private static final String LAUNCHER_MARKER = "以下为游戏输出的最后一段内容";
    private static final Pattern CREDENTIAL = Pattern.compile(
            "(?i)((?:--(?:accessToken|clientToken|refreshToken|session)[\"']?\\s+[\"']?|"
                    + "[\"']?(?:access_?token|refresh_?token|client_?token)[\"']?(?:\\s*[:=]\\s*|[ \\t]+)[\"']?|"
                    + "authorization\\s*[:=]\\s*bearer\\s+))[^\\s\"',;]+");
    private static final Pattern HOME_NAME = Pattern.compile("(?i)([/\\\\](?:Users|home)[/\\\\])[^/\\\\\r\n\"'<>]+(?=[/\\\\])");

    private enum Kind { GAME, JVM, CRASH, EXTRA }
    private record LogFile(String name, String text, Instant modified) {}

    private final String message;
    private final String output;
    private final Map<String, String> files;

    private GameCrashReport(String message, String output, Map<String, String> files) {
        this.message = message;
        this.output = output;
        this.files = files;
    }

    public static GameCrashReport collect(Path root, Path gameDirectory, Instance instance, Path launcherData,
                                          List<String> output, MicrosoftLogin.Session microsoft, Yggdrasil.Session thirdParty) {
        return collect(root, gameDirectory, instance, launcherData, output, microsoft, thirdParty,
                instance.directory().resolve(GameCrashWatch.OUTPUT).getParent());
    }

    public static GameCrashReport collect(Path root, Path gameDirectory, Instance instance, Path launcherData,
                                          List<String> output, MicrosoftLogin.Session microsoft, Yggdrasil.Session thirdParty,
                                          Path logs) {
        var credentials = new ArrayList<String>();
        if (microsoft != null) {
            credentials.add(microsoft.accessToken());
            credentials.add(microsoft.refreshToken());
        }
        if (thirdParty != null) {
            credentials.add(thirdParty.accessToken());
            credentials.add(thirdParty.clientToken());
        }
        var candidates = new LinkedHashSet<Path>();
        collectPaths(gameDirectory.resolve("crash-reports"), true, candidates);
        collectPaths(root, false, candidates);
        collectPaths(gameDirectory, false, candidates);
        candidates.add(gameDirectory.resolve("logs/latest.log"));
        candidates.add(gameDirectory.resolve("logs/debug.log"));

        var files = new LinkedHashMap<String, String>();
        var gameLogs = new LinkedHashMap<String, LogFile>();
        var extraLogs = new ArrayList<LogFile>();
        LogFile direct = null, jvm = null, crash = null;
        Instant now = Instant.now();
        for (Path candidate : candidates) {
            String name = candidate.getFileName().toString();
            String lower = name.toLowerCase(Locale.ROOT);
            Kind kind = kind(lower);
            if (kind == null) continue;
            var log = read(candidate, name, now);
            if (log == null) continue;
            if (kind == Kind.EXTRA && log.text().contains(LAUNCHER_MARKER)
                    && List.of("启动器日志.txt", "pcl 启动器日志.txt", "pcl2 启动器日志.txt", "log1.txt").contains(lower)) {
                if (direct == null) direct = log;
                gameLogs.put(lower, log);
                continue;
            }
            switch (kind) {
                case CRASH -> {
                    if (direct == null) direct = log;
                    if (crash == null || log.modified().isAfter(crash.modified())) crash = log;
                }
                case JVM -> {
                    if (direct == null) direct = log;
                    if (jvm == null || log.modified().isAfter(jvm.modified())) jvm = log;
                }
                case GAME -> {
                    direct = log;
                    gameLogs.put(lower, log);
                }
                case EXTRA -> extraLogs.add(log);
            }
        }
        if (!output.isEmpty()) {
            direct = new LogFile(OUTPUT_NAME, String.join("\n", output), now);
            gameLogs.put("rawoutput.log", direct);
        }
        if (gameLogs.isEmpty() && jvm == null && crash == null && !extraLogs.isEmpty()
                && extraLogs.stream().allMatch(log -> log.name().toLowerCase(Locale.ROOT).endsWith(".log"))) {
            var fallback = extraLogs.getFirst();
            gameLogs.put(fallback.name().toLowerCase(Locale.ROOT), fallback);
        }

        String raw = excerpt(firstLog(gameLogs, "rawoutput.log", "启动器日志.txt", "log1.txt",
                "游戏崩溃前的输出.txt", "pcl2 启动器日志.txt", "pcl 启动器日志.txt"), 0, 500);
        String minecraft = excerpt(firstLog(gameLogs, "latest.log", "latest log.txt", "debug.log", "debug log.txt"), 1500, 500);
        String debug = excerpt(firstLog(gameLogs, "debug.log", "debug log.txt"), 1000, 0);
        String game = String.join("\n", List.of(raw, minecraft)).strip();
        if (game.isEmpty() && !gameLogs.isEmpty()) {
            game = !debug.isEmpty() ? debug : excerpt(gameLogs.values().iterator().next(), 1500, 500);
        }
        String message = GameCrashAnalysis.analyze(game, debug, excerpt(jvm, 200, 100), excerpt(crash, 300, 700));

        for (var log : gameLogs.values()) files.put(log.name(), log.text());
        if (jvm != null) files.put(jvm.name(), jvm.text());
        if (crash != null) files.put(crash.name(), crash.text());
        for (var log : extraLogs) files.putIfAbsent(log.name(), log.text());
        addReportFile(files, instance.directory().resolve(instance.id() + ".json"), instance.id() + ".json", null);
        addReportFile(files, launcherData.resolve("launcher.log"), "PCL-NT 启动器日志.txt", null);
        for (String extension : List.of("bat", "sh")) {
            addReportFile(files, logs.resolve("pcl-nt-launch." + extension), "启动脚本." + extension, now);
        }
        files.replaceAll((name, value) -> redact(value, credentials));
        return new GameCrashReport(redact(message, credentials), direct == null ? null : redact(direct.text(), credentials), files);
    }

    public String message() { return message; }
    public Optional<String> output() { return Optional.ofNullable(output); }

    public void export(Path target) throws IOException {
        Path absolute = target.toAbsolutePath();
        Path staged = Files.createTempFile(absolute.getParent(), ".pcl-crash-", ".zip");
        try {
            try (var archive = new ZipOutputStream(Files.newOutputStream(staged), StandardCharsets.UTF_8)) {
                for (var file : files.entrySet()) {
                    archive.putNextEntry(new ZipEntry(file.getKey()));
                    archive.write(file.getValue().getBytes(StandardCharsets.UTF_8));
                    archive.closeEntry();
                }
            }
            try {
                Files.move(staged, absolute, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (java.nio.file.AtomicMoveNotSupportedException unsupported) {
                Files.move(staged, absolute, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(staged);
        }
    }

    private static String redact(String value, List<String> credentials) {
        for (String credential : credentials) {
            if (credential != null && !credential.isBlank()) value = value.replace(credential, "*");
        }
        value = CREDENTIAL.matcher(value).replaceAll("$1*");
        return HOME_NAME.matcher(value).replaceAll("$1*");
    }

    private static void collectPaths(Path directory, boolean recursive, LinkedHashSet<Path> candidates) {
        if (!Files.isDirectory(directory)) return;
        try (var paths = recursive ? Files.walk(directory) : Files.list(directory)) {
            paths.filter(path -> Files.isRegularFile(path, java.nio.file.LinkOption.NOFOLLOW_LINKS))
                    .filter(path -> recursive || path.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".log"))
                    .sorted(Comparator.comparing(Path::toString)).forEach(candidates::add);
        } catch (IOException | java.io.UncheckedIOException error) {
            LOG.log(System.Logger.Level.WARNING, "无法搜集 Minecraft 错误日志", error);
        }
    }

    private static Kind kind(String name) {
        if (name.startsWith("hs_err")) return Kind.JVM;
        if (name.startsWith("crash-")) return Kind.CRASH;
        return switch (name) {
            case "latest.log", "latest log.txt", "debug.log", "debug log.txt", "rawoutput.log", "游戏崩溃前的输出.txt" -> Kind.GAME;
            default -> name.endsWith(".log") || name.endsWith(".txt") ? Kind.EXTRA : null;
        };
    }

    private static LogFile read(Path path, String name, Instant now) {
        try {
            if (!Files.isRegularFile(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return null;
            Instant modified = Files.getLastModifiedTime(path).toInstant();
            if (now != null && Duration.between(modified, now).abs().compareTo(Duration.ofMinutes(3)) >= 0) return null;
            try (var input = Files.newInputStream(path)) {
                byte[] bytes = input.readNBytes(MAX_FILE_BYTES + 1);
                if (bytes.length == 0) return null;
                if (bytes.length > MAX_FILE_BYTES) {
                    // Preserve both ends when a log exceeds the in-memory report limit.
                    try (var channel = Files.newByteChannel(path)) {
                        channel.position(Math.max(0, channel.size() - MAX_FILE_BYTES / 2L));
                        byte[] tail = java.nio.channels.Channels.newInputStream(channel).readNBytes(MAX_FILE_BYTES / 2);
                        return new LogFile(name, GameCrashWatch.decode(java.util.Arrays.copyOf(bytes, MAX_FILE_BYTES / 2))
                                + "\n" + GameCrashWatch.decode(tail), modified);
                    }
                }
                return new LogFile(name, GameCrashWatch.decode(bytes), modified);
            }
        } catch (IOException error) {
            LOG.log(System.Logger.Level.WARNING, "无法读取 Minecraft 错误日志 " + name, error);
            return null;
        }
    }

    private static void addReportFile(Map<String, String> files, Path path, String name, Instant now) {
        var log = read(path, name, now);
        if (log != null) files.put(name, log.text());
    }

    private static LogFile firstLog(Map<String, LogFile> files, String... names) {
        for (String name : names) if (files.containsKey(name)) return files.get(name);
        return null;
    }

    private static String excerpt(LogFile log, int head, int tail) {
        if (log == null) return "";
        var lines = log.text().lines().toList();
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).contains(LAUNCHER_MARKER)) return String.join("\n", lines.subList(i + 1, lines.size()));
        }
        var first = new LinkedHashSet<String>();
        if (lines.size() <= head + tail) return String.join("\n", new LinkedHashSet<>(lines));
        int index = 0;
        while (index < lines.size() && first.size() < head) first.add(lines.get(index++));
        var last = new LinkedHashSet<String>();
        for (int i = lines.size() - 1; i >= index && last.size() < tail; i--) {
            if (!first.contains(lines.get(i))) last.add(lines.get(i));
        }
        first.addAll(new ArrayList<>(last).reversed());
        first.remove("");
        return String.join("\n", first);
    }
}
