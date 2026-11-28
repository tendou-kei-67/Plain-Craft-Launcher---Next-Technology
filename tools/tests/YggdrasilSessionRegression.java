package io.pclnt.minecraft;

import com.google.gson.*;
import java.io.IOException;
import java.net.*;
import java.net.http.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import javax.net.ssl.SSLSession;

/** Offline authentication and actual protected-file regression; fixture credentials only. */
public final class YggdrasilSessionRegression {
    public static final String UUID_A = "00000000000040008000000000000001";
    public static final String UUID_B = "00000000000040008000000000000002";
    public static final URI API = URI.create("https://fixture.invalid/api/yggdrasil/");
    static final String ROLE = "{\"id\":\"" + UUID_A + "\",\"name\":\"Fixture\"}";
    static void check(boolean value, String message) { if (!value) throw new AssertionError(message); }
    static JsonObject json(String text) { return JsonParser.parseString(text).getAsJsonObject(); }
    @FunctionalInterface interface Io { void run() throws Exception; }
    static void rejected(Io action, String message) throws Exception {
        try { action.run(); throw new AssertionError(message); } catch (IOException expected) {}
    }

    public static Yggdrasil.Session session(String name, String token) {
        var role = new Yggdrasil.Character(UUID_A, name);
        return new Yggdrasil.Session(API, token, "client-fixture", role, List.of(role));
    }
    public static MicrosoftLogin.Session microsoftSession(String name, String refresh) {
        return new MicrosoftLogin.Session(name, UUID_A, "", refresh, "", java.time.Instant.EPOCH);
    }
    public static Yggdrasil appearanceService() {
        return new Yggdrasil(new Fixture() {
            @Override protected Reply reply(HttpRequest request, JsonObject body) {
                check(request.method().equals("GET") && request.uri().toString().equals(API + "sessionserver/session/minecraft/profile/" + UUID_A),
                        "Unexpected appearance request");
                return new Reply(200, ROLE);
            }
        });
    }

