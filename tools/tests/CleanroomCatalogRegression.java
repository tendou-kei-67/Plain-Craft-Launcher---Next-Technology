package io.pclnt.minecraft;

import com.google.gson.JsonParser;
import java.nio.file.Files;
import java.nio.file.Path;

/** Checks the official release envelope and metadata without running the installer. */
public final class CleanroomCatalogRegression {
    public static void main(String[] args) throws Exception {
        var samples = Path.of(args[0]);
        var source = JsonParser.parseString(Files.readString(samples.resolve("releases.json"))).getAsJsonArray();
        var releases = CleanroomCatalog.parse(source);
        var latest = releases.stream().filter(release -> release.version().equals("0.7.16-alpha")).findFirst().orElseThrow();
        var jar = samples.resolve("cleanroom-" + latest.version() + "-installer.jar");
        check(latest.size() == Files.size(jar), "Wrong release asset size");
        check(latest.sha256().equals(VanillaInstaller.fileHash(jar, "SHA-256")), "Wrong published SHA-256");
        var profile = ForgeInstaller.installerProfile(jar, "1.12.2");
        check(!profile.legacy(), "Cleanroom misclassified as a legacy Forge profile");
        check(CleanroomCatalog.version(profile.version()).equals(latest.version()), "Wrong declared Cleanroom version");
        check(profile.version().getAsJsonObject("javaVersion").get("majorVersion").getAsInt() == 25, "Java version lost");
        try {
            ForgeInstaller.installerProfile(jar, "1.20.1");
            throw new AssertionError("Unrelated Minecraft version accepted");
        } catch (java.io.IOException expected) { }

        var tampered = JsonParser.parseString("""
                [{"tag_name":"0.7.16-alpha","assets":[{"name":"cleanroom-0.7.16-alpha-installer.jar",
                  "size":15336798,"browser_download_url":"https://unrelated.invalid/cleanroom-0.7.16-alpha-installer.jar"}]}]
                """).getAsJsonArray();
        check(CleanroomCatalog.parse(tampered).isEmpty(), "Unrelated release URL accepted");
        try (var http = new RegressionHttpClient() {}) {
            var root = Files.createTempDirectory(Path.of("target"), "cleanroom-metadata-");
            var vanilla = new VanillaInstaller(http, root);
            var instance = vanilla.instance("RenamedCleanroom");
            var standalone = profile.version().deepCopy();
            standalone.addProperty("id", instance.id());
            VanillaInstaller.publishVersion(instance, standalone);
            check(vanilla.describe(instance).gameVersion().equals("1.12.2"), "Renamed instance lost Minecraft version");
            check(vanilla.describe(instance).loaders().contains("Cleanroom"), "Cleanroom missing from instance summary");
            var libraries = VanillaInstaller.array(vanilla.launchVersion(instance).metadata(), "libraries");
            check(libraries.equals(VanillaInstaller.array(standalone, "libraries")), "Standalone native entries were lost");
            checkPlatform(libraries, "Windows 11", "amd64", "natives-windows");
            checkPlatform(libraries, "Mac OS X", "aarch64", "natives-macos-arm64");
            checkPlatform(libraries, "Linux", "x86_64", "natives-linux");
            check(new ForgeInstaller(http, vanilla).releases(ForgeInstaller.Distribution.CLEANROOM, "1.20.1").isEmpty(),
                    "Unsupported game was sent to Cleanroom catalog");
        }
        System.out.println("PASS: Cleanroom official installer checksum, Java 25, version binding, URL and renamed metadata");
    }

    private static void checkPlatform(com.google.gson.JsonArray libraries, String os, String arch, String classifier) throws Exception {
        String previousOs = System.getProperty("os.name");
        String previousArch = System.getProperty("os.arch");
        try {
            System.setProperty("os.name", os);
            System.setProperty("os.arch", arch);
            int count = 0;
            for (var entry : libraries) {
                var library = entry.getAsJsonObject();
                if (!VanillaInstaller.string(library, "name").startsWith("org.lwjgl:lwjgl:") || !VanillaInstaller.libraryApplies(library)) continue;
                var nativeFile = VanillaInstaller.nativeDownload(library);
                if (nativeFile == null) continue;
                count++;
                check(VanillaInstaller.string(nativeFile, "path").endsWith("-" + classifier + ".jar"), "Wrong native path for " + os);
                check(VanillaInstaller.string(nativeFile, "sha1").matches("[0-9a-f]{40}"), "Missing native checksum");
            }
            check(count == 1, "Expected exactly one LWJGL core native for " + os + " / " + arch);
        } finally {
            System.setProperty("os.name", previousOs);
            System.setProperty("os.arch", previousArch);
        }
    }

    private static void check(boolean value, String message) { if (!value) throw new AssertionError(message); }
}
