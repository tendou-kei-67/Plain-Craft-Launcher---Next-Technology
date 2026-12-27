package io.pclnt.minecraft;

import com.google.gson.JsonObject;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static io.pclnt.minecraft.VanillaInstaller.*;

/** Operations on an instance's core files, with backups kept alongside its data. */
public final class InstanceMaintenance {
    private InstanceMaintenance() {}

    public static boolean validName(String name) {
        try {
            return fileName(name).length() <= 180 && !name.matches("(?i)(?:CON|PRN|AUX|NUL|COM[1-9¹²³]|LPT[1-9¹²³])(?:\\..*)?");
        } catch (IOException error) { return false; }
    }

    /** Snapshot directory names once per edit session, including folders with no valid version JSON. */
    public static java.util.function.Function<String, String> installNameValidator(VanillaInstaller installer) {
        var occupied = new TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
        var versions = installer.root().resolve("versions");
        if (Files.exists(versions)) {
            try (var entries = Files.list(versions)) {
                entries.forEach(path -> occupied.add(path.getFileName().toString()));
            } catch (IOException | java.io.UncheckedIOException failure) {
                return name -> "无法检查版本文件夹：" + failure.getMessage();
            }
        }
        return name -> installNameError(occupied, name);
    }

    private static String installNameError(Set<String> occupied, String name) {
        if (name == null || name.isBlank()) return "输入内容不能为空！";
        if (name.startsWith(" ")) return "文件夹名不能以空格开头！";
        if (name.endsWith(" ")) return "文件夹名不能以空格结尾！";
        if (name.length() > 70) return "文件夹名长度不能超过 70 个字符！";
        if (name.endsWith(".")) return "文件夹名不能以小数点结尾！";
        for (char c : name.toCharArray()) {
            if ("<>:\"/\\|?*!;".indexOf(c) >= 0 || Character.isISOControl(c)) return "文件夹名不可包含 " + c + " 字符！";
        }
        if (!validName(name) || name.matches("(?i)CLOCK\\$|COM0|LPT0")) return "文件夹名不可为 " + name + "！";
        if (name.matches(".{2,}~\\d.*")) return "文件夹名不能包含这一特殊格式！";
        return occupied.contains(name) ? "不可与现有文件夹重名！" : "";
    }

    public static Path checkedDirectory(VanillaInstaller installer, Instance instance) throws IOException {
        var directory = instance.directory().toAbsolutePath().normalize();
        var versions = installer.root().resolve("versions").toAbsolutePath().normalize();
        if (!versions.equals(directory.getParent()) || !directory.getFileName().toString().equals(instance.id())
                || !Files.isDirectory(versions, NOFOLLOW_LINKS) || !Files.isDirectory(directory, NOFOLLOW_LINKS)) {
            throw new IOException("实例目录不存在或不是普通文件夹");
        }
        return directory;
    }

