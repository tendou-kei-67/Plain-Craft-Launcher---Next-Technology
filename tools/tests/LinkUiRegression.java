package io.pclnt.ui;

import io.pclnt.link.LinkRoom;
import io.pclnt.link.LinkSession;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.layout.BorderPane;
import java.nio.file.*;
import java.util.concurrent.*;

public class LinkUiRegression {
    public static void main(String[] args) throws Exception {
        System.setProperty("pclnt.dataDir", Files.createTempDirectory(Path.of("target"), "link-ui-").toString());
        var result = new CompletableFuture<Void>();
        Platform.startup(() -> {
            try {
                var frame = new BorderPane();
                frame.setId("frame");
                frame.getStyleClass().add("launcher");
                var opts = new AppearanceOptions();
                var page = new MultiplayerPage(frame, opts, new Notifications(frame, new Button()));
                frame.setCenter(page.view());
                var scene = new Scene(frame, 864, 466);
                scene.getStylesheets().add(LauncherController.class.getResource("launcher.css").toString());
                frame.applyCss();
                frame.layout();
                var cards = frame.lookupAll(".pcl-card");
                if (cards.size() != 2) throw new AssertionError("missing room choices");
                for (var card : cards) {
                    if (card.getBoundsInParent().getWidth() < 300 || card.getBoundsInParent().getHeight() < 85)
                        throw new AssertionError(card.getBoundsInParent());
                    System.out.println(card.getBoundsInParent());
                }
                var room = MultiplayerPage.class.getDeclaredField("room");
                room.setAccessible(true);
                room.set(page, LinkRoom.join("P63DD-ABCDE-ABCDE-0205E"));
                var connected = MultiplayerPage.class.getDeclaredMethod("connected", LinkSession.Status.class);
                connected.setAccessible(true);
                connected.invoke(page, new LinkSession.Status("", 45433, 2, 12.5, true, "Unknown", "Unknown", true));
                var view = (ViewTransition) page.view().getProperties().get(ViewTransition.class);
                if (view.current().lookupAll(".label").stream().noneMatch(n -> n instanceof Label l && "localhost:45433".equals(l.getText())))
                    throw new AssertionError("No client address");
                for (String key : new String[]{"BtnLoadCancel","Port"}) PclArtwork.setIcon(new Label(), "pcl2.PageLinkMain." + key, 16);
                var loading = new MultiplayerPage.Loading(true, opts, () -> {});
                frame.setCenter(new javafx.scene.layout.StackPane(loading.view));
                frame.applyCss();
                frame.layout();
                var originalTitle = loading.description.localToScene(0, 0);
                var originalAxe = loading.view.lookup(".pcl-loading").localToScene(0, 0);
                opts.downloadSpeedUnit.set(0);
                loading.show(new io.pclnt.link.LinkProgress("正在下载联机模块……", 16300000, 32600000, 1720000, -1));
                frame.applyCss();
                frame.layout();
                if (!loading.amount.getText().equals("50%  16.3 MB / 32.6 MB") || !loading.speed.getText().equals("1.72 MB/s"))
                    throw new AssertionError(loading.amount.getText() + " " + loading.speed.getText());
                if (loading.description.localToScene(0, 0).distance(originalTitle) > 1
                        || loading.view.lookup(".pcl-loading").localToScene(0, 0).distance(originalAxe) > 1)
                    throw new AssertionError("Download metrics displaced content " + originalTitle + " -> " + loading.description.localToScene(0, 0) + ", " + originalAxe + " -> " + loading.view.lookup(".pcl-loading").localToScene(0, 0));
                var metrics = loading.amount.localToScene(loading.amount.getBoundsInLocal());
                if (metrics.getMinY() <= loading.description.localToScene(loading.description.getBoundsInLocal()).getMaxY()
                        || metrics.getMaxX() > loading.speed.localToScene(loading.speed.getBoundsInLocal()).getMinX())
                    throw new AssertionError("Download metrics overlap");
                opts.downloadSpeedUnit.set(1);
                loading.show(new io.pclnt.link.LinkProgress("正在下载联机模块……", 16300000, -1, 1720000, -1));
                if (!loading.bar.isIndeterminate() || loading.amount.getText().contains("%") || !loading.speed.getText().equals("13.76 Mbit/s"))
                    throw new AssertionError("Incorrect unknown-length download");
                loading.show(new io.pclnt.link.LinkProgress("正在连接到节点……", -1, -1, 0, 3));
                if (!loading.speed.getText().isEmpty() || !loading.amount.getText().contains("3 秒"))
                    throw new AssertionError("Stale transfer speed");
                var settings = new SettingsPage(opts, null, null, null, frame, () -> {}, () -> {}, () -> null, null);
                var method = SettingsPage.class.getDeclaredMethod("linkSettings");
                method.setAccessible(true);
                var panel = (ScrollPane) method.invoke(settings);
                if (panel.getContent().lookupAll(".pcl-card").size() != 2) throw new AssertionError("Missing settings");
                result.complete(null);
            } catch (Throwable e) { result.completeExceptionally(e); }
        });
        try { result.get(15, TimeUnit.SECONDS); } finally { Platform.exit(); }
        System.out.println("Link UI passed");
    }
}
