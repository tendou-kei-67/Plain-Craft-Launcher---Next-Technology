package io.pclnt.minecraft;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

public final class LocalModsRegression {
    public static void main(String[] args) throws Exception {
        var game = Files.createTempDirectory(Path.of("target"), "local-mods-").toAbsolutePath();
        var mods = LocalMods.folder(game, true);
        zip(mods.resolve("fabric.jar"), Map.of("fabric.mod.json", """
                {"id":"fabric_jar","version":"1.2","name":"Fabric Fixture"}
                """));
        zip(mods.resolve("quilt.jar.old"), Map.of("quilt.mod.json", """
                {"quilt_loader":{"id":"quilt_jar","version":"2.2","metadata":{"name":"Quilt Fixture"}}}
                """));
        zip(mods.resolve("forge.jar"), Map.of("META-INF/mods.toml", """
                [[mods]]
                modId = 'forge_jar'
                displayName = "Forge Fixture #1"
                version = '${file.jarVersion}'
                [[mods]]
                modId = 'second'
                displayName = 'Second Component'
                """, "META-INF/MANIFEST.MF", "Manifest-Version: 1.0\r\nImplementation-Version: 3.2\r\n\r\n"));
        zip(mods.resolve("neoforge.jar"), Map.of("META-INF/neoforge.mods.toml", """
                [[mods]]
                modId = "neo"
                displayName = "NeoForge Fixture"
                version = "4.2"
                """));
        zip(mods.resolve("legacy.zip"), Map.of("mcmod.info", """
                {"modList":[{"modid":"legacy","version":"5.2","name":"Legacy Fixture"}]}
                """));
        zip(mods.resolve("lite.litemod"), Map.of("litemod.json", "{\"name\":\"Lite Fixture\",\"version\":\"6.2\"}"));
        Files.writeString(mods.resolve("broken.jar"), "unreadable ZIP");
        var entries = LocalMods.scan(game).stream().collect(Collectors.toMap(LocalMods.Archive::fileName, entry -> entry));
        check(entries.size() == 7 && entries.get("broken.jar").state() == LocalMods.State.UNAVAILABLE, "Invalid archive state");
        check(entries.get("fabric.jar").name().equals("Fabric Fixture") && entries.get("quilt.jar.old").name().equals("Quilt Fixture")
                && entries.get("quilt.jar.old").state() == LocalMods.State.DISABLED, "Fabric or Quilt metadata");
        check(entries.get("forge.jar").ids().equals(List.of("forge_jar", "second")) && entries.get("forge.jar").version().equals("3.2")
                && entries.get("neoforge.jar").version().equals("4.2"), "Forge or NeoForge metadata");
        check(entries.get("legacy.zip").ids().equals(List.of("legacy")) && entries.get("lite.litemod").version().equals("6.2"),
                "Legacy metadata");
        check(LocalMods.setEnabled(game, List.of(entries.get("quilt.jar.old")), true).changed() == 1
                && Files.isRegularFile(mods.resolve("quilt.jar")), "Could not enable legacy .old file");
        Files.createFile(mods.resolve("forge.jar.disabled"));
        var disabled = LocalMods.setEnabled(game, List.of(entries.get("forge.jar"), entries.get("fabric.jar")), false);
        check(disabled.changed() == 1 && disabled.failures().size() == 1
                && Files.isRegularFile(mods.resolve("fabric.jar.disabled")) && Files.isRegularFile(mods.resolve("forge.jar")),
                "Batch did not preserve the conflicting archive");
        Files.writeString(mods.resolve("neoforge.jar"), "externally replaced");
        check(LocalMods.setEnabled(game, List.of(entries.get("neoforge.jar")), false).failures().size() == 1,
                "Batch modified a stale archive");
        Path source = game.resolve("import.jar");
        zip(source, Map.of("fabric.mod.json", "{\"id\":\"imported\",\"name\":\"=1+1\"}"));
        check(LocalMods.install(game, List.of(source)).changed() == 1 && LocalMods.install(game, List.of(source)).changed() == 0,
                "Installer overwrote an existing mod");
        Path export = game.resolve("mods.csv");
        LocalMods.export(LocalMods.scan(game), export, true);
        check(Files.readString(export).contains("\"'=1+1\""), "CSV should retain names safely");
        packAndShader(game);
        System.out.println("Local mod metadata, batch enable/disable, collision handling, stale files and CSV export passed");
    }

    private static void packAndShader(Path game) throws Exception {
        var resourceKind = CommunityResources.Kind.RESOURCEPACK;
        var shaderKind = CommunityResources.Kind.SHADER;
        var packs = LocalMods.folder(game, resourceKind, true);
        var shaders = LocalMods.folder(game, shaderKind, true);
        var unpacked = Files.createDirectory(packs.resolve("unpacked"));
        Files.writeString(unpacked.resolve("pack.mcmeta"), """
                {"pack":{"name":"测试资源包","description":{"text":"测试","extra":[{"text":"内容"}]},"pack_format":46}}
                """);
        Files.write(unpacked.resolve("pack.png"), new byte[]{5, 6, 7});
        Files.createDirectories(unpacked.resolve("assets/example"));
        Files.writeString(unpacked.resolve("assets/example/test.txt"), "fixture");
        var path = shaders.resolve("fixture.zip");
        zip(path, Map.of("pack.mcmeta", "{\"pack\":{\"name\":\"Fixture Shader\",\"description\":\"Example\"}}",
                "shaders/shaders.properties", "screen=fixture"));
        var pack = LocalMods.scan(game, resourceKind).getFirst();
        var shader = LocalMods.scan(game, shaderKind).getFirst();
        check(pack.unpacked() && pack.name().equals("测试资源包") && pack.description().equals("测试内容")
                && java.util.Arrays.equals(LocalMods.icon(pack), new byte[]{5, 6, 7}), "Unpacked resource metadata and icon");
        check(shader.name().equals("Fixture Shader") && shader.description().equals("Example") && !shader.unpacked(),
                "Shader metadata should be used instead of archive name");
        check(LocalMods.remove(game, resourceKind, List.of(shader), true).failures().size() == 1 && Files.exists(path),
                "A resource action must be scoped to its folder");
        check(LocalMods.remove(game, resourceKind, List.of(pack), true).changed() == 1 && Files.notExists(unpacked),
                "Permanently deleting an unpacked resource should remove its contents");
    }

    private static void zip(Path file, Map<String, String> entries) throws Exception {
        try (var archive = new ZipOutputStream(Files.newOutputStream(file))) {
            for (var entry : entries.entrySet()) {
                archive.putNextEntry(new ZipEntry(entry.getKey()));
                archive.write(entry.getValue().getBytes(StandardCharsets.UTF_8));
                archive.closeEntry();
            }
        }
    }

    private static void check(boolean valid, String message) {
        if (!valid) throw new AssertionError(message);
    }
}