    public static Instance rename(VanillaInstaller installer, Instance instance, String name) throws IOException {
        if (!validName(name)) throw new IOException("实例名称无效");
        var original = checkedDirectory(installer, instance);
        if (name.equals(instance.id())) return instance;
        var target = original.resolveSibling(name);
        if (Files.exists(target, NOFOLLOW_LINKS) && (!name.equalsIgnoreCase(instance.id()) || !Files.isSameFile(original, target))) {
            throw new FileAlreadyExistsException(target.toString());
        }
        var metadata = readJson(versionJson(instance));
        String game = installer.describe(instance).gameVersion();
        var dependents = new LinkedHashMap<Instance, JsonObject>();
        for (var item : installer.instances()) {
            if (item.equals(instance)) continue;
            JsonObject profile;
            try { profile = readJson(versionJson(item)); }
            catch (IOException | com.google.gson.JsonParseException ignored) { continue; }
            if (references(profile, instance.id())) dependents.put(item, profile);
        }
        var holding = Files.createTempDirectory(original.getParent(), ".pcl-rename-");
        var stage = holding.resolve("instance");
        var moved = new ArrayList<Map.Entry<Path, Path>>();
        var changed = new ArrayList<Instance>();
        boolean published = false;
        try {
            Files.move(original, stage);
            for (String suffix : List.of(".jar", "-natives")) {
                Path before = stage.resolve(instance.id() + suffix), after = stage.resolve(name + suffix);
                if (!Files.exists(before, NOFOLLOW_LINKS)) continue;
                moveCaseSafe(before, after, holding.resolve("file"));
                moved.add(Map.entry(before, after));
            }
            var renamed = metadata.deepCopy();
            renameReferences(renamed, instance.id(), name);
            renamed.addProperty("id", name);
            if (!game.isBlank()) renamed.addProperty("clientVersion", game);
            moveCaseSafe(stage.resolve(instance.id() + ".json"), holding.resolve("original.json"), holding.resolve("file"));
            publishVersion(new Instance(name, stage), renamed);
            Files.move(stage, target);
            published = true;
            for (var entry : dependents.entrySet()) {
                var updated = entry.getValue().deepCopy();
                renameReferences(updated, instance.id(), name);
                publishVersion(entry.getKey(), updated);
                changed.add(entry.getKey());
            }
            Files.delete(holding.resolve("original.json"));
            return new Instance(name, target);
        } catch (IOException | RuntimeException failure) {
            for (var item : changed) {
                try { publishVersion(item, dependents.get(item)); }
                catch (IOException rollback) { failure.addSuppressed(rollback); }
            }
            try {
                if (published) Files.move(target, stage);
                if (Files.exists(stage, NOFOLLOW_LINKS)) {
                    var originalJson = holding.resolve("original.json");
                    if (Files.exists(originalJson, NOFOLLOW_LINKS)) {
                        Files.deleteIfExists(stage.resolve(name + ".json"));
                        Files.move(originalJson, stage.resolve(instance.id() + ".json"));
                    }
                    for (var move : moved.reversed()) moveCaseSafe(move.getValue(), move.getKey(), holding.resolve("file"));
                    Files.move(stage, original);
                }
            } catch (IOException rollback) { failure.addSuppressed(rollback); }
            throw failure;
        } finally {
            // A failed rollback leaves its files in this directory for recovery.
            try { Files.deleteIfExists(holding); } catch (IOException ignored) {}
        }
    }

    private static void moveCaseSafe(Path from, Path to, Path temporary) throws IOException {
        if (Files.exists(to, NOFOLLOW_LINKS) && !(from.toString().equalsIgnoreCase(to.toString()) && Files.isSameFile(from, to))) {
            throw new FileAlreadyExistsException(to.toString());
        }
        Files.move(from, temporary);
        try { Files.move(temporary, to); }
        catch (IOException error) {
            try { Files.move(temporary, from); } catch (IOException rollback) { error.addSuppressed(rollback); }
            throw error;
        }
    }

    private static boolean references(JsonObject profile, String id) {
        return id.equals(string(profile, "inheritsFrom")) || id.equals(string(profile, "jar"));
    }

    private static void renameReferences(JsonObject profile, String oldId, String newId) {
        for (String key : List.of("inheritsFrom", "jar")) {
            if (oldId.equals(string(profile, key))) profile.addProperty(key, newId);
        }
    }

    public static Map<String, String> components(VanillaInstaller installer, Instance instance) throws IOException {
        return components(installer, instance, true);
    }

