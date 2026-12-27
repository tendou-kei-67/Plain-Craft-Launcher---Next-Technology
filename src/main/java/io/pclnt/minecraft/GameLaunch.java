package io.pclnt.minecraft;

import com.google.gson.JsonObject;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipFile;

import static io.pclnt.minecraft.VanillaInstaller.*;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

public final class GameLaunch {
    private static final String LAUNCH_WRAPPER_MAIN = "net.minecraft.launchwrapper.Launch";
    private static final Pattern FULLSCREEN_OPTION = Pattern.compile("(?m)^(\\xEF\\xBB\\xBF)?fullscreen:[^\\r\\n]*");
    private static final Pattern LANGUAGE_OPTION = Pattern.compile("(?m)^(\\xEF\\xBB\\xBF)?lang:([^\\r\\n]*)");
    private static final Pattern UNICODE_FONT_OPTION = Pattern.compile("(?m)^(\\xEF\\xBB\\xBF)?forceUnicodeFont:[^\\r\\n]*");
    private static final Pattern VARIABLE = Pattern.compile("\\$\\{([^}]+)}");
    private static final Pattern COMMAND_VARIABLE = Pattern.compile("(?<!\\$)\\{([a-z_]+)}");
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyy/M/d");
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss");
    private final VanillaInstaller installer;
    private final int slot;

    public GameLaunch(VanillaInstaller installer) {
        this(installer, 1);
    }

    private GameLaunch(VanillaInstaller installer, int slot) {
        this.installer = installer;
        this.slot = slot;
    }

    // Reuse the first free slot, even when copies of the same instance exit out of order.
    public GameLaunch forLaunch(Instance instance, List<Path> activeOutputs) {
        var candidate = this;
        while (activeOutputs.contains(candidate.outputLog(instance))) {
            candidate = new GameLaunch(installer, candidate.slot + 1);
        }
        return candidate;
    }

    private Path slotDirectory(Path directory) {
        return slot == 1 ? directory : directory.resolve("pcl-nt-" + slot);
    }

    public Path outputLog(Instance instance) {
        var original = instance.directory().resolve(GameCrashWatch.OUTPUT);
        return slotDirectory(original.getParent()).resolve(original.getFileName());
    }

    public static boolean validName(String name) {
        return !name.isBlank() && name.length() <= 16 && name.codePoints().noneMatch(
                character -> Character.isISOControl(character) || character == '"' || character == '¨');
    }

    public Process offline(Instance instance, String name) throws IOException {
        return offline(instance, name, LaunchOptions.DEFAULT);
    }

    public Process offline(Instance instance, String name, LaunchOptions options) throws IOException {
        return offline(instance, name, offlineUuid(name), options);
    }

    public Process offline(Instance instance, String name, String uuid, LaunchOptions options) throws IOException {
        return offline(instance, name, uuid, options, null);
    }

    public Process offline(Instance instance, String name, String uuid, LaunchOptions options, String world) throws IOException {
        return offline(instance, name, uuid, options, world, null);
    }

    public Process offline(Instance instance, String name, String uuid, LaunchOptions options, String world, String server)
            throws IOException {
        if (!validName(name)) {
            throw new IOException("请填写 1–16 个字符的玩家名，玩家名不能包含英文引号");
        }
        if (!uuid.matches("[a-fA-F0-9]{32}")) {
            throw new IOException("无效的离线档案 UUID");
        }
        return launch(instance, name, uuid, uuid, uuid, "legacy", "", List.of(), options, world, server, null);
    }

    public Process thirdParty(Instance instance, Yggdrasil service, Yggdrasil.Session session, LaunchOptions options)
            throws IOException, InterruptedException {
        return thirdParty(instance, service, session, options, null);
    }

    public Process thirdParty(Instance instance, Yggdrasil service, Yggdrasil.Session session, LaunchOptions options,
                              String world) throws IOException, InterruptedException {
        return thirdParty(instance, service, session, options, world, null);
    }

    public Process thirdParty(Instance instance, Yggdrasil service, Yggdrasil.Session session, LaunchOptions options,
                              String world, String server) throws IOException, InterruptedException {
        var character = session.selected();
        String token = session.accessToken();
        var agent = service.agent(installer.root().resolve(".pcl-nt-cache"));
        var jvm = List.of("-javaagent:" + agent + "=" + session.server(), "-Dauthlibinjector.side=client");
        return launch(instance, character.name(), character.id(), token, "token:" + token + ":" + character.id(),
                "legacy", "", jvm, options, world, server, null);
    }

    public Process microsoft(Instance instance, MicrosoftLogin.Session session, LaunchOptions options) throws IOException {
        return microsoft(instance, session, options, null);
    }

    public Process microsoft(Instance instance, MicrosoftLogin.Session session, LaunchOptions options, String world) throws IOException {
        return microsoft(instance, session, options, world, null);
    }

    public Process microsoft(Instance instance, MicrosoftLogin.Session session, LaunchOptions options, String world, String server)
            throws IOException {
        return launch(instance, session.name(), session.uuid(), session.accessToken(),
                "token:" + session.accessToken() + ":" + session.uuid(), "msa", session.xuid(), List.of(), options, world, server, null);
    }

