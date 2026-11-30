package io.pclnt.minecraft;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.Set;
import java.util.regex.Pattern;

/** The matching priorities in PCL-2's ModCrash, applied to the same log excerpts. */
final class GameCrashAnalysis {
    private enum Reason {
        JVM_ARGUMENTS, EXTRACTED_MOD, OUT_OF_MEMORY, OPEN_J9, JAVA_CLASSPATH, JAVA_TOO_NEW, JAVA_INCOMPATIBLE,
        INVALID_MOD_NAME, MISSING_MIXIN_BOOTSTRAP, OPTIFINE_FORGE, SHADERS_OPTIFINE, LEGACY_FORGE_JAVA, MULTIPLE_FORGE,
        MANUAL_CRASH, JAVA_11, OPTIFINE_WORLD, LARGE_TEXTURE, NIGHT_CONFIG, OPENGL_1282, ID_LIMIT, SIGNATURE,
        INCOMPLETE_FORGE, NO_LOGS, MOD_CONFIG, DRIVER, JAVA_32_BIT, DEFINITE_MOD, DUPLICATE_MOD, MOD_INCOMPATIBLE,
        MOD_DEPENDENCY, LOADER, MIXIN, FORGE, FABRIC_SOLUTION, SUSPECTED_MOD, STACK_MOD, STACK_WORD,
        SHORT_OUTPUT, MOD_INIT, BLOCK, ENTITY
    }

    private static final Properties MESSAGES = new Properties();
    private static final String HELP = "如果要寻求帮助，请把错误报告文件发给对方，而不是发送这个窗口的照片或者截图。";
    private static final String HANDLE = "\n\n请根据上述信息进行对应处理，如果看不懂英文可以使用翻译软件。";
    private static final List<String> STACK_PREFIXES = List.of("java", "sun", "javax", "jdk", "oolloo",
            "org.lwjgl", "com.sun", "net.minecraftforge", "paulscode.sound", "com.mojang", "net.minecraft",
            "cpw.mods", "com.google", "org.apache", "org.spongepowered", "net.fabricmc", "com.mumfrey",
            "com.electronwill.nightconfig", "it.unimi.dsi", "MojangTricksIntelDriversForPerformance_javaw");
    private static final Set<String> STACK_STOP_WORDS = Set.of(("""
            com org net asm fml mod jar sun lib map gui dev nio api dsi top mcp core init mods main file game load read done
            util tile item base fake oshi impl data pool task forge setup block model mixin event unimi netty world lwjgl fakes
            fabric gitlab common server config mixins compat loader launch script entity assist client plugin modapi mojang
            shader events github recipe render packet preinit preload machine reflect channel general handler content systems
            modules service scripts network fastutil optifine internal platform override fabricmc neoforge external injection
            listeners scheduler minecraft universal multipart neoforged microsoft transformer transformers minecraftforge
            blockentity spongepowered electronwill concurrent
            """).strip().split("\\s+"));

    static {
        try (var input = GameCrashAnalysis.class.getResourceAsStream("crash-messages.properties")) {
            MESSAGES.load(new InputStreamReader(input, StandardCharsets.UTF_8));
        } catch (IOException failure) {
            throw new java.io.UncheckedIOException(failure);
        }
    }

    private final String game, debug, jvm, report, all;
    private final LinkedHashMap<Reason, LinkedHashSet<String>> reasons = new LinkedHashMap<>();

    private GameCrashAnalysis(String game, String debug, String jvm, String report) {
        this.game = game;
        this.debug = debug;
        this.jvm = jvm;
        this.report = report;
        this.all = (game.isEmpty() ? debug : game) + "\n" + jvm + "\n" + report;
    }

    static String analyze(String game, String debug, String jvm, String report) {
        var analysis = new GameCrashAnalysis(game, debug, jvm, report);
        analysis.precise();
        if (analysis.reasons.isEmpty()) analysis.secondary();
        if (analysis.reasons.isEmpty()) analysis.stack();
        if (analysis.reasons.isEmpty()) analysis.fallback();
        return analysis.message();
    }

