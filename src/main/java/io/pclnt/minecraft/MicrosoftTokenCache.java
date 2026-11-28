package io.pclnt.minecraft;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Arrays;
import java.util.UUID;

/** Keeps refresh tokens separate from the public parts of player profiles. */
public final class MicrosoftTokenCache {
    private final ProtectedTokenStore store;

    public MicrosoftTokenCache(Path data) { store = new ProtectedTokenStore(data.resolve("microsoft-sessions")); }

    public MicrosoftLogin.Session read(PlayerProfile profile) throws IOException {
        byte[] bytes = store.read(profile.id());
        if (bytes == null) return null;
        try {
            String token = new String(bytes, StandardCharsets.UTF_8);
            return token.isBlank() ? null : new MicrosoftLogin.Session(profile.name(), profile.uuid(), "", token, "", Instant.EPOCH);
        } finally { Arrays.fill(bytes, (byte) 0); }
    }

    public void save(UUID id, MicrosoftLogin.Session session) throws IOException {
        if (session.refreshToken().isBlank()) return;
        byte[] bytes = session.refreshToken().getBytes(StandardCharsets.UTF_8);
        try { store.save(id, bytes); }
        finally { Arrays.fill(bytes, (byte) 0); }
    }

    public void remove(UUID id) throws IOException { store.remove(id); }
}