    public void exportScript(Instance instance, PlayerProfile profile, MicrosoftLogin.Session microsoft,
                             Yggdrasil service, Yggdrasil.Session thirdParty, LaunchOptions options, Path file)
            throws IOException, InterruptedException {
        if (profile.microsoft()) {
            if (microsoft == null || !microsoft.hasAccessToken() || !profile.uuid().equalsIgnoreCase(microsoft.uuid())) {
                throw new IOException("请先登录微软档案");
            }
            launch(instance, microsoft.name(), microsoft.uuid(), microsoft.accessToken(),
                    "token:" + microsoft.accessToken() + ":" + microsoft.uuid(), "msa", microsoft.xuid(), List.of(), options, null, null, file);
        } else if (profile.thirdParty()) {
            if (thirdParty == null || thirdParty.selected() == null || !profile.uuid().equalsIgnoreCase(thirdParty.selected().id())
                    || !profile.server().equals(thirdParty.server().toString())) throw new IOException("请先登录第三方档案");
            var role = thirdParty.selected();
            var agent = service.agent(installer.root().resolve(".pcl-nt-cache"));
            launch(instance, role.name(), role.id(), thirdParty.accessToken(), "token:" + thirdParty.accessToken() + ":" + role.id(),
                    "legacy", "", List.of("-javaagent:" + agent + "=" + thirdParty.server(), "-Dauthlibinjector.side=client"), options, null, null, file);
        } else {
            launch(instance, profile.name(), profile.uuid(), profile.uuid(), profile.uuid(), "legacy", "", List.of(), options, null, null, file);
        }
    }

    public boolean supportsQuickPlay(Instance instance) throws IOException {
        return supportsQuickPlay(installer.launchVersion(instance).metadata());
    }

    public boolean checksCrashExitCode(Instance instance) throws IOException {
        var version = installer.launchVersion(instance);
        String releaseTime = string(version.clientMetadata(), "releaseTime");
        if (releaseTime.isEmpty()) releaseTime = string(version.metadata(), "releaseTime");
        return GameCrashWatch.checksExitCode(releaseTime);
    }

    private static boolean supportsQuickPlay(JsonObject metadata) {
        return hasGameArgument(metadata, "--quickPlaySingleplayer");
    }

    private static boolean hasGameArgument(JsonObject metadata, String flag) {
        var arguments = metadata.getAsJsonObject("arguments");
        if (arguments == null) return false;
        for (var entry : array(arguments, "game")) {
            var value = entry.isJsonObject() ? entry.getAsJsonObject().get("value") : entry;
            if (value == null) continue;
            var values = value.isJsonArray() ? value.getAsJsonArray().asList() : List.of(value);
            if (values.stream().anyMatch(item -> item.isJsonPrimitive()
                    && flag.equals(item.getAsString()))) return true;
        }
        return false;
    }

