package io.pclnt.ui;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.pclnt.minecraft.PlayerProfile;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

final class HmclProfiles {
    private HmclProfiles() {}

    static Path accountFile() {
        Path home = Path.of(System.getProperty("user.home"));
        if (com.sun.jna.Platform.isWindows()) {
            home = Path.of(System.getenv().getOrDefault("APPDATA", home.resolve("AppData/Roaming").toString()));
        }
        return home.resolve(".hmcl/accounts.json");
    }

    static List<PlayerProfile> read(Path file) throws IOException {
        return readArray(file).asList().stream().map(HmclProfiles::decode)
                .filter(java.util.Objects::nonNull).toList();
    }

    static int export(Path file, List<PlayerProfile> profiles) throws IOException {
        JsonArray accounts = Files.notExists(file) ? new JsonArray() : readArray(file);
        var existing = new java.util.HashSet<String>();
        for (JsonElement entry : accounts) {
            PlayerProfile profile = decode(entry);
            if (profile != null) existing.add(identity(profile));
        }
        int added = 0;
        for (PlayerProfile profile : profiles) {
            if (!existing.add(identity(profile))) continue;
            accounts.add(encode(profile));
            added++;
        }
        if (added == 0) return 0;

        Files.createDirectories(file.getParent());
        Path temporary = Files.createTempFile(file.getParent(), ".pclnt-accounts-", ".json");
        try {
            try (var writer = Files.newBufferedWriter(temporary)) {
                new GsonBuilder().setPrettyPrinting().create().toJson(accounts, writer);
            }
            try {
                Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (java.nio.file.AtomicMoveNotSupportedException ignored) {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
        return added;
    }

    static String identity(PlayerProfile profile) {
        return (profile.microsoft() ? "microsoft" : profile.server()) + "|" + profile.uuid().toLowerCase(Locale.ROOT);
    }

    private static JsonArray readArray(Path file) throws IOException {
        if (Files.size(file) > 8 * 1024 * 1024) throw new IOException("HMCL 档案文件过大");
        try (var reader = Files.newBufferedReader(file)) {
            JsonElement accounts = JsonParser.parseReader(reader);
            if (accounts.isJsonArray()) return accounts.getAsJsonArray();
            throw new IOException("HMCL 档案文件格式无效");
        } catch (com.google.gson.JsonParseException invalid) {
            throw new IOException("HMCL 档案文件格式无效", invalid);
        }
    }

    private static PlayerProfile decode(JsonElement entry) {
        if (!entry.isJsonObject()) return null;
        JsonObject account = entry.getAsJsonObject();
        try {
            String type = value(account, "type");
            String uuid = value(account, "uuid").replace("-", "");
            return switch (type) {
                case "microsoft" -> new PlayerProfile(UUID.randomUUID(), value(account, "displayName"), uuid, "", true);
                case "authlibInjector" -> {
                    String server = value(account, "serverBaseURL");
                    yield server.isBlank() ? null : new PlayerProfile(UUID.randomUUID(), value(account, "displayName"),
                            uuid, server, false, value(account, "username"));
                }
                case "offline" -> {
                    String name = value(account, "username");
                    yield new PlayerProfile(UUID.randomUUID(), name, uuid.isEmpty() ? PlayerProfile.standardUuid(name) : uuid);
                }
                default -> null;
            };
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    private static JsonObject encode(PlayerProfile profile) {
        var account = new JsonObject();
        account.addProperty("uuid", profile.uuid());
        if (profile.microsoft()) {
            account.addProperty("type", "microsoft");
            account.addProperty("displayName", profile.name());
            account.addProperty("tokenType", "Bearer");
            account.addProperty("accessToken", "");
            account.addProperty("notAfter", 1743779140286L);
        } else if (profile.thirdParty()) {
            account.addProperty("type", "authlibInjector");
            account.addProperty("serverBaseURL", profile.server());
            account.addProperty("displayName", profile.name());
            account.addProperty("username", profile.loginName().isBlank() ? profile.name() : profile.loginName());
            account.addProperty("clientToken", UUID.randomUUID().toString().replace("-", ""));
        } else {
            account.addProperty("type", "offline");
            account.addProperty("username", profile.name());
        }
        return account;
    }

    private static String value(JsonObject account, String key) {
        var value = account.get(key);
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()
                ? value.getAsString() : "";
    }
}
