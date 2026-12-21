package io.pclnt.ui;

import io.pclnt.link.LinkProgress;
import io.pclnt.link.LinkRoom;
import io.pclnt.link.LinkSession;
import javafx.animation.*;
import javafx.application.Platform;
import javafx.geometry.*;
import javafx.scene.*;
import javafx.scene.control.*;
import javafx.scene.input.*;
import javafx.scene.layout.*;
import javafx.util.Duration;

import static io.pclnt.ui.LauncherController.label;

/** PCL 2 PageLinkMain. The worker lives across page changes, until exit or cancellation. */
final class MultiplayerPage {
    private final Node owner;
    private final AppearanceOptions settings;
    private final Notifications notices;
    private final ViewTransition pages = new ViewTransition(new StackPane(), ViewTransition.Type.CONTENT);
    private final Label ping = icon("", "Ping", 14);
    private final Label players = icon("", "Players", 18);
    private final Label hint = label("", "card-text");
    private Thread worker;
    private LinkRoom room;
    private LinkSession.Status status;
    private String lastInvite = "", seen = "";
    private boolean prompting;

    MultiplayerPage(Node owner, AppearanceOptions settings, Notifications notices) {
        this.owner = owner;
        this.settings = settings;
        this.notices = notices;
        waiting();
    }

    Node view() { return pages.host(); }
    boolean active() { return worker != null; }

    private void waiting() {
        var create = choice("创建房间", "邀请朋友加入你的单人游戏。", "Create", this::create);
        var join = choice("加入房间", "输入你收到的邀请码，加入朋友的房间。", "Join", this::join);
        var choices = new VBox(35, create, join);
        choices.setMaxSize(Region.USE_PREF_SIZE, Region.USE_PREF_SIZE);
        choices.setPadding(new Insets(0, 0, 10, 0));
        pages.show(choices);
    }

    private static Label icon(String title, String key, double size) {
        var label = label(title, "card-text");
        PclArtwork.setIcon(label, "pcl2.PageLinkMain." + key, size, size);
        label.setGraphicTextGap(8);
        return label;
    }

    private static VBox card(Label title, Node... content) {
        var body = new VBox(content);
        body.getStyleClass().add("pcl-card");
        body.setMaxSize(Region.USE_PREF_SIZE, Region.USE_PREF_SIZE);
        if (title == null) CardHover.install(body, null);
        else {
            body.setStyle("-fx-background-radius:13px");
            CardHover.installRounded(body, title, 13);
        }
        return body;
    }

    private static VBox choice(String text, String detail, String key, Runnable action) {
        var title = icon(text, key, 26);
        title.setGraphicTextGap(13);
        title.setStyle("-fx-font-size:20px");
        var caption = label(detail, "card-text");
        caption.setStyle("-fx-font-size:15px;-fx-opacity:0.68");
        VBox.setMargin(caption, new Insets(10, 30, 10, 40));
        var box = card(title, title, caption);
        box.setMaxWidth(Double.MAX_VALUE);
        box.setPadding(new Insets(22, 0, 12, 25));
        box.setCursor(Cursor.HAND);
        box.setFocusTraversable(true);
        box.setAccessibleRole(AccessibleRole.BUTTON);
        box.setAccessibleText(text);
        box.setOnMouseClicked(e -> { if (e.getButton() == MouseButton.PRIMARY) action.run(); });
        box.setOnKeyPressed(e -> {
            if (e.getCode() == KeyCode.ENTER || e.getCode() == KeyCode.SPACE) { e.consume(); action.run(); }
        });
        return box;
    }

    private void create() {
        if (active()) return;
        PclDialogs.input(owner, "输入端口", "在单人游戏的暂停菜单选择「对局域网开放」，然后输入端口数字。", "",
                value -> value.matches("[0-9]{4,5}") && Integer.parseInt(value) >= 1024 && Integer.parseInt(value) <= 65535)
                .ifPresent(value -> connect(LinkRoom.create(Integer.parseInt(value))));
    }

