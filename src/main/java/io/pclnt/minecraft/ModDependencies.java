package io.pclnt.minecraft;

import io.pclnt.minecraft.CommunityResources.File;
import io.pclnt.minecraft.CommunityResources.Kind;
import io.pclnt.minecraft.CommunityResources.Project;
import io.pclnt.minecraft.CommunityResources.Source;
import io.pclnt.minecraft.VanillaInstaller.Instance;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Predicate;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

public final class ModDependencies {
    private static final int MAX_DEPTH = 32;
    private static final int MAX_PROJECTS = 256;
    private static final Set<String> MOD_LOADERS = Set.of("forge", "neoforge", "fabric", "quilt", "liteloader");

    public record Download(Project project, File file) {}
    public record Missing(Source source, String project, String reason) {}
    public record Plan(List<Download> downloads, List<Missing> missing) {}

    private ModDependencies() {}

    public static Plan resolve(CommunityResources resources, Project project, File file, Path destination,
                               VanillaInstaller installer, Instance selected, Predicate<String> isolated)
            throws IOException, InterruptedException {
        var folder = destination.getParent().toRealPath();
        var target = targetInstance(folder, installer, selected, isolated);
        String version = target == null ? file.gameVersions().stream().findFirst().orElse("") : target.gameVersion();
        var loaders = target == null ? List.<String>of() : target.loaders().stream()
                .map(ResourceDestination::catalogLoader).filter(MOD_LOADERS::contains).toList();
        var commonLoaders = loaders.stream().filter(file.loaders()::contains).toList();
        if (!commonLoaders.isEmpty()) loaders = commonLoaders;
        if (loaders.isEmpty()) loaders = file.loaders();
        var resolver = new Resolver(resources, project.source(), version, loaders, installedHashes(folder));
        resolver.visited.add(project.id());
        for (var id : file.dependencies()) resolver.visit(id, 0);
        return new Plan(List.copyOf(resolver.downloads), List.copyOf(resolver.missing));
    }

    private static VanillaInstaller.InstanceInfo targetInstance(Path folder, VanillaInstaller installer, Instance selected,
                                                               Predicate<String> isolated) throws IOException {
        if (selected != null && matchesFolder(folder, installer, selected, isolated)) return installer.describe(selected);
        for (var instance : installer.installed()) {
            if (matchesFolder(folder, installer, instance, isolated)) return installer.describe(instance);
        }
        return null;
    }

    private static boolean matchesFolder(Path folder, VanillaInstaller installer, Instance instance,
                                         Predicate<String> isolated) throws IOException {
        var mods = installer.gameDirectory(instance, isolated.test(instance.id())).resolve("mods");
        return Files.isDirectory(mods) && folder.startsWith(mods.toRealPath());
    }

    private static Set<String> installedHashes(Path folder) throws IOException, InterruptedException {
        var hashes = new HashSet<String>();
        try (var paths = Files.newDirectoryStream(folder)) {
            for (var path : paths) {
                if (modArchive(path.getFileName().toString()) && Files.isRegularFile(path, NOFOLLOW_LINKS)) {
                    hashes.add(CommunityResources.sha1(path));
                }
            }
        }
        return hashes;
    }

    private static boolean modArchive(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.endsWith(".jar") || lower.endsWith(".litemod");
    }

    private static final class Resolver {
        private final CommunityResources resources;
        private final Source source;
        private final String version;
        private final List<String> loaders;
        private final Set<String> installed;
        private final Set<String> visited = new HashSet<>();
        private final List<Download> downloads = new ArrayList<>();
        private final List<Missing> missing = new ArrayList<>();

        Resolver(CommunityResources resources, Source source, String version, List<String> loaders, Set<String> installed) {
            this.resources = resources;
            this.source = source;
            this.version = version;
            this.loaders = loaders;
            this.installed = installed;
        }

        void visit(String id, int depth) throws IOException, InterruptedException {
            if (Thread.interrupted()) throw new InterruptedException();
            if (!visited.add(id)) return;
            if (visited.size() > MAX_PROJECTS) throw new IOException("必需前置项目数量超出限制");
            if (depth > MAX_DEPTH) {
                missing.add(new Missing(source, id, "依赖链超出最大深度"));
                return;
            }
            if (version.isBlank()) {
                missing.add(new Missing(source, id, "无法确定目标游戏版本"));
                return;
            }
            Project dependency;
            List<File> compatible;
            try {
                dependency = resources.dependencies(source, List.of(id)).stream()
                        .filter(item -> id.equals(item.id())).findFirst().orElse(null);
                if (dependency == null) {
                    missing.add(new Missing(source, id, "找不到前置项目"));
                    return;
                }
                compatible = resources.projectFiles(dependency, version).stream()
                        .filter(this::compatible).toList();
            } catch (IOException | com.google.gson.JsonParseException | IllegalStateException | NumberFormatException failure) {
                missing.add(new Missing(source, id, "无法获取前置版本"));
                return;
            }
            if (compatible.stream().anyMatch(candidate -> installed.contains(candidate.sha1().toLowerCase(Locale.ROOT)))) {
                return;
            }
            var best = compatible.stream().filter(candidate -> candidate.url() != null)
                    .sorted(Comparator.comparing((File candidate) -> !matchesLoader(candidate))
                            .thenComparing(File::releaseType)
                            .thenComparing(File::published, Comparator.reverseOrder()))
                    .findFirst().orElse(null);
            if (best == null) {
                missing.add(new Missing(source, dependency.localizedTitle(),
                        compatible.isEmpty() ? "没有兼容的文件" : "作者未开放第三方下载"));
                return;
            }
            for (var child : best.dependencies()) visit(child, depth + 1);
            downloads.add(new Download(dependency, best));
        }

