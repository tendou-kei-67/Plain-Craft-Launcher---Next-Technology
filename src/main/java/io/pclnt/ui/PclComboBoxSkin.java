package io.pclnt.ui;

import java.util.function.IntSupplier;
import java.util.function.Predicate;
import javafx.animation.Interpolator;
import javafx.animation.Timeline;
import javafx.beans.binding.Bindings;
import javafx.beans.property.SimpleListProperty;
import javafx.css.PseudoClass;
import javafx.event.EventHandler;
import javafx.scene.Node;
import javafx.scene.control.ComboBox;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.skin.ComboBoxListViewSkin;
import javafx.scene.control.skin.VirtualFlow;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.Region;
import javafx.util.Callback;

/** PCL-CE dropdown styling and motion on top of the JavaFX ComboBox popup. */
public final class PclComboBoxSkin<T> extends ComboBoxListViewSkin<T> {
    private static final PseudoClass HIGHLIGHTED = PseudoClass.getPseudoClass("pcl-highlighted");
    private static final int ROW_HEIGHT = 24;
    private static final int MAX_POPUP_HEIGHT = 160;
    private static final int POPUP_FADE = 150;
    private static final Interpolator CIRCLE_OUT = new Interpolator() {
        @Override protected double curve(double t) { return Math.sqrt(t * (2 - t)); }
    };

    private final ComboBox<T> combo;
    private final ListView<T> rows;
    private final EventHandler<KeyEvent> keyboard = this::handleKey;
    private Callback<ListView<T>, ListCell<T>> decoratedFactory;
    private int keyboardIndex = -1;
    private Timeline arrowMotion;
    private Timeline popupMotion;

    @SuppressWarnings("unchecked")
    public PclComboBoxSkin(ComboBox<T> combo) {
        super(combo);
        this.combo = combo;
        rows = (ListView<T>) getPopupContent();
        rows.getStyleClass().add("pcl-combo-list");
        rows.setFixedCellSize(ROW_HEIGHT);
        rows.setMaxHeight(MAX_POPUP_HEIGHT);
        var items = new SimpleListProperty<T>();
        items.bind(rows.itemsProperty());
        rows.prefHeightProperty().bind(Bindings.createDoubleBinding(
                () -> items.isEmpty() ? 26.0 : Math.min(MAX_POPUP_HEIGHT, items.size() * (double) ROW_HEIGHT + 2),
                items.sizeProperty()));
        registerChangeListener(rows.cellFactoryProperty(), ignored -> decorateFactory());
        decorateFactory();

        setHideOnClick(false);
        rows.addEventFilter(MouseEvent.MOUSE_RELEASED, this::chooseOnClick);
        rows.addEventFilter(MouseEvent.MOUSE_MOVED, event -> highlightFromKeyboard(-1));
        combo.addEventFilter(KeyEvent.KEY_PRESSED, keyboard);
        rows.addEventFilter(KeyEvent.KEY_PRESSED, keyboard);
        registerChangeListener(combo.showingProperty(), ignored -> rotateArrow());
        registerChangeListener(combo.widthProperty(), ignored -> {
            if (combo.isShowing()) rows.setPrefWidth(combo.getWidth());
        });

        animateBackground(combo, this::controlDuration);
        var border = new PclButtonSkin.PaintMotion<>(combo, combo.borderProperty(),
                PclButtonSkin::border, this::controlDuration);
        registerChangeListener(combo.borderProperty(), ignored -> border.changed());
        if (combo.lookup(".arrow") instanceof Region arrow) animateBackground(arrow, this::controlDuration);
    }

    static <T> void setUnavailableItems(ComboBox<T> combo, Predicate<T> unavailable) {
        combo.getProperties().put(PclComboBoxSkin.class, unavailable);
    }

    @SuppressWarnings("unchecked")
    private boolean unavailable(int index) {
        var predicate = (Predicate<T>) combo.getProperties().get(PclComboBoxSkin.class);
        return predicate != null && predicate.test(combo.getItems().get(index));
    }

    private void decorateFactory() {
        var original = rows.getCellFactory();
        if (original == decoratedFactory) return;
        decoratedFactory = list -> {
            var cell = original.call(list);
            cell.getStyleClass().add("pcl-combo-item");
            cell.hoverProperty().addListener(ignored -> refreshHighlight(cell));
            cell.indexProperty().addListener(ignored -> refreshHighlight(cell));
            cell.disabledProperty().addListener(ignored -> refreshHighlight(cell));
            animateBackground(cell, () -> !combo.isShowing() || cell.isEmpty() ? 0
                    : cell.isSelected() || cell.getPseudoClassStates().contains(HIGHLIGHTED) ? 100 : 300);
            return cell;
        };
        rows.setCellFactory(decoratedFactory);
    }

    private void animateBackground(Region node, IntSupplier duration) {
        var motion = new PclButtonSkin.PaintMotion<>(node, node.backgroundProperty(), PclButtonSkin::background, duration);
        // Cells own the listener so a replaced factory can release its old cells.
        if (node instanceof ListCell<?>) node.backgroundProperty().addListener(ignored -> motion.changed());
        else registerChangeListener(node.backgroundProperty(), ignored -> motion.changed());
    }

    private int controlDuration() {
        if (combo.isDisabled()) return 200;
        return combo.isPressed() || combo.isShowing() || editing() ? 10 : 100;
    }

