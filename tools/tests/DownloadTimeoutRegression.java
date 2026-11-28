package io.pclnt.minecraft;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.*;
import java.nio.file.*;
import java.util.concurrent.*;

public final class DownloadTimeoutRegression {
    public static void main(String[] args) throws Exception {
        Path work = Files.createTempDirectory(Path.of("target"), "download-timeout-regression-");
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var threads = Executors.newVirtualThreadPerTaskExecutor();
        server.setExecutor(threads);
        server.createContext("/progress", exchange -> {
            try (exchange) {
                exchange.sendResponseHeaders(200, 8 * 8192);
                for (int i = 0; i < 8; i++) {
                    exchange.getResponseBody().write(new byte[8192]);
                    exchange.getResponseBody().flush();
                    try { Thread.sleep(300); } catch (InterruptedException error) { return; }
                }
            }
        });
        server.createContext("/stall", exchange -> {
            try (exchange) {
                exchange.sendResponseHeaders(200, 100);
                exchange.getResponseBody().write(1);
                exchange.getResponseBody().flush();
                try { Thread.sleep(6000); } catch (InterruptedException error) { return; }
            } catch (IOException expected) { }
        });
        server.start();
        try (var client = HttpClient.newHttpClient()) {
            var installer = new VanillaInstaller(client, work);
            var download = VanillaInstaller.class.getDeclaredMethod("download", HttpRequest.class, Path.class, Path.class, int.class);
            download.setAccessible(true);
            Path pending = Files.createFile(work.resolve("progress.part"));
            URI base = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
            var result = (HttpResponse<?>)download.invoke(installer, HttpRequest.newBuilder(base.resolve("/progress")).build(),
                    pending, work.resolve("target.bin"), 1);
            if (result.statusCode() != 200 || Files.size(pending) != 8 * 8192)
                throw new AssertionError("Advancing download failed across multiple timeout intervals");
            long started = System.nanoTime();
            try {
                download.invoke(installer, HttpRequest.newBuilder(base.resolve("/stall")).build(), pending, work.resolve("stall.bin"), 1);
                throw new AssertionError("Stalled download did not time out");
            } catch (InvocationTargetException error) {
                if (!(error.getCause() instanceof IOException) || !error.getCause().getMessage().contains("超时")) throw error;
            }
            if (System.nanoTime() - started > TimeUnit.SECONDS.toNanos(4)) throw new AssertionError("Stalled transfer not cancelled promptly");
            var cancelled = new CompletableFuture<Boolean>();
            var thread = Thread.startVirtualThread(() -> {
                try {
                    download.invoke(installer, HttpRequest.newBuilder(base.resolve("/stall")).build(), pending, work.resolve("cancel.bin"), 30);
                    cancelled.complete(false);
                } catch (InvocationTargetException error) {
                    cancelled.complete(error.getCause() instanceof InterruptedException);
                } catch (Exception error) { cancelled.completeExceptionally(error); }
            });
            Thread.sleep(200);
            thread.interrupt();
            if (!cancelled.get(3, TimeUnit.SECONDS)) throw new AssertionError("Cancellation lost interruption");
            System.out.println("Advancing transfers, stalled transfers and explicit cancellation passed");
        } finally {
            server.stop(0);
            threads.shutdownNow();
        }
    }
}
