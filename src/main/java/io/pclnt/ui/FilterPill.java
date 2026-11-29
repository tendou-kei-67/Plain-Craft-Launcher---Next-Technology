package io.pclnt.ui;

import javafx.scene.AccessibleRole;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.ToggleGroup;

/** Highlight variant of the 27 px navigation pill. */
final class FilterPill extends ToggleButton {
    FilterPill(String text, ToggleGroup group) {
        super(text);
        setToggleGroup(group);
        setAccessibleRole(AccessibleRole.RADIO_BUTTON);
        getStyleClass().add("instance-resource-filter");
        PclButtonSkin.animateStandalone(this);
    }

    @Override public void fire() {
        if (!isSelected()) super.fire();
    }
}
