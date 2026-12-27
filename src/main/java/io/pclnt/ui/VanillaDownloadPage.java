package io.pclnt.ui;

import io.pclnt.minecraft.VanillaCatalog;
import io.pclnt.minecraft.VanillaInstaller;
import io.pclnt.minecraft.InstanceMaintenance;
import io.pclnt.minecraft.FabricMeta;
import io.pclnt.minecraft.ForgeInstaller;
import io.pclnt.minecraft.Modrinth;
import io.pclnt.minecraft.OptiFineInstaller;
import io.pclnt.minecraft.OptiFabricInstaller;
import io.pclnt.minecraft.CommunityResources;
import io.pclnt.minecraft.LiteLoaderInstaller;
import java.net.http.HttpClient;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.function.Consumer;
import javafx.animation.Interpolator;
import javafx.animation.ParallelTransition;
import javafx.concurrent.Task;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressBar;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextField;
import javafx.scene.layout.HBox;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;

import static io.pclnt.ui.LauncherController.*;

final class VanillaDownloadPage {
    private static final DateTimeFormatter RELEASE_TIME = DateTimeFormatter.ofPattern("yyyy/MM/dd HH:mm");
    private final StackPane view = new StackPane();
    private final HttpClient client;
    private final VanillaInstaller installer;
    private final AppearanceOptions appearance;
    private final FabricMeta fabric;
    private final Modrinth modrinth;
    private final ForgeInstaller forge;
    private final OptiFineInstaller optiFine;
    private final OptiFabricInstaller optiFabric;
    private final LiteLoaderInstaller liteLoader;
    private final Notifications notifications;
    private final TaskMonitor tasks;
    private final Consumer<VanillaInstaller.Instance> onInstalled;
    private final Runnable changeGameFolder;
    private VanillaCatalog catalog;
    private ScrollPane catalogList;
    private boolean switching;
    private Task<?> job;
    private boolean installing;
    private final java.util.function.BooleanSupplier repairing;
    private Modification modification;
    private List<VanillaCatalog.Version> modificationVersions = List.of();
    private Consumer<Boolean> modifying = ignored -> {};

    private record Modification(VanillaInstaller.Instance target, boolean reset, boolean isolated,
                                java.util.Map<String, String> components) {}

    VanillaDownloadPage(HttpClient client, VanillaInstaller installer, AppearanceOptions appearance, Notifications notifications,
                        Consumer<VanillaInstaller.Instance> onInstalled, java.util.function.BooleanSupplier repairing,
                        TaskMonitor tasks, Runnable changeGameFolder) {
        this(client, installer, appearance, notifications, onInstalled, repairing, tasks, changeGameFolder,
                new CommunityResources(client, System.getenv().getOrDefault("PCLNT_CURSEFORGE_API_KEY", "")));
    }

    VanillaDownloadPage(HttpClient client, VanillaInstaller installer, AppearanceOptions appearance, Notifications notifications,
                        Consumer<VanillaInstaller.Instance> onInstalled, java.util.function.BooleanSupplier repairing,
                        TaskMonitor tasks, Runnable changeGameFolder, CommunityResources community) {
        this.client = client;
        this.installer = installer;
        this.appearance = appearance;
        this.repairing = repairing;
        fabric = new FabricMeta(client);
        modrinth = new Modrinth(client);
        forge = new ForgeInstaller(client, installer);
        optiFine = new OptiFineInstaller(client, installer);
        optiFabric = new OptiFabricInstaller(community);
        liteLoader = new LiteLoaderInstaller(client, installer);
        this.notifications = notifications;
        this.onInstalled = onInstalled;
        this.tasks = tasks;
        this.changeGameFolder = changeGameFolder;
    }

    Node view() {
        if (view.getChildren().isEmpty()) {
            load();
        }
        return view;
    }

    Node modify(VanillaInstaller.Instance target, boolean reset, Consumer<Boolean> working) {
        modifying = working;
        view.getChildren().setAll(content(PclCard.fixed(reset ? "重置" : "修改", new PclLoading("正在获取可用版本……"))));
        boolean isolated = appearance.isolated(target.id());
        record Available(VanillaCatalog.Version current, List<VanillaCatalog.Version> versions, java.util.Map<String, String> components) {}
        var request = new Task<Available>() {
            @Override protected Available call() throws Exception {
                var components = io.pclnt.minecraft.InstanceMaintenance.components(installer, target, isolated);
                var unsupported = List.of("Quilt", "LabyMod").stream().filter(components::containsKey).toList();
                if (!unsupported.isEmpty()) throw new java.io.IOException("暂不支持修改或重置包含 " + String.join("、", unsupported) + " 的实例");
                var game = installer.describe(target).gameVersion();
                var versions = VanillaCatalog.load(client, appearance.downloadPreferences()).versions();
                var available = versions.stream().filter(item -> item.id().equals(game)).findFirst()
                        .orElseThrow(() -> new java.io.IOException("版本清单中找不到 " + game));
                return new Available(available, versions, components);
            }
        };
        request.setOnSucceeded(event -> {
            var available = request.getValue();
            modification = new Modification(target, reset, isolated, available.components());
            modificationVersions = available.versions();
            showInstall(available.current());
        });
        request.setOnFailed(event -> modificationFailed(target, reset, request.getException()));
        Thread.startVirtualThread(request);
        return view;
    }

    private void modificationFailed(VanillaInstaller.Instance target, boolean reset, Throwable error) {
        replace(content(PclCard.fixed("获取失败", label(message(error), "card-text"), button("重试", () -> modify(target, reset, modifying)))));
    }

