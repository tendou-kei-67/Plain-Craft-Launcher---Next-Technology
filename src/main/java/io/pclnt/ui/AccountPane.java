package io.pclnt.ui;

import io.pclnt.minecraft.GameLaunch;
import io.pclnt.minecraft.MicrosoftLogin;
import io.pclnt.minecraft.MicrosoftTokenCache;
import io.pclnt.minecraft.OfficialSkin;
import io.pclnt.minecraft.PlayerProfile;
import io.pclnt.minecraft.Yggdrasil;
import io.pclnt.minecraft.YggdrasilTokenCache;
import java.io.ByteArrayInputStream;
import java.net.URI;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.function.Consumer;
import javafx.application.Platform;
import javafx.beans.property.SimpleObjectProperty;
import javafx.beans.value.ChangeListener;
import javafx.concurrent.Task;
import javafx.scene.control.PasswordField;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.UUID;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.canvas.Canvas;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.Hyperlink;
import javafx.scene.control.MenuItem;
import javafx.scene.control.RadioButton;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextField;
import javafx.scene.control.ToggleGroup;
import javafx.scene.image.Image;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;

import static io.pclnt.ui.LauncherController.label;
import static io.pclnt.ui.VanillaDownloadPage.button;

final class AccountPane {
    private static final System.Logger LOG = System.getLogger(AccountPane.class.getName());
    private enum UuidMode {
        STANDARD("行业规范"), LEGACY("旧版"), CUSTOM("自定义");

        private final String label;
        UuidMode(String label) { this.label = label; }
        @Override public String toString() { return label; }
    }

    @FunctionalInterface private interface Change {
        void save() throws IOException;
    }

    private final ViewTransition transition;
    private final PlayerProfiles profiles;
    private final AppearanceOptions options;
    private final Notifications notifications;
    private final Runnable selectionChanged;
    private final Consumer<URI> openPage;
    private final java.util.function.BooleanSupplier gameRunning;
    private final Yggdrasil yggdrasil;
    private final Map<UUID, Yggdrasil.Session> sessions = new HashMap<>();
    private final MicrosoftLogin microsoft;
    private final OfficialSkin officialSkins;
    private final Map<UUID, MicrosoftLogin.Session> microsoftSessions = new HashMap<>();
    private final MicrosoftTokenCache microsoftTokens;
    private final YggdrasilTokenCache thirdPartyTokens;
    private final javafx.beans.property.SimpleBooleanProperty microsoftAppearanceBusy = new javafx.beans.property.SimpleBooleanProperty();
    private final Map<UUID, MicrosoftHead> microsoftHeads = new HashMap<>();
    private Runnable startupAvatarRetry;
    private boolean startupComplete;

    private static final class MicrosoftHead {
        private final SimpleObjectProperty<Image> skin = new SimpleObjectProperty<>();
        private volatile long revision;
        private boolean requested;
        private boolean loading;
    }

    AccountPane(ViewTransition transition, PlayerProfiles profiles, AppearanceOptions options,
                Notifications notifications, Runnable selectionChanged,
                Consumer<URI> openPage, java.util.function.BooleanSupplier gameRunning, OfficialSkin officialSkins) {
        this(transition, profiles, options, notifications, selectionChanged, openPage, gameRunning, officialSkins,
                new Yggdrasil(), new MicrosoftLogin(System.getenv()
                        .getOrDefault("PCLNT_MICROSOFT_CLIENT_ID", MicrosoftLogin.DEFAULT_CLIENT_ID)));
    }

    AccountPane(ViewTransition transition, PlayerProfiles profiles, AppearanceOptions options,
                Notifications notifications, Runnable selectionChanged,
                Consumer<URI> openPage, java.util.function.BooleanSupplier gameRunning, OfficialSkin officialSkins,
                Yggdrasil yggdrasil, MicrosoftLogin microsoft) {
        this.transition = transition;
        this.profiles = profiles;
        this.options = options;
        this.notifications = notifications;
        this.selectionChanged = selectionChanged;
        this.openPage = openPage;
        this.gameRunning = gameRunning;
        this.yggdrasil = yggdrasil;
        this.microsoft = microsoft;
        this.officialSkins = officialSkins;
        microsoftTokens = new MicrosoftTokenCache(options.directory);
        thirdPartyTokens = new YggdrasilTokenCache(options.directory);
        for (var profile : profiles.profiles()) {
            try {
                if (profile.microsoft()) {
                    var saved = microsoftTokens.read(profile);
                    if (saved != null) microsoftSessions.put(profile.id(), saved);
                } else if (profile.thirdParty()) {
                    var saved = thirdPartyTokens.read(profile);
                    if (saved != null) sessions.put(profile.id(), saved);
                }
            } catch (IOException failure) {
                notifications.post("无法读取 " + profile.name() + " 的登录会话。", Notifications.Kind.ERROR);
            }
        }
    }

    PlayerProfile selected() { return profiles.selected(); }
    Yggdrasil yggdrasil() { return yggdrasil; }
    Yggdrasil.Session session(PlayerProfile profile) { return sessions.get(profile.id()); }
    void session(PlayerProfile profile, Yggdrasil.Session session) {
        if (session.selected() == null || !profile.uuid().equalsIgnoreCase(session.selected().id())
                || !profile.server().equals(session.server().toString())) throw new IllegalArgumentException("第三方会话与此档案不符");
        if (profiles.profiles().stream().noneMatch(current -> current.id().equals(profile.id()))) return;
        if (sessions.put(profile.id(), session) == session) return;
        try {
            thirdPartyTokens.save(profile, session);
        } catch (IOException failure) {
            notifications.post("无法保存第三方会话，下次打开启动器时可能需要登录。", Notifications.Kind.ERROR);
        }
        rememberProfileName(profile, session.selected().name());
    }
    MicrosoftLogin microsoft() { return microsoft; }
    MicrosoftLogin.Session microsoftSession(PlayerProfile profile) { return microsoftSessions.get(profile.id()); }
    void microsoftSession(PlayerProfile profile, MicrosoftLogin.Session session) {
        if (!profile.microsoft() || !profile.uuid().equalsIgnoreCase(session.uuid())) {
            throw new IllegalArgumentException("微软会话与此档案不符");
        }
        if (profiles.profiles().stream().noneMatch(current -> current.id().equals(profile.id()))) return;
        if (microsoftSessions.put(profile.id(), session) == session) return;
        try {
            microsoftTokens.save(profile.id(), session);
        } catch (IOException failure) {
            notifications.post("无法保存微软会话，下次打开启动器时可能需要登录。", Notifications.Kind.ERROR);
        }
        rememberProfileName(profile, session.name());
    }

    private void rememberProfileName(PlayerProfile profile, String name) {
        var current = profiles.profiles().stream().filter(item -> item.id().equals(profile.id())).findFirst().orElse(null);
        if (current == null || current.name().equals(name)) return;
        try {
            profiles.put(new PlayerProfile(current.id(), name, current.uuid(), current.server(), current.microsoft(), current.loginName()));
            if (current.id().equals(selected() == null ? null : selected().id())) {
                // The .NET view updates its bound name without reloading skin controls during login/launch.
                if (transition.current() != null && transition.current().lookup(".profile-name")
                        instanceof javafx.scene.control.Label displayedName) displayedName.setText(name);
                selectionChanged.run();
            }
        } catch (IOException failure) {
            notifications.post("无法保存服务器更新后的玩家 ID。", Notifications.Kind.ERROR);
        }
    }

