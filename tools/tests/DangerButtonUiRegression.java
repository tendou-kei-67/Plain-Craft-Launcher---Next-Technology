package io.pclnt.ui;

import io.pclnt.LauncherApp;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import javafx.application.Platform;
import javafx.fxml.FXMLLoader;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.ToggleButton;
import javafx.scene.image.Image;
import javafx.scene.paint.Color;
import javafx.scene.paint.Paint;
import javafx.stage.Stage;
import javafx.stage.StageStyle;

public final class DangerButtonUiRegression {
    private static final Color REST = Color.web("#ce2111");
    private static final Color HOVER = Color.web("#ff4c4c");
    private static final Color REST_FILL = Color.rgb(255, 255, 255, 85 / 255.0);
    private static final Color HOVER_FILL = Color.rgb(251, 221, 221, 128 / 255.0);
    private static final Color DARK_REST = Color.web("#ff6666");
    private static final Color DARK_HOVER = Color.web("#ff8a84");
    private static final Color DARK_FILL = Color.web("#222222");
    private static final Color DARK_HOVER_FILL = Color.web("#3c2929");
    private static final Color DARK_DISABLED = Color.web("#b7bec8");
    private static final Color DARK_DISABLED_FILL = Color.web("#393d43");

    public static void main(String[] args) throws Exception {
        Path data = Files.createTempDirectory(Path.of("target"), "danger-buttons-").toAbsolutePath();
        Path background = Files.createDirectory(data.resolve("Pictures")).resolve("fixture.png");
        Path logo = data.resolve("Logo.png");
        try (var art = LauncherApp.class.getResourceAsStream("/io/pclnt/ui/pcl-icon-32.png")) {
            Files.copy(art, background);
        }
        Files.copy(background, logo);
        Path game = data.resolve(".minecraft");
        Path instance = Files.createDirectories(game.resolve("versions/Fixture"));
        Files.writeString(instance.resolve("Fixture.json"), """
                {"id":"1.20.1","mainClass":"fixture.Game","type":"release","libraries":[]}
                """);
        Files.createFile(instance.resolve("Fixture.jar"));
        Files.writeString(data.resolve("appearance.properties"), "UiDarkMode=0\nUiLogoType=3\nLaunchArgumentIndieV2=1\nLaunchFolderSelect="
                + game.toString().replace('\\', '/') + "\n");
        System.setProperty("pclnt.dataDir", data.toString());
        var setHover = Node.class.getDeclaredMethod("setHover", boolean.class);
        setHover.setAccessible(true);
        Platform.startup(() -> Platform.setImplicitExit(false));
        try {
            var scene = fx(() -> {
                var loader = new FXMLLoader(LauncherApp.class.getResource("/io/pclnt/ui/launcher.fxml"));
                var view = new Scene(loader.load(), 900, 550);
                view.getStylesheets().add(LauncherApp.class.getResource("/io/pclnt/ui/launcher.css").toExternalForm());
                var window = new Stage(StageStyle.TRANSPARENT);
                window.setOpacity(0);
                window.setScene(view);
                window.getIcons().add(new Image(LauncherApp.class.getResourceAsStream("/io/pclnt/ui/pcl-icon-32.png")));
                ((LauncherController) loader.getController()).showWindow(window, new LauncherApp().getHostServices());
                ((ToggleButton) view.lookup("#settingsTab")).fire();
                return view;
            });
            await(() -> button(scene, "清空背景内容") != null && button(scene, "清空图片") != null);
            var clear = fx(() -> button(scene, "清空背景内容"));
            await(() -> matches(clear, REST, REST_FILL) && matches(button(scene, "清空图片"), REST, REST_FILL));
            check(fx(() -> !button(scene, "刷新背景内容").getStyleClass().contains("danger-button")),
                    "Ordinary actions must use the standard button palette");
            fx(() -> {
                setHover.invoke(clear, true);
                clear.applyCss();
                check(!matches(clear, HOVER, HOVER_FILL), "Hover jumped instead of animating");
                return null;
            });
            await(() -> matches(clear, HOVER, HOVER_FILL));
            fx(() -> { setHover.invoke(clear, false); return null; });
            await(() -> matches(clear, REST, REST_FILL));
            fx(() -> { scene.lookup("#frame").pseudoClassStateChanged(ThemeMode.DARK, true); return null; });
            await(() -> matches(clear, DARK_REST, DARK_FILL)
                    && hasFill(button(scene, "刷新背景内容"), DARK_FILL));
            fx(() -> { setHover.invoke(clear, true); return null; });
            await(() -> matches(clear, DARK_HOVER, DARK_HOVER_FILL));
            fx(() -> {
                setHover.invoke(clear, false);
                Platform.runLater(clear::fire);
                return null;
            });
            await(() -> scene.lookup(".pcl-dialog-warning") != null);
            await(() -> matches(button(scene, "确定"), DARK_REST, DARK_FILL)
                    && matches(clear, DARK_DISABLED, DARK_DISABLED_FILL));
            fx(() -> {
                check(!button(scene, "取消").getStyleClass().contains("danger-button"), "Cancel was styled as destructive");
                button(scene, "取消").fire();
                return null;
            });
            await(() -> scene.lookup("#pcl-dialog-overlay") == null && matches(clear, DARK_REST, DARK_FILL));
            check(Files.isRegularFile(background) && Files.isRegularFile(logo), "Cancelling changed personalization files");
            fx(() -> { Platform.runLater(clear::fire); return null; });
            await(() -> scene.lookup(".pcl-dialog-warning") != null);
            fx(() -> {
                check(Files.isRegularFile(background), "Background was removed before confirmation");
                button(scene, "确定").fire();
                return null;
            });
            await(() -> scene.lookup("#pcl-dialog-overlay") == null && !Files.exists(background) && button(scene, "清空背景内容") == null);
            check(Files.isRegularFile(logo), "Clearing backgrounds changed the title-bar image");

            fx(() -> { ((ToggleButton) scene.lookup("#launchTab")).fire(); return null; });
            await(() -> scene.lookup("#versionSettingsButton") instanceof Button settings && !settings.isDisabled());
            fx(() -> { ((Button) scene.lookup("#versionSettingsButton")).fire(); return null; });
            await(() -> matches(button(scene, "删除实例"), DARK_REST, DARK_FILL));
            fx(() -> {
                var delete = button(scene, "删除实例");
                delete.fireEvent(new javafx.scene.input.KeyEvent(javafx.scene.input.KeyEvent.KEY_PRESSED, "", "",
                        javafx.scene.input.KeyCode.SHIFT, true, false, false, false));
                Platform.runLater(delete::fire);
                return null;
            });
            await(() -> scene.lookup(".pcl-dialog-warning") != null && matches(button(scene, "确定"), DARK_REST, DARK_FILL));
            fx(() -> { button(scene, "取消").fire(); return null; });
            await(() -> scene.lookup("#pcl-dialog-overlay") == null && !button(scene, "删除实例").isDisabled());
            check(Files.isRegularFile(instance.resolve("Fixture.json")), "Cancelling removed an instance");
            fx(() -> { scene.getWindow().hide(); return null; });
        } finally {
            Platform.exit();
        }
        System.out.println("Reference danger colors, animated hover, dark mode, warning confirmation and safe cancellation passed");
    }