    private void join() {
        if (active()) return;
        PclDialogs.input(owner, "输入邀请码", "输入房主发给你的邀请码。", lastInvite, text -> !text.isBlank())
                .ifPresent(text -> {
                    try { connect(LinkRoom.join(text)); }
                    catch (IllegalArgumentException e) { notices.post(e.getMessage(), Notifications.Kind.ERROR); }
                });
    }

    boolean checkClipboard(Runnable show) {
        if (active() || prompting || !settings.linkConsent.get()) return false;
        String value = Clipboard.getSystemClipboard().getString();
        if (value == null || value.length() > 512) return false;
        LinkRoom invitation;
        try { invitation = LinkRoom.join(value); }
        catch (IllegalArgumentException e) { return false; }
        String code = invitation.invite(invitation.discovery());
        if (code.equals(seen)) return false;
        seen = code;
        prompting = true;
        PclDialogs.openMessage(owner, "检测到联机邀请码", "是否加入剪贴板中的联机房间？", false, answer -> {
            prompting = false;
            if (answer == ButtonType.OK && !active()) { show.run(); connect(invitation); }
        }, ButtonType.OK, ButtonType.CANCEL);
        return true;
    }

    static final class Loading {
        final Label description = label("正在检查联机模块版本……", "card-text");
        final Label amount = label("", "card-text");
        final Label speed = label("", "card-text");
        final ProgressBar bar = new ProgressBar();
        final VBox view;
        private final Timeline motion = new Timeline();
        private final AppearanceOptions settings;
        private final PauseTransition stalled = new PauseTransition(Duration.seconds(2));

        Loading(boolean host, AppearanceOptions settings, Runnable cancel) {
            this.settings = settings;
            var title = label(host ? "正在创建联机房间" : "正在加入联机房间", "pcl-loading-text");
            var close = TaskMonitor.iconButton("取消", "pcl2.PageLinkMain.BtnLoadCancel", 14, cancel);
            var captions = new VBox(5, title, description);
            captions.setPrefWidth(128);
            captions.setMinWidth(Region.USE_PREF_SIZE);
            var loading = new HBox(20, new PclLoading(""), captions, close);
            loading.setPadding(new Insets(20, 20, 14, 25));
            var gap = new Region();
            HBox.setHgrow(gap, Priority.ALWAYS);
            var metrics = new HBox(4, amount, gap, speed);
            metrics.setMouseTransparent(true);
            metrics.setMaxHeight(Region.USE_PREF_SIZE);
            metrics.setStyle("-fx-font-size:12px");
            amount.setWrapText(false);
            speed.setWrapText(false);
            // Overlay the unused space beneath the pickaxe. Keep its existing layout bounds.
            var pane = new StackPane(loading, metrics) {
                @Override protected double computePrefWidth(double height) { return loading.prefWidth(height); }
            };
            StackPane.setAlignment(metrics, Pos.BOTTOM_CENTER);
            StackPane.setMargin(metrics, new Insets(0, 20, 13, 25));
            bar.getStyleClass().add("link-progress");
            bar.setMaxWidth(Double.MAX_VALUE);
            bar.setMinHeight(2);
            bar.setPrefHeight(2);
            bar.setMaxHeight(2);
            stalled.setOnFinished(e -> speed.setText(TaskMonitor.rate(0, settings.downloadSpeedUnit.get())));
            bar.sceneProperty().addListener((obs, old, scene) -> {
                if (scene == null) { motion.stop(); stalled.stop(); }
            });
            view = card(null, pane, bar);
        }

        void show(LinkProgress step) {
            description.setText(step.message());
            stalled.stop();
            motion.stop();
            if (!step.downloading()) {
                speed.setText("");
                amount.setText(step.elapsedSeconds() < 0 ? "" : "已等待 " + step.elapsedSeconds() + " 秒");
                bar.setProgress(ProgressBar.INDETERMINATE_PROGRESS);
                return;
            }
            speed.setText(TaskMonitor.rate(step.bytesPerSecond(), settings.downloadSpeedUnit.get()));
            stalled.playFromStart();
            if (step.total() <= 0) {
                amount.setText("已下载 " + size(step.received()));
                bar.setProgress(ProgressBar.INDETERMINATE_PROGRESS);
                return;
            }
            double value = Math.min(1, (double) step.received() / step.total());
            amount.setText((int) (100 * value) + "%  " + size(step.received()) + " / " + size(step.total()));
            if (bar.isIndeterminate()) bar.setProgress(0);
            motion.getKeyFrames().setAll(new KeyFrame(Duration.millis(180),
                    new KeyValue(bar.progressProperty(), value, Interpolator.EASE_OUT)));
            motion.play();
        }

