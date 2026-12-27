package io.pclnt.ui;

import io.pclnt.minecraft.CommunityResources;
import io.pclnt.minecraft.GameCrashReport;
import io.pclnt.minecraft.GameCrashWatch;
import io.pclnt.minecraft.GameCrashWatch.State;
import io.pclnt.minecraft.GameLaunch;
import io.pclnt.minecraft.GameWindowDetection;
import io.pclnt.minecraft.VanillaInstaller;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.net.http.HttpClient;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import javafx.application.HostServices;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.beans.binding.Bindings;
import javafx.fxml.FXML;
import javafx.concurrent.Task;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.ToggleGroup;
import javafx.scene.image.ImageView;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;

public final class LauncherController {
    @FXML private BorderPane frame;
    @FXML private StackPane titleBar;
    private DetailTitle detailTitle;
    @FXML private HBox titleNavigation;
    @FXML private Label brand;
    @FXML private StackPane pageHost;
    @FXML private BorderPane launchPane;
    @FXML private BorderPane launchSidebar;
    @FXML private StackPane loginHost;
    @FXML private ToggleGroup navigation;
    @FXML private ToggleButton launchTab;
    @FXML private ToggleButton downloadTab;
    @FXML private ToggleButton multiplayerTab;
    @FXML private ToggleButton serverTab;
    @FXML private ToggleButton toolsTab;
    @FXML private ToggleButton settingsTab;
    @FXML private ToggleButton moreTab;

    @FXML private Button notificationButton;
    @FXML private Button minimizeButton;
    @FXML private Button closeButton;
    @FXML private Button playButton;
    @FXML private Button versionSettingsButton;
    @FXML private Label versionCaption;
    @FXML private HBox versionButtons;

    private enum Page { LAUNCH, DOWNLOAD, TASKS, MULTIPLAYER, SERVER, SERVER_CREATE, SERVER_DETAIL, TOOLS, SETTINGS, MORE, HELP_DETAIL, INSTANCES, INSTANCE_SETTINGS }

    private ViewTransition pages;
    private WindowChrome window;
    private HostServices links;
    private Page page;
    private final SimpleBooleanProperty darkTheme = new SimpleBooleanProperty();
    private final SimpleBooleanProperty taskPageOpen = new SimpleBooleanProperty();
    private ThemeMode themeMode;
    private Runnable openJavaDownloads;
    private final java.util.EnumMap<CommunityResources.Kind, ToggleButton> resourceTabs =
            new java.util.EnumMap<>(CommunityResources.Kind.class);
    private final java.util.EnumMap<CommunityResources.Kind, CommunityResourcePage> resourcePages =
            new java.util.EnumMap<>(CommunityResources.Kind.class);
    private Node downloadsView;
    private final AppearanceOptions appearanceOptions = new AppearanceOptions();
    private WindowAppearance appearance;
    private CustomHome customHome;
    private Node settingsView;
    private SettingsPage settingsPage;
    private MultiplayerPage multiplayer;
    private LocalServerPage localServers;
    private BackgroundMusic music;
    private Node moreView;
    private ToolboxPage toolbox;
    private Notifications notifications;
    private VanillaInstaller vanillaInstaller;
    private VanillaDownloadPage vanillaDownloads;
    private CommunityResources communityResources;
    private GameLaunch gameLaunch;
    private HttpClient minecraftClient;
    private ResourceFavorites resourceFavorites;
    private AccountPane accounts;
    private VanillaInstaller.Instance selectedInstance;
    private final SimpleBooleanProperty gameProcessActive = new SimpleBooleanProperty();
    private LaunchAttempt pendingLaunch;
    private final List<LaunchAttempt> runningGames = new ArrayList<>();
    private int hiddenLaunchVisibility;
    private boolean gameInterrupted;
    private boolean closingGames;
    private boolean repairing;
    private boolean writingResource;
    private int communityTransfers;
    private ModpackImport modpacks;
    private TaskMonitor tasks;
    private BedrockSession bedrockSession;