    private static Button button(Scene scene, String text) {
        return scene.getRoot().lookupAll(".button").stream().filter(Button.class::isInstance).map(Button.class::cast)
                .filter(button -> button.isVisible() && text.equals(button.getText())).findFirst().orElse(null);
    }

    private static boolean matches(Button button, Color ink, Color fill) {
        return hasFill(button, fill) && button.getBorder() != null && !button.getBorder().getStrokes().isEmpty()
                && near(button.getTextFill(), ink) && near(button.getBorder().getStrokes().getFirst().getTopStroke(), ink);
    }

    private static boolean hasFill(Button button, Color fill) {
        return button != null && button.getBackground() != null && !button.getBackground().getFills().isEmpty()
                && near(button.getBackground().getFills().getFirst().getFill(), fill);
    }

    private static boolean near(Paint paint, Color expected) {
        return paint instanceof Color color && Math.abs(color.getRed() - expected.getRed()) < .002
                && Math.abs(color.getGreen() - expected.getGreen()) < .002
                && Math.abs(color.getBlue() - expected.getBlue()) < .002
                && Math.abs(color.getOpacity() - expected.getOpacity()) < .002;
    }

    private static void await(Callable<Boolean> condition) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        do {
            if (fx(condition)) return;
            Thread.sleep(36);
        } while (System.nanoTime() < deadline);
        throw new AssertionError("Timed out waiting for the danger button UI");
    }

    private static <T> T fx(Callable<T> action) throws Exception {
        var task = new FutureTask<>(action);
        Platform.runLater(task);
        return task.get(8, TimeUnit.SECONDS);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