    private void precise() {
        if (game.isEmpty() && jvm.isEmpty() && report.isEmpty()) {
            add(Reason.NO_LOGS);
            return;
        }
        match(report, Reason.JAVA_TOO_NEW, "Unable to make protected final java.lang.Class java.lang.ClassLoader.defineClass");
        if (report.contains("Failed loading config file ")) {
            String mod = first(report, "Failed loading config file [^\\n]* for modid ([^\\n]+)");
            String file = first(report, "Failed loading config file (.+?) of type");
            add(Reason.MOD_CONFIG, modNames(List.of(mod)).iterator().next());
            add(Reason.MOD_CONFIG, file);
        }
        match(game, Reason.JVM_ARGUMENTS, "Unrecognized option:");
        match(game, Reason.MULTIPLE_FORGE, "Found multiple arguments for option fml.forgeVersion, but you asked for only one");
        match(game, Reason.DRIVER, "The driver does not appear to support OpenGL");
        match(game, Reason.JAVA_CLASSPATH, "java.lang.ClassCastException: java.base/jdk",
                "java.lang.ClassCastException: class jdk.");
        match(game, Reason.OPTIFINE_FORGE, "java.lang.NoSuchMethodError: 'void net.minecraft.client.renderer.texture.SpriteContents.<init>",
                "java.lang.NoSuchMethodError: 'java.lang.String com.mojang.blaze3d.systems.RenderSystem.getBackendDescription",
                "java.lang.NoSuchMethodError: 'void net.minecraft.client.renderer.block.model.BakedQuad.<init>",
                "java.lang.NoSuchMethodError: 'void net.minecraftforge.client.gui.overlay.ForgeGui.renderSelectedItemName",
                "java.lang.NoSuchMethodError: 'void net.minecraft.server.level.DistanceManager",
                "java.lang.NoSuchMethodError: 'net.minecraft.network.chat.FormattedText net.minecraft.client.gui.Font.ellipsize");
        match(game, Reason.OPEN_J9, "Open J9 is not supported", "OpenJ9 is incompatible", ".J9VMInternals.");
        match(game, Reason.JAVA_TOO_NEW, "java.lang.NoSuchFieldException: ucp", "because module java.base does not export",
                "java.lang.ClassNotFoundException: jdk.nashorn.api.scripting.NashornScriptEngineFactory",
                "java.lang.ClassNotFoundException: java.lang.invoke.LambdaMetafactory");
        match(game, Reason.EXTRACTED_MOD, "The directories below appear to be extracted jar files. Fix this before you continue.",
                "Extracted mod jars found, loading will NOT continue");
        match(game, Reason.MISSING_MIXIN_BOOTSTRAP, "java.lang.ClassNotFoundException: org.spongepowered.asm.launch.MixinTweaker");
        match(game, Reason.DRIVER, "Couldn't set pixel format");
        match(game, Reason.OUT_OF_MEMORY, "java.lang.OutOfMemoryError", "an out of memory error");
        match(game, Reason.SHADERS_OPTIFINE,
                "java.lang.RuntimeException: Shaders Mod detected. Please remove it, OptiFine has built-in support for shaders.");
        match(game, Reason.LEGACY_FORGE_JAVA, "java.lang.NoSuchMethodError: sun.security.util.ManifestEntryVerifier",
                "java.lang.NoSuchMethodError: 'void sun.security.util.ManifestEntryVerifier");
        match(game, Reason.OPENGL_1282, "1282: Invalid operation");
        match(game, Reason.SIGNATURE, "signer information does not match signer information of other classes in the same package");
        match(game, Reason.LARGE_TEXTURE, "Maybe try a lower resolution resourcepack?");
        if (game.contains("OptiFine")) match(game, Reason.OPTIFINE_WORLD,
                "java.lang.NoSuchMethodError: net.minecraft.world.server.ChunkManager$ProxyTicketManager.shouldForceTicks(J)Z");
        if (!reasons.containsKey(Reason.MOD_CONFIG)) match(game, Reason.NIGHT_CONFIG,
                "com.electronwill.nightconfig.core.io.ParsingException: Not enough data available");
        match(game, Reason.INCOMPLETE_FORGE, "Cannot find launch target fmlclient, unable to launch");
        if (game.contains("Invalid paths argument, contained no existing paths")
                && game.contains("libraries\\net\\minecraftforge\\fmlcore")) add(Reason.INCOMPLETE_FORGE);
        match(game, Reason.INVALID_MOD_NAME, "Invalid module name: '' is not a Java identifier");
        match(game, Reason.JAVA_11, "has been compiled by a more recent version of the Java Runtime (class file version 55.0), this version of the Java Runtime only recognizes class file versions up to",
                "java.lang.RuntimeException: java.lang.NoSuchMethodException: no such method: sun.misc.Unsafe.defineAnonymousClass(Class,byte[],Object[])Class/invokeVirtual",
                "java.lang.IllegalArgumentException: The requested compatibility level JAVA_11 could not be set. Level is not supported by the active JRE or ASM version");
        match(game, Reason.JAVA_INCOMPATIBLE, "Unsupported class file major version", "Unsupported major.minor version",
                "Level is not supported by the active JRE or ASM version");
        match(game, Reason.JAVA_32_BIT, "Invalid maximum heap size");
        if (game.contains("Could not reserve enough space")) {
            add(game.contains("for 1048576KB object heap") ? Reason.JAVA_32_BIT : Reason.OUT_OF_MEMORY);
        }
        if (game.contains("Caught exception from ")) add(Reason.DEFINITE_MOD,
                modNames(List.of(first(game, "Caught exception from ([^\\n]+)"))));
        if (game.contains("DuplicateModsFoundException")) add(Reason.DUPLICATE_MOD,
                matches(game, "(?i)\\n\\t\\w+ : [A-Z]:[^\\n]*[/\\\\]([^/\\\\\\n]+?\\.jar)"));
        if (game.contains("Found a duplicate mod")) add(Reason.DUPLICATE_MOD,
                matches(first(game, "(Found a duplicate mod[^\\n]+)"), "(?i)([^/\\\\ :]+\\.jar)"));
        if (game.contains("Found duplicate mods")) add(Reason.DUPLICATE_MOD,
                matches(game, "Mod ID: '(\\w+)' from mod files:"));
        if (game.contains("ModResolutionException: Duplicate")) add(Reason.DUPLICATE_MOD,
                matches(first(game, "(ModResolutionException: Duplicate[^\\n]+)"), "(?i)([^/\\\\ :]+\\.jar)"));
        if (game.contains("Incompatible mods found!")) {
            String detail = first(game, "Incompatible mods found![^\\n]*(?:\\n[^\\n]*?: )?([\\s\\S]*?)(?=\\n\\s*at |$)");
            add(Reason.MOD_INCOMPATIBLE, before(detail, "更多信息：")
                    .replace("Some of your mods are incompatible with the game or each other!", "").strip());
        }
        if (game.contains("Missing or unsupported mandatory dependencies:")) add(Reason.MOD_DEPENDENCY,
                matches(game, "(?i)Missing or unsupported mandatory dependencies:((?:\\n\\t[^\\n]*)+)"));

        match(jvm, Reason.OUT_OF_MEMORY, "The system is out of physical RAM or swap space", "Out of Memory Error");
        if (jvm.contains("EXCEPTION_ACCESS_VIOLATION")) match(jvm, Reason.DRIVER, "# C  [ig", "# C  [atio", "# C  [nvoglv");

        match(report, Reason.ID_LIMIT, "maximum id range exceeded");
        match(report, Reason.OUT_OF_MEMORY, "java.lang.OutOfMemoryError");
        match(report, Reason.DRIVER, "Pixel format not accelerated");
        match(report, Reason.MANUAL_CRASH, "Manually triggered debug crash");
        if (!first(report, "(The Mod File [^\\n]+optifine[/\\\\]OptiFine[^\\n]+ has mods that were not found)").isEmpty()) {
            add(Reason.OPTIFINE_FORGE);
        }
        if (report.contains("-- MOD ")) {
            if (between(report, "-- MOD ", "Failure message:").toLowerCase(Locale.ROOT).contains(".jar")) {
                add(Reason.DEFINITE_MOD, first(report, "Mod File: ([^\\n]+)"));
            } else {
                add(Reason.LOADER, first(report, "Failure message: ([\\s\\S]+?)(?=\\n\\tMod|$)").replace('\t', ' '));
            }
        }
        if (report.contains("Multiple entries with same key: ")) add(Reason.DEFINITE_MOD,
                modNames(List.of(first(report, "Multiple entries with same key: ([^=\\n]+)"))));
        if (report.contains("LoaderExceptionModCrash: Caught exception from ")) add(Reason.DEFINITE_MOD,
                modNames(List.of(first(report, "LoaderExceptionModCrash: Caught exception from ([^\\n]+)"))));
    }