    @FXML
    private void initialize() {
        pages = new ViewTransition(pageHost, ViewTransition.Type.MAIN);
        installArtwork();
        themeMode = new ThemeMode(appearanceOptions, frame, darkTheme);
        UiMotion.installTitleButtons(titleNavigation, themeMode.titleAccentProperty());
        notifications = new Notifications(frame, notificationButton);
        multiplayer = new MultiplayerPage(frame, appearanceOptions, notifications);
        music = new BackgroundMusic(appearanceOptions, notifications);
        tasks = new TaskMonitor(appearanceOptions);
        updateDownloadRate();
        appearanceOptions.downloadSpeedLimit.addListener((obs, old, next) -> updateDownloadRate());
        bedrockSession = new BedrockSession(notifications, tasks);
        minecraftClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(12))
                .followRedirects(HttpClient.Redirect.NORMAL).build();
        communityResources = new CommunityResources(minecraftClient,
                System.getenv().getOrDefault("PCLNT_CURSEFORGE_API_KEY", ""), appearanceOptions::downloadPreferences);
        resourceFavorites = new ResourceFavorites(appearanceOptions.directory, notifications);
        bindGameFolder(appearanceOptions.gameFolders.active());
        appearance = new WindowAppearance(appearanceOptions, brand, titleNavigation, frame, pageHost, notifications);
        var profiles = new PlayerProfiles(appearanceOptions.directory, appearanceOptions.offlineNames.get(), notifications);
        accounts = new AccountPane(new ViewTransition(loginHost, ViewTransition.Type.LOGIN), profiles, appearanceOptions, notifications,
                this::updateLaunchButtons, address -> links.showDocument(address.toASCIIString()), this::gamesInProgress,
                new io.pclnt.minecraft.OfficialSkin(minecraftClient));
        accounts.show();
        UiMotion.installButtons(frame, darkTheme);
        UiMotion.installButtons(launchPane, darkTheme);
        UiMotion.installPress(playButton);
        UiMotion.installPress(versionSettingsButton);
        restoreInstance();
        showLaunch();
        appearanceOptions.releaseNotice.addListener((obs, old, enabled) -> { if (enabled) checkCatalogUpdates(); });
        appearanceOptions.snapshotNotice.addListener((obs, old, enabled) -> { if (enabled) checkCatalogUpdates(); });
        checkCatalogUpdates();
    }

    private void updateDownloadRate() {
        io.pclnt.minecraft.TaskIo.setDownloadSpeedLimit(
                Math.round(AppearanceOptions.downloadLimitMib(appearanceOptions.downloadSpeedLimit.get()) * 1048576));
    }

    private static final java.util.regex.Pattern MODRINTH_CLIPBOARD = java.util.regex.Pattern.compile(
            "(?i)^https://(?:www\\.)?modrinth\\.com/(mod|modpack|datapack|resourcepack|shader)/([a-z0-9_-]{1,64})(?:[/?#][^\\s]*)?$");
    private static final java.util.regex.Pattern CURSEFORGE_CLIPBOARD = java.util.regex.Pattern.compile(
            "(?i)^https://(?:www\\.)?curseforge\\.com/minecraft/(mc-mods|modpacks|data-packs|texture-packs|shaders|worlds)/([a-z0-9_-]{1,64})(?:[/?#][^\\s]*)?$");
    private String lastClipboardResource;

    private void checkResourceClipboard() {
        if (!appearanceOptions.resourceClipboard.get()) return;
        var clipboard = javafx.scene.input.Clipboard.getSystemClipboard();
        String value = clipboard.getString();
        if (value == null || value.length() > 2048) return;
        var match = MODRINTH_CLIPBOARD.matcher(value.strip());
        var source = CommunityResources.Source.MODRINTH;
        if (!match.matches()) {
            match = CURSEFORGE_CLIPBOARD.matcher(value.strip());
            if (!match.matches()) return;
            source = CommunityResources.Source.CURSEFORGE;
        }
        String type = match.group(1).toLowerCase(java.util.Locale.ROOT);
        String slug = match.group(2);
        String key = source + "/" + type + "/" + slug;
        if (key.equals(lastClipboardResource)) return;
        lastClipboardResource = key;
        var provider = source;
        var open = new javafx.scene.control.ButtonType("打开资源");
        PclDialogs.openMessage(frame, "检测到社区资源链接", "是否打开 " + provider + " 上的 " + slug + "？",
                false, answer -> { if (answer == open) openLinkedResource(provider, type, slug); },
                open, javafx.scene.control.ButtonType.CANCEL);
    }

    private void openLinkedResource(CommunityResources.Source provider, String type, String slug) {
        var task = new Task<CommunityResources.CatalogProject>() {
            @Override protected CommunityResources.CatalogProject call() throws Exception {
                return communityResources.findLinkedProject(provider, type, slug);
            }
        };
        task.setOnSucceeded(event -> {
            var linked = task.getValue();
            openResourceDownloads(linked.kind());
            var page = resourcePages.get(linked.kind());
            page.showFavorite(new ResourceFavorites.Entry(linked.kind(), linked.project(), ""), page::showSearch);
        });
        task.setOnFailed(event -> notifications.post("无法打开社区资源：" + VanillaDownloadPage.message(task.getException()),
                Notifications.Kind.ERROR));
        Thread.startVirtualThread(task);
    }

    private boolean checkingCatalogUpdates;

    private void checkCatalogUpdates() {
        if (checkingCatalogUpdates || !appearanceOptions.releaseNotice.get() && !appearanceOptions.snapshotNotice.get()) return;
        checkingCatalogUpdates = true;
        var task = new Task<io.pclnt.minecraft.VanillaCatalog>() {
            @Override protected io.pclnt.minecraft.VanillaCatalog call() throws Exception {
                return io.pclnt.minecraft.VanillaCatalog.load(minecraftClient, appearanceOptions.downloadPreferences());
            }
        };
        task.setOnSucceeded(event -> {
            checkingCatalogUpdates = false;
            var catalog = task.getValue();
            if (appearanceOptions.releaseNotice.get()) catalogNotice(false, catalog.latestRelease());
            if (appearanceOptions.snapshotNotice.get() && !catalog.latestRelease().equals(catalog.latestSnapshot())) {
                catalogNotice(true, catalog.latestSnapshot());
            }
        });
        task.setOnFailed(event -> checkingCatalogUpdates = false);
        Thread.startVirtualThread(task);
    }

    private void catalogNotice(boolean snapshot, String version) {
        String previous = appearanceOptions.seenCatalogVersion(snapshot);
        if (previous.equals(version)) return;
        appearanceOptions.seenCatalogVersion(snapshot, version);
        if (!previous.isBlank()) notifications.post("Minecraft " + (snapshot ? "测试版" : "正式版") + "已更新为 " + version,
                Notifications.Kind.INFO);
    }

    private void bindGameFolder(Path folder) {
        vanillaInstaller = new VanillaInstaller(minecraftClient, folder, appearanceOptions::downloadPreferences,
                text -> notifications.post(text, Notifications.Kind.INFO),
                text -> javafx.application.Platform.runLater(() ->
                        PclDialogs.message(frame, "需要手动安装 Java", text, false)));
        vanillaDownloads = new VanillaDownloadPage(minecraftClient, vanillaInstaller, appearanceOptions, notifications, this::selectInstance,
                () -> repairing || writingResource, tasks, this::showInstances, communityResources);
        modpacks = new ModpackImport(frame, new io.pclnt.minecraft.ModpackInstaller(minecraftClient, vanillaInstaller, communityResources),
                communityResources, notifications, this::instanceBusy, this::setWritingResource, instance -> {
                    appearanceOptions.initializeIsolation(instance.id(), true);
                    if (appearanceOptions.selectNewInstance.get()) chooseInstance(instance);
                }, tasks);
        gameLaunch = new GameLaunch(vanillaInstaller);
        downloadsView = null;
        resourceTabs.clear();
        resourcePages.clear();
        openJavaDownloads = null;
    }

    private VanillaInstaller.Instance activateGameFolder(Path folder) {
        if (!vanillaInstaller.root().equals(folder)) {
            appearanceOptions.gameFolders.select(folder);
            bindGameFolder(folder);
        }
        restoreInstance();
        return selectedInstance;
    }

    private void installArtwork() {
        PclArtwork.setBrand(brand);
        PclArtwork.setIcon(launchTab, "play", 14.4);
        PclArtwork.setIcon(downloadTab, "download", 14.4);
        PclArtwork.setIcon(multiplayerTab, "wifi", 16.8);
        PclArtwork.setGlobeIcon(serverTab);
        PclArtwork.setIcon(toolsTab, "toolbox", 15.5);
        PclArtwork.setIcon(settingsTab, "settings", 17.6);
        PclArtwork.setIcon(moreTab, "more", 14.9);
        PclArtwork.setIcon(minimizeButton, "lucide/minus", 18, 18);
        PclArtwork.setIcon(closeButton, "lucide/x", 18, 18);
        minimizeButton.setTextFill(javafx.scene.paint.Color.WHITE);
        closeButton.setTextFill(javafx.scene.paint.Color.WHITE);
        UiMotion.installIconPress(minimizeButton);
        UiMotion.installIconPress(closeButton);
        UiMotion.installIconPress(notificationButton);
    }

    public void showWindow(Stage stage, HostServices links) {
        this.links = links;
        stage.focusedProperty().addListener((obs, old, focused) -> {
            if (focused) {
                if (multiplayerTab.isVisible() && multiplayer != null && multiplayer.checkClipboard(this::showMultiplayer)) return;
                checkResourceClipboard();
            }
        });
        detailTitle = new DetailTitle(titleBar, brand, titleNavigation);
        // Existing automatic jobs must run even when the user stays on the launch page.
        if(java.nio.file.Files.isDirectory(appearanceOptions.directory.resolve("server-details")) ||
                java.nio.file.Files.isRegularFile(appearanceOptions.directory.resolve("server-settings.properties"))){
            javafx.application.Platform.runLater(()->{
                if(localServers!=null || !stage.isShowing())return;
                try{localServers=createLocalServers();}
                catch(IOException e){notifications.post("加载服务器定时任务失败："+e.getMessage(),Notifications.Kind.ERROR);}
            });
        }
        themeMode.watch(stage);
        appearance.watch(stage);
        bedrockSession.watch(stage);
        var homeHelp = new HelpPage(links, this::showHelpDetail, this::showLaunch);
        customHome = new CustomHome(appearanceOptions, launchPane, links, homeHelp::homeRow);
        var root = (StackPane) stage.getScene().getRoot();
        var floating = tasks.floating(this::showTasks, taskPageOpen);
        var canReturnToTop = new javafx.beans.property.SimpleBooleanProperty();
        var activeScroll = new javafx.beans.property.SimpleObjectProperty<SpringScrollPane>();
        var returnToTop = new FloatingDiscButton("returnToTopFloat", "返回顶部", "pcl2.FormMain.BtnExtraBack",
                canReturnToTop, () -> {
                    var pane = activeScroll.get();
                    if (pane != null) pane.scrollHome();
                });
        var clearScroll = new javafx.beans.value.ChangeListener<javafx.scene.Scene>() {
            @Override public void changed(javafx.beans.value.ObservableValue<? extends javafx.scene.Scene> observable,
                                          javafx.scene.Scene old, javafx.scene.Scene scene) {
                if (scene != null) return;
                observable.removeListener(this);
                activeScroll.set(null);
                canReturnToTop.set(false);
            }
        };
        Runnable updateReturnToTop = () -> {
            var pane = activeScroll.get();
            canReturnToTop.set(pane != null
                    && pane.verticalOffset() > frame.getHeight() + (canReturnToTop.get() ? 0 : 700));
        };
        frame.heightProperty().addListener(ignored -> updateReturnToTop.run());
        frame.addEventHandler(SpringScrollPane.POSITION_CHANGED, event -> {
            if (!(event.getTarget() instanceof SpringScrollPane pane)
                    || pane.getViewportBounds().getWidth() < 320
                    || !pane.getStyleClass().contains("section-scroll")) return;
            if (activeScroll.get() != pane) {
                var previous = activeScroll.get();
                if (previous != null) previous.sceneProperty().removeListener(clearScroll);
                activeScroll.set(pane);
                pane.sceneProperty().addListener(clearScroll);
            }
            updateReturnToTop.run();
        });
        var gameClose = new FloatingDiscButton("closeMinecraftFloat", "关闭 Minecraft",
                "pcl2.FormMain.BtnExtraShutdown", gameProcessActive, this::closeMinecraft);
        var floatingColumn = new VBox(returnToTop, floating, gameClose, music.floatingButton());
        floatingColumn.setAlignment(Pos.BOTTOM_RIGHT);
        floatingColumn.setMaxSize(Region.USE_PREF_SIZE, Region.USE_PREF_SIZE);
        floatingColumn.setPickOnBounds(false);
        StackPane.setAlignment(floatingColumn, Pos.BOTTOM_RIGHT);
        StackPane.setMargin(floatingColumn, new javafx.geometry.Insets(0, 15, 15, 0));
        notifications.floatingLayer().getChildren().add(floatingColumn);
        root.opacityProperty().bind(appearanceOptions.windowOpacity.multiply(.001).add(.4));
        stage.addEventHandler(javafx.stage.WindowEvent.WINDOW_HIDDEN, event -> {
            appearanceOptions.flush();
            if (window != null && window.closing()) music.close();
        });
        installVisibility(stage);
        try {
            appearance.refreshPictures(false);
        } catch (java.io.IOException exception) {
            System.getLogger(LauncherController.class.getName())
                    .log(System.Logger.Level.WARNING, "Could not load background pictures", exception);
        }
        customHome.show();
        window = new WindowChrome(stage, frame, titleBar);
        stage.setOnCloseRequest(event -> {
            event.consume();
            close();
        });
        stage.setResizable(!appearanceOptions.lockWindowSize.get());
        appearanceOptions.lockWindowSize.addListener((observable, old, locked) -> stage.setResizable(!locked));
        accounts.refreshStartupAvatar();
        window.open(accounts::startupComplete);
        music.refresh(false);
        if (appearanceOptions.startupLogo.get()) {
            var splash = new ImageView(stage.getIcons().getLast());
            splash.setFitWidth(96);
            splash.setFitHeight(96);
            splash.setMouseTransparent(true);
            splash.getStyleClass().add("startup-logo");
            root.getChildren().add(splash);
            var fade = UiMotion.track(splash.opacityProperty(), 0, 0, 400, javafx.animation.Interpolator.LINEAR);
            fade.setOnFinished(event -> root.getChildren().remove(splash));
            fade.play();
        }
    }

    public void dispose() {
        if (localServers != null) localServers.dispose();
        if (multiplayer != null) multiplayer.stop();
        if (music != null) music.close();
        appearanceOptions.flush();
    }

    private void installVisibility(Stage stage) {
        SettingsPage.bindVisible(downloadTab, appearanceOptions.visible(AppearanceOptions.DOWNLOAD));
        SettingsPage.bindVisible(multiplayerTab, appearanceOptions.visible(AppearanceOptions.LINK));
        SettingsPage.bindVisible(serverTab, appearanceOptions.visible(AppearanceOptions.SERVER));
        SettingsPage.bindVisible(toolsTab, appearanceOptions.visible(AppearanceOptions.TOOLS));
        SettingsPage.bindVisible(settingsTab, appearanceOptions.visible(AppearanceOptions.SETTINGS));
        var moreVisibility = new ArrayList<>(AppearanceOptions.MORE_ROWS.stream().map(appearanceOptions::visible).toList());
        moreVisibility.set(2, moreVisibility.get(2).and(appearanceOptions.visible(AppearanceOptions.TOOLS_BOX)));
        SettingsPage.bindVisible(moreTab, appearanceOptions.visible(AppearanceOptions.MORE)
                .and(moreVisibility.get(0).or(moreVisibility.get(1)).or(moreVisibility.get(2))));
        SettingsPage.bindVisible(notificationButton, appearanceOptions.visible(AppearanceOptions.NOTIFICATION_CENTER));
        notificationButton.visibleProperty().addListener((obs, old, visible) -> {
            if (!visible) notifications.closeDrawer();
        });
        for (var tab : List.of(downloadTab, multiplayerTab, serverTab, toolsTab, settingsTab, moreTab)) {
            tab.visibleProperty().addListener((obs, old, visible) -> {
                if (!visible && tab.isSelected()) javafx.application.Platform.runLater(() -> {
                    if (!tab.isVisible() && tab.isSelected()) showLaunch();
                });
            });
        }
        moreTab.textProperty().bind(Bindings.createStringBinding(() -> {
            if (moreVisibility.stream().filter(javafx.beans.value.ObservableBooleanValue::get).count() != 1) {
                return "更多";
            }
            if (moreVisibility.get(0).get()) {
                return "帮助";
            }
            return moreVisibility.get(1).get() ? "关于" : "百宝箱";
        }, moreVisibility.toArray(javafx.beans.Observable[]::new)));
        SettingsPage.bindVisible(versionButtons, appearanceOptions.visible(AppearanceOptions.VERSION));
        titleNavigation.visibleProperty().bind(downloadTab.visibleProperty().or(multiplayerTab.visibleProperty())
                .or(settingsTab.visibleProperty()).or(moreTab.visibleProperty()).or(serverTab.visibleProperty())
                .or(toolsTab.visibleProperty()).and(detailTitle.mainNavigationVisibleProperty()));
        stage.getScene().addEventFilter(KeyEvent.KEY_PRESSED, event -> {
            if (event.getCode() == KeyCode.F11 && page == Page.INSTANCES) {
                var hidden = appearanceOptions.showHiddenInstances;
                hidden.set(!hidden.get());
                notifications.post(hidden.get() ? "已显示隐藏的实例" : "已隐藏标记为隐藏的实例", Notifications.Kind.INFO);
                event.consume();
            }
            if (event.getCode() == KeyCode.F12) {
                appearanceOptions.forceShow.set(!appearanceOptions.forceShow.get());
                notifications.post(appearanceOptions.forceShow.get() ? "功能隐藏设置已暂时关闭！" : "功能隐藏设置已重新开启！",
                        Notifications.Kind.INFO);
                event.consume();
            }
        });
    }

    @FXML
    private void showLaunch() {
        if (customHome != null) {
            customHome.show();
        }
        select(Page.LAUNCH, launchTab, launchPane);
    }

    @FXML
    private void showDownloads() {
        if (page == Page.DOWNLOAD) {
            navigation.selectToggle(downloadTab);
            return;
        }
        if (downloadsView == null) {
            var details = new ViewTransition(new StackPane(), ViewTransition.Type.CONTENT);
            var group = new ToggleGroup();
            var javaEdition = SidebarItem.page("原版游戏", "download-vanilla", 17, group,
                    () -> {
                        clearDatapackWorld();
                        detailTitle.clear();
                        details.show(vanillaDownloads.view());
                    });
            var bedrockPage = new BedrockDownloadPage(links, bedrockSession);
            var bedrock = SidebarItem.page("基岩版", "toolbox", 16, group, () -> {
                clearDatapackWorld();
                detailTitle.clear();
                details.show(bedrockPage.view());
            });
            var heading = label("社区资源", "download-resource-heading");
            var tabs = new ArrayList<>(List.of(javaEdition, bedrock));
            SettingsPage.bindVisible(javaEdition, appearanceOptions.visible(AppearanceOptions.DOWNLOAD_JAVA));
            SettingsPage.bindVisible(bedrock, appearanceOptions.visible(AppearanceOptions.DOWNLOAD_BEDROCK));
            var navigation = sidebar(javaEdition, bedrock, heading);
            navigation.getStyleClass().add("pcl-sidebar");
            var folderInstaller = vanillaInstaller;
            var folderModpacks = modpacks;
            java.util.function.Consumer<Boolean> transfer = active -> communityTransfers += active ? 1 : -1;
            java.util.function.Function<CommunityResources.Kind, CommunityResourcePage> pageFor = kind ->
                    resourcePages.computeIfAbsent(kind,
                            key -> new CommunityResourcePage(communityResources, notifications, links, key,
                                    folderInstaller, () -> folderInstaller == vanillaInstaller ? selectedInstance : null,
                                    id -> appearanceOptions.isolated(folderInstaller.root(), id),
                                    appearanceOptions.autoInstallModDependencies::get, appearanceOptions.quickDownloadBehavior::get,
                                    folderModpacks::download,
                                    folderModpacks::open, transfer, tasks, detailTitle, resourceFavorites, appearanceOptions));
            for (var kind : CommunityResources.Kind.values()) {
                Runnable open = () -> {
                    clearDatapackWorld();
                    var resources = pageFor.apply(kind);
                    resources.showSearch();
                    details.show(resources.view());
                };
                var item = SidebarItem.page(kind.toString(), "download-" + kind.name().toLowerCase(java.util.Locale.ROOT),
                        17, group, open, "刷新", "help-refresh", 13, () -> {
                            var resource = resourcePages.get(kind);
                            resourceTabs.get(kind).fire();
                            if (resource != null) resource.refresh();
                        });
                navigation.getChildren().add(item);
                SettingsPage.bindVisible(item, appearanceOptions.visible(AppearanceOptions.downloadKey(kind)));
                tabs.add(item);
                resourceTabs.put(kind, item.toggle());
            }
            var favorites = new CommunityFavoritesPage(resourceFavorites, communityResources, pageFor, (entry, returnView) -> {
                var resources = pageFor.apply(entry.kind());
                resources.showFavorite(entry, () -> {
                    detailTitle.clear();
                    details.show(returnView);
                });
                details.show(resources.view());
            }, notifications, tasks, transfer);
            var favoritesLink = SidebarItem.page("收藏夹", "lucide/heart", 17, group, () -> {
                clearDatapackWorld();
                detailTitle.clear();
                details.show(favorites.view());
            }, "刷新", "help-refresh", 13, favorites::refresh);
            navigation.getChildren().add(favoritesLink);
            SettingsPage.bindVisible(favoritesLink, appearanceOptions.visible(AppearanceOptions.DOWNLOAD_FAVORITES));
            tabs.add(favoritesLink);
            var resourceVisibility = tabs.subList(2, tabs.size()).stream().map(Node::visibleProperty).toList();
            SettingsPage.bindVisible(heading, Bindings.createBooleanBinding(
                    () -> resourceVisibility.stream().anyMatch(javafx.beans.value.ObservableBooleanValue::get),
                    resourceVisibility.toArray(javafx.beans.Observable[]::new)));
            openJavaDownloads = javaEdition.toggle()::fire;
            SidebarItem.showVisiblePage(tabs, group, () -> details.show(new Region()));
            downloadsView = section(navigation, details.host());
        }
        select(Page.DOWNLOAD, downloadTab, downloadsView);
    }

    private void showTasks() {
        select(Page.TASKS, toolsTab, tasks.view());
        detailTitle.show("任务管理", this::showTools);
    }

    @FXML
    private void showSettings() {
        if (page == Page.SETTINGS) {
            navigation.selectToggle(settingsTab);
            return;
        }
        if (settingsView == null) {
            settingsPage = new SettingsPage(appearanceOptions, appearance, customHome, links, frame, this::showLaunch,
                    this::showInstanceSettings, () -> selectedInstance, music);
            settingsView = settingsPage.view();
        }
        select(Page.SETTINGS, settingsTab, settingsView);
    }

    private void openGlobalLaunchSettings() {
        showSettings();
        settingsPage.openLaunch();
    }

    @FXML
    private void showMore() {
        if (page == Page.MORE) {
            navigation.selectToggle(moreTab);
            return;
        }
        if (moreView == null || page != Page.HELP_DETAIL) {
            moreView = new MorePage(links, frame, appearanceOptions, notifications, this::showTools,
                    this::showHelpDetail, this::showMore).view();
        }
        select(Page.MORE, moreTab, moreView);
    }

    private void showHelpDetail(HelpPage.Article article) {
        if (page == Page.HELP_DETAIL) {
            UiMotion.installButtons(article.view(), darkTheme);
            pages.show(article.view());
        } else {
            select(Page.HELP_DETAIL, moreTab, article.view());
        }
        detailTitle.show(article.title(), article.back());
    }

    @FXML
    private void showTools() {
        if (toolbox == null) {
            toolbox = new ToolboxPage(appearanceOptions, notifications, frame, tasks, this::showTasks,
                    this::cleanupUnavailableMessage, this::restartAfterCleanup);
        }
        select(Page.TOOLS, toolsTab, toolbox.view());
    }

    @FXML
    private void showMultiplayer() {
        select(Page.MULTIPLAYER, multiplayerTab, multiplayer.view());
    }

    private LocalServerPage createLocalServers() throws IOException {
        var servers = new LocalServerPage(appearanceOptions.directory, notifications, this::showServerDetail,
                communityResources, resourceFavorites);
        servers.onAlert(this::openServerAlert);
        return servers;
    }

    private void openServerAlert(ServerAlerts.Target target) {
        if (window == null || window.closing() || localServers == null) return;
        var stage = (Stage) frame.getScene().getWindow();
        if (!stage.isShowing()) {
            stage.show();
            javafx.application.Platform.setImplicitExit(true);
            hiddenLaunchVisibility = 0;
        }
        stage.setIconified(false);
        stage.toFront();
        stage.requestFocus();
        notifications.closeDrawer();
        localServers.showList();
        var server = localServers.serverForAlert(target.id());
        if (target.destination() == ServerAlerts.Destination.LIST || server == null) {
            showServers();
            return;
        }
        if (page != Page.SERVER_DETAIL || !server.equals(pages.current().getUserData())) showServerDetail(server);
        if (page == Page.SERVER_DETAIL && server.equals(pages.current().getUserData())) {
            ServerAdminPage.reveal(pages.current(), target.destination());
        }
    }

    @FXML
    private void showServers() {
        try {
            if (localServers == null)
                localServers = createLocalServers();
            localServers.onCreate(() -> {
                var page = new ServerCreatePage(localServers, minecraftClient, appearanceOptions.downloadPreferences(),
                        vanillaInstaller, links, tasks, notifications, this::showTasks);
                select(Page.SERVER_CREATE, serverTab, page.view());
                detailTitle.show("创建服务器", this::showServers);
            });
            select(Page.SERVER, serverTab, localServers.view());
        } catch (IOException e) {
            notifications.post("开服页面加载失败：" + VanillaDownloadPage.message(e), Notifications.Kind.ERROR);
        }
    }

    private void showServerDetail(io.pclnt.minecraft.LocalServers.Server server) {
        try {
            java.util.function.Consumer<String> title = name -> detailTitle.show("服务器详情 - " + name, this::showServers);
            var services = new ServerLibraries.Services(links, tasks, communityResources, resourceFavorites,
                    () -> appearanceOptions.isVisible(AppearanceOptions.MOD_UPDATE), (kind, folder, project) -> {
                var previous = pages.current();
                openResourceDownloads(kind);
                var resources = resourcePages.get(kind);
                resources.useServerFolder(folder);
                if (project == null) {
                    resources.searchForInstance(localServers.data(server).metrics.version, server.type());
                } else {
                    resources.showFavorite(new ResourceFavorites.Entry(kind, project, ""), () -> {
                        select(Page.SERVER_DETAIL, serverTab, previous);
                        title.accept(localServers.data(server).name());
                    });
                }
            });
            Node detail = localServers.detail(server,title,services);
            detail.setUserData(server);
            select(Page.SERVER_DETAIL, serverTab, detail);
            title.accept(localServers.data(server).name());
        } catch (IOException e) {
            notifications.post("服务器详情加载失败：" + VanillaDownloadPage.message(e), Notifications.Kind.ERROR);
        }
    }

    @FXML
    private void showInstances() {
        if (page == Page.INSTANCES) {
            return;
        }
        select(Page.INSTANCES, launchTab, new InstanceSelectionPage(vanillaInstaller, appearanceOptions,
                selectedInstance, this::chooseInstance, this::openInstanceSettings, this::instanceRemoved,
                this::instanceBusy, this::setWritingResource, links, notifications, frame,
                this::openVanillaDownloads, () -> modpacks.open(), this::activateGameFolder,
                () -> vanillaInstaller, bedrockSession).view());
        detailTitle.show("版本选择", this::showLaunch);
    }

    private void chooseInstance(VanillaInstaller.Instance instance) {
        selectInstance(instance);
        showLaunch();
    }

    @FXML
    private void showInstanceSettings() {
        openInstanceSettings(selectedInstance);
    }

    private void openInstanceSettings(VanillaInstaller.Instance instance) {
        if (instance == null || page == Page.INSTANCE_SETTINGS) {
            return;
        }
        Runnable back = page == Page.INSTANCES ? this::showInstances : this::showLaunch;
        openInstanceSettings(instance, back);
    }

    private void openInstanceSettings(VanillaInstaller.Instance instance, Runnable back) {
        String caption = "版本设置 - " + instance.id();
        var source = vanillaInstaller;
        var settingsView = new InstanceSettingsPage(instance, source, appearanceOptions, links, notifications,
                        frame, this::repairInstance, this::instanceBusy, this::openResourceDownloads, this::setWritingResource,
                        () -> gameLaunch.supportsQuickPlay(instance), world -> playWorld(instance, world), this::openWorldDatapacks,
                        new InstanceResourcesPage.DatapackServices(communityResources,
                                () -> vanillaInstaller.describe(instance).gameVersion(), tasks), (world, project) -> {
                            var settings = pages.current();
                            String gameVersion = "";
                            try {
                                gameVersion = vanillaInstaller.describe(instance).gameVersion();
                            } catch (IOException ignored) {
                                // The project can still open when the instance metadata is unavailable.
                            }
                            openWorldDatapacks(world);
                            var datapacks = resourcePages.get(CommunityResources.Kind.DATAPACK);
                            datapacks.showDatapackProject(project, gameVersion, () -> {
                                datapacks.showSearch();
                                select(Page.INSTANCE_SETTINGS, launchTab, settings);
                                detailTitle.show(caption, back);
                            });
                        }, renamed -> {
                            if (instance.equals(selectedInstance)) selectInstance(renamed);
                            if (page == Page.INSTANCE_SETTINGS) openInstanceSettings(renamed, back);
                        }, () -> {
                            instanceRemoved(instance);
                            if (page == Page.INSTANCE_SETTINGS) back.run();
                        }, () -> testInstance(instance), () -> exportInstanceScript(instance), reset -> {
                            var modifier = new VanillaDownloadPage(minecraftClient, source, appearanceOptions, notifications,
                                    updated -> {
                                        if (page == Page.INSTANCE_SETTINGS) showLaunch();
                                    }, this::instanceBusy, tasks, this::showInstances, communityResources);
                            return modifier.modify(instance, reset, this::setWritingResource);
                        }, new InstanceSettingsPage.ExtraResources(() -> downloadSchematicMod(instance), this::showInstances,
                                server -> playServer(instance, server), config -> {
                                    showLaunch();
                                    accounts.createServerProfile(config.api().get(), config.name().get(), config.register().get());
                                }, this::openGlobalLaunchSettings, resourceFavorites, (kind, project) -> {
                                    var settings = pages.current();
                                    openResourceDownloads(kind);
                                    resourcePages.get(kind).showFavorite(new ResourceFavorites.Entry(kind, project, ""), () -> {
                                        select(Page.INSTANCE_SETTINGS, launchTab, settings);
                                        detailTitle.show(caption, back);
                                    });
                                }, this::showTasks)).view();
        if (page == Page.INSTANCE_SETTINGS) {
            UiMotion.installButtons(settingsView, darkTheme);
            pages.show(settingsView);
        } else {
            select(Page.INSTANCE_SETTINGS, launchTab, settingsView);
        }
        detailTitle.show(caption, back);
    }

    private void testInstance(VanillaInstaller.Instance instance) {
        playProfile(instance, null, true);
    }

    private boolean canExportInstanceScript() {
        if (instanceBusy()) {
            notifications.post("请等待当前游戏、安装或补全任务结束。", Notifications.Kind.INFO);
            return false;
        }
        if (!accounts.canLaunch(accounts.selected())) {
            notifications.post("请先选择可用于启动的账户。", Notifications.Kind.INFO);
            return false;
        }
        return true;
    }

    private void exportInstanceScript(VanillaInstaller.Instance instance) {
        if (!canExportInstanceScript()) return;
        var profile = accounts.selected();
        var picker = new javafx.stage.FileChooser();
        boolean windows = com.sun.jna.Platform.isWindows();
        String extension = windows ? ".bat" : ".sh";
        picker.setTitle("保存启动脚本");
        picker.setInitialFileName("启动 " + instance.id() + extension);
        picker.getExtensionFilters().add(new javafx.stage.FileChooser.ExtensionFilter(windows ? "批处理文件" : "Shell 脚本", "*" + extension));
        var file = picker.showSaveDialog(frame.getScene().getWindow());
        if (file == null || !canExportInstanceScript() || !profile.equals(accounts.selected())) return;
        var launchOptions = resolveInstanceOptions(appearanceOptions.instanceLaunchSettings(instance.id()));
        var launcher = gameLaunch;
        var microsoft = accounts.microsoftSession(profile);
        var thirdParty = accounts.session(profile);
        var task = new Task<Void>() {
            private io.pclnt.minecraft.MicrosoftLogin.Session refreshedMicrosoft;
            private io.pclnt.minecraft.Yggdrasil.Session refreshedThirdParty;
            @Override protected Void call() throws Exception {
                if (microsoft != null) refreshedMicrosoft = accounts.microsoft().forLaunch(microsoft);
                if (thirdParty != null) refreshedThirdParty = accounts.yggdrasil().forLaunch(thirdParty);
                launcher.exportScript(instance, profile, refreshedMicrosoft, accounts.yggdrasil(), refreshedThirdParty, launchOptions, file.toPath());
                return null;
            }
            private void saveSessions() {
                if (refreshedMicrosoft != null) accounts.microsoftSession(profile, refreshedMicrosoft);
                if (refreshedThirdParty != null) accounts.session(profile, refreshedThirdParty);
            }
            @Override protected void succeeded() { saveSessions(); }
            @Override protected void failed() { saveSessions(); }
        };
        setWritingResource(true);
        task.setOnSucceeded(event -> {
            setWritingResource(false);
            notifications.post(profile.microsoft() || profile.thirdParty()
                    ? "已导出启动脚本。脚本中的在线令牌已打码，联机验证请从启动器启动。"
                    : "已导出启动脚本", Notifications.Kind.SUCCESS);
        });
        task.setOnFailed(event -> {
            setWritingResource(false);
            if (task.getException() instanceof io.pclnt.minecraft.MicrosoftLogin.ReauthenticationRequiredException) {
                accounts.expireMicrosoftSession(profile, microsoft);
            } else if (task.getException() instanceof io.pclnt.minecraft.Yggdrasil.ReauthenticationRequiredException) {
                accounts.expireSession(profile, thirdParty);
            }
            notifications.post("导出启动脚本失败：" + VanillaDownloadPage.message(task.getException()), Notifications.Kind.ERROR);
        });
        tasks.start("导出启动脚本 " + instance.id(), file.getName(), task, false, false);
    }

    private void instanceRemoved(VanillaInstaller.Instance instance) {
        appearanceOptions.removeInstanceLaunchCount(vanillaInstaller.root(), instance.id());
        if (instance.equals(selectedInstance)) {
            selectInstance(null);
        }
    }

    private void repairInstance(VanillaInstaller.Instance instance) {
        if (instanceBusy()) {
            notifications.post("请等待当前游戏、安装或补全任务结束。", Notifications.Kind.INFO);
            return;
        }
        var task = new Task<Void>() {
            @Override protected Void call() throws IOException, InterruptedException {
                vanillaInstaller.repair(instance, this::updateProgress);
                return null;
            }
        };
        repairing = true;
        updateLaunchButtons();
        notifications.post("正在补全 " + instance.id() + " 的游戏文件……", Notifications.Kind.INFO);
        task.setOnSucceeded(event -> finishRepair("已补全 " + instance.id() + " 的游戏文件", Notifications.Kind.SUCCESS));
        task.setOnFailed(event -> finishRepair("补全失败：" + VanillaDownloadPage.message(task.getException()), Notifications.Kind.ERROR));
        tasks.start("补全 Minecraft " + instance.id(), instance.id(), task, false, true);
    }

    private boolean instanceBusy() {
        return gamesInProgress() || repairing || writingResource || communityTransfers > 0 || vanillaDownloads.isInstalling();
    }

    private boolean gamesInProgress() {
        return pendingLaunch != null || !runningGames.isEmpty();
    }

    private String cleanupUnavailableMessage() {
        if (hostingServers()) return "请先停止运行中的本地服务器。";
        if (gamesInProgress()) return "请先关闭所有运行中的游戏……";
        if (instanceBusy() || tasks.isBusy()) return "请在所有下载任务完成后再来清理吧……";
        return "";
    }

    private void restartAfterCleanup() {
        if (multiplayer != null && !multiplayer.tryExit(true)) return;
        try {
            appearanceOptions.flush();
            var java = Path.of(System.getProperty("java.home"), "bin",
                    WindowsMemory.supported() ? "javaw.exe" : "java");
            var command = new ProcessBuilder(java.toString(), "-Dpclnt.dataDir=" + appearanceOptions.directory,
                    "-cp", System.getProperty("java.class.path"), io.pclnt.Main.class.getName());
            command.redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD);
            command.start();
            window.close();
        } catch (IOException error) {
            notifications.post("缓存已清理，自动重启失败：" + VanillaDownloadPage.message(error), Notifications.Kind.ERROR);
        }
    }

    private void setWritingResource(boolean value) {
        writingResource = value;
        updateLaunchButtons();
    }

    private void openResourceDownloads(CommunityResources.Kind kind) {
        showDownloads();
        resourceTabs.get(kind).fire();
    }

    private void downloadSchematicMod(VanillaInstaller.Instance instance) {
        openResourceDownloads(CommunityResources.Kind.MOD);
        try {
            var info = vanillaInstaller.describe(instance);
            String loader = info.loaders().stream().map(value -> switch (value) {
                case "Legacy Fabric" -> "Fabric";
                case "Cleanroom" -> "Forge";
                default -> value;
            }).filter(java.util.List.of("Forge", "NeoForge", "Fabric", "LiteLoader")::contains).findFirst().orElse("");
            resourcePages.get(CommunityResources.Kind.MOD).searchForInstance(info.gameVersion(), loader);
        } catch (IOException | com.google.gson.JsonParseException ignored) {
            // Keep the normal Mod search available even if the instance profile cannot be read.
        }
    }

    private void openWorldDatapacks(java.nio.file.Path world) {
        var kind = CommunityResources.Kind.DATAPACK;
        openResourceDownloads(kind);
        resourcePages.get(kind).useDatapackWorld(world);
    }

    private void clearDatapackWorld() {
        resourcePages.values().forEach(page -> page.useServerFolder(null));
        var datapacks = resourcePages.get(CommunityResources.Kind.DATAPACK);
        if (datapacks != null) datapacks.useDatapackWorld(null);
    }

    private void finishRepair(String message, Notifications.Kind kind) {
        repairing = false;
        updateLaunchButtons();
        notifications.post(message, kind);
    }

    private void openVanillaDownloads() {
        showDownloads();
        openJavaDownloads.run();
    }

    private void restoreInstance() {
        selectedInstance = null;
        try {
            var installed = vanillaInstaller.installed();
            String id = appearanceOptions.gameFolders.selectedVersion(vanillaInstaller.root());
            selectedInstance = installed.stream().filter(instance -> instance.id().equals(id)).findFirst()
                    .orElse(installed.isEmpty() ? null : installed.getFirst());
        } catch (IOException e) {
            notifications.post("读取已安装版本失败：" + VanillaDownloadPage.message(e), Notifications.Kind.ERROR);
        }
        updateLaunchButtons();
    }

    private void selectInstance(VanillaInstaller.Instance instance) {
        selectedInstance = instance;
        appearanceOptions.gameFolders.selectedVersion(vanillaInstaller.root(), instance == null ? "" : instance.id());
        updateLaunchButtons();
    }

    private void updateLaunchButtons() {
        String caption = selectedInstance == null ? "尚未选择版本" : selectedInstance.id();
        versionCaption.setText(caption);
        playButton.setAccessibleText("启动游戏，" + caption);
        playButton.setDisable(launchBlockReason(selectedInstance, false) != null);
        versionSettingsButton.setDisable(selectedInstance == null);
    }

    @FXML
    private void playSelectedProfile() {
        playProfile(selectedInstance, null);
    }

    private void playWorld(VanillaInstaller.Instance instance, String world) {
        playProfile(instance, world);
    }

    private void playProfile(VanillaInstaller.Instance instance, String world) {
        playProfile(instance, world, false);
    }

    private void playServer(VanillaInstaller.Instance instance, io.pclnt.minecraft.InstanceServers.Server server) {
        try {
            io.pclnt.minecraft.MinecraftServerStatus.address(server.address());
        } catch (IOException invalid) {
            notifications.post(VanillaDownloadPage.message(invalid), Notifications.Kind.ERROR);
            return;
        }
        playProfile(instance, null, server, false);
    }

    private io.pclnt.minecraft.LaunchOptions resolveInstanceOptions(AppearanceOptions.InstanceLaunchSettings instanceSettings) {
        int windowMode = appearanceOptions.launchWindow.get();
        var window = frame.getScene().getWindow();
        if (windowMode == 2) {
            var launcherWindow = frame.getScene().getWindow();
            int width = (int) Math.round(frame.getWidth() * launcherWindow.getOutputScaleX());
            int height = (int) Math.round((frame.getHeight() - 29.5) * launcherWindow.getOutputScaleY());
            return instanceSettings.resolve(appearanceOptions, windowMode, width, height);
        }
        if (windowMode == 4 && !WindowsMemory.supported()) {
            var screens = javafx.stage.Screen.getScreensForRectangle(window.getX(), window.getY(), frame.getWidth(), frame.getHeight());
            var bounds = (screens.isEmpty() ? javafx.stage.Screen.getPrimary() : screens.getFirst()).getVisualBounds();
            return instanceSettings.resolve(appearanceOptions, windowMode, (int) bounds.getWidth(), (int) bounds.getHeight());
        }
        return instanceSettings.resolve(appearanceOptions, windowMode, appearanceOptions.launchWidth.get(), appearanceOptions.launchHeight.get());
    }

    private void playProfile(VanillaInstaller.Instance instance, String world, boolean test) {
        playProfile(instance, world, null, test);
    }

    private String launchBlockReason(VanillaInstaller.Instance instance, boolean fromInstanceSettings) {
        if (instance == null) return "请先选择游戏实例。";
        if (closingGames) return "正在关闭 Minecraft，请稍候。";
        if (pendingLaunch != null) return "已有游戏正在启动中！";
        if (repairing || writingResource || fromInstanceSettings && (communityTransfers > 0 || vanillaDownloads.isInstalling())) {
            return "请等待当前安装或补全任务结束。";
        }
        if (!accounts.canLaunch(accounts.selected())) return "请先选择可用于启动的账户。";
        return null;
    }

    private void playProfile(VanillaInstaller.Instance instance, String world,
                             io.pclnt.minecraft.InstanceServers.Server server, boolean test) {
        String blocked = launchBlockReason(instance, test || world != null || server != null);
        if (blocked != null) {
            notifications.post(blocked, Notifications.Kind.INFO);
            return;
        }
        var profile = accounts.selected();
        var session = accounts.session(profile);
        var microsoftSession = accounts.microsoftSession(profile);
        var instanceSettings = appearanceOptions.instanceLaunchSettings(instance.id());
        if (!instanceSettings.server().permits(profile)) {
            notifications.post("当前档案不符合该实例要求的验证方式，请切换档案后重试。", Notifications.Kind.ERROR);
            return;
        }
        if (page != Page.LAUNCH) showLaunch();
        if (server != null) notifications.post("正在连接到服务器 " + server.name() + "...", Notifications.Kind.INFO);
        String targetServer = server != null ? server.address() : world == null && !instanceSettings.server().autoJoin().get().isBlank()
                ? instanceSettings.server().autoJoin().get() : null;
        var launcher = gameLaunch.forLaunch(instance, runningGames.stream().map(game -> game.log).toList());
        var launchedRoot = vanillaInstaller.root();
        var options = resolveInstanceOptions(instanceSettings);
        var gameDirectory = vanillaInstaller.gameDirectory(instance, options.isolated());
        boolean optimizeMemory = WindowsMemory.supported() && instanceSettings.optimizeBeforeLaunch(appearanceOptions);
        int visibility = test ? 1 : appearanceOptions.launchVisibility.get();
        var stage = (Stage) frame.getScene().getWindow();
        var attempt = new LaunchAttempt(launchedRoot, gameDirectory, instance, launcher.outputLog(instance));
        pendingLaunch = attempt;
        var task = new Task<Process>() {
            private io.pclnt.minecraft.Yggdrasil.Session validated;
            private io.pclnt.minecraft.MicrosoftLogin.Session validatedMicrosoft;

            @Override protected Process call() throws Exception {
                attempt.checkCancelled();
                updateProgress(1, 5);
                updateMessage(optimizeMemory ? "优化内存" : "初始化");
                if (optimizeMemory) {
                    try {
                        WindowsMemory.optimize();
                    } catch (IOException | RuntimeException failure) {
                        notifications.post("内存优化失败，继续启动游戏：" + VanillaDownloadPage.message(failure),
                                Notifications.Kind.ERROR);
                    }
                }
                attempt.checkCancelled();
                updateProgress(2, 5);
                updateMessage("登录");
                Process process;
                if (microsoftSession != null) {
                    validatedMicrosoft = accounts.microsoft().forLaunch(microsoftSession);
                    attempt.microsoft = validatedMicrosoft;
                    prepareGame();
                    process = launcher.microsoft(instance, validatedMicrosoft, options, world, targetServer);
                } else if (session != null) {
                    var service = accounts.yggdrasil();
                    validated = service.forLaunch(session);
                    attempt.thirdParty = validated;
                    prepareGame();
                    process = launcher.thirdParty(instance, service, validated, options, world, targetServer);
                } else {
                    prepareGame();
                    process = launcher.offline(instance, profile.name(), profile.uuid(), options, world, targetServer);
                }
                attempt.process = process;
                javafx.application.Platform.runLater(() -> {
                    if (pendingLaunch != attempt || attempt.cancelled || !process.isAlive()) return;
                    gameProcessActive.set(true);
                    if (test) GameLogWindow.show(stage, instance, attempt.log);
                });
                try {
                    attempt.watcher = new GameCrashWatch(attempt.log, launcher.checksCrashExitCode(instance));
                    attempt.state = waitForGame(process, attempt.watcher);
                    attempt.checkCancelled();
                } catch (Exception failure) {
                    closeCrashWatcher(attempt);
                    stopMinecraft(process);
                    throw failure;
                }
                if (attempt.state == GameCrashWatch.State.CRASHED) throw new GameCrashDuringLaunch();
                if (attempt.state == GameCrashWatch.State.RUNNING) updateProgress(1, 1);
                return process;
            }

            private void prepareGame() throws InterruptedException {
                attempt.checkCancelled();
                updateProgress(3, 5);
                updateMessage("准备游戏文件");
            }

            private GameCrashWatch.State waitForGame(Process process, GameCrashWatch watcher) throws IOException, InterruptedException {
                boolean canDetect = GameWindowDetection.available();
                updateMessage(canDetect ? "等待游戏窗口出现" : "等待游戏加载完成");
                long start = System.nanoTime();
                while (true) {
                    attempt.checkCancelled();
                    boolean windowAppeared = false;
                    if (canDetect && process.isAlive()) {
                        try {
                            windowAppeared = GameWindowDetection.visible(process);
                        } catch (LinkageError | RuntimeException error) {
                            canDetect = false;
                            updateMessage("等待游戏加载完成");
                        }
                    }
                    var status = watcher.poll(windowAppeared, !canDetect, process.isAlive() ? null : process.exitValue());
                    if (status != GameCrashWatch.State.LOADING) return status;
                    double seconds = (System.nanoTime() - start) / 1_000_000_000.0;
                    updateProgress(.8 + .18 * (1 - Math.exp(-seconds / 25)), 1);
                    Thread.sleep(100);
                }
            }

            @Override protected void succeeded() { rememberSession(); }
            @Override protected void failed() {
                rememberSession();
                if (getException() instanceof io.pclnt.minecraft.MicrosoftLogin.ReauthenticationRequiredException) {
                    accounts.expireMicrosoftSession(profile, microsoftSession);
                } else if (getException() instanceof io.pclnt.minecraft.Yggdrasil.ReauthenticationRequiredException) {
                    accounts.expireSession(profile, session);
                }
            }

            private void rememberSession() {
                if (validated != null) accounts.session(profile, validated);
                if (validatedMicrosoft != null) accounts.microsoftSession(profile, validatedMicrosoft);
            }
        };
        var loginMethod = microsoftSession != null ? "正版登录" : session != null ? "Authlib-Injector" : "离线登录";
        var launching = new LaunchProgress(instance.id(), loginMethod, task.messageProperty(),
                task.progressProperty(), appearanceOptions.showLaunchingHint.get());
        launching.setOpacity(0);
        launching.setScaleX(.8);
        launching.setScaleY(.8);
        launchSidebar.setCenter(launching);
        var launchActions = launchSidebar.getBottom();
        var cancel = VanillaDownloadPage.button("取消", () -> attempt.cancel.run());
        cancel.setId("cancelMinecraftLaunch");
        cancel.setMinHeight(35);
        cancel.setMaxWidth(Double.MAX_VALUE);
        var cancelArea = new VBox(cancel);
        cancelArea.setPadding(new javafx.geometry.Insets(0, 20, 20, 20));
        launchSidebar.setBottom(cancelArea);
        UiMotion.track(launching.opacityProperty(), 1, 100, 150, javafx.animation.Interpolator.LINEAR).play();
        UiMotion.track(launching.scaleXProperty(), 1, 100, 500, UiMotion.BACK_WEAK).play();
        UiMotion.track(launching.scaleYProperty(), 1, 100, 500, UiMotion.BACK_WEAK).play();
        updateLaunchButtons();
        if (optimizeMemory) {
            notifications.post("正在进行内存优化……", Notifications.Kind.INFO);
        }
        task.setOnSucceeded(event -> {
            Process process = task.getValue();
            if (attempt.cancelled) {
                Thread.startVirtualThread(() -> {
                    closeCrashWatcher(attempt);
                    stopMinecraft(process);
                    javafx.application.Platform.runLater(() -> finishLaunchFailure(attempt, launchActions, null));
                });
                return;
            }
            runningGames.add(attempt);
            finishStartup(launchActions);
            if (attempt.state != State.RUNNING || !process.isAlive()) {
                watchGame(attempt);
                return;
            }
            appearance.setGaming(true);
            music.gameStarted();
            appearanceOptions.recordLaunch(launchedRoot, instance.id());
            notifications.post("已启动 Minecraft " + instance.id(), Notifications.Kind.SUCCESS);
            if (visibility == 0 && !hostingServers() && (multiplayer == null || !multiplayer.active())) {
                closeCrashWatcher(attempt);
                close();
                return;
            }
            if (visibility == 2 || visibility == 3) {
                hiddenLaunchVisibility = visibility;
                // Keep the toolkit alive while the only launcher window is hidden.
                javafx.application.Platform.setImplicitExit(false);
                appearanceOptions.flush();
                stage.hide();
            } else if (visibility == 4) {
                minimize();
            }
            watchGame(attempt);
        });
        task.setOnFailed(event -> {
            if (task.getException() instanceof GameCrashDuringLaunch) {
                runningGames.add(attempt);
                finishStartup(launchActions);
                watchGame(attempt);
            } else {
                finishLaunchFailure(attempt, launchActions, task.getException());
            }
        });
        attempt.cancel = tasks.start("启动 Minecraft " + instance.id(), instance.id(), task, false, true, () -> {
            attempt.cancelled = true;
            cancel.setDisable(true);
            cancel.setText("正在取消……");
        });
    }

    private static final class GameCrashDuringLaunch extends IOException {
        private GameCrashDuringLaunch() { super("Minecraft 出现错误"); }
    }

    private static final class LaunchAttempt {
        private final Path root;
        private final Path gameDirectory;
        private final VanillaInstaller.Instance instance;
        private final Path log;
        private volatile boolean cancelled;
        private volatile boolean closeRequested;
        private volatile boolean crashed;
        private volatile Process process;
        private GameCrashWatch watcher;
        private State state;
        private io.pclnt.minecraft.MicrosoftLogin.Session microsoft;
        private io.pclnt.minecraft.Yggdrasil.Session thirdParty;
        private Runnable cancel;

        private LaunchAttempt(Path root, Path gameDirectory, VanillaInstaller.Instance instance, Path log) {
            this.root = root;
            this.gameDirectory = gameDirectory;
            this.instance = instance;
            this.log = log;
        }

        private void checkCancelled() throws InterruptedException {
            if (cancelled || Thread.currentThread().isInterrupted()) throw new InterruptedException("已取消启动");
        }
    }

    private void watchGame(LaunchAttempt attempt) {
        Thread.startVirtualThread(() -> {
            Process process = attempt.process;
            try (var watcher = attempt.watcher) {
                while (true) {
                    boolean exited = !process.isAlive();
                    var state = watcher.poll(false, false, exited ? process.exitValue() : null);
                    if (state == State.CRASHED && !attempt.cancelled && !attempt.closeRequested && !attempt.crashed) {
                        attempt.crashed = true;
                        notifications.post("检测到 Minecraft 出现错误，错误分析已开始……", Notifications.Kind.ERROR);
                        Thread.sleep(2000);
                        watcher.poll(false, false, process.isAlive() ? null : process.exitValue());
                        var report = GameCrashReport.collect(attempt.root, attempt.gameDirectory, attempt.instance,
                                appearanceOptions.directory, watcher.output(), attempt.microsoft, attempt.thirdParty, attempt.log.getParent());
                        javafx.application.Platform.runLater(() -> {
                            if (!window.closing()) GameCrashDialog.show(frame, report, notifications);
                        });
                    }
                    if (exited) break;
                    Thread.sleep(100);
                }
            } catch (IOException | RuntimeException failure) {
                System.getLogger(LauncherController.class.getName()).log(System.Logger.Level.WARNING, "Minecraft 错误分析失败", failure);
                process.onExit().join();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
            javafx.application.Platform.runLater(() -> finishGame(attempt));
        });
    }

    private static void closeCrashWatcher(LaunchAttempt attempt) {
        if (attempt.watcher == null) return;
        try {
            attempt.watcher.close();
        } catch (IOException failure) {
            System.getLogger(LauncherController.class.getName()).log(System.Logger.Level.DEBUG, "无法关闭 Minecraft 日志", failure);
        }
    }

    private void finishLaunchFailure(LaunchAttempt attempt, Node launchActions, Throwable failure) {
        gameInterrupted = true;
        finishStartup(launchActions);
        if (attempt.cancelled && !attempt.closeRequested) {
            notifications.post("已取消启动 Minecraft", Notifications.Kind.INFO);
        } else if (!attempt.cancelled) {
            notifications.post("启动失败：" + VanillaDownloadPage.message(failure), Notifications.Kind.ERROR);
        }
    }

    private void finishStartup(Node launchActions) {
        pendingLaunch = null;
        launchSidebar.setCenter(loginHost);
        launchSidebar.setBottom(launchActions);
        refreshGameState();
    }

    private void finishGame(LaunchAttempt attempt) {
        runningGames.remove(attempt);
        gameInterrupted |= attempt.crashed || attempt.cancelled || attempt.closeRequested;
        refreshGameState();
    }

    private void refreshGameState() {
        gameProcessActive.set((pendingLaunch != null && pendingLaunch.process != null && pendingLaunch.process.isAlive())
                || runningGames.stream().anyMatch(game -> game.process.isAlive()));
        if (!gamesInProgress()) finishGameSession();
        updateLaunchButtons();
    }

    private void finishGameSession() {
        appearance.setGaming(false);
        music.gameEnded();
        int visibility = hiddenLaunchVisibility;
        boolean interrupted = gameInterrupted;
        boolean closedGames = closingGames;
        hiddenLaunchVisibility = 0;
        gameInterrupted = false;
        closingGames = false;
        if (window.closing()) return;
        if (visibility == 2 && !interrupted && !hostingServers()) {
            javafx.application.Platform.exit();
            return;
        }
        if (visibility == 2 || visibility == 3) {
            ((Stage) frame.getScene().getWindow()).show();
            javafx.application.Platform.setImplicitExit(true);
        }
        if (closedGames) notifications.post("已关闭运行中的 Minecraft！", Notifications.Kind.SUCCESS);
    }

    private void closeMinecraft() {
        if (closingGames || !gameProcessActive.get()) return;
        closingGames = true;
        if (pendingLaunch != null) {
            pendingLaunch.closeRequested = true;
            cancelPendingLaunch();
        }
        updateLaunchButtons();
        for (var game : runningGames) {
            if (game.closeRequested || !game.process.isAlive()) continue;
            game.closeRequested = true;
            Thread.startVirtualThread(() -> {
                stopMinecraft(game.process);
                if (game.process.isAlive()) javafx.application.Platform.runLater(() -> {
                    game.closeRequested = false;
                    closingGames = false;
                    updateLaunchButtons();
                    notifications.post("无法关闭 Minecraft 进程：" + game.instance.id(), Notifications.Kind.ERROR);
                });
            });
        }
    }

    private static void stopMinecraft(Process process) {
        try {
            process.descendants().toList().reversed().forEach(ProcessHandle::destroyForcibly);
            if (process.isAlive()) {
                process.destroyForcibly();
                process.onExit().orTimeout(5, TimeUnit.SECONDS).join();
            }
        } catch (RuntimeException error) {
            System.getLogger(LauncherController.class.getName()).log(System.Logger.Level.WARNING, "无法关闭 Minecraft 进程", error);
        }
    }

    @FXML
    private void minimize() {
        window.minimize();
    }

    private boolean hostingServers() {
        return localServers != null && localServers.active();
    }

    @FXML
    private void close() {
        if (hostingServers() && !PclDialogs.confirm(frame, "关闭启动器",
                "退出时会向由本启动器启动的本地服务器发送关服命令。确定退出吗？", true)) return;
        if (multiplayer != null && !multiplayer.tryExit(true)) return;
        cancelPendingLaunch();
        window.close();
    }

    private void cancelPendingLaunch() {
        if (pendingLaunch != null) pendingLaunch.cancel.run();
    }

    private void select(Page target, ToggleButton tab, Node view) {
        navigation.selectToggle(tab);
        if (target == page && (target != Page.SERVER_DETAIL || pages.current() == view)) {
            return;
        }
        page = target;
        if (target != Page.DOWNLOAD) clearDatapackWorld();
        if (detailTitle != null) detailTitle.clear();
        taskPageOpen.set(target == Page.TASKS);
        if (view != launchPane) {
            UiMotion.installButtons(view, darkTheme);
        }
        pages.show(view);
    }

    static ToggleButton sideTab(String text) {
        var tab = new ToggleButton(text);
        tab.getStyleClass().add("side-tab");
        tab.setMaxWidth(Double.MAX_VALUE);
        return tab;
    }

    static ToggleGroup group(ToggleButton... buttons) {
        var group = new ToggleGroup();
        for (var button : buttons) {
            button.setToggleGroup(group);
        }
        return group;
    }

    static VBox sidebar(Node... items) {
        var sidebar = new VBox(3, items);
        sidebar.getStyleClass().add("section-sidebar");
        return sidebar;
    }

    static BorderPane section(Node sidebar, Node details) {
        var view = new BorderPane(details);
        view.setLeft(sidebar);
        return view;
    }

    static ScrollPane content(Node... children) {
        var contents = new VBox(15, children);
        contents.getStyleClass().add("section-content");
        var scroll = new SpringScrollPane(contents);
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroll.getStyleClass().add("section-scroll");
        return scroll;
    }

    static VBox card(String title, String description) {
        return PclCard.fixed(title, label(description, "card-text"));
    }

    static Label label(String text, String style) {
        var label = new Label(text);
        label.setWrapText(true);
        label.getStyleClass().add(style);
        return label;
    }
}