    private void load() {
        var task = new Task<VanillaCatalog>() {
            @Override protected VanillaCatalog call() throws Exception {
                return VanillaCatalog.load(client, appearance.downloadPreferences());
            }
        };
        replace(center(PclCard.fixedBody("", new PclLoading("正在获取版本列表"))));
        task.setOnSucceeded(event -> {
            catalog = task.getValue();
            showCatalog();
        });
        task.setOnFailed(event -> replace(center(PclCard.fixed("版本列表加载失败",
                label(message(task.getException()), "card-text"), button("重试", this::load)))));
        run(task);
    }

    private void showCatalog() {
        var latest = new VBox(3);
        for (String id : java.util.stream.Stream.of(catalog.latestRelease(), catalog.latestSnapshot()).distinct().toList()) {
            catalog.versions().stream().filter(version -> version.id().equals(id)).findFirst()
                    .ifPresent(version -> latest.getChildren().add(versionRow(version, true)));
        }
        var list = content(PclCard.fixed("最新版本", latest));
        var cards = (VBox) list.getContent();
        for (var category : VanillaCatalog.Category.values()) {
            var matches = catalog.versions().stream().filter(version -> version.category() == category).toList();
            if (matches.isEmpty()) {
                continue;
            }
            var rows = new VBox(2);
            for (var version : matches) {
                rows.getChildren().add(versionRow(version, false));
            }
            cards.getChildren().add(PclCard.foldable(category.title + "（" + matches.size() + "）", rows, false));
        }
        catalogList = list;
        replace(list);
    }

    private Button versionRow(VanillaCatalog.Version version, boolean latest) {
        String description = RELEASE_TIME.format(version.released().atZoneSameInstant(ZoneId.systemDefault()));
        if (latest) {
            description = (version.id().equals(catalog.latestRelease()) ? "最新正式版，发布于 " : "最新预览版，发布于 ") + description;
        }
        return row(version.id(), description, gameBlock(version), () -> showInstall(version));
    }

    private static String gameBlock(VanillaCatalog.Version version) {
        return switch (version.category()) {
            case APRIL_FOOLS -> "GoldBlock";
            case LEGACY -> "CobbleStone";
            case SNAPSHOT -> "CommandBlock";
            case RELEASE -> "Grass";
        };
    }

    static Button row(String name, String description, String block, Runnable open) {
        return row(name, description, PclArtwork.block(block, 28), open);
    }

    static Button row(String name, String description, Node icon, Runnable open) {
        var summary = new VBox(2, label(name, "version-row-title"), label(description, "help-row-description"));
        summary.setAlignment(Pos.CENTER_LEFT);
        var graphic = new HBox(10);
        graphic.setAlignment(Pos.CENTER_LEFT);
        graphic.getChildren().addAll(icon, summary);
        var row = new Button(null, graphic);
        row.setAccessibleText(name + " " + description);
        row.getStyleClass().add("help-row");
        row.setMaxWidth(Double.MAX_VALUE);
        row.setPrefHeight(42);
        row.setOnAction(event -> open.run());
        return row;
    }