    private Process launch(Instance instance, String name, String uuid, String token, String session,
                           String userType, String xuid, List<String> extraJvm, LaunchOptions options, String world,
                           String server, Path script)
            throws IOException {
        var version = installer.launchVersion(instance);
        var metadata = version.metadata();
        String main = string(metadata, "mainClass");
        if (!main.matches("[\\w.$]+")) {
            throw new IOException("版本缺少有效的游戏主类");
        }
        int required = metadata.has("javaVersion")
                ? metadata.getAsJsonObject("javaVersion").get("majorVersion").getAsInt() : 8;
        boolean stockLaunchWrapper = usesStockLaunchWrapper(metadata, main);
        if (stockLaunchWrapper && required > 8) {
            throw new IOException("版本配置要求 Java " + required + "，但旧版 LaunchWrapper 需要 Java 8。请检查或修复版本配置。");
        }
        if (stockLaunchWrapper) required = 8;
        var root = installer.root();
        var java = gameExecutable(javaExecutable(required, options.javaPath(), installer, stockLaunchWrapper,
                options.ignoreJavaCompatibility()), options.useJavaExe());
        var gameDirectory = installer.gameDirectory(instance, options.isolated());
        if (world != null) {
            if (!supportsQuickPlay(metadata)) throw new IOException("此版本不支持存档快捷启动");
            var saves = gameDirectory.resolve("saves");
            var save = saves.resolve(world);
            if (!saves.equals(save.getParent()) || !save.getFileName().toString().equals(world)
                    || !Files.isDirectory(save, NOFOLLOW_LINKS)
                    || !Files.isRegularFile(save.resolve("level.dat"), NOFOLLOW_LINKS)) {
                throw new IOException("存档已移动或缺少 level.dat");
            }
        }
        var natives = slotDirectory(instance.directory().resolve("natives"));
        var classpath = new LinkedHashSet<Path>();
        for (String entry : options.classpathHead().split(";")) {
            if (entry.isBlank()) continue;
            Path path;
            try {
                path = Path.of(entry.strip());
            } catch (java.nio.file.InvalidPathException invalid) {
                throw new IOException("Classpath 附加路径无效：" + entry, invalid);
            }
            if (!path.isAbsolute()) throw new IOException("Classpath 附加项需要绝对路径：" + entry);
            classpath.add(path.normalize());
        }
        boolean cleanroom = !CleanroomCatalog.version(metadata).isBlank();
        Files.createDirectories(natives);
        for (var element : array(metadata, "libraries")) {
            var library = element.getAsJsonObject();
            if (!libraryApplies(library)) {
                continue;
            }
            var downloads = library.getAsJsonObject("downloads");
            if (downloads != null && downloads.has("artifact")) {
                classpath.add(require(installer.libraryPath(downloads.getAsJsonObject("artifact"))));
            } else if (downloads == null && !library.has("natives")) {
                classpath.add(require(resolve(root.resolve("libraries"), mavenPath(string(library, "name")))));
            }
            var nativeFile = nativeDownload(library);
            if (nativeFile != null) {
                Path archive = require(installer.libraryPath(nativeFile));
                if (cleanroom && string(library, "name").startsWith("org.lwjgl:")) {
                    // LWJGL 3 discovers its platform/architecture resource paths on the classpath.
                    classpath.add(archive);
                }
                extractNatives(archive, natives, library.getAsJsonObject("extract"));
            }
        }
        classpath.add(require(clientJar(version.client())));
        String cp = String.join(File.pathSeparator, classpath.stream().map(Path::toString).toList());
        String assetsId = string(metadata, "assets");
        var assetsIndex = VanillaInstaller.assetIndex(metadata);
        if (assetsIndex != null) assetsId = string(assetsIndex, "id");
        else if (assetsId.isBlank() && metadata.get("assetIndex") instanceof JsonObject index) assetsId = string(index, "id");
        Path gameAssets = materializeLegacyAssets(root, gameDirectory, assetsId);
        var context = Map.ofEntries(
                Map.entry("path", folder(Path.of("").toAbsolutePath())),
                Map.entry("minecraft", folder(root)), Map.entry("verpath", folder(instance.directory())),
                Map.entry("version_path", folder(instance.directory())), Map.entry("verindie", folder(gameDirectory)),
                Map.entry("version_indie", folder(gameDirectory)), Map.entry("java", folder(java.getParent())),
                Map.entry("user", name), Map.entry("uuid", uuid), Map.entry("name", instance.id()),
                Map.entry("login", userType.equals("msa") ? "微软登录" : extraJvm.isEmpty() ? "离线登录" : "第三方登录"),
                Map.entry("version", version.gameVersion()));
        String info = renderLaunchText(options.versionInfo(), context);
        int windowMode = options.windowMode();
        boolean nativeMaximize = windowMode == 4 && "windows".equals(platform());
        boolean resolution = windowMode >= 2;
        int width = nativeMaximize ? 854 : windowMode == 3 ? Math.max(100, options.width()) : options.width();
        int height = nativeMaximize ? 480 : windowMode == 3 ? Math.max(100, options.height()) : options.height();
        Map<String, String> values = Map.ofEntries(
                Map.entry("auth_player_name", name), Map.entry("auth_uuid", uuid), Map.entry("auth_access_token", token),
                Map.entry("auth_session", session), Map.entry("clientid", ""), Map.entry("auth_xuid", xuid),
                Map.entry("user_type", userType), Map.entry("user_properties", "{}"), Map.entry("profile_properties", "{}"),
                Map.entry("version_name", instance.id()), Map.entry("version_type", info),
                Map.entry("game_directory", gameDirectory.toString()), Map.entry("game_assets", gameAssets.toString()),
                Map.entry("assets_root", root.resolve("assets").toString()), Map.entry("assets_index_name", assetsId),
                Map.entry("natives_directory", natives.toString()), Map.entry("library_directory", root.resolve("libraries").toString()),
                Map.entry("classpath", cp), Map.entry("classpath_separator", File.pathSeparator),
                Map.entry("launcher_name", "PCL-NT"), Map.entry("launcher_version", "0.1.0"),
                Map.entry("resolution_width", Integer.toString(width)),
                Map.entry("resolution_height", Integer.toString(height)));
        var command = new ArrayList<String>();
        command.add(java.toString());
        int maximumHeap = options.heapMegabytes(instance, gameDirectory);
        command.add("-Xmx" + maximumHeap + "M");
        options.applyIpPreference(command);
        command.addAll(extraJvm);
        for (String argument : LaunchOptions.splitArguments(options.jvmArguments())) {
            command.add(substitute(argument, values));
        }
        var arguments = metadata.getAsJsonObject("arguments");
        if (arguments == null || !arguments.has("jvm")) {
            if ("osx".equals(platform())) {
                command.add("-XstartOnFirstThread");
            }
            command.add("-Djava.library.path=" + natives);
            command.add("-cp");
            command.add(cp);
        } else {
            addArguments(command, arguments, "jvm", values, Map.of());
        }
        if (!instance.equals(version.client())) {
            // Forge's module bootstrap must ignore the unpatched parent client on the classpath.
            String parentJar = clientJar(version.client()).getFileName().toString();
            for (int index = 0; index < command.size(); index++) {
                String argument = command.get(index);
                if (argument.startsWith("-DignoreList=")) {
                    command.set(index, argument + "," + parentJar);
                }
            }
        }
        var logging = metadata.getAsJsonObject("logging");
        if (options.debugLogging() && supportsDebugLogging(metadata)) {
            var config = root.resolve(".pcl-nt-cache").resolve("log4j2-debug.xml");
            Files.createDirectories(config.getParent());
            var pending = Files.createTempFile(config.getParent(), ".pcl-log4j-", ".xml");
            try {
                try (var contents = GameLaunch.class.getResourceAsStream("log4j2-debug.xml")) {
                    if (contents == null) throw new IOException("缺少调试日志配置");
                    Files.copy(contents, pending, StandardCopyOption.REPLACE_EXISTING);
                }
                replace(pending, config);
            } finally {
                Files.deleteIfExists(pending);
            }
            command.add("-Dlog4j2.formatMsgNoLookups=true");
            command.add("-Dlog4j.configurationFile=" + config);
        } else if (logging != null && logging.has("client")) {
            var log = logging.getAsJsonObject("client");
            var file = require(root.resolve("assets/log_configs").resolve(fileName(string(log.getAsJsonObject("file"), "id"))));
            command.add(substitute(string(log, "argument"), Map.of("path", file.toString())));
        }
        options.configureHeap(command, maximumHeap);
        options.configureCollector(command, required);
        command.add(main);
        int gameStart = command.size();
        for (String argument : LaunchOptions.splitArguments(string(metadata, "minecraftArguments"))) {
            command.add(substitute(argument, values));
        }
        if (arguments != null) {
            addArguments(command, arguments, "game", values, Map.of("has_custom_resolution", resolution));
        }
        if (info.isBlank()) {
            var gameArguments = command.subList(gameStart, command.size());
            for (int index = gameArguments.size() - 2; index >= 0; index--) {
                if ("--versionType".equals(gameArguments.get(index)) && gameArguments.get(index + 1).isEmpty()) {
                    gameArguments.subList(index, index + 2).clear();
                }
            }
        }
        if (windowMode == 0) {
            command.add("--fullscreen");
        }
        if (resolution && !command.subList(gameStart, command.size()).contains("--width")) {
            command.addAll(List.of("--width", Integer.toString(width), "--height", Integer.toString(height)));
        }
        for (String argument : LaunchOptions.splitArguments(options.gameArguments())) {
            command.add(substitute(argument, values));
        }
        if (world != null) {
            command.addAll(List.of("--quickPlaySingleplayer", world));
        } else if (server != null) {
            var endpoint = MinecraftServerStatus.address(server);
            if (hasGameArgument(metadata, "--quickPlayMultiplayer")) {
                command.addAll(List.of("--quickPlayMultiplayer", endpoint.display()));
            } else {
                command.addAll(List.of("--server", endpoint.host(), "--port", Integer.toString(endpoint.port())));
            }
        }
        fixOptiFineTweaker(command.subList(gameStart, command.size()),metadata);
        if (script != null) {
            // PCL-CE masks online credentials in the exported command line.
            writeScript(script, maskSession(command, token, uuid), gameDirectory);
            return null;
        }
        Path logs = outputLog(instance).getParent();
        Files.createDirectories(logs);
        if (options.preLaunchCommands().stream().anyMatch(hook -> !hook.command().isBlank())) {
            var now = LocalDateTime.now();
            var commandContext = new java.util.HashMap<>(context);
            commandContext.put("date", now.format(DATE));
            commandContext.put("time", now.format(TIME));
            for (int index = 0; index < options.preLaunchCommands().size(); index++) {
                var hook = options.preLaunchCommands().get(index);
                if (!hook.command().isBlank()) {
                    runPreLaunch(hook, root, logs.resolve("pcl-nt-pre-launch-" + (index + 1) + ".log"), commandContext);
                }
            }
        }
        if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已取消启动");
        try {
            applyGameSettings(gameDirectory, windowMode, options.autoGameLanguage(), version.gameVersion(), version.clientMetadata());
        } catch (IOException settingsError) {
            if (windowMode != 1) throw settingsError;
            System.getLogger(GameLaunch.class.getName()).log(System.Logger.Level.WARNING, "无法更新游戏语言", settingsError);
        }
        Path reportScript = logs.resolve("pcl-nt-launch." + ("windows".equals(platform()) ? "bat" : "sh"));
        try {
            Files.deleteIfExists(reportScript);
            writeScript(reportScript, maskSession(command, token, uuid), gameDirectory);
        } catch (IOException error) {
            System.getLogger(GameLaunch.class.getName()).log(System.Logger.Level.DEBUG, "无法保存错误报告用的启动脚本", error);
        }
        var process = new ProcessBuilder(command).directory(gameDirectory.toFile()).redirectErrorStream(true)
                .redirectOutput(outputLog(instance).toFile()).start();
        GameProcessPriority.apply(process, options.processPriority());
        if ("windows".equals(platform()) && (nativeMaximize || !options.windowTitle().isBlank())) {
            GameWindowTitle.watch(process, options.windowTitle().isBlank() ? null
                    : () -> renderLaunchText(options.windowTitle(), context), nativeMaximize);
        }
        return process;
    }

