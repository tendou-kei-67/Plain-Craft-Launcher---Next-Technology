package io.pclnt.minecraft;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.jar.Manifest;
import java.util.zip.ZipFile;
import org.tomlj.Toml;

import static io.pclnt.minecraft.ModRelations.*;

/** Reads loader declarations without loading classes or extracting entries to paths supplied by an archive. */
final class ModRelationReader {
    private static final List<String> DESCRIPTORS = List.of("fabric.mod.json", "quilt.mod.json",
            "META-INF/neoforge.mods.toml", "META-INF/mods.toml", "mcmod.info", "litemod.json");
    private static final List<String> LOADERS = List.of("Fabric", "Quilt", "NeoForge", "Forge", "Forge", "LiteLoader");
    private static final int MAX_DEPTH = 5, MAX_NODES = 512;
    private static final long MAX_ENTRY_BYTES = 256L * 1024 * 1024, MAX_HOST_BYTES = 512L * 1024 * 1024;
    private long scanBytesRemaining = 2L * 1024 * 1024 * 1024;
    private int warningsOmitted;
    private final List<String> warnings = new ArrayList<>();
    private final List<String> preferredLoaders;

    private record JarSpec(String path, String identifier, String range, String version) {}
    private static final class Budget {
        int nodes = MAX_NODES;
        long bytes = MAX_HOST_BYTES;
    }

    ModRelationReader(List<String> preferredLoaders) {
        this.preferredLoaders = preferredLoaders;
    }

    List<String> warnings() {
        if (warningsOmitted == 0) return List.copyOf(warnings);
        var result = new ArrayList<>(warnings);
        result.add("另有 " + warningsOmitted + " 条读取警告。");
        return List.copyOf(result);
    }

    private void warn(String qualified, String reason) {
        if (warnings.size() < 60) warnings.add(qualified + " · " + reason);
        else warningsOmitted++;
    }

    Node read(LocalMods.Archive host) throws InterruptedException {
        String name = host.fileName();
        try {
            LocalMods.attributes(host.path(), host);
            try (var archive = new ZipFile(host.path().toFile())) {
                return read(archive, name, host.name(), null, 0, new Budget());
            }
        } catch (IOException | RuntimeException invalid) {
            warn(name, "无法读取模组声明");
            return new Node(host.name(), "", name, host.version(), "", "", "", "", List.of(), List.of(), List.of());
        }
    }

    private Node read(ZipFile archive, String qualified, String fallback, JarSpec spec, int depth, Budget budget)
            throws IOException, InterruptedException {
        if (Thread.interrupted()) throw new InterruptedException();
        int type = descriptor(archive);
        String loader = type < 0 ? "" : LOADERS.get(type);
        var provides = new LinkedHashMap<String, String>();
        var declarations = new ArrayList<Declaration>();
        var components = List.<LocalMods.Component>of();
        if (type >= 0) {
            String descriptor = DESCRIPTORS.get(type);
            try {
                String source = LocalMods.entry(archive, descriptor);
                if (descriptor.endsWith(".toml")) {
                    components = LocalMods.toml(archive, source);
                    forgeDeclarations(source, declarations, loader);
                } else {
                    components = LocalMods.json(source, descriptor);
                    jsonDeclarations(JsonParser.parseString(source), type, provides, declarations, loader);
                }
            } catch (IOException | RuntimeException invalid) {
                warn(qualified, "模组元数据无效");
            }
        }
        for (var component : components) {
            if (!component.id().isBlank()) provides.put(component.id(), component.version());
        }
        var primary = components.isEmpty() ? null : components.getFirst();
        String name = primary == null ? fallback : primary.name();
        String version = primary == null ? "" : primary.version();
        if (version.isBlank() && spec != null) version = spec.version();
        var children = new ArrayList<Node>();
        var entries = declaredJars(archive, qualified);
        if (!entries.isEmpty() && depth >= MAX_DEPTH) warn(qualified, "内嵌层级超过扫描上限");
        if (depth < MAX_DEPTH) {
            for (var child : entries) {
                if (budget.nodes <= 0 || budget.bytes <= 0 || scanBytesRemaining <= 0) {
                    warn(qualified, "内嵌文件数量或总大小超过扫描上限");
                    break;
                }
                var nested = readNested(archive, child, qualified, depth, budget);
                if (nested != null) children.add(nested);
            }
        }
        String resolvedVersion = version;
        return new Node(name, primary == null ? "" : primary.id().toLowerCase(Locale.ROOT), qualified, version, loader,
                spec == null ? "" : spec.identifier(),
                spec == null ? "" : spec.range(), spec == null ? "" : spec.version(),
                provides.entrySet().stream().map(entry -> new Provided(entry.getKey(),
                        entry.getValue().isBlank() ? resolvedVersion : entry.getValue())).toList(),
                List.copyOf(declarations), List.copyOf(children));
    }

