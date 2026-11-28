package io.pclnt.ui;

import io.pclnt.LauncherApp;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.BooleanSupplier;
import java.awt.image.BufferedImage;
import javax.imageio.ImageIO;
import javafx.animation.AnimationTimer;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.geometry.Bounds;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBase;
import javafx.scene.control.ComboBox;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextField;
import javafx.scene.layout.Region;
import javafx.stage.Stage;
import javafx.util.Duration;

/** Exercises the actual launcher stage at its default and minimum client sizes. */
public final class InstanceWindowLayoutRegression {
    private Stage stage;
    private Parent root;
    private Region frame;
    private Region title;

    public static void main(String[] args) throws Exception {
        var fixture = Files.createTempDirectory(Path.of("target"), "instance-window-layout-").toAbsolutePath();
        System.setProperty("pclnt.dataDir", fixture.toString());
        Files.writeString(fixture.resolve("appearance.properties"), "UiDarkMode=" + Integer.getInteger("pclnt.layoutTheme", 0) + "\n");
        var game = Files.createDirectories(fixture.resolve(".minecraft/versions/Fixture"));
        Files.writeString(game.resolve("Fixture.json"), "{\"id\":\"Fixture\",\"clientVersion\":\"1.20.1\",\"type\":\"release\"}");
        Platform.startup(() -> new InstanceWindowLayoutRegression().start());
    }

    private void start() {
        try {
            stage = new Stage();
            stage.setOpacity(0);
            new LauncherApp().start(stage);
            root = stage.getScene().getRoot();
            frame = (Region) root.lookup("#frame");
            title = (Region) root.lookup("#titleBar");
            later(750, () -> {
                button("版本选择").fire();
                await(() -> button("Fixture", "1.20.1") != null, () -> {
                    var search = root.lookup(".instance-select-search");
                    var list = root.lookup(".instance-select-list");
                    check(search != null && list != null && !isChildOf(search, list), "Instance search still scrolls with results");
                    var input = (TextField) search.lookup(".text-field");
                    input.setText("absent-instance");
                    check(root.lookup(".instance-select-message") != null && root.lookup(".instance-select-list") == null,
                            "Empty search did not show a centered card");
                    input.clear();
                    root.applyCss();
                    button("Fixture", "1.20.1").fire();
                    await(() -> button("版本设置") != null && !button("版本设置").isDisabled(),
                            () -> later(550, () -> verifyRoundTrip(false)));
                });
            });
        } catch (Throwable failure) { fail(failure); }
    }

    private void verifyRoundTrip(boolean minimum) {
        var original = new Geometry(stage, frame, title);
        var watcher = new AnimationTimer() {
            @Override public void handle(long now) {
                try { original.check(stage, frame, title); } catch (AssertionError failure) { fail(failure); }
            }
        };
        watcher.start();
        button("版本设置").fire();
        later(820, () -> {
            verifyOverview(minimum);
            var navigation = root.lookupAll(".pcl-side-button").stream().filter(ButtonBase.class::isInstance)
                    .map(ButtonBase.class::cast).filter(button -> "设置".equals(button.getText())).findFirst().orElseThrow();
            navigation.fire();
            later(820, () -> {
                check(root.lookup(".instance-overview") == null, "The settings tab did not replace the overview");
                button("返回上一页").fire();
                later(820, () -> {
                    watcher.stop();
                    original.check(stage, frame, title);
                    if (minimum) {
                        System.out.println("PASS: stable stage, frame, tab navigation and WPF layout dimensions at 900x550 and 810x470");
                        verifyManagement();
                    } else {
                        stage.setWidth(stage.getMinWidth());
                        stage.setHeight(stage.getMinHeight());
                        later(350, () -> verifyRoundTrip(true));
                    }
                });
            });
        });
    }

    private void verifyManagement() {
        ((ButtonBase) root.lookup("#settingsTab")).fire();
        await(() -> sideButton("管理") != null, () -> {
            sideButton("管理").fire();
            await(() -> hasCard("游戏资源获取行为") && hasCard("社区资源获取行为") && hasCard("辅助功能"), () -> {
                check(root.lookupAll(".slider").size() >= 2, "Download concurrency and speed sliders are missing");
                check(root.lookupAll(".check-box").stream().filter(javafx.scene.control.CheckBox.class::isInstance)
                        .map(javafx.scene.control.CheckBox.class::cast)
                        .anyMatch(box -> "升级部分版本的 Authlib".equals(box.getText()) && box.isSelected()),
                        "New installations should default to the Authlib fix");
                System.out.println("PASS: global Management page, source cards and download settings at minimum window size");
                stage.hide();
                Platform.exit();
            });
        });
    }

    private ButtonBase sideButton(String title) {
        return root.lookupAll(".pcl-side-button").stream().filter(ButtonBase.class::isInstance)
                .map(ButtonBase.class::cast).filter(button -> title.equals(button.getText())).findFirst().orElse(null);
    }

    private boolean hasCard(String title) {
        return root.lookupAll(".pcl-card").stream().filter(PclCard.class::isInstance).map(PclCard.class::cast)
                .anyMatch(card -> title.equals(card.title()));
    }

