package io.pclnt.minecraft;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.util.ArrayList;
import java.util.List;

final class CleanroomCatalog {
    static final String GAME = "1.12.2";
    private static final String RELEASES = "https://api.github.com/repos/CleanroomMC/Cleanroom/releases";
    private static final String ASSETS = ForgeInstaller.Distribution.CLEANROOM.repository;

    private CleanroomCatalog() {}

    static boolean validTag(String tag) {
        return tag.matches("[0-9]+(?:\\.[0-9]+){1,3}(?:-[A-Za-z0-9][A-Za-z0-9.-]*)?");
    }

    static List<ForgeInstaller.Release> releases(HttpClient client, String game) throws IOException, InterruptedException {
        if (!GAME.equals(game)) return List.of();
        var result = DownloadMirrors.read(client, URI.create(RELEASES + "?per_page=100"),
                body -> parse(JsonParser.parseString(body).getAsJsonArray()));
        if (result == null) throw new IOException("找不到 Cleanroom 版本列表");
        return result;
    }

    static List<ForgeInstaller.Release> parse(JsonArray releases) {
        var result = new ArrayList<ForgeInstaller.Release>();
        for (var entry : releases) {
            if (!(entry instanceof JsonObject release) || (release.has("draft") && release.get("draft").getAsBoolean())) continue;
            String tag = VanillaInstaller.string(release, "tag_name");
            if (!validTag(tag)) continue;
            String name = "cleanroom-" + tag + "-installer.jar";
            for (var value : VanillaInstaller.array(release, "assets")) {
                if (!(value instanceof JsonObject asset) || !name.equals(VanillaInstaller.string(asset, "name"))) continue;
                if (!(ASSETS + tag + "/" + name).equals(VanillaInstaller.string(asset, "browser_download_url"))) continue;
                long size = asset.has("size") ? asset.get("size").getAsLong() : -1;
                if (size < 64 * 1024 || size > 128L * 1024 * 1024) continue;
                String hash = VanillaInstaller.string(asset, "digest");
                if (!hash.isBlank() && !hash.matches("sha256:[a-fA-F0-9]{64}")) continue;
                // Older GitHub releases can have no digest. The exact official URL and asset size still apply.
                result.add(new ForgeInstaller.Release(ForgeInstaller.Distribution.CLEANROOM, tag, tag,
                        hash.isBlank() ? "" : hash.substring(7), size));
                break;
            }
        }
        return List.copyOf(result);
    }

    static String version(JsonObject metadata) {
        for (var entry : VanillaInstaller.array(metadata, "libraries")) {
            if (!(entry instanceof JsonObject library)) continue;
            String[] name = VanillaInstaller.string(library, "name").split(":", 4);
            if (name.length >= 3 && "com.cleanroommc".equals(name[0]) && "cleanroom".equals(name[1])) return name[2];
        }
        return "";
    }
}
