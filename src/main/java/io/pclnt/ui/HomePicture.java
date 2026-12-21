package io.pclnt.ui;

import javafx.beans.InvalidationListener;
import javafx.geometry.Orientation;
import javafx.geometry.Rectangle2D;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.layout.Region;
import javafx.scene.shape.Rectangle;
import org.w3c.dom.Element;

/** Width-dependent WPF Image layout. The ImageView itself never sets the page's minimum width. */
final class HomePicture extends Region {
    private final ImageView view = new ImageView();
    private final double width;
    private final double height;
    private final String alignment;
    private final String stretch;
    private final boolean brush;
    private final Runnable load;
    private Button retry;
    private boolean placeholder = true;

    HomePicture(HomeImages images, Element frame, Element source, String address, boolean logo) {
        getStyleClass().add("home-picture");
        brush = frame != source;
        width = logo ? 28 : CustomHome.number(frame.getAttribute("Width"), -1);
        height = logo ? 28 : CustomHome.number(frame.getAttribute("Height"), -1);
        alignment = frame.getAttribute("HorizontalAlignment");
        stretch = logo ? "Uniform" : source.getAttribute("Stretch");
        setMaxWidth(width > 0 ? width : CustomHome.number(frame.getAttribute("MaxWidth"), Double.MAX_VALUE));
        setMaxHeight(height > 0 ? height : CustomHome.number(frame.getAttribute("MaxHeight"), Double.MAX_VALUE));
        if (logo) setMinSize(28, 28);
        double radius = CustomHome.number(frame.getAttribute("CornerRadius"), 0);
        if (radius > 0) {
            var clip = new Rectangle();
            clip.widthProperty().bind(widthProperty());
            clip.heightProperty().bind(heightProperty());
            clip.setArcWidth(radius * 2);
            clip.setArcHeight(radius * 2);
            setClip(clip);
        }
        view.setManaged(false);
        view.setImage(PclArtwork.image("resource-icons/NoIcon.png"));
        getChildren().add(view);
        String fallback = source.getAttribute("FallbackSource");
        String loading = source.getAttribute("LoadingSource");
        boolean cache = !"false".equalsIgnoreCase(source.getAttribute("EnableCache"));
        load = () -> images.load(address, fallback, loading, cache, this::display);
        whenVisible(load);
    }

    // A folded card hides its body. Wait for the first expansion, including for nested cards.
    private void whenVisible(Runnable start) {
        var listener = new InvalidationListener() {
            @Override public void invalidated(javafx.beans.Observable previous) {
                previous.removeListener(this);
                for (Node node = HomePicture.this; node != null; node = node.getParent()) {
                    if (!node.isVisible()) {
                        node.visibleProperty().addListener(this);
                        return;
                    }
                }
                if (getScene() == null) sceneProperty().addListener(this);
                else start.run();
            }
        };
        sceneProperty().addListener(listener);
    }

    private void display(Image image) {
        placeholder = image == null;
        view.setImage(placeholder ? PclArtwork.image("resource-icons/NoIcon.png") : image);
        setAccessibleText(placeholder ? "配图加载失败" : "主页配图");
        if (placeholder && !brush && width < 0 && height < 0 && retry == null) {
            retry = new Button("配图加载失败，点击重试");
            retry.getStyleClass().add("about-link");
            retry.setManaged(false);
            retry.setOnMouseClicked(event -> event.consume());
            retry.setOnAction(event -> {
                getChildren().remove(retry);
                retry = null;
                view.setVisible(true);
                setAccessibleText("正在加载配图");
                load.run();
            });
            getChildren().add(retry);
            view.setVisible(false);
        }
        requestLayout();
    }

    private double ratio() { return view.getImage().getWidth() / view.getImage().getHeight(); }
    @Override public Orientation getContentBias() { return Orientation.HORIZONTAL; }
    @Override protected double computeMinWidth(double h) { return 0; }
    @Override protected double computePrefWidth(double h) {
        if (width > 0) return width;
        return height > 0 ? height * ratio() : placeholder ? 32 : view.getImage().getWidth();
    }
    @Override protected double computePrefHeight(double w) {
        if (height > 0) return height;
        if (placeholder && width <= 0) return 32;
        if (w < 0) w = prefWidth(-1);
        return Math.min(w, getMaxWidth()) / ratio();
    }

    @Override protected void layoutChildren() {
        double w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        if (retry != null) {
            double rw = Math.min(w, retry.prefWidth(-1));
            retry.resizeRelocate((w - rw) / 2, 0, rw, h);
            return;
        }
        Image image = view.getImage();
        double iw = image.getWidth(), ih = image.getHeight();
        view.setViewport(null);
        double dw = w, dh = h;
        if (placeholder || stretch.equalsIgnoreCase("Uniform") || (stretch.isBlank() && !brush)) {
            double scale = Math.min(w / iw, h / ih);
            if (placeholder) scale = Math.min(scale, 32 / Math.max(iw, ih));
            dw = iw * scale;
            dh = ih * scale;
        } else if (stretch.equalsIgnoreCase("UniformToFill") || stretch.equalsIgnoreCase("None")) {
            double scale = stretch.equalsIgnoreCase("None") ? 1 : Math.max(w / iw, h / ih);
            dw = Math.min(w, iw * scale);
            dh = Math.min(h, ih * scale);
            view.setViewport(new Rectangle2D((iw - dw / scale) / 2, (ih - dh / scale) / 2, dw / scale, dh / scale));
        }
        view.setFitWidth(dw);
        view.setFitHeight(dh);
        double x = "Left".equalsIgnoreCase(alignment) ? 0 : "Right".equalsIgnoreCase(alignment) ? w - dw : (w - dw) / 2;
        view.relocate(x, (h - dh) / 2);
    }
}