    private void verifyOverview(boolean minimum) {
        var bar = (ScrollPane) root.lookup(".instance-settings-sidebar");
        var top = root.lookup(".instance-overview-preview");
        check(bar != null && top != null, "Version settings not displayed");
        check(bar.getWidth() == 150 && bar.getHeight() == frame.getHeight() - 48, "Sidebar resized the viewport");
        check(bar.getContent().lookupAll(".pcl-side-item").stream().allMatch(node -> ((Region) node).getHeight() == 36),
                "Sidebar rows are not 36px");
        for (String text : new String[]{"概览", "资源包", "光影包"}) {
            var item = bar.getContent().lookupAll(".pcl-side-button").stream().map(ButtonBase.class::cast)
                    .filter(button -> text.equals(button.getText())).findFirst().orElseThrow();
            check(item.lookup(".text") instanceof javafx.scene.text.Text glyphs && text.equals(glyphs.getText()),
                    "Sidebar text was truncated: " + text);
            var glyphs = item.lookup(".text");
            var left = glyphs.localToScene(glyphs.getLayoutBounds()).getMinX() - bar.localToScene(0, 0).getX();
            check(Math.abs(left - 44) <= 1.5, "Sidebar label was not aligned to the reference: " + left);
        }
        var sidebar = bar.localToScene(bar.getBoundsInLocal());
        var card = top.localToScene(top.getLayoutBounds());
        check(Math.abs(card.getMinX() - sidebar.getMaxX() - 25) < .1 && Math.abs(card.getMinY() - sidebar.getMinY() - 25) < .1,
                "Overview top and left margins differ from the 25px reference: " + card + " / " + sidebar);
        var back = button("返回上一页");
        var caption = root.lookup(".detail-title-text");
        var titleBounds = title.localToScene(title.getLayoutBounds());
        check(back.getWidth() == 28 && back.getHeight() == 28 && Math.abs(back.localToScene(back.getLayoutBounds()).getMinX()
                - titleBounds.getMinX() - 12) < .1, "Wrong title back button location or size");
        for (var control : new String[]{"返回上一页", "最小化", "关闭"}) {
            check(button(control).getTextFill().equals(javafx.scene.paint.Color.WHITE), "Title icon has the wrong contrast: " + control);
        }
        check(Math.abs(caption.localToScene(caption.getLayoutBounds()).getMinX() - titleBounds.getMinX() - 47) < .1,
                "Wrong title caption location");
        check(root.lookupAll(".instance-overview .combo-box").stream().filter(ComboBox.class::isInstance)
                .map(Region.class::cast).allMatch(combo -> combo.getHeight() == 28), "Personalization controls are not 28px high");
        var rename = button("修改实例名");
        check(rename.getWidth() == 140 && rename.getHeight() == 35, "Overview action button is not 140x35");
        String capture = System.getProperty("pclnt.layoutCapture");
        if (capture != null) saveSnapshot(Path.of(capture, minimum ? "pcl-nt-settings-minimum.png" : "pcl-nt-settings-default.png"));
    }

    private void saveSnapshot(Path output) {
        try {
            Files.createDirectories(output.getParent());
            var params = new javafx.scene.SnapshotParameters();
            params.setFill(javafx.scene.paint.Color.TRANSPARENT);
            var pixels = root.snapshot(params, null);
            var image = new BufferedImage((int) pixels.getWidth(), (int) pixels.getHeight(), BufferedImage.TYPE_INT_ARGB);
            for (int y = 0; y < image.getHeight(); y++) {
                for (int x = 0; x < image.getWidth(); x++) image.setRGB(x, y, pixels.getPixelReader().getArgb(x, y));
            }
            ImageIO.write(image, "png", output.toFile());
        } catch (java.io.IOException failure) { throw new java.io.UncheckedIOException(failure); }
    }

    private static boolean isChildOf(Node node, Node parent) {
        for (Node ancestor = node.getParent(); ancestor != null; ancestor = ancestor.getParent()) if (ancestor == parent) return true;
        return false;
    }

    private record Geometry(double width, double height, Bounds frame, Bounds title) {
        Geometry(Stage stage, Region frame, Region title) {
            this(stage.getWidth(), stage.getHeight(), frame.localToScene(frame.getLayoutBounds()), title.localToScene(title.getLayoutBounds()));
        }
        void check(Stage stage, Region frame, Region title) {
            var current = new Geometry(stage, frame, title);
            InstanceWindowLayoutRegression.check(current.equals(this), "Stage or visible frame changed\nBefore " + this + "\nAfter " + current);
            InstanceWindowLayoutRegression.check(title.getHeight() == 48, "Title bar is not 48px");
        }
    }

    private Button button(String text) {
        return root.lookupAll(".button").stream().filter(Button.class::isInstance).map(Button.class::cast)
                .filter(button -> text.equals(button.getAccessibleText()) || text.equals(button.getText()))
                .filter(Node::isVisible).findFirst().orElse(null);
    }

    private Button button(String name, String version) {
        return root.lookupAll(".button").stream().filter(Button.class::isInstance).map(Button.class::cast)
                .filter(button -> button.getAccessibleText() != null && button.getAccessibleText().startsWith(name + " ")
                        && button.getAccessibleText().contains(version)).findFirst().orElse(null);
    }

    private static void await(BooleanSupplier test, Runnable action) {
        await(test, action, System.nanoTime() + 5_000_000_000L);
    }

    private static void await(BooleanSupplier test, Runnable action, long deadline) {
        if (test.getAsBoolean()) action.run();
        else if (System.nanoTime() > deadline) fail(new AssertionError("Expected instance control is absent"));
        else later(40, () -> await(test, action, deadline));
    }

    private static void later(double milliseconds, Runnable action) {
        var pause = new PauseTransition(Duration.millis(milliseconds));
        pause.setOnFinished(event -> {
            try { action.run(); } catch (Throwable failure) { fail(failure); }
        });
        pause.play();
    }

    private static void check(boolean test, String message) { if (!test) throw new AssertionError(message); }
    private static void fail(Throwable failure) { failure.printStackTrace(); System.exit(1); }
}
