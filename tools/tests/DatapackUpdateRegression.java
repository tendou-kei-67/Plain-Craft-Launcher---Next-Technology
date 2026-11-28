package io.pclnt.minecraft;

import java.io.IOException;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.*;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.zip.*;
import javax.net.ssl.SSLSession;
import static io.pclnt.minecraft.CommunityResources.*;

class DatapackUpdateRegression {
    private static final URI DOWNLOAD = URI.create("https://fixture.invalid/pack.zip");
    private static final Instant OLD_DATE = Instant.parse("2025-12-16T05:16:39Z");
    private static final Instant NEW_DATE = Instant.parse("2026-03-14T13:44:26Z");
    private static final String VERSION = "1.21.11";
    public static void main(String[] args) throws Exception {
        var world = Files.createTempDirectory(Path.of("target"), "datapack-update-").toAbsolutePath();
        var folder = Files.createDirectory(world.resolve("datapacks"));
        byte[] oldBytes = zip("old"), newBytes = zip("new");
        var old = folder.resolve("previous.zip.disabled");
        Files.write(old, oldBytes);
        String oldSha = sha(oldBytes), newSha = sha(newBytes);
        String curseSha = "f".repeat(40);
        try (var http = new Fixture(newBytes, oldSha, newSha)) {
            var service = new CommunityResources(http, "fixture-key", http);
            var releases = service.datapackUpdates(List.of(installed(Source.MODRINTH, oldSha), installed(Source.CURSEFORGE, curseSha)), VERSION);
            if (!releases.unavailable().isEmpty() || !releases.candidates().get(oldSha).sha1().equals(newSha)
                    || !releases.candidates().get(curseSha).name().equals("curse.zip")) throw new AssertionError(releases);
            var oldRelease = new InstalledResource(installed(Source.MODRINTH, oldSha).project(), "2", NEW_DATE, oldSha);
            if (!service.datapackUpdates(List.of(oldRelease), VERSION).candidates().isEmpty()) throw new AssertionError("Existing release offered");
            var input = archive(world, old);
            var update = releases.candidates().get(oldSha);
            var candidate = new WorldDatapacks.Update(input, oldSha, update);
            var destination = folder.resolve("new.zip.disabled");
            Files.writeString(destination, "collision");
            var bad = WorldDatapacks.update(world, List.of(candidate), service, ignored -> {});
            if (bad.batch().changed() != 0 || !Files.readString(destination).equals("collision")) throw new AssertionError("Overwrote collision");
            sameBytes(old, oldBytes);
            Files.delete(destination);
            try (var session = FileChannel.open(world.resolve("session.lock"), StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
                 var lock = session.lock()) {
                var locked = WorldDatapacks.update(world, List.of(candidate), service, ignored -> {});
                if (locked.batch().changed() != 0) throw new AssertionError("Updated running game");
                sameBytes(old, oldBytes);
            }
            var forged = new CommunityResources.File("bad", update.name(), DOWNLOAD, newBytes.length, "0".repeat(40), List.of(VERSION),
                    List.of("datapack"), ReleaseType.RELEASE, "bad", List.of(), NEW_DATE);
            if (WorldDatapacks.update(world, List.of(new WorldDatapacks.Update(input, oldSha, forged)), service, ignored -> {}).batch().changed() != 0) {
                throw new AssertionError("Invalid checksum was accepted");
            }
            sameBytes(old, oldBytes);
            var stale = new WorldDatapacks.Update(input, "1".repeat(40), update);
            if (WorldDatapacks.update(world, List.of(stale), service, ignored -> {}).batch().changed() != 0) throw new AssertionError("Stale update");
            sameBytes(old, oldBytes);
            var completed = new ArrayList<Integer>();
            var result = WorldDatapacks.update(world, List.of(stale, candidate), service, completed::add);
            if (result.batch().changed() != 1 || result.batch().failures().size() != 1 || Files.exists(old)
                    || !completed.equals(List.of(1,2))) throw new AssertionError(result);
            sameBytes(destination, newBytes);
            if (result.backups().size() != 1) throw new AssertionError("Headless update should preserve original backup");
            sameBytes(result.backups().getFirst(), oldBytes);
            var same = folder.resolve("new.zip");
            Files.move(destination, same);
            var sameName = new File("next", "new.zip", DOWNLOAD, oldBytes.length, oldSha, List.of(VERSION),
                    List.of("datapack"), ReleaseType.RELEASE, "newer", List.of(), NEW_DATE.plusSeconds(60));
            http.bytes = oldBytes;
            var sameResult = WorldDatapacks.update(world, List.of(new WorldDatapacks.Update(archive(world, same), newSha, sameName)), service, ignored -> {});
            if (sameResult.batch().changed() != 1) throw new AssertionError(sameResult);
            sameBytes(same, oldBytes);
        }
        System.out.println("Modrinth and CurseForge version filters, date/hash checks, locked save, collision, checksum and stale-source protection, partial results, backup and disabled state verified");
    }
    private static InstalledResource installed(Source source, String sha) {
        var id = source == Source.MODRINTH ? "Example1" : "69";
        return new InstalledResource(new Project(source, id, "Project", "", null, null, List.of(), List.of(), 0, "", ""),
                "1", OLD_DATE, sha);
    }
    private static WorldDatapacks.Archive archive(Path world, Path path) throws IOException {
        return WorldDatapacks.describe(world).stream().filter(a -> path.equals(a.path())).findFirst().orElseThrow();
    }
    private static byte[] zip(String description) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var file = new ZipOutputStream(bytes)) {
            file.putNextEntry(new ZipEntry("pack.mcmeta"));
            file.write(("{\"pack\":{\"pack_format\":92,\"description\":\"" + description + "\"}}").getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        return bytes.toByteArray();
    }
    private static String sha(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-1").digest(bytes));
    }
    private static void sameBytes(Path file, byte[] expected) throws IOException {
        if (!Arrays.equals(Files.readAllBytes(file), expected)) throw new AssertionError(file);
    }

    private static class Fixture extends RegressionHttpClient {
        byte[] bytes;
        final String original, updated;
        Fixture(byte[] bytes, String original, String updated) { this.bytes = bytes; this.original = original; this.updated = updated; }
        @Override @SuppressWarnings("unchecked")
        public <T> HttpResponse<T> send(HttpRequest request, HttpResponse.BodyHandler<T> handler) {
            String path = request.uri().getPath();
            if (path.endsWith("version_files/update")) {
                String body = """
                    {"%s":{"project_id":"Example1","name":"New edition","id":"Newfile1","date_published":"%s","game_versions":["1.21.11"],"loaders":["datapack"],"files":[{"filename":"new.zip","url":"https://fixture.invalid/pack.zip","primary":true,"size":%d,"hashes":{"sha1":"%s"}}]}}
                    """.formatted(original, NEW_DATE, bytes.length, updated);
                return result(request, (T)body);
            }
            if (!path.endsWith("/mods/69/files") || !request.uri().getQuery().contains("gameVersion=1.21.11")
                    || !"fixture-key".equals(request.headers().firstValue("x-api-key").orElse(""))) throw new AssertionError(request.uri());
            String body = """
                {"data":[{"id":8,"fileName":"wrong.zip","fileLength":%d,"downloadUrl":"https://fixture.invalid/pack.zip","hashes":[{"algo":1,"value":"%s"}],"gameVersions":["1.21.10"],"fileDate":"2026-11-15T15:04:08Z"},{"id":7,"fileName":"curse.zip","fileLength":%d,"downloadUrl":"https://fixture.invalid/pack.zip","hashes":[{"algo":1,"value":"%s"}],"gameVersions":["1.21.11"],"fileDate":"%s"}],"pagination":{"index":0,"resultCount":2,"totalCount":2}}
                """.formatted(bytes.length,updated,bytes.length,updated,NEW_DATE);
            return result(request, (T)body);
        }
        @Override public <T> CompletableFuture<HttpResponse<T>> sendAsync(HttpRequest request, HttpResponse.BodyHandler<T> handler) {
            if (!DOWNLOAD.equals(request.uri())) throw new AssertionError(request.uri());
            var info = new HttpResponse.ResponseInfo() {
                public int statusCode(){return 200;}
                public HttpHeaders headers(){return HttpHeaders.of(Map.of("Content-Length",List.of(Integer.toString(bytes.length))), (a,b)->true);}
                public Version version(){return Version.HTTP_1_1;}
            };
            var subscriber = handler.apply(info);
            subscriber.onSubscribe(new java.util.concurrent.Flow.Subscription() {
                public void request(long n) {}
                public void cancel() {}
            });
            subscriber.onNext(List.of(ByteBuffer.wrap(bytes)));
            subscriber.onComplete();
            return subscriber.getBody().toCompletableFuture().thenApply(value -> result(request,value));
        }
        private static <T> HttpResponse<T> result(HttpRequest request, T body) {
            return new HttpResponse<T>() {
                public int statusCode(){return 200;}
                public HttpRequest request(){return request;}
                public Optional<HttpResponse<T>> previousResponse(){return Optional.empty();}
                public HttpHeaders headers(){return HttpHeaders.of(Map.of(), (a,b)->true);}
                public T body(){return body;}
                public Optional<SSLSession> sslSession(){return Optional.empty();}
                public URI uri(){return request.uri();}
                public HttpClient.Version version(){return HttpClient.Version.HTTP_1_1;}
            };
        }
    }
}