    void expireSession(PlayerProfile profile, Yggdrasil.Session previous) {
        if (!sessions.remove(profile.id(), previous)) return;
        removeThirdPartyToken(profile);
        if (profile.id().equals(selected() == null ? null : selected().id())) show();
    }

    private void removeThirdPartyToken(PlayerProfile profile) {
        try {
            thirdPartyTokens.remove(profile.id());
        } catch (IOException failure) {
            notifications.post("无法删除已失效的第三方会话文件。", Notifications.Kind.ERROR);
        }
    }

    void expireMicrosoftSession(PlayerProfile profile, MicrosoftLogin.Session previous) {
        if (!microsoftSessions.remove(profile.id(), previous)) return;
        removeMicrosoftToken(profile);
        if (profile.id().equals(selected() == null ? null : selected().id())) show();
    }

    private void removeMicrosoftToken(PlayerProfile profile) {
        try {
            microsoftTokens.remove(profile.id());
        } catch (IOException failure) {
            notifications.post("无法删除已失效的微软会话文件。", Notifications.Kind.ERROR);
        }
    }

    boolean canLaunch(PlayerProfile profile) {
        return profile != null && (!profile.microsoft() || microsoft.configured()
                && microsoftSession(profile) != null && !microsoftAppearanceBusy.get())
                && (!profile.thirdParty() || session(profile) != null);
    }

    void show() {
        var selected = selected();
        transition.show(selected == null ? profileList()
                : selected.microsoft() ? microsoftProfile(selected)
                : selected.thirdParty() ? thirdPartyProfile(selected) : profileView(selected));
        selectionChanged.run();
    }

    void refreshStartupAvatar() {
        var profile = selected();
        if (profile != null && profile.microsoft()) requestMicrosoftHead(profile, true, false);
    }

    void startupComplete() {
        startupComplete = true;
        var retry = startupAvatarRetry;
        startupAvatarRetry = null;
        if (retry != null) retry.run();
    }

    private MicrosoftHead microsoftHead(PlayerProfile profile) {
        return microsoftHeads.computeIfAbsent(profile.id(), ignored -> new MicrosoftHead());
    }

    private void requestMicrosoftHead(PlayerProfile profile, boolean startup, boolean retry) {
        var head = microsoftHead(profile);
        if (head.loading || (head.requested && !retry) || head.revision != 0) return;
        head.requested = true;
        head.loading = true;
        String warning = retry ? "启动后重试刷新微软头像失败" : "启动时刷新微软头像失败，将在启动完成后重试";
        var task = new Task<AvatarImage>() {
            @Override protected AvatarImage call() throws IOException, InterruptedException {
                if (!retry) {
                    var cached = readMicrosoftHead(profile);
                    if (cached != null) Platform.runLater(() -> {
                        if (currentHead(profile, head)) head.skin.set(cached);
                    });
                }
                try {
                    var png = officialSkins.downloadByUuid(profile.uuid());
                    var image = png == null ? new Image(texture(profile).toExternalForm())
                            : new Image(new ByteArrayInputStream(png));
                    if (image.isError()) throw new IOException("返回的皮肤图片无法读取");
                    return new AvatarImage(image, png);
                } catch (IOException | RuntimeException failure) {
                    if (startup) logStartupAvatarFailure(warning, failure);
                    throw failure;
                }
            }
        };
        task.setOnSucceeded(event -> {
            head.loading = false;
            if (currentHead(profile, head)) saveMicrosoftHead(profile, head, task.getValue());
        });
        task.setOnFailed(event -> {
            head.loading = false;
            if (!startup || retry || !currentHead(profile, head) || task.getException() instanceof InterruptedException) return;
            Runnable next = () -> requestMicrosoftHead(profile, true, true);
            if (startupComplete) next.run();
            else startupAvatarRetry = next;
        });
        Thread.startVirtualThread(task);
    }

    private record AvatarImage(Image image, byte[] png) {}

    private boolean currentHead(PlayerProfile profile, MicrosoftHead head) {
        return head.revision == 0 && microsoftHeads.get(profile.id()) == head;
    }

    private java.nio.file.Path microsoftHeadFile(PlayerProfile profile) {
        return options.directory.resolve("cache").resolve("profile-skins").resolve(profile.id() + ".png");
    }

    private Image readMicrosoftHead(PlayerProfile profile) {
        var file = microsoftHeadFile(profile);
        if (!Files.isRegularFile(file)) return null;
        try (var input = Files.newInputStream(file)) {
            var bytes = input.readNBytes(1024 * 1024 + 1);
            if (bytes.length > 1024 * 1024) return null;
            var image = new Image(new ByteArrayInputStream(bytes));
            return !image.isError() && image.getWidth() == 64 && (image.getHeight() == 32 || image.getHeight() == 64)
                    ? image : null;
        } catch (IOException failure) {
            return null;
        }
    }

    private void saveMicrosoftHead(PlayerProfile profile, MicrosoftHead head, AvatarImage avatar) {
        long revision = ++head.revision;
        head.skin.set(avatar.image());
        Thread.startVirtualThread(() -> {
            synchronized (head) {
                if (head.revision != revision) return;
                var file = microsoftHeadFile(profile);
                try {
                    if (avatar.png() == null) {
                        Files.deleteIfExists(file);
                    } else {
                        Files.createDirectories(file.getParent());
                        var pending = Files.createTempFile(file.getParent(), "skin-", ".tmp");
                        try {
                            Files.write(pending, avatar.png());
                            Files.move(pending, file, StandardCopyOption.REPLACE_EXISTING);
                        } finally {
                            Files.deleteIfExists(pending);
                        }
                    }
                } catch (IOException failure) {
                    LOG.log(System.Logger.Level.DEBUG, "无法保存微软头像缓存", failure);
                }
            }
        });
    }