    private void secondary() {
        boolean mixin = mixin(game);
        if (game.contains("An exception was thrown, the game will display an error screen and halt.")) {
            add(Reason.FORGE, first(game, "the game will display an error screen and halt\\.\\n[^\\n]+?Exception: "
                    + "([\\s\\S]+?)(?=\\n\\tat |$)"));
        }
        if (has(game, "A potential solution has been determined:", "A potential solution has been determined, this may resolve your problem:",
                "确定了一种可能的解决方法，这样做可能会解决你的问题：")) {
            String solution = first(game, "(?:A potential solution has been determined[^\\n]*:|确定了一种可能的解决方法，这样做可能会解决你的问题：)"
                    + "((?:\\n[ \\t]+- [^\\n]+)+)");
            add(Reason.FABRIC_SOLUTION, String.join("\n", solution.lines().map(String::strip).filter(s -> !s.isEmpty()).toList()));
        }
        if (!mixin && game.contains("due to errors, provided by ")) {
            add(Reason.DEFINITE_MOD, modNames(List.of(first(game, "due to errors, provided by '([^']+)"))));
        }
        mixin(report);
        String suspects = between(report, "Suspected Mod", "Stacktrace");
        if (!suspects.startsWith("s: None")) {
            var ids = matches(suspects, "\\n\\t[^\\n(\\t]+\\(([^)\\n]+)");
            if (!ids.isEmpty()) add(Reason.SUSPECTED_MOD, modNames(ids));
        }
    }