    private boolean editing() {
        return combo.isEditable() && (combo.isFocused() || combo.getEditor().isFocused());
    }

    private void rotateArrow() {
        if (!(combo.lookup(".arrow") instanceof Region arrow)) return;
        if (arrowMotion != null) arrowMotion.stop();
        arrowMotion = UiMotion.track(arrow.rotateProperty(), combo.isShowing() ? 180 : 0, 0, 200, CIRCLE_OUT);
        arrowMotion.play();
    }

    @Override public void show() {
        if (popupMotion != null) popupMotion.stop();
        highlightFromKeyboard(-1);
        rows.setMouseTransparent(false);
        rows.setPrefWidth(combo.getWidth());
        if (!isPopupVisible()) rows.setOpacity(0);
        super.show();
        double ownerOpacity = combo.getScene() == null || combo.getScene().getWindow() == null
                ? 1 : combo.getScene().getWindow().getOpacity();
        popupMotion = UiMotion.track(rows.opacityProperty(), ownerOpacity, 0, POPUP_FADE, Interpolator.LINEAR);
        popupMotion.play();
    }

    @Override public void hide() {
        if (popupMotion != null) popupMotion.stop();
        if (!isPopupVisible()) {
            closePopup();
            return;
        }
        rows.setMouseTransparent(true);
        popupMotion = UiMotion.track(rows.opacityProperty(), 0, 0, POPUP_FADE, Interpolator.LINEAR);
        popupMotion.setOnFinished(event -> closePopup());
        popupMotion.play();
    }

    private boolean isPopupVisible() {
        return rows.getScene() != null && rows.getScene().getWindow() != null && rows.getScene().getWindow().isShowing();
    }

    private void closePopup() {
        super.hide();
        rows.setPrefWidth(Region.USE_COMPUTED_SIZE);
    }

    private void chooseOnClick(MouseEvent event) {
        if (event.getButton() != MouseButton.PRIMARY || !combo.isShowing()) return;
        Node node = event.getTarget() instanceof Node target ? target : null;
        while (node != null && node != rows) {
            if (node instanceof ListCell<?> cell) {
                if (!cell.isEmpty() && !cell.isDisabled() && !unavailable(cell.getIndex())) {
                    combo.getSelectionModel().select(cell.getIndex());
                    combo.hide();
                    event.consume();
                }
                return;
            }
            node = node.getParent();
        }
    }

    private void handleKey(KeyEvent event) {
        if (!combo.isShowing() || event.isAltDown() || event.isControlDown() || event.isMetaDown()) return;
        switch (event.getCode()) {
            case UP, KP_UP -> move(-1);
            case DOWN, KP_DOWN -> move(1);
            case PAGE_UP -> move(-MAX_POPUP_HEIGHT / ROW_HEIGHT);
            case PAGE_DOWN -> move(MAX_POPUP_HEIGHT / ROW_HEIGHT);
            case HOME, END -> {
                if (combo.isEditable()) return;
                if (event.getCode() == KeyCode.HOME) seek(0, 1);
                else seek(combo.getItems().size() - 1, -1);
            }
            case ESCAPE -> combo.hide();
            case ENTER, SPACE -> {
                if (combo.isEditable() && (keyboardIndex < 0 || event.getCode() == KeyCode.SPACE)) return;
                if (keyboardIndex >= 0 && keyboardIndex < combo.getItems().size() && !unavailable(keyboardIndex)) {
                    combo.getSelectionModel().select(keyboardIndex);
                }
                combo.hide();
            }
            default -> { return; }
        }
        event.consume();
    }

    private void move(int distance) {
        int size = combo.getItems().size();
        int from = keyboardIndex >= 0 ? keyboardIndex : combo.getSelectionModel().getSelectedIndex();
        if (from < 0 && distance < 0) from = size;
        int target = from + distance;
        int direction = Integer.signum(distance);
        if (Math.abs(distance) > 1) target = Math.clamp(target, 0, Math.max(0, size - 1));
        if (!seek(target, direction) && Math.abs(distance) > 1) seek(target, -direction);
    }

    private boolean seek(int index, int direction) {
        int size = combo.getItems().size();
        for (int next = index; next >= 0 && next < size; next += direction) {
            if (unavailable(next)) continue;
            rows.getFocusModel().focus(next);
            if (rows.lookup(".virtual-flow") instanceof VirtualFlow<?> flow) flow.scrollTo(next);
            else rows.scrollTo(next);
            highlightFromKeyboard(next);
            return true;
        }
        return false;
    }

    private void highlightFromKeyboard(int index) {
        if (keyboardIndex == index) return;
        keyboardIndex = index;
        for (Node node : rows.lookupAll(".pcl-combo-item")) refreshHighlight((ListCell<?>) node);
    }

    private void refreshHighlight(ListCell<?> cell) {
        boolean highlighted = keyboardIndex < 0 ? cell.isHover() : cell.getIndex() == keyboardIndex;
        cell.pseudoClassStateChanged(HIGHLIGHTED, highlighted && !cell.isDisabled());
    }

    @Override public void dispose() {
        if (arrowMotion != null) arrowMotion.stop();
        if (popupMotion != null) popupMotion.stop();
        combo.removeEventFilter(KeyEvent.KEY_PRESSED, keyboard);
        closePopup();
        rows.prefHeightProperty().unbind();
        super.dispose();
    }
}