    public static Map<String, String> components(VanillaInstaller installer, Instance instance, boolean isolated) throws IOException {
        var result = new LinkedHashMap<String, String>();
        var version = installer.launchVersion(instance);
        var metadata = version.metadata();
        if (metadata.has("labymod_data")) result.put("LabyMod", "已安装");
        for (var entry : array(metadata, "libraries")) {
            var coordinate = string(entry.getAsJsonObject(), "name").split(":", 4);
            if (coordinate.length < 3) continue;
            var component = switch (coordinate[0] + ":" + coordinate[1]) {
                case "net.minecraftforge:forge", "net.minecraftforge:minecraftforge", "net.minecraftforge:fmlloader" -> "Forge";
                case "net.neoforged:neoforge", "net.neoforged:forge" -> "NeoForge";
                case "net.fabricmc:fabric-loader" -> legacyFabric(metadata) ? "Legacy Fabric" : "Fabric";
                case "org.quiltmc:quilt-loader" -> "Quilt";
                case "com.cleanroommc:cleanroom" -> "Cleanroom";
                case "com.mumfrey:liteloader" -> "LiteLoader";
                case "optifine:OptiFine", "optifine:optifine" -> "OptiFine";
                default -> "";
            };
            if (!component.isEmpty()) result.putIfAbsent(component, coordinate[2]);
        }
        if (result.containsKey("Fabric") || result.containsKey("Legacy Fabric") || result.containsKey("Forge")) {
            var mods = installer.gameDirectory(instance, isolated).resolve("mods");
            for (var path : optiModFiles(mods)) {
                String fine = OptiFabricInstaller.fineVersion(path.getFileName().toString(), version.gameVersion());
                if (!fine.isEmpty() && OptiFabricInstaller.isFineMod(path)) result.putIfAbsent("OptiFine", fine);
                if (!OptiFabricInstaller.bridgeVersion(path).isEmpty()) result.putIfAbsent("OptiFabric", fileHash(path, "SHA-1"));
            }
        }
        return Map.copyOf(result);
    }

    /** Publish a new standalone instance without renaming or rewriting an installed base or loader. */
    public static Instance publishNew(VanillaInstaller destination, String name, VanillaInstaller staged,
                                      Instance candidate, boolean isolated) throws IOException, InterruptedException {
        String error = installNameValidator(destination).apply(name);
        if (!error.isEmpty()) throw new IOException(error);
        var target = destination.instance(name);
        safeDirectory(target.directory().getParent());
        var version = staged.launchVersion(candidate);
        var prepared = new Instance(name, Files.createTempDirectory(staged.root(), "ready-"));
        var profile = standalone(version, target);
        // A standalone download already has a complete library list, including other platforms.
        if (candidate.equals(version.client()) && !version.metadata().has("inheritsFrom")) {
            var original = readJson(versionJson(candidate));
            if (original.has("libraries") && !original.has("patches")) profile.add("libraries", original.get("libraries"));
        }
        Files.copy(clientJar(version.client()), clientJar(prepared));
        publishVersion(prepared, profile);
        copyTree(staged.root().resolve("libraries"), destination.root().resolve("libraries"));
        var shared = new LinkedHashMap<Path, String>();
        for (Path mods : List.of(candidate.directory().resolve("mods"), staged.root().resolve("mods"))) {
            if (!Files.isDirectory(mods, NOFOLLOW_LINKS)) continue;
            if (isolated) {
                copyTree(mods, prepared.directory().resolve("mods"));
            } else {
                try (var files = Files.list(mods)) {
                    for (var file : files.toList()) {
                        if (Files.isRegularFile(file, NOFOLLOW_LINKS)) shared.put(file, fileHash(file, "SHA-1"));
                    }
                }
            }
        }
        if (Thread.interrupted()) throw new InterruptedException();
        publishOptiMods(staged.root(), destination.root().resolve("mods"), false, shared, Map.of(), () -> {
            if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException();
            // No REPLACE_EXISTING: another installation may have won the race.
            Files.move(prepared.directory(), target.directory());
        });
        return target;
    }

