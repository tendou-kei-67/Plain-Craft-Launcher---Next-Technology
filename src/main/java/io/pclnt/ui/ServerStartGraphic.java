package io.pclnt.ui;

import javafx.animation.Animation;
import javafx.animation.Interpolator;
import javafx.animation.Transition;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.layout.Pane;
import javafx.scene.shape.Circle;
import javafx.util.Duration;

/** A fixed-size, theme-coloured ring. Each dot slows down at the top of its orbit. */
final class ServerStartGraphic extends Pane {
    private final Node original;
    private final Circle[] dots = new Circle[5];

    static void update(Button button, boolean starting, String normalText) {
        button.setText(starting ? "开启中" : normalText);
        if (button.getGraphic() instanceof ServerStartGraphic ring) {
            if (!starting) button.setGraphic(ring.original);
        } else if (starting) {
            button.setGraphic(new ServerStartGraphic(button));
        }
    }

    private ServerStartGraphic(Button button) {
        original = button.getGraphic();
        setMouseTransparent(true);
        setMinSize(16,16);
        setPrefSize(16,16);
        setMaxSize(16,16);
        for (int i=0; i<dots.length; i++) {
            var dot = dots[i] = new Circle(1.18);
            dot.fillProperty().bind(button.textFillProperty());
            getChildren().add(dot);
        }
        var orbit = new Transition() {
            {
                setCycleDuration(Duration.millis(2900));
                setCycleCount(Animation.INDEFINITE);
                setInterpolator(Interpolator.LINEAR);
            }
            @Override protected void interpolate(double fraction) { draw(fraction); }
        };
        draw(0);
        sceneProperty().addListener((o,old,scene) -> {
            if (scene == null) orbit.stop();
            else orbit.play();
        });
    }

    private void draw(double fraction) {
        for (int i=0; i<dots.length; i++) {
            double phase = (fraction + 1 - .046*i) * 4*Math.PI;
            double angle = phase - .34*Math.sin(phase);
            dots[i].setCenterX(8 + 6.55*Math.sin(angle));
            dots[i].setCenterY(8 - 6.55*Math.cos(angle));
        }
    }
}
