package io.pclnt.minecraft;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/** Instance-local dependency graph for the Mod relationships page and destructive operations. */
public final class ModRelations {
    public enum Relation { REQUIRED, OPTIONAL, BREAKS, CONFLICTS }
    public enum Status { INSTALLED, DISABLED, BUNDLED, VERSION_MISMATCH, MISSING, CONDITIONAL }
    public record Runtime(List<String> loaders, Map<String, String> providers) {
        public Runtime {
            loaders = List.copyOf(loaders);
            providers = Map.copyOf(providers);
        }
    }
    public record Provided(String id, String version) {}
    public record Declaration(String owner, String id, String range, Relation relation, String loader, String unless) {}
    public record Node(String name, String id, String path, String version, String loader, String jarJarId, String jarJarRange,
                       String jarJarVersion, List<Provided> provides, List<Declaration> declarations, List<Node> children) {}
    public record Dependency(Node source, Declaration declaration, Status status, List<String> providerVersions) {}
    public record Host(LocalMods.Archive archive, Node root, Set<String> loadable, List<Dependency> dependencies) {}
    public record Conflict(Node first, Node second, boolean hard) {}
    private record Provider(LocalMods.Archive host, Node node, String version) {
        boolean enabled() { return host == null || host.state() == LocalMods.State.ENABLED; }
    }

    private static final Set<String> PLATFORM = Set.of("minecraft", "java", "mcp", "forge", "neoforge", "fabricloader", "quilt", "quilt_loader");
    private static final Comparator<Node> NODE_ORDER = Comparator.comparing(Node::path, String.CASE_INSENSITIVE_ORDER);
    private static final Comparator<LocalMods.Archive> HOST_ORDER = Comparator.comparing(LocalMods.Archive::fileName, String.CASE_INSENSITIVE_ORDER);

    private final List<Host> hosts;
    private final List<Conflict> conflicts;
    private final List<String> warnings;
    private final Map<String, List<Provider>> providers;

    private ModRelations(List<Host> hosts, List<Conflict> conflicts, List<String> warnings, Map<String, List<Provider>> providers) {
        this.hosts = hosts;
        this.conflicts = conflicts;
        this.warnings = warnings;
        this.providers = providers;
    }

    public List<Host> hosts() { return hosts; }
    public List<Conflict> conflicts() { return conflicts; }
    public List<String> warnings() { return warnings; }

    public static ModRelations scan(Path game, Runtime runtime) throws IOException, InterruptedException {
        var reader = new ModRelationReader(runtime.loaders());
        var roots = new LinkedHashMap<LocalMods.Archive, Node>();
        for (var archive : LocalMods.scan(game).stream().sorted(HOST_ORDER).toList()) {
            if (archive.state() != LocalMods.State.UNAVAILABLE) roots.put(archive, reader.read(archive));
        }
        String minecraft = runtime.providers().getOrDefault("minecraft", "");
        var activeRoots = roots.entrySet().stream().filter(entry -> entry.getKey().state() == LocalMods.State.ENABLED)
                .map(Map.Entry::getValue).toList();
        var activeNodes = activeRoots.stream().flatMap(root -> loadedNodes(root, minecraft, node -> true).stream().skip(1)).toList();
        var warnings = new ArrayList<>(reader.warnings());
        var forge = selectForge(activeNodes, warnings);
        var fabric = selectFabric(activeRoots, forge, minecraft, warnings);
        var index = new LinkedHashMap<String, List<Provider>>();
        runtime.providers().forEach((id, version) -> index.computeIfAbsent(id, key -> new ArrayList<>())
                .add(new Provider(null, null, version)));
        var loaded = new LinkedHashMap<LocalMods.Archive, List<Node>>();
        for (var entry : roots.entrySet()) {
            var host = entry.getKey();
            List<Node> nodes = loadedNodes(entry.getValue(), minecraft,
                    host.state() == LocalMods.State.ENABLED ? node -> selected(node, forge, fabric) : node -> true);
            loaded.put(host, nodes);
            for (var node : nodes) {
                for (var capability : node.provides()) {
                    if (capability.id().isBlank()) continue;
                    index.computeIfAbsent(capability.id().toLowerCase(Locale.ROOT), key -> new ArrayList<>())
                            .add(new Provider(host, node, capability.version()));
                }
            }
        }
        var hosts = new ArrayList<Host>();
        var conflicts = new LinkedHashMap<List<String>, Conflict>();
        for (var entry : loaded.entrySet()) {
            if (Thread.interrupted()) throw new InterruptedException();
            var host = entry.getKey();
            var dependencies = new ArrayList<Dependency>();
            var paths = new LinkedHashSet<String>();
            for (var source : entry.getValue()) {
                paths.add(source.path());
                for (var declaration : source.declarations()) {
                    var candidates = index.getOrDefault(declaration.id(), List.of());
                    if (declaration.relation() == Relation.BREAKS || declaration.relation() == Relation.CONFLICTS) {
                        if (host.state() == LocalMods.State.ENABLED && !unlessPresent(index, declaration)) {
                            recordConflicts(source, declaration, candidates, conflicts);
                        }
                        continue;
                    }
                    var versions = candidates.stream().map(Provider::version).filter(version -> !version.isBlank())
                            .distinct().toList();
                    dependencies.add(new Dependency(source, declaration, status(host, source, declaration, candidates, index), versions));
                }
            }
            hosts.add(new Host(host, roots.get(host), Set.copyOf(paths), List.copyOf(dependencies)));
        }
        return new ModRelations(List.copyOf(hosts), List.copyOf(conflicts.values()), List.copyOf(warnings), index);
    }

