package io.pclnt.ui;

import com.sun.net.httpserver.HttpServer;
import io.pclnt.minecraft.CommunityResources;
import io.pclnt.minecraft.CommunityResources.File;
import io.pclnt.minecraft.CommunityResources.Kind;
import io.pclnt.minecraft.CommunityResources.Project;
import io.pclnt.minecraft.CommunityResources.ReleaseType;
import io.pclnt.minecraft.CommunityResources.Source;
import io.pclnt.minecraft.VanillaInstaller;
import io.pclnt.minecraft.WorldArchiveInstaller;
import io.pclnt.minecraft.WorldSave;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.zip.GZIPOutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

public final class WorldQuickDownloadRegression {
    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory(Path.of("target"), "world-quick-download-").toAbsolutePath();
        byte[] archive = worldZip();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/test.zip", exchange -> {
            try (exchange) {
                exchange.sendResponseHeaders(200, archive.length);
                exchange.getResponseBody().write(archive);
            }
        });
        server.start();
        try (var http = HttpClient.newHttpClient()) {
            var services = new CommunityResources(http, "");
            var installer = new VanillaInstaller(http, root);
            var chosen = new VanillaInstaller.Instance("world-fixture", root.resolve("versions/world-fixture"));
            Files.createDirectories(chosen.directory());
            Files.writeString(chosen.directory().resolve("world-fixture.json"),
                    "{\"id\":\"1.20.1\",\"mainClass\":\"fixture.Game\",\"type\":\"release\",\"libraries\":[]}");
            var url = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/test.zip");
            var hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-1").digest(archive));
            var world = new Project(Source.CURSEFORGE, "42", "World Test", "", null, null, List.of(), List.of(), 0, "", "");
            var release = new File("World Test", "world.zip", url, archive.length, hash, List.of("1.20.1"),
                    List.of(), ReleaseType.RELEASE, "1", List.of(), Instant.parse("2026-04-01T00:00:00Z"));
            var incompatible = new File("New World", "new.zip", url, archive.length, hash, List.of("1.21.1"),
                    List.of(), ReleaseType.RELEASE, "2", List.of(), Instant.parse("2026-11-01T00:00:00Z"));
            var beta = new File("Beta", "beta.zip", url, archive.length, hash, List.of("1.20.1"),
                    List.of(), ReleaseType.BETA, "3", List.of(), Instant.parse("2026-11-02T00:00:00Z"));
            var files = QuickResourceDownload.available(world, Kind.WORLD, List.of(beta, incompatible, release));
            check(files.equals(List.of(incompatible, release, beta)), "World release priority is wrong");
            var target = QuickResourceDownload.targets(installer, chosen, Kind.WORLD, world, files, true, id -> true).get(chosen);
            Path saves = chosen.directory().resolve("saves");
            check(target.path().equals(saves.resolve("world.zip")) && target.file().equals(release),
                    "Expected compatible world in the isolated instance's saves");
            Path previous = Files.createDirectories(saves.resolve("Cabin")).resolve("keep.txt");
            Files.writeString(previous, "old save");
            var installed = WorldArchiveInstaller.install(services, target.file(), target.path());
            check(installed.equals(List.of(saves.resolve("Cabin (2)"))) && Files.readString(previous).equals("old save"),
                    "World installation did not preserve a save with the same name");
            Path save = installed.getFirst();
            check(WorldSave.read(save).name().equals("Test Cabin") && Files.isRegularFile(save.resolve("region/r.0.0.mca")),
                    "The downloaded archive did not produce a readable world");
            try (var entries = Files.list(saves)) {
                check(entries.count() == 2 && !Files.exists(save.resolve("session.lock")),
                        "Installer left an archive, staging folder, or session lock");
            }
            var shared = QuickResourceDownload.targets(installer, chosen, Kind.WORLD, world, files, true, id -> false).get(chosen);
            check(shared.path().equals(root.resolve("saves/world.zip")), "Shared worlds should go to the common saves folder");
            check(QuickResourceDownload.savedFile(Kind.WORLD, files.getFirst(), root).path().equals(root.resolve("new.zip")),
                    "Folder mode should choose the latest release for the selected directory");
        } finally {
            server.stop(0);
        }
        System.out.println("World quick download, compatible release, isolated/shared saves, ZIP extraction and collision handling passed");
    }

    private static byte[] worldZip() throws Exception {
        var nbt = new ByteArrayOutputStream();
        try (var data = new DataOutputStream(new GZIPOutputStream(nbt))) {
            data.writeByte(10);
            data.writeUTF("");
            data.writeByte(10);
            data.writeUTF("Data");
            data.writeByte(8);
            data.writeUTF("LevelName");
            data.writeUTF("Test Cabin");
            data.writeByte(0);
            data.writeByte(0);
        }
        var bytes = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(bytes)) {
            entry(zip, "Adventure/Cabin/level.dat", nbt.toByteArray());
            entry(zip, "Adventure/Cabin/region/r.0.0.mca", new byte[]{1});
            entry(zip, "Adventure/Cabin/session.lock", new byte[]{1});
        }
        return bytes.toByteArray();
    }

    private static void entry(ZipOutputStream zip, String name, byte[] content) throws Exception {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(content);
        zip.closeEntry();
    }

    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
}