    private int descriptor(ZipFile archive) {
        for (String preferred : preferredLoaders) {
            for (int index = 0; index < DESCRIPTORS.size(); index++) {
                if (LOADERS.get(index).equals(preferred) && archive.getEntry(DESCRIPTORS.get(index)) != null) return index;
            }
        }
        for (int index = 0; index < DESCRIPTORS.size(); index++) {
            if (archive.getEntry(DESCRIPTORS.get(index)) != null) return index;
        }
        return -1;
    }

    private List<JarSpec> declaredJars(ZipFile archive, String qualified) {
        var jars = new LinkedHashMap<String, JarSpec>();
        String path = "fabric.mod.json";
        try {
            for (var item : array(readJson(archive, path), "jars")) {
                addJar(jars, new JarSpec(field(object(item), "file"), "", "", ""));
            }
        } catch (IOException | RuntimeException invalid) {
            warn(qualified, "Fabric 内嵌清单无效");
        }
        try {
            var quilt = object(readJson(archive, "quilt.mod.json").get("quilt_loader"));
            for (var item : array(quilt, "jars")) {
                addJar(jars, new JarSpec(item.isJsonPrimitive() ? item.getAsString() : field(object(item), "file"), "", "", ""));
            }
        } catch (IOException | RuntimeException invalid) {
            warn(qualified, "Quilt 内嵌清单无效");
        }
        try {
            for (var item : array(readJson(archive, "META-INF/jarjar/metadata.json"), "jars")) {
                var entry = object(item);
                var id = object(entry.get("identifier"));
                String group = field(id, "group"), artifact = field(id, "artifact");
                var version = object(entry.get("version"));
                addJar(jars, new JarSpec(field(entry, "path"), group.isBlank() || artifact.isBlank() ? "" : group + ":" + artifact,
                        field(version, "range"), field(version, "artifactVersion")));
            }
        } catch (IOException | RuntimeException invalid) {
            warn(qualified, "Forge / NeoForge 内嵌清单无效");
        }
        try {
            String contents = LocalMods.entry(archive, "META-INF/MANIFEST.MF");
            if (contents != null) {
                var manifest = new Manifest(new ByteArrayInputStream(contents.getBytes(StandardCharsets.UTF_8)));
                String embedded = manifest.getMainAttributes().getValue("Embedded-Dependencies-Mod");
                if (embedded != null) addJar(jars, new JarSpec(embedded.strip(), "", "", ""));
            }
        } catch (IOException | RuntimeException invalid) {
            warn(qualified, "Manifest 内嵌声明无效");
        }
        return List.copyOf(jars.values());
    }

    private static void addJar(Map<String, JarSpec> jars, JarSpec spec) {
        if (!spec.path().isBlank() && (!jars.containsKey(spec.path()) || !spec.identifier().isBlank())) jars.put(spec.path(), spec);
    }

