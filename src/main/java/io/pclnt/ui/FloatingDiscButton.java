package io.pclnt.ui;

import javafx.animation.Interpolator;
import javafx.animation.ParallelTransition;
import javafx.animation.Timeline;
import javafx.beans.binding.Bindings;
import javafx.beans.property.SimpleDoubleProperty;
import javafx.beans.value.ObservableBooleanValue;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.util.Duration;

/** The 40 px PCL MyExtraButton with optional bottom-up progress. */
final class FloatingDiscButton extends StackPane {
    private static final int DIAMETER = 40;
    private static final int TOP_INSET = 10;
    private final Button button;
    private final ObservableBooleanValue shown;
    private final StackPane disc;
    private final StackPane artwork = new StackPane();
    private final Region hoverFill = new Region();
    private final SimpleDoubleProperty slotHeight = new SimpleDoubleProperty();
    private ParallelTransition appearance;
    private Timeline press;
    private Timeline hoverColor;

    FloatingDiscButton(String id, String title, String icon, ObservableBooleanValue shown, Runnable action) {
        this.shown = shown;
        button = TaskMonitor.iconButton(title, icon, 16, action);
        button.setId(id);
        button.getStyleClass().add("minecraft-close-float");
        button.getTooltip().setShowDelay(Duration.millis(1000));
        button.getTooltip().setShowDuration(Duration.millis(Integer.MAX_VALUE));
        button.setPickOnBounds(true);
        button.setMinWidth(DIAMETER);
        button.setPrefWidth(DIAMETER);
        button.setMaxWidth(DIAMETER);
        button.minHeightProperty().bind(slotHeight);
        button.prefHeightProperty().bind(slotHeight);
        button.maxHeightProperty().bind(slotHeight);

        artwork.getChildren().setAll(button.getGraphic());
        button.setGraphic(null);
        hoverFill.getStyleClass().add("minecraft-close-hover");
        hoverFill.setOpacity(0);
        disc = new StackPane(hoverFill, artwork);
        disc.getStyleClass().add("minecraft-close-disc");
        disc.setMouseTransparent(true);
        disc.setMinWidth(DIAMETER);
        disc.setPrefWidth(DIAMETER);
        disc.setMaxWidth(DIAMETER);
        var discHeight = Bindings.max(0, slotHeight.subtract(TOP_INSET));
        disc.minHeightProperty().bind(discHeight);
        disc.prefHeightProperty().bind(discHeight);
        disc.maxHeightProperty().bind(discHeight);
        disc.scaleYProperty().bind(disc.scaleXProperty());
        button.setGraphic(disc);

        button.armedProperty().addListener((observable, old, armed) -> animatePress(armed));
        button.hoverProperty().addListener((observable, old, hover) -> {
            if (!hover && !button.isArmed()) animatePress(false);
            if (hoverColor != null) hoverColor.stop();
            hoverColor = UiMotion.track(hoverFill.opacityProperty(), hover ? 1 : 0, 0,
                    hover ? 120 : 150, Interpolator.LINEAR);
            hoverColor.play();
        });
        setPickOnBounds(false);
        setAlignment(Pos.BOTTOM_RIGHT);
        setMinWidth(DIAMETER);
        setMaxWidth(DIAMETER);
        minHeightProperty().bind(slotHeight);
        prefHeightProperty().bind(slotHeight);
        maxHeightProperty().bind(slotHeight);
        getChildren().add(button);
        setScaleX(0);
        scaleYProperty().bind(scaleXProperty());
        setVisible(false);
        setManaged(false);
        this.shown.addListener(ignored -> reveal(this.shown.get()));
        if (this.shown.get()) reveal(true);
    }

    void updateIcon(String icon, double size, String tooltip) {
        if (tooltip.equals(button.getAccessibleText())) return;
        PclArtwork.setIcon(button, icon, size, 16);
        var graphic = button.getGraphic();
        button.setGraphic(null);
        artwork.getChildren().setAll(graphic);
        button.setGraphic(disc);
        button.setAccessibleText(tooltip);
        button.getTooltip().setText(tooltip);
    }

    void rightClick(Runnable action) {
        button.addEventHandler(javafx.scene.input.MouseEvent.MOUSE_CLICKED, event -> {
            if (event.getButton() == javafx.scene.input.MouseButton.SECONDARY) {
                action.run();
                event.consume();
            }
        });
    }

    void showProgress(javafx.beans.value.ObservableNumberValue fraction) {
        var shade = new Region();
        shade.setStyle("-fx-background-color: rgba(255,255,255,0.184); -fx-background-radius: 20px;");
        var rectangle = new javafx.scene.shape.Rectangle(DIAMETER, DIAMETER);
        var position = new SimpleDoubleProperty();
        rectangle.yProperty().bind(position);
        rectangle.heightProperty().bind(disc.heightProperty().subtract(position));
        shade.setClip(rectangle);
        var motion = new javafx.animation.Timeline[1];
        Runnable update = () -> {
            if (motion[0] != null) motion[0].stop();
            double target = disc.getHeight() * (1 - Math.clamp(fraction.doubleValue(), 0, 1));
            motion[0] = UiMotion.track(position, target, 0, 100, Interpolator.LINEAR);
            motion[0].play();
        };
        fraction.addListener(ignored -> update.run());
        disc.heightProperty().addListener(ignored -> update.run());
        disc.getChildren().add(1, shade);
        update.run();
    }

    private void reveal(boolean show) {
        if (appearance != null) appearance.stop();
        setMouseTransparent(!show);
        if (show) {
            setManaged(true);
            setVisible(true);
        }
        double start = getScaleX();
        var entrance = new Interpolator() {
            @Override protected double curve(double t) { return t; }
            @Override public double interpolate(double from, double to, double t) {
                return start + (.3 - start) * UiMotion.OUT_WEAK.interpolate(0.0, 1.0, t)
                        + .7 * UiMotion.BACK_WEAK.interpolate(0.0, 1.0, t);
            }
        };
        appearance = new ParallelTransition(
                UiMotion.track(scaleXProperty(), show ? 1 : 0, show ? 60 : 0, show ? 500 : 100,
                        show ? entrance : UiMotion.IN_WEAK),
                UiMotion.track(slotHeight, show ? DIAMETER + TOP_INSET : 0, show ? 0 : 100, show ? 200 : 400,
                        show ? UiMotion.OUT_WEAK : UiMotion.OUT_MIDDLE));
        if (!show) appearance.setOnFinished(event -> {
            setVisible(false);
            setManaged(false);
        });
        appearance.play();
    }

    private void animatePress(boolean armed) {
        if (press != null) press.stop();
        if (!armed) {
            press = UiMotion.track(disc.scaleXProperty(), 1, 0, button.isHover() ? 300 : 500,
                    button.isHover() ? UiMotion.BACK_MIDDLE : UiMotion.OUT_MIDDLE);
        } else {
            double start = disc.getScaleX();
            var easing = new Interpolator() {
                @Override protected double curve(double t) { return t; }
                @Override public double interpolate(double from, double to, double t) {
                    return start + (.85 - start) * UiMotion.OUT_STRONG.interpolate(0.0, 1.0, t)
                            - .05 * UiMotion.OUT_MIDDLE.interpolate(0.0, 1.0, Math.min(1, t * 800 / 60));
                }
            };
            press = UiMotion.track(disc.scaleXProperty(), .8, 0, 800, easing);
        }
        press.play();
    }
}