    private void showInstall(VanillaCatalog.Version version) {
        if (switching) return;
        var change = modification;
        var status = label("", "card-text");
        var progress = new ProgressBar(0);
        progress.setMaxWidth(Double.MAX_VALUE);
        // The SVG paints 20 of its 24 viewBox units. Match the 18 px glyph in the PCL-CE reference.
        var install = new FloatingPillButton(change == null ? "开始下载" : change.reset() ? "开始重置" : "开始修改",
                "lucide/download", 18.0 * 24 / 20, () -> {});
        var back = TaskMonitor.iconButton("返回版本列表", "lucide/arrow-left", 17, () -> {});
        var versionName = new TextField(version.id());
        versionName.setId("installVersionName");
        versionName.setAccessibleText("版本名称");
        versionName.getStyleClass().addAll("account-input", "install-version-name");
        versionName.setMinWidth(0);
        HBox.setHgrow(versionName, javafx.scene.layout.Priority.ALWAYS);
        versionName.setTextFormatter(new javafx.scene.control.TextFormatter<>(edit ->
                edit.getControlNewText().length() <= 70 ? edit : null));
        var errorText = label("", "home-hint-text");
        var nameError = new StackPane(errorText);
        nameError.setAlignment(Pos.CENTER_LEFT);
        nameError.getStyleClass().addAll("home-hint", "home-hint-red", "install-name-error");
        nameError.visibleProperty().bind(errorText.textProperty().isNotEmpty());
        nameError.managedProperty().bind(nameError.visibleProperty());
        class NameValidation {
            private java.util.function.Function<String, String> validator;

            void refresh() {
                if (change != null) return;
                validator = InstanceMaintenance.installNameValidator(installer);
                check();
            }

            void check() {
                String error = validator.apply(versionName.getText());
                errorText.setText(error);
                versionName.pseudoClassStateChanged(javafx.css.PseudoClass.getPseudoClass("invalid"), !error.isEmpty());
                install.setDisable(installing || !error.isEmpty());
            }
        }
        var validation = new NameValidation();
        var versionIcon = PclArtwork.block(gameBlock(version), 32);
        var banner = change == null ? new HBox(9, back, versionIcon, versionName)
                : new HBox(12, versionIcon, new VBox(3, label(change.target().id(), "install-version-name"),
                        label(version.id(), "install-version-name")));
        if (change == null) {
            back.setMinSize(26, 26);
            back.setPrefSize(26, 26);
            back.setMaxSize(26, 26);
            HBox.setMargin(back, new javafx.geometry.Insets(0, 4, 0, 0));
            HBox.setMargin(versionName, new javafx.geometry.Insets(0, 3, 0, 0));
            versionName.setOnAction(event -> { if (!install.isDisabled()) install.fire(); });
        }
        banner.setAlignment(Pos.CENTER_LEFT);
        banner.getStyleClass().addAll("pcl-card", "install-banner");
        CardHover.install(banner, null);

        var forgeCard = new ComponentCard<ForgeInstaller.Release>("Forge", "Anvil", ForgeInstaller.Release::version,
                () -> forge.releases(ForgeInstaller.Distribution.FORGE, version.id()));
        var cleanroomCard = new ComponentCard<ForgeInstaller.Release>("Cleanroom", "Cleanroom", ForgeInstaller.Release::version,
                () -> forge.releases(ForgeInstaller.Distribution.CLEANROOM, version.id()));
        cleanroomCard.card.setVisible("1.12.2".equals(version.id()));
        cleanroomCard.card.managedProperty().bind(cleanroomCard.card.visibleProperty());
        var neoCard = new ComponentCard<ForgeInstaller.Release>("NeoForge", "NeoForge", ForgeInstaller.Release::version,
                () -> forge.releases(ForgeInstaller.Distribution.NEOFORGE, version.id()));
        var fabricCard = new ComponentCard<FabricMeta.Loader>("Fabric", "Fabric", FabricMeta.Loader::version,
                () -> fabric.loaders(version.id()));
        var legacyFabric = new FabricMeta(client, true);
        var legacyCard = new ComponentCard<FabricMeta.Loader>("Legacy Fabric", "Fabric", FabricMeta.Loader::version,
                () -> legacyFabric.loaders(version.id()));
        var legacyApi = new ComponentCard<Modrinth.Release>("Legacy Fabric API", "Fabric", Modrinth.Release::version,
                () -> modrinth.versions("legacy-fabric-api", version.id(), "legacy-fabric"));
        var apiCard = new ComponentCard<Modrinth.Release>("Fabric API", "Fabric", Modrinth.Release::version,
                () -> modrinth.versions("fabric-api", version.id(), "fabric"));
        var optiFineCard = new ComponentCard<OptiFineInstaller.Release>("OptiFine", "GrassPath",
                OptiFineInstaller.Release::version, () -> optiFine.releases(version.id()));
        var optiFabricCard = new ComponentCard<CommunityResources.File>("OptiFabric", "OptiFabric",
                OptiFabricInstaller::version, () -> optiFabric.releases(version.id()));
        boolean allowsOptiFineOnFabric = OptiFabricInstaller.supportsCombination(version.id());
        boolean needsOrigins = OptiFabricInstaller.needsOrigins(version.id());
        String installedBridge = change == null ? null : change.components().get("OptiFabric");
        optiFabricCard.emptyText = "可添加";
        optiFabricCard.autoSelect = installedBridge == null && !needsOrigins;
        optiFabricCard.filter = file -> optiFabricCard.card.isVisible();
        optiFabricCard.restore(installedBridge, file -> file.sha1().equalsIgnoreCase(installedBridge));
        optiFabricCard.card.setVisible(false);
        optiFabricCard.card.managedProperty().bind(optiFabricCard.card.visibleProperty());
        var missingBridge = label("", "help-hint");
        missingBridge.visibleProperty().bind(missingBridge.textProperty().isNotEmpty());
        missingBridge.managedProperty().bind(missingBridge.visibleProperty());
        Runnable refreshBridgeHint = () -> {
            boolean needsBridge = (fabricCard.selected.get() != null || legacyCard.selected.get() != null)
                    && optiFineCard.selected.get() != null && optiFabricCard.selected.get() == null && !optiFabricCard.restoring;
            missingBridge.setText(!needsBridge ? "" : needsOrigins
                    ? "安装结束后，请在模组下载中搜索 OptiFabric Origins 并下载，否则 OptiFine 会无法使用！"
                    : legacyCard.selected.get() != null
                      ? "安装结束后，请在模组下载中搜索 LegacyOptiFabric 并下载，否则 OptiFine 会无法使用！"
                      : "必须安装 OptiFabric 才能正常使用 OptiFine！");
        };
        Runnable refreshBridge = () -> {
            boolean shown = allowsOptiFineOnFabric && fabricCard.selected.get() != null && optiFineCard.selected.get() != null;
            optiFabricCard.card.setVisible(shown);
            if (!shown) {
                optiFabricCard.card.setExpanded(false);
                if (!optiFabricCard.restoring) optiFabricCard.clear();
            } else if (needsOrigins) {
                optiFabricCard.blocked("不兼容老版本 Fabric，请手动下载 OptiFabric Origins");
            } else optiFabricCard.request();
            refreshBridgeHint.run();
        };
        fabricCard.selected.addListener(ignored -> refreshBridge.run());
        optiFineCard.selected.addListener(ignored -> refreshBridge.run());
        legacyCard.selected.addListener(ignored -> refreshBridgeHint.run());
        optiFabricCard.selected.addListener(ignored -> refreshBridgeHint.run());
        optiFabricCard.onClear = refreshBridgeHint;
        var liteCard = new ComponentCard<LiteLoaderInstaller.Release>("LiteLoader", "Egg", LiteLoaderInstaller.Release::game,
                () -> liteLoader.releases(version.id()));
        boolean showLite = version.category() == VanillaCatalog.Category.LEGACY
                || version.id().matches("1\\.(?:[0-9]|1[0-2])(?:\\.[0-9]+)?");
        liteCard.card.setVisible(showLite);
        liteCard.card.managedProperty().bind(liteCard.card.visibleProperty());
        forgeCard.filter = candidate -> optiFineCard.selected.get() == null
                || optiFineCard.selected.get().supports(candidate);
        optiFineCard.filter = candidate -> forgeCard.selected.get() == null
                || candidate.supports(forgeCard.selected.get());
        apiCard.needsFabric();
        apiCard.autoSelect = change == null;
        legacyApi.needsFabric();
        legacyApi.autoSelect = change == null;
        boolean showLegacy = version.id().matches("1\\.(?:[0-9]|1[0-3])(?:\\.[0-9]+)?") || version.category() == VanillaCatalog.Category.LEGACY;
        legacyCard.card.setVisible(showLegacy);
        legacyCard.card.managedProperty().bind(legacyCard.card.visibleProperty());
        legacyApi.card.setVisible(showLegacy);
        legacyApi.card.managedProperty().bind(legacyApi.card.visibleProperty());
        var hint = label("如果不安装 Fabric API，大多数 Mod 都会无法使用！", "help-hint");
        hint.visibleProperty().bind(fabricCard.selected.isNotNull().and(apiCard.selected.isNull()).and(apiCard.loading.not()));
        hint.managedProperty().bind(hint.visibleProperty());

        forgeCard.selected.addListener((observable, previous, current) -> {
            if (current != null) {
                cleanroomCard.clear();
                neoCard.clear();
                fabricCard.clear();
                legacyCard.clear();
                if (optiFineCard.selected.get() != null && !optiFineCard.selected.get().supports(current)) {
                    optiFineCard.clear();
                }
            }
            optiFineCard.refreshRows();
        });
        neoCard.selected.addListener((observable, previous, current) -> {
            if (current != null) {
                cleanroomCard.clear();
                forgeCard.clear();
                fabricCard.clear();
                legacyCard.clear();
                optiFineCard.clear();
                liteCard.clear();
            }
        });
        fabricCard.selected.addListener((observable, previous, current) -> {
            if (current != null) {
                cleanroomCard.clear();
                forgeCard.clear();
                neoCard.clear();
                legacyCard.clear();
                if (!allowsOptiFineOnFabric) optiFineCard.clear();
                liteCard.clear();
                apiCard.card.setDisable(false);
                if (previous == null) {
                    apiCard.request();
                }
            } else {
                apiCard.needsFabric();
            }
        });
        legacyCard.selected.addListener((observable, previous, current) -> {
            if (current == null) { legacyApi.needsFabric(); return; }
            cleanroomCard.clear();
            forgeCard.clear();
            neoCard.clear();
            fabricCard.clear();
            if (!allowsOptiFineOnFabric) optiFineCard.clear();
            liteCard.clear();
            legacyApi.card.setDisable(false);
            if (previous == null) legacyApi.request();
        });
        optiFineCard.selected.addListener((observable, previous, current) -> {
            if (current != null) {
                cleanroomCard.clear();
                if (forgeCard.selected.get() != null && !current.supports(forgeCard.selected.get())) {
                    forgeCard.clear();
                }
                neoCard.clear();
                if (!allowsOptiFineOnFabric) {
                    fabricCard.clear();
                    legacyCard.clear();
                }
            }
            forgeCard.refreshRows();
        });
        liteCard.selected.addListener((observable, previous, current) -> {
            if (current != null) {
                cleanroomCard.clear();
                fabricCard.clear();
                neoCard.clear();
                legacyCard.clear();
            }
        });
        cleanroomCard.selected.addListener((observable, previous, current) -> {
            if (current == null) return;
            for (var other : List.of(forgeCard, neoCard, fabricCard, legacyCard, liteCard, optiFineCard)) other.clear();
        });
        var loaderCards = java.util.List.of(fabricCard, forgeCard, cleanroomCard, neoCard, liteCard, optiFineCard, legacyCard);
        javafx.beans.InvalidationListener updateIcon = ignored -> {
            String icon = loaderCards.stream().filter(card -> card.selected.get() != null)
                    .map(card -> card.icon).findFirst().orElse(gameBlock(version));
            versionIcon.setImage(PclArtwork.blockImage(icon));
        };
        loaderCards.forEach(card -> card.selected.addListener(updateIcon));
        if (change == null) {
            var nameEdited = new javafx.beans.property.SimpleBooleanProperty();
            versionName.textProperty().addListener((observable, previous, text) -> {
                nameEdited.set(true);
                validation.check();
            });
            javafx.beans.InvalidationListener updateName = ignored -> {
                if (nameEdited.get()) return;
                var name = new StringBuilder(version.id());
                for (var card : List.of(fabricCard, legacyCard)) {
                    var loader = card.selected.get();
                    if (loader != null) name.append(card == legacyCard ? "-Legacy Fabric " : "-Fabric ")
                            .append(loader.version().split("[+]", 2)[0]);
                }
                for (var card : List.of(forgeCard, neoCard, cleanroomCard)) {
                    var loader = card.selected.get();
                    if (loader != null) name.append("-").append(loader.distribution().title).append("_")
                            .append(loader.version().split("[+]", 2)[0]);
                }
                if (liteCard.selected.get() != null) name.append("-LiteLoader");
                var fine = optiFineCard.selected.get();
                if (fine != null) name.append("-OptiFine_").append(fine.version().replace(' ', '_'));
                versionName.setText(name.substring(0, Math.min(70, name.length())));
                nameEdited.set(false);
            };
            loaderCards.forEach(card -> card.selected.addListener(updateName));
            validation.refresh();
        }

        var componentStatus = label("", "card-text");
        if (change != null) {
            var previous = change.components();
            forgeCard.restore(previous.get("Forge"), release -> release.matches(version.id(), previous.get("Forge")));
            cleanroomCard.restore(previous.get("Cleanroom"), release -> release.matches(version.id(), previous.get("Cleanroom")));
            neoCard.restore(previous.get("NeoForge"), release -> release.matches(version.id(), previous.get("NeoForge")));
            fabricCard.restore(previous.get("Fabric"), release -> release.version().equals(previous.get("Fabric")));
            legacyCard.restore(previous.get("Legacy Fabric"), release -> release.version().equals(previous.get("Legacy Fabric")));
            optiFineCard.restore(previous.get("OptiFine"), release -> {
                String current = previous.get("OptiFine").replace('_', ' ');
                return current.endsWith(release.version()) || current.endsWith(release.version().replace('_', ' '));
            });
            liteCard.restore(previous.get("LiteLoader"), release -> true);
            Runnable checkLoaded = () -> {
                boolean fetching = loaderCards.stream().anyMatch(card -> card.restoring && card.loading.get());
                boolean missing = loaderCards.stream().anyMatch(card -> card.restoring && !card.loading.get());
                install.setDisable(fetching || missing);
                componentStatus.setText(missing && !fetching ? "部分已安装组件未找到。请重试获取版本，或清除该组件后继续。" : "");
            };
            for (var card : loaderCards) {
                card.loading.addListener(ignored -> checkLoaded.run());
                card.selected.addListener(ignored -> checkLoaded.run());
                card.onClear = checkLoaded;
            }
            install.setDisable(!previous.isEmpty());
        }

        var items = new VBox(12, banner, nameError, hint, missingBridge, forgeCard.card, cleanroomCard.card, neoCard.card, fabricCard.card, legacyCard.card, apiCard.card,
                legacyApi.card, optiFineCard.card, optiFabricCard.card, liteCard.card);
        VBox.setMargin(nameError, new javafx.geometry.Insets(3, 0, 0, 0));
        if (change != null) items.getChildren().add(1, gameChoice(version, change));
        var activity = new VBox(5, progress, status);
        activity.setVisible(false);
        activity.managedProperty().bind(activity.visibleProperty());
        var footer = new VBox(7, componentStatus, activity, install);
        componentStatus.visibleProperty().bind(componentStatus.textProperty().isNotEmpty());
        componentStatus.managedProperty().bind(componentStatus.visibleProperty());
        footer.setAlignment(Pos.CENTER);
        footer.getStyleClass().add("install-footer");
        footer.setPickOnBounds(false);
        footer.setMaxHeight(javafx.scene.layout.Region.USE_PREF_SIZE);
        var bottomSpace = new javafx.scene.layout.Region();
        bottomSpace.minHeightProperty().bind(footer.heightProperty().add(10));
        var details = content(items, bottomSpace);
        var layout = new StackPane(details, footer);
        StackPane.setAlignment(footer, Pos.BOTTOM_CENTER);
        install.setOnAction(event -> {
            if (switching) return;
            validation.refresh();
            if (install.isDisabled()) return;
            String installName = change == null ? versionName.getText() : change.target().id();
            if (repairing.getAsBoolean()) {
                notifications.post("请等待当前游戏、安装或补全任务结束。", Notifications.Kind.INFO);
                return;
            }
            if (installing || job != null && job.isRunning()) {
                return;
            }
            boolean selectedLegacy = legacyCard.selected.get() != null;
            var loader = selectedLegacy ? legacyCard.selected.get() : fabricCard.selected.get();
            var api = selectedLegacy ? legacyApi.selected.get() : apiCard.selected.get();
            var forgeRelease = java.util.stream.Stream.of(forgeCard.selected.get(), cleanroomCard.selected.get(), neoCard.selected.get())
                    .filter(java.util.Objects::nonNull).findFirst().orElse(null);
            var optiFineRelease = optiFineCard.selected.get();
            var optiFabricRelease = optiFabricCard.selected.get();
            var liteRelease = liteCard.selected.get();
            int policy = appearance.defaultIsolation.get();
            boolean nonRelease = version.category() != VanillaCatalog.Category.RELEASE;
            boolean modded = loader != null || forgeRelease != null || liteRelease != null;
            boolean isolate = change == null ? AppearanceOptions.isolateNewInstance(policy, modded, nonRelease) : change.isolated();
            if (modded && !isolate) {
                var proceed = new javafx.scene.control.ButtonType("继续安装", javafx.scene.control.ButtonBar.ButtonData.OK_DONE);
                if (PclDialogs.waitForMessage(view, "实例隔离",
                        "按当前默认策略，新实例会共享模组文件夹。切换实例时，载入不兼容的模组可能导致游戏崩溃。",
                        true, proceed, javafx.scene.control.ButtonType.CANCEL) != proceed) return;
                if (repairing.getAsBoolean() || installing) return;
            }
            if (change != null && !PclDialogs.confirm(view, change.reset() ? "重置此实例" : "修改此实例",
                    "将重新安装「" + change.target().id() + "」的游戏核心，并备份原核心。存档、资源包和设置会保留。")) return;
            if (repairing.getAsBoolean() || installing) return;
            items.setDisable(true);
            install.setDisable(true);
            activity.setVisible(true);
            status.setText("正在下载并校验文件……");
            installing = true;
            if (change != null) modifying.accept(true);
            var task = new Task<VanillaInstaller.Instance>() {
                @Override protected VanillaInstaller.Instance call() throws Exception {
                    io.pclnt.minecraft.TaskIo.stage("vanilla-json", "下载原版 json 文件", -1, 1);
                    io.pclnt.minecraft.TaskIo.stage("vanilla-libraries", "下载原版支持库文件", -1, 1);
                    io.pclnt.minecraft.TaskIo.stage("vanilla-assets", "下载原版资源文件", -1, 1);
                    if (forgeRelease != null) {
                        String name = forgeRelease.distribution().title;
                        io.pclnt.minecraft.TaskIo.stage("forge-download", "下载 " + name + " 主文件", -1, 1);
                        io.pclnt.minecraft.TaskIo.stage("forge-analyze", "分析 " + name + " 支持库文件", -1, 1);
                        io.pclnt.minecraft.TaskIo.stage("forge-libraries", "下载 " + name + " 支持库文件", -1, 1);
                        io.pclnt.minecraft.TaskIo.stage("forge-install", "安装 " + name, -1, 1);
                    }
                    if (loader != null) {
                        String family = selectedLegacy ? "Legacy Fabric" : "Fabric";
                        io.pclnt.minecraft.TaskIo.stage("fabric-profile", "下载 " + family + " 安装配置", -1, 1);
                        io.pclnt.minecraft.TaskIo.stage("fabric-libraries", "下载 " + family + " 支持库文件", -1, 1);
                        if (api != null) io.pclnt.minecraft.TaskIo.stage("fabric-api", "下载 " + family + " API", -1, 1);
                    }
                    if (optiFineRelease != null) {
                        io.pclnt.minecraft.TaskIo.stage("optifine-download", "下载 OptiFine 主文件", -1, 1);
                        io.pclnt.minecraft.TaskIo.stage("optifine-install", "安装 OptiFine", -1, 1);
                    }
                    if (optiFabricRelease != null) io.pclnt.minecraft.TaskIo.stage("optifabric-download", "下载 OptiFabric", -1, 1);
                    if (liteRelease != null) {
                        io.pclnt.minecraft.TaskIo.stage("liteloader-install", "安装 LiteLoader", -1, 1);
                        io.pclnt.minecraft.TaskIo.stage("liteloader-libraries", "下载 LiteLoader 支持库文件", -1, 1);
                    }
                    io.pclnt.minecraft.TaskIo.stage("install-game", "安装游戏", -1, 1);
                    var cache = java.nio.file.Files.createDirectories(installer.root().resolve(".pcl-nt-cache"));
                    var temporary = java.nio.file.Files.createTempDirectory(cache, change == null ? "install-" : "modify-");
                    var stage = installer.stageInstance(temporary);
                    try {
                        var candidate = installSelected(stage);
                        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                        VanillaInstaller.Instance result;
                        if (change == null) {
                            result = InstanceMaintenance.publishNew(installer, installName, stage, candidate, isolate);
                        } else {
                            result = change.target();
                            InstanceMaintenance.replaceCore(installer, result, stage, candidate, isolate);
                        }
                        io.pclnt.minecraft.TaskIo.stage("install-game", "安装游戏", 1, 1);
                        return result;
                    } finally { cleanStage(temporary); }
                }

                private VanillaInstaller.Instance installSelected(VanillaInstaller targetInstaller) throws Exception {
                    var targetForge = new ForgeInstaller(client, targetInstaller);
                    var targetOptiFine = new OptiFineInstaller(client, targetInstaller);
                    var targetLite = new LiteLoaderInstaller(client, targetInstaller);
                    java.util.function.Predicate<VanillaInstaller.Instance> isolated = instance -> change != null || isolate;
                    if (liteRelease != null) return targetLite.install(version, liteRelease, forgeRelease, optiFineRelease,
                            isolated, this::updateProgress);
                    if (forgeRelease != null && optiFineRelease != null) {
                        return targetOptiFine.installWithForge(version, optiFineRelease, forgeRelease, this::updateProgress);
                    }
                    if (forgeRelease != null) {
                        return targetForge.install(version, forgeRelease, this::updateProgress);
                    }
                    if (optiFineRelease != null && loader != null) {
                        return optiFabric.install(targetInstaller, targetOptiFine, version, loader, selectedLegacy, api,
                                optiFineRelease, optiFabricRelease, isolated, this::updateProgress);
                    }
                    if (optiFineRelease != null) {
                        return targetOptiFine.install(version, optiFineRelease, this::updateProgress);
                    }
                    return loader == null ? targetInstaller.install(version, this::updateProgress)
                            : targetInstaller.installFabric(version, loader, api, isolated, this::updateProgress, selectedLegacy);
                }
            };
            progress.progressProperty().bind(task.progressProperty());
            Runnable resetInstallation = () -> {
                installing = false;
                if (change != null) modifying.accept(false);
                progress.progressProperty().unbind();
                items.setDisable(false);
                if (change == null) validation.refresh();
                else install.setDisable(false);
            };
            task.setOnSucceeded(done -> {
                resetInstallation.run();
                progress.setProgress(1);
                boolean selectInstalled = change == null && appearance.selectNewInstance.get();
                status.setText(change != null ? "实例核心已更新。" : selectInstalled
                        ? "安装完成。已将此版本设为启动版本。" : "安装完成。");
                var result = task.getValue();
                if (change == null) appearance.initializeIsolation(result.id(), isolate);
                if (change != null || selectInstalled) onInstalled.accept(result);
                notifications.post("已安装 " + result.id(), Notifications.Kind.SUCCESS);
            });
            task.setOnFailed(done -> {
                resetInstallation.run();
                progress.setProgress(0);
                var failure = task.getException();
                for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
                    if (cause instanceof InterruptedException) {
                        status.setText("安装已取消，可以重新开始。");
                        return;
                    }
                    if (cause instanceof VanillaInstaller.InsufficientSpace) {
                        status.setText("安装失败：" + message(cause));
                        if (view.getScene() != null) {
                            var switchFolder = new javafx.scene.control.ButtonType("切换游戏文件夹");
                            PclDialogs.openMessage(view, "磁盘空间不足", message(cause)
                                            + "\n可在版本选择的左侧添加或切换到有足够空间的游戏文件夹。",
                                    true, answer -> { if (answer == switchFolder) changeGameFolder.run(); },
                                    switchFolder, javafx.scene.control.ButtonType.CANCEL);
                        }
                        notifications.post("安装失败，游戏文件所在磁盘空间不足", Notifications.Kind.ERROR);
                        return;
                    }
                }
                status.setText("安装失败：" + message(failure));
                notifications.post("安装 Minecraft " + version.id() + " 失败", Notifications.Kind.ERROR);
            });
            task.setOnCancelled(done -> {
                resetInstallation.run();
                progress.setProgress(0);
                status.setText("安装已取消，可以重新开始。");
            });
            job = task;
            tasks.start(change == null ? installName + " 安装" : change.target().id() + (change.reset() ? " 重置" : " 修改"),
                    installName, task, false, change == null);
        });
        if (change == null && catalogList != null) {
            back.setOnAction(event -> switchSelection(layout, details, install, false));
            switchSelection(layout, details, install, true);
        } else {
            replace(layout);
        }
        loaderCards.stream().filter(card -> card.card.isVisible() || card.restoring).forEach(ComponentCard::request);
    }

    private void switchSelection(StackPane layout, ScrollPane details, FloatingPillButton install, boolean entering) {
        if (switching) return;
        switching = true;
        var outgoing = entering ? catalogList : details;
        var incoming = entering ? details : catalogList;
        int offset = entering ? 50 : -50;
        layout.setMouseTransparent(true);
        catalogList.setMouseTransparent(true);
        incoming.setOpacity(0);
        incoming.getContent().setTranslateX(offset);
        incoming.setVvalue(incoming.getVmin());
        if (entering) {
            view.getChildren().add(layout);
        } else {
            catalogList.setManaged(true);
            catalogList.setVisible(true);
        }

        // PCL-2 SelectPageSwitch: the 100 ms entrance delay follows the 100 ms exit group.
        // Move the scroll contents inside the viewport, keeping the floating action stationary.
        var motion = new ParallelTransition(
                UiMotion.track(outgoing.opacityProperty(), 0, 10, 70, Interpolator.LINEAR),
                UiMotion.track(outgoing.getContent().translateXProperty(), -offset, 10, 90, Interpolator.LINEAR),
                UiMotion.track(incoming.opacityProperty(), 1, 200, 70, Interpolator.LINEAR),
                UiMotion.track(incoming.getContent().translateXProperty(), 0, 200, 160, UiMotion.OUT_EXTRA_STRONG));
        if (!entering) motion.getChildren().add(install.exitMotion());
        motion.setOnFinished(event -> {
            if (entering) {
                catalogList.setVisible(false);
                catalogList.setManaged(false);
                layout.setMouseTransparent(false);
            } else {
                view.getChildren().remove(layout);
                catalogList.setMouseTransparent(false);
            }
            switching = false;
        });
        motion.play();
    }

    private static void cleanStage(java.nio.file.Path directory) {
        try (var paths = java.nio.file.Files.walk(directory)) {
            for (var path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) java.nio.file.Files.deleteIfExists(path);
        } catch (java.io.IOException failure) {
            System.getLogger(VanillaDownloadPage.class.getName()).log(System.Logger.Level.WARNING, "无法清理实例安装临时目录", failure);
        }
    }

    private PclCard gameChoice(VanillaCatalog.Version current, Modification change) {
        var rows = new VBox(3);
        var search = new TextField();
        search.setPromptText("搜索 Minecraft 版本");
        search.getStyleClass().add("account-input");
        var chooser = new VBox(8, PillSearch.wrap(search), rows);
        var card = PclCard.foldable("Minecraft", chooser, false);
        card.getStyleClass().add("install-component");
        card.pointRightWhenCollapsed();
        var header = new HBox(7, PclArtwork.block(gameBlock(current), 18), label(current.id(), "help-row-description"));
        header.setAlignment(Pos.CENTER_LEFT);
        card.setHeaderContent(header);
        Runnable filter = () -> {
            String query = search.getText().strip().toLowerCase(java.util.Locale.ROOT);
            rows.getChildren().setAll(modificationVersions.stream()
                    .filter(version -> version.id().toLowerCase(java.util.Locale.ROOT).contains(query))
                    .limit(32).map(version -> row(version.id(), version.category().title, gameBlock(version), () -> {
                        if (version.equals(current)) { card.setExpanded(false); return; }
                        modification = new Modification(change.target(), false, change.isolated(), java.util.Map.of());
                        showInstall(version);
                    })).toList());
            if (rows.getChildren().isEmpty()) rows.getChildren().add(label("无可用版本", "card-text"));
        };
        card.onExpand(filter);
        search.textProperty().addListener(ignored -> filter.run());
        if (change.reset()) card.setDisable(true);
        return card;
    }

    private static final class ComponentCard<T> {
        final PclCard card;
        final javafx.beans.property.ObjectProperty<T> selected = new javafx.beans.property.SimpleObjectProperty<>();
        final javafx.beans.property.BooleanProperty loading = new javafx.beans.property.SimpleBooleanProperty();
        private final VBox rows = new VBox(2);
        private final Label summary = label("未选择", "help-row-description");
        private final java.util.concurrent.Callable<java.util.List<T>> source;
        private final java.util.function.Function<T, String> name;
        private final String icon;
        private Task<java.util.List<T>> request;
        private java.util.List<T> cached;
        java.util.function.Predicate<T> filter = candidate -> true;
        boolean autoSelect;
        String emptyText = "未选择";
        boolean restoring;
        java.util.function.Predicate<T> restore;
        Runnable onClear = () -> {};

        ComponentCard(String title, String icon, java.util.function.Function<T, String> name,
                      java.util.concurrent.Callable<java.util.List<T>> source) {
            this.source = source;
            this.name = name;
            this.icon = icon;
            card = PclCard.foldable(title, rows, false);
            card.pointRightWhenCollapsed();
            var clear = TaskMonitor.iconButton("取消安装 " + title, "install-clear", 10, this::clear);
            clear.getStyleClass().add("install-clear");
            selected.addListener((observable, old, value) -> clear.setVisible(value != null || restoring));
            clear.setVisible(false);
            clear.managedProperty().bind(clear.visibleProperty());
            var detail = new HBox(7, PclArtwork.block(icon, 18), summary, clear);
            detail.setAlignment(Pos.CENTER_LEFT);
            card.setHeaderContent(detail);
            card.getStyleClass().add("install-component");
            card.onExpand(this::request);
            selected.addListener((observable, old, next) -> summary.setText(next == null ? emptyText : name.apply(next)));
        }

        void clear() {
            restoring = false;
            restore = null;
            selected.set(null);
            var header = (HBox) summary.getParent();
            header.getChildren().getLast().setVisible(false);
            if (!loading.get()) summary.setText(emptyText);
            onClear.run();
        }

        void restore(String version, java.util.function.Predicate<T> matches) {
            if (version == null) return;
            restoring = true;
            restore = matches;
            ((HBox) summary.getParent()).getChildren().getLast().setVisible(true);
        }

        void needsFabric() {
            if (request != null && loading.get()) {
                request.cancel();
            }
            loading.set(false);
            clear();
            summary.setText("需要安装 Fabric");
            card.setExpanded(false);
            card.setDisable(true);
        }

        void blocked(String reason) {
            summary.setText(reason);
            card.setExpanded(false);
            card.setDisable(true);
        }

        void request() {
            if (loading.get()) {
                return;
            }
            if (cached != null) {
                display(cached);
                return;
            }
            loading.set(true);
            summary.setText("获取中……");
            rows.getChildren().setAll(label("正在获取版本列表……", "card-text"));
            request = new Task<>() {
                @Override protected java.util.List<T> call() throws Exception {
                    return source.call();
                }
            };
            request.setOnSucceeded(event -> {
                cached = request.getValue();
                display(cached);
                loading.set(false);
            });
            request.setOnFailed(event -> {
                loading.set(false);
                summary.setText(restoring ? "已安装，获取版本失败" : "获取失败");
                rows.getChildren().setAll(label(message(request.getException()), "card-text"), button("重试", this::request));
            });
            Thread.startVirtualThread(request);
        }

        private void display(java.util.List<T> versions) {
            versions = versions.stream().filter(filter).toList();
            if (restore != null) versions.stream().filter(restore).findFirst().ifPresent(value -> {
                restoring = false;
                restore = null;
                selected.set(value);
            });
            if (autoSelect && !versions.isEmpty()) {
                autoSelect = false;
                selected.set(versions.getFirst());
            }
            summary.setText(selected.get() != null ? name.apply(selected.get()) : restoring ? "已安装" : versions.isEmpty() ? "无可用版本" : emptyText);
            if (versions.isEmpty()) {
                rows.getChildren().setAll(label("无可用版本", "card-text"));
                return;
            }
            rows.getChildren().setAll(versions.stream().map(version -> {
                String description = switch (version) {
                    case FabricMeta.Loader loader -> loader.stable() ? "稳定版" : "测试版";
                    case OptiFineInstaller.Release release -> (release.preview() ? "测试版" : "正式版")
                            + (!release.supportsForge() ? "，不兼容 Forge" : release.forgeVersion().isBlank()
                                    ? "，兼容 Forge" : "，兼容 Forge " + release.forgeVersion());
                    case LiteLoaderInstaller.Release release -> (release.preview() ? "测试版" : "稳定版") + " · "
                            + release.published().atZone(java.time.ZoneId.systemDefault()).toLocalDate();
                    case CommunityResources.File file -> (file.releaseType() == CommunityResources.ReleaseType.RELEASE ? "正式版" : "测试版")
                            + " · " + file.published().atZone(java.time.ZoneId.systemDefault()).toLocalDate();
                    default -> "点击选择";
                };
                return row(name.apply(version), description, icon, () -> {
                    restoring = false;
                    restore = null;
                    selected.set(version);
                    card.setExpanded(false);
                });
            }).toList());
        }

        void refreshRows() {
            if (cached != null) {
                display(cached);
            }
        }
    }

    private void replace(Node content) {
        view.getChildren().setAll(content);
    }

    private void run(Task<?> task) {
        job = task;
        Thread.startVirtualThread(task);
    }

    boolean isInstalling() {
        return installing;
    }

    private static StackPane center(PclCard card) {
        card.setMaxSize(350, PclCard.USE_PREF_SIZE);
        return new StackPane(card);
    }

    static Button button(String title, Runnable action) {
        var button = new Button(title);
        button.getStyleClass().add("outline-button");
        UiMotion.installPress(button);
        button.setOnAction(event -> action.run());
        return button;
    }

    static String message(Throwable error) {
        String description = error.getLocalizedMessage();
        return description == null || description.isBlank() ? error.getClass().getSimpleName() : description;
    }
}