    private void logStartupAvatarFailure(String warning, Throwable failure) {
        LOG.log(System.Logger.Level.WARNING, warning, failure);
        try {
            Files.createDirectories(options.directory);
            Files.writeString(options.directory.resolve("launcher.log"),
                    java.time.Instant.now() + " WARNING " + warning + "："
                            + VanillaDownloadPage.message(failure).replaceAll("\\R", " ") + System.lineSeparator(),
                    java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
        } catch (IOException logFailure) {
            LOG.log(System.Logger.Level.WARNING, "无法写入启动器日志", logFailure);
        }
    }

    private Node profileList() {
        var rows = new VBox(4);
        rows.setPadding(new Insets(2, 10, 2, 8));
        profiles.profiles().forEach(profile -> rows.getChildren().add(profileRow(profile)));
        var list = new SpringScrollPane(rows);
        list.getStyleClass().add("section-scroll");
        list.setFitToWidth(true);
        list.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        list.setMinHeight(0);
        double listHeight = Math.min(300, profiles.profiles().size() * 46.0);
        list.setPrefHeight(listHeight);
        list.setMaxHeight(listHeight);
        var listArea = new StackPane(list);
        listArea.setMinHeight(0);
        StackPane.setAlignment(list, Pos.CENTER);
        VBox.setMargin(listArea, new Insets(0, 10, 0, 10));
        boolean empty = profiles.profiles().isEmpty();
        var hintText = label(empty ? "新建并选择一个档案以启动游戏" : "选择一个档案以启动游戏", "profile-hint-text");
        var hint = new HBox(8, profileGlyph("lucide/info", 14), hintText);
        hint.getStyleClass().add("profile-select-hint");
        hint.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(hintText, Priority.ALWAYS);
        if (!empty) {
            hintText.setMaxWidth(Double.MAX_VALUE);
            hint.getChildren().add(TaskMonitor.iconButton("关闭提示", "lucide/x", 12,
                    () -> options.profileHintDismissed.set(true)));
            SettingsPage.bindVisible(hint, options.profileHintDismissed.not());
        }
        var add = profileAction("新建档案", "ce.profile.new", 15.12, this::create);
        add.setId("profileCreate");
        var migrate = profileAction("导入 / 导出", "ce.profile.transfer", 15.4, this::migrateProfiles);
        migrate.setId("profileImportExport");
        HBox.setMargin(add, new Insets(0.5, 9, 0, 0));
        HBox.setMargin(migrate, new Insets(0, 9, 0, 0));
        var addCard = new HBox(add, migrate);
        addCard.setAlignment(Pos.CENTER_LEFT);
        addCard.setMaxWidth(Region.USE_PREF_SIZE);
        addCard.getStyleClass().addAll("pcl-card", "profile-create-actions");
        CardHover.install(addCard, null);
        var addRow = new HBox(addCard);
        addRow.setAlignment(Pos.CENTER);
        HBox.setMargin(addCard, new Insets(0, 4, 0, 0));
        var view = new VBox(hint, spacer(10), listArea, spacer(10), addRow, spacer(20));
        view.setAlignment(Pos.CENTER);
        return view;
    }

    private void migrateProfiles() {
        var existing = profiles.profiles();
        var importProfiles = new ButtonType("导入");
        var exportProfiles = new ButtonType("导出");
        boolean empty = existing.isEmpty();
        var actions = empty ? new ButtonType[]{importProfiles, ButtonType.CANCEL}
                : new ButtonType[]{importProfiles, exportProfiles, ButtonType.CANCEL};
        String message = empty ? "由于当前档案列表为空，仅支持从 HMCL 导入档案。"
                : "PCL-NT 支持与 HMCL 相互同步全局档案列表。\n请选择操作：";
        PclDialogs.openMessage(transition.host(), "档案迁移", message, false, choice -> {
            var file = HmclProfiles.accountFile();
            if (choice == importProfiles) {
                if (Files.notExists(file)) {
                    notifications.post("未找到 HMCL 的配置文件。", Notifications.Kind.ERROR);
                    return;
                }
                notifications.post("正在从 HMCL 导入...", Notifications.Kind.INFO);
                background(() -> HmclProfiles.read(file), imported -> {
                    if (imported.isEmpty()) {
                        notifications.post("没有新档案可供导入。", Notifications.Kind.INFO);
                        return;
                    }
                    if (profiles.profiles().stream().noneMatch(PlayerProfile::microsoft)
                            && imported.stream().noneMatch(PlayerProfile::microsoft)) {
                        notifications.post("你必须先进行一次正版验证才能导入这些档案！", Notifications.Kind.ERROR);
                        return;
                    }
                    try {
                        int count = profiles.importProfiles(imported);
                        if (count == 0) {
                            notifications.post("没有新档案可供导入。", Notifications.Kind.INFO);
                        } else {
                            notifications.post("成功导入 " + count + " 个档案！", Notifications.Kind.SUCCESS);
                            show();
                        }
                    } catch (IOException failure) {
                        notifications.post("导入档案失败：" + VanillaDownloadPage.message(failure), Notifications.Kind.ERROR);
                    }
                }, () -> {}, "导入出错，请检查文件格式");
            } else if (choice == exportProfiles) {
                notifications.post("正在导出至 HMCL...", Notifications.Kind.INFO);
                background(() -> HmclProfiles.export(file, existing),
                        count -> notifications.post(count == 0 ? "没有可导出的新档案。" : "已成功同步 " + count + " 个档案。",
                                count == 0 ? Notifications.Kind.INFO : Notifications.Kind.SUCCESS),
                        () -> {}, "导出档案失败");
            }
        }, actions);
    }

    private Node profileRow(PlayerProfile profile) {
        var title = label(profile.name(), "profile-row-name");
        var type = label(profileType(profile), "profile-row-type");
        title.setWrapText(false);
        type.setWrapText(false);
        var identity = new VBox(title, type);
        VBox.setMargin(title, new Insets(0, 0, 2, 0));
        identity.setAlignment(Pos.CENTER_LEFT);
        identity.setMinWidth(0);
        boolean offline = !profile.microsoft() && !profile.thirdParty();
        var description = new HBox(4, profileListAvatar(profile, offline), identity);
        description.setAlignment(Pos.CENTER_LEFT);
        var select = new Button(null, description);
        select.setAccessibleText(profile.name() + "，" + profileType(profile));
        select.getStyleClass().addAll("help-row", "profile-list-select");
        select.setMaxWidth(Double.MAX_VALUE);
        select.setOnAction(event -> change(() -> profiles.select(profile)));

        var uuid = offline ? profileAction("更改 UUID", "lucide/pencil", 14, () -> editUuid(profile))
                : profileAction("复制 UUID", "lucide/copy", 14, () -> copyUuid(profile));
        var remove = profileAction("删除档案", "lucide/trash-2", 14, () -> delete(profile));
        var actions = new HBox(2, uuid, remove);
        actions.getStyleClass().add("profile-row-actions");
        actions.setAlignment(Pos.CENTER_RIGHT);
        actions.setMaxWidth(Region.USE_PREF_SIZE);
        actions.setOpacity(0);
        actions.setMouseTransparent(true);
        var row = new StackPane(select, actions);
        var showActions = row.hoverProperty().or(row.focusWithinProperty());
        description.maxWidthProperty().bind(javafx.beans.binding.Bindings.createDoubleBinding(
                () -> Math.max(0, select.getWidth() - (showActions.get() ? 57 : 6)), select.widthProperty(), showActions));
        StackPane.setAlignment(actions, Pos.CENTER_RIGHT);
        StackPane.setMargin(actions, new Insets(0, 4, 0, 0));
        var fade = new javafx.beans.property.SimpleObjectProperty<javafx.animation.Timeline>();
        Runnable update = () -> {
            boolean visible = row.isHover() || row.isFocusWithin();
            actions.setMouseTransparent(!visible);
            if (fade.get() != null) fade.get().stop();
            var motion = UiMotion.track(actions.opacityProperty(), visible ? 1 : 0, 0, visible ? 120 : 180, UiMotion.OUT_WEAK);
            fade.set(motion);
            motion.play();
        };
        row.hoverProperty().addListener(ignored -> update.run());
        row.focusWithinProperty().addListener(ignored -> update.run());
        return row;
    }

    private Node profileListAvatar(PlayerProfile profile, boolean offline) {
        var insignia = new StackPane();
        insignia.setMinWidth(38);
        insignia.setPrefWidth(38);
        insignia.setMaxWidth(38);
        // Keep the native lucide paths and scale the SVG viewport to the visible reference glyph size.
        var fallback = profileGlyph("lucide/user", 32);
        fallback.getStyleClass().add("profile-row-placeholder");
        var face = new Canvas(31, 32);
        face.setId("profileListHead");
        StackPane.setMargin(face, new Insets(0, 3, 0, 4));
        insignia.getChildren().setAll(fallback, face);
        Consumer<Image> display = skin -> {
            fallback.setVisible(skin == null);
            face.setVisible(skin != null);
            if (skin != null) drawProfileListHead(face, skin);
        };
        if (profile.microsoft()) {
            observeMicrosoftHead(insignia, profile, display);
            requestMicrosoftHead(profile, false, false);
        } else {
            display.accept(offline ? new Image(texture(profile).toExternalForm()) : null);
        }
        return insignia;
    }

    private void observeMicrosoftHead(Node owner, PlayerProfile profile, Consumer<Image> display) {
        var skin = microsoftHead(profile).skin;
        ChangeListener<Image> listener = (observable, old, next) -> display.accept(next);
        owner.sceneProperty().addListener((observable, old, scene) -> {
            if (old != null) skin.removeListener(listener);
            if (scene != null) {
                skin.addListener(listener);
                display.accept(skin.get());
            }
        });
        display.accept(skin.get());
    }

    private static String profileType(PlayerProfile profile) {
        if (profile.microsoft()) return "正版验证";
        if (profile.thirdParty()) return "第三方验证 / " + URI.create(profile.server()).getHost();
        return "离线验证";
    }

    private static Node profileGlyph(String name, double size) {
        var glyph = label("", "profile-glyph");
        PclArtwork.setIcon(glyph, name, size, size);
        glyph.setMouseTransparent(true);
        return glyph;
    }

    private void copyUuid(PlayerProfile profile) {
        var clipboard = new javafx.scene.input.ClipboardContent();
        clipboard.putString(profile.uuid());
        if (javafx.scene.input.Clipboard.getSystemClipboard().setContent(clipboard)) {
            notifications.post("已复制 UUID", Notifications.Kind.SUCCESS);
        }
    }

    private static Region spacer(double height) {
        var spacer = new Region();
        spacer.setMinHeight(height);
        spacer.setPrefHeight(height);
        spacer.setMaxHeight(height);
        return spacer;
    }

    private void create() {
        var group = new ToggleGroup();
        var microsoftOption = accountChoice(group, "正版验证", "lucide/shield-check");
        var thirdParty = accountChoice(group, "第三方验证", "lucide/network");
        var offline = accountChoice(group, "离线验证", "lucide/link-2-off");
        microsoftOption.setSelected(true);
        var purchase = new Hyperlink("前往Minecraft官网购买正版");
        purchase.getStyleClass().add("pcl-purchase-link");
        PclButtonSkin.animateStandalone(purchase);
        purchase.setOnAction(event -> openPage.accept(URI.create("https://www.minecraft.net/zh-hans/store/minecraft-java-bedrock-edition-pc")));
        var microsoftRow = new HBox(8, microsoftOption, purchase);
        microsoftRow.setAlignment(Pos.CENTER_LEFT);
        var choices = new VBox(12, microsoftRow, thirdParty, offline);
        var proceed = new ButtonType("继续", javafx.scene.control.ButtonBar.ButtonData.OK_DONE);
        PclDialogs.openForm(transition.host(), "新建档案 - 选择验证类型", choices, response -> {
            if (response != proceed) return;
            var selected = group.getSelectedToggle();
            transition.show(selected == microsoftOption ? microsoftForm(null)
                    : selected == thirdParty ? thirdPartyForm(null) : offlineForm());
        }, proceed, ButtonType.CANCEL);
    }

    private static RadioButton accountChoice(ToggleGroup group, String title, String artwork) {
        var button = new RadioButton(title);
        button.setToggleGroup(group);
        AppearanceControlMotion.install(button);
        var decoration = new HBox(7, button.getGraphic(), profileGlyph(artwork, 20));
        decoration.setAlignment(Pos.CENTER_LEFT);
        decoration.setMouseTransparent(true);
        button.setGraphic(decoration);
        return button;
    }

    private Node microsoftForm(PlayerProfile existing) {
        var signIn = button("使用微软账户登录", () -> {});
        signIn.getStyleClass().add("accent-button");
        var back = button("返回", this::show);
        signIn.setOnAction(event -> {
            if (!microsoft.configured()) {
                notifications.post("微软 Client ID 不存在（PCLNT_MICROSOFT_CLIENT_ID）。", Notifications.Kind.INFO);
                return;
            }
            signIn.setDisable(true);
            back.setDisable(true);
            background(microsoft::begin, device -> awaitMicrosoft(device, existing), () -> {
                signIn.setDisable(false);
                back.setDisable(false);
            }, "获取微软登录代码失败");
        });
        var form = new VBox(12, PclArtwork.accountAvatar(), signIn, back);
        form.setAlignment(Pos.CENTER);
        return form;
    }

    private void awaitMicrosoft(MicrosoftLogin.Device device, PlayerProfile existing) {
        var code = new TextField(device.userCode());
        code.setEditable(false);
        code.getStyleClass().add("account-input");
        var copy = button("复制代码", () -> {
            var contents = new javafx.scene.input.ClipboardContent();
            contents.putString(device.userCode());
            javafx.scene.input.Clipboard.getSystemClipboard().setContent(contents);
        });
        var browser = button("打开微软登录网页", () -> openPage.accept(MicrosoftLogin.VERIFICATION_PAGE));
        var instruction = PclDialogs.caption("在微软网页输入此代码，完成授权后返回启动器。");
        var body = new VBox(10, instruction, new HBox(8, code, copy), browser);
        var task = new Task<MicrosoftLogin.Session>() {
            @Override protected MicrosoftLogin.Session call() throws Exception { return microsoft.await(device); }
        };
        var dialog = PclDialogs.openForm(transition.host(), "微软账户登录", body,
                response -> task.cancel(), ButtonType.CANCEL);
        task.setOnSucceeded(event -> {
            if (dialog.close()) acceptMicrosoft(task.getValue(), existing);
        });
        task.setOnFailed(event -> {
            if (!dialog.close()) {
                return;
            }
            var failure = task.getException();
            if (failure instanceof MicrosoftLogin.ApprovalRequiredException approval) {
                var link = new javafx.scene.control.Hyperlink("打开 Minecraft App ID 审核页面");
                link.setOnAction(ignored -> openPage.accept(MicrosoftLogin.APP_REVIEW_PAGE));
                PclDialogs.openForm(transition.host(), "微软登录失败",
                        new VBox(10, PclDialogs.caption(approval.getMessage()), link),
                        response -> {}, ButtonType.OK);
                notifications.post("Mojang 尚未批准此 Azure 应用，无法完成微软登录。", Notifications.Kind.ERROR);
                return;
            }
            notifications.post("微软登录失败：" + VanillaDownloadPage.message(failure), Notifications.Kind.ERROR);
        });
        Thread.startVirtualThread(task);
    }

    private void acceptMicrosoft(MicrosoftLogin.Session logged, PlayerProfile existing) {
        if (existing != null && !existing.uuid().equalsIgnoreCase(logged.uuid())) {
            notifications.post("登录的微软账户与现有档案不符。", Notifications.Kind.ERROR);
            return;
        }
        var prior = existing == null ? profiles.profiles().stream().filter(profile -> profile.microsoft()
                && profile.uuid().equalsIgnoreCase(logged.uuid())).findFirst().orElse(null) : existing;
        var profile = new PlayerProfile(prior == null ? UUID.randomUUID() : prior.id(), logged.name(), logged.uuid(), "", true);
        change(() -> {
            profiles.putAndSelect(profile);
            microsoftSession(profile, logged);
            notifications.post("已登录 " + logged.name(), Notifications.Kind.SUCCESS);
        });
    }

    private Node microsoftProfile(PlayerProfile profile) {
        var edit = URI.create("https://www.minecraft.net/msaprofile/mygames/editprofile");
        var head = avatar(profile, 64);
        observeMicrosoftHead(head, profile, image -> {
            if (image != null) drawAvatar(head, image);
        });
        var appearance = new javafx.beans.property.SimpleObjectProperty<MicrosoftLogin.Appearance>();
        var working = microsoftAppearanceBusy;
        var upload = item("更改皮肤", () -> {});
        var refresh = item("刷新皮肤", () -> {});
        var cape = item("更改披风", () -> {});
        var save = item("保存皮肤", () -> {
            var bytes = appearance.get().skin();
            if (bytes == null) saveSkin(profile);
            else saveSkin(profile.name() + ".png", () -> new ByteArrayInputStream(bytes));
        });
        var currentSession = microsoftSession(profile);
        boolean loggedIn = currentSession != null && microsoft.configured();
        for (var action : new MenuItem[]{upload, refresh, cape}) {
            if (loggedIn) action.disableProperty().bind(working);
            else action.setDisable(true);
        }
        save.disableProperty().bind(working.or(appearance.isNull()));
        Runnable reload = () -> microsoftAppearanceAction(profile, working, microsoft::appearance,
                result -> applyMicrosoftAppearance(profile, appearance, result), "刷新皮肤失败");
        refresh.setOnAction(event -> reload.run());
        upload.setOnAction(event -> {
            var picker = new FileChooser();
            picker.setTitle("选择皮肤");
            picker.getExtensionFilters().add(new FileChooser.ExtensionFilter("PNG 图片", "*.png"));
            var file = picker.showOpenDialog(transition.host().getScene().getWindow());
            if (file == null) return;
            PclDialogs.choose(transition.host(), "选择皮肤模型", "经典（Steve）",
                    List.of("经典（Steve）", "纤细（Alex）")).ifPresent(model -> microsoftAppearanceAction(profile, working, session -> {
                try (var input = Files.newInputStream(file.toPath())) {
                    microsoft.uploadSkin(session, input.readNBytes(1024 * 1024 + 1), model.startsWith("纤细"));
                }
                return null;
            }, result -> {
                notifications.post("已更改皮肤", Notifications.Kind.SUCCESS);
                reload.run();
            }, "更改皮肤失败"));
        });
        cape.setOnAction(event -> microsoftAppearanceAction(profile, working, microsoft::appearance, result -> {
            var choices = new java.util.ArrayList<MicrosoftLogin.Cape>();
            var none = new MicrosoftLogin.Cape(null, "不使用披风", false);
            choices.add(none);
            choices.addAll(result.capes());
            var active = result.capes().stream().filter(MicrosoftLogin.Cape::active).findFirst().orElse(none);
            PclDialogs.choose(transition.host(), "选择披风", active, choices).filter(choice -> !choice.equals(active)).ifPresent(choice ->
                    microsoftAppearanceAction(profile, working, session -> {
                        microsoft.selectCape(session, choice.id());
                        return null;
                    }, ignored -> notifications.post("已更改披风", Notifications.Kind.SUCCESS), "更改披风失败"));
        }, "读取披风失败"));
        var skin = new ContextMenu(upload, save, refresh, cape);
        var info = new ContextMenu(item("修改密码", () -> openPage.accept(URI.create("https://account.live.com/password/Change"))),
                item("修改玩家 ID", () -> openPage.accept(edit)));
        if (loggedIn) {
            var reauth = item("重新登录", () -> transition.show(microsoftForm(profile)));
            reauth.disableProperty().bind(working);
            info.getItems().addFirst(reauth);
        }
        var content = profileBodyParts(head, profile.name(), profileType(profile), skin, info);
        if (!loggedIn) {
            var signIn = button("登录", () -> transition.show(microsoftForm(profile)));
            signIn.disableProperty().bind(working);
            VBox.setMargin(signIn, new Insets(8, 0, 0, 0));
            content.controls().getChildren().add(signIn);
        }
        if (loggedIn && currentSession.hasAccessToken()) reload.run();
        return profilePage(content, skin, info);
    }

    @FunctionalInterface private interface MicrosoftAction<T> {
        T run(MicrosoftLogin.Session session) throws Exception;
    }

    private <T> void microsoftAppearanceAction(PlayerProfile profile, javafx.beans.property.BooleanProperty working,
                                               MicrosoftAction<T> operation, Consumer<T> complete, String failure) {
        var session = microsoftSession(profile);
        if (working.get() || session == null) return;
        if (gameRunning.getAsBoolean()) {
            notifications.post("请退出游戏后再处理皮肤与披风。", Notifications.Kind.INFO);
            return;
        }
        working.set(true);
        selectionChanged.run();
        var validated = new java.util.concurrent.atomic.AtomicReference<MicrosoftLogin.Session>();
        background(() -> {
            var current = microsoft.forLaunch(session);
            validated.set(current);
            return operation.run(current);
        }, complete, () -> {
            var current = validated.get();
            if (current != null && microsoftSession(profile) == session) microsoftSession(profile, current);
            working.set(false);
            selectionChanged.run();
        }, failure);
    }

    private void applyMicrosoftAppearance(PlayerProfile profile,
                                          javafx.beans.property.ObjectProperty<MicrosoftLogin.Appearance> appearance,
                                          MicrosoftLogin.Appearance result) {
        var image = result.skin() == null ? new Image(texture(profile).toExternalForm())
                : new Image(new ByteArrayInputStream(result.skin()));
        if (image.isError()) {
            notifications.post("服务器返回的皮肤无法读取。", Notifications.Kind.ERROR);
            return;
        }
        var head = microsoftHeads.get(profile.id());
        if (head != null) saveMicrosoftHead(profile, head, new AvatarImage(image, result.skin()));
        appearance.set(result);
    }

    private Node thirdPartyProfile(PlayerProfile profile) {
        var head = avatar(profile, 64);
        var appearance = new javafx.beans.property.SimpleObjectProperty<Yggdrasil.Appearance>();
        var api = URI.create(profile.server());
        var refresh = item("刷新皮肤", () -> {});
        var save = item("保存皮肤", () -> {
            var current = appearance.get();
            if (current == null) return;
            if (current.skin() == null) saveSkin(profile);
            else saveSkin(profile.name() + ".png", () -> new ByteArrayInputStream(current.skin()));
        });
        var skin = new ContextMenu(item("更改皮肤", () -> openManagement(api, true)), save, refresh,
                item("更改披风", () -> openManagement(api, true)));
        var info = new ContextMenu(item("修改密码", () -> openManagement(api, false)),
                item("修改玩家 ID", () -> openManagement(api, false)));
        boolean loggedIn = session(profile) != null;
        if (loggedIn) {
            info.getItems().addFirst(item("重新登录", () -> transition.show(thirdPartyForm(profile))));
        }
        Runnable reload = () -> {
            refresh.setDisable(true);
            save.setDisable(true);
            background(() -> yggdrasil.appearance(api, profile.uuid()), result -> {
                if (result.skin() == null) {
                    drawAvatar(head, new Image(texture(profile).toExternalForm()));
                } else {
                    var image = new Image(new ByteArrayInputStream(result.skin()));
                    if (image.isError()) {
                        notifications.post("服务器返回的皮肤无法读取。", Notifications.Kind.ERROR);
                        return;
                    }
                    drawAvatar(head, image);
                }
                appearance.set(result);
                save.setDisable(false);
            }, () -> {
                refresh.setDisable(false);
                save.setDisable(appearance.get() == null);
            }, "刷新皮肤失败");
        };
        refresh.setOnAction(event -> reload.run());
        var content = profileBodyParts(head, profile.name(), profileType(profile), skin, info);
        if (!loggedIn) {
            var signIn = button("登录", () -> transition.show(thirdPartyForm(profile)));
            var actions = new HBox(signIn);
            actions.setAlignment(Pos.CENTER);
            VBox.setMargin(actions, new Insets(8, 0, 0, 0));
            content.controls().getChildren().add(actions);
        }
        reload.run();
        return profilePage(content, skin, info);
    }

    private void openManagement(URI api, boolean wardrobe) {
        background(() -> yggdrasil.managementPage(api, wardrobe), openPage, () -> {}, "无法打开验证服务器页面");
    }

    private <T> void background(Callable<T> operation, Consumer<T> complete, Runnable ready, String failure) {
        var task = new Task<T>() {
            @Override protected T call() throws Exception { return operation.call(); }
        };
        task.setOnSucceeded(event -> {
            ready.run();
            complete.accept(task.getValue());
        });
        task.setOnFailed(event -> {
            ready.run();
            notifications.post(failure + "：" + VanillaDownloadPage.message(task.getException()), Notifications.Kind.ERROR);
        });
        Thread.startVirtualThread(task);
    }

    private Node thirdPartyForm(PlayerProfile existing) {
        return thirdPartyForm(existing, "", "", "");
    }

    void createServerProfile(String address, String title, String register) {
        transition.show(thirdPartyForm(null, address, title, register));
    }

    private Node thirdPartyForm(PlayerProfile existing, String address, String title, String register) {
        var server = new TextField(existing == null ? address : existing.server());
        server.setPromptText("https://");
        server.setEditable(existing == null);
        var username = new TextField(existing == null ? "" : existing.loginName());
        var password = new PasswordField();
        for (var field : new TextField[]{server, username, password}) {
            field.getStyleClass().add("account-input");
        }
        var submit = button("登录", () -> {});
        submit.getStyleClass().add("accent-button");
        var back = button("返回", this::show);
        submit.setOnAction(event -> {
            java.net.URI api;
            try {
                api = Yggdrasil.server(server.getText());
            } catch (IllegalArgumentException error) {
                notifications.post("请输入完整的 HTTPS 验证服务器 API 地址", Notifications.Kind.ERROR);
                return;
            }
            String user = username.getText().strip();
            String secret = password.getText();
            if (user.isBlank() || secret.isEmpty()) {
                notifications.post("请输入账号和密码。", Notifications.Kind.ERROR);
                return;
            }
            password.clear();
            authenticate(submit, back, () -> yggdrasil.login(api, user, secret), logged -> {
                if (logged.selected() != null) {
                    acceptThirdParty(logged, existing, user);
                    return;
                }
                if (logged.characters().isEmpty()) {
                    notifications.post("此账号没有可用的 Minecraft 角色。", Notifications.Kind.ERROR);
                    return;
                }
                var available = logged.characters();
                if (existing != null) available = available.stream()
                        .filter(role -> role.id().equalsIgnoreCase(existing.uuid())).toList();
                if (available.isEmpty()) {
                    notifications.post("该账号没有此档案对应的角色。", Notifications.Kind.ERROR);
                    return;
                }
                PclDialogs.choose(transition.host(), "选择角色", available.getFirst(), available).ifPresent(role -> authenticate(submit, back,
                        () -> yggdrasil.choose(logged, role), result -> acceptThirdParty(result, existing, user)));
            });
        });
        password.setOnAction(event -> submit.fire());
        var actions = new HBox(10, back, submit);
        actions.setAlignment(Pos.CENTER);
        var form = new VBox(10, field("服务器", server), field("账号", username), field("密码", password), actions);
        form.setAlignment(Pos.CENTER_LEFT);
        if (!title.isBlank()) form.getChildren().addFirst(label(title, "card-title"));
        try {
            var link = URI.create(register);
            if ("https".equalsIgnoreCase(link.getScheme()) && link.getHost() != null && link.getUserInfo() == null) {
                var signup = new Hyperlink("注册账号");
                signup.setOnAction(event -> openPage.accept(link));
                form.getChildren().add(signup);
            }
        } catch (IllegalArgumentException ignored) {
            // The registration page is optional.
        }
        return form;
    }

    private void authenticate(Button submit, Button back, Callable<Yggdrasil.Session> operation,
                              Consumer<Yggdrasil.Session> complete) {
        submit.setDisable(true);
        back.setDisable(true);
        background(operation, complete, () -> {
            submit.setDisable(false);
            back.setDisable(false);
        }, "第三方登录失败");
    }

    private void acceptThirdParty(Yggdrasil.Session logged, PlayerProfile existing, String loginName) {
        var role = logged.selected();
        if (existing != null && !existing.uuid().equalsIgnoreCase(role.id())) {
            notifications.post("登录角色与现有档案不符。", Notifications.Kind.ERROR);
            return;
        }
        var prior = existing == null ? profiles.profiles().stream()
                .filter(profile -> profile.server().equals(logged.server().toString())
                        && profile.uuid().equalsIgnoreCase(role.id())).findFirst().orElse(null) : existing;
        var profile = new PlayerProfile(prior == null ? UUID.randomUUID() : prior.id(),
                role.name(), role.id(), logged.server().toString(), false, loginName);
        change(() -> {
            profiles.putAndSelect(profile);
            session(profile, logged);
            notifications.post("已登录 " + role.name(), Notifications.Kind.SUCCESS);
        });
    }

    private Node offlineForm() {
        var name = new TextField();
        name.getStyleClass().add("account-input");
        name.setAccessibleText("玩家 ID");
        name.setPromptText("3 - 16 位英文字母、数字或下划线");
        var uuid = new TextField();
        uuid.getStyleClass().add("account-input");
        uuid.setAccessibleText("UUID");
        uuid.setPromptText("32 位十六进制字符串");
        var uuidRow = field("UUID", uuid);
        var group = new ToggleGroup();
        var choices = new HBox(11);
        for (var mode : UuidMode.values()) {
            var radio = new RadioButton(mode.toString());
            radio.setToggleGroup(group);
            radio.setUserData(mode);
            choices.getChildren().add(radio);
            radio.setSelected(mode == UuidMode.STANDARD);
        }
        uuidRow.visibleProperty().bind(javafx.beans.binding.Bindings.createBooleanBinding(
                () -> group.getSelectedToggle() != null && group.getSelectedToggle().getUserData() == UuidMode.CUSTOM,
                group.selectedToggleProperty()));
        uuidRow.managedProperty().bind(uuidRow.visibleProperty());
        Runnable save = () -> {
            String username = name.getText().strip();
            if (!GameLaunch.validName(username)) {
                notifications.post("请填写 1–16 个字符的玩家 ID，且不要包含英文引号。", Notifications.Kind.ERROR);
                return;
            }
            if (!username.matches("[A-Za-z0-9_]{3,16}") && !confirm("玩家 ID 不符合规范",
                    "这个玩家 ID 可能导致部分游戏版本无法启动。是否继续新建档案？")) {
                return;
            }
            var mode = (UuidMode) group.getSelectedToggle().getUserData();
            String id = uuidFor(mode, username, uuid.getText());
            if (id == null) {
                return;
            }
            change(() -> {
                profiles.put(new PlayerProfile(UUID.randomUUID(), username, id));
                notifications.post("档案新建成功！", Notifications.Kind.SUCCESS);
            });
        };
        var create = button("新建", save);
        create.getStyleClass().add("accent-button");
        name.setOnAction(event -> save.run());
        var actions = new HBox(10, button("返回", this::show), create);
        actions.setAlignment(Pos.CENTER);
        var form = new VBox(10, field("玩家 ID", name), label("UUID 标准", "card-text"), choices, uuidRow, actions);
        form.setAlignment(Pos.CENTER_LEFT);
        return form;
    }

    private Node profileView(PlayerProfile profile) {
        var skin = new ContextMenu(
                item("更改皮肤", () -> unavailable("离线档案不支持更改在线皮肤。")),
                item("保存皮肤", () -> saveSkin(profile)),
                item("刷新皮肤", this::show),
                item("更改披风", () -> unavailable("离线档案不支持更改披风。")));
        var info = new ContextMenu(item("修改密码", () -> unavailable("离线档案没有密码。")),
                item("修改玩家 ID", () -> editName(profile)));
        var content = profileBodyParts(avatar(profile, 64), profile.name(), profileType(profile), skin, info);
        return profilePage(content, skin, info);
    }

    private record ProfileBody(VBox identity, VBox controls, HBox actions) {
    }

    private ProfileBody profileBodyParts(Canvas avatar, String name, String type, ContextMenu skin, ContextMenu info) {
        var skinButton = menuButton("皮肤与披风", "ce-profile-skin", 14 * 1.08, skin);
        var infoButton = menuButton("修改信息", "ce-profile-edit", 14 * 1.1, info);
        var select = profileAction("选择档案", "ce-profile-select", 14 * 1.15,
                () -> change(() -> profiles.select(null)));
        var actions = new HBox(9, skinButton, infoButton, select);
        actions.setAlignment(Pos.CENTER);
        actions.setMaxWidth(Region.USE_PREF_SIZE);
        actions.getStyleClass().add("profile-actions");
        CardHover.installOutline(actions);
        HBox.setMargin(skinButton, new Insets(0.5, 0, 0, 0));
        var nameLabel = label(name, "profile-name");
        nameLabel.setWrapText(false);
        nameLabel.setTextOverrun(javafx.scene.control.OverrunStyle.ELLIPSIS);
        nameLabel.setMaxWidth(232);
        nameLabel.setId("profileIdentityName");
        var typeLabel = label(type, "help-row-description");
        typeLabel.setWrapText(false);
        typeLabel.setTextOverrun(javafx.scene.control.OverrunStyle.ELLIPSIS);
        typeLabel.setMaxWidth(232);
        avatar.setEffect(new javafx.scene.effect.DropShadow(10, javafx.scene.paint.Color.rgb(29, 89, 165, .2)));
        avatar.setId("profileIdentityAvatar");
        var body = new VBox(avatar, nameLabel, typeLabel);
        body.setAlignment(Pos.TOP_CENTER);
        body.setFillWidth(false);
        body.setMaxWidth(Region.USE_PREF_SIZE);
        body.setId("profileIdentity");
        VBox.setMargin(avatar, new Insets(0, 0, 10, 0));
        VBox.setMargin(nameLabel, new Insets(0, 8, 0, 8));
        VBox.setMargin(typeLabel, new Insets(4, 8, 0, 8));
        var controls = new VBox(actions);
        controls.setAlignment(Pos.TOP_CENTER);
        controls.setId("profileIdentityControls");
        return new ProfileBody(body, controls, actions);
    }

    private Node profilePage(ProfileBody content, ContextMenu skin, ContextMenu info) {
        var page = new StackPane(content.identity(), content.controls()) {
            @Override protected void layoutChildren() {
                var identity = content.identity();
                var controls = content.controls();
                double width = getWidth(), height = getHeight();
                double identityWidth = Math.min(width, identity.prefWidth(-1));
                double identityHeight = identity.prefHeight(identityWidth);
                double controlsWidth = Math.min(width, controls.prefWidth(-1));
                double controlsHeight = controls.prefHeight(controlsWidth);
                double gap = 13;
                double y = Math.clamp((height - identityHeight) / 2, 0,
                        Math.max(0, height - identityHeight - controlsHeight - gap));
                identity.resizeRelocate((width - identityWidth) / 2, y, identityWidth, identityHeight);
                controls.resizeRelocate((width - controlsWidth) / 2, y + identityHeight + gap, controlsWidth, controlsHeight);
            }
        };
        page.setId("profileIdentityArea");
        page.setPickOnBounds(true);
        page.hoverProperty().addListener((observable, old, hovered) -> fadeActions(page, content.actions(), skin, info));
        content.actions().focusWithinProperty()
                .addListener((observable, old, focused) -> fadeActions(page, content.actions(), skin, info));
        skin.setOnHidden(event -> fadeActions(page, content.actions(), skin, info));
        info.setOnHidden(event -> fadeActions(page, content.actions(), skin, info));
        content.actions().setOpacity(0);
        content.actions().setMouseTransparent(true);
        return page;
    }

    private javafx.animation.Timeline actionFade;

    private void fadeActions(Node hoverArea, HBox actions, ContextMenu skin, ContextMenu info) {
        if (actionFade != null) {
            actionFade.stop();
        }
        double end = hoverArea.isHover() || actions.isFocusWithin() || skin.isShowing() || info.isShowing() ? 1 : 0;
        actions.setMouseTransparent(end == 0);
        actionFade = UiMotion.track(actions.opacityProperty(), end, 0, 120, javafx.animation.Interpolator.LINEAR);
        actionFade.play();
    }

    private static Button menuButton(String name, String icon, double size, ContextMenu menu) {
        var control = profileAction(name, icon, size, () -> {});
        control.setContextMenu(menu);
        control.setOnAction(event -> menu.show(control, javafx.geometry.Side.BOTTOM, 10, 18));
        return control;
    }

    private static Button profileAction(String name, String icon, double size, Runnable action) {
        var button = TaskMonitor.iconButton(name, icon, size, action);
        var tooltip = button.getTooltip();
        tooltip.setShowDelay(javafx.util.Duration.millis(50));
        tooltip.setOnShown(event -> {
            var bounds = button.localToScreen(button.getBoundsInLocal());
            if (bounds != null) {
                tooltip.setX(bounds.getCenterX() + 1 - tooltip.getWidth() / 2);
                tooltip.setY(bounds.getCenterY() + 35);
            }
        });
        return button;
    }

    private void editName(PlayerProfile profile) {
        input("输入新的玩家 ID", profile.name()).ifPresent(name -> {
            if (!name.matches("[A-Za-z0-9_]{3,16}")) {
                notifications.post("玩家 ID 应为 3–16 位英文字母、数字或下划线。", Notifications.Kind.ERROR);
                return;
            }
            if (!name.equals(profile.name())) {
                change(() -> profiles.put(new PlayerProfile(profile.id(), name, PlayerProfile.standardUuid(name))));
            }
        });
    }

    private void editUuid(PlayerProfile profile) {
        PclDialogs.choose(transition.host(), "更改 UUID", UuidMode.STANDARD, List.of(UuidMode.values())).ifPresent(mode -> {
            String custom = mode == UuidMode.CUSTOM ? input("输入新的 UUID", profile.uuid()).orElse(null) : "";
            if (custom != null) {
                String id = uuidFor(mode, profile.name(), custom);
                if (id != null) {
                    change(() -> profiles.put(new PlayerProfile(profile.id(), profile.name(), id)));
                }
            }
        });
    }

    private String uuidFor(UuidMode mode, String name, String custom) {
        String id = switch (mode) {
            case STANDARD -> PlayerProfile.standardUuid(name);
            case LEGACY -> GameLaunch.offlineUuid(name);
            case CUSTOM -> custom.strip().replace("-", "");
        };
        if (id.matches("[a-fA-F0-9]{32}")) {
            return id;
        }
        notifications.post("UUID 应为 32 位十六进制字符串。", Notifications.Kind.ERROR);
        return null;
    }

    private java.util.Optional<String> input(String title, String value) {
        return PclDialogs.input(transition.host(), title, "", value, text -> true).map(String::strip);
    }

    private void delete(PlayerProfile profile) {
        if (confirm("删除档案确认", "确定删除档案 " + profile.name() + "？此操作无法撤销。")) {
            change(() -> {
                profiles.delete(profile);
                sessions.remove(profile.id());
                microsoftSessions.remove(profile.id());
                microsoftHeads.remove(profile.id());
                if (profile.microsoft()) removeMicrosoftToken(profile);
                if (profile.thirdParty()) removeThirdPartyToken(profile);
            });
        }
    }

    private boolean confirm(String title, String message) {
        return PclDialogs.confirm(transition.host(), title, message);
    }

    private void change(Change change) {
        try {
            change.save();
            show();
        } catch (IOException failure) {
            notifications.post("无法保存档案：" + VanillaDownloadPage.message(failure), Notifications.Kind.ERROR);
        }
    }

    private void unavailable(String message) {
        notifications.post(message, Notifications.Kind.INFO);
    }

    private static HBox field(String title, TextField input) {
        var caption = label(title, "card-text");
        caption.setMinWidth(50);
        HBox.setHgrow(input, Priority.ALWAYS);
        var row = new HBox(caption, input);
        row.setAlignment(Pos.CENTER_LEFT);
        return row;
    }

    private static MenuItem item(String title, Runnable action) {
        var item = new MenuItem(title);
        item.setOnAction(event -> action.run());
        return item;
    }

    private static java.net.URL texture(PlayerProfile profile) {
        return AccountPane.class.getResource("skins/" + profile.skinVariant() + ".png");
    }

    private static Canvas avatar(PlayerProfile profile, double size) {
        var canvas = new Canvas(size, size);
        drawAvatar(canvas, new Image(texture(profile).toExternalForm()));
        return canvas;
    }

    private static void drawAvatar(Canvas canvas, Image skin) {
        double size = canvas.getWidth();
        double scale = skin.getWidth() / 64;
        var graphics = canvas.getGraphicsContext2D();
        graphics.clearRect(0, 0, size, size);
        graphics.setImageSmoothing(false);
        graphics.drawImage(skin, 8 * scale, 8 * scale, 8 * scale, 8 * scale,
                size / 8, size / 8, size * 3 / 4, size * 3 / 4);
        graphics.drawImage(skin, 40 * scale, 8 * scale, 8 * scale, 8 * scale,
                size / 16, size / 16, size * 7 / 8, size * 7 / 8);
    }

    private static void drawProfileListHead(Canvas canvas, Image skin) {
        double width = canvas.getWidth(), height = canvas.getHeight();
        double scale = skin.getWidth() / 64;
        var graphics = canvas.getGraphicsContext2D();
        graphics.clearRect(0, 0, width, height);
        graphics.setImageSmoothing(false);
        graphics.drawImage(skin, 8 * scale, 8 * scale, 8 * scale, 8 * scale,
                width / 14, height / 14, width * 6 / 7, height * 6 / 7);

        // PCL-CE skips the hat layer on old skins whose unused UV area is a matching opaque color.
        var pixels = skin.getPixelReader();
        int hair = pixels.getArgb((int) (41 * scale), (int) (9 * scale));
        int top = pixels.getArgb(1, 1);
        int bottom = pixels.getArgb((int) skin.getWidth() - 1, (int) skin.getHeight() - 1);
        int middle = pixels.getArgb((int) skin.getWidth() - 2, (int) Math.round(skin.getHeight() / 2 - 2));
        if ((top >>> 24) == 0 || (bottom >>> 24) == 0 || (middle >>> 24) == 0
                || (top != hair && bottom != hair && middle != hair)) {
            graphics.drawImage(skin, 40 * scale, 8 * scale, 8 * scale, 8 * scale, 0, 0, width, height);
        }
    }

    private void saveSkin(PlayerProfile profile) {
        saveSkin(profile.skinVariant() + ".png", () -> texture(profile).openStream());
    }

    @FunctionalInterface private interface SkinSource {
        java.io.InputStream open() throws IOException;
    }

    private void saveSkin(String fileName, SkinSource source) {
        var picker = new FileChooser();
        picker.setTitle("保存皮肤");
        picker.setInitialFileName(fileName.replaceAll("[<>:\"/\\\\|?*]", "_"));
        picker.getExtensionFilters().add(new FileChooser.ExtensionFilter("PNG 图片", "*.png"));
        var output = picker.showSaveDialog(transition.host().getScene().getWindow());
        if (output == null) {
            return;
        }
        try (var stream = source.open()) {
            Files.copy(stream, output.toPath(), StandardCopyOption.REPLACE_EXISTING);
            notifications.post("皮肤已保存", Notifications.Kind.SUCCESS);
        } catch (IOException failure) {
            notifications.post("保存皮肤失败：" + VanillaDownloadPage.message(failure), Notifications.Kind.ERROR);
        }
    }
}
