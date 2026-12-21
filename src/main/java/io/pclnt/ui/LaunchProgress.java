package io.pclnt.ui;

import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import javafx.animation.Animation;
import javafx.animation.Interpolator;
import javafx.animation.KeyFrame;
import javafx.animation.KeyValue;
import javafx.animation.Timeline;
import javafx.application.Platform;
import javafx.beans.property.SimpleDoubleProperty;
import javafx.beans.value.ObservableNumberValue;
import javafx.beans.value.ObservableStringValue;
import javafx.geometry.HPos;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Label;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.scene.transform.Shear;
import javafx.util.Duration;

/** PageLaunchLeft.PanLaunching, excluding the separate bottom cancel action. */
final class LaunchProgress extends VBox {
    private final SimpleDoubleProperty fill = new SimpleDoubleProperty();
    private final Label percent = new Label("0.00 %");
    private final GridPane info = new GridPane();
    private LaunchTrivia hint;
    private double shown;
    private Timeline motion;

    LaunchProgress(String instance, String method, ObservableStringValue message,
                   ObservableNumberValue progress, boolean showTrivia) {
        setAlignment(Pos.CENTER);
        setMinWidth(0);
        getStyleClass().add("launch-loading");
        var loading = new PclLoading();
        setMargin(loading, new Insets(3, 0, 5, 0)); // 10 px minus the original stack's 7 px offset
        var title = heading("正在启动游戏", "launch-title", 10, 15);
        var name = heading(instance, "launch-instance", 5, 40);
        var bar = bar();
        // The 300 px sidebar reserves one pixel for the right divider.
        setMargin(bar, new Insets(12, 30, 27, 29));
        info.setHgap(15);
        // JavaFX includes 2 px of additional leading in the 12.5 px font's line box.
        info.setVgap(3);
        info.setPadding(new Insets(0, 0, 9, 0));
        info.setMaxWidth(USE_PREF_SIZE);
        info.getStyleClass().add("launch-status");
        var stage = new Label();
        stage.getStyleClass().add("card-text");
        stage.textProperty().bind(message.map(value -> value.isBlank() ? "初始化" : value).orElse("初始化"));
        row(info, 0, "当前步骤", stage);
        row(info, 1, "登录方式", new Label(method));
        var progressCaption = row(info, 2, "启动进度", percent);
        getChildren().addAll(loading, title, name, bar, info);
        if (showTrivia) {
            CompletableFuture.supplyAsync(LaunchTrivia::choose, Thread::startVirtualThread).thenAcceptAsync(tip -> {
                if (tip.isEmpty()) return;
                hint = new LaunchTrivia(tip);
                hint.setManaged(false);
                hint.setOpacity(0);
                getChildren().add(hint);
                requestLayout();
                // A fast game can complete window detection before the next JavaFX pulse.
                // Display the tip immediately. Only the percentage depends on the launch stage.
                UiMotion.track(hint.opacityProperty(), 1, 0, 100, Interpolator.LINEAR).play();
                var fade = new Timeline(
                        new KeyFrame(Duration.ZERO, new KeyValue(progressCaption.opacityProperty(), .5),
                                new KeyValue(percent.opacityProperty(), 1)),
                        new KeyFrame(Duration.millis(100), new KeyValue(progressCaption.opacityProperty(), 0, Interpolator.LINEAR),
                                new KeyValue(percent.opacityProperty(), 0, Interpolator.LINEAR)));
                message.subscribe(value -> {
                    boolean waiting = "等待游戏窗口出现".equals(value) || "等待游戏加载完成".equals(value);
                    fade.stop();
                    if (waiting) {
                        fade.playFromStart();
                    } else {
                        progressCaption.setOpacity(.5);
                        percent.setOpacity(1);
                    }
                });
            }, Platform::runLater);
        }
        var tick = new Timeline(new KeyFrame(Duration.millis(100), event -> advance(progress.doubleValue())));
        tick.setCycleCount(Animation.INDEFINITE);
        sceneProperty().addListener((obs, old, scene) -> {
            if (scene != null) tick.play();
            else {
                tick.stop();
                if (motion != null) motion.stop();
            }
        });
    }

    @Override protected void layoutChildren() {
        super.layoutChildren();
        if (hint == null) return;
        // Keep the same position before and after the percentage fades away.
        double w = Math.max(0, Math.min(260, getWidth() - 39));
        double h = hint.prefHeight(w);
        double y = info.getLayoutY() + info.getHeight();
        double shift = Math.max(0, y + h + 2 - getHeight());
        if (shift > 0) {
            for (var node : getManagedChildren()) node.setLayoutY(node.getLayoutY() - shift);
        }
        hint.resizeRelocate(snapPositionX((getWidth() - w) / 2), y - shift, w, h);
    }

    private static Label heading(String text, String style, int top, int sides) {
        var label = new Label(text);
        label.getStyleClass().add(style);
        label.setMinWidth(0);
        label.getTransforms().add(new Shear(Math.tan(Math.toRadians(-3)), 0));
        setMargin(label, new Insets(top, sides, 0, sides));
        return label;
    }

    private static Label row(GridPane grid, int index, String caption, Label value) {
        var key = new Label(caption);
        key.setOpacity(.5);
        GridPane.setHalignment(key, HPos.RIGHT);
        grid.addRow(index, key, value);
        return key;
    }

    private HBox bar() {
        var bar = new HBox();
        bar.setAccessibleText("启动进度");
        bar.getStyleClass().add("pcl-launch-progress");
        bar.setMinHeight(4);
        bar.setPrefHeight(4);
        bar.setMaxHeight(4);
        var finished = new Region();
        finished.getStyleClass().add("launch-progress-finished");
        var rest = new Region();
        rest.getStyleClass().add("launch-progress-rest");
        HBox.setHgrow(rest, Priority.ALWAYS);
        finished.prefWidthProperty().bind(bar.widthProperty().multiply(fill));
        finished.maxWidthProperty().bind(finished.prefWidthProperty());
        bar.getChildren().addAll(finished, rest);
        return bar;
    }

    private void advance(double progress) {
        // PageLaunchLeft.LaunchingRefresh eases the displayed value toward the measured value every 100 ms.
        double target = Math.clamp(progress, 0, 1);
        if (shown == target || !Double.isFinite(target)) return;
        shown = Math.min(target, shown + (target - shown) * .1 + .0025);
        percent.setText(String.format(Locale.ROOT, "%.2f %%", shown * 100));
        if (motion != null) motion.stop();
        motion = UiMotion.track(fill, shown, 0, 130, UiMotion.OUT_MIDDLE);
        motion.play();
    }

}
