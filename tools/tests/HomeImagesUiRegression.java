package io.pclnt.ui;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Hyperlink;
import javafx.scene.image.ImageView;
import javafx.scene.layout.BorderPane;
import javafx.stage.Stage;

/** Exercises the same XML, card and image pipeline as the launcher, without external services. */
public final class HomeImagesUiRegression {
    private static final String PACK = "pack://application:,,,/images/Blocks/Grass.png";
    private static final String XML = """
            <local:MyCard Title="图文" CanSwap="True" IsSwaped="True" Margin="0,0,0,15">
                <StackPanel Margin="25,40,23,11">
                    <TextBlock Text="配图" FontSize="15" FontWeight="Bold"/>
                    <Image Source="sample.png" HorizontalAlignment="Center"/>
                    <local:MyImage Height="50" Source="sample.png" HorizontalAlignment="Right"/>
                    <local:MyImage Width="30" Source="missing.png" FallbackSource="%s"/>
                    <local:MyListItem EventType="打开帮助" EventData="Minecraft/导出整合包.json"/>
                </StackPanel>
            </local:MyCard>
            <local:MyCard Title="" CanSwap="False" IsSwaped="False">
                <Border Width="75" Height="75" CornerRadius="6" HorizontalAlignment="Left" Margin="8,8,5,8">
                    <Border.Background><ImageBrush ImageSource="%s" Stretch="UniformToFill"/></Border.Background>
                </Border>
                <TextBlock Margin="89,8,5,4" Text="封面"/>
            </local:MyCard>
            """.formatted(PACK, PACK);

