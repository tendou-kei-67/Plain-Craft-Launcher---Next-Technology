package io.pclnt.minecraft;

import com.google.gson.JsonParser;
import java.io.IOException;
import java.net.http.HttpClient;
import java.nio.file.*;
import java.util.List;
import java.util.Map;
import java.util.zip.*;

/** Exercises real filesystem publication without using a user's game directory. */
public final class InstanceMaintenanceRegression {
    static void check(boolean valid, String message) { if (!valid) throw new AssertionError(message); }

    public static void main(String[] args) throws Exception {
        var root = Files.createTempDirectory(Path.of("target"), "instance-maintenance-");
        try (var http = HttpClient.newHttpClient()) {
            var installer = new VanillaInstaller(http, root.resolve("game"));
            var original = instance(installer, "old", "{\"id\":\"old\",\"clientVersion\":\"1.6.2\"}");
            var dependent = instance(installer, "old.child", "{\"id\":\"old.child\",\"inheritsFrom\":\"old\",\"jar\":\"old\"}");
            zip(VanillaInstaller.clientJar(original), Map.of("test.txt", "original", "META-INF/CLIENT.SF", "old signature"));
            Files.writeString(Files.createDirectories(original.directory().resolve("saves/world")).resolve("level.dat"), "save");
            Files.writeString(original.directory().resolve("options.txt"), "settings");
            Files.createDirectories(original.directory().resolve("old-natives"));
            var renamed = InstanceMaintenance.rename(installer, original, "游戏 instance");
            check(Files.notExists(original.directory()), "Old directory survived rename");
            check(Files.isDirectory(renamed.directory().resolve("游戏 instance-natives")), "Legacy natives not renamed");
            check(installer.describe(renamed).gameVersion().equals("1.6.2"), "Minecraft ID changed with instance name");
            check(installer.launchVersion(dependent).client().equals(renamed), "Dependent profile references not updated");
            renamed = InstanceMaintenance.rename(installer, renamed, "游戏 Instance");
            check(installer.launchVersion(dependent).client().equals(renamed), "Case-only rename broke dependencies");
            check(!InstanceMaintenance.validName("..") && !InstanceMaintenance.validName("CON.txt")
                    && !InstanceMaintenance.validName("../outside"), "Unsafe name accepted");
            try { InstanceMaintenance.rename(installer, renamed, dependent.id()); throw new AssertionError("Name collision accepted"); }
            catch (FileAlreadyExistsException expected) {}

            var patch = root.resolve("patch.zip");
            zip(patch, Map.of("MINECRAFT-JAR/test.txt", "patched", "MINECRAFT-JAR/added.txt", "added", "ignored.txt", "skip"));
            InstanceMaintenance.patch(installer, renamed, patch);
            check(contents(VanillaInstaller.clientJar(renamed), "test.txt").equals("patched"), "Patch did not replace entry");
            check(contents(VanillaInstaller.clientJar(renamed), "added.txt").equals("added"), "Patch did not add entry");
            check(contents(VanillaInstaller.clientJar(renamed), "ignored.txt") == null, "ZIP unrelated entry copied");
            check(contents(VanillaInstaller.clientJar(renamed), "META-INF/CLIENT.SF") == null, "Stale signature survived patch");
            try (var backups = Files.walk(renamed.directory().resolve("PCLInstallBackups"))) {
                var saved = backups.filter(path -> path.toString().endsWith(".jar")).findFirst().orElseThrow();
                check(contents(saved, "test.txt").equals("original"), "Core backup not preserved");
            }

            var stage = installer.stageInstance(root.resolve("stage"));
            var changed = instance(stage, "1.8.8", "{\"id\":\"1.8.8\",\"libraries\":[{\"name\":\"net.fabricmc:fabric-loader:0.1\"}]}");
            zip(VanillaInstaller.clientJar(changed), Map.of("test.txt", "new core"));
            var validate = InstanceMaintenance.installNameValidator(installer);
            for (String invalid : List.of("", " ", " test", "test ", "bad.", "..", "a;b", "a!b", "AUX",
                    "COM0", "CLOCK$", "ab~1", "a:b", "a/b", "x".repeat(71), "OLD.CHILD")) {
                check(!validate.apply(invalid).isEmpty(), "Accepted " + invalid);
            }
            var stagedChild = instance(stage, "loader", "{\"id\":\"loader\",\"inheritsFrom\":\"1.8.8\"}");
            Files.writeString(Files.createDirectories(stagedChild.directory().resolve("mods")).resolve("example.jar"), "mod");
            var custom = InstanceMaintenance.publishNew(installer, "我的整合包 1", stage, stagedChild, true);
            check(custom.id().equals("我的整合包 1") && installer.installed().contains(custom), "Custom instance missing");
            check(VanillaInstaller.readJson(custom.directory().resolve("我的整合包 1.json")).get("id").getAsString().equals(custom.id())
                    && contents(custom.directory().resolve("我的整合包 1.jar"), "test.txt").equals("new core"), "Custom core paths");
            check(installer.describe(custom).gameVersion().equals("1.8.8")
                    && Files.exists(custom.directory().resolve("mods/example.jar")), "Game identity or mods lost");
            check(Files.notExists(installer.root().resolve("versions/1.8.8")), "Extra base instance published");
            try {
                InstanceMaintenance.publishNew(installer, custom.id(), stage, changed, true);
                throw new AssertionError("Duplicate installation allowed");
            } catch (IOException expected) {
                check(expected.getMessage().equals("不可与现有文件夹重名！"), "Wrong collision message");
            }
            Files.writeString(Files.createDirectories(stage.root().resolve("libraries/example")).resolve("fixture.txt"), "library");
            InstanceMaintenance.replaceCore(installer, renamed, stage, changed, true);
            check(installer.describe(renamed).gameVersion().equals("1.8.8") && installer.describe(renamed).loaders().equals(List.of("Fabric")), "Published installation metadata");
            check(contents(VanillaInstaller.clientJar(renamed), "test.txt").equals("new core"), "New core not installed");
            check(Files.readString(renamed.directory().resolve("saves/world/level.dat")).equals("save"), "World lost");
            check(Files.readString(renamed.directory().resolve("options.txt")).equals("settings"), "Settings lost");
            check(Files.readString(installer.root().resolve("libraries/example/fixture.txt")).equals("library"), "Libraries not transferred");
            check(java.util.Set.copyOf(installer.instances()).equals(java.util.Set.of(renamed, dependent, custom)),
                    "Staging instance leaked into version list");

            Files.delete(VanillaInstaller.clientJar(changed));
            try { InstanceMaintenance.replaceCore(installer, renamed, stage, changed, true); throw new AssertionError("Missing JAR accepted"); }
            catch (IOException expected) {}
            check(contents(VanillaInstaller.clientJar(renamed), "test.txt").equals("new core"), "Failed replacement damaged current core");

            var script = root.resolve("launch-script");
            GameLaunch.writeScript(script, List.of("Example java", "percent%", "space argument"), renamed.directory());
            var exported = Files.readString(script);
            check(exported.contains("Example java") && exported.contains("space argument") && exported.contains("游戏 Instance"), "Exported launch arguments missing");
        }
        System.out.println("PASS: rename, dependent references, case-only rename, patch and backups, staged replacement, rollback and script output");
    }

    private static VanillaInstaller.Instance instance(VanillaInstaller installer, String id, String json) throws IOException {
        var instance = installer.instance(id);
        VanillaInstaller.publishVersion(instance, JsonParser.parseString(json).getAsJsonObject());
        return instance;
    }

    private static void zip(Path file, Map<String, String> entries) throws IOException {
        try (var zip = new ZipOutputStream(Files.newOutputStream(file))) {
            for (var entry : entries.entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue().getBytes(java.nio.charset.StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
    }

    private static String contents(Path file, String name) throws IOException {
        try (var zip = new ZipFile(file.toFile())) {
            var entry = zip.getEntry(name);
            if (entry == null) return null;
            try (var input = zip.getInputStream(entry)) {
                return new String(input.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            }
        }
    }
}
