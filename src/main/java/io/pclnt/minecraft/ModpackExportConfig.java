package io.pclnt.minecraft;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/** Text configuration shared with the PCL export workflow. */
public record ModpackExportConfig(String name, String version, boolean includeJava, boolean includeLauncher,
                                  boolean includeLauncherCustom, boolean embedResources, boolean modrinthOnly,
                                  String packPath, List<String> rules, List<String> extraFiles,
                                  LauncherRelease launcherPlatform) {
    private static final String SEPARATOR = "=".repeat(62);

    public ModpackExportConfig {
        rules = List.copyOf(rules);
        extraFiles = List.copyOf(extraFiles);
        if (embedResources) modrinthOnly = false;
    }

    public static ModpackExportConfig read(Path path) throws IOException {
        if (Files.size(path) > 2 * 1024 * 1024) throw new IOException("导出配置过大");
        var sections = Files.readString(path, StandardCharsets.UTF_8).replaceFirst("^\uFEFF", "")
                .split("(?m)^" + SEPARATOR + "[^\\S\\r\\n]*\\r?$", -1);
        if (sections.length < 2 || sections.length > 3) throw new IOException("导出配置的分隔线或内容规则段无效");
        var values = new LinkedHashMap<String, String>();
        for (String line : sections[0].lines().toList()) {
            int split = line.indexOf(':');
            if (split > 0 && !line.stripLeading().startsWith("#")) {
                values.put(line.substring(0, split).strip(), line.substring(split + 1).strip());
            }
        }
        var rules = sections[1].lines().toList();
        compile(rules);
        return new ModpackExportConfig(values.getOrDefault("Name", ""), values.getOrDefault("Version", ""),
                flag(values, "IncludeJava", true), flag(values, "IncludeLauncher", true),
                flag(values, "IncludeLauncherCustom", true), flag(values, "DontCheckHostedAssets", false),
                flag(values, "ModrinthUploadMode", false), values.getOrDefault("PackPath", ""), rules,
                sections.length == 3 ? sections[2].lines().toList() : List.of(), platform(values));
    }

    private static LauncherRelease platform(Map<String, String> values) throws IOException {
        String platform = values.get("LauncherPlatform");
        if (platform == null || platform.isBlank()) return LauncherRelease.current();
        try {
            return LauncherRelease.valueOf(platform);
        } catch (IllegalArgumentException invalid) {
            throw new IOException("无效的启动器目标系统：" + platform, invalid);
        }
    }

    private static boolean flag(Map<String, String> values, String key, boolean fallback) throws IOException {
        String value = values.get(key);
        if (value == null) return fallback;
        if ("true".equalsIgnoreCase(value)) return true;
        if ("false".equalsIgnoreCase(value)) return false;
        throw new IOException("无效的布尔选项 " + key);
    }

    public void write(Path path) throws IOException {
        var lines = new ArrayList<>(List.of("Name:" + name, "Version:" + version, "",
                "# 是否包含实例内的 Java、PCL-NT 发布版 JAR 及其个性化文件",
                "IncludeJava:" + includeJava, "IncludeLauncher:" + includeLauncher,
                "IncludeLauncherCustom:" + includeLauncherCustom, "LauncherPlatform:" + launcherPlatform.name(), "",
                "# 直接嵌入资源，或仅使用 Modrinth 的下载链接（两项互斥）",
                "DontCheckHostedAssets:" + embedResources, "ModrinthUploadMode:" + modrinthOnly, "",
                "# 可填写导出文件的完整路径，留空时由保存窗口选择",
                "PackPath:" + packPath, "", SEPARATOR));
        lines.addAll(rules);
        lines.add(SEPARATOR);
        lines.add("# 追加到整合包根目录的绝对路径。文件夹路径以 / 或 \\ 结尾。");
        lines.addAll(extraFiles);
        var target = path.toAbsolutePath();
        var temp = Files.createTempFile(target.getParent(), ".pcl-nt-config-", ".tmp");
        try {
            Files.writeString(temp, String.join("\r\n", lines) + "\r\n", StandardCharsets.UTF_8);
            VanillaInstaller.replace(temp, target);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    public List<String> extraPaths() {
        return extraFiles.stream().map(String::strip).filter(ModpackExportConfig::activeLine).toList();
    }

    private static boolean activeLine(String line) {
        return !line.isEmpty() && !line.startsWith("#") && !line.startsWith("=");
    }

    record Rule(boolean include, Pattern path) {}

    static List<Rule> compile(List<String> lines) throws IOException {
        var rules = new ArrayList<Rule>();
        for (String line : lines) {
            line = line.strip().replace('\\', '/');
            if (!activeLine(line)) continue;
            boolean include = !line.startsWith("!");
            String glob = include ? line : line.substring(1);
            if (glob.endsWith("/")) glob += "*";
            try {
                rules.add(new Rule(include, Pattern.compile(regex(glob),
                        Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE | Pattern.DOTALL)));
            } catch (IllegalArgumentException error) {
                throw new IOException("无效的导出规则：" + line, error);
            }
        }
        return rules;
    }

    static boolean includes(List<Rule> rules, String path) {
        for (int i = rules.size() - 1; i >= 0; i--) {
            var rule = rules.get(i);
            if (rule.path().matcher(path).matches()) return rule.include();
        }
        return false;
    }

    public static String literal(String path) {
        return path.replace("[", "[[]").replace("*", "[*]").replace("?", "[?]").replace("#", "[#]");
    }

    private static String regex(String glob) {
        if (glob.isBlank()) throw new IllegalArgumentException();
        var out = new StringBuilder();
        for (int i = 0; i < glob.length(); i++) {
            char c = glob.charAt(i);
            switch (c) {
                case '*' -> out.append(".*");
                case '?' -> out.append('.');
                case '#' -> out.append("[0-9]");
                case '[' -> {
                    int end = glob.indexOf(']', i + 1);
                    if (end <= i + 1) throw new PatternSyntaxException("Invalid character list", glob, i);
                    String chars = glob.substring(i + 1, end);
                    boolean invert = chars.startsWith("!") && chars.length() > 1;
                    out.append(invert ? "[^" : "[");
                    for (int index = invert ? 1 : 0; index < chars.length(); index++) {
                        char member = chars.charAt(index);
                        if ("[\\^&".indexOf(member) >= 0) out.append('\\');
                        out.append(member);
                    }
                    out.append(']');
                    i = end;
                }
                default -> out.append(Pattern.quote(String.valueOf(c)));
            }
        }
        return out.toString();
    }
}
