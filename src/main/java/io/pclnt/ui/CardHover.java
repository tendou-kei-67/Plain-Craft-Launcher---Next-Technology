package io.pclnt.ui;

import javafx.animation.Interpolator;
import javafx.animation.KeyFrame;
import javafx.animation.KeyValue;
import javafx.animation.Timeline;
import javafx.beans.InvalidationListener;
import javafx.scene.Node;
import javafx.scene.control.Label;
import javafx.scene.effect.DropShadow;
import javafx.scene.layout.Pane;
import javafx.scene.shape.Rectangle;
import javafx.util.Duration;

final class CardHover {
    static final javafx.css.PseudoClass ALERT_TARGET = javafx.css.PseudoClass.getPseudoClass("alert-target");
    private CardHover() {}

    static void install(Pane card, Label title) {
        install(card, title, true, 5);
    }

    static void installRounded(Pane card, Label title, double radius) {
        install(card, title, true, radius);
    }

    static void installOutline(Pane card) {
        install(card, null, false, 5);
    }

    private static void install(Pane card, Label title, boolean hoverTint, double radius) {
        var base = ThemeMode.CardColors.of(null);
        // Account controls already sit on the sidebar's blurred backdrop.
        MaterialBackdrop.install(card, radius, hoverTint);
        var tint = hoverTint ? installTint(card, radius) : null;
        var outline = new Rectangle();
        outline.getStyleClass().add("pcl-card-outline");
        outline.setManaged(false);
        outline.setMouseTransparent(true);
        outline.setFill(null);
        outline.setStrokeType(javafx.scene.shape.StrokeType.INSIDE);
        outline.setStrokeWidth(1);
        outline.setStroke(base.ink().deriveColor(0, 1, 1, .07));
        outline.widthProperty().bind(card.widthProperty());
        outline.heightProperty().bind(card.heightProperty());
        outline.setArcWidth(radius * 2);
        outline.setArcHeight(radius * 2);
        card.getChildren().add(outline);
        var shadow = new DropShadow(3, base.ink().deriveColor(0, 1, 1, .07));
        shadow.setOffsetY(1);
        card.setEffect(shadow);
        if (title != null) title.setTextFill(base.ink());
        var motion = new Timeline();
        var frame = new javafx.beans.property.SimpleObjectProperty<Node>();
        var pageHost = new javafx.beans.property.SimpleObjectProperty<Node>();
        Runnable update = () -> {
            var colors = ThemeMode.CardColors.of(frame.get());
            Node page = card;
            boolean home = false;
            while (page != null && !page.getStyleClass().contains("page-host")) {
                home |= page.getStyleClass().contains("launch-pane");
                page = page.getParent();
            }
            boolean translucent = pageHost.get() != null
                    && pageHost.get().getPseudoClassStates().contains(WindowAppearance.TRANSLUCENT);
            boolean over = card.isHover() || card.getPseudoClassStates().contains(ALERT_TARGET);
            var shade = (over ? colors.shadow() : colors.ink()).deriveColor(0, 1, 1, over ? .4 : .07);
            motion.stop();
            var values = new java.util.ArrayList<KeyValue>();
            if (tint != null) {
                boolean dark = frame.get() != null && frame.get().getPseudoClassStates().contains(ThemeMode.DARK);
                tint.setFill(home ? ThemeMode.CardColors.plainHover(frame.get())
                        : javafx.scene.paint.Color.web(dark ? "#2a2d2f" : "#fbfcff"));
                // MyCard keeps the shared brush alpha when hovered over wallpaper.
                tint.setVisible(!translucent);
                values.add(new KeyValue(tint.opacityProperty(), over && !translucent ? 1 : 0, Interpolator.LINEAR));
            }
            values.add(new KeyValue(shadow.colorProperty(), shade, Interpolator.LINEAR));
            values.add(new KeyValue(outline.strokeProperty(), shade, Interpolator.LINEAR));
            if (title != null) values.add(new KeyValue(title.textFillProperty(),
                    over ? colors.highlight() : colors.ink(), Interpolator.LINEAR));
            motion.getKeyFrames().setAll(new KeyFrame(Duration.millis(90), values.toArray(KeyValue[]::new)));
            motion.play();
        };
        InvalidationListener themeChanged = ignored -> update.run();
        card.sceneProperty().addListener((observable, previous, scene) -> {
            if (frame.get() != null) frame.get().styleProperty().removeListener(themeChanged);
            if (frame.get() != null) frame.get().getPseudoClassStates().removeListener(themeChanged);
            if (pageHost.get() != null) pageHost.get().getPseudoClassStates().removeListener(themeChanged);
            frame.set(scene == null ? null : scene.lookup("#frame"));
            Node page = card;
            while (page != null && !page.getStyleClass().contains("page-host")) page = page.getParent();
            pageHost.set(page);
            if (page != null) page.getPseudoClassStates().addListener(themeChanged);
            if (frame.get() != null) {
                frame.get().styleProperty().addListener(themeChanged);
                frame.get().getPseudoClassStates().addListener(themeChanged);
            }
            update.run();
        });
        card.hoverProperty().addListener(ignored -> update.run());
        if (card.getStyleClass().contains("sd-card")) {
            card.getPseudoClassStates().addListener((javafx.collections.SetChangeListener<javafx.css.PseudoClass>) change -> {
                if (change.getElementAdded() == ALERT_TARGET || change.getElementRemoved() == ALERT_TARGET) update.run();
            });
        }
    }

    private static Rectangle installTint(Pane card, double radius) {
        var tint = new Rectangle();
        tint.getStyleClass().add("pcl-card-tint");
        tint.setManaged(false);
        tint.setMouseTransparent(true);
        tint.widthProperty().bind(card.widthProperty());
        tint.heightProperty().bind(card.heightProperty());
        tint.setArcWidth(radius * 2);
        tint.setArcHeight(radius * 2);
        tint.setOpacity(0);
        card.getChildren().add(1, tint);
        return tint;
    }
}