    public static void replaceCore(VanillaInstaller destination, Instance target, VanillaInstaller staged,
                                   Instance candidate, boolean isolated) throws IOException {
        var directory = checkedDirectory(destination, target);
        var version = staged.launchVersion(candidate);
        var profile = standalone(version, target);
        for (String libraryDir : List.of("libraries", "assets")) {
            copyTree(staged.root().resolve(libraryDir), destination.root().resolve(libraryDir));
        }
        var source = candidate.directory().resolve("mods");
        var mods = destination.gameDirectory(target, isolated).resolve("mods");
        var selection = new LinkedHashMap<>(recordedOptiMods(profile, source));
        if (profile.get("pclntOptiMods") instanceof JsonObject records && records.size() != selection.size()) {
            throw new IOException("暂存的 OptiFine 或 OptiFabric 文件缺失或校验失败");
        }
        var oldProfile = readJson(versionJson(target));
        var prior = recordedOptiMods(oldProfile, mods);
        if (!prior.isEmpty() && selection.keySet().stream().noneMatch(file -> optiModKind(file) == 2)
                && profile.get("pclntOptiMods") instanceof JsonObject records
                && version.gameVersion().equals(destination.launchVersion(target).gameVersion())) {
            // PCL-CE leaves the already installed bridge in place when no replacement was chosen.
            for (var file : prior.entrySet()) {
                if (optiModKind(file.getKey()) != 2) continue;
                records.addProperty(file.getKey().getFileName().toString(), file.getValue());
                selection.put(file.getKey(), file.getValue());
            }
        }
        if (Files.isDirectory(source, NOFOLLOW_LINKS)) {
            try (var files = Files.list(source)) {
                for (var file : files.toList()) {
                    if (selection.containsKey(file)) continue;
                    if (!prior.isEmpty() && optiModKind(file) != 0) {
                        selection.put(file, fileHash(file, "SHA-1"));
                        continue;
                    }
                    if (Files.isDirectory(file, NOFOLLOW_LINKS)) copyTree(file, mods.resolve(file.getFileName()));
                    else if (Files.isRegularFile(file, NOFOLLOW_LINKS)) copyFile(file, safeDirectory(mods).resolve(file.getFileName()));
                }
            }
        }
        publishOptiMods(directory, mods, isolated, selection, isolated ? prior : Map.of(),
                () -> publishCore(directory, target, profile, clientJar(version.client())));
    }

    static void publishFabricWithOptiFine(VanillaInstaller installer, Instance target, JsonObject profile,
                                         boolean isolated, List<Path> files) throws IOException {
        var directory = safeDirectory(target.directory());
        var mods = installer.gameDirectory(target, isolated).resolve("mods");
        var prior = isolated && Files.isRegularFile(versionJson(target), NOFOLLOW_LINKS)
                ? recordedOptiMods(readJson(versionJson(target)), mods) : Map.<Path, String>of();
        var selection = new LinkedHashMap<Path, String>();
        var records = new JsonObject();
        for (var file : files) {
            var sha1 = fileHash(file, "SHA-1");
            selection.put(file, sha1);
            records.addProperty(file.getFileName().toString(), sha1);
        }
        profile.add("pclntOptiMods", records);
        publishOptiMods(directory, mods, isolated, selection, prior, () -> publishVersion(target, profile));
    }

    private static Map<Path, String> recordedOptiMods(JsonObject profile, Path mods) throws IOException {
        if (!(profile.get("pclntOptiMods") instanceof JsonObject records)) return Map.of();
        var result = new LinkedHashMap<Path, String>();
        for (var entry : records.entrySet()) {
            var path = mods.resolve(fileName(entry.getKey()));
            String digest = entry.getValue().getAsString();
            if (Files.isRegularFile(path, NOFOLLOW_LINKS) && digest.matches("[a-f0-9]{40}")
                    && optiModKind(path) != 0 && digest.equals(fileHash(path, "SHA-1"))) result.put(path, digest);
        }
        return result;
    }

