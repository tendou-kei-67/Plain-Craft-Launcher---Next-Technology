package io.pclnt.ui;

import io.pclnt.minecraft.CommunityResources.File;
import io.pclnt.minecraft.CommunityResources.Kind;
import io.pclnt.minecraft.CommunityResources.Project;
import io.pclnt.minecraft.CommunityResources.ReleaseType;
import io.pclnt.minecraft.ResourceDestination;
import io.pclnt.minecraft.VanillaInstaller;
import io.pclnt.minecraft.VanillaInstaller.Instance;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Predicate;

final class QuickResourceDownload {
    private static final List<String> MOD_LOADERS = List.of("forge", "fabric", "neoforge", "quilt", "liteloader");
    static final String TOOLTIP = "快速下载最新版本";

    private QuickResourceDownload() {}

    static boolean supports(Kind kind) {
        return kind != Kind.MODPACK && kind != Kind.DATAPACK;
    }

    static List<File> available(Project project, Kind kind, List<File> files) {
        if (!supports(kind)) return List.of();
        return files.stream().filter(file -> file.url() != null && ResourceFileVersions.accepts(file, project.source(), kind))
                .filter(file -> {
                    String name = file.name().toLowerCase(Locale.ROOT);
                    return switch (kind) {
                        case MOD -> name.endsWith(".jar") || name.endsWith(".litemod");
                        case WORLD -> name.endsWith(".zip");
                        default -> !name.isBlank();
                    };
                })
                .sorted(Comparator.comparing((File file) -> file.releaseType() != ReleaseType.RELEASE)
                        .thenComparing(File::published, Comparator.reverseOrder()))
                .toList();
    }

    record Target(File file, Path path) {}

    static Map<Instance, Target> targets(VanillaInstaller installer, Instance selected, Kind kind, Project project,
                                         List<File> files, boolean onlyCurrent, Predicate<String> isolated)
            throws IOException, InterruptedException {
        var instances = onlyCurrent ? (selected == null ? List.<Instance>of() : List.of(selected))
                : installer.installed().stream().sorted(Comparator
                        .comparing((Instance instance) -> !instance.equals(selected))
                        .thenComparing(Instance::id, String.CASE_INSENSITIVE_ORDER)).toList();
        var fallbackLoaders = java.util.stream.Stream.concat(project.categories().stream(),
                        files.stream().flatMap(file -> file.loaders().stream()))
                .map(value -> value.toLowerCase(Locale.ROOT)).filter(MOD_LOADERS::contains).distinct().toList();
        var targets = new LinkedHashMap<Instance, Target>();
        for (var instance : instances) {
            if (Thread.interrupted()) throw new InterruptedException();
            VanillaInstaller.InstanceInfo info;
            try {
                info = installer.describe(instance);
            } catch (IOException | com.google.gson.JsonParseException invalid) {
                continue;
            }
            var file = files.stream().filter(candidate -> compatible(info, kind, candidate, fallbackLoaders)).findFirst();
            if (file.isPresent()) {
                Path folder = ResourceDestination.instanceFolder(installer, instance, isolated.test(instance.id()), kind);
                targets.put(instance, savedFile(kind, file.get(), folder));
            }
        }
        return targets;
    }

    private static boolean compatible(VanillaInstaller.InstanceInfo instance, Kind kind, File file,
                                      List<String> fallbackLoaders) {
        if ((kind == Kind.MOD || kind == Kind.WORLD) && !file.gameVersions().isEmpty()
                && !file.gameVersions().contains(instance.gameVersion())) return false;
        if (kind != Kind.MOD && kind != Kind.WORLD) return true;
        var declared = file.loaders().stream().filter(MOD_LOADERS::contains).toList();
        return ResourceDestination.matchesLoaders(instance, declared.isEmpty() ? fallbackLoaders : declared);
    }

    static Target savedFile(Kind kind, File file, Path folder) throws IOException {
        return new Target(file, folder.resolve(ResourceDestination.suggestedName(kind, file.name())));
    }
}
