package io.pclnt.minecraft;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

/** Persists only a bound role's session tokens; account passwords are never stored. */
public final class YggdrasilTokenCache {
    private final ProtectedTokenStore store;

    public YggdrasilTokenCache(Path data) { store = new ProtectedTokenStore(data.resolve("yggdrasil-sessions")); }

    public Yggdrasil.Session read(PlayerProfile profile) throws IOException {
        if (!profile.thirdParty()) return null;
        byte[] bytes = store.read(profile.id());
        if (bytes == null) return null;
        try {
            var json = JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8)).getAsJsonObject();
            String server = VanillaInstaller.string(json, "server");
            String uuid = VanillaInstaller.string(json, "uuid");
            if (!profile.id().toString().equals(VanillaInstaller.string(json, "profileId"))
                    || !profile.server().equals(Yggdrasil.server(server).toString()) || !profile.uuid().equalsIgnoreCase(uuid)) {
                throw new IOException("第三方会话与此档案不符");
            }
            var role = new Yggdrasil.Character(uuid, VanillaInstaller.string(json, "name"));
            return new Yggdrasil.Session(URI.create(profile.server()), VanillaInstaller.string(json, "accessToken"),
                    VanillaInstaller.string(json, "clientToken"), role, List.of(role));
        } catch (RuntimeException failure) {
            throw new IOException("无效的第三方会话文件", failure);
        } finally { Arrays.fill(bytes, (byte) 0); }
    }

    public void save(PlayerProfile profile, Yggdrasil.Session session) throws IOException {
        if (!profile.thirdParty() || session.selected() == null || !profile.uuid().equalsIgnoreCase(session.selected().id())
                || !profile.server().equals(session.server().toString())) throw new IOException("第三方会话与此档案不符");
        var json = new JsonObject();
        json.addProperty("profileId", profile.id().toString());
        json.addProperty("server", session.server().toString());
        json.addProperty("uuid", session.selected().id());
        json.addProperty("name", session.selected().name());
        json.addProperty("accessToken", session.accessToken());
        json.addProperty("clientToken", session.clientToken());
        byte[] bytes = json.toString().getBytes(StandardCharsets.UTF_8);
        try { store.save(profile.id(), bytes); }
        finally { Arrays.fill(bytes, (byte) 0); }
    }

    public void remove(UUID id) throws IOException { store.remove(id); }
}
