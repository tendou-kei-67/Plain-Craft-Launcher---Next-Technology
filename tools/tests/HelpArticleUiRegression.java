package io.pclnt.ui;

import io.pclnt.LauncherApp;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import javafx.application.Platform;
import javafx.fxml.FXMLLoader;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Hyperlink;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextField;
import javafx.scene.control.ToggleButton;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.stage.Stage;
import javafx.stage.StageStyle;

public final class HelpArticleUiRegression {
    private static final String TITLE = "自定义主页与帮助 XAML 格式";

    public static void main(String[] args) throws Exception {
        System.setProperty("pclnt.dataDir", Files.createTempDirectory(Path.of("target"), "help-ui-").toAbsolutePath().toString());
        Platform.startup(() -> Platform.setImplicitExit(false));
        try {
            var stage = fx(() -> {
                var loader = new FXMLLoader(LauncherApp.class.getResource("/io/pclnt/ui/launcher.fxml"));
                var scene = new Scene(loader.load(), 900, 550);
                scene.getStylesheets().add(LauncherApp.class.getResource("/io/pclnt/ui/launcher.css").toExternalForm());
                var window = new Stage(StageStyle.TRANSPARENT);
                window.setOpacity(0);
                window.setScene(scene);
                window.getIcons().add(new Image(LauncherApp.class.getResourceAsStream("/io/pclnt/ui/pcl-icon-32.png")));
                ((LauncherController) loader.getController()).showWindow(window, new LauncherApp().getHostServices());
                ((ToggleButton) scene.lookup("#moreTab")).fire();
                return window;
            });
            var scene = stage.getScene();
            await(() -> scene.lookup(".help-search") != null, "Help index unavailable");
            var search = fx(() -> (TextField) scene.lookup(".help-search"));
            openSearchResult(scene, search, TITLE);
            await(() -> titleIs(scene, TITLE) && scene.lookup("#helpArticle") != null && scene.lookup(".more-sidebar") == null,
                    "Help article did not use the full launcher content area and detail title");
            var article = fx(() -> (ScrollPane) scene.lookup("#helpArticle"));
            fx(() -> {
                var images = section(article, "列表项 2：内置图片");
                check(!images.isExpanded(), "Bundled images section started expanded");
                images.setExpanded(true);
                check(images.lookupAll(".help-illustration").size() == 12, "Missing inline image containers");
                for (var illustration : images.lookupAll(".help-illustration")) {
                    var image = (ImageView) illustration.lookup(".image-view");
                    check(image != null && image.getImage() != null && !image.getImage().isError(), "Bundled illustration failed to decode");
                }
                check(article.lookupAll(".hyperlink").stream().map(Hyperlink.class::cast)
                        .noneMatch(link -> link.getText().equals("查看原版配图")), "Image link still present");
                var nested = section(article, "替换标记");
                nested.setExpanded(true);
                nested.lookupAll(".hyperlink").stream().map(Hyperlink.class::cast)
                        .filter(link -> link.getText().equals("替换标记")).findFirst().orElseThrow().fire();
                return null;
            });
            await(() -> scene.lookup("#helpArticle") != null && scene.lookup("#helpArticle") != article, "Nested help topic did not open");
            fx(() -> { ((Button) scene.lookup(".detail-title-back")).fire(); return null; });
            await(() -> scene.lookup("#helpArticle") == article && titleIs(scene, TITLE), "Back did not restore the parent help article");
            fx(() -> { ((Button) scene.lookup(".detail-title-back")).fire(); return null; });
            await(() -> scene.lookup(".help-search") == search && TITLE.equals(search.getText()), "Back lost search text or help index");
            if (args.length > 0) {
                openSearchResult(scene, search, "多人游戏常见问题");
                await(() -> scene.lookup("#helpArticle") != null && titleIs(scene, "多人游戏常见问题"), "Remote article did not open");
                var remote = fx(() -> {
                    var remoteArticle = (ScrollPane) scene.lookup("#helpArticle");
                    var collapsed = section(remoteArticle, "如何加入服务器？");
                    var image = (ImageView) collapsed.lookup(".help-illustration .image-view");
                    check(image.getImage() == null, "Collapsed section fetched an illustration early");
                    collapsed.setExpanded(true);
                    return image;
                });
                await(() -> remote.getImage() != null && remote.getBoundsInLocal().getWidth() > 0, "Remote image did not render inline");
            }
            for (String source : args) {
                var picture = HelpPage.loadRemoteImage(source);
                check(picture.getWidth() > 0 && picture.getHeight() > 0, "Remote illustration could not be decoded");
            }
            fx(() -> { stage.hide(); return null; });
            System.out.println("Help search, top-bar navigation, nested back, and inline illustrations passed");
        } finally {
            Platform.exit();
        }
    }

    private static void openSearchResult(Scene scene, TextField search, String title) throws Exception {
        fx(() -> { search.setText(title); return null; });
        await(() -> {
            var hit = scene.getRoot().lookupAll(".help-row").stream().map(Button.class::cast)
                    .filter(button -> button.getAccessibleText().startsWith(title)).findFirst();
            hit.ifPresent(Button::fire);
            return hit.isPresent();
        }, "Missing search result for " + title);
    }

    private static PclCard section(ScrollPane article, String title) {
        return article.getContent().lookupAll(".pcl-card").stream().map(PclCard.class::cast)
                .filter(card -> card.title().equals(title)).findFirst().orElseThrow();
    }

    private static boolean titleIs(Scene scene, String title) {
        return scene.lookup(".detail-title-text") instanceof Label label && title.equals(label.getText());
    }

    private static void await(Callable<Boolean> predicate, String message) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        do {
            if (fx(predicate)) return;
            Thread.sleep(80);
        } while (System.nanoTime() < deadline);
        throw new AssertionError(message);
    }

    private static <T> T fx(Callable<T> work) throws Exception {
        var task = new FutureTask<>(work);
        Platform.runLater(task);
        return task.get(10, TimeUnit.SECONDS);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
