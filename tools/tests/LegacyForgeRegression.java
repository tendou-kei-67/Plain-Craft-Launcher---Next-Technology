package io.pclnt.minecraft;

import com.google.gson.JsonObject;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/** Run against the official 1.6.2 and 1.8.8 installer fixtures, plus synthetic layout regressions. */
public final class LegacyForgeRegression {
    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    public static void main(String[] args) throws Exception {
        Path work = Files.createTempDirectory(Path.of("target"), "legacy-forge-regression-");
        for (String game : new String[]{"1.6.2", "1.7.10", "1.8.8"}) {
            Path jar = Path.of(args[0], game + "-installer.jar");
            var profile = ForgeInstaller.installerProfile(jar, game);
            check(profile.legacy(), game + " must use the legacy installation branch");
            check(game.equals(VanillaInstaller.string(profile.version(), "inheritsFrom")), "Missing parent version");
            check(profile.version().has("minecraftArguments"), "Lost legacy launch arguments");
            try {
                ForgeInstaller.installerProfile(jar, "1.9");
                throw new AssertionError("Mismatched game version accepted");
            } catch (IOException expected) { }
            Path libraries = work.resolve(game).resolve("libraries");
            ForgeInstaller.extractLegacy(jar, profile.install(), libraries);
            var install = profile.install().getAsJsonObject("install");
            Path target = libraries.resolve(VanillaInstaller.mavenPath(VanillaInstaller.string(install, "path")));
            try (var zip = new ZipFile(jar.toFile())) {
                byte[] embedded = zip.getInputStream(zip.getEntry(VanillaInstaller.string(install, "filePath"))).readAllBytes();
                check(Arrays.equals(embedded, Files.readAllBytes(target)), "Universal JAR was not extracted intact");
            }
            var clientOnly = new JsonObject();
            clientOnly.addProperty("name", "test:server:1");
            clientOnly.addProperty("clientreq", false);
            check(!VanillaInstaller.libraryApplies(clientOnly), "Server-only library selected for client");
            System.out.println(game + " embedded versionInfo, inheritance, universal JAR and client rules passed");
        }
        Path alternate = work.resolve("alternate.jar");
        try (var zip = new ZipOutputStream(Files.newOutputStream(alternate))) {
            entry(zip, "install_profile.json", "{\"json\":\"/profiles/client.json\",\"minecraft\":\"1.12.2\"}");
            entry(zip, "profiles/client.json", "{\"id\":\"1.12.2-forge-test\",\"mainClass\":\"test.Main\"}");
            entry(zip, "maven/test/library/1/library-1.jar", "embedded-library");
        }
        var alternateProfile = ForgeInstaller.installerProfile(alternate, "1.12.2");
        ForgeInstaller.extractLegacy(alternate, alternateProfile.install(), work.resolve("alternate-libraries"));
        check(Files.readString(work.resolve("alternate-libraries/test/library/1/library-1.jar")).equals("embedded-library"),
                "Legacy Maven layout not extracted");
        Path modern = work.resolve("modern.jar");
        try (var zip = new ZipOutputStream(Files.newOutputStream(modern))) {
            entry(zip, "install_profile.json", "{\"processors\":[],\"minecraft\":\"1.20.1\"}");
            entry(zip, "version.json", "{\"id\":\"1.20.1-forge-test\",\"inheritsFrom\":\"1.20.1\"}");
        }
        check(!ForgeInstaller.installerProfile(modern, "1.20.1").legacy(), "Modern installer branch regressed");
        Path malicious = work.resolve("traversal.jar");
        try (var zip = new ZipOutputStream(Files.newOutputStream(malicious))) {
            entry(zip, "maven/../escaped.jar", "invalid");
        }
        try {
            ForgeInstaller.extractLegacy(malicious, new JsonObject(), work.resolve("safe"));
            throw new AssertionError("Archive path escaped libraries directory");
        } catch (IOException expected) { }
        check(!Files.exists(work.resolve("escaped.jar")), "Traversal wrote outside libraries");
        System.out.println("Alternate embedded JSON, Maven layout, modern layout and ZIP traversal checks passed");
        String metadata = Files.readString(Path.of(args[0], "maven-metadata.xml"));
        var branched = ForgeInstaller.parseReleases(ForgeInstaller.Distribution.FORGE, "1.7.10", "", metadata);
        check(branched.getFirst().coordinate().equals("1.7.10-10.13.4.1614-1.7.10"), "Latest branched Forge missing or not sorted first");
        check(branched.getFirst().version().equals("10.13.4.1614"), "Branch leaked into version number");
        check(branched.getFirst().matches("1.7.10", "10.13.4.1614")
                && branched.getFirst().matches("1.7.10", "10.13.4.1614-1.7.10")
                && branched.getFirst().matches("1.7.10", "1.7.10-10.13.4.1614-1.7.10")
                && !branched.getFirst().matches("1.7.10", "10.13.4.1614-1.8"), "Modpack branch version matching");
        check(ForgeInstaller.parseReleases(ForgeInstaller.Distribution.FORGE, "1.7.2", "", metadata).stream()
                .anyMatch(release -> release.coordinate().equals("1.7.2-10.12.2.1161-mc172")), "mc172 branch filtered out");
        check(ForgeInstaller.parseReleases(ForgeInstaller.Distribution.FORGE, "1.9", "", metadata).stream()
                .anyMatch(release -> release.coordinate().equals("1.9-12.16.1.1938-1.9.0")), "1.9.0 branch filtered out");
        String unordered = "<metadata><versioning><versions>"
                + "<version>1.7.10-10.13.4.999</version><version>1.7.10-10.13.4.1614-1.7.10</version>"
                + "<version>1.7.10-10.13.4.1614</version><version>1.8-11.14.0.1000</version>"
                + "<version>1.7.10-../../bad</version></versions></versioning></metadata>";
        var sorted = ForgeInstaller.parseReleases(ForgeInstaller.Distribution.FORGE, "1.7.10", "", unordered);
        check(sorted.size() == 2 && sorted.getFirst().version().equals("10.13.4.1614"), "Numeric sort, duplicate or unsafe-coordinate handling");
        String neo = "<metadata><versioning><versions><version>21.1.9</version><version>21.1.10-beta</version>"
                + "<version>21.1.10</version><version>21.2.1</version></versions></versioning></metadata>";
        var neoVersions = ForgeInstaller.parseReleases(ForgeInstaller.Distribution.NEOFORGE, "1.21.1", "21.1.", neo);
        check(neoVersions.stream().map(ForgeInstaller.Release::version).toList().equals(java.util.List.of("21.1.10", "21.1.10-beta", "21.1.9")),
                "NeoForge numeric and prerelease sorting");
        System.out.println("Real Forge branch coordinates, numeric ordering, deduplication and NeoForge ordering passed");
    }

    private static void entry(ZipOutputStream zip, String name, String text) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        zip.closeEntry();
    }
}
