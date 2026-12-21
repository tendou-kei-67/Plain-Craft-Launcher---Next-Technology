package io.pclnt.ui;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import javafx.application.Platform;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.event.Event;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.ComboBox;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.Region;
import javafx.scene.paint.Color;
import javafx.scene.text.Font;
import javafx.scene.text.Text;
import javafx.stage.Stage;

/** Exercises the shared dropdown skin using a real JavaFX popup window. */
public final class ComboBoxUiRegression {
    private static final Color LIGHT_HOVER = Color.web("#eaf2fe");
    private static final Color LIGHT_SELECTED = Color.web("#d5e6fd");
    private static final Color LIGHT_FIELD = Color.web("#ffffff55");
    private static final Color LIGHT_FIELD_HOVER = Color.web("#e0eafd");
    private static final Color DARK_FIELD = Color.web("#28282855");
    private static ComboBox<String> combo;
    private static ListView<?> list;
    private static AppearanceOptions options;

    public static void main(String[] args) throws Exception {
        var data = Files.createTempDirectory(Path.of("target"), "combo-ui-").toAbsolutePath();
        System.setProperty("pclnt.dataDir", data.toString());
        var setHover = Node.class.getDeclaredMethod("setHover", boolean.class);
        setHover.setAccessible(true);
        Platform.startup(() -> Platform.setImplicitExit(false));
        try {
            fx(() -> {
                combo = new ComboBox<>();
                combo.getStyleClass().add("account-input");
                if (Font.getFamilies().contains("Microsoft YaHei UI")) {
                    combo.setStyle("-fx-font-family: 'Microsoft YaHei UI';");
                }
                combo.getItems().addAll("优先直连", "Header", "优先低延迟", "Gamma", "Delta", "Epsilon", "Zeta", "Eta");
                combo.setCellFactory(ignored -> new ListCell<>() {
                    @Override protected void updateItem(String item, boolean empty) {
                        super.updateItem(item, empty);
                        setText(empty ? null : item);
                        setDisable(!empty && "Header".equals(item));
                        pseudoClassStateChanged(javafx.css.PseudoClass.getPseudoClass("pcl-nested"),
                                !empty && "Gamma".equals(item));
                    }
                });
                PclComboBoxSkin.setUnavailableItems(combo, "Header"::equals);
                combo.getSelectionModel().selectFirst();
                combo.setPrefWidth(185);
                var root = new BorderPane(combo);
                root.setId("frame");
                root.getStyleClass().add("launcher");
                var scene = new Scene(root, 320, 425);
                scene.getStylesheets().add(ComboBoxUiRegression.class.getResource("launcher.css").toExternalForm());
                options = new AppearanceOptions();
                options.colorMode.set(0);
                options.lightColor.set(1);
                new ThemeMode(options, root, new SimpleBooleanProperty());
                var stage = new Stage();
                stage.setOpacity(.08);
                stage.setScene(scene);
                stage.show();
                root.applyCss();
                root.layout();
                check(combo.getSkin() instanceof PclComboBoxSkin<?>, "Shared dropdown skin was not installed");
                list = (ListView<?>) ((PclComboBoxSkin<?>) combo.getSkin()).getPopupContent();
                return null;
            });
            checkFieldHover(setHover, LIGHT_FIELD, LIGHT_FIELD_HOVER);
            fx(() -> { combo.show(); return null; });
            await(() -> popupVisible() && near(fill(list), Color.WHITE) && near(fill(row("优先直连")), LIGHT_SELECTED),
                    "Light popup or selection paint did not settle");
            await(() -> Math.abs(list.getHeight() - 160) < 1 && Math.abs(list.getWidth() - combo.getWidth()) < 1,
                    "Popup size did not match the open dropdown");
            await(() -> arrow().getRotate() == 180, "Arrow did not turn on opening");
            fx(() -> { checkRowText(); return null; });
            check(fx(() -> Math.abs(row("Header").getOpacity() - .4) < .01), "Disabled item opacity differs");
            fx(() -> {
                release("Header");
                check(combo.isShowing() && "优先直连".equals(combo.getValue()), "Clicking a heading changed the selection");
                return null;
            });

            fx(() -> {
                var beta = row("优先低延迟");
                setHover.invoke(beta, true);
                beta.applyCss();
                check(!near(fill(beta), LIGHT_HOVER), "Hover skipped its fade-in");
                return null;
            });
            await(() -> near(fill(row("优先低延迟")), LIGHT_HOVER), "Mouse hover color was not applied");
            fx(() -> {
                key(KeyCode.DOWN);
                key(KeyCode.DOWN);
                check("优先直连".equals(combo.getValue()), "Keyboard navigation committed before Enter");
                return null;
            });
            await(() -> near(fill(row("Gamma")), LIGHT_HOVER) && near(fill(row("优先低延迟")), Color.TRANSPARENT)
                    && near(fill(row("优先直连")), LIGHT_SELECTED), "Keyboard highlight, hover fade or selection priority differed");
            fx(() -> {
                Event.fireEvent(row("优先低延迟"), new MouseEvent(MouseEvent.MOUSE_MOVED, 3, 3, 3, 3,
                        MouseButton.NONE, 0, false, false, false, false, false, false, false,
                        false, false, false, null));
                return null;
            });
            await(() -> near(fill(row("优先低延迟")), LIGHT_HOVER) && near(fill(row("Gamma")), Color.TRANSPARENT),
                    "Moving the mouse did not restore its highlight");
            fx(() -> {
                setHover.invoke(row("优先低延迟"), false);
                row("优先低延迟").applyCss();
                check(!near(fill(row("优先低延迟")), Color.TRANSPARENT), "Hover skipped its fade-out");
                key(KeyCode.DOWN);
                key(KeyCode.ENTER);
                check("优先低延迟".equals(combo.getValue()), "Keyboard selection did not skip the heading");
                return null;
            });
            await(() -> !popupVisible() && arrow().getRotate() == 0, "Popup or arrow did not close");

            fx(() -> {
                options.colorMode.set(1);
                options.darkColor.set(0);
                return null;
            });
            checkFieldHover(setHover, DARK_FIELD, fx(() -> themeColor("-combo-active-fill")));
            var darkSelection = fx(() -> themeColor("-combo-selected"));
            fx(() -> { combo.show(); return null; });
            await(() -> popupVisible() && near(fill(list), Color.web("#282828")), "Popup did not inherit the dark surface color");
            fx(() -> { checkRowText(); return null; });
            try {
                await(() -> near(fill(row("优先低延迟")), darkSelection), "Popup did not inherit the dark selection fill");
            } catch (AssertionError failure) {
                throw new AssertionError(fx(() -> "Selection " + row("优先低延迟").isSelected() + " has fill " + fill(row("优先低延迟"))),
                        failure);
            }
            fx(() -> { key(KeyCode.DOWN); key(KeyCode.ESCAPE); return null; });
            await(() -> !popupVisible() && "优先低延迟".equals(combo.getValue()), "Escape changed the selected item");
            fx(() -> { combo.show(); return null; });
            await(() -> popupVisible() && row("Gamma").isVisible(), "Dropdown did not reopen");
            fx(() -> { release("Gamma"); return null; });
            await(() -> !popupVisible() && "Gamma".equals(combo.getValue()), "A mouse selection did not commit and close");
            fx(() -> {
                combo.setEditable(true);
                combo.getEditor().setText("typed value");
                combo.show();
                return null;
            });
            await(() -> popupVisible() && "typed value".equals(combo.getEditor().getText()), "Opening changed editable input");
            fx(() -> { combo.hide(); return null; });
            System.out.println("PASS: shared dropdown hover animation, selected and disabled styles, keyboard handoff, sizing and dark theme");
        } finally {
            Platform.exit();
        }
    }