    private static List<String> maskSession(List<String> command, String token, String uuid) {
        if (token.isBlank() || token.equals(uuid)) return command;
        String masked = "F".repeat(token.length());
        return command.stream().map(argument -> argument.replace(token, masked)).toList();
    }

    private static boolean supportsDebugLogging(JsonObject metadata) {
        var version = Pattern.compile("^org\\.apache\\.logging\\.log4j:log4j-core:(\\d+)\\.(\\d+)\\.(\\d+)(?::[^:]+)?$");
        boolean found = false;
        for (var library : array(metadata, "libraries")) {
            String coordinate = string(library.getAsJsonObject(), "name");
            if (!coordinate.startsWith("org.apache.logging.log4j:log4j-core:")) continue;
            var matcher = version.matcher(coordinate);
            if (!matcher.matches()) return false;
            try {
                int major = Integer.parseInt(matcher.group(1));
                int minor = Integer.parseInt(matcher.group(2));
                int patch = Integer.parseInt(matcher.group(3));
                if (major < 2 || major == 2 && (minor < 17 || minor == 17 && patch < 1)) return false;
            } catch (NumberFormatException invalid) {
                return false;
            }
            found = true;
        }
        return found;
    }

    private static void applyGameSettings(Path gameDirectory, int windowMode, boolean changeLanguage, String version,
                                          JsonObject clientMetadata) throws IOException {
        if (windowMode == 1 && !changeLanguage) return;
        Path file = gameDirectory.resolve("options.txt");
        Path template = gameDirectory.resolve("config/yosbr/options.txt");
        if (Files.notExists(file) && Files.isRegularFile(template)) file = template;
        if (Files.exists(file)) file = file.toRealPath();
        // Match ASCII keys byte-for-byte so legacy locales, UTF-8 text and line endings are preserved.
        var encoding = StandardCharsets.ISO_8859_1;
        String old = Files.exists(file) ? Files.readString(file, encoding) : "";
        String newline = old.contains("\r\n") ? "\r\n" : "\n";
        String updated = old;
        if (changeLanguage) {
            var language = LANGUAGE_OPTION.matcher(old);
            String current = language.find() ? language.group(2).strip() : "";
            boolean useDefault = current.isEmpty() || current.equalsIgnoreCase("none")
                    || !Files.isDirectory(gameDirectory.resolve("saves"));
            String date = string(clientMetadata, "releaseTime");
            if (date.matches("\\d{4}-\\d{2}-\\d{2}.*") && date.compareTo("2000") > 0) {
                date = date.substring(0, 10);
                String next = current.replace('-', '_').toLowerCase(Locale.ROOT);
                boolean supportsLanguage = date.compareTo("2011-11-18") > 0;
                if (!supportsLanguage) {
                    if (!current.isEmpty()) updated = setGameOption(updated, LANGUAGE_OPTION, "lang:none", newline);
                } else {
                    boolean englishOnly = version.matches("13w(?:1[6-9]|2[0-2])[a-z]|13w23[ab]");
                    boolean upperCase = date.compareTo("2012-01-12") >= 0 && date.compareTo("2016-06-08") <= 0;
                    if (englishOnly) next = "en_US";
                    else if (useDefault) next = upperCase ? "zh_CN" : "zh_cn";
                    else if (upperCase && next.contains("_")) {
                        int split = next.indexOf('_') + 1;
                        next = next.substring(0, split) + next.substring(split).toUpperCase(Locale.ROOT);
                    }
                    updated = setGameOption(updated, LANGUAGE_OPTION, "lang:" + next, newline);
                    if (useDefault && !englishOnly) {
                        updated = setGameOption(updated, UNICODE_FONT_OPTION, "forceUnicodeFont:true", newline);
                    }
                }
            }
        }
        if (windowMode != 1) {
            updated = setGameOption(updated, FULLSCREEN_OPTION, "fullscreen:" + (windowMode == 0), newline);
        }
        if (updated.equals(old)) return;
        var staged = Files.createTempFile(file.getParent(), ".pcl-options-", ".tmp");
        try {
            Files.writeString(staged, updated, encoding);
            replace(staged, file);
        } finally {
            Files.deleteIfExists(staged);
        }
    }