        private static String size(long bytes) {
            return String.format(java.util.Locale.ROOT, "%.1f MB", bytes / 1_000_000.0);
        }
    }

    private void connect(LinkRoom target) {
        if (active()) return;
        String peers = settings.linkPeers.get();
        try { LinkRoom.customPeers(peers); }
        catch (IllegalArgumentException e) {
            notices.post("请检查设置 → 联机中的自定义节点，格式为 tcp://主机:端口。", Notifications.Kind.ERROR);
            return;
        }
        if (!settings.linkConsent.get()) {
            if (!PclDialogs.confirm(owner, "启用 EasyTier 联机",
                    "首次使用会从 GitHub 下载并校验 EasyTier（LGPL-3.0）。联机会向节点和其他玩家暴露公网 IP 与端口，房主指定的游戏端口将向房间成员开放。\n"
                    + "启动器会在恢复焦点时识别剪贴板中的邀请码，加入前会询问。请只与可信的朋友分享邀请码。")) return;
            settings.linkConsent.set(true);
        }
        if (!target.host()) {
            if (target.discovery() == 0 && peers.isBlank() && !PclDialogs.confirm(owner, "确认联机节点",
                    "此房间使用默认备用节点或自定义节点。若房主指定了节点，请先在「设置 → 联机」中填写相同地址。\n是否使用公共共享节点继续？")) return;
            lastInvite = seen = target.invite(target.discovery());
        }
        room = target;
        status = null;
        var loading = new Loading(room.host(), settings, () -> tryExit(false));
        pages.show(loading.view);
        boolean latency = settings.linkLatency.get() == 1;
        worker = Thread.ofPlatform().daemon(false).name("PCL-NT EasyTier").unstarted(() -> {
            Thread current = Thread.currentThread();
            try {
                LinkSession.run(settings.directory.resolve("EasyTier"), target, peers, latency,
                        step -> Platform.runLater(() -> { if (worker == current) loading.show(step); }),
                        next -> Platform.runLater(() -> { if (worker == current) connected(next); }));
            } catch (InterruptedException ignored) {
                current.interrupt();
            } catch (Exception error) {
                Platform.runLater(() -> {
                    if (worker != current) return;
                    worker = null;
                    status = null;
                    var reason = label(error.getMessage() == null ? "请检查网络和联机设置。" : error.getMessage(), "card-text");
                    reason.setMaxWidth(405);
                    var retry = button("重试", () -> connect(target));
                    var failed = card(null, label(target.host() ? "创建联机房间失败" : "加入联机房间失败", "pcl-loading-text"),
                            reason, new HBox(12, retry, button("取消", this::waiting)));
                    failed.setPadding(new Insets(20, 25, 20, 25));
                    failed.setSpacing(10);
                    pages.show(failed);
                    notices.post("联机失败：" + reason.getText(), Notifications.Kind.ERROR);
                });
            }
        });
        worker.start();
    }

    private static Button button(String text, Runnable action) {
        var button = new Button(text);
        button.getStyleClass().add("outline-button");
        button.setOnAction(e -> action.run());
        UiMotion.installPress(button);
        return button;
    }