    public static void main(String[] args) throws Exception {
        var dir = Files.createTempDirectory(Path.of("target"), "home-ui-").toAbsolutePath();
        System.setProperty("pclnt.dataDir", dir.toString());
        byte[] png;
        try (var input = HomeImagesUiRegression.class.getResourceAsStream("help/Grass.png")) {
            png = input.readAllBytes();
        }
        var count = new AtomicInteger();
        var attempts = new AtomicInteger();
        var markup = new AtomicReference<>(XML);
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/entry", request -> {
            try (request) {
                request.getResponseHeaders().set("Location", "/pages/home.xaml");
                request.sendResponseHeaders(302, -1);
            }
        });
        server.createContext("/pages/home.xaml", request -> {
            try (request) {
                byte[] bytes = markup.get().getBytes(java.nio.charset.StandardCharsets.UTF_8);
                request.sendResponseHeaders(200, bytes.length);
                request.getResponseBody().write(bytes);
            }
        });
        server.createContext("/pages/sample.png", request -> {
            try (request) {
                if (count.incrementAndGet() == 2) {
                    request.sendResponseHeaders(503, -1);
                    return;
                }
                request.sendResponseHeaders(200, png.length);
                request.getResponseBody().write(png);
            }
        });
        server.createContext("/pages/retry.png", request -> {
            try (request) {
                if (attempts.incrementAndGet() == 1) {
                    request.sendResponseHeaders(404, -1);
                } else {
                    request.sendResponseHeaders(200, png.length);
                    request.getResponseBody().write(png);
                }
            }
        });
        server.start();
        Platform.startup(() -> Platform.setImplicitExit(false));
        try {
            var root = fx(() -> {
                var pane = new BorderPane();
                pane.getStyleClass().add("launcher");
                var scene = new Scene(pane, 600, 480);
                scene.getStylesheets().add(HomeImagesUiRegression.class.getResource("launcher.css").toExternalForm());
                var window = new Stage();
                window.setScene(scene);
                window.setOpacity(0);
                window.show();
                return pane;
            });
            var options = fx(AppearanceOptions::new);
            var home = fx(() -> {
                options.homeType.set(2);
                options.homeUrl.set("http://127.0.0.1:" + server.getAddress().getPort() + "/entry");
                var help = new HelpPage(null, article -> {}, () -> {});
                var page = new CustomHome(options, root, null, help::homeRow);
                page.show();
                return page;
            });
            await(() -> root.lookupAll(".home-picture").size() == 4 && loaded(root, 1), "Cover not displayed");
            check(count.get() == 0, "Folded article fetched images before expansion");
            fx(() -> {
                var cards = root.lookupAll(".pcl-card").toArray(PclCard[]::new);
                check(Math.abs(cards[1].getHeight() - 91) < 2, "Cover and text did not share a card layer");
                cards[0].setExpanded(true);
                return null;
            });
            await(() -> loaded(root, 4) && root.lookup(".help-row") != null, "Inline image, fallback or help missing");
            await(() -> root.lookup(".home-picture").getBoundsInParent().getHeight() > 400, "Image height did not update");
            double wide = fx(() -> {
                check(root.lookupAll(".hyperlink").stream().map(Hyperlink.class::cast)
                        .noneMatch(link -> "查看配图".equals(link.getText())), "Browser placeholder still present");
                var pictures = root.lookupAll(".home-picture").toArray(HomePicture[]::new);
                var first = (ImageView) pictures[0].lookup(".image-view");
                check(Math.abs(first.getFitWidth() - first.getFitHeight()) < 1, "Aspect ratio changed");
                check(Math.abs(pictures[1].getHeight() - 50) < 1, "Explicit height ignored");
                check(Math.abs(pictures[2].getWidth() - 30) < 1, "Explicit width ignored");
                root.getScene().getWindow().setWidth(420);
                return first.getFitWidth();
            });
            await(() -> ((ImageView) root.lookup(".home-picture .image-view")).getFitWidth() < wide - 100,
                    "Resizing the window did not scale the illustration");
            check(count.get() == 1, "Duplicate request");
            var cache = dir.resolve("cache/home-images");
            Path file;
            try (var files = Files.list(cache)) { file = files.findFirst().orElseThrow(); }
            markup.set("<Image Source=\"sample.png\"/>");
            fx(() -> { home.refresh(); return null; });
            await(() -> loaded(root, 1), "Cache hit failed");
            check(count.get() == 1, "Fresh cache was ignored");
            Files.setLastModifiedTime(file, FileTime.from(Instant.now().minus(8, ChronoUnit.DAYS)));
            fx(() -> { home.refresh(); return null; });
            await(() -> loaded(root, 1) && count.get() == 2, "Stale cache did not survive refresh failure");
            markup.set("<local:MyImage EnableCache=\"False\" Source=\"sample.png\"/>");
            fx(() -> { home.refresh(); return null; });
            await(() -> loaded(root, 1) && count.get() == 3, "EnableCache=False was ignored");
            markup.set("<Image Source=\"retry.png\"/>");
            fx(() -> { home.refresh(); return null; });
            await(() -> root.lookup(".home-picture .button") != null, "Missing inline retry");
            fx(() -> { ((Button) root.lookup(".home-picture .button")).fire(); return null; });
            await(() -> loaded(root, 1) && attempts.get() == 2, "Retry did not replace the failed image");
            Files.write(dir.resolve("local.png"), png);
            markup.set("<Image Source=\"" + dir.resolve("local.png").toUri() + "\"/>");
            fx(() -> { home.refresh(); return null; });
            await(() -> root.lookup(".home-picture") != null &&
                    "配图加载失败".equals(root.lookup(".home-picture").getAccessibleText()), "Remote page read a file URI");
            Files.writeString(options.customHome(), "<Image Source=\"local.png\"/>");
            fx(() -> { options.homeType.set(1); home.refresh(); return null; });
            await(() -> loaded(root, 1), "Local image failed");
            fx(() -> { options.homeType.set(0); home.refresh(); return null; });
            System.out.println("HomeImagesUiRegression passed");
        } finally {
            server.stop(0);
            Platform.exit();
        }
    }

    private static boolean loaded(BorderPane root, int n) {
        return root.lookupAll(".home-picture").stream().filter(node -> "主页配图".equals(node.getAccessibleText())).count() == n;
    }

    private static void await(Callable<Boolean> test, String message) throws Exception {
        for (int i = 0; i < 150; i++) {
            if (fx(test)) return;
            Thread.sleep(40);
        }
        throw new AssertionError(message);
    }
    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
    private static <T> T fx(Callable<T> task) throws Exception {
        var result = new FutureTask<>(task);
        Platform.runLater(result);
        return result.get(15, TimeUnit.SECONDS);
    }
}