    private static void publishOptiMods(Path directory, Path mods, boolean isolated,
                                        Map<Path, String> selection, Map<Path, String> prior, Publish publish) throws IOException {
        if (selection.isEmpty() && prior.isEmpty()) { publish.run(); return; }
        var writes = new LinkedHashMap<Path, Path>();
        prior.keySet().forEach(path -> writes.put(path, null));
        var installed = optiModFiles(mods);
        for (var file : selection.keySet()) {
            var target = mods.resolve(file.getFileName());
            int kind = optiModKind(file);
            for (var previous : installed) {
                if (optiModKind(previous) != kind) continue;
                if (previous.equals(target) && Files.mismatch(previous, file) == -1) continue;
                if (!isolated) throw new IOException("共享 mods 文件夹已有冲突的模组：" + previous.getFileName());
                writes.put(previous, null);
            }
            if (Files.isRegularFile(target, NOFOLLOW_LINKS) && Files.mismatch(target, file) == -1) writes.remove(target);
            else if (Files.exists(target, NOFOLLOW_LINKS) && !writes.containsKey(target)) {
                throw new IOException("mods 文件夹已有同名文件：" + target.getFileName());
            } else writes.put(target, file);
        }
        if (writes.isEmpty()) { publish.run(); return; }
        safeDirectory(mods);
        var backups = Files.createTempDirectory(safeDirectory(directory.resolve("PCLInstallBackups")), "mods-");
        var applied = new ArrayList<Path>();
        try {
            for (var write : writes.entrySet()) {
                var target = write.getKey();
                if (Files.isRegularFile(target, NOFOLLOW_LINKS)) Files.copy(target, backups.resolve(target.getFileName()));
                if (write.getValue() == null) Files.deleteIfExists(target);
                else copyFile(write.getValue(), target);
                applied.add(target);
            }
            publish.run();
        } catch (IOException | RuntimeException failure) {
            for (var target : applied.reversed()) {
                var backup = backups.resolve(target.getFileName());
                try {
                    if (Files.isRegularFile(backup)) copyFile(backup, target);
                    else Files.deleteIfExists(target);
                } catch (IOException rollback) { failure.addSuppressed(rollback); }
            }
            throw failure;
        }
    }

    @FunctionalInterface private interface Publish { void run() throws IOException; }