    private static String setGameOption(String text, Pattern pattern, String option, String newline) {
        var existing = pattern.matcher(text);
        return existing.find() ? existing.replaceAll("$1" + Matcher.quoteReplacement(option))
                : text + (text.isEmpty() || text.endsWith("\n") || text.endsWith("\r") ? "" : newline) + option + newline;
    }

    static void writeScript(Path file, List<String> command, Path directory) throws IOException {
        boolean windows = "windows".equals(platform());
        var arguments = new ArrayList<String>();
        for (var argument : command) arguments.add(scriptArgument(argument, windows));
        String content = windows ? "@echo off\r\nsetlocal DisableDelayedExpansion\r\nchcp 65001 >nul\r\npushd "
                + scriptArgument(directory.toString(), true) + " || exit /b 1\r\n" + String.join(" ", arguments) + "\r\n"
                : "#!/bin/sh\ncd " + scriptArgument(directory.toString(), false) + " || exit 1\nexec " + String.join(" ", arguments) + "\n";
        var parent = file.toAbsolutePath().getParent();
        var staged = windows ? Files.createTempFile(parent, ".pcl-launch-", ".tmp") : Files.createTempFile(parent,
                ".pcl-launch-", ".tmp", java.nio.file.attribute.PosixFilePermissions.asFileAttribute(
                        java.nio.file.attribute.PosixFilePermissions.fromString("rwx------")));
        try {
            Files.writeString(staged, content, StandardCharsets.UTF_8);
            replace(staged, file.toAbsolutePath());
        } finally { Files.deleteIfExists(staged); }
    }