    private static List<Node> loadedNodes(Node root, String minecraft, Predicate<Node> keep) {
        var nodes = new ArrayList<Node>();
        nodes.add(root);
        addChildren(root, minecraft, keep, nodes);
        return nodes;
    }

    private static void addChildren(Node root, String minecraft, Predicate<Node> keep, List<Node> nodes) {
        for (var child : root.children()) {
            if (!keep.test(child)) continue;
            boolean compatible = child.declarations().stream()
                    .filter(dep -> dep.relation() == Relation.REQUIRED && dep.id().equals("minecraft"))
                    .allMatch(dep -> accepts(dep, minecraft));
            if (compatible || exactMinecraftToken(child, minecraft)) {
                nodes.add(child);
                addChildren(child, minecraft, keep, nodes);
            }
        }
    }

    private static boolean exactMinecraftToken(Node node, String minecraft) {
        if (minecraft.isBlank()) return false;
        var token = java.util.regex.Pattern.compile("(?<![.0-9])" + java.util.regex.Pattern.quote(minecraft) + "(?![0-9]|\\.[0-9])");
        return token.matcher(node.path().substring(node.path().lastIndexOf("!/") + 2)).find() || token.matcher(node.version()).find();
    }

    private static Map<String, String> selectForge(List<Node> nodes, List<String> warnings) {
        var groups = new LinkedHashMap<String, List<Node>>();
        for (var node : nodes) {
            if (!node.jarJarId().isBlank()) groups.computeIfAbsent(node.jarJarId(), key -> new ArrayList<>()).add(node);
        }
        var selection = new LinkedHashMap<String, String>();
        groups.forEach((id, group) -> {
            String chosen = group.stream().map(ModRelations::artifactVersion).distinct().filter(version -> !version.isBlank())
                    .sorted((first, second) -> ModVersionConstraint.compareMaven(second, first))
                    .filter(version -> group.stream().allMatch(node -> jarJarAccepts(node.jarJarRange(), version)))
                    .findFirst().orElse("");
            selection.put(id, chosen);
            if (chosen.isBlank()) warnings.add(id + " · 没有同时满足所有 Jar-in-Jar 版本要求的副本");
        });
        return selection;
    }

    private static Map<String, String> selectFabric(List<Node> roots, Map<String, String> forge, String minecraft,
                                                     List<String> warnings) throws InterruptedException {
        var groups = new LinkedHashMap<String, List<String>>();
        var nodes = roots.stream().flatMap(root -> loadedNodes(root, minecraft, node -> selected(node, forge, Map.of()))
                .stream().skip(1)).toList();
        for (var node : nodes) {
            if (!node.loader().matches("Fabric|Quilt") || node.id().isBlank() || node.version().isBlank()) continue;
            groups.computeIfAbsent(node.id(), key -> new ArrayList<>()).add(node.version());
        }
        if (groups.isEmpty()) return Map.of();
        groups.replaceAll((key, versions) -> versions.stream().distinct()
                .sorted((first, second) -> ModVersionConstraint.compareSemantic(second, first)).toList());
        Map<String, String> selection = Map.of();
        var visited = new LinkedHashSet<Map<String, String>>();
        boolean stable = false;
        for (int pass = 0; pass <= Math.min(32, nodes.size()); pass++) {
            if (Thread.interrupted()) throw new InterruptedException();
            var previous = selection;
            var requirements = new LinkedHashMap<String, List<Declaration>>();
            for (var root : roots) {
                var loaded = pass == 0 ? List.of(root) : loadedNodes(root, minecraft, node -> selected(node, forge, previous));
                for (var node : loaded) {
                    for (var declaration : node.declarations()) {
                        if (declaration.relation() == Relation.REQUIRED && declaration.unless().isBlank()
                                && groups.containsKey(declaration.id())) {
                            requirements.computeIfAbsent(declaration.id(), key -> new ArrayList<>()).add(declaration);
                        }
                    }
                }
            }
            selection = chooseFabric(groups, requirements);
            if (selection.equals(previous)) {
                stable = true;
                break;
            }
            if (!visited.add(selection)) break;
        }
        if (!stable) warnings.add("Fabric / Quilt 内嵌版本选择未收敛，请检查模组关系。");
        selection.forEach((id, version) -> {
            if (version.isBlank()) warnings.add(id + " · 没有满足当前依赖版本要求的内嵌副本");
        });
        return selection;
    }

