package io.pclnt.ui;

import io.pclnt.minecraft.TaskIo;
import java.nio.file.*;
import javafx.animation.*;
import javafx.application.Platform;
import javafx.concurrent.Task;
import javafx.css.*;
import javafx.scene.*;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.scene.paint.Color;
import javafx.scene.shape.Rectangle;
import javafx.stage.Stage;
import javafx.util.Duration;

/** Checks exact plain-card colors and paint continuity under repeated CSS reapplication. */
public final class InstallUiRegression {
    static Stage stage;
    static StackPane frame, page;
    static PclCard card;
    static Button button;
    static Color previous;
    static Background target;
    static int samples;
    static boolean exiting;

    static void check(boolean value, String message) { if (!value) throw new AssertionError(message); }
    static void later(int ms, Runnable action) {
        var pause = new PauseTransition(Duration.millis(ms));
        pause.setOnFinished(event -> {
            try { action.run(); } catch (Throwable error) { error.printStackTrace(); System.exit(1); }
        });
        pause.play();
    }
    static void hover(Node node, boolean value) {
        try {
            var method = Node.class.getDeclaredMethod("setHover", boolean.class);
            method.setAccessible(true);
            method.invoke(node, value);
        } catch (ReflectiveOperationException error) { throw new RuntimeException(error); }
    }
    static Color fill(Region region) { return (Color) region.getBackground().getFills().getFirst().getFill(); }
    static void color(Color actual, String expected) {
        check(actual.equals(Color.web(expected)), "Expected " + expected + ", got " + actual);
    }
    public static void main(String[] args) throws Exception {
        Platform.startup(() -> later(10, InstallUiRegression::start));
    }
    static void start() {
        stage = new Stage();
        stage.setOpacity(0);
        button = new Button("连续变色");
        button.setStyle("-fx-background-color: #000000;");
        card = PclCard.fixed("测试卡片", button);
        page = new StackPane(card);
        page.getStyleClass().add("page-host");
        page.pseudoClassStateChanged(PseudoClass.getPseudoClass("plain-background"), true);
        frame = new StackPane(page);
        frame.setId("frame");
        frame.getStyleClass().add("launcher");
        var scene = new Scene(frame, 650, 350);
        scene.getStylesheets().add(InstallUiRegression.class.getResource("launcher.css").toExternalForm());
        stage.setScene(scene);
        stage.show();
        later(300, () -> {
            color(fill(card), "#FDFDFE");
            hover(card, true);
            later(150, () -> {
                color((Color)((Rectangle)card.lookup(".pcl-card-tint")).getFill(), "#FBFCFF");
                check(card.lookup(".pcl-card-tint").getOpacity() == 1, "Hover tint not settled");
                frame.pseudoClassStateChanged(ThemeMode.DARK, true);
                frame.applyCss();
                later(150, () -> {
                    color(fill(card), "#303132");
                    color((Color)((Rectangle)card.lookup(".pcl-card-tint")).getFill(), "#2A2D2F");
                    previous = fill(button);
                    button.setStyle("-fx-background-color: #ffffff;");
                    button.applyCss();
                    target = solidTarget(Color.WHITE);
                    check(fill(button).getBrightness() < .25, "CSS target flashed before animation");
                    sample();
                });
            });
        });
    }
    @SuppressWarnings("unchecked")
    static void sample() {
        later(12, () -> {
            Color current = fill(button);
            check(Math.abs(current.getRed() - previous.getRed()) < .5, "Paint jumped to target then back");
            if (!exiting) check(current.getRed() + .025 >= previous.getRed(), "Entering color moved backwards");
            else check(current.getRed() - .025 <= previous.getRed(), "Interrupted color moved backwards");
            previous = current;
            ((StyleableProperty<Background>)button.backgroundProperty()).applyStyle(StyleOrigin.INLINE, target);
            check(Math.abs(fill(button).getRed() - current.getRed()) < .01, "CSS reapplication overwrote rendered frame");
            if (++samples == 5) {
                exiting = true;
                button.setStyle("-fx-background-color: #000000;");
                button.applyCss();
                target = solidTarget(Color.BLACK);
            }
            if (samples < 28) sample();
            else {
                color(fill(button), "#000000");
                System.out.println("Plain light/dark card colors, hover colors, CSS repaint continuity and interrupted hover passed");
                taskCard();
            }
        });
    }
    static Background solidTarget(Color color) {
        return new Background(button.getBackground().getFills().stream()
                .map(fill -> new BackgroundFill(color, fill.getRadii(), fill.getInsets())).toArray(BackgroundFill[]::new));
    }
    static void taskCard() {
        try {
            System.setProperty("pclnt.dataDir", Files.createTempDirectory(Path.of("target"), "task-card-regression-").toAbsolutePath().toString());
            var options = new AppearanceOptions();
            var monitor = new TaskMonitor(options);
            var task = new Task<Void>() {
                @Override protected Void call() throws Exception {
                    TaskIo.stage("json", "下载原版 json 文件", 1, 1);
                    TaskIo.stage("libraries", "下载原版支持库文件", 14, 100);
                    TaskIo.stage("assets", "下载原版资源文件", 22, 100);
                    TaskIo.stage("forge", "下载 Forge 主文件", 1, 1);
                    TaskIo.stage("analyze", "分析 Forge 支持库文件", 1, 1);
                    TaskIo.stage("download", "下载 Forge 支持库文件", 16, 100);
                    TaskIo.stage("install", "安装 Forge（方式 A）", -1, 1);
                    TaskIo.stage("game", "安装游戏", -1, 1);
                    Thread.sleep(1000);
                    return null;
                }
            };
            page.getChildren().setAll(monitor.view());
            monitor.start("1.15.2-Forge_31.2.62 安装", "example.jar", task, false, true);
            later(500, () -> {
                check(frame.lookupAll(".task-stage-marker").size() == 8, "Missing task stage rows");
                var text = frame.lookupAll(".task-stage-marker").stream().map(Label.class::cast).map(Label::getText).toList();
                check(text.contains("14%") && text.contains("22%") && text.contains("16%") && text.contains("✓") && text.contains("•••"), "Stage markers " + text);
                check(((Label)frame.lookup(".task-summary")).getText().startsWith("总进度：44.00%"), "Stage progress not reflected in total");
                check(((Label)frame.lookup(".task-stage-marker")).getWidth() == 50, "Original marker column width");
                var completed = frame.lookupAll(".task-stage-marker").stream().map(Label.class::cast)
                        .filter(label -> label.getText().equals("✓")).findFirst().orElseThrow();
                var tick = completed.getGraphic().getLayoutBounds();
                check(Math.abs(tick.getWidth() - 15) < .01 && Math.abs(tick.getHeight() - 12.5) < .01,
                        "Completed checkmark stretched: " + tick);
                var waiting = frame.lookupAll(".task-stage-marker").stream().map(Label.class::cast)
                        .filter(label -> label.getText().equals("•••")).findFirst().orElseThrow();
                var dots = (Group) waiting.getGraphic();
                check(dots.getChildren().size() == 3 && dots.getLayoutBounds().getWidth() == 18, "Waiting marker span");
                for (var dot : dots.getChildren()) {
                    var bounds = dot.localToScene(dot.getBoundsInLocal());
                    check(bounds.getWidth() == 4 && bounds.getHeight() == 4, "Waiting dot stretched: " + bounds);
                }
                var image = frame.snapshot(null, null);
                var out = new java.awt.image.BufferedImage((int)image.getWidth(), (int)image.getHeight(), java.awt.image.BufferedImage.TYPE_INT_ARGB);
                for (int y=0;y<out.getHeight();y++) for (int x=0;x<out.getWidth();x++) out.setRGB(x,y,image.getPixelReader().getArgb(x,y));
                try { javax.imageio.ImageIO.write(out,"png",Path.of("target/task-card-regression.png").toFile()); }
                catch (java.io.IOException error) { throw new RuntimeException(error); }
                later(1000, () -> {
                    var remove = frame.lookupAll(".task-card-actions .pcl-action-icon").stream().filter(Node::isVisible).map(Button.class::cast).findFirst().orElseThrow();
                    check(remove.getAccessibleText().equals("删除任务记录"), "Completed action not delete");
                    remove.fire();
                    check(frame.lookupAll(".task-stage-marker").isEmpty(), "Completed record not deleted");
                    System.out.println("Installation stage rows, real percentages, waiting/completed marks and record deletion passed");
                    stage.close(); Platform.exit();
                });
            });
        } catch (Exception error) { throw new RuntimeException(error); }
    }
}
