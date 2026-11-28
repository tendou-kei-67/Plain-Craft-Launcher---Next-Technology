package io.pclnt.minecraft;

import java.io.DataOutputStream;
import java.io.IOException;
import java.net.http.HttpClient;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.zip.GZIPOutputStream;

public final class InstanceExtraResourcesRegression {
    public static void main(String[] args) throws Exception {
        var game = Files.createTempDirectory(Path.of("target"), "instance-extra-resources-").toAbsolutePath();
        servers(game);
        schematics(game);
        launch(game);
        System.out.println("servers.dat add/edit/remove, stale edit protection, four schematic formats and legacy/modern launch arguments passed");
    }

    private static void servers(Path game) throws Exception {
        var empty = InstanceServers.read(game);
        check(empty.servers().isEmpty(), "Missing server list was not empty");
        var list = empty.add("Create Test", "[::1]:25566");
        check(list.servers().getFirst().address().equals("[::1]:25566"), "IPv6 address lost its port");
        try {
            empty.add("Stale", "localhost");
            throw new AssertionError("A stale snapshot overwrote a new list");
        } catch (IOException expected) {}
        Path file = game.resolve("servers.dat");
        try (var nbt = new DataOutputStream(new GZIPOutputStream(Files.newOutputStream(file)))) {
            compound(nbt, "");
            nbt.writeByte(9); nbt.writeUTF("servers"); nbt.writeByte(10); nbt.writeInt(1);
            string(nbt, "name", "Original");
            string(nbt, "ip", "localhost");
            string(nbt, "icon", "saved icon");
            nbt.writeByte(1); nbt.writeUTF("acceptTextures"); nbt.writeByte(1);
            nbt.writeByte(0);
            integer(nbt, "futureRootTag", 42);
            nbt.writeByte(0);
        }
        var edited = InstanceServers.read(game).edit(0, "Updated", "127.0.0.1:25567");
        check(edited.servers().equals(List.of(new InstanceServers.Server("Updated", "127.0.0.1:25567", "saved icon"))),
                "Edit discarded another server field");
        var document = JavaNbt.read(file, 32_000);
        var tag = document.root().child("servers").compounds(document.bytes(), 3).getFirst();
        check(tag.byteInt(ByteBuffer.wrap(document.bytes()), "acceptTextures") == 1
                && document.root().integer(ByteBuffer.wrap(document.bytes()), "futureRootTag") == 42
                && document.compression() == JavaNbt.Compression.GZIP, "NBT tags or compression changed");
        check(edited.add("Second", "localhost").remove(0).servers().stream().map(InstanceServers.Server::name)
                .toList().equals(List.of("Second")), "Remove did not persist to the server list");
    }

    private static void schematics(Path game) throws Exception {
        check(!InstanceSchematics.list(game, null, false).exists(), "Missing schematics directory was treated as installed");
        var folder = Files.createDirectories(game.resolve("schematics/Test"));
        try (var nbt = schematic(folder.resolve("a.litematic"))) {
            compound(nbt, "");
            integer(nbt, "Version", 6);
            compound(nbt, "Metadata");
            string(nbt, "Name", "Litematic Fixture");
            string(nbt, "Author", "Fixture Author");
            compound(nbt, "EnclosingSize");
            integer(nbt, "x", 3); integer(nbt, "y", 4); integer(nbt, "z", 5);
            nbt.writeByte(0);
            integer(nbt, "TotalBlocks", 9);
            nbt.writeByte(0); nbt.writeByte(0);
        }
        try (var nbt = schematic(folder.resolve("b.schem"))) {
            compound(nbt, ""); compound(nbt, "Schematic");
            integer(nbt, "Version", 3);
            dims(nbt);
            nbt.writeByte(0); nbt.writeByte(0);
        }
        try (var nbt = schematic(folder.resolve("c.schematic"))) {
            compound(nbt, ""); dims(nbt); nbt.writeByte(0);
        }
        try (var nbt = schematic(folder.resolve("d.nbt"))) {
            compound(nbt, ""); integer(nbt, "DataVersion", 3465);
            nbt.writeByte(9); nbt.writeUTF("size"); nbt.writeByte(3); nbt.writeInt(3);
            nbt.writeInt(3); nbt.writeInt(4); nbt.writeInt(5);
            nbt.writeByte(9); nbt.writeUTF("blocks"); nbt.writeByte(10); nbt.writeInt(1); nbt.writeByte(0);
            nbt.writeByte(0);
        }
        check(InstanceSchematics.list(game, null, false).entries().size() == 1, "Root list should show the folder");
        var entries = InstanceSchematics.list(game, null, true).entries().stream().filter(item -> !item.folder()).toList();
        check(entries.size() == 4, "Recursive search did not include all schematic formats");
        for (var entry : entries) {
            Map<String, String> metadata = InstanceSchematics.details(game, entry);
            check("3 × 4 × 5".equals(metadata.get("包围盒尺寸")) && "60".equals(metadata.get("总体积")),
                    "Could not read dimensions from " + entry.name());
        }
        var targetFolder = Files.createDirectory(folder.resolve("Imported"));
        var source = folder.resolve("b.schem");
        check(InstanceSchematics.install(game, targetFolder, List.of(source)).isEmpty(), "Subfolder import failed");
        check(InstanceSchematics.install(game, targetFolder, List.of(source)).size() == 1
                && Files.mismatch(source, targetFolder.resolve(source.getFileName())) == -1, "Import overwrote a collision");
        var imported = InstanceSchematics.list(game, folder, true).entries().stream()
                .filter(entry -> entry.path().equals(targetFolder)).findFirst().orElseThrow();
        check(imported.path().toRealPath().startsWith(game.toRealPath().resolve("schematics")), "Invalid deletion fixture");
        check(InstanceSchematics.remove(game, List.of(imported), true).isEmpty() && !Files.exists(targetFolder)
                && Files.isRegularFile(source), "Recursive deletion crossed the selected subfolder");
        try {
            InstanceSchematics.list(game, game, true);
            throw new AssertionError("Scanned outside schematics directory");
        } catch (IOException expected) {}
    }