    private static List<Path> optiModFiles(Path mods) throws IOException {
        if (!Files.isDirectory(mods, NOFOLLOW_LINKS)) return List.of();
        try (var files = Files.list(mods)) {
            return files.filter(file -> file.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".jar"))
                    .filter(file -> optiModKind(file) != 0).sorted().toList();
        }
    }

    private static int optiModKind(Path path) {
        if (!OptiFabricInstaller.fineVersion(path.getFileName().toString(), "").isEmpty()
                && OptiFabricInstaller.isFineMod(path)) return 1;
        return OptiFabricInstaller.bridgeVersion(path).isEmpty() ? 0 : 2;
    }

    private static JsonObject standalone(LaunchVersion version, Instance target) {
        var profile = version.metadata().deepCopy();
        profile.remove("inheritsFrom");
        profile.remove("jar");
        profile.addProperty("id", target.id());
        profile.addProperty("clientVersion", version.gameVersion());
        var downloads = version.clientMetadata().getAsJsonObject("downloads");
        if (downloads != null) profile.add("downloads", downloads.deepCopy());
        return profile;
    }

    private static void publishCore(Path directory, Instance target, JsonObject profile, Path sourceJar) throws IOException {
        var backups = safeDirectory(directory.resolve("PCLInstallBackups"));
        var backup = Files.createTempDirectory(backups, "core-");
        var json = versionJson(target);
        var jar = clientJar(target);
        Files.copy(json, backup.resolve(json.getFileName()), NOFOLLOW_LINKS);
        var original = backup.resolve(jar.getFileName());
        boolean hadJar = Files.isRegularFile(jar, NOFOLLOW_LINKS);
        if (hadJar) Files.copy(jar, original);
        boolean replaced = false;
        try {
            copyFile(sourceJar, jar);
            replaced = true;
            publishVersion(target, profile);
        } catch (IOException failure) {
            if (replaced) {
                try { if (hadJar) copyFile(original, jar); else Files.deleteIfExists(jar); }
                catch (IOException rollback) { failure.addSuppressed(rollback); }
            }
            throw failure;
        }
    }

    public static void patch(VanillaInstaller installer, Instance target, Path patch) throws IOException {
        var directory = checkedDirectory(installer, target);
        var version = installer.launchVersion(target);
        var profile = standalone(version, target);
        if (profile.getAsJsonObject("downloads") != null) profile.getAsJsonObject("downloads").remove("client");
        profile.addProperty("pclntPatchedCore", true);
        var pending = Files.createTempFile(directory, ".pcl-core-", ".jar");
        try {
            rewriteArchive(clientJar(version.client()), patch, pending);
            publishCore(directory, target, profile, pending);
        } finally { Files.deleteIfExists(pending); }
    }

    private static void rewriteArchive(Path source, Path patch, Path pending) throws IOException {
        try (var base = new ZipFile(source.toFile()); var overlay = new ZipFile(patch.toFile())) {
            boolean zip = !patch.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".jar");
            var entries = new LinkedHashMap<String, ZipEntry>();
            var additions = new LinkedHashMap<String, ZipEntry>();
            base.stream().filter(entry -> !entry.isDirectory()).forEach(entry -> entries.put(entry.getName(), entry));
            for (var entry : overlay.stream().filter(item -> !item.isDirectory()).toList()) {
                String name = entry.getName();
                if (zip) {
                    int prefix = name.indexOf("MINECRAFT-JAR/");
                    if (prefix < 0) continue;
                    name = name.substring(prefix + "MINECRAFT-JAR/".length());
                }
                if (name.isBlank() || name.startsWith("/") || name.contains("\\") || Arrays.asList(name.split("/")).contains("..")) {
                    throw new IOException("补丁中的文件路径无效");
                }
                additions.put(name, entry);
            }
            if (additions.isEmpty()) throw new IOException("补丁没有可合并的游戏核心文件");
            try (var output = new ZipOutputStream(Files.newOutputStream(pending))) {
                for (var item : entries.entrySet()) if (!additions.containsKey(item.getKey())) writeEntry(output, base, item);
                for (var item : additions.entrySet()) writeEntry(output, overlay, item);
            }
        }
    }

    private static void writeEntry(ZipOutputStream output, ZipFile input, Map.Entry<String, ZipEntry> entry) throws IOException {
        String name = entry.getKey().toUpperCase(Locale.ROOT);
        if (name.startsWith("META-INF/") && (name.endsWith(".SF") || name.endsWith(".RSA")
                || name.endsWith(".DSA") || name.endsWith(".EC") || name.startsWith("META-INF/SIG-"))) return;
        output.putNextEntry(new ZipEntry(entry.getKey()));
        try (var content = input.getInputStream(entry.getValue())) { content.transferTo(output); }
        output.closeEntry();
    }

    private static void copyTree(Path source, Path destination) throws IOException {
        if (!Files.isDirectory(source, NOFOLLOW_LINKS)) return;
        try (var paths = Files.walk(source)) {
            for (var from : paths.toList()) {
                var to = destination.resolve(source.relativize(from));
                if (Files.isDirectory(from, NOFOLLOW_LINKS)) safeDirectory(to);
                else if (Files.isRegularFile(from, NOFOLLOW_LINKS) && (!Files.isRegularFile(to, NOFOLLOW_LINKS)
                        || Files.mismatch(from, to) != -1)) copyFile(from, to);
            }
        }
    }

    private static Path safeDirectory(Path directory) throws IOException {
        Files.createDirectories(directory);
        if (!Files.isDirectory(directory, NOFOLLOW_LINKS)) throw new IOException("目录不是普通文件夹：" + directory);
        return directory;
    }

    private static void copyFile(Path source, Path target) throws IOException {
        if (!Files.isRegularFile(source, NOFOLLOW_LINKS) || Files.isSymbolicLink(target)) throw new IOException("无效的核心文件：" + target);
        var staged = Files.createTempFile(target.getParent(), ".pcl-core-", ".part");
        try {
            Files.copy(source, staged, StandardCopyOption.REPLACE_EXISTING);
            replace(staged, target);
        } finally { Files.deleteIfExists(staged); }
    }
}