    private static String scriptArgument(String argument, boolean windows) throws IOException {
        if (!windows) return "'" + argument.replace("'", "'\\''") + "'";
        // Batch expansion is active even inside quotes. Reject malformed arguments before writing the script.
        if (argument.indexOf('"') >= 0 || argument.indexOf('\r') >= 0 || argument.indexOf('\n') >= 0) {
            throw new IOException("批处理脚本无法表示带引号或换行的启动参数");
        }
        int trailing = argument.length();
        while (trailing > 0 && argument.charAt(trailing - 1) == '\\') trailing--;
        return "\"" + argument.replace("%", "%%") + "\\".repeat(argument.length() - trailing) + "\"";
    }

    private static void fixOptiFineTweaker(List<String> arguments, JsonObject metadata) {
        boolean optiFine = false, combined = false;
        for (var entry : array(metadata,"libraries")) {
            String name = string(entry.getAsJsonObject(),"name").toLowerCase(Locale.ROOT);
            optiFine |= name.startsWith("optifine:optifine:");
            combined |= name.startsWith("net.minecraftforge:") || name.startsWith("com.mumfrey:liteloader:");
        }
        if (!optiFine || !combined) return;
        boolean found = false;
        for (int i = 0; i + 1 < arguments.size();) {
            String value = arguments.get(i + 1);
            if ("--tweakClass".equals(arguments.get(i)) && (value.equals("optifine.OptiFineTweaker")
                    || value.equals("optifine.OptiFineForgeTweaker"))) {
                arguments.subList(i,i+2).clear(); found = true;
            } else i++;
        }
        // The original launchers use the Forge tweaker last with either Forge or LiteLoader.
        if (found) arguments.addAll(List.of("--tweakClass","optifine.OptiFineForgeTweaker"));
    }

    private static String renderLaunchText(String template, Map<String, String> context) {
        var now = LocalDateTime.now();
        return COMMAND_VARIABLE.matcher(template).replaceAll(match -> Matcher.quoteReplacement(switch (match.group(1)) {
            case "date" -> now.format(DATE);
            case "time" -> now.format(TIME);
            default -> context.getOrDefault(match.group(1), match.group());
        }));
    }

    private static String folder(Path path) {
        String text = path.toString();
        return text.endsWith(File.separator) ? text : text + File.separator;
    }

    private static void runPreLaunch(LaunchOptions.PreLaunchCommand hook, Path root, Path log,
                                     Map<String, String> context) throws IOException {
        boolean windows = "windows".equals(platform());
        var variables = new java.util.HashMap<String, String>();
        String command = COMMAND_VARIABLE.matcher(hook.command()).replaceAll(match -> {
            String value = context.get(match.group(1));
            if (value == null) return Matcher.quoteReplacement(match.group());
            String variable = "PCLNT_LAUNCH_" + match.group(1).toUpperCase(Locale.ROOT);
            variables.put(variable, value);
            // Expand environment variables inside the shell so placeholder contents are treated as data.
            return Matcher.quoteReplacement(windows ? "!" + variable + "!" : "${" + variable + "}");
        });
        List<String> shell;
        if (windows) {
            Path cmd = Path.of(System.getenv().getOrDefault("SystemRoot", "C:\\Windows"), "System32", "cmd.exe");
            shell = List.of(cmd.toString(), "/d", variables.isEmpty() ? "/v:off" : "/v:on", "/s", "/c", "\"" + command + "\"");
        } else {
            shell = List.of("/bin/sh", "-c", command);
        }
        var builder = new ProcessBuilder(shell).directory(root.toFile()).redirectErrorStream(true)
                .redirectOutput(log.toFile());
        builder.environment().putAll(variables);
        Process process;
        try {
            process = builder.start();
        } catch (IOException error) {
            System.getLogger(GameLaunch.class.getName()).log(System.Logger.Level.WARNING, "无法启动自定义命令，继续启动游戏", error);
            return;
        }
        try {
            process.getOutputStream().close();
        } catch (IOException ignored) {
            // The command may already have exited.
        }
        if (!hook.waitForExit()) return;
        try {
            int exit = process.waitFor();
            if (exit != 0) System.getLogger(GameLaunch.class.getName()).log(System.Logger.Level.WARNING,
                    "启动前命令退出码为 " + exit + "，日志位于 " + log);
        } catch (InterruptedException interrupted) {
            process.descendants().forEach(ProcessHandle::destroy);
            process.destroy();
            Thread.currentThread().interrupt();
            throw new java.io.InterruptedIOException("启动已取消");
        }
    }

    public static String offlineUuid(String name) {
        long hash = 5381;
        for (int index = 0; index < name.length(); index++) {
            hash = (hash << 5) ^ hash ^ name.charAt(index);
        }
        String hex = String.format(Locale.ROOT, "%016X%016X", name.length(), hash ^ 0xA98F501BC684032FL);
        return hex.substring(0, 12) + "3" + hex.substring(13, 16) + "9" + hex.substring(17);
    }

