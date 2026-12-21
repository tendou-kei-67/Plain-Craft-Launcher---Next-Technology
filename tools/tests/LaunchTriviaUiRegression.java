package io.pclnt.ui;

import io.pclnt.LauncherApp;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import javafx.application.Platform;
import javafx.beans.property.SimpleDoubleProperty;
import javafx.beans.property.SimpleStringProperty;
import javafx.fxml.FXMLLoader;
import javafx.scene.Scene;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ToggleButton;
import javafx.scene.layout.StackPane;
import javafx.stage.Stage;

public final class LaunchTriviaUiRegression {
    public static void main(String[] args) throws Exception {
        var data = Files.createTempDirectory(Path.of("target"), "trivia-ui-").toAbsolutePath();
        System.setProperty("pclnt.dataDir", data.toString());
        var external = data.resolve("hints.txt");
        var bundled = Files.readAllLines(Path.of("src/main/resources/io/pclnt/ui/launch-trivia.txt")).stream()
                .map(line -> line.replaceFirst("^\uFEFF", "").strip()).filter(line -> !line.isEmpty()).toList();
        check(bundled.contains(LaunchTrivia.choose(external)), "Missing file did not use the original built-in tips");
        Files.writeString(external, "");
        check(bundled.contains(LaunchTrivia.choose(external)), "Empty file did not use the original built-in tips");
        Files.writeString(external, "\uFEFF \r\n\t\n　");
        check(bundled.contains(LaunchTrivia.choose(external)), "Blank lines did not use the original built-in tips");
        var longLine = "长".repeat(50);
        Files.writeString(external, "\uFEFF" + longLine + "\n  \n <短句>&  \n" + longLine);
        check("<短句>&".equals(LaunchTrivia.choose(external)), "Short external hints must take priority");
        Files.writeString(external, longLine);
        check(longLine.equals(LaunchTrivia.choose(external)), "All-long hint file ignored");

        Platform.startup(() -> Platform.setImplicitExit(false));
        try {
            var scene = fx(() -> {
                var loader = new FXMLLoader(LauncherApp.class.getResource("/io/pclnt/ui/launcher.fxml"));
                var view = new Scene(loader.load(), 900, 550);
                view.getStylesheets().add(LauncherApp.class.getResource("/io/pclnt/ui/launcher.css").toExternalForm());
                var window = new Stage();
                window.getIcons().add(new javafx.scene.image.Image(LauncherApp.class.getResourceAsStream("/io/pclnt/ui/pcl-icon-32.png")));
                window.setOpacity(0);
                window.setScene(view);
                ((LauncherController) loader.getController()).showWindow(window, new LauncherApp().getHostServices());
                ((ToggleButton) view.lookup("#settingsTab")).fire();
                return view;
            });
            await(() -> scene.lookup("#checkShowLaunchingHint") != null, "Switch missing from personalization");
            var option = fx(() -> (CheckBox) scene.lookup("#checkShowLaunchingHint"));
            fx(() -> {
                check(option.isSelected(), "Launch tips disabled by default");
                option.fire();
                return null;
            });
            await(() -> !new AppearanceOptions().showLaunchingHint.get(), "Switch did not persist");
            var step = new SimpleStringProperty("准备游戏文件");
            var box = fx(() -> {
                var pane = new StackPane();
                pane.getStyleClass().add("launcher");
                var view = new Scene(pane, 300, 411);
                view.getStylesheets().addAll(scene.getStylesheets());
                var stage = new Stage();
                stage.setOpacity(0);
                stage.setScene(view);
                stage.show();
                pane.getChildren().add(new LaunchProgress("fixture", "离线登录", step,
                        new SimpleDoubleProperty(.6), option.isSelected()));
                step.set("等待游戏窗口出现");
                return pane;
            });
            fx(() -> { option.fire(); return null; });
            await(() -> new AppearanceOptions().showLaunchingHint.get(), "Switch did not persist when re-enabled");
            fx(() -> {
                check(box.lookup(".launch-trivia") == null, "Disabled launch displayed a tip");
                step.set("初始化");
                box.getChildren().setAll(new LaunchProgress("fixture", "离线登录", step,
                        new SimpleDoubleProperty(.6), option.isSelected()));
                return null;
            });
            await(() -> box.lookup(".launch-trivia") != null && box.lookup(".launch-trivia").isVisible()
                    && box.lookup(".launch-trivia").getOpacity() == 1, "No tip visible during initialization");
            fx(() -> {
                check(box.lookup(".launch-trivia").getBoundsInParent().getMinY()
                        >= box.lookup(".launch-status").getBoundsInParent().getMaxY(), "Tip covers launch progress");
                step.set("登录");
                check(box.lookup(".launch-trivia").isVisible(), "Tip disappeared during login");
                step.set("准备游戏文件");
                check(box.lookup(".launch-trivia").isVisible(), "Tip disappeared during preparation");
                step.set("等待游戏窗口出现");
                return null;
            });
            await(() -> box.lookupAll(".launch-status .label").stream().filter(n -> n.getOpacity() == 0).count() == 2,
                    "Progress text did not fade out");
            fx(() -> {
                var tip = box.lookup(".launch-trivia");
                check(tip.isVisible() && tip.getLayoutBounds().getWidth() == 260, "Incorrect tip layout");
                check(tip.getBoundsInParent().getMaxY() <= box.getHeight(), "Tip overlaps cancel area");
                check(tip.getOpacity() == 1, "Tip disappeared while waiting for the game window");
                return null;
            });
            System.out.println("Launch trivia, external text, settings persistence and fade passed");
        } finally {
            Platform.exit();
        }
    }

    private static void await(Callable<Boolean> test, String message) throws Exception {
        for (int i = 0; i < 100; i++) {
            if (fx(test)) return;
            Thread.sleep(60);
        }
        throw new AssertionError(message);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static <T> T fx(Callable<T> work) throws Exception {
        var task = new FutureTask<>(work);
        Platform.runLater(task);
        return task.get(15, TimeUnit.SECONDS);
    }
}