    private boolean mixin(String text) {
        if (!has(text, "Mixin prepare failed ", "Mixin apply failed ", "MixinApplyError", "MixinTransformerError",
                "mixin.injection.throwables.", ".json] FAILED during )")) return false;
        String id = first(text, "(?:from mod ([^./ ]+)(?=\\] from)|for mod ([^./ ]+)(?= failed))");
        if (id.isEmpty()) {
            String config = first(text, "(?m)^[^\\t\\n]+[ \\[{(]([^ \\[{(\\n]+\\.[^ \\n]+?)(?=\\.json)");
            id = config.replace("mixins", "mixin").replace(".mixin", "").replace("mixin.", "");
        }
        add(Reason.MIXIN, modNames(List.of(id)));
        return true;
    }

    private void stack() {
        if (!has(all, "orge", "abric", "uilt", "iteloader")) return;
        var words = new LinkedHashSet<>(stackWords(before(report, "System Details")));
        for (String fatal : matches(game, "(?s)/FATAL] (.+?)(?=\\n+\\[|$)")) words.addAll(stackWords(fatal));
        words.addAll(stackWords(between(game, "Unreported exception thrown!", "at oolloo.jlw.Wrapper")));
        words.addAll(stackWords(between(jvm, "T H R E A D", "Registers:")));
        if (words.isEmpty()) return;
        var names = findModNames(words);
        if (names.isEmpty()) add(Reason.STACK_WORD, words);
        else add(Reason.STACK_MOD, names);
    }

    private static Set<String> stackWords(String text) {
        var packages = new LinkedHashSet<>(matches(text, "(?m)(?:^|\\s)([a-zA-Z_]\\w+\\.[a-zA-Z_][\\w.]+)(?=\\.[\\w.$]+\\.)"));
        for (String mixin : matches(text, "at [^(\\n]+?\\.\\w+\\$\\w+\\$([\\w$]+?)(?=\\$\\w+\\()")) {
            packages.add(mixin.replace('$', '.'));
        }
        var words = new LinkedHashSet<String>();
        for (String candidate : packages) {
            if (STACK_PREFIXES.stream().anyMatch(candidate::startsWith)) continue;
            String[] parts = candidate.split("\\.");
            for (int i = 0; i < Math.min(4, parts.length); i++) {
                String word = parts[i];
                if (word.length() > 2 && !word.startsWith("func_") && !STACK_STOP_WORDS.contains(word.toLowerCase(Locale.ROOT))) {
                    words.add(word);
                }
            }
        }
        return words.size() > 10 ? Set.of() : words;
    }

    private Iterable<String> modNames(List<String> words) {
        var names = findModNames(words);
        return names.isEmpty() ? words : names;
    }

