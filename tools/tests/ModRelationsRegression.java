package io.pclnt.minecraft;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

public final class ModRelationsRegression {
    public static void main(String[] args) throws Exception {
        var work = Files.createTempDirectory(Path.of("target"), "mod-relations-").toAbsolutePath();
        var mods = LocalMods.folder(work, true);
        var platform = new ModRelations.Runtime(List.of("Fabric", "Quilt", "NeoForge"),
                Map.of("minecraft", "1.20.1", "fabricloader", "0.17.2", "neoforge", "21.1.0"));
        Map<String, byte[]> nested = new LinkedHashMap<>();
        nested.put("fabric.mod.json", utf8("""
                {"id":"provider","name":"Provider","version":"1.2.0","provides":["provider_alias"],
                 "depends":{"minecraft":"~1.20.0"},"jars":[{"file":"nested/inner.jar"}]}
                """));
        nested.put("nested/inner.jar", zip(Map.of("quilt.mod.json", utf8("""
                {"schema_version":1,"quilt_loader":{"id":"inner_jar","version":"1.1","metadata":{"name":"Inner"},
                "provides":[{"id":"inner_lib","version":"2.0.0"}],"depends":[{"id":"provider_alias","versions":"^1.0"}]}}
                """))));
        Files.write(mods.resolve("support.jar"), zip(Map.of(
                "fabric.mod.json", utf8("""
                        {"id":"bundle","name":"Bundle","version":"2.0","depends":{"inner_lib":">=2.0"},
                         "jars":[{"file":"nested/provider.jar"},{"file":"../outside.jar"},{"file":"missing.jar"}]}
                        """),
                "nested/provider.jar", zip(nested))));
        fabric(mods.resolve("client.jar"), """
                {"id":"client","name":"Client","version":"1.0",
                "depends":{"provider_alias":">=1 <2","missing_dependency":"*","disabled_only":"*","wrong_version":">=2","fabricloader":"*"},
                "recommends":{"optional_missing":"*"},"breaks":{"incompatible_mod":"[1.0,2.0)"}}
                """);
        fabric(mods.resolve("transitive.jar"), """
                {"id":"dependent","name":"Dependent","version":"1.0","depends":{"client":"*"}}
                """);
        fabric(mods.resolve("untouched.jar"), """
                {"id":"optional_mod","name":"Optional","version":"1.0","suggests":{"client":"*"}}
                """);
        fabric(mods.resolve("incompatible.jar"), """
                {"id":"incompatible_mod","version":"1.2"}
                """);
        fabric(mods.resolve("alternate.jar.disabled"), """
                {"id":"alternate","version":"1.5","provides":["provider_alias","disabled_only"]}
                """);
        fabric(mods.resolve("mismatch.jar"), """
                {"id":"wrong_version","version":"1.0"}
                """);
        var graph = ModRelations.scan(work, platform);
        var byName = graph.hosts().stream().collect(java.util.stream.Collectors.toMap(host -> host.archive().fileName(), host -> host));
        var support = byName.get("support.jar");
        var client = byName.get("client.jar");
        check(support.root().children().size() == 1 && support.root().children().getFirst().children().size() == 1
                && support.root().children().getFirst().children().getFirst().name().equals("Inner"),
                "Nested Quilt metadata: " + graph.warnings());
        check(dependency(support, "inner_lib") == ModRelations.Status.BUNDLED, "Bundled provider");
        check(dependency(client, "provider_alias") == ModRelations.Status.INSTALLED, "Fabric provider alias");
        check(dependency(client, "disabled_only") == ModRelations.Status.DISABLED, "Disabled dependency");
        check(dependency(client, "wrong_version") == ModRelations.Status.VERSION_MISMATCH, "Version mismatch");
        check(dependency(client, "missing_dependency") == ModRelations.Status.MISSING, "Missing dependency");
        check(graph.warnings().size() == 2 && graph.conflicts().size() == 1 && graph.conflicts().getFirst().hard(),
                "Invalid nested entries and hard conflicts");
        check(graph.affectedBy(List.of(support.archive())).stream().map(LocalMods.Archive::fileName).toList()
                .equals(List.of("client.jar", "transitive.jar")), "Transitive affected set");
        Files.move(mods.resolve("alternate.jar.disabled"), mods.resolve("alternate.jar"));
        check(ModRelations.scan(work, platform).affectedBy(List.of(support.archive())).isEmpty(), "An active alternative provider must protect dependents");
        Files.move(mods.resolve("alternate.jar"), mods.resolve("alternate.jar.disabled"));

        var result = LocalMods.removeWithDependents(work, List.of(support.archive()), graph.affectedBy(List.of(support.archive())), true, true);
        check(result.changed() == 3 && result.failures().isEmpty() && Files.isRegularFile(mods.resolve("untouched.jar"))
                && Files.notExists(mods.resolve("support.jar")) && Files.notExists(mods.resolve("client.jar.disabled")),
                "Cascade first disables dependents and then removes the selected set");

        forgeJars(mods, work, platform);
        fabricVersionSelection(mods, work, platform);
        check(ModVersionConstraint.accepts("(,1.0],[1.2,2.0)", "1.5", "Forge")
                && !ModVersionConstraint.accepts("[1.2,2.0)", "2.0", "Forge")
                && ModVersionConstraint.accepts("1.2.x || ^0.4.2", "0.4.9", "Quilt")
                && !ModVersionConstraint.accepts("^0.4.2", "0.5.0", "Fabric")
                && ModVersionConstraint.compareSemantic("1.0-beta.10+build", "1.0-beta.2") > 0, "Constraint dialects");
        System.out.println("Nested Fabric/Quilt/NeoForge metadata, dependency ranges, conflicts, fallback providers and cascaded removal passed");
    }

