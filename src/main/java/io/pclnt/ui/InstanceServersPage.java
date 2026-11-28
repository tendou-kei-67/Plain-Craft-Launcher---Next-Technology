package io.pclnt.ui;

import io.pclnt.minecraft.InstanceServers;
import io.pclnt.minecraft.MinecraftServerStatus;
import java.io.IOException;
import java.nio.file.Path;
import java.util.concurrent.Callable;
import java.util.concurrent.Semaphore;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.concurrent.Task;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.geometry.Side;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.control.Button;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.Label;
import javafx.scene.control.MenuItem;
import javafx.scene.control.SeparatorMenuItem;
import javafx.scene.control.Tooltip;
import javafx.scene.image.ImageView;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.scene.shape.Rectangle;
import javafx.scene.text.TextFlow;

import static io.pclnt.ui.LauncherController.content;
import static io.pclnt.ui.LauncherController.label;
import static io.pclnt.ui.VanillaDownloadPage.button;

final class InstanceServersPage {
    private static final Semaphore PINGS = new Semaphore(8);
    private final Path game;
    private final Parent owner;
    private final Notifications notices;
    private final Consumer<InstanceServers.Server> connect;
    private final BooleanSupplier instanceBusy;
    private final Consumer<Boolean> writing;
    private final SimpleBooleanProperty loading = new SimpleBooleanProperty();
    private final StackPane view = new StackPane();
    private InstanceServers.Snapshot snapshot;
    private long lastRefresh;

    InstanceServersPage(Path game, Parent owner, Notifications notices, Consumer<InstanceServers.Server> connect,
                        BooleanSupplier instanceBusy, Consumer<Boolean> writing) {
        this.game = game;
        this.owner = owner;
        this.notices = notices;
        this.connect = connect;
        this.instanceBusy = instanceBusy;
        this.writing = writing;
        reload();
    }

    Node view() { return view; }

    void refresh() {
        long now = System.nanoTime();
        if (loading.get() || now - lastRefresh < 800_000_000) {
            notices.post("请勿频繁刷新！", Notifications.Kind.INFO);
            return;
        }
        lastRefresh = now;
        reload();
    }

    private void reload() {
        if (snapshot == null) view.getChildren().setAll(new PclLoading("正在刷新服务器列表，请稍候..."));
        request(() -> InstanceServers.read(game), false, "");
    }

    private void request(Callable<InstanceServers.Snapshot> work, boolean write, String success) {
        if (loading.get()) return;
        if (write && instanceBusy.getAsBoolean()) {
            notices.post("请等当前游戏、安装或补全任务结束。", Notifications.Kind.INFO);
            return;
        }
        loading.set(true);
        if (write) writing.accept(true);
        var task = new Task<InstanceServers.Snapshot>() {
            @Override protected InstanceServers.Snapshot call() throws Exception { return work.call(); }
        };
        task.setOnSucceeded(event -> {
            loading.set(false);
            if (write) writing.accept(false);
            snapshot = task.getValue();
            show();
            if (!success.isBlank()) notices.post(success, Notifications.Kind.SUCCESS);
        });
        task.setOnFailed(event -> {
            loading.set(false);
            if (write) writing.accept(false);
            String failure = VanillaDownloadPage.message(task.getException());
            if (snapshot == null) {
                showCentered("刷新服务器列表失败", failure, action("刷新服务器信息", this::refresh, true));
            } else notices.post(failure, Notifications.Kind.ERROR);
        });
        Thread.startVirtualThread(task);
    }

    private void show() {
        if (snapshot.servers().isEmpty()) {
            showCentered("暂时没有服务器", "暂时没有找到服务器，在游戏内添加服务器或点击下方按钮添加新服务器",
                    action("刷新服务器信息", this::refresh, true), action("添加新服务器", this::add, false));
            return;
        }
        var quick = new FlowPane(20, 7, action("刷新所有服务器", this::refresh, true), action("添加新服务器", this::add, false));
        quick.getStyleClass().add("instance-server-quick-actions");
        var cards = new VBox(16);
        cards.setPadding(new Insets(8, 0, 8, 0));
        for (int i = 0; i < snapshot.servers().size(); i++) cards.getChildren().add(new ServerCard(i).card());
        view.getChildren().setAll(content(PclCard.fixedBody("快捷操作", quick), cards));
    }

