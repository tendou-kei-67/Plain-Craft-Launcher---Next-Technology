package io.pclnt.ui;

import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.ScrollPane;
import javafx.scene.effect.Blend;
import javafx.scene.effect.BlendMode;
import javafx.scene.effect.ColorInput;
import javafx.scene.effect.GaussianBlur;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.scene.paint.CycleMethod;
import javafx.scene.paint.LinearGradient;
import javafx.scene.paint.Stop;

/** Scroll the full viewport underneath the fixed tab strip. Keep the strip itself sharp. */
final class ServerViewport {
    private final ViewTransition pages = new ViewTransition(new StackPane(), ViewTransition.Type.CONTENT);
    private final HBox tabs;
    final StackPane actions = new StackPane();

    ServerViewport(BorderPane root, HBox tabs) {
        this.tabs = tabs;
        root.setTop(null);
        actions.setPickOnBounds(false);
        tabs.setMaxHeight(HBox.USE_PREF_SIZE);
        StackPane.setAlignment(tabs, Pos.TOP_CENTER);
        StackPane.setMargin(tabs, new Insets(13, 12, 0, 12));
        var overlay = new StackPane(pages.host(), actions, tabs);
        overlay.getProperties().put(ViewTransition.class, pages);
        root.setCenter(overlay);
    }

    Node current() { return pages.current(); }
    void contentReady(Node node) { pages.contentReady(node); }

    void show(Node node) {
        if (node instanceof ScrollPane scroll && scroll.getContent() instanceof VBox body
                && scroll.getProperties().putIfAbsent(ServerViewport.class, true) == null) {
            if(!body.getStyleClass().contains("sd-under-tabs"))body.getStyleClass().add("sd-under-tabs");
            frost(scroll);
        }
        pages.show(node);
    }

    private void frost(ScrollPane scroll) {
        // Prism composites a masked strip in the scene graph. No snapshots or CPU pixel readback.
        var mask = new ColorInput();
        mask.widthProperty().bind(scroll.widthProperty().subtract(8));
        mask.heightProperty().bind(tabs.heightProperty().add(25));
        var dark = ThemeMode.observeDark(scroll);
        Runnable paint = () -> {
            var tint = dark.get() ? Color.web("#292b30") : Color.web("#f4f7fb");
            mask.setPaint(new LinearGradient(0, 0, 0, 1, true, CycleMethod.NO_CYCLE,
                    new Stop(0, tint), new Stop(.40, tint.deriveColor(0,1,1,.95)),
                    new Stop(.72, tint.deriveColor(0,1,1,.55)), new Stop(1, Color.TRANSPARENT)));
        };
        paint.run();
        dark.addListener(o -> paint.run());
        var blur = new GaussianBlur(11);
        blur.setInput(new Blend(BlendMode.SRC_ATOP, mask, null));
        var composite = new Blend(BlendMode.SRC_OVER, null, blur);
        Runnable update = () -> {
            double y = scroll instanceof SpringScrollPane spring ? spring.verticalOffset() : scroll.getVvalue()*100;
            composite.setOpacity(Math.clamp(y / 18, 0, 1));
            scroll.setEffect(y > 0 ? composite : null);
        };
        scroll.vvalueProperty().addListener(o -> update.run());
        scroll.viewportBoundsProperty().addListener(o -> update.run());
    }
}