    private static void forgeJars(Path mods, Path work, ModRelations.Runtime platform) throws Exception {
        for (String version : List.of("1.0", "2.0")) {
            String parent = "host_" + version.charAt(0);
            Files.write(mods.resolve(parent + ".jar"), zip(Map.of(
                    "META-INF/neoforge.mods.toml", utf8("[[mods]]\nmodId='" + parent + "'\nversion='1.0'\n"),
                    "META-INF/jarjar/metadata.json", utf8("""
                            {"jars":[{"identifier":{"group":"fixtures","artifact":"lib"},
                             "version":{"range":"[1.0,3.0)","artifactVersion":"%s"},"path":"nested/lib.jar"}]}
                            """.formatted(version)),
                    "nested/lib.jar", zip(Map.of("META-INF/neoforge.mods.toml", utf8("""
                            [[mods]]
                            modId = "forge_lib"
                            version = "%s"
                            displayName = "Forge Library"
                            [[dependencies.forge_lib]]
                            modId = "minecraft"
                            type = "required"
                            versionRange = "[1.20,1.21)"
                            side = "CLIENT"
                            """.formatted(version)))))));
        }
        var graph = ModRelations.scan(work, platform);
        var old = graph.hosts().stream().filter(host -> host.archive().fileName().equals("host_1.jar")).findFirst().orElseThrow();
        var latest = graph.hosts().stream().filter(host -> host.archive().fileName().equals("host_2.jar")).findFirst().orElseThrow();
        check(old.root().children().size() == 1 && old.loadable().size() == 1 && latest.loadable().size() == 2,
                "Forge JarJar should keep the highest common compatible version");
        check(dependency(latest, "minecraft") == ModRelations.Status.INSTALLED, "NeoForge needs to parse and honor dependencies");
    }

    private static ModRelations.Status dependency(ModRelations.Host host, String id) {
        return host.dependencies().stream().filter(dependency -> dependency.declaration().id().equals(id)).findFirst().orElseThrow().status();
    }

    private static void fabricVersionSelection(Path mods, Path work, ModRelations.Runtime platform) throws Exception {
        for (String version : List.of("1.0", "2.0")) {
            String id = "fabric_host_" + version.charAt(0);
            Files.write(mods.resolve(id + ".jar"), zip(Map.of(
                    "fabric.mod.json", utf8("""
                            {"id":"%s","version":"1","jars":[{"file":"lib.jar"}]}
                            """.formatted(id)),
                    "lib.jar", zip(Map.of("fabric.mod.json", utf8("""
                            {"id":"test_library","name":"Shared Library","version":"%s"}
                            """.formatted(version)))))));
        }
        fabric(mods.resolve("range_consumer.jar"), """
                {"id":"range_consumer","version":"1.0","depends":{"test_library":"<2"}}
                """);
        var graph = ModRelations.scan(work, platform);
        var current = graph.hosts().stream().filter(host -> host.archive().fileName().equals("fabric_host_1.jar")).findFirst().orElseThrow();
        var higher = graph.hosts().stream().filter(host -> host.archive().fileName().equals("fabric_host_2.jar")).findFirst().orElseThrow();
        var consumer = graph.hosts().stream().filter(host -> host.archive().fileName().equals("range_consumer.jar")).findFirst().orElseThrow();
        check(current.loadable().size() == 2 && higher.loadable().size() == 1
                && dependency(consumer, "test_library") == ModRelations.Status.INSTALLED,
                "Top-level dependencies should constrain which Fabric jar-in-jar version is selected");
    }

    private static byte[] utf8(String value) { return value.getBytes(StandardCharsets.UTF_8); }

    private static void fabric(Path target, String metadata) throws Exception {
        Files.write(target, zip(Map.of("fabric.mod.json", utf8(metadata))));
    }

    private static byte[] zip(Map<String, byte[]> entries) throws Exception {
        var output = new ByteArrayOutputStream();
        try (var archive = new ZipOutputStream(output)) {
            for (var item : entries.entrySet()) {
                archive.putNextEntry(new ZipEntry(item.getKey()));
                archive.write(item.getValue());
                archive.closeEntry();
            }
        }
        return output.toByteArray();
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