    private void connected(LinkSession.Status next) {
        boolean first = status == null;
        status = next;
        boolean optimizing = next.ping() <= 0 || next.ping() % 500 == 0 || next.ping() == 1;
        ping.setText(optimizing ? "连接优化中" : (next.ping() < 10 ? "%.1f ms" : "%.0f ms").formatted(next.ping()));
        ping.setTooltip(new Tooltip((room.host() ? "网络延迟" : "与房主的延迟") + "\nNAT：" + next.nat()));
        players.setText(next.players() > 0 ? next.players() + " 人" : "—");
        boolean localSymmetric = next.nat().contains("Symmetric");
        boolean remoteSymmetric = next.remoteNat().contains("Symmetric");
        hint.setText((localSymmetric && remoteSymmetric ? "你和房主的网络环境都不太好，"
                : localSymmetric ? "你的网络环境不太好，" : remoteSymmetric ? "房主的网络环境不太好，" : "")
                + "正使用社区节点进行中继。");
        hint.setVisible(!room.host() && next.relay() && !optimizing);
        if (!first) return;
        boolean host = room.host();
        var title = icon(host ? "已创建房间" : "已加入房间", "Logo", 28);
        title.setStyle("-fx-font-size:20px");
        title.setGraphicTextGap(13);
        var spin = new RotateTransition(Duration.seconds(5), title.getGraphic());
        spin.setByAngle(500);
        spin.setInterpolator(Interpolator.LINEAR);
        spin.setCycleCount(Animation.INDEFINITE);
        title.sceneProperty().addListener((obs, old, scene) -> { if (scene == null) spin.stop(); else spin.play(); });
        var text = label(host ? "把邀请码发给朋友，让大家加入房间吧！\n邀请码：" + next.invite()
                : "在多人游戏页面的最下方就能找到联机房间！\n注意：使用离线登录时不要手动输入 IP！", "card-text");
        text.setStyle("-fx-font-size:14px");
        VBox.setMargin(text, new Insets(10, 0, 18, 41));
        var buttons = new HBox(15);
        buttons.setAlignment(Pos.CENTER_RIGHT);
        if (host) {
            var copy = button("复制邀请码", this::copyInvite);
            copy.getStyleClass().add("accent-button");
            buttons.getChildren().add(copy);
            copyInvite();
        }
        buttons.getChildren().add(button(host ? "关闭" : "离开", () -> tryExit(false)));
        var summary = card(null, title, text, buttons);
        summary.setPadding(new Insets(21, 25, 21, 25));
        var address = icon(host ? Integer.toString(room.port()) : next.address(), host ? "Port" : "Ip", 16);
        if (!host) {
            address.setCursor(Cursor.HAND);
            address.setTooltip(new Tooltip("复制服务器地址"));
            address.setOnMouseClicked(e -> copy(next.address(), "已复制服务器地址！"));
        }
        var footer = new HBox(13, ping, new Separator(Orientation.VERTICAL), players, new Separator(Orientation.VERTICAL), address);
        footer.setAlignment(Pos.CENTER);
        footer.setMaxHeight(24);
        var strip = new StackPane(footer);
        strip.setMaxSize(Region.USE_PREF_SIZE, Region.USE_PREF_SIZE);
        strip.setPadding(new Insets(7, 16, 7, 16));
        strip.getStyleClass().add("pcl-card");
        strip.setStyle("-fx-background-radius:8px");
        CardHover.installRounded(strip, null, 8);
        var finished = new VBox(12, hint, summary, strip);
        VBox.setMargin(strip, new Insets(13, 0, 30, 0));
        finished.setAlignment(Pos.CENTER);
        finished.setMaxSize(Region.USE_PREF_SIZE, Region.USE_PREF_SIZE);
        pages.show(finished);
    }

    private void copyInvite() {
        seen = status.invite();
        copy("在 PCL-NT 启动器中输入邀请码【" + seen + "】，即可加入联机房间！", "已复制邀请码！");
    }

    private void copy(String value, String message) {
        var content = new ClipboardContent();
        content.putString(value);
        if (Clipboard.getSystemClipboard().setContent(content)) notices.post(message, Notifications.Kind.SUCCESS);
        else notices.post("无法访问剪贴板，请手动复制。", Notifications.Kind.ERROR);
    }

    boolean tryExit(boolean closing) {
        if (!active()) return true;
        boolean guests = room.host() && status != null && status.players() > 1;
        if ((closing || guests) && !PclDialogs.confirm(owner, "退出联机",
                (room.host() ? "你确定要关闭联机房间吗？" : "你确定要离开联机房间吗？")
                        + (guests ? "\n所有玩家都需要重新输入邀请码才可加入游戏！" : ""), guests)) return false;
        stop();
        if (!closing) waiting();
        return true;
    }

    void stop() {
        if (worker != null) worker.interrupt();
        worker = null;
        status = null;
    }
}