    private void showCentered(String title, String text, Button... actions) {
        var headline = label(title, "instance-select-message-title");
        var rule = new Region();
        rule.getStyleClass().add("instance-select-message-rule");
        var caption = label(text, "card-text");
        caption.setWrapText(true);
        var buttons = new FlowPane(20, 8);
        buttons.getChildren().addAll(actions);
        buttons.setAlignment(Pos.CENTER);
        var panel = new VBox(headline, rule, caption, buttons);
        VBox.setMargin(headline, new Insets(0, 0, 9, 0));
        VBox.setMargin(caption, new Insets(15, 10, 5, 10));
        VBox.setMargin(buttons, new Insets(10, 10, 0, 10));
        panel.setAlignment(Pos.CENTER);
        panel.getStyleClass().add("instance-select-message");
        var card = PclCard.fixedBody("", panel);
        card.setMaxSize(495, Region.USE_PREF_SIZE);
        StackPane.setMargin(card, new Insets(40));
        view.getChildren().setAll(card);
    }

    private Button action(String caption, Runnable run, boolean highlight) {
        var control = button(caption, run);
        control.setMinSize(140, 35);
        control.setPrefSize(140, 35);
        control.setMaxHeight(35);
        control.disableProperty().bind(loading);
        if (highlight) control.getStyleClass().add("accent-button");
        return control;
    }

    private void add() { edit(snapshot, -1, new InstanceServers.Server("Minecraft服务器", "", "")); }

    private void edit(InstanceServers.Snapshot current, int index, InstanceServers.Server server) {
        var name = PclDialogs.input(owner, "编辑服务器信息", "请输入新的服务器名称：", server.name(),
                value -> !value.isBlank() && value.length() <= 256);
        if (name.isEmpty()) return;
        var address = PclDialogs.input(owner, "编辑服务器信息", "请输入新的服务器地址：", server.address(), value -> {
            try {
                MinecraftServerStatus.address(value);
                return true;
            } catch (IOException invalid) {
                return false;
            }
        });
        if (address.isEmpty()) return;
        request(() -> index < 0 ? current.add(name.get().strip(), address.get()) : current.edit(index, name.get().strip(), address.get()),
                true, "服务器信息已更新");
    }

    private final class ServerCard {
        private final InstanceServers.Snapshot list = snapshot;
        private final int index;
        private final InstanceServers.Server server;
        private final PclCard card;
        private final ImageView image = PclArtwork.image(ServerQueryTool.ICON, 34);
        private final Label players = label("正在连接", "instance-server-status");
        private final Label detail = label("正在连接...", "instance-server-status");
        private final TextFlow motd = new TextFlow();
        private final StackPane signal = new StackPane();
        private final javafx.beans.property.BooleanProperty dark = ThemeMode.observeDark(motd);
        private Task<MinecraftServerStatus.Status> ping;
        private MinecraftServerStatus.Status status;

        ServerCard(int index) {
            this.index = index;
            server = list.servers().get(index);
            var saved = ServerQueryTool.favicon(server.icon(), 34);
            if (saved != null) image.setImage(saved);
            var iconClip = new Rectangle(34, 34);
            iconClip.setArcWidth(12);
            iconClip.setArcHeight(12);
            image.setClip(iconClip);
            var name = label(server.name(), "instance-server-name");
            name.setWrapText(false);
            name.setMaxWidth(180);
            name.setTooltip(new Tooltip(server.name()));
            players.setWrapText(false);
            detail.setWrapText(false);
            signal.setMinSize(20, 20);
            signal.setPrefSize(20, 20);
            signal.setMaxSize(20, 20);
            var line = new HBox(signal, players);
            line.setAlignment(Pos.CENTER_LEFT);
            line.setMinHeight(18);
            line.setPrefHeight(18);
            line.setMaxHeight(18);
            var identity = new VBox(0, name, line);
            identity.setAlignment(Pos.CENTER_LEFT);
            identity.setMinWidth(0);
            HBox.setHgrow(identity, Priority.ALWAYS);
            motd.setMinWidth(0);
            motd.setMaxHeight(34);
            motd.getStyleClass().add("instance-server-motd");
            motd.setTextAlignment(javafx.scene.text.TextAlignment.CENTER);
            var textClip = new Rectangle();
            textClip.widthProperty().bind(motd.widthProperty());
            textClip.setHeight(34);
            motd.setClip(textClip);
            var description = new StackPane(motd, detail);
            description.setMinWidth(0);
            description.setMaxWidth(350);
            HBox.setMargin(description, new Insets(0, 3, 1, 0));
            var play = TaskMonitor.iconButton("连接到服务器", "lucide/play", 14, () -> connect.accept(server));
            play.disableProperty().bind(loading);
            var menu = new ContextMenu(menuItem("刷新", "lucide/refresh-cw", this::ping),
                    menuItem("复制地址", "lucide/copy", this::copy), menuItem("编辑", "lucide/pencil", () -> edit(list, index, server)),
                    new SeparatorMenuItem(), menuItem("移除", "lucide/trash-2", this::remove));
            var settings = TaskMonitor.iconButton("服务器操作", "lucide/settings", 16, () -> {});
            play.getStyleClass().add("instance-server-icon");
            settings.getStyleClass().add("instance-server-icon");
            settings.setOnAction(event -> menu.show(settings, Side.BOTTOM, 0, 0));
            settings.setContextMenu(menu);
            menu.setOnShowing(event -> menu.getItems().forEach(item -> item.setDisable(loading.get())));
            var actions = new HBox(play, settings);
            actions.setAlignment(Pos.CENTER_LEFT);
            actions.setMinWidth(60);
            actions.setMaxWidth(60);
            var body = new HBox(image, identity, description, actions);
            body.setMinWidth(0);
            body.setAlignment(Pos.CENTER_LEFT);
            body.setMinHeight(44);
            body.setPrefHeight(44);
            body.setMaxHeight(44);
            HBox.setMargin(image, new Insets(0, 7, 0, 0));
            description.prefWidthProperty().bind(javafx.beans.binding.Bindings.min(347,
                    javafx.beans.binding.Bindings.max(0, body.widthProperty().subtract(230))));
            card = PclCard.fixedBody("", body);
            card.getStyleClass().add("instance-server-card");
            card.sceneProperty().addListener((observable, old, scene) -> {
                if (scene == null) {
                    if (ping != null) ping.cancel();
                    ping = null;
                } else ping();
            });
            dark.addListener(ignored -> renderMotd());
        }

