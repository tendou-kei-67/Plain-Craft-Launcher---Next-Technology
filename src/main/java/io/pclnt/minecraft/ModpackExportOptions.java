package io.pclnt.minecraft;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/** The exportable game data and its default selection. */
public final class ModpackExportOptions {
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyy/MM/dd HH:mm").withZone(ZoneId.systemDefault());
    private static final List<String> IGNORED = List.of("Quark Programmer Art.zip", "+ EuphoriaPatches_", "PCL2 Skin.zip");

    private ModpackExportOptions() {}

    public record Choice(String title, String description, boolean checked, List<String> rules, List<Choice> children) {}

    public static List<Choice> scan(Path root, boolean modded, boolean optifine) throws IOException {
        var options = new ArrayList<Choice>();
        add(options, root, "游戏本体设置", "键位、音量、视频设置等", true, "options.txt|configureddefaults/");
        add(options, root, "游戏本体个人信息", "命令历史、已保存的快捷栏", false, "hotbar.nbt|command_history.txt");
        if (optifine) add(options, root, "OptiFine 设置", "", true, "optionsof.txt|optionsshaders.txt");

        if (modded) {
            var mods = new ArrayList<Choice>();
            add(mods, root, "已禁用的 Mod", "", false, "mods/*.disabled|mods/*.old");
            add(mods, root, "整合包重要数据", "脚本文件、内置资源包、数据包等", true,
                    "hotai/|bansoukou/|addons/|multiblocked/|modpack-update-checker/|global_packs/|global_resource_packs/"
                    + "|global_data_packs/|optional_data_packs/|moonlight-global-datapacks/|maps/|icon.png|mods-resourcepacks/"
                    + "|matmos/|resource_assorts/|resource_assorts.json|patchouli_books/|datapacks/|kubejs*/|!kubejs*/probe/"
                    + "|!kubejs*/exported/|!kubejs*/jsconfig.json|!kubejs*/README.txt|openloader/|worldshape/|resources/"
                    + "|scripts/|structures/|fontfiles/|oresources/|packmenu/|craftpresence/|pointblanks/|template*/"
                    + "|!template*/playerdata/|!template*/stats/");
            add(mods, root, "Mod 设置", "", true,
                    "config/|!config/jei/world/|!config/worldedit/|config/worldedit/worldedit.properties"
                    + "|!config/spark/|config/spark/config.json|defaultconfigs/|journeymap/config/|journeymap/server/"
                    + "|TrashSlotSaveState.json|customfov.txt|gg.essential.mod/|essential/|!essential/*/|!essential/*.jar*"
                    + "|!essential/screenshot-checksum-caches.json|!essential/microsoft_accounts.json|paragliderSettings.nbt"
                    + "|local/client_config.json|local/ftbl.json|local/client/sidebar_buttons.json|local/client/ftbutilities.cfg"
                    + "|local/client/ftblib.cfg|local/client/xencraft.cfg|liteloader.properties|default_reference.xml"
                    + "|CustomSkinLoader/CustomSkinLoader.json|!config/tacz/custom/");
            add(mods, root, "TaCZ 枪包", "", true, "tacz/|config/tacz/custom/");
            add(mods, root, "已上传的沉浸画", "", true, "immersive_paintings/");
            add(mods, root, "已绘制的地图", "地图和路标点等", false, "journeymap/data/|xaero/|XaeroWaypoints/|XaeroWorldMap/");
            add(mods, root, "JEI 个人信息", "物品收藏夹等", false, "config/jei/world/");
            add(mods, root, "EMI 个人信息", "收藏夹、默认配方、合成历史等", false, "emi.json");
            add(mods, root, "帕秋莉手册个人信息", "已读记录、书签等", false, "patchouli_data.json");
            String rules = "mods/|!mods/*.disabled|!mods/*.old|!mods/.connector/|coremods/|lib/";
            if (!mods.isEmpty() || exists(root, "mods/|coremods/|lib/")) {
                options.add(new Choice("Mod", "模组", true, rules(rules), List.copyOf(mods)));
            }
        }
        var packs = new ArrayList<>(items(root, "resourcepacks", true));
        packs.addAll(items(root, "texturepacks", true));
        group(options, "资源包", "纹理包／材质包", true, packs);
        if (modded || optifine) {
            var shaders = new ArrayList<>(items(root, "shaderpacks", true));
            if (exists(root, "shaderpacks/*.txt")) {
                shaders.addFirst(new Choice("光影包设置", "仅导出所选光影包的设置", true, List.of(), List.of()));
            }
            group(options, "光影包", "", true, shaders);
        }
        add(options, root, "截图", "", false, "screenshots/");
        add(options, root, "导出的结构", "schematics 文件夹", false, "schematics/");
        if (modded) add(options, root, "录像回放", "Replay Mod 的录像文件", false, "replay_recordings/|replay_videos/");
        group(options, "单人游戏存档", "世界／地图", false, items(root, "saves", false));
        add(options, root, "协议", "Licence 文件", true, "LICEN*");
        add(options, root, "多人游戏服务器列表", "", false, "servers.dat");
        return List.copyOf(options);
    }