    private static Path require(Path file) throws IOException {
        if (!Files.isRegularFile(file)) {
            throw new IOException("缺少游戏文件 " + file.getFileName() + "，请重新安装该版本");
        }
        return file;
    }

    private static void addArguments(List<String> command, JsonObject arguments, String kind, Map<String, String> values,
                                     Map<String, Boolean> features)
            throws IOException {
        for (var entry : array(arguments, kind)) {
            if (entry.isJsonPrimitive()) {
                command.add(substitute(entry.getAsString(), values));
            } else if (rulesAllow(entry.getAsJsonObject(), features)) {
                var value = entry.getAsJsonObject().get("value");
                if (value.isJsonArray()) {
                    for (var arg : value.getAsJsonArray()) {
                        command.add(substitute(arg.getAsString(), values));
                    }
                } else {
                    command.add(substitute(value.getAsString(), values));
                }
            }
        }
    }

    private static String substitute(String source, Map<String, String> values) throws IOException {
        var match = VARIABLE.matcher(source);
        var result = new StringBuilder();
        while (match.find()) {
            String value = values.get(match.group(1));
            if (value == null) {
                throw new IOException("未知启动参数：" + match.group());
            }
            match.appendReplacement(result, Matcher.quoteReplacement(value));
        }
        return match.appendTail(result).toString();
    }

