package io.pclnt.ui;

import io.pclnt.minecraft.*;
import java.net.http.HttpClient;
import java.nio.file.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.stream.Stream;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.scene.*;
import javafx.scene.control.*;
import javafx.scene.layout.BorderPane;
import javafx.stage.Stage;
import javafx.util.Duration;

/** Opt-in network/UI check using an older public data-pack ZIP in an isolated temporary world. */
public final class DatapackUpdateUiLive {
    static Stage stage;
    static BorderPane frame;
    static Path world, original;
    static Button update;
    static TaskMonitor monitor;
    static final AtomicBoolean writing = new AtomicBoolean();
    static long deadline;

    static void check(boolean value, String message) { if (!value) throw new AssertionError(message); }
    static Stream<Node> nodes(Node node) {
        return node instanceof Parent p ? Stream.concat(Stream.of(node), p.getChildrenUnmodifiable().stream().flatMap(DatapackUpdateUiLive::nodes))
                : Stream.of(node);
    }
    static void later(int ms, Runnable action) {
        var pause = new PauseTransition(Duration.millis(ms));
        pause.setOnFinished(event -> {
            try { action.run(); } catch (Throwable error) { error.printStackTrace(); System.exit(1); }
        });
        pause.play();
    }
    static void await(BooleanSupplier condition, Runnable done) {
        if (condition.getAsBoolean()) done.run();
        else if (System.nanoTime() > deadline) throw new AssertionError(nodes(frame).filter(Label.class::isInstance)
                .map(Label.class::cast).map(Label::getText).toList());
        else later(120, () -> await(condition, done));
    }
    static Button dialog(String text) {
        return nodes(frame).filter(Button.class::isInstance).map(Button.class::cast)
                .filter(button -> button.getStyleClass().contains("pcl-dialog-button") && text.equals(button.getText())).findFirst().orElseThrow();
    }
    public static void main(String[] args) throws Exception {
        world = Files.createTempDirectory(Path.of("target"), "datapack-ui-live-update-").toAbsolutePath();
        original = Files.copy(Path.of(args[0]), Files.createDirectory(world.resolve("datapacks")).resolve("renamed.zip.disabled"));
        System.setProperty("pclnt.dataDir", world.resolve("launcher-data").toString());
        Platform.startup(() -> later(10, () -> start(args[1])));
    }
    static void start(String version) {
        frame = new BorderPane();
        frame.setId("frame");
        frame.getStyleClass().add("launcher");
        stage = new Stage(); stage.setOpacity(0);
        var scene = new Scene(frame, 860, 530);
        scene.getStylesheets().add(DatapackUpdateUiLive.class.getResource("launcher.css").toExternalForm());
        stage.setScene(scene);
        monitor = new TaskMonitor(new AppearanceOptions());
        var http = HttpClient.newBuilder().connectTimeout(java.time.Duration.ofSeconds(15)).followRedirects(HttpClient.Redirect.NORMAL).build();
        var services = new InstanceResourcesPage.DatapackServices(new CommunityResources(http, ""), () -> version, monitor);
        var page = new InstanceResourcesPage(world, CommunityResources.Kind.DATAPACK, frame, null,
                new Notifications(frame, new Button()), () -> false, ignored -> {}, writing::set, services, ignored -> {});
        frame.setCenter(page.view());
        stage.show();
        deadline = System.nanoTime() + java.time.Duration.ofMinutes(3).toNanos();
        await(() -> nodes(frame).anyMatch(node -> node instanceof Button button && "更新 renamed.zip".equals(button.getAccessibleText())), () -> {
            check(nodes(frame).filter(ComboBox.class::isInstance).map(ComboBox.class::cast).anyMatch(box -> box.getItems().contains("可更新")), "Missing updates filter");
            update = nodes(frame).filter(Button.class::isInstance).map(Button.class::cast)
                    .filter(button -> "更新 renamed.zip".equals(button.getAccessibleText())).findFirst().orElseThrow();
            update.fire();
            later(450, () -> {
                check(frame.lookup(".pcl-dialog-card") != null, "Missing PCL confirmation dialog");
                dialog("取消").fire();
                later(400, () -> {
                    check(Files.isRegularFile(original) && !writing.get(), "Cancel modified the archive");
                    update.fire();
                    later(450, () -> {
                        dialog("确定").fire();
                        later(400, () -> await(() -> !Files.exists(original) && !writing.get(), DatapackUpdateUiLive::finished));
                    });
                });
            });
        });
    }
    static void finished() {
        try {
            var updated = WorldDatapacks.describe(world);
            check(updated.size() == 1 && updated.getFirst().state() == WorldDatapacks.State.DISABLED, "UI update changed disabled state");
            frame.setCenter(monitor.view());
            frame.applyCss();
            frame.layout();
            check(nodes(monitor.view()).filter(Label.class::isInstance).map(Label.class::cast)
                    .anyMatch(label -> label.getText().startsWith("更新数据包 · ")), "Update not recorded in task manager");
            System.out.println("Live data-pack identification, update filter, cancel/confirm dialog, task manager and disabled archive replacement passed");
            stage.close(); Platform.exit();
        } catch (Exception error) { throw new RuntimeException(error); }
    }
}
