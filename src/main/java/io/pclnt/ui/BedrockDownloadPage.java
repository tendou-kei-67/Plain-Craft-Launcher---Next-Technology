package io.pclnt.ui;

import io.pclnt.minecraft.BedrockEdition;
import javafx.application.HostServices;
import javafx.scene.Node;
import javafx.scene.layout.FlowPane;

import static io.pclnt.ui.LauncherController.content;
import static io.pclnt.ui.LauncherController.label;
import static io.pclnt.ui.VanillaDownloadPage.button;

final class BedrockDownloadPage {
    private final Node view;

    BedrockDownloadPage(HostServices links, BedrockSession session) {
        if (!session.supported()) {
            view = content(PclCard.fixed(BedrockSession.GAME, label("基岩版的官方桌面客户端仅支持 Windows。", "card-text"),
                    button("查看官方发行信息", () -> links.showDocument(BedrockEdition.PRODUCT_URL))));
            return;
        }
        var status = label("", "card-text");
        status.setWrapText(true);
        status.textProperty().bind(session.status.getReadOnlyProperty());
        var play = button("启动游戏", session::launch);
        play.getStyleClass().add("accent-button");
        play.disableProperty().bind(session.busy.or(session.installed.not()));
        var install = button("安装游戏", session::install);
        install.getStyleClass().add("accent-button");
        install.visibleProperty().bind(session.known.and(session.installed.not()));
        install.managedProperty().bind(install.visibleProperty());
        install.disableProperty().bind(session.busy);
        var store = button("打开 Microsoft Store", session::openStore);
        store.disableProperty().bind(session.busy);
        var refresh = button("刷新", session::refresh);
        refresh.disableProperty().bind(session.busy);
        view = content(PclCard.fixed(BedrockSession.GAME, status, new FlowPane(10, 8, play, install, store, refresh)));
        view.sceneProperty().addListener((observable, old, scene) -> {
            if (scene != null) session.probe();
        });
    }

    Node view() { return view; }
}
