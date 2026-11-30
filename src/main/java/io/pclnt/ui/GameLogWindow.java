package io.pclnt.ui;

import io.pclnt.minecraft.VanillaInstaller.Instance;
import io.pclnt.minecraft.GameCrashWatch;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.concurrent.Task;
import javafx.scene.Scene;
import javafx.scene.control.TextArea;
import javafx.scene.layout.BorderPane;
import javafx.stage.Stage;
import javafx.util.Duration;

/** A bounded tail of the process log for the instance test launch. */
final class GameLogWindow {
    private GameLogWindow() {}

    static void show(Stage owner, Instance instance) {
        var log = instance.directory().resolve(GameCrashWatch.OUTPUT);
        var console = new TextArea();
        console.setEditable(false);
        console.setStyle("-fx-font-family: monospace;");
        var frame = new BorderPane(console);
        var stage = new Stage();
        stage.initOwner(owner);
        stage.setTitle(instance.id() + " - 游戏实时日志");
        stage.setScene(new Scene(frame, 780, 430));
        var refresh = new Runnable() {
            private boolean reading;
            private long length = -1;
            @Override public void run() {
                if (reading) return;
                reading = true;
                var task = new Task<String>() {
                    private long nextLength;
                    @Override protected String call() throws IOException {
                        try (var file = new RandomAccessFile(log.toFile(), "r")) {
                            nextLength = file.length();
                            if (length == nextLength) return null;
                            int count = (int) Math.min(nextLength, 128 * 1024);
                            file.seek(nextLength - count);
                            byte[] bytes = new byte[count];
                            file.readFully(bytes);
                            return new String(bytes, StandardCharsets.UTF_8);
                        }
                    }
                    @Override protected void succeeded() { length = nextLength; }
                };
                task.setOnSucceeded(event -> {
                    reading = false;
                    if (task.getValue() == null || !stage.isShowing()) return;
                    boolean follow = console.getCaretPosition() >= console.getLength();
                    double offset = console.getScrollTop();
                    console.setText(task.getValue());
                    if (follow) console.positionCaret(console.getLength());
                    else console.setScrollTop(offset);
                });
                task.setOnFailed(event -> reading = false);
                Thread.startVirtualThread(task);
            }
        };
        var timer = new Timeline(new KeyFrame(Duration.millis(500), event -> refresh.run()));
        timer.setCycleCount(Timeline.INDEFINITE);
        stage.setOnHidden(event -> timer.stop());
        stage.show();
        refresh.run();
        timer.play();
    }
}