    private static void checkFieldHover(java.lang.reflect.Method setHover, Color idle, Color hover) throws Exception {
        fx(() -> { setHover.invoke(combo, false); return null; });
        await(() -> near(fill(combo), idle), "Closed dropdown did not have its idle fill");
        fx(() -> { setHover.invoke(combo, true); return null; });
        await(() -> !combo.isShowing() && near(fill(combo), hover), "Closed dropdown did not change its background on hover");
        check(fx(() -> {
            var image = combo.snapshot(null, null);
            return near(image.getPixelReader().getColor((int) image.getWidth() / 2, (int) image.getHeight() / 2), hover);
        }), "Closed dropdown hover color was obscured by its contents");
        fx(() -> { setHover.invoke(combo, false); return null; });
        await(() -> near(fill(combo), idle), "Closed dropdown did not restore its idle fill");
    }

    private static void checkRowText() {
        check(Math.abs(row("Gamma").getInsets().getLeft() - row("优先直连").getInsets().getLeft() - 12) < 1,
                "Nested resource category lost its indentation");
        for (var item : new String[]{"优先直连", "优先低延迟", "Gamma"}) {
            var cell = row(item);
            var text = (Text) cell.lookup(".text");
            var bounds = text.getBoundsInParent();
            check(Math.abs(cell.getHeight() - 24) < 1, "Dropdown row height changed");
            check(bounds.getHeight() >= text.getLayoutBounds().getHeight() - .01,
                    cell.getText() + " clipped to " + bounds.getHeight() + " of " + text.getLayoutBounds().getHeight());
            check(Math.abs(bounds.getCenterY() - cell.getHeight() / 2) <= 1, "Dropdown text is not vertically centered");
        }
    }