    public static void main(String[] args) throws Exception {
        check(Yggdrasil.server(API + "authserver/").equals(API), "authserver suffix was duplicated");
        check(Yggdrasil.server(API + "AuthServer").equals(API), "case-insensitive authserver suffix");
        for (String invalid : List.of("http://fixture.invalid/api", "https://user:password@fixture.invalid/api", "https://fixture.invalid/api?q=x")) {
            try { Yggdrasil.server(invalid); throw new AssertionError("Unsafe server accepted"); } catch (IllegalArgumentException expected) {}
        }
        var root = Files.createTempDirectory(Path.of("target"), "account-session-regression-");
        var profile = new PlayerProfile(UUID.randomUUID(), "Fixture", UUID_A, API.toString());
        var cache = new YggdrasilTokenCache(root);
        var initial = session("Fixture", "access-fixture");
        cache.save(profile, initial);
        var file = root.resolve("yggdrasil-sessions").resolve(profile.id() + ".token");
        if (com.sun.jna.Platform.isWindows()) {
            check(!new String(Files.readAllBytes(file), StandardCharsets.ISO_8859_1).contains("access-fixture"), "Raw token in DPAPI file");
        } else {
            check(Files.getPosixFilePermissions(file).equals(java.nio.file.attribute.PosixFilePermissions.fromString("rw-------")), "Token permissions");
        }
        var restored = new YggdrasilTokenCache(root).read(profile);
        check(restored != null && restored.server().equals(API) && restored.selected().id().equals(UUID_A)
                && restored.accessToken().equals("access-fixture") && restored.clientToken().equals("client-fixture"), "Session restart round trip");

        var otherId = new PlayerProfile(UUID.randomUUID(), "Fixture", UUID_A, API.toString());
        Files.copy(file, root.resolve("yggdrasil-sessions").resolve(otherId.id() + ".token"));
        rejected(() -> cache.read(otherId), "Copied token was accepted for a different profile");
        rejected(() -> cache.read(new PlayerProfile(profile.id(), "Fixture", UUID_A, "https://other.invalid/api/")), "Other server accepted");
        rejected(() -> cache.read(new PlayerProfile(profile.id(), "OtherRole", UUID_B, API.toString())), "Other role accepted");
        rejected(() -> cache.save(new PlayerProfile(profile.id(), "OtherRole", UUID_B, API.toString()), initial), "Wrong role save accepted");
        check(cache.read(profile).accessToken().equals("access-fixture"), "Rejected save changed stored session");

        try (var http = new Fixture()) {
            http.add("validate", 204, "", body -> check(body.get("accessToken").getAsString().equals("access-fixture"), "Wrong validate token"));
            var auth = new Yggdrasil(http);
            check(auth.forLaunch(restored) == restored && http.pending.isEmpty(), "Valid token was refreshed unnecessarily");
            http.add("validate", 403, "{}", body -> {});
            http.add("refresh", 200, "{\"accessToken\":\"renewed-fixture\",\"selectedProfile\":{\"id\":\"" + UUID_A + "\",\"name\":\"Renamed\"}}", body -> {
                check(body.get("clientToken").getAsString().equals("client-fixture"), "Client token not retained");
                check(!body.has("password") && !body.has("username") && !body.has("selectedProfile"), "Refresh sent credentials or reassigned bound role");
            });
            var renewed = auth.forLaunch(restored);
            check(renewed.selected().name().equals("Renamed") && renewed.clientToken().equals("client-fixture"), "Refresh lost role name/client token");
            cache.save(profile, renewed);
            check(new YggdrasilTokenCache(root).read(profile).accessToken().equals("renewed-fixture"), "Rotated token not saved");
            http.add("validate", 403, "{}", body -> {});
            http.add("refresh", 403, "{}", body -> {});
            try { auth.forLaunch(renewed); throw new AssertionError("Invalid token accepted"); }
            catch (Yggdrasil.ReauthenticationRequiredException expected) {}
            http.add("validate", 503, "{}", body -> {});
            http.add("refresh", 503, "{}", body -> {});
            try { auth.forLaunch(renewed); throw new AssertionError("Server outage accepted"); }
            catch (Yggdrasil.ReauthenticationRequiredException wrong) { throw new AssertionError("Outage treated as invalid credentials", wrong); }
            catch (IOException expected) {}
            for (int failure : new int[] { 503, -1 }) {
                http.add("validate", failure, "{}", body -> {});
                http.add("refresh", 200, "{\"accessToken\":\"recovered-fixture\",\"selectedProfile\":" + ROLE + "}", body -> {});
                check(auth.forLaunch(renewed).accessToken().equals("recovered-fixture"), "Validation failure prevented refresh");
            }
            http.add("validate", -2, "{}", body -> {});
            try { auth.forLaunch(renewed); throw new AssertionError("Interruption swallowed"); } catch (InterruptedException expected) {}
            http.add("validate", 403, "{}", body -> {});
            http.add("refresh", 200, "{\"accessToken\":\"other-fixture\",\"selectedProfile\":{\"id\":\"" + UUID_B + "\",\"name\":\"OtherRole\"}}", body -> {});
            rejected(() -> auth.forLaunch(renewed), "Refresh switched role silently");

            http.add("authenticate", 200, "{\"accessToken\":\"unbound-fixture\",\"clientToken\":\"client-fixture\",\"availableProfiles\":[" + ROLE + "]}", body -> {
                check(body.get("username").getAsString().equals("fixture-user") && body.get("password").getAsString().equals("fixture-password"), "Login body");
            });
            var unbound = auth.login(URI.create(API + "authserver/"), "fixture-user", "fixture-password");
            rejected(() -> cache.save(profile, unbound), "Unbound login persisted");
            http.add("refresh", 200, "{\"accessToken\":\"bound-fixture\",\"selectedProfile\":" + ROLE + "}", body ->
                    check(body.getAsJsonObject("selectedProfile").get("id").getAsString().equals(UUID_A), "Selection missing role"));
            check(auth.choose(unbound, unbound.characters().getFirst()).selected().id().equals(UUID_A), "Role selection failed");
            check(http.pending.isEmpty(), "Unconsumed requests");
        }

        cache.remove(profile.id());
        check(cache.read(profile) == null, "Removed token restored");
        cache.save(profile, initial);
        Files.writeString(file, "corrupted-session");
        rejected(() -> cache.read(profile), "Corruption accepted");
        check(Files.readString(file).equals("corrupted-session"), "Read failure overwrote original file");

        var ms = new PlayerProfile(UUID.fromString("00000000-0000-4000-8000-000000000001"), "Fixture", UUID_A, "", true);
        if (args.length > 0) {
            var old = new MicrosoftTokenCache(Path.of(args[0])).read(ms);
            check(old != null && !old.hasAccessToken() && old.refreshToken().equals("old-refresh-fixture"), "Previous-build Microsoft cache incompatible");
        }
        var msCache = new MicrosoftTokenCache(root);
        var msSession = new MicrosoftLogin.Session("Fixture", UUID_A, "ms-access", "ms-refresh-fixture", "", java.time.Instant.EPOCH);
        msCache.save(ms.id(), msSession);
        check(new MicrosoftTokenCache(root).read(ms).refreshToken().equals("ms-refresh-fixture"), "Microsoft cache round trip");
        msCache.remove(ms.id());
        check(msCache.read(ms) == null, "Removed Microsoft token restored");
        System.out.println("PASS: protected account restart, identity binding, validate/refresh, role selection, expiration, outage and Microsoft compatibility");
    }