    private static Map<String, String> chooseFabric(Map<String, List<String>> groups, Map<String, List<Declaration>> requirements) {
        var selection = new LinkedHashMap<String, String>();
        groups.forEach((id, versions) -> {
            var required = requirements.getOrDefault(id, List.of());
            selection.put(id, versions.stream().filter(version -> required.stream().allMatch(declaration -> accepts(declaration, version)))
                    .findFirst().orElse(""));
        });
        return selection;
    }

    private static boolean jarJarAccepts(String range, String version) {
        return range.isBlank() || (range.startsWith("[") || range.startsWith("(")
                ? ModVersionConstraint.accepts(range, version, "Forge") : ModVersionConstraint.compareMaven(version, range) == 0);
    }

    private static String artifactVersion(Node node) {
        return node.jarJarVersion().isBlank() ? node.version() : node.jarJarVersion();
    }

    private static boolean selected(Node node, Map<String, String> forge, Map<String, String> fabric) {
        if (!node.jarJarId().isBlank()) {
            String version = forge.getOrDefault(node.jarJarId(), "");
            return !version.isBlank() && ModVersionConstraint.compareMaven(version, artifactVersion(node)) == 0;
        }
        if (node.loader().matches("Fabric|Quilt") && !node.id().isBlank()) {
            String version = fabric.get(node.id());
            return version == null || !version.isBlank() && ModVersionConstraint.compareSemantic(version, node.version()) == 0;
        }
        return true;
    }

    private static Status status(LocalMods.Archive host, Node source, Declaration declaration,
                                 List<Provider> candidates, Map<String, List<Provider>> index) {
        if (unlessPresent(index, declaration)) return Status.CONDITIONAL;
        var usable = candidates.stream().filter(provider -> provider.node() != source)
                .filter(provider -> accepts(declaration, provider.version())).toList();
        if (usable.stream().anyMatch(provider -> host.equals(provider.host()) && provider.node() != source)) return Status.BUNDLED;
        if (usable.stream().anyMatch(Provider::enabled)) return Status.INSTALLED;
        if (!usable.isEmpty()) return Status.DISABLED;
        return candidates.stream().allMatch(provider -> source.equals(provider.node())) ? Status.MISSING : Status.VERSION_MISMATCH;
    }

    private static boolean unlessPresent(Map<String, List<Provider>> index, Declaration declaration) {
        return !declaration.unless().isBlank() && index.getOrDefault(declaration.unless().toLowerCase(Locale.ROOT), List.of())
                .stream().anyMatch(Provider::enabled);
    }

    private static void recordConflicts(Node source, Declaration declaration, List<Provider> candidates,
                                        Map<List<String>, Conflict> conflicts) {
        for (var target : candidates) {
            if (!target.enabled() || target.node() == null || target.node() == source || !accepts(declaration, target.version())) continue;
            var pair = java.util.stream.Stream.of(source, target.node()).sorted(NODE_ORDER).toList();
            var key = pair.stream().map(Node::path).toList();
            boolean hard = declaration.relation() == Relation.BREAKS;
            conflicts.merge(key, new Conflict(pair.getFirst(), pair.getLast(), hard), (old, next) -> old.hard() ? old : next);
        }
    }

    public List<LocalMods.Archive> affectedBy(Collection<LocalMods.Archive> targets) {
        var removed = new LinkedHashSet<>(targets);
        boolean changed;
        do {
            changed = false;
            for (Host host : hosts) {
                if (host.archive().state() != LocalMods.State.ENABLED || removed.contains(host.archive())) continue;
                for (var dependency : host.dependencies()) {
                    var declaration = dependency.declaration();
                    if (declaration.relation() != Relation.REQUIRED || PLATFORM.contains(declaration.id())
                            || dependency.status() == Status.BUNDLED || dependency.status() == Status.CONDITIONAL) continue;
                    var enabled = providers.getOrDefault(declaration.id(), List.of()).stream()
                            .filter(Provider::enabled).filter(provider -> provider.node() != dependency.source())
                            .filter(provider -> accepts(declaration, provider.version())).toList();
                    if (!enabled.isEmpty() && enabled.stream().allMatch(provider -> removed.contains(provider.host()))) {
                        removed.add(host.archive());
                        changed = true;
                        break;
                    }
                }
            }
        } while (changed);
        removed.removeAll(targets);
        return removed.stream().sorted(HOST_ORDER).toList();
    }

    private static boolean accepts(Declaration declaration, String version) {
        return ModVersionConstraint.accepts(declaration.range(), version, declaration.loader());
    }
}
