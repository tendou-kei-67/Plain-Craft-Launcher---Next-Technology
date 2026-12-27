package io.pclnt.minecraft;

import com.google.gson.*;
import java.io.IOException;
import java.net.URI;
import java.nio.file.*;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.jar.*;
import java.util.zip.ZipFile;
import javax.tools.ToolProvider;

/** Offline metadata, client-repair and actual JVM launch coverage for inherited instances. */
public final class VersionInheritanceRegression {
    static Path work, root;
    static VanillaInstaller installer;
    static VanillaInstaller.Instance base, middle, leaf;
    static JsonObject baseJson, middleJson, leafJson;
    static Path clientClasses;

    static void check(boolean value, String message) { if (!value) throw new AssertionError(message); }
    static JsonObject json(String text) { return JsonParser.parseString(text).getAsJsonObject(); }
    static String sha(Path path) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-1").digest(Files.readAllBytes(path)));
    }
    public static void main(String[] args) throws Exception {
        work = Files.createTempDirectory(Path.of("target"), "version-inheritance-").toAbsolutePath();
        root = Files.createDirectory(work.resolve("game"));
        Path indexes = Files.createDirectories(root.resolve("assets/indexes"));
        Files.writeString(indexes.resolve("fixture-base.json"), "{\"objects\":{}}");
        Files.writeString(indexes.resolve("fixture-leaf.json"), "{\"objects\":{}}");
        try (var http = new RegressionHttpClient() {}) {
            installer = new VanillaInstaller(http, root);
            base = installer.instance("base-renamed");
            middle = installer.instance("middle");
            leaf = installer.instance("leaf");
            clientClasses = compile("client", "base", true);
            jar(clientClasses, VanillaInstaller.clientJar(base), "base");
            library("fixture:parent:1", "parent");
            library("fixture:middle:1", "middle");
            library("fixture:leaf:1", "leaf");
            for (String coordinate : List.of("fixture:common:1", "fixture:common:2", "fixture:common:3", "net.fabricmc:fabric-loader:0.16.0"))
                emptyJar(root.resolve("libraries").resolve(VanillaInstaller.mavenPath(coordinate)));
            baseJson = json("""
                {"id":"1.20.1","type":"release","mainClass":"probe.ClientMain","assets":"fixture-base",
                 "javaVersion":{"majorVersion":8,"component":"base-runtime"},
                 "arguments":{"jvm":["-DfromBase=base","-cp","${classpath}"],
                    "game":["--source","base","--uuid","${auth_uuid}",
                      {"rules":[{"action":"allow","features":{"is_quick_play_singleplayer":true}}],"value":["--quickPlaySingleplayer","${quickPlaySingleplayer}"]}]},
                 "libraries":[{"name":"fixture:parent:1"},{"name":"fixture:common:1"}]}
                """);
            baseJson.add("downloads", downloads(VanillaInstaller.clientJar(base), "base"));
            middleJson = json("""
                {"id":"middle","inheritsFrom":"base-renamed","type":"snapshot",
                 "arguments":{"jvm":["-DfromMiddle=middle"],"game":["--middle","yes"]},
                 "libraries":[{"name":"fixture:middle:1"},{"name":"fixture:common:2"}]}
                """);
            leafJson = json("""
                {"id":"leaf","inheritsFrom":"middle","assets":"fixture-leaf","javaVersion":{"majorVersion":21},
                 "arguments":{"jvm":["-DfromLeaf=leaf"],"game":["--leaf","yes"]},
                 "libraries":[{"name":"fixture:leaf:1"},{"name":"fixture:common:3"},{"name":"net.fabricmc:fabric-loader:0.16.0"}]}
                """);
            publish();
            var resolved = installer.launchVersion(leaf);
            check(resolved.client().equals(base), "Wrong inherited client JAR");
            check(resolved.gameVersion().equals("1.20.1"), "Game version confused with renamed parent folder");
            var metadata = resolved.metadata();
            check(metadata.getAsJsonObject("javaVersion").get("majorVersion").getAsInt() == 21, "Child Java requirement lost");
            check(VanillaInstaller.string(metadata.getAsJsonObject("javaVersion"), "component").equals("base-runtime"), "Nested parent field lost");
            check(VanillaInstaller.string(metadata, "type").equals("snapshot") && VanillaInstaller.string(metadata, "assets").equals("fixture-leaf"), "Scalar merge precedence");
            var libraries = VanillaInstaller.array(metadata, "libraries").asList().stream().map(JsonElement::getAsJsonObject)
                    .map(lib -> VanillaInstaller.string(lib,"name")).toList();
            check(libraries.getFirst().equals("fixture:leaf:1") && libraries.indexOf("fixture:middle:1") < libraries.indexOf("fixture:parent:1"), "Child classpath precedence");
            check(libraries.contains("fixture:common:3") && !libraries.contains("fixture:common:1") && !libraries.contains("fixture:common:2"), "Overridden library versions retained");
            check(installer.installed().contains(leaf), "Multilevel instance hidden from version selection");
            var launch = new GameLaunch(installer);
            check(launch.supportsQuickPlay(leaf), "Inherited conditional Quick Play argument lost");
            String modern = run(leaf);
            check(modern.contains("MARKER=leaf") && modern.contains("BASE=base MID=middle LEAF=leaf"), modern);
            check(modern.contains("--source base") && modern.contains("--middle yes --leaf yes"), modern);
            installer.repair(leaf, (done, total) -> {});
            check(installer.describe(leaf).gameVersion().equals("1.20.1"), "Describe lost canonical game version");
            var file = new CommunityResources.File("file", "mod.jar", URI.create("https://fixture.invalid/mod.jar"), 1, "0".repeat(40),
                    List.of("1.20.1"), List.of("fabric"), CommunityResources.ReleaseType.RELEASE, "1", List.of(), Instant.EPOCH);
            check(ResourceDestination.suggestedFolder(installer, leaf, CommunityResources.Kind.MOD, file, ignored -> true)
                    .equals(leaf.directory().resolve("mods")), "Compatible destination omitted inherited instance");
            Path pack = work.resolve("nested.mrpack");
            new ModpackExport(installer).write(leaf, "Nested", "1", Set.of(), pack);
            try (var zip = new ZipFile(pack.toFile())) {
                var index = JsonParser.parseString(new String(zip.getInputStream(zip.getEntry("modrinth.index.json")).readAllBytes(), java.nio.charset.StandardCharsets.UTF_8)).getAsJsonObject();
                check(index.getAsJsonObject("dependencies").get("minecraft").getAsString().equals("1.20.1"), "Export used a parent folder name as Minecraft version");
            }
            splitNativeLibraries();
            explicitJar();
            malformedChains();
            legacyArguments();
            exportLoaderProfiles();
            renamedVersions();
            hmclPatches();
            optiTweakerOrdering();
            windowModes();
            javaLauncherMode();
        }
        System.out.println("Multilevel metadata, child classpath/JVM arguments, explicit client JAR and repair, canonical version destinations/export, cycles and legacy launch passed");
    }

    static void splitNativeLibraries() throws Exception {
        // 1.15.2 declares the same coordinate twice with downloads.artifact in both entries.
        String name = "fixture:common:1";
        String classifier = "natives-" + VanillaInstaller.platform();
        String nativePath = VanillaInstaller.mavenPath(name + ":" + classifier);
        emptyJar(root.resolve("libraries").resolve(nativePath));
        var artifact = json("{\"name\":\"fixture:common:1\",\"downloads\":{\"artifact\":{}}}");
        artifact.getAsJsonObject("downloads").getAsJsonObject("artifact")
                .addProperty("path", VanillaInstaller.mavenPath(name));
        var nativeEntry = artifact.deepCopy();
        var natives = new JsonObject();
        natives.addProperty(VanillaInstaller.platform(), classifier);
        nativeEntry.add("natives", natives);
        var classifiers = new JsonObject();
        var archive = new JsonObject();
        archive.addProperty("path", nativePath);
        classifiers.add(classifier, archive);
        nativeEntry.getAsJsonObject("downloads").add("classifiers", classifiers);
        for (boolean nativeFirst : List.of(false, true)) {
            var instance = installer.instance("split-native-" + nativeFirst);
            var profile = new JsonObject();
            profile.addProperty("id", instance.id());
            profile.addProperty("inheritsFrom", base.id());
            var libs = new JsonArray();
            libs.add(nativeFirst ? nativeEntry : artifact);
            libs.add(nativeFirst ? artifact : nativeEntry);
            profile.add("libraries", libs);
            VanillaInstaller.publishVersion(instance, profile);
            var merged = installer.launchVersion(instance).metadata().getAsJsonArray("libraries").asList().stream()
                    .map(JsonElement::getAsJsonObject).filter(lib -> name.equals(VanillaInstaller.string(lib, "name"))).toList();
            check(merged.size() == 1 && merged.getFirst().getAsJsonObject("downloads").has("artifact")
                    && archive.equals(VanillaInstaller.nativeDownload(merged.getFirst())), "Lost split native: " + merged);
            run(instance);
            check(Files.isRegularFile(instance.directory().resolve("natives/fixture.txt")), "Native was not extracted");
        }
        System.out.println("Split Java/native libraries in both orders and real extraction passed");
    }

    static void explicitJar() throws Exception {
        var alternate = installer.instance("alternate-client");
        jar(clientClasses, VanillaInstaller.clientJar(alternate), "alternate");
        var alternateJson = baseJson.deepCopy();
        alternateJson.add("downloads", downloads(VanillaInstaller.clientJar(alternate), "alternate"));
        VanillaInstaller.publishVersion(alternate, alternateJson);
        leafJson.addProperty("jar", alternate.id());
        VanillaInstaller.publishVersion(leaf, leafJson);
        var resolved = installer.launchVersion(leaf);
        check(resolved.client().equals(alternate) && resolved.gameVersion().equals("1.20.1"), "Explicit JAR changed game version");
        check(VanillaInstaller.string(resolved.clientMetadata().getAsJsonObject("downloads").getAsJsonObject("client"), "sha1")
                .equals(sha(VanillaInstaller.clientJar(alternate))), "Repair inherited the wrong client checksum");
        installer.repair(leaf, (done,total) -> {});
        check(run(leaf).contains("CLIENT=alternate"), "Explicit client JAR not launched");
        jar(clientClasses, VanillaInstaller.clientJar(leaf), "current-fallback");
        leafJson.addProperty("jar", "missing-client");
        VanillaInstaller.publishVersion(leaf, leafJson);
        check(installer.launchVersion(leaf).client().equals(leaf), "Missing explicit client JSON did not fall back to current instance");
        String before = sha(VanillaInstaller.clientJar(leaf));
        installer.repair(leaf, (done,total) -> {});
        check(before.equals(sha(VanillaInstaller.clientJar(leaf))), "Repair replaced a custom client without download metadata");
        leafJson.remove("jar");
        Files.delete(VanillaInstaller.clientJar(leaf));
        VanillaInstaller.publishVersion(leaf, leafJson);
    }

    static void malformedChains() throws Exception {
        var first = installer.instance("cycle-a");
        var second = installer.instance("cycle-b");
        VanillaInstaller.publishVersion(first, json("{\"id\":\"cycle-a\",\"inheritsFrom\":\"cycle-b\"}"));
        VanillaInstaller.publishVersion(second, json("{\"id\":\"cycle-b\",\"inheritsFrom\":\"cycle-a\"}"));
        emptyJar(VanillaInstaller.clientJar(first));
        try { installer.launchVersion(first); throw new AssertionError("Cycle accepted"); }
        catch (IOException expected) { check(expected.getMessage().contains("循环继承"), expected.toString()); }
        check(!installer.installed().contains(first), "Cyclic instance offered as launchable");
        var missing = installer.instance("missing-parent");
        VanillaInstaller.publishVersion(missing, json("{\"id\":\"missing-parent\",\"inheritsFrom\":\"uninstalled\"}"));
        try { installer.launchVersion(missing); throw new AssertionError("Missing parent accepted"); }
        catch (IOException expected) { check(expected.getMessage().contains("uninstalled"), expected.toString()); }
        var unsafe = installer.instance("unsafe-parent");
        VanillaInstaller.publishVersion(unsafe, json("{\"id\":\"unsafe-parent\",\"inheritsFrom\":\"../outside\"}"));
        try { installer.launchVersion(unsafe); throw new AssertionError("Path traversal accepted"); }
        catch (IOException expected) { }
        var self = installer.instance("self");
        var standalone = baseJson.deepCopy();
        standalone.addProperty("id", "self"); standalone.addProperty("inheritsFrom", "self");
        VanillaInstaller.publishVersion(self, standalone);
        jar(clientClasses, VanillaInstaller.clientJar(self), "self");
        check(installer.launchVersion(self).client().equals(self) && installer.installed().contains(self), "PCL self-reference fallback changed");
    }

    static void legacyArguments() throws Exception {
        leafJson.addProperty("minecraftArguments", "--legacy ${version_name} --uuid ${auth_uuid}");
        VanillaInstaller.publishVersion(leaf, leafJson);
        check(new GameLaunch(installer).supportsQuickPlay(leaf), "Inherited modern argument section was discarded");
        String legacy = run(leaf);
        check(legacy.contains("MARKER=leaf") && legacy.contains("--legacy leaf --uuid ") && legacy.contains("--source base")
                && legacy.contains("BASE=base MID=middle LEAF=leaf"), legacy);
        leafJson.remove("minecraftArguments");
        VanillaInstaller.publishVersion(leaf, leafJson);
    }

    static void exportLoaderProfiles() throws Exception {
        String[][] cases = {
            {"1.6.2", "net.minecraftforge:minecraftforge:9.10.1.871", "Forge", "forge", "9.10.1.871"},
            {"1.7.10", "net.minecraftforge:forge:1.7.10-10.13.4.1614-1.7.10", "Forge", "forge", "10.13.4.1614"},
            {"1.20.1", "net.neoforged:forge:1.20.1-47.1.106", "NeoForge", "neoforge", "47.1.106"},
            {"1.21.1", "net.neoforged:neoforge:21.1.10-beta", "NeoForge", "neoforge", "21.1.10-beta"}
        };
        for (int i = 0; i < cases.length; i++) {
            var item = cases[i];
            var instance = installer.instance("loader-export-" + i);
            var metadata = json("{\"id\":\"" + item[0] + "\",\"libraries\":[{\"name\":\"" + item[1] + "\"}]}");
            VanillaInstaller.publishVersion(instance, metadata);
            jar(clientClasses, VanillaInstaller.clientJar(instance), "loader-export");
            check(installer.describe(instance).loaders().equals(List.of(item[2])), "Loader coordinates not classified " + item[1]);
            var download = new CommunityResources.File("file", "mod.jar", URI.create("https://fixture.invalid/mod.jar"), 1,
                    "0".repeat(40), List.of(item[0]), List.of(item[3]), CommunityResources.ReleaseType.RELEASE, "1", List.of(), Instant.EPOCH);
            check(ResourceDestination.suggestedFolder(installer, instance, CommunityResources.Kind.MOD, download, ignored -> true)
                    .equals(instance.directory().resolve("mods")), "Old loader not offered as a compatible destination " + item[1]);
            Path output = work.resolve("loader-" + i + ".mrpack");
            new ModpackExport(installer).write(instance, "Loader", "1", Set.of(), output);
            try (var zip = new ZipFile(output.toFile())) {
                var index = JsonParser.parseString(new String(zip.getInputStream(zip.getEntry("modrinth.index.json")).readAllBytes(),
                        java.nio.charset.StandardCharsets.UTF_8)).getAsJsonObject();
                check(index.getAsJsonObject("dependencies").get(item[3]).getAsString().equals(item[4]), "Wrong exported loader version " + item[1]);
            }
        }
    }

    static void renamedVersions() throws Exception {
        var instance = installer.instance("renamed-modern");
        var metadata = json("{\"id\":\"renamed-modern\",\"libraries\":[]}");
        VanillaInstaller.publishVersion(instance, metadata);
        jar(clientClasses, VanillaInstaller.clientJar(instance), "embedded:1.20.1");
        check(installer.describe(instance).gameVersion().equals("1.20.1"), "Embedded client version lost after renaming");
        var forge = installer.instance("renamed-forge");
        VanillaInstaller.publishVersion(forge, json("{\"id\":\"renamed-forge\",\"libraries\":[{\"name\":\"net.minecraftforge:forge:1.7.10-10.13.4.1614-1.7.10\"}]}"));
        emptyJar(VanillaInstaller.clientJar(forge));
        check(installer.describe(forge).gameVersion().equals("1.7.10"), "Forge coordinate game version lost after renaming");
        var flag = installer.instance("renamed-fml");
        VanillaInstaller.publishVersion(flag, json("{\"id\":\"renamed-fml\",\"arguments\":{\"game\":[\"--fml.mcVersion\",\"1.20.4\"]}}"));
        emptyJar(VanillaInstaller.clientJar(flag));
        check(installer.describe(flag).gameVersion().equals("1.20.4"), "FML game version argument ignored");
        metadata.addProperty("clientVersion", "1.21.1");
        VanillaInstaller.publishVersion(instance, metadata);
        check(installer.describe(instance).gameVersion().equals("1.21.1"), "Explicit clientVersion did not take precedence");
    }

    static void hmclPatches() throws Exception {
        var instance = installer.instance("hmcl-renamed");
        jar(clientClasses, VanillaInstaller.clientJar(instance), "hmcl-own");
        var game = baseJson.deepCopy();
        game.addProperty("id", "game"); game.addProperty("version", "1.20.1"); game.addProperty("priority", 0);
        game.add("downloads", downloads(VanillaInstaller.clientJar(instance), "hmcl"));
        var loader = middleJson.deepCopy();
        loader.addProperty("id", "fabric"); loader.addProperty("version", "0.16.0"); loader.addProperty("priority", 100);
        loader.addProperty("inheritsFrom", "missing-patch-parent");
        var custom = leafJson.deepCopy();
        custom.addProperty("id", "custom"); custom.addProperty("version", "patch-version"); custom.addProperty("priority", "200");
        custom.addProperty("jar", "base-renamed");
        var patches = new JsonArray();
        patches.add(custom); patches.add(json("{\"mainClass\":\"ignored.NoId\",\"priority\":999}")); patches.add(game); patches.add(loader);
        var outer = json("{\"id\":\"ignored-outer-id\",\"inheritsFrom\":\"missing-outer-parent\",\"mainClass\":\"ignored.Outer\"}");
        outer.add("patches", patches);
        VanillaInstaller.publishVersion(instance, outer);
        String original = Files.readString(VanillaInstaller.versionJson(instance));
        var resolved = installer.launchVersion(instance);
        check(resolved.client().equals(instance), "HMCL did not use its own client JAR");
        check(resolved.gameVersion().equals("1.20.1"), "Game-patch version replaced by a loader patch version");
        check(VanillaInstaller.string(resolved.metadata(), "id").equals(instance.id()) && !resolved.metadata().has("inheritsFrom"), "HMCL instance id or inheritance normalization");
        check(installer.installed().contains(instance), "HMCL instance hidden from version selection");
        String log = run(instance);
        check(log.contains("CLIENT=hmcl-own") && log.contains("MARKER=leaf"), log);
        check(log.contains("BASE=base MID=middle LEAF=leaf") && log.contains("--middle yes --leaf yes"), log);
        installer.repair(instance, (done,total) -> {});
        check(Files.readString(VanillaInstaller.versionJson(instance)).equals(original), "HMCL source configuration was rewritten");
        Path pack = work.resolve("hmcl-export.mrpack");
        new ModpackExport(installer).write(instance, "HMCL", "1", Set.of(), pack);
        try (var zip = new ZipFile(pack.toFile())) {
            var index = JsonParser.parseString(new String(zip.getInputStream(zip.getEntry("modrinth.index.json")).readAllBytes(),
                    java.nio.charset.StandardCharsets.UTF_8)).getAsJsonObject();
            check(index.getAsJsonObject("dependencies").get("minecraft").getAsString().equals("1.20.1")
                    && index.getAsJsonObject("dependencies").get("fabric-loader").getAsString().equals("0.16.0"), "HMCL export dependencies");
        }
        var standard = installer.instance("standard-with-patches");
        var standardJson = baseJson.deepCopy();
        standardJson.addProperty("id", standard.id()); standardJson.addProperty("time", "2026-11-01T00:00:00Z");
        standardJson.add("patches", patches.deepCopy());
        VanillaInstaller.publishVersion(standard, standardJson);
        jar(clientClasses, VanillaInstaller.clientJar(standard), "standard");
        var ordinary = installer.launchVersion(standard);
        check(ordinary.metadata().has("patches") && !ordinary.metadata().has("clientVersion")
                && VanillaInstaller.string(ordinary.metadata(),"assets").equals("fixture-base"), "Ordinary time-bearing JSON incorrectly normalized");
        var empty = installer.instance("empty-patches");
        VanillaInstaller.publishVersion(empty, json("{\"patches\":[{\"priority\":100}]}"));
        emptyJar(VanillaInstaller.clientJar(empty));
        try { installer.launchVersion(empty); throw new AssertionError("Empty patches accepted"); }
        catch (IOException expected) { }
        check(!installer.installed().contains(empty), "Invalid patches offered as launchable");
        System.out.println("HMCL priority merge, game version, own client JAR, real JVM launch, repair, export and ordinary-JSON detection passed");
    }

    static void optiTweakerOrdering() throws Exception {
        var libraries = leafJson.getAsJsonArray("libraries").deepCopy();
        var arguments = leafJson.getAsJsonObject("arguments").deepCopy();
        for (String name : List.of("optifine:OptiFine:1.20.1_HD_U_I6","net.minecraftforge:forge:1.20.1-47.4.0")) {
            var library = new JsonObject(); library.addProperty("name",name); libraries.add(library);
            emptyJar(root.resolve("libraries").resolve(VanillaInstaller.mavenPath(name)));
        }
        var game = arguments.getAsJsonArray("game");
        for (String value : List.of("--tweakClass","optifine.OptiFineTweaker","--tweakClass","com.mumfrey.liteloader.launch.LiteLoaderTweaker")) game.add(value);
        var modified = leafJson.deepCopy(); modified.add("libraries",libraries); modified.add("arguments",arguments);
        VanillaInstaller.publishVersion(leaf,modified);
        String log = run(leaf);
        String command = log.lines().filter(line -> line.contains("--tweakClass")).findFirst().orElseThrow();
        check(!command.contains("optifine.OptiFineTweaker") && command.endsWith("--tweakClass optifine.OptiFineForgeTweaker")
                && command.indexOf("com.mumfrey.liteloader.launch.LiteLoaderTweaker") < command.indexOf("optifine.OptiFineForgeTweaker"),command);
        VanillaInstaller.publishVersion(leaf,leafJson);
    }

    static void publish() throws IOException {
        VanillaInstaller.publishVersion(base, baseJson);
        VanillaInstaller.publishVersion(middle, middleJson);
        VanillaInstaller.publishVersion(leaf, leafJson);
    }

    static void windowModes() throws Exception {
        Path settings = leaf.directory().resolve("options.txt");
        String original = "lang:zh_cn\r\nfullscreen:true\r\nlastServer:测试服务器\r\n";
        Files.writeString(settings, original);
        String defaults = run(leaf);
        check(Files.readString(settings).equals(original) && !defaults.contains("--fullscreen"), "Default window mode changed options");
        String custom = run(leaf, probeOptions(3, 88, 720));
        check(custom.contains("--width 100 --height 720"), "Custom dimensions were not applied: " + custom);
        check(Files.readString(settings).equals(original.replace("fullscreen:true", "fullscreen:false")), "Windowed mode changed other settings");
        String fullscreen = run(leaf, probeOptions(0, 854, 480));
        check(fullscreen.contains("--fullscreen") && Files.readString(settings).equals(original), "Fullscreen was not restored");
        if (VanillaInstaller.platform().equals("windows")) {
            String maximized = run(leaf, probeOptions(4, 2560, 1440));
            check(maximized.contains("--width 854 --height 480") && Files.readString(settings).contains("fullscreen:false"),
                    "Native maximize should start with the reference resolution in windowed mode");
        }
        var rootless = leaf.directory().resolve("config/yosbr/options.txt");
        Files.createDirectories(rootless.getParent());
        Files.move(settings, rootless);
        run(leaf, probeOptions(0, 854, 480));
        check(!Files.exists(settings) && Files.readString(rootless).equals(original), "YOSBR options did not receive fullscreen setting");
        System.out.println("Window modes, custom minimum, fullscreen options and YOSBR template passed");
    }

    static String run(VanillaInstaller.Instance instance) throws Exception {
        return run(instance, probeOptions(1, 854, 480));
    }

    static void javaLauncherMode() throws Exception {
        if (!VanillaInstaller.platform().equals("windows")) return;
        Path java = Path.of(System.getProperty("java.home"), "bin", "java.exe");
        boolean hasJavaw = Files.isRegularFile(java.resolveSibling("javaw.exe"));
        String alternate = hasJavaw ? "javaw.exe" : "java.exe";
        var standard = probeOptions(1, 854, 480);
        var console = new LaunchOptions(1, 1, 4, java.toString(), "", "", 1, 854, 480,
                0, false, true, List.of(), "", "PCL-NT", 1, 1, true);
        check(run(leaf, standard).contains("EXECUTABLE=" + alternate), "Default Windows launcher binary");
        check(run(leaf, console).contains("EXECUTABLE=java.exe"), "Console Java selection did not take effect");
        var launcher = new GameLaunch(installer);
        var player = PlayerProfile.fromLegacyName("LaunchTest");
        Path script = work.resolve("launcher-executable.bat");
        launcher.exportScript(leaf, player, null, null, null, standard, script);
        check(Files.readString(script).contains("\\bin\\" + alternate + "\""), "Export ignored the default Java executable");
        launcher.exportScript(leaf, player, null, null, null, console, script);
        check(Files.readString(script).contains("\\bin\\java.exe\""), "Export ignored the Java console preference");
        Path standalone = Files.createDirectory(work.resolve("standalone-java")).resolve("java.exe");
        Files.createFile(standalone);
        check(GameLaunch.gameExecutable(standalone, false).equals(standalone), "Missing javaw sibling broke standalone Java");
        System.out.println("Windows runtime choice, log capture, script export and javaw fallback passed");
    }

    static LaunchOptions probeOptions(int windowMode, int width, int height) {
        String java = Path.of(System.getProperty("java.home"), "bin", System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java").toString();
        return new LaunchOptions(1, 1, 4, java, "", "", windowMode, width, height);
    }

    static String run(VanillaInstaller.Instance instance, LaunchOptions options) throws Exception {
        var process = new GameLaunch(installer).offline(instance, "InheritedTest", options);
        try {
            if (!process.waitFor(12, TimeUnit.SECONDS)) throw new AssertionError("Probe JVM did not exit");
            String log = Files.readString(instance.directory().resolve("logs/pcl-nt-launch.log"));
            check(process.exitValue() == 0, log);
            return log;
        } finally { if (process.isAlive()) process.destroyForcibly(); }
    }
    static JsonObject downloads(Path path, String name) throws Exception {
        var client = new JsonObject();
        client.addProperty("url", "https://fixture.invalid/" + name + ".jar");
        client.addProperty("sha1", sha(path)); client.addProperty("size", Files.size(path));
        var downloads = new JsonObject(); downloads.add("client", client); return downloads;
    }
    static void library(String coordinate, String marker) throws Exception {
        jar(compile(marker, marker, false), root.resolve("libraries").resolve(VanillaInstaller.mavenPath(coordinate)), marker);
    }
    static Path compile(String folder, String marker, boolean client) throws IOException {
        Path dir = Files.createDirectories(work.resolve("classes-" + folder));
        Path source = Files.createDirectories(work.resolve("sources-" + folder).resolve("probe"));
        Path identity = source.resolve("Marker.java");
        Files.writeString(identity, "package probe; public class Marker { public static String value(){return \"" + marker + "\";} }");
        var files = new ArrayList<String>(List.of("-encoding", "UTF-8", "-d", dir.toString(), identity.toString()));
        if (client) {
            Path main = source.resolve("ClientMain.java");
            Files.writeString(main, """
                package probe;
                public class ClientMain {
                    public static void main(String[] args) throws Exception {
                        System.out.println("MARKER=" + Marker.value());
                        System.out.println("CLIENT=" + new String(ClientMain.class.getResourceAsStream("/client-tag.txt").readAllBytes()));
                        System.out.println("BASE=" + System.getProperty("fromBase") + " MID=" + System.getProperty("fromMiddle") + " LEAF=" + System.getProperty("fromLeaf"));
                        var executable = ProcessHandle.current().info().command().orElse("");
                        if (!executable.isBlank()) System.out.println("EXECUTABLE=" + java.nio.file.Path.of(executable).getFileName());
                        System.out.println(String.join(" ", args));
                    }
                }
                """);
            files.add(main.toString());
        }
        check(ToolProvider.getSystemJavaCompiler().run(null, null, null, files.toArray(String[]::new)) == 0, "Probe compilation failed");
        return dir;
    }
    static void jar(Path classes, Path jar, String tag) throws IOException {
        Files.createDirectories(jar.getParent());
        try (var zip = new JarOutputStream(Files.newOutputStream(jar)); var files = Files.walk(classes)) {
            for (var path : files.filter(Files::isRegularFile).toList()) {
                zip.putNextEntry(new JarEntry(classes.relativize(path).toString().replace('\\','/')));
                Files.copy(path, zip); zip.closeEntry();
            }
            if (Files.isRegularFile(classes.resolve("probe/ClientMain.class"))) {
                zip.putNextEntry(new JarEntry("client-tag.txt"));
                zip.write(tag.getBytes(java.nio.charset.StandardCharsets.UTF_8)); zip.closeEntry();
                if (tag.startsWith("embedded:")) {
                    zip.putNextEntry(new JarEntry("version.json"));
                    zip.write(("{\"name\":\"" + tag.substring(9) + "\"}").getBytes(java.nio.charset.StandardCharsets.UTF_8));
                    zip.closeEntry();
                }
            }
        }
    }
    static void emptyJar(Path path) throws IOException {
        Files.createDirectories(path.getParent());
        try (var zip = new JarOutputStream(Files.newOutputStream(path))) {
            zip.putNextEntry(new JarEntry("fixture.txt")); zip.write(1); zip.closeEntry();
        }
    }
}
