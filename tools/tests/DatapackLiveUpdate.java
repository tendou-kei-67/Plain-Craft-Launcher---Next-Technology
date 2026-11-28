package io.pclnt.minecraft;

import java.net.http.HttpClient;
import java.nio.file.*;
import java.time.Duration;
import java.util.List;

/** Opt-in network check. Supply an older Modrinth data-pack ZIP and its Minecraft version. */
public final class DatapackLiveUpdate {
    public static void main(String[] args) throws Exception {
        Path world = Files.createTempDirectory(Path.of("target"), "datapack-live-update-").toAbsolutePath();
        Path original = Files.copy(Path.of(args[0]), Files.createDirectory(world.resolve("datapacks")).resolve("renamed.zip.disabled"));
        var archive = WorldDatapacks.describe(world).getFirst();
        var old = WorldDatapacks.fingerprint(world, archive, false);
        try (var http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15))
                .followRedirects(HttpClient.Redirect.NORMAL).build()) {
            var catalog = new CommunityResources(http, "");
            var matches = catalog.identifyDatapacks(List.of(old));
            var installed = matches.matches().get(old.sha1());
            if (installed == null) throw new AssertionError("Old ZIP was not identified " + matches.unavailable());
            var result = catalog.datapackUpdates(List.of(installed), args[1]);
            var next = result.candidates().get(old.sha1());
            if (next == null) throw new AssertionError("No newer compatible release " + result.unavailable());
            System.out.println(installed.project().title() + " " + installed.version() + " -> " + next.name());
            var update = WorldDatapacks.update(world, List.of(new WorldDatapacks.Update(archive, old.sha1(), next)), catalog, ignored -> {});
            if (update.batch().changed() != 1 || !update.batch().failures().isEmpty()) throw new AssertionError(update);
            var updated = WorldDatapacks.describe(world);
            if (Files.exists(original) || updated.size() != 1 || updated.getFirst().state() != WorldDatapacks.State.DISABLED)
                throw new AssertionError("Archive replacement or disabled state incorrect");
            var newHash = WorldDatapacks.fingerprint(world, updated.getFirst(), false);
            if (!newHash.sha1().equalsIgnoreCase(next.sha1())) throw new AssertionError("Updated file has wrong hash");
            if (update.backups().size() != 1 || !Files.isRegularFile(update.backups().getFirst()))
                throw new AssertionError("Run with java.awt.headless=true to preserve the fixture backup");
            System.out.println("Live identification, game-version filter, update download, checksum, disabled state and retained backup passed");
        }
    }
}
