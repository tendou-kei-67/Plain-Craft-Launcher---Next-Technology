package io.pclnt.ui;

import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.layout.StackPane;

/** A full-row search field. Keep the actual TextField for shortcuts and accessibility. */
final class PillSearch {
    private PillSearch() {}

    static StackPane wrap(TextField field) {
        field.getStyleClass().remove("account-input");
        field.getStyleClass().add("pill-search-input");
        if (field.getAccessibleText() == null) field.setAccessibleText(field.getPromptText());
        field.setMinWidth(0);
        var glass = new Label();
        glass.getStyleClass().add("pill-search-glass");
        PclArtwork.setIcon(glass, "lucide/search", 18);
        glass.setMouseTransparent(true);
        StackPane.setAlignment(glass, Pos.CENTER_LEFT);
        StackPane.setMargin(glass, new Insets(0, 0, 0, 15));
        var clear = TaskMonitor.iconButton("清空搜索", "lucide/x", 13, () -> {
            field.clear();
            field.requestFocus();
        });
        clear.disableProperty().bind(field.disabledProperty());
        SettingsPage.bindVisible(clear, field.textProperty().isNotEmpty());
        StackPane.setAlignment(clear, Pos.CENTER_RIGHT);
        StackPane.setMargin(clear, new Insets(0, 10, 0, 0));
        var box = new StackPane(field, glass, clear);
        box.getStyleClass().add("pill-search");
        box.setMinWidth(0);
        return box;
    }
}
