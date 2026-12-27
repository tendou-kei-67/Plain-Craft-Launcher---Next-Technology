package io.pclnt.ui;

import javafx.animation.Interpolator;
import javafx.animation.ParallelTransition;
import javafx.animation.Timeline;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.layout.StackPane;

/** Text action with a fixed hit area and an independently animated face. */
final class FloatingPillButton extends Button {
    private final ParallelTransition entrance;

    FloatingPillButton(String title, String icon, double size, Runnable action) {
        super(title);
        getStyleClass().add("floating-pill");
        var label = new Label();
        label.textProperty().bind(textProperty());
        label.getStyleClass().add("floating-pill-label");
        PclArtwork.setIcon(label, icon, size, 18);
        var hover = new javafx.scene.layout.Region();
        hover.getStyleClass().add("floating-pill-hover");
        hover.setOpacity(0);
        var face = new StackPane(hover, label);
        face.getStyleClass().add("floating-pill-face");
        face.setMouseTransparent(true);
        face.scaleYProperty().bind(face.scaleXProperty());
        setGraphic(face);
        setPickOnBounds(true);
        setOnAction(event -> action.run());
        var motion = new Timeline[2];
        armedProperty().addListener((observable, before, armed) -> {
            if (motion[0] != null) motion[0].stop();
            if (armed) {
                motion[0] = UiMotion.pressExtra(face.scaleXProperty());
            } else {
                motion[0] = UiMotion.track(face.scaleXProperty(), 1, 0, isHover() ? 300 : 500,
                        isHover() ? UiMotion.BACK_MIDDLE : UiMotion.OUT_MIDDLE);
            }
            motion[0].play();
        });
        hoverProperty().addListener((observable, before, over) -> {
            if (motion[1] != null) motion[1].stop();
            motion[1] = UiMotion.track(hover.opacityProperty(), over ? 1 : 0, 0, over ? 120 : 150, Interpolator.LINEAR);
            motion[1].play();
        });
        setScaleX(0);
        scaleYProperty().bind(scaleXProperty());
        setOpacity(0);
        setMouseTransparent(true);
        entrance = new ParallelTransition(
                UiMotion.track(opacityProperty(), 1, 50, 80, Interpolator.LINEAR),
                UiMotion.track(scaleXProperty(), 1, 50, 400,
                        UiMotion.additive(.85, 160, 400, UiMotion.OUT_MIDDLE, UiMotion.BACK_MIDDLE)));
        sceneProperty().addListener((observable, before, scene) -> {
            if (scene == null) {
                entrance.stop();
                setScaleX(0);
                setOpacity(0);
                setMouseTransparent(true);
            } else {
                entrance.playFromStart();
                setMouseTransparent(false);
            }
        });
    }

    ParallelTransition exitMotion() {
        entrance.pause();
        setMouseTransparent(true);
        return new ParallelTransition(
                UiMotion.track(opacityProperty(), 0, 50, 50, Interpolator.LINEAR),
                UiMotion.track(scaleXProperty(), 0, 0, 100, UiMotion.IN_WEAK));
    }
}
