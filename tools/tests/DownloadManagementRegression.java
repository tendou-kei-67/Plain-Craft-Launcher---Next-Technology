package io.pclnt.minecraft;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.concurrent.TimeUnit;

public final class DownloadManagementRegression {
    public static void main(String[] args) throws Exception {
        var official = URI.create("https://piston-data.mojang.com/v1/objects/abcdef/client.jar");
        check(DownloadMirrors.isMirror(DownloadMirrors.sources(official, 0).getFirst()), "Expected mirror first");
        check(DownloadMirrors.sources(official, 1).getFirst().equals(official), "Expected official first");
        check(DownloadMirrors.sources(official, 2).equals(java.util.List.of(official)), "Unexpected mirrors with official selected");
        var preferences = new DownloadPreferences(0, 0, 0, 1, 8);
        check(preferences.configure(HttpRequest.newBuilder(official)).build().version().orElseThrow()
                == HttpClient.Version.HTTP_1_1, "HTTP preference did not reach request");

        var bytes = new byte[256 * 1024];
        new java.util.Random(1).nextBytes(bytes);
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/download", exchange -> {
            try (exchange) {
                exchange.sendResponseHeaders(200, bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        server.start();
        var work = Files.createTempDirectory(Path.of("target"), "download-limit-");
        var file = work.resolve("limited.bin");
        var url = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/download");
        var request = HttpRequest.newBuilder(url).timeout(Duration.ofSeconds(10)).build();
        try (var client = HttpClient.newHttpClient()) {
            TaskIo.setDownloadSpeedLimit(128 * 1024);
            long start = System.nanoTime();
            var result = client.sendAsync(request, TaskIo.download(file, file)).get(12, TimeUnit.SECONDS);
            check(result.statusCode() == 200 && Arrays.equals(bytes, Files.readAllBytes(file)), "Limited download data mismatch");
            check(System.nanoTime() - start >= Duration.ofMillis(1300).toNanos(), "Download did not respect speed limit");
            TaskIo.setDownloadSpeedLimit(0);
            result = client.sendAsync(request, TaskIo.download(file, file)).get(8, TimeUnit.SECONDS);
            check(result.statusCode() == 200 && Arrays.equals(bytes, Files.readAllBytes(file)), "Unlimited download data mismatch");
        } finally {
            TaskIo.setDownloadSpeedLimit(0);
            server.stop(0);
        }
        System.out.println("Download source order, HTTP version and a complete rate-limited transfer passed");
    }

    private static void check(boolean condition, String detail) {
        if (!condition) throw new AssertionError(detail);
    }
}