    private static void add(List<Choice> options, Path root, String name, String description, boolean checked, String rules)
            throws IOException {
        if (exists(root, rules)) options.add(new Choice(name, description, checked, rules(rules), List.of()));
    }

    private static List<String> rules(String raw) { return List.of(raw.split("\\|")); }

    private static boolean exists(Path root, String raw) throws IOException {
        for (String rule : rules(raw)) {
            if (rule.startsWith("!")) continue;
            if (rule.indexOf('?') < 0 && rule.indexOf('*') < 0 && rule.indexOf('[') < 0) {
                var file = root.resolve(rule);
                if (rule.endsWith("/") ? populated(file) : Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return true;
                continue;
            }
            int slash = rule.lastIndexOf('/', rule.length() - (rule.endsWith("/") ? 2 : 1));
            var directory = slash == -1 ? root : root.resolve(rule.substring(0, slash));
            if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) continue;
            var compiled = ModpackExportConfig.compile(List.of(rule));
            try (var paths = Files.list(directory)) {
                for (var item : paths.toList()) {
                    var relative = root.relativize(item).toString().replace(java.io.File.separatorChar, '/');
                    if (populated(item) && ModpackExportConfig.includes(compiled, relative + "/")
                            || Files.isRegularFile(item, LinkOption.NOFOLLOW_LINKS)
                            && ModpackExportConfig.includes(compiled, relative)) return true;
                }
            }
        }
        return false;
    }

    private static boolean populated(Path directory) throws IOException {
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) return false;
        try (var entries = Files.list(directory)) {
            return entries.anyMatch(path -> !ignored(path));
        } catch (java.nio.file.AccessDeniedException ignored) {
            return false;
        }
    }

    private static void group(List<Choice> choices, String title, String description, boolean checked, List<Choice> children) {
        if (!children.isEmpty()) choices.add(new Choice(title, description, checked, List.of(), List.copyOf(children)));
    }

    private static boolean ignored(Path item) {
        return IGNORED.stream().anyMatch(item.getFileName().toString()::contains);
    }

    private record Item(Choice choice, FileTime time, boolean directory) {}

    private static List<Choice> items(Path root, String folder, boolean archives) throws IOException {
        var dir = root.resolve(folder);
        if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) return List.of();
        var items = new ArrayList<Item>();
        try (var paths = Files.list(dir)) {
            for (var item : paths.toList()) {
                if (ignored(item)) continue;
                var name = item.getFileName().toString();
                boolean directory = populated(item);
                if (!directory && !(archives && Files.isRegularFile(item, LinkOption.NOFOLLOW_LINKS)
                        && name.toLowerCase(Locale.ROOT).matches(".*\\.(zip|rar)"))) continue;
                var time = Files.getLastModifiedTime(item, LinkOption.NOFOLLOW_LINKS);
                var relative = folder + "/" + name + (directory ? "/" : "");
                String description = directory ? (archives ? "文件夹" : DATE.format(time.toInstant())) : "";
                items.add(new Item(new Choice(name, description, true, List.of(ModpackExportConfig.literal(relative)),
                        List.of()), time, directory));
            }
        }
        items.sort(Comparator.comparing(Item::directory).thenComparing(Item::time, Comparator.reverseOrder())
                .thenComparing(item -> item.choice().title(), String.CASE_INSENSITIVE_ORDER));
        return items.stream().map(Item::choice).toList();
    }
}