    protected record Reply(int status, String body) {}
    record Expected(String method, Reply reply, java.util.function.Consumer<JsonObject> inspect) {}
    public static class Fixture extends RegressionHttpClient {
        final ArrayDeque<Expected> pending = new ArrayDeque<>();
        void add(String method, int status, String body, java.util.function.Consumer<JsonObject> inspect) {
            pending.add(new Expected(method, new Reply(status, body), inspect));
        }
        protected Reply reply(HttpRequest request, JsonObject body) {
            var expected = pending.removeFirst();
            check(request.uri().equals(API.resolve("authserver/" + expected.method())), "Wrong auth endpoint: " + request.uri());
            check(request.method().equals("POST"), "Wrong auth HTTP method");
            expected.inspect().accept(body);
            return expected.reply();
        }
        @SuppressWarnings("unchecked")
        @Override public <T> HttpResponse<T> send(HttpRequest request, HttpResponse.BodyHandler<T> handler)
                throws IOException, InterruptedException {
            var body = new java.io.ByteArrayOutputStream();
            request.bodyPublisher().ifPresent(publisher -> publisher.subscribe(new java.util.concurrent.Flow.Subscriber<ByteBuffer>() {
                public void onSubscribe(java.util.concurrent.Flow.Subscription subscription) { subscription.request(Long.MAX_VALUE); }
                public void onNext(ByteBuffer item) { var bytes = new byte[item.remaining()]; item.get(bytes); body.writeBytes(bytes); }
                public void onError(Throwable failure) { throw new AssertionError(failure); }
                public void onComplete() {}
            }));
            var result = reply(request, body.size() == 0 ? new JsonObject() : json(body.toString(StandardCharsets.UTF_8)));
            if (result.status() == -1) throw new IOException("Fixture connection unavailable");
            if (result.status() == -2) throw new InterruptedException("Fixture interrupted");
            return new HttpResponse<T>() {
                public int statusCode() { return result.status(); }
                public HttpRequest request() { return request; }
                public Optional<HttpResponse<T>> previousResponse() { return Optional.empty(); }
                public HttpHeaders headers() { return HttpHeaders.of(Map.of(), (a,b) -> true); }
                public T body() { return (T) result.body(); }
                public Optional<SSLSession> sslSession() { return Optional.empty(); }
                public URI uri() { return request.uri(); }
                public HttpClient.Version version() { return HttpClient.Version.HTTP_1_1; }
            };
        }
    }
}