    private Set<String> findModNames(Iterable<String> words) {
        var ids = new LinkedHashSet<String>();
        for (String word : words) for (String id : word.split("\\(")) {
            String trimmed = id.strip().replaceFirst("\\)+$", "");
            if (!trimmed.isEmpty()) ids.add(trimmed);
        }
        var output = new LinkedHashSet<String>();
        String walkthrough = "A detailed walkthrough of the error";
        if (report.contains(walkthrough)) {
            String details = report.substring(report.lastIndexOf(walkthrough) + walkthrough.length());
            boolean fabric = details.contains("Fabric Mods");
            if (fabric) details = details.substring(details.lastIndexOf("Fabric Mods") + "Fabric Mods".length());
            var modLines = details.lines().filter(line -> {
                String lower = line.toLowerCase(Locale.ROOT);
                return lower.indexOf(".jar") >= 0 && lower.indexOf(".jar") == lower.lastIndexOf(".jar")
                        || fabric && line.startsWith("\t\t") && !line.matches("\\t\\tfabric[\\w-]*: Fabric.*");
            }).toList();
            for (String id : ids) {
                for (String line : modLines) {
                    String lower = line.toLowerCase(Locale.ROOT).replace("_", "");
                    if (!lower.contains(id.toLowerCase(Locale.ROOT).replace("_", ""))
                            || has(lower, "minecraft.jar", " forge-", " mixin-")) continue;
                    String name = fabric ? first(line, ": (.+)(?= [^\\n]+$)")
                            : first(line, "(?i)\\(([^\\t]+?\\.jar)\\)|(?:\\t\\t|\\| )([^\\t|]+\\.jar)");
                    if (!name.isEmpty()) output.add(name);
                    break;
                }
            }
        }
        var loaded = matches(debug, "valid mod file (.*)");
        for (String id : ids) for (String line : loaded) if (line.contains("{" + id + "}")) {
            String name = first(line, "(.+)(?= with)");
            if (!name.isEmpty()) output.add(name);
        }
        return output;
    }

    private void fallback() {
        if (!game.isEmpty() && !has(game, "at net.", "INFO]") && jvm.isEmpty() && report.isEmpty() && game.length() < 100) {
            add(Reason.SHORT_OUTPUT, game);
        }
        match(game, Reason.LOADER, "Mod resolution failed");
        if (game.contains("Failed to create mod instance.")) add(Reason.MOD_INIT, modNames(List.of(first(game,
                "Failed to create mod instance\\. ModID: ([^,\\n]+)|Failed to create mod instance\\. ModId ([^\\n]+)(?= for )"))));
        if (report.contains("\tBlock location: World: ")) add(Reason.BLOCK, first(report, "\\tBlock: Block\\{([^}]+)")
                + " " + first(report, "\\tBlock location: World: (\\([^)]*\\))"));
        if (report.contains("\tEntity's Exact location: ")) add(Reason.ENTITY,
                first(report, "\\tEntity Type: ([^\\n]+)(?= \\()") + " ("
                        + first(report, "\\tEntity's Exact location: ([^\\n]+)") + ")");
    }

    private void match(String text, Reason reason, String... fragments) {
        if (has(text, fragments)) add(reason);
    }

    private void add(Reason reason, String... details) { add(reason, List.of(details)); }

    private void add(Reason reason, Iterable<String> details) {
        var entries = reasons.computeIfAbsent(reason, ignored -> new LinkedHashSet<>());
        for (String detail : details) if (!detail.isBlank()) entries.add(detail.strip());
    }

    private static boolean has(String text, String... fragments) {
        for (String fragment : fragments) if (text.contains(fragment)) return true;
        return false;
    }

    private static String first(String text, String regex) {
        var match = Pattern.compile(regex).matcher(text);
        return match.find() ? group(match).strip() : "";
    }

    private static List<String> matches(String text, String regex) {
        var result = new ArrayList<String>();
        var match = Pattern.compile(regex).matcher(text);
        while (match.find()) result.add(group(match));
        return result;
    }

    private static String group(java.util.regex.Matcher match) {
        for (int i = 1; i <= match.groupCount(); i++) if (match.group(i) != null) return match.group(i);
        return match.group();
    }

    private static String before(String value, String end) {
        int index = value.indexOf(end);
        return index < 0 ? value : value.substring(0, index);
    }

