package io.pclnt.ui;

import javafx.animation.Interpolator;
import javafx.animation.KeyFrame;
import javafx.animation.KeyValue;
import javafx.animation.ParallelTransition;
import javafx.animation.Timeline;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.util.Duration;

/** Shared bottom action card from PCL-CE's PageInstanceCompResource. */
final class InstanceSelectionBar {
    private static final Insets VISIBLE_LIST_MARGIN = new Insets(0, 0, 80, 0);
    private final Label caption = new Label();
    private final PclCard card;
    private Node listCard;
    private int selectionCount;
    private ParallelTransition motion;

    InstanceSelectionBar(Button... actions) {
        caption.getStyleClass().add("instance-selection-caption");
        caption.setMouseTransparent(true);
        var buttons = new HBox(actions);
        buttons.setAlignment(Pos.CENTER);
        var body = new VBox(caption, buttons);
        body.getStyleClass().add("instance-selection-content");
        body.setAlignment(Pos.TOP_CENTER);

        card = PclCard.fixedBody("", body);
        card.getStyleClass().add("instance-selection-card");
        card.setMaxSize(Region.USE_PREF_SIZE, Region.USE_PREF_SIZE);
        card.setVisible(false);
        card.managedProperty().bind(card.visibleProperty());
        card.setOpacity(0);
        card.setTranslateY(-10);
    }

    static Button action(String text, String icon, Runnable handler) {
        var button = new Button(text);
        button.getStyleClass().addAll("pcl-icon-text-button", "instance-selection-action");
        button.setOnAction(event -> handler.run());
        // The legacy LogoScale is ignored by MyIconTextButton when using an SVG.
        PclArtwork.setIcon(button, icon, 16, 16);
        return button;
    }

    void overlay(StackPane host, Node listCard) {
        this.listCard = listCard;
        StackPane.setAlignment(card, Pos.BOTTOM_CENTER);
        StackPane.setMargin(card, new Insets(0, 25, 0, 25));
        host.getChildren().add(card);
    }

    // In the server view multiple lists share one viewport. Reserve space at the bottom
    // of the page so selecting a row never pushes the next card out from under the mouse.
    void overlayServer(StackPane host, Node list, Node content) {
        StackPane.setAlignment(card, Pos.BOTTOM_CENTER);
        var selecting = javafx.css.PseudoClass.getPseudoClass("selecting");
        list.sceneProperty().addListener((o, old, scene) -> {
            if (scene == null) host.getChildren().remove(card);
            else host.getChildren().add(card);
        });
        card.visibleProperty().addListener(o -> content.pseudoClassStateChanged(selecting,
                host.getChildren().stream().anyMatch(Node::isVisible)));
    }

    void update(int count) {
        if (count == selectionCount) return;
        int previous = selectionCount;
        selectionCount = count;
        if (count > 0) caption.setText("已选择 " + count + " 个文件");
        if (listCard != null) VBox.setMargin(listCard, count == 0 ? Insets.EMPTY : VISIBLE_LIST_MARGIN);
        if (count > 0 && count < previous) return;
        if (motion != null) motion.stop();

        if (card.getScene() == null) {
            card.setVisible(count > 0);
            card.setOpacity(count > 0 ? 1 : 0);
            card.setTranslateY(count > 0 ? -25 : -10);
        } else if (count > 0) {
            card.setVisible(true);
            card.setMouseTransparent(false);
            var bounce = new Timeline(
                    new KeyFrame(Duration.millis(120), new KeyValue(card.translateYProperty(), -27, UiMotion.OUT_WEAK)),
                    new KeyFrame(Duration.millis(270), new KeyValue(card.translateYProperty(), -24, UiMotion.IN_OUT_WEAK)),
                    new KeyFrame(Duration.millis(360), new KeyValue(card.translateYProperty(), -25, UiMotion.IN_OUT_WEAK)));
            motion = new ParallelTransition(bounce,
                    UiMotion.track(card.opacityProperty(), 1, 0, 60, Interpolator.LINEAR));
            motion.play();
        } else {
            card.setMouseTransparent(true);
            motion = new ParallelTransition(
                    UiMotion.track(card.opacityProperty(), 0, 0, 90, Interpolator.LINEAR),
                    UiMotion.track(card.translateYProperty(), -10, 0, 90, UiMotion.IN_WEAK));
            motion.setOnFinished(event -> card.setVisible(false));
            motion.play();
        }
    }
}