    private static void extractNatives(Path jar, Path target, JsonObject extraction) throws IOException {
        var excludes = extraction == null ? List.of("META-INF/") : array(extraction, "exclude").asList().stream()
                .map(entry -> entry.getAsString()).toList();
        try (var archive = new ZipFile(jar.toFile())) {
            var entries = archive.entries();
            while (entries.hasMoreElements()) {
                var entry = entries.nextElement();
                if (entry.isDirectory() || excludes.stream().anyMatch(entry.getName()::startsWith)) {
                    continue;
                }
                Path file = resolve(target, entry.getName());
                Files.createDirectories(file.getParent());
                try (var data = archive.getInputStream(entry)) {
                    Files.copy(data, file, StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
    }

    private static Path materializeLegacyAssets(Path root, Path instance, String id) throws IOException {
        Path assets = root.resolve("assets");
        if (id.isEmpty()) {
            return assets;
        }
        var index = readJson(assets.resolve("indexes").resolve(fileName(id) + ".json"));
        boolean virtual = index.has("virtual") && index.get("virtual").getAsBoolean();
        boolean resources = index.has("map_to_resources") && index.get("map_to_resources").getAsBoolean();
        Path target = virtual ? assets.resolve("virtual").resolve(id) : instance.resolve("resources");
        if (virtual || resources) {
            for (var object : index.getAsJsonObject("objects").entrySet()) {
                String hash = string(object.getValue().getAsJsonObject(), "hash");
                if (!hash.matches("[0-9a-f]{40}")) {
                    throw new IOException("无效的资源哈希");
                }
                Path file = resolve(target, object.getKey());
                Path source = require(assets.resolve("objects").resolve(hash.substring(0, 2)).resolve(hash));
                Files.createDirectories(file.getParent());
                if (Files.notExists(file) || Files.mismatch(source, file) != -1) {
                    Files.copy(source, file, StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
        return virtual ? target : assets;
    }

    private static boolean usesStockLaunchWrapper(JsonObject metadata, String main) {
        if (!LAUNCH_WRAPPER_MAIN.equals(main)) return false;
        // Libraries are added in profile order. OptiFine's fork can replace the original entry point.
        for (var entry : array(metadata, "libraries")) {
            var library = entry.getAsJsonObject();
            if (!libraryApplies(library)) continue;
            String name = string(library, "name");
            if (name.startsWith("optifine:launchwrapper-of:")) return false;
            if (name.startsWith("net.minecraft:launchwrapper:")) return true;
        }
        return false;
    }

    static Path javaExecutable(int required) throws IOException {
        return javaExecutable(required, "", null, false, false);
    }

    static Path javaExecutable(int required, VanillaInstaller installer) throws IOException {
        return javaExecutable(required, "", installer, false, false);
    }

    static Path gameExecutable(Path java, boolean useJavaExe) {
        if (!"windows".equals(platform())) return java;
        var name = java.getFileName().toString();
        String counterpart = useJavaExe ? "javaw.exe" : "java.exe";
        if (!counterpart.equalsIgnoreCase(name)) return java;
        var selected = java.resolveSibling(useJavaExe ? "java.exe" : "javaw.exe");
        return Files.isRegularFile(selected) && Files.isExecutable(selected) ? selected : java;
    }

    private static Path javaExecutable(int required, String preferred, VanillaInstaller installer, boolean stockLaunchWrapper,
                                       boolean ignoreCompatibility)
            throws IOException {
        String binary = "windows".equals(platform()) ? "java.exe" : "java";
        // Explicit choices can exceed the metadata's minimum unless the bootstrap requires Java 8.
        Path selected = explicitJava(preferred, binary);
        if (selected != null) {
            int major = javaMajor(selected);
            if (major <= 0) {
                throw new IOException("无法读取所选 Java 的版本：" + selected);
            }
            if (major < required && !ignoreCompatibility) {
                throw new IOException("所选 Java " + major + " 低于该游戏需要的 Java " + required
                        + "，请在 设置 → 启动设置 或 版本设置 中重新选择。");
            }
            // The stock wrapper casts the application class loader to URLClassLoader.
            if (!stockLaunchWrapper || major == 8) return selected;
        }
        var candidates = new LinkedHashSet<Path>();
        String configured = System.getenv("PCLNT_JAVA_" + required + "_HOME");
        if (configured != null && !configured.isBlank()) {
            candidates.add(Path.of(configured, "bin", binary));
        }
        candidates.add(Path.of(System.getProperty("java.home"), "bin", binary));
        String javaHome = System.getenv("JAVA_HOME");
        if (javaHome != null && !javaHome.isBlank()) {
            candidates.add(Path.of(javaHome, "bin", binary));
        }
        String path = System.getenv("PATH");
        if (path != null) {
            Arrays.stream(path.split(Pattern.quote(File.pathSeparator))).filter(value -> !value.isBlank())
                    .map(value -> Path.of(value.replace("\"", ""), binary)).forEach(candidates::add);
        }
        switch (platform()) {
            case "windows" -> {
                for (String key : List.of("ProgramFiles", "ProgramFiles(x86)", "ProgramW6432")) {
                    String programFiles = System.getenv(key);
                    if (programFiles != null && !programFiles.isBlank()) {
                        for (String vendor : List.of("Java", "Eclipse Adoptium", "Microsoft", "Amazon Corretto", "BellSoft")) {
                            addJavaHomes(candidates, Path.of(programFiles, vendor), "bin/" + binary);
                        }
                    }
                }
            }
            case "osx" -> {
                addJavaHomes(candidates, Path.of("/Library/Java/JavaVirtualMachines"), "Contents/Home/bin/java");
                addJavaHomes(candidates, Path.of(System.getProperty("user.home"), "Library/Java/JavaVirtualMachines"),
                        "Contents/Home/bin/java");
            }
            case "linux" -> {
                addJavaHomes(candidates, Path.of("/usr/lib/jvm"), "bin/java");
                addJavaHomes(candidates, Path.of("/usr/lib64/jvm"), "bin/java");
            }
            default -> { }
        }
        for (Path candidate : candidates) {
            if (Files.isExecutable(candidate) && javaMajor(candidate) == required) {
                return candidate.toAbsolutePath();
            }
        }
        for (var installation : JavaInstallations.scan(installer == null ? null : installer.runtimes.gameRoot())) {
            if (installation.major() == required) return installation.executable();
        }
        if (installer != null) return installer.runtimes.obtain(required);
        String reason = stockLaunchWrapper ? "此版本的 LaunchWrapper 需要 Java 8。" : "";
        throw new IOException(reason + "未找到 Java " + required + "。请在 设置 → 启动设置 或 版本设置 中选择 Java，"
                + "或安装 Java " + required + " 后重试。");
    }

    /** Resolves the Java path explicitly chosen in the launcher, or null when it is left on automatic. */
    static Path explicitJava(String preferred, String binary) throws IOException {
        if (preferred == null || preferred.isBlank()) {
            return null;
        }
        String value = preferred.strip().replace("\"", "");
        Path candidate;
        try {
            candidate = Path.of(value);
        } catch (RuntimeException error) {
            throw new IOException("所选 Java 路径无效：" + preferred);
        }
        if (Files.isDirectory(candidate)) {
            Path direct = candidate.resolve(binary);
            candidate = Files.isExecutable(direct) ? direct : candidate.resolve("bin").resolve(binary);
        }
        if (!Files.isRegularFile(candidate) || !Files.isExecutable(candidate)) {
            throw new IOException("找不到所选的 Java：" + preferred + "，请在 设置 → 启动设置 或 版本设置 中重新选择。");
        }
        return candidate.toAbsolutePath().normalize();
    }

    private static void addJavaHomes(LinkedHashSet<Path> candidates, Path parent, String executable) {
        if (!Files.isDirectory(parent)) {
            return;
        }
        try (var directories = Files.list(parent)) {
            directories.filter(Files::isDirectory).sorted().map(path -> path.resolve(executable)).forEach(candidates::add);
        } catch (IOException ignored) {
            // Try the other standard locations when a directory is unreadable.
        }
    }

    static int javaMajor(Path executable) {
        int released = JavaInstallations.releaseVersion(executable);
        if (released > 0) return released;
        return probeJavaMajor(executable);
    }

    static int probeJavaMajor(Path executable) {
        Process process = null;
        try {
            process = new ProcessBuilder(executable.toString(), "-version").redirectErrorStream(true).start();
            if (!process.waitFor(8, java.util.concurrent.TimeUnit.SECONDS)) {
                process.destroyForcibly();
                return -1;
            }
            var text = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            var matcher = Pattern.compile("version \"(?:1\\.)?(\\d+)").matcher(text);
            return matcher.find() ? Integer.parseInt(matcher.group(1)) : -1;
        } catch (IOException ignored) {
            return -1;
        } catch (InterruptedException e) {
            if (process != null) {
                process.destroyForcibly();
            }
            Thread.currentThread().interrupt();
            return -1;
        }
    }
}