    private static String between(String value, String start, String end) {
        int index = value.indexOf(start);
        return index < 0 ? "" : before(value.substring(index + start.length()), end);
    }

    private String message() {
        if (reasons.isEmpty()) return "很抱歉，你的游戏出现了一些问题……\n" + HELP;
        var parts = new ArrayList<String>();
        boolean help = false;
        for (var entry : reasons.entrySet()) {
            String text = describe(entry.getKey(), List.copyOf(entry.getValue()));
            help |= text.endsWith("\\h");
            parts.add(text.replace("\\h", "").replace("\\e", "\n你可以查看错误报告了解错误具体是如何发生的。"));
        }
        return String.join("\n\n此外，", parts).strip() + (help ? "\n" + HELP : "");
    }

    private String describe(Reason reason, List<String> details) {
        String exact = MESSAGES.getProperty(reason.name());
        if (exact != null) return exact;
        String first = details.isEmpty() ? "" : details.getFirst();
        boolean single = details.size() == 1;
        String bulletList = "\n - " + String.join("\n - ", details);
        return switch (reason) {
            case MOD_CONFIG -> details.size() >= 2
                    ? "名为 " + first + " 的 Mod 导致了游戏出错：\n其配置文件 " + details.get(1) + " 存在异常，无法读取。"
                    : "名为 " + first + " 的 Mod 导致了游戏出错。\n\\e\\h";
            case DRIVER -> all.contains("hd graphics ")
                    ? "你的显卡驱动存在问题，或未使用独立显卡，导致游戏无法正常运行。\n\n如果你的电脑存在独立显卡，请使用独立显卡而非 Intel 核显启动 PCL 与 Minecraft。\n如果问题依然存在，请尝试升级你的显卡驱动到最新版本，或回退到出厂版本。\n如果还是不行，还可以尝试使用 8.0.51 或更低版本的 Java。\\h"
                    : "你的显卡驱动存在问题，导致游戏无法正常运行。\n\n请尝试升级你的显卡驱动到最新版本，或回退到出厂版本，然后再启动游戏。\n如果还是不行，可以尝试使用 8.0.51 或更低版本的 Java。\n如果问题依然存在，那么你可能需要换个更好的显卡……\\h";
            case JAVA_32_BIT -> System.getProperty("os.arch").contains("64") || System.getenv("PROCESSOR_ARCHITEW6432") != null
                    ? "你似乎正在使用 32 位 Java，这会导致 Minecraft 无法使用所需的内存，进而造成崩溃。\n\n请在启动设置的 Java 选择一项中改用 64 位的 Java 再启动游戏，然后再启动游戏。\n如果你没有安装 64 位的 Java，你可以从网络中下载、安装一个。"
                    : "你正在使用 32 位的操作系统，这会导致 Minecraft 无法使用所需的内存，进而造成崩溃。\n\n你或许只能重装 64 位的操作系统来解决此问题。\n如果你的电脑内存在 2GB 以内，那或许只能换台电脑了……\\h";
            case MOD_DEPENDENCY -> details.isEmpty()
                    ? "由于未安装正确的前置 Mod，导致游戏退出。\n请根据错误报告中的日志信息进行对应处理，如果看不懂英文可以使用翻译软件。\\h"
                    : "由于未安装正确的前置 Mod，导致游戏退出。\n缺失的依赖项：" + bulletList + HANDLE;
            case DEFINITE_MOD -> single
                    ? "名为 " + first + " 的 Mod 导致了游戏出错。\n你可以尝试禁用此 Mod，然后观察游戏是否还会崩溃。\n\\e\\h"
                    : "以下 Mod 导致了游戏出错：" + bulletList + "\n\n你可以尝试依次禁用上述 Mod，然后观察游戏是否还会崩溃。\n\\e\\h";
            case DUPLICATE_MOD -> details.size() >= 2
                    ? "你重复安装了多个相同的 Mod：" + bulletList + "\n\n每个 Mod 只能出现一次，请删除重复的 Mod，然后再启动游戏。"
                    : "你可能重复安装了多个相同的 Mod，导致游戏出错。\n\n每个 Mod 只能出现一次，请删除重复的 Mod，然后再启动游戏。\\e\\h";
            case MOD_INCOMPATIBLE -> single ? "你所安装的 Mod 不兼容：\n" + first + HANDLE
                    : "你所安装的 Mod 不兼容，Mod 加载器可能已经提供了错误信息，请根据错误报告中的日志信息进行对应处理，如果看不懂英文可以使用翻译软件。\\h";
            case LOADER -> supplied("Mod 加载器", "错误信息", first);
            case FORGE -> supplied("Forge", "错误信息", first);
            case FABRIC_SOLUTION -> supplied("Fabric", "解决方案", first);
            case MIXIN -> single
                    ? "名为 " + first + " 的 Mod 注入失败，导致游戏出错。\n这一般代表着它与其他 Mod 或当前环境不兼容，或是它存在 Bug。\n你可以尝试禁用此 Mod，然后观察游戏是否还会崩溃。\n\\e\\h"
                    : details.isEmpty() ? "部分 Mod 注入失败，导致游戏出错。\n这一般代表着部分 Mod 与其他 Mod 或当前环境不兼容，或是它存在 Bug。\n你可以尝试逐步禁用 Mod，然后观察游戏是否还会崩溃，以此定位导致崩溃的 Mod。\n\\e\\h"
                    : "以下 Mod 导致了游戏出错：" + bulletList + "\n这一般代表着它们与其他 Mod 或当前环境不兼容，或是它存在 Bug。\n你可以尝试依次禁用上述 Mod，然后观察游戏是否还会崩溃。\n\\e\\h";
            case SUSPECTED_MOD, STACK_MOD -> single
                    ? "PCL 怀疑名为 " + first + " 的 Mod 导致了游戏出错，但不能完全确定。\n你可以尝试禁用此 Mod，然后观察游戏是否还会崩溃。\n\\e\\h"
                    : "PCL 怀疑以下 Mod 导致了游戏出错，但不能完全确定：" + bulletList + "\n\n你可以尝试依次禁用上述 Mod，然后观察游戏是否还会崩溃。\n\\e\\h";
            case STACK_WORD -> "你的游戏遇到了一些问题，PCL 为此找到了"
                    + (single ? "一个可疑的关键词：" + first + "。" : "以下可疑的关键词：\n - " + String.join(", ", details))
                    + "\n\n如果你知道某个关键词对应的 Mod，那么有可能就是它引起的错误，你也可以查看错误报告获取详情。\\h";
            case SHORT_OUTPUT -> "程序返回了以下信息：\n" + first + "\n\\h";
            case MOD_INIT -> single
                    ? "名为 " + first + " 的 Mod 初始化失败，导致游戏无法继续加载。\n你可以尝试禁用此 Mod，然后观察游戏是否还会崩溃。\n\\e\\h"
                    : "以下 Mod 初始化失败，导致游戏无法继续加载：" + bulletList + "\n\n你可以尝试依次禁用上述 Mod，然后观察游戏是否还会崩溃。\n\\e\\h";
            case BLOCK -> single
                    ? "游戏似乎因为方块 " + first + " 出现了问题。\n\n你可以创建一个新世界，并观察游戏的运行情况：\n - 若正常运行，则是该方块导致出错，你或许需要使用一些方式删除此方块。\n - 若仍然出错，问题就可能来自其他原因……\\h"
                    : "游戏似乎因为世界中的某些方块出现了问题。\n\n你可以创建一个新世界，并观察游戏的运行情况：\n - 若正常运行，则是某些方块导致出错，你或许需要删除该世界。\n - 若仍然出错，问题就可能来自其他原因……\\h";
            case ENTITY -> entity(first, details);
            default -> throw new IllegalStateException("Missing crash message: " + reason);
        };
    }

    private static String supplied(String loader, String what, String detail) {
        return detail.isEmpty() ? loader + " 可能已经提供了" + what + "，请根据错误报告中的日志信息进行对应处理，如果看不懂英文可以使用翻译软件。\\h"
                : loader + " 提供了以下" + what + "：\n" + detail + HANDLE;
    }

    private static String entity(String first, List<String> details) {
        if (details.size() != 1) return "游戏因为下列实体导致了崩溃：" + String.join("、", details) + "\\h";
        if (!first.contains("minecraft:player")) return "游戏因为实体 " + first + " 导致了崩溃。\\h";
        int space = first.indexOf(' ');
        return space < 0 ? "游戏因为玩家实体导致了崩溃。\\h"
                : "游戏因为位于 " + first.substring(space + 1) + " 的玩家实体导致了崩溃。\\h";
    }
}