    private static void launch(Path game) throws Exception {
        try (var http = HttpClient.newHttpClient()) {
            var service = new GameLaunch(new VanillaInstaller(http, game));
            for (boolean modern : List.of(true, false)) {
                String id = modern ? "ServerModern" : "ServerLegacy";
                Path directory = Files.createDirectories(game.resolve("versions").resolve(id));
                var instance = new VanillaInstaller.Instance(id, directory);
                Files.writeString(directory.resolve(id + ".json"), """
                        {"id":"%s","type":"release","mainClass":"io.pclnt.minecraft.InstanceExtraResourcesRegression$Arguments",
                         "libraries":[],"javaVersion":{"majorVersion":21}%s}
                        """.formatted(modern ? "1.20.1" : "1.8.8", modern ? """
                            ,"arguments":{"game":[{"rules":[{"action":"allow","features":{"is_quick_play_multiplayer":true}}],
                             "value":["--quickPlayMultiplayer","${quickPlayMultiplayer}"]}]}
                            """ : ""));
                String className = "io/pclnt/minecraft/InstanceExtraResourcesRegression$Arguments.class";
                try (var zip = new JarOutputStream(Files.newOutputStream(directory.resolve(id + ".jar")));
                     var input = InstanceExtraResourcesRegression.class.getClassLoader().getResourceAsStream(className)) {
                    zip.putNextEntry(new JarEntry(className));
                    input.transferTo(zip);
                    zip.closeEntry();
                }
                String address = "[::1]:25566";
                Process process = service.offline(instance, "ServerFixture", GameLaunch.offlineUuid("ServerFixture"),
                        LaunchOptions.DEFAULT, null, address);
                try {
                    check(process.waitFor(12, TimeUnit.SECONDS) && process.exitValue() == 0, "Fixture game could not start");
                    String arguments = Files.readString(directory.resolve("logs/pcl-nt-launch.log"));
                    check(arguments.contains(modern ? "--quickPlayMultiplayer|[::1]:25566" : "--server|::1|--port|25566"),
                            "Unexpected auto-join arguments: " + arguments);
                } finally {
                    if (process.isAlive()) process.destroyForcibly();
                }
            }
        }
    }

    public static final class Arguments {
        public static void main(String[] args) { System.out.println(String.join("|", args)); }
    }

    private static DataOutputStream schematic(Path path) throws IOException {
        return new DataOutputStream(new GZIPOutputStream(Files.newOutputStream(path)));
    }

    private static void compound(DataOutputStream nbt, String name) throws IOException {
        nbt.writeByte(10); nbt.writeUTF(name);
    }

    private static void integer(DataOutputStream nbt, String name, int value) throws IOException {
        nbt.writeByte(3); nbt.writeUTF(name); nbt.writeInt(value);
    }

    private static void string(DataOutputStream nbt, String name, String value) throws IOException {
        nbt.writeByte(8); nbt.writeUTF(name); nbt.writeUTF(value);
    }

    private static void dims(DataOutputStream nbt) throws IOException {
        nbt.writeByte(2); nbt.writeUTF("Width"); nbt.writeShort(3);
        nbt.writeByte(2); nbt.writeUTF("Height"); nbt.writeShort(4);
        nbt.writeByte(2); nbt.writeUTF("Length"); nbt.writeShort(5);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