    private static Color themeColor(String name) {
        String palette = combo.getScene().getRoot().getStyle();
        int start = palette.indexOf(name + ":") + name.length() + 1;
        return Color.web(palette.substring(start, palette.indexOf(';', start)));
    }

    private static ListCell<?> row(String value) {
        return list.lookupAll(".pcl-combo-item").stream().map(node -> (ListCell<?>) node)
                .filter(cell -> value.equals(cell.getItem()) && !cell.isEmpty()).findFirst().orElseThrow();
    }

    private static Node arrow() { return combo.lookup(".arrow"); }

    private static boolean popupVisible() {
        return list.getScene() != null && list.getScene().getWindow() != null && list.getScene().getWindow().isShowing();
    }

    private static Color fill(Region node) {
        if (node.getBackground() == null || node.getBackground().getFills().isEmpty()) return Color.TRANSPARENT;
        return node.getBackground().getFills().getFirst().getFill() instanceof Color color ? color : Color.TRANSPARENT;
    }

    private static boolean near(Color first, Color second) {
        return first.getOpacity() < .003 && second.getOpacity() < .003
                || Math.abs(first.getRed() - second.getRed()) < .003 && Math.abs(first.getGreen() - second.getGreen()) < .003
                && Math.abs(first.getBlue() - second.getBlue()) < .003 && Math.abs(first.getOpacity() - second.getOpacity()) < .003;
    }

    private static void key(KeyCode code) {
        Event.fireEvent(combo, new KeyEvent(KeyEvent.KEY_PRESSED, "", "", code, false, false, false, false));
    }

    private static void release(String value) {
        Event.fireEvent(row(value), new MouseEvent(MouseEvent.MOUSE_RELEASED, 3, 3, 3, 3,
                MouseButton.PRIMARY, 1, false, false, false, false, false, false, false,
                false, false, true, null));
    }

    private static void await(Callable<Boolean> condition, String message) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        do {
            if (fx(condition)) return;
            Thread.sleep(35);
        } while (System.nanoTime() < deadline);
        throw new AssertionError(message);
    }

    private static <T> T fx(Callable<T> work) throws Exception {
        var task = new FutureTask<>(work);
        Platform.runLater(task);
        return task.get(8, TimeUnit.SECONDS);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