    private Node readNested(ZipFile parent, JarSpec spec, String qualified, int depth, Budget budget) throws InterruptedException {
        String name = qualified + "!/" + spec.path();
        if (Thread.interrupted()) throw new InterruptedException();
        if (spec.path().indexOf('\\') >= 0 || spec.path().indexOf(':') >= 0 || spec.path().startsWith("/")
                || List.of(spec.path().split("/", -1)).stream().anyMatch(part -> part.isEmpty() || part.equals("..") || part.equals("."))) {
            warn(name, "内嵌路径无效");
            return null;
        }
        var entry = parent.getEntry(spec.path());
        if (entry == null || entry.isDirectory()) {
            warn(name, "找不到声明的内嵌文件");
            return null;
        }
        long limit = Math.min(MAX_ENTRY_BYTES, Math.min(budget.bytes, scanBytesRemaining));
        if (entry.getSize() < 0 || entry.getSize() > limit) {
            warn(name, "内嵌文件超过扫描大小限制");
            return null;
        }
        budget.nodes--;
        Path temporary = null;
        try {
            temporary = Files.createTempFile("pcl-nt-nested-mod-", ".jar");
            try (var input = parent.getInputStream(entry); var output = Files.newOutputStream(temporary)) {
                byte[] buffer = new byte[64 * 1024];
                for (int bytes; (bytes = input.read(buffer)) != -1;) {
                    if (Thread.interrupted()) throw new InterruptedException();
                    limit -= bytes;
                    budget.bytes -= bytes;
                    scanBytesRemaining -= bytes;
                    if (limit < 0) throw new IOException("内嵌文件超过扫描大小限制");
                    output.write(buffer, 0, bytes);
                }
            }
            try (var child = new ZipFile(temporary.toFile())) {
                String fallback = spec.identifier().isBlank()
                        ? spec.path().substring(spec.path().lastIndexOf('/') + 1) : spec.identifier();
                return read(child, name, fallback, spec, depth + 1, budget);
            }
        } catch (IOException | RuntimeException invalid) {
            warn(name, "无法读取内嵌文件");
            return null;
        } finally {
            if (temporary != null) {
                try {
                    Files.deleteIfExists(temporary);
                } catch (IOException cleanup) {
                    warn(name, "无法清理扫描临时文件");
                }
            }
        }
    }

    private static void jsonDeclarations(JsonElement root, int type, Map<String, String> provides,
                                         List<Declaration> declarations, String loader) {
        if (type == 0) {
            var mod = object(root);
            for (var alias : array(mod, "provides")) if (alias.isJsonPrimitive()) provides.put(alias.getAsString(), "");
            addFabric(mod, "depends", Relation.REQUIRED, declarations, loader);
            addFabric(mod, "recommends", Relation.OPTIONAL, declarations, loader);
            addFabric(mod, "suggests", Relation.OPTIONAL, declarations, loader);
            addFabric(mod, "breaks", Relation.BREAKS, declarations, loader);
            addFabric(mod, "conflicts", Relation.CONFLICTS, declarations, loader);
        } else if (type == 1) {
            var quilt = object(object(root).get("quilt_loader"));
            for (var value : array(quilt, "provides")) {
                if (value.isJsonPrimitive()) provides.put(value.getAsString(), "");
                else provides.put(field(object(value), "id"), field(object(value), "version"));
            }
            addQuilt(quilt, "depends", Relation.REQUIRED, declarations);
            addQuilt(quilt, "breaks", Relation.BREAKS, declarations);
        } else {
            JsonElement list = object(root).get("modList");
            var entries = list instanceof JsonArray array ? array.asList()
                    : root instanceof JsonArray array ? array.asList() : List.of(root);
            for (var info : entries) {
                var mod = object(info);
                for (var item : array(mod, "requiredMods")) {
                    if (!item.isJsonPrimitive()) continue;
                    var tokens = item.getAsString().replaceFirst("^required-(?:before|after):", "").split("@", 2);
                    add(declarations, field(mod, "modid"), tokens[0], tokens.length > 1 ? tokens[1] : "", Relation.REQUIRED, loader, "");
                }
            }
        }
    }