        PclCard card() { return card; }

        private MenuItem menuItem(String label, String icon, Runnable run) {
            var item = new MenuItem(label, PclArtwork.menuIcon(icon, 14));
            item.setOnAction(event -> run.run());
            return item;
        }

        private void ping() {
            if (ping != null) return;
            status = null;
            renderMotd();
            players.setText("正在连接");
            detail.setText("正在连接...");
            signal.getChildren().setAll(label("···", "instance-server-status"));
            var task = new Task<MinecraftServerStatus.Status>() {
                @Override protected MinecraftServerStatus.Status call() throws Exception {
                    PINGS.acquire();
                    try {
                        return MinecraftServerStatus.query(server.address());
                    } finally {
                        PINGS.release();
                    }
                }
            };
            ping = task;
            task.setOnSucceeded(event -> {
                if (ping != task) return;
                ping = null;
                status = task.getValue();
                var favicon = ServerQueryTool.favicon(status.favicon(), 34);
                if (favicon != null) image.setImage(favicon);
                players.setText(status.online() < 0 || status.capacity() < 0 ? "???" : status.online() + " / " + status.capacity());
                players.setTooltip(status.sample().isEmpty() ? null : new Tooltip(String.join("\n", status.sample())));
                long latency = status.latencyMillis();
                int bars = latency < 100 ? 5 : latency < 300 ? 4 : latency < 600 ? 3 : latency < 1000 ? 2 : 1;
                var graph = new HBox(1);
                graph.setAlignment(Pos.BOTTOM_CENTER);
                for (int i = 0; i < 5; i++) graph.getChildren().add(new Rectangle(2, 3 + 2 * i,
                        Color.web(i < bars ? "#00ff21" : "#888888")));
                signal.getChildren().setAll(graph);
                players.setAccessibleHelp(latency + "ms");
                var tip = new Tooltip(latency + "ms");
                tip.setShowDelay(javafx.util.Duration.ZERO);
                Tooltip.install(graph, tip);
                renderMotd();
            });
            task.setOnFailed(event -> {
                if (ping != task) return;
                ping = null;
                players.setText("离线");
                detail.setText("服务器离线");
                signal.getChildren().setAll(label("×", "instance-server-status"));
            });
            Thread.startVirtualThread(task);
        }

        private void renderMotd() {
            detail.setVisible(status == null);
            ServerQueryTool.renderMotd(motd, status == null ? null : status.description(),
                    dark.get() ? Color.WHITE : Color.web("#273444"), 12);
        }

        private void copy() {
            var clipboard = new ClipboardContent();
            clipboard.putString(server.address());
            if (Clipboard.getSystemClipboard().setContent(clipboard)) {
                notices.post("已复制服务器地址：" + server.address(), Notifications.Kind.SUCCESS);
            }
        }

        private void remove() {
            if (PclDialogs.confirm(owner, "移除服务器确认", "你确定要移除服务器 " + server.name() + " 吗？\n'"
                    + server.address() + "' 将从您的列表中移除，包括游戏内列表，且无法恢复。")) {
                request(() -> list.remove(index), true, "服务器已移除");
            }
        }
    }
}
