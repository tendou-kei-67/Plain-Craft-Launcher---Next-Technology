package io.pclnt.ui;

import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.event.Event;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.scene.paint.LinearGradient;
import javafx.stage.Stage;
import javafx.stage.StageStyle;
import javafx.util.Duration;

public final class NotificationUiRegression {
    private final Button open = new Button();
    private final BorderPane frame = new BorderPane(new Region(), open, null, null, null);
    private final Notifications notifications = new Notifications(frame, open);
    private Stage stage;
    private Region drawer;
    private Region scrim;
    private VBox toasts;

    public static void main(String[] args) {
        Platform.startup(() -> new NotificationUiRegression().start());
    }

    private void start() {
        frame.getStyleClass().add("launcher");
        open.getStyleClass().add("window-button");
        var scene = new Scene(frame, 811, 471);
        scene.getStylesheets().add(getClass().getResource("launcher.css").toExternalForm());
        stage = new Stage(StageStyle.UNDECORATED);
        stage.setOpacity(0);
        stage.setScene(scene);
        stage.show();
        drawer = (Region) frame.lookup("#notificationDrawer");
        scrim = (Region) frame.lookup("#notificationScrim");
        toasts = (VBox) frame.lookup("#notificationToasts");
        notifications.post("一条能触发横向省略的测试提示".repeat(16), Notifications.Kind.INFO);
        later(550, this::verifyToast);
    }

    private void verifyToast() {
        var label = (Label) toasts.getChildren().getFirst();
        var bounds = label.localToScene(label.getLayoutBounds());
        close(bounds.getMinX(), -20, "Toast left position");
        close(frame.getHeight() - bounds.getMaxY(), 20, "Toast bottom margin");
        close(frame.getWidth() - bounds.getMaxX(), 20, "Long toast right margin");
        close(label.getHeight(), 26, "Toast height");
        var paint = (LinearGradient) label.getBackground().getFills().getFirst().getFill();
        check(paint.getStops().getFirst().getColor().equals(Color.rgb(37, 155, 252, 215 / 255.0)), "Wrong PCL-2 toast gradient");
        notifications.post(label.getText(), Notifications.Kind.SUCCESS);
        check(toasts.getChildren().size() == 1, "Duplicate created a second toast");
        open.fire();
        var scrimOpacity = scrim.getOpacity();
        check(scrimOpacity == 0 && drawer.getParent().isVisible(), "Drawer did not start at zero progress");
        later(110, this::verifyDuringOpen);
    }

    private void verifyDuringOpen() {
        double opacity = scrim.getOpacity();
        check(opacity > 0 && opacity < .35, "No intermediate scrim animation frame");
        synchronizedPosition();
        pressEscape(drawer);
        double before = scrim.getOpacity();
        open.fire();
        close(scrim.getOpacity(), before, "Opening after interrupted close jumped");
        later(420, () -> {
            openGeometry();
            stage.setWidth(901);
            stage.setHeight(551);
            later(200, () -> {
                openGeometry();
                pressEscape(drawer);
                later(420, this::verifyClosed);
            });
        });
    }

    private void openGeometry() {
        close(drawer.getHeight(), frame.getHeight(), "Drawer height");
        close(drawer.getWidth(), frame.getWidth() / 4, "Drawer width");
        close(drawer.getBoundsInParent().getMaxX(), frame.getWidth(), "Drawer right edge");
        close(scrim.getOpacity(), .35, "Open scrim opacity");
    }

    private void synchronizedPosition() {
        close(drawer.getTranslateX() / (frame.getWidth() / 4) + scrim.getOpacity() / .35, 1, "Drawer and scrim use different progress");
    }

    private void verifyClosed() {
        close(scrim.getOpacity(), 0, "Closed scrim opacity");
        check(!drawer.getParent().isVisible(), "Closed overlay still covers the page");
        check(stage.getScene().getFocusOwner() == open, "Close did not restore focus to the header");
        System.out.println("PASS: PCL-2 toast shape, clipping, deduplication, unified drawer/scrim progress, resize and keyboard close");
        stage.hide();
        Platform.exit();
    }

    private static void pressEscape(Node target) {
        Event.fireEvent(target, new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.ESCAPE, false, false, false, false));
    }

    private static void later(int millis, Runnable action) {
        var pause = new PauseTransition(Duration.millis(millis));
        pause.setOnFinished(event -> {
            try { action.run(); } catch (Throwable failure) { failure.printStackTrace(); System.exit(1); }
        });
        pause.play();
    }

    private static void close(double value, double expected, String detail) {
        check(Math.abs(value - expected) < .02, detail + " expected " + expected + ", got " + value);
    }

    private static void check(boolean condition, String detail) {
        if (!condition) throw new AssertionError(detail);
    }
}
