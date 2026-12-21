package io.pclnt.ui;

import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import javafx.application.Platform;
import javafx.beans.property.SimpleObjectProperty;
import javafx.scene.image.Image;

/** One set of image requests per rendered home. Only decoded pictures enter the cache. */
final class HomeImages implements AutoCloseable {
    private static final int MAX_BYTES = 12 * 1024 * 1024;
    private static final Duration CACHE_AGE = Duration.ofDays(7);
    private static final String PACK = "pack://application:,,,/images/";
    private static final System.Logger LOG = System.getLogger(HomeImages.class.getName());
    private final Path directory;
    private final URI origin;
    private final ExecutorService workers = Executors.newFixedThreadPool(3, Thread.ofVirtual().factory());
    private record Request(String source, boolean cache) {}
    private record Result(Image image) {}
    private final Map<Request, SimpleObjectProperty<Result>> requests = new HashMap<>();

    HomeImages(Path directory, URI origin) {
        this.directory = directory;
        this.origin = origin;
    }

    @Override public void close() {
        workers.shutdownNow();
        requests.clear();
    }

    void load(String source, String fallback, String loading, boolean cache, Consumer<Image> display) {
        if (workers.isShutdown() || source.isBlank()) return;
        var request = request(source, cache);
        if (!loading.isBlank() && (loading.startsWith(PACK) || (origin == null && !loading.contains(":")))) {
            request(loading, false).subscribe(result -> {
                if (request.get() == null && result != null && result.image() != null) display.accept(result.image());
            });
        }
        request.subscribe(result -> {
            if (result == null) return;
            if (result.image() == null && !fallback.isBlank() && !source.equals(fallback)) {
                load(fallback, "", "", cache, display);
            } else {
                display.accept(result.image());
            }
        });
    }

    // Concurrent uses (e.g. the same logo on multiple cards) share both the fetch and the pixels.
    private SimpleObjectProperty<Result> request(String source, boolean cache) {
        return requests.computeIfAbsent(new Request(source.strip(), cache), key -> {
            var result = new SimpleObjectProperty<Result>();
            workers.execute(() -> {
                Consumer<Image> publish = image -> Platform.runLater(() -> {
                    if (workers.isShutdown()) return;
                    if (image == null) requests.remove(key, result);
                    result.set(new Result(image));
                });
                try {
                    resolve(key, publish);
                } catch (Exception failure) {
                    LOG.log(System.Logger.Level.DEBUG, "Unable to load home image", failure);
                    publish.accept(null);
                }
            });
            return result;
        });
    }

    private void resolve(Request key, Consumer<Image> publish) throws Exception {
        String source = key.source();
        if (source.startsWith(PACK)) {
            String name = source.substring(PACK.length());
            if (!name.matches("(?i)(Blocks|Icons)/[a-z0-9_-]+\\.png")) throw new IOException("未知内置图片");
            String asset = (name.startsWith("Blocks/") ? "help/" : "resource-icons/")
                    + name.substring(name.indexOf('/') + 1).replace("CobbleStone.png", "Cobblestone.png");
            try (var input = HomeImages.class.getResourceAsStream(asset)) {
                if (input == null) throw new IOException("内置图片不存在");
                publish.accept(decode(read(input)));
            }
            return;
        }
        if (origin == null && !source.matches("(?i)^https?://.*")) {
            Path file = directory.resolve(source.replace('\\', '/')).normalize();
            if (!file.startsWith(directory) || !Files.isRegularFile(file)
                    || !file.toRealPath().startsWith(directory.toRealPath())) {
                throw new IOException("本地配图超出主页目录");
            }
            publish.accept(readFile(file));
            return;
        }
        URI uri = URI.create(source.replace(" ", "%20"));
        if (origin != null) uri = origin.resolve(uri);
        if (!key.cache()) {
            publish.accept(decode(download(uri)));
            return;
        }
        var digest = MessageDigest.getInstance("SHA-256").digest(uri.toASCIIString().getBytes(StandardCharsets.UTF_8));
        Path file = directory.resolve("cache/home-images").resolve(HexFormat.of().formatHex(digest));
        boolean displayed = false;
        if (Files.isRegularFile(file)) {
            try {
                publish.accept(readFile(file));
                displayed = true;
                if (Files.getLastModifiedTime(file).toInstant().plus(CACHE_AGE).isAfter(Instant.now())) return;
            } catch (IOException | RuntimeException ignored) {
                // An unreadable cache entry is replaced after a successful fetch.
            }
        }
        try {
            byte[] bytes = download(uri);
            publish.accept(decode(bytes));
            displayed = true;
            Files.createDirectories(file.getParent());
            Path part = Files.createTempFile(file.getParent(), "image-", ".tmp");
            try {
                Files.write(part, bytes);
                Files.move(part, file, StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(part);
            }
        } catch (IOException | RuntimeException failure) {
            if (!displayed) throw failure;
            LOG.log(System.Logger.Level.DEBUG, "Unable to refresh home image cache", failure);
        }
    }

    private static Image readFile(Path file) throws IOException {
        try (var input = Files.newInputStream(file)) {
            return decode(read(input));
        }
    }

    private static Image decode(byte[] bytes) throws IOException {
        return ResourceIconImages.decode(bytes, 1600);
    }

    private static byte[] read(InputStream input) throws IOException {
        byte[] bytes = input.readNBytes(MAX_BYTES + 1);
        if (bytes.length > MAX_BYTES) throw new IOException("主页配图超过 12 MB");
        return bytes;
    }

    private static byte[] download(URI uri) throws IOException {
        for (int redirect = 0; redirect <= 5; redirect++) {
            if (uri.getHost() == null || uri.getUserInfo() != null ||
                    !("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))) {
                throw new IOException("不支持的图片地址");
            }
            var connection = (HttpURLConnection) uri.toURL().openConnection();
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(6000);
            connection.setReadTimeout(10000);
            connection.setRequestProperty("User-Agent", "Mozilla/5.0 (compatible; PCL-NT)");
            connection.setRequestProperty("Accept", "image/webp,image/png,image/jpeg,image/*;q=0.8");
            try {
                int status = connection.getResponseCode();
                String location = connection.getHeaderField("Location");
                if (status / 100 == 3 && location != null) {
                    uri = uri.resolve(location);
                    continue;
                }
                if (status != 200) throw new IOException("HTTP " + status);
                if (connection.getContentLengthLong() > MAX_BYTES) throw new IOException("主页配图超过 12 MB");
                try (var input = connection.getInputStream()) {
                    return read(input);
                }
            } finally {
                connection.disconnect();
            }
        }
        throw new IOException("图片重定向次数过多");
    }
}