        private boolean compatible(File file) {
            return modArchive(file.name()) && file.gameVersions().contains(version)
                    && (file.loaders().isEmpty() || matchesLoader(file));
        }

        private boolean matchesLoader(File file) {
            return loaders.isEmpty() || file.loaders().stream().anyMatch(loaders::contains);
        }
    }

    public static void download(CommunityResources resources, File file, Path target, List<Download> dependencies)
            throws IOException, InterruptedException {
        Path folder = target.getParent().toRealPath();
        Path mainDestination = folder.resolve(target.getFileName());
        var planned = new LinkedHashMap<Path, File>();
        for (var entry : dependencies) {
            Path destination = folder.resolve(ResourceDestination.suggestedName(Kind.MOD, entry.file().name()));
            if (planned.putIfAbsent(destination, entry.file()) != null) {
                throw new IOException("多个前置使用同一文件名：" + destination.getFileName());
            }
        }
        if (planned.putIfAbsent(mainDestination, file) != null) {
            throw new IOException("模组与前置使用同一文件名：" + target.getFileName());
        }
        var staged = new LinkedHashMap<Path, Path>();
        var published = new ArrayList<Path>();
        var staging = Files.createTempDirectory(folder, ".pcl-mods-");
        try {
            int index = 0;
            for (var entry : planned.entrySet()) {
                TaskIo.stage("mod-" + index++, "下载 " + entry.getKey().getFileName(), -1, 1);
            }
            index = 0;
            for (var entry : planned.entrySet()) {
                if (Thread.interrupted()) throw new InterruptedException();
                Path destination = entry.getKey();
                Path pending = staging.resolve(Integer.toString(index));
                String step = "mod-" + index++;
                String title = "下载 " + destination.getFileName();
                TaskIo.stage(step, title, 0, 1);
                if (!destination.equals(mainDestination) && Files.isRegularFile(destination, NOFOLLOW_LINKS)
                        && !entry.getValue().sha1().isBlank()
                        && CommunityResources.sha1(destination).equalsIgnoreCase(entry.getValue().sha1())) {
                    TaskIo.stage(step, title, 1, 1);
                    continue;
                }
                if (Files.exists(destination, NOFOLLOW_LINKS)) throw new IOException("目标文件已存在：" + destination.getFileName());
                staged.put(destination, pending);
                resources.download(entry.getValue(), pending);
                TaskIo.stage(step, title, 1, 1);
            }
            for (var entry : staged.entrySet()) {
                if (Thread.interrupted()) throw new InterruptedException();
                Files.move(entry.getValue(), entry.getKey());
                published.add(entry.getKey());
            }
        } catch (IOException | InterruptedException | RuntimeException failure) {
            Collections.reverse(published);
            for (var destination : published) {
                try {
                    Files.move(destination, staged.get(destination));
                } catch (IOException rollback) {
                    failure.addSuppressed(rollback);
                }
            }
            throw failure;
        } finally {
            clearStaging(staging);
        }
    }

    private static void clearStaging(Path staging) {
        boolean interrupted = Thread.interrupted();
        try {
            for (int attempt = 0; ; attempt++) {
                try {
                    try (var files = Files.newDirectoryStream(staging)) {
                        for (var file : files) Files.deleteIfExists(file);
                    }
                    Files.deleteIfExists(staging);
                    return;
                } catch (java.nio.file.NoSuchFileException removed) {
                    return;
                } catch (IOException cleanup) {
                    if (attempt == 4) {
                        System.getLogger(ModDependencies.class.getName())
                                .log(System.Logger.Level.WARNING, "无法清理模组下载缓存", cleanup);
                        return;
                    }
                    // Windows may keep a just-closed download or directory handle briefly alive.
                    try {
                        Thread.sleep(60);
                    } catch (InterruptedException cancelled) {
                        interrupted = true;
                    }
                }
            }
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }
}