    private static void addFabric(JsonObject mod, String key, Relation relation, List<Declaration> declarations, String loader) {
        object(mod.get(key)).entrySet().forEach(entry ->
                add(declarations, field(mod, "id"), entry.getKey(), ranges(entry.getValue()), relation, loader, ""));
    }

    private static void addQuilt(JsonObject quilt, String key, Relation relation, List<Declaration> declarations) {
        for (var item : array(quilt, key)) {
            if (item.isJsonPrimitive()) {
                add(declarations, field(quilt, "id"), item.getAsString(), "", relation, "Quilt", "");
            } else if (item instanceof JsonObject value) {
                String id = field(value, "id");
                if (id.contains(":")) id = id.substring(id.lastIndexOf(':') + 1);
                boolean optional = "true".equalsIgnoreCase(field(value, "optional"));
                var unless = value.get("unless");
                String except = unless == null ? "" : unless.isJsonPrimitive() ? unless.getAsString() : field(object(unless), "id");
                add(declarations, field(quilt, "id"), id, ranges(value.get("versions")),
                        optional && relation == Relation.REQUIRED ? Relation.OPTIONAL : relation, "Quilt", except);
            }
        }
    }

    private static void forgeDeclarations(String source, List<Declaration> declarations, String loader) {
        var table = Toml.parse(source).getTable("dependencies");
        if (table == null) return;
        for (String owner : table.keySet()) {
            var dependencies = table.getArray(List.of(owner));
            if (dependencies == null) continue;
            for (int index = 0; index < dependencies.size(); index++) {
                var dependency = dependencies.getTable(index);
                String side = dependency.getString("side", () -> "BOTH");
                if ("SERVER".equalsIgnoreCase(side)) continue;
                String type = dependency.getString("type", () -> "").toLowerCase(Locale.ROOT);
                Relation relation = switch (type) {
                    case "incompatible" -> Relation.BREAKS;
                    case "discouraged" -> Relation.CONFLICTS;
                    case "optional" -> Relation.OPTIONAL;
                    case "required" -> Relation.REQUIRED;
                    default -> dependency.getBoolean("mandatory", () -> true) ? Relation.REQUIRED : Relation.OPTIONAL;
                };
                add(declarations, owner, dependency.getString("modId", () -> ""),
                        dependency.getString("versionRange", () -> ""), relation, loader, "");
            }
        }
    }

    private static void add(List<Declaration> declarations, String owner, String id, String range,
                            Relation relation, String loader, String unless) {
        if (!id.isBlank()) declarations.add(new Declaration(owner, id.strip().toLowerCase(Locale.ROOT), range, relation, loader, unless));
    }

    private static String ranges(JsonElement node) {
        if (node instanceof JsonArray array) return array.asList().stream().filter(JsonElement::isJsonPrimitive)
                .map(JsonElement::getAsString).collect(java.util.stream.Collectors.joining(" || "));
        return node != null && node.isJsonPrimitive() ? node.getAsString() : "";
    }

    private static JsonObject readJson(ZipFile zip, String name) throws IOException {
        String text = LocalMods.entry(zip, name);
        return text == null ? new JsonObject() : JsonParser.parseString(text).getAsJsonObject();
    }

    private static JsonObject object(JsonElement value) {
        return value instanceof JsonObject object ? object : new JsonObject();
    }

    private static JsonArray array(JsonObject value, String key) {
        return value.get(key) instanceof JsonArray array ? array : new JsonArray();
    }

    private static String field(JsonObject value, String key) {
        return value.get(key) instanceof com.google.gson.JsonPrimitive primitive ? primitive.getAsString().strip() : "";
    }
}
