package io.pclnt.ui;

import io.pclnt.minecraft.LaunchOptions;
import io.pclnt.minecraft.InstanceMaintenance;
import io.pclnt.minecraft.CommunityResources.Kind;
import io.pclnt.minecraft.VanillaInstaller;
import io.pclnt.minecraft.VanillaInstaller.Instance;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Callable;
import java.util.function.Consumer;
import java.util.function.BooleanSupplier;
import javafx.application.HostServices;
import javafx.concurrent.Task;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ComboBox;
import javafx.scene.control.RadioButton;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.ToggleGroup;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;

import static io.pclnt.ui.LauncherController.*;
import static io.pclnt.ui.VanillaDownloadPage.button;

final class InstanceSettingsPage {
    record ExtraResources(Runnable downloadSchematicMod, Runnable chooseInstance,
                          Consumer<io.pclnt.minecraft.InstanceServers.Server> connect,
                          Consumer<AppearanceOptions.InstanceServerSettings> createServerProfile, Runnable globalSettings,
                          ResourceFavorites favorites,
                          java.util.function.BiConsumer<Kind, io.pclnt.minecraft.CommunityResources.Project> openLocalProject,
                          Runnable showTasks) {}
    private final Instance instance;
    private final AppearanceOptions options;
    private final HostServices links;
    private final Notifications notifications;
    private final Parent owner;
    private final VanillaInstaller installer;
    private final AppearanceOptions.InstanceLaunchSettings launch;
    private final Consumer<Instance> repair;
    private final BooleanSupplier instanceBusy;
    private final Consumer<Kind> browse;
    private final Consumer<Path> browseDatapacks;
    private final InstanceResourcesPage.DatapackServices datapackServices;
    private final java.util.function.BiConsumer<Path, io.pclnt.minecraft.CommunityResources.Project> browseDatapackProject;
    private final Consumer<Boolean> resourceWrite;
    private final Callable<Boolean> supportsQuickPlay;
    private final Consumer<String> quickPlay;
    private final Consumer<Instance> renamed;
    private final Runnable removed;
    private final Runnable testGame;
    private final Runnable exportScript;
    private final java.util.function.Function<Boolean, Node> modify;
    private final ExtraResources extraResources;

    InstanceSettingsPage(Instance instance, VanillaInstaller installer, AppearanceOptions options,
                         HostServices links, Notifications notifications, Parent owner, Consumer<Instance> repair,
                         BooleanSupplier instanceBusy, Consumer<Kind> browse, Consumer<Boolean> resourceWrite,
                         Callable<Boolean> supportsQuickPlay, Consumer<String> quickPlay, Consumer<Path> browseDatapacks,
                         InstanceResourcesPage.DatapackServices datapackServices,
                         java.util.function.BiConsumer<Path, io.pclnt.minecraft.CommunityResources.Project> browseDatapackProject,
                         Consumer<Instance> renamed, Runnable removed, Runnable testGame, Runnable exportScript,
                         java.util.function.Function<Boolean, Node> modify, ExtraResources extraResources) {
        this.instance = instance;
        this.installer = installer;
        this.options = options;
        this.links = links;
        this.notifications = notifications;
        this.owner = owner;
        this.repair = repair;
        this.instanceBusy = instanceBusy;
        this.browse = browse;
        this.browseDatapacks = browseDatapacks;
        this.datapackServices = datapackServices;
        this.browseDatapackProject = browseDatapackProject;
        this.resourceWrite = resourceWrite;
        this.supportsQuickPlay = supportsQuickPlay;
        this.quickPlay = quickPlay;
        this.renamed = renamed;
        this.removed = removed;
        this.testGame = testGame;
        this.exportScript = exportScript;
        this.modify = modify;
        this.extraResources = extraResources;
        launch = options.instanceLaunchSettings(instance.id());
    }

    Parent view() {
        var details = new ViewTransition(new StackPane(), ViewTransition.Type.CONTENT);
        var group = new ToggleGroup();
        var settingsView = settings();
        var modifyItem = SidebarItem.page("修改", "lucide/wrench", 18, group, () -> details.show(modify.apply(false)),
                "刷新", "lucide/refresh-cw", 14, () -> { if (available()) details.show(modify.apply(false)); });
        SettingsPage.bindVisible(modifyItem, options.visible(AppearanceOptions.MODIFY));
        var overview = SidebarItem.page("概览", "lucide/layout-dashboard", 18, group, () -> details.show(overview(() -> {
            if (!modifyItem.isVisible()) return;
            group.selectToggle(modifyItem.toggle());
            details.show(modify.apply(true));
        })));
        var settings = SidebarItem.page("设置", "lucide/settings", 18, group, () -> details.show(settingsView),
                "初始化本页设置", "lucide/rotate-ccw", 14, this::reset);
        var exportView = new java.util.concurrent.atomic.AtomicReference<Node>();
        var export = SidebarItem.page("导出", "lucide/package", 18, group, () -> {
            if (exportView.get() == null) exportView.set(exportPack());
            details.show(exportView.get());
        }, "刷新", "lucide/refresh-cw", 14, () -> {
            if (available()) {
                exportView.set(exportPack());
                details.show(exportView.get());
            }
        });
        var savesPage = new java.util.concurrent.atomic.AtomicReference<InstanceSavesPage>();
        var saves = SidebarItem.page("存档", "lucide/globe", 18, group, () -> {
            var page = new InstanceSavesPage(instance.directory(), gameDirectory(), links, notifications,
                    instanceBusy, resourceWrite, supportsQuickPlay, quickPlay, details::show, browseDatapacks,
                    datapackServices, browseDatapackProject);
            savesPage.set(page);
            details.show(page.view(() -> browse.accept(Kind.WORLD)));
        }, "刷新存档", "lucide/refresh-cw", 14, () -> {
            if (savesPage.get() != null) savesPage.get().reload();
        });
        var screenshots = new java.util.concurrent.atomic.AtomicReference<InstanceScreenshotsPage>();
        var gallery = SidebarItem.page("截图", "lucide/image", 18, group, () -> {
            var page = new InstanceScreenshotsPage(gameDirectory(), links, notifications);
            screenshots.set(page);
            details.show(page.view());
        }, "刷新截图", "lucide/refresh-cw", 14, () -> {
            if (screenshots.get() != null) screenshots.get().reload();
        });
        var mods = managedResource("模组", "lucide/puzzle", Kind.MOD, details, group);
        var packs = managedResource("资源包", "lucide/layers", Kind.RESOURCEPACK, details, group);
        var shaders = managedResource("光影包", "lucide/sparkles", Kind.SHADER, details, group);
        var tabs = new java.util.ArrayList<>(List.of(settings, modifyItem, export, saves, gallery, mods, packs, shaders));
        var heading = label("游戏资源", "instance-sidebar-heading");
        var sidebar = sidebar(label("游戏本体", "instance-sidebar-heading"), overview, settings, modifyItem, export, heading,
                saves, gallery, mods, packs, shaders);
        if (extraResources != null) {
            var diagrams = new java.util.concurrent.atomic.AtomicReference<InstanceSchematicsPage>();
            var servers = new java.util.concurrent.atomic.AtomicReference<InstanceServersPage>();
            var extra = List.of(
                    SidebarItem.page("投影原理图", "lucide/file-box", 17, group, () -> {
                        var page = new InstanceSchematicsPage(gameDirectory(), instance.id(), owner, notifications, instanceBusy,
                                resourceWrite, extraResources.downloadSchematicMod(), extraResources.chooseInstance());
                        diagrams.set(page);
                        details.show(page.view());
                    }, "刷新", "lucide/refresh-cw", 14, () -> {
                        if (diagrams.get() != null) diagrams.get().refresh();
                    }),
                    SidebarItem.page("服务器", "lucide/server", 17, group, () -> {
                        var page = new InstanceServersPage(gameDirectory(), owner, notifications, extraResources.connect(),
                                instanceBusy, resourceWrite);
                        servers.set(page);
                        details.show(page.view());
                    }, "刷新", "lucide/refresh-cw", 14, () -> {
                        if (servers.get() != null) servers.get().refresh();
                    }));
            sidebar.getChildren().addAll(extra);
            tabs.addAll(extra);
        }
        for (int index = 0; index < tabs.size(); index++) {
            var tab = tabs.get(index);
            if (tab != modifyItem) SettingsPage.bindVisible(tab, options.visible(AppearanceOptions.INSTANCE_ROWS.get(index)));
        }
        var resourceTabs = tabs.subList(3, tabs.size()).stream().map(Node::visibleProperty).toList();
        SettingsPage.bindVisible(heading, javafx.beans.binding.Bindings.createBooleanBinding(
                () -> resourceTabs.stream().anyMatch(javafx.beans.value.ObservableBooleanValue::get),
                resourceTabs.toArray(javafx.beans.Observable[]::new)));
        sidebar.getStyleClass().add("pcl-sidebar");
        var scroll = new SpringScrollPane(sidebar);
        scroll.setMinHeight(0);
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroll.getStyleClass().addAll("section-scroll", "instance-settings-sidebar");
        tabs.addFirst(overview);
        SidebarItem.showVisiblePage(tabs, group, () -> details.show(new javafx.scene.layout.Region()));
        return section(scroll, details.host());
    }

    private Node exportPack() {
        var java = launch.javaPath().get().isBlank() ? options.launchJava.get() : launch.javaPath().get();
        return new InstanceExportPage(instance, installer, gameDirectory(), java, options.description(instance.id()),
                options.directory, notifications, owner, instanceBusy, resourceWrite, datapackServices,
                extraResources == null ? () -> {} : extraResources.showTasks()).view();
    }

    private SidebarItem managedResource(String name, String icon, Kind kind, ViewTransition details, ToggleGroup group) {
        var activePage = new java.util.concurrent.atomic.AtomicReference<InstanceModsPage>();
        return SidebarItem.page(name, icon, 18, group, () -> {
            var monitor = datapackServices == null ? null : datapackServices.tasks();
            var catalog = datapackServices == null ? null : datapackServices.catalog();
            var resources = new InstanceModsPage(gameDirectory(), kind, owner, notifications, instanceBusy, resourceWrite,
                    monitor, catalog, () -> installer.describe(instance), () -> kind != Kind.MOD
                    || !launch.disableModUpdate().get() && options.isVisible(AppearanceOptions.MOD_UPDATE),
                    extraResources == null ? null : project -> extraResources.openLocalProject().accept(kind, project),
                    extraResources == null ? null : extraResources.favorites(), options.localResourceNameStyle::get,
                    () -> installer.modRuntime(instance));
            details.show(resources.view(() -> browse.accept(kind), details::show));
            activePage.set(resources);
        }, "刷新", "lucide/refresh-cw", 14, () -> {
            if (activePage.get() != null) activePage.get().refresh();
        });
    }

    private Node overview(Runnable resetInstance) {
        Node info;
        String defaultDescription = "";
        var previewDetails = label("", "help-row-description");
        var instanceDetails = new FlowPane(8, 6);
        instanceDetails.getChildren().add(launchCount());
        var icon = PclArtwork.instanceIcon(instance, options.instanceIcon(instance.id()), "Grass", 32);
        var automaticIcon = "Grass";
        try {
            var metadata = installer.describe(instance);
            instanceDetails.getChildren().add(instanceInfo("Minecraft", metadata.gameVersion(), "Grass"));
            var components = InstanceMaintenance.components(installer, instance);
            for (String loader : metadata.loaders()) {
                String block = switch (loader) {
                    case "Forge" -> "Anvil";
                    case "OptiFine" -> "GrassPath";
                    case "LiteLoader" -> "Egg";
                    case "Legacy Fabric" -> "Fabric";
                    default -> loader;
                };
                instanceDetails.getChildren().add(instanceInfo(loader, components.getOrDefault(loader, "已安装"), block));
            }
            automaticIcon = PclArtwork.instanceBlock(metadata);
            icon.setImage(PclArtwork.instanceIcon(instance, options.instanceIcon(instance.id()), automaticIcon, 32).getImage());
            String loaders = metadata.loaders().isEmpty() ? "" : " · " + String.join(" / ", metadata.loaders());
            defaultDescription = "Minecraft " + metadata.gameVersion() + loaders;
            String description = options.description(instance.id());
            previewDetails.setText(description.isBlank() ? defaultDescription : description);
            var preview = new HBox(10, icon, new VBox(2, label(instance.id(), "version-row-title"), previewDetails));
            preview.setMinHeight(42);
            preview.setAlignment(Pos.CENTER_LEFT);
            info = preview;
        } catch (IOException | com.google.gson.JsonParseException error) {
            info = label("无法读取实例信息：" + VanillaDownloadPage.message(error), "card-text");
        }
        var favorite = actionButton(favoriteText(), () -> {});
        var autogeneratedDescription = defaultDescription;
        favorite.setOnAction(event -> {
            options.favorite(instance.id(), !options.favorite(instance.id()));
            favorite.setText(favoriteText());
        });
        var personalize = overviewActions(actionButton("修改实例名", this::rename), actionButton("修改实例描述", () ->
                PclDialogs.input(owner, "修改实例描述", "", options.description(instance.id()), value -> true)
                        .ifPresent(value -> {
                            options.description(instance.id(), value);
                            previewDetails.setText(value.isBlank() ? autogeneratedDescription : value);
                        })), favorite);
        var shortcuts = overviewActions(openButton("实例文件夹", instance.directory()),
                openButton("存档文件夹", gameDirectory().resolve("saves")),
                openButton("模组文件夹", gameDirectory().resolve("mods")));
        var delete = actionButton("删除实例", () -> {});
        delete.getStyleClass().add("danger-button");
        var permanently = new javafx.beans.property.SimpleBooleanProperty();
        delete.addEventFilter(javafx.scene.input.MouseEvent.MOUSE_PRESSED, event -> permanently.set(event.isShiftDown()));
        delete.addEventFilter(javafx.scene.input.KeyEvent.KEY_PRESSED, event -> permanently.set(event.isShiftDown()));
        delete.setOnAction(event -> {
            boolean shift = permanently.get();
            permanently.set(false);
            delete.setDisable(true);
            try {
                remove(shift);
            } finally {
                delete.setDisable(false);
            }
        });
        var reset = actionButton("重置", () -> { if (available()) resetInstance.run(); });
        SettingsPage.bindVisible(reset, options.visible(AppearanceOptions.MODIFY));
        var management = overviewActions(actionButton("导出启动脚本", exportScript), actionButton("测试游戏", testGame),
                actionButton("补全文件", () -> repair.accept(instance)), reset, delete, actionButton("修补核心", this::patchCore));
        var preview = PclCard.fixed("", info);
        preview.getStyleClass().add("instance-overview-preview");
        var information = PclCard.fixed("实例信息", instanceDetails);
        information.getStyleClass().add("instance-overview-info");
        var properties = new GridPane();
        properties.setVgap(9);
        var fieldColumn = new ColumnConstraints();
        fieldColumn.setHgrow(Priority.ALWAYS);
        properties.getColumnConstraints().addAll(new ColumnConstraints(), fieldColumn);
        var iconLabel = label("图标", "card-text");
        var categoryLabel = label("分类", "card-text");
        GridPane.setMargin(iconLabel, new Insets(0, 25, 0, 0));
        GridPane.setMargin(categoryLabel, new Insets(0, 25, 0, 0));
        properties.addRow(0, iconLabel, iconChoice(icon, automaticIcon));
        properties.addRow(1, categoryLabel, categoryChoice());
        var display = new VBox(15, properties, personalize);
        personalize.setPadding(new Insets(0, 0, 7, 0));
        shortcuts.setPadding(new Insets(2, 0, 7, 0));
        management.setPadding(new Insets(2, 0, 7, 0));
        var page = content(preview, information, PclCard.fixedBody("个性化", display),
                PclCard.fixedBody("快捷方式", shortcuts), PclCard.fixedBody("高级管理", management));
        page.getStyleClass().add("instance-overview");
        return page;
    }

    private static FlowPane overviewActions(Node... actions) {
        var row = new FlowPane(20, 7, actions);
        row.getStyleClass().add("instance-overview-actions");
        return row;
    }


    private Node instanceInfo(String title, String detail, String block) {
        var info = new HBox(8, PclArtwork.block(block, 24), new VBox(2, label(title, "card-text"), label(detail, "help-row-description")));
        info.setAlignment(javafx.geometry.Pos.CENTER_LEFT);
        info.setMinWidth(140);
        return info;
    }

    private Node launchCount() {
        var count = options.instanceLaunchCount(installer.root(), instance.id());
        var off = PclArtwork.blockImage("RedstoneLampOff");
        var on = PclArtwork.blockImage("RedstoneLampOn");
        var lamp = PclArtwork.block("RedstoneLampOff", 24);
        var button = new javafx.scene.control.Button(null, lamp);
        button.setId("instanceLaunchLamp");
        button.setAccessibleText("启动次数红石灯");
        button.setMinSize(24, 24);
        button.setMaxSize(24, 24);
        button.getStyleClass().add("instance-launch-count-icon");
        var timer = new javafx.animation.PauseTransition(javafx.util.Duration.seconds(2.5));
        Runnable refresh = () -> lamp.setImage(count.get() > 0 ? on : off);
        timer.setOnFinished(event -> refresh.run());
        button.setOnAction(event -> {
            if (count.get() != 0) return;
            lamp.setImage(on);
            timer.playFromStart();
        });
        var number = label("", "help-row-description");
        number.textProperty().bind(count.map(value -> value.intValue() == 0 ? "从未启动" : "已启动 " + value + " 次"));
        javafx.beans.InvalidationListener changed = ignored -> refresh.run();
        button.sceneProperty().addListener((observable, old, scene) -> {
            if (old != null) {
                count.removeListener(changed);
                timer.stop();
            }
            if (scene != null) {
                count.addListener(changed);
                refresh.run();
            }
        });
        var item = new HBox(8, button, new VBox(2, label("启动次数", "card-text"), number));
        item.setAlignment(Pos.CENTER_LEFT);
        item.setMinWidth(140);
        return item;
    }

    private String favoriteText() { return options.favorite(instance.id()) ? "取消收藏" : "加入收藏夹"; }

    private record Logo(String text, String key) { @Override public String toString() { return text; } }
    private static final List<Logo> LOGOS = List.of(new Logo("自动", ""), new Logo("自定义", "custom"),
            new Logo("圆石", "Cobblestone"), new Logo("命令方块", "CommandBlock"), new Logo("金块", "GoldBlock"),
            new Logo("草方块", "Grass"), new Logo("土径", "GrassPath"), new Logo("铁砧", "Anvil"),
            new Logo("红石块", "RedstoneBlock"), new Logo("红石灯（开）", "RedstoneLampOn"), new Logo("红石灯（关）", "RedstoneLampOff"),
            new Logo("鸡蛋", "Egg"), new Logo("布料（Fabric）", "Fabric"), new Logo("方格（Quilt）", "Quilt"),
            new Logo("狐狸（NeoForge）", "NeoForge"), new Logo("Cleanroom", "Cleanroom"));

    private ComboBox<Logo> iconChoice(javafx.scene.image.ImageView preview, String fallback) {
        var choice = new ComboBox<Logo>(javafx.collections.FXCollections.observableArrayList(LOGOS));
        choice.getStyleClass().add("account-input");
        choice.setMaxWidth(Double.MAX_VALUE);
        choice.setCellFactory(list -> logoCell(fallback));
        choice.setButtonCell(logoCell(fallback));
        choice.getSelectionModel().select(savedLogo());
        choice.setOnAction(event -> {
            var icon = choice.getValue();
            if (icon == null || icon.equals(savedLogo())) return;
            if (icon.key().equals("custom") && !chooseCustomIcon()) {
                choice.getSelectionModel().select(savedLogo());
                return;
            }
            options.instanceIcon(instance.id(), icon.key());
            preview.setImage(PclArtwork.instanceIcon(instance, icon.key(), fallback, 32).getImage());
        });
        return choice;
    }

    private Logo savedLogo() {
        return LOGOS.stream().filter(logo -> logo.key().equals(options.instanceIcon(instance.id()))).findFirst().orElse(LOGOS.getFirst());
    }

    private javafx.scene.control.ListCell<Logo> logoCell(String fallback) {
        return new javafx.scene.control.ListCell<>() {
            @Override protected void updateItem(Logo logo, boolean empty) {
                super.updateItem(logo, empty);
                setText(empty || logo == null ? null : logo.text());
                setGraphic(empty || logo == null ? null : PclArtwork.instanceIcon(instance, logo.key(), fallback, 18));
            }
        };
    }

    private boolean chooseCustomIcon() {
        var picker = new FileChooser();
        picker.setTitle("选择图片");
        picker.getExtensionFilters().add(new FileChooser.ExtensionFilter("常用图片文件", "*.png", "*.jpg", "*.jpeg", "*.gif"));
        var file = picker.showOpenDialog(owner.getScene().getWindow());
        if (file == null) return false;
        try {
            if (Files.size(file.toPath()) > 20L * 1024 * 1024) throw new IOException("图片大小不能超过 20 MB");
            var image = new javafx.scene.image.Image(file.toURI().toASCIIString(), 128, 128, true, true);
            if (image.isError() || image.getWidth() <= 0) throw new IOException("无法读取所选图片");
            var path = InstanceMaintenance.checkedDirectory(installer, instance).resolve("PCL");
            Files.createDirectories(path);
            if (!Files.isDirectory(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)) throw new IOException("PCL 目录无效");
            var staged = Files.createTempFile(path, "logo-", ".tmp");
            try {
                Files.copy(file.toPath(), staged, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                Files.move(staged, path.resolve("Logo.png"), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            } finally { Files.deleteIfExists(staged); }
            return true;
        } catch (IOException error) {
            notifications.post("无法更改实例图标：" + VanillaDownloadPage.message(error), Notifications.Kind.ERROR);
            return false;
        }
    }

    private ComboBox<String> categoryChoice() {
        var choice = new ComboBox<String>();
        choice.getStyleClass().add("account-input");
        choice.setMaxWidth(Double.MAX_VALUE);
        choice.getItems().addAll("自动", "从实例列表中隐藏", "可安装模组的实例", "常规实例", "不常用实例", "愚人节版本");
        choice.getSelectionModel().select(options.instanceCategory(instance.id()));
        choice.setOnAction(event -> {
            int index = choice.getSelectionModel().getSelectedIndex();
            if (index < 0 || index == options.instanceCategory(instance.id())) return;
            if (index == 1 && !PclDialogs.confirm(owner, "隐藏实例提示", "确认从实例列表隐藏此实例？在版本选择页按 F11 可以查看隐藏的实例。")) {
                choice.getSelectionModel().select(options.instanceCategory(instance.id()));
                return;
            }
            options.instanceCategory(instance.id(), index);
        });
        return choice;
    }

    private void rename() {
        if (!available()) return;
        PclDialogs.input(owner, "修改实例名", "", instance.id(), InstanceMaintenance::validName)
                .filter(name -> !name.equals(instance.id())).ifPresent(name -> edit("重命名", () ->
                        InstanceMaintenance.rename(installer, instance, name), result -> {
                            options.renameInstance(installer.root(), instance.id(), result.id());
                            renamed.accept(result);
                        }));
    }

    private void remove(boolean permanently) {
        boolean isolated = launch.isolated().get();
        if (!available() || !PclDialogs.confirm(owner, "删除实例", permanently
                ? "永久删除「" + instance.id() + "」及其文件？此操作无法撤销。" : "将「" + instance.id() + "」移入回收站？"
                + (isolated ? "该实例内的存档、模组和设置会一同移入。" : "共享的存档和模组文件夹会保留。"),
                permanently || isolated)) return;
        edit("删除实例", () -> {
            var path = InstanceMaintenance.checkedDirectory(installer, instance);
            if (permanently) {
                try (var files = Files.walk(path)) {
                    for (var file : files.sorted(java.util.Comparator.reverseOrder()).toList()) Files.delete(file);
                }
                return null;
            }
            if (!java.awt.Desktop.isDesktopSupported() || !java.awt.Desktop.getDesktop().isSupported(java.awt.Desktop.Action.MOVE_TO_TRASH)
                    || !java.awt.Desktop.getDesktop().moveToTrash(path.toFile())) throw new IOException("系统无法将实例移入回收站");
            return null;
        }, ignored -> removed.run());
    }

    private void patchCore() {
        if (!available() || !PclDialogs.confirm(owner, "修补核心", "将所选补丁合并到「" + instance.id() + "」的游戏核心？原核心会备份。")) return;
        var picker = new FileChooser();
        picker.setTitle("选择核心补丁");
        picker.getExtensionFilters().add(new FileChooser.ExtensionFilter("核心补丁", "*.jar", "*.zip"));
        var file = picker.showOpenDialog(owner.getScene().getWindow());
        if (file != null) edit("修补核心", () -> { InstanceMaintenance.patch(installer, instance, file.toPath()); return null; }, ignored -> {});
    }

    private boolean available() {
        if (!instanceBusy.getAsBoolean()) return true;
        notifications.post("请等待当前游戏、安装或补全任务结束。", Notifications.Kind.INFO);
        return false;
    }

    private <T> void edit(String action, Callable<T> work, Consumer<T> complete) {
        if (!available()) return;
        resourceWrite.accept(true);
        var task = new Task<T>() { @Override protected T call() throws Exception { return work.call(); } };
        task.setOnSucceeded(event -> {
            resourceWrite.accept(false);
            complete.accept(task.getValue());
            notifications.post(action + "成功", Notifications.Kind.SUCCESS);
        });
        task.setOnFailed(event -> {
            resourceWrite.accept(false);
            notifications.post(action + "失败：" + VanillaDownloadPage.message(task.getException()), Notifications.Kind.ERROR);
        });
        Thread.startVirtualThread(task);
    }

    private static javafx.scene.control.Button actionButton(String text, Runnable run) {
        var action = button(text, run);
        action.setMinWidth(140);
        return action;
    }

    private Node settings() {
        var group = new ToggleGroup();
        var choices = new HBox(14);
        var titles = List.of("自动配置", "自定义", "跟随全局设置");
        for (int index : new int[]{2, 0, 1}) {
            var radio = new RadioButton(titles.get(index));
            radio.setToggleGroup(group);
            radio.setUserData(index);
            radio.setSelected(launch.memoryMode().get() == index);
            AppearanceControlMotion.install(radio);
            choices.getChildren().add(radio);
        }
        group.selectedToggleProperty().addListener((observable, old, selected) -> {
            if (selected != null) launch.memoryMode().set((int) selected.getUserData());
        });
        var inherited = (RadioButton) choices.getChildren().getFirst();
        // Reset keeps the displayed setting and the persisted override in sync.
        launch.memoryMode().addListener((observable, old, value) -> {
            if (value.intValue() == 2) inherited.setSelected(true);
        });
        var memory = SettingsPage.slider("最大内存（-Xmx）", launch.memory(), 49, 1,
                value -> String.format(Locale.ROOT, "%.1f GB", LaunchOptions.customGigabytes(value)));
        memory.disableProperty().bind(launch.memoryMode().isNotEqualTo(1));
        var initial = SettingsPage.initialMemorySlider(launch.initialMemory(), launch.memory());
        var customInitial = javafx.beans.binding.Bindings.createBooleanBinding(() -> SettingsPage.hasCustomInitialMemory(
                launch.jvmArguments().get().isBlank() ? options.launchJvmArgs.get() : launch.jvmArguments().get()),
                launch.jvmArguments(), options.launchJvmArgs);
        initial.disableProperty().bind(launch.memoryMode().isNotEqualTo(1).or(options.launchLockMemory).or(customInitial));
        var jvm = new javafx.scene.control.TextArea();
        jvm.getStyleClass().add("account-input");
        jvm.setPromptText("跟随全局设置");
        jvm.setWrapText(true);
        jvm.setPrefHeight(100);
        jvm.textProperty().bindBidirectional(launch.jvmArguments());
        var args = SettingsPage.text(launch.gameArguments(), "跟随全局设置");
        var dismissed = options.isolationHintDismissed;
        var closeHint = TaskMonitor.iconButton("不再显示", "lucide/x", 13, () -> dismissed.set(true));
        closeHint.setMinSize(20, 20);
        closeHint.setPrefSize(20, 20);
        closeHint.setMaxSize(20, 20);
        var isolatedHint = hint("这些设置只对该游戏实例生效，不影响其他实例。", "blue", closeHint);
        isolatedHint.setId("instanceIsolationHint");
        SettingsPage.bindVisible(isolatedHint, launch.isolated().and(dismissed.not()));
        var warning = hint("你给游戏分配的内存过多，这可能引发游戏崩溃。建议优先考虑「自动分配」选项！", "yellow");
        warning.setId("instanceMemoryWarning");
        var memoryOverLimit = javafx.beans.binding.Bindings.createBooleanBinding(() -> {
            boolean inherit = launch.memoryMode().get() == 2;
            int mode = inherit ? options.launchMemoryMode.get() : launch.memoryMode().get();
            int amount = inherit ? options.launchMemory.get() : launch.memory().get();
            String custom = launch.jvmArguments().get().isBlank() ? options.launchJvmArgs.get() : launch.jvmArguments().get();
            int configured = mode == 1 ? (int) (LaunchOptions.customGigabytes(amount) * 1024) : 0;
            return LaunchOptions.configuredMaximumMiB(custom, configured) * 1048576.0 > LaunchOptions.totalMemory() * .75;
        }, launch.memoryMode(), launch.memory(), options.launchMemoryMode, options.launchMemory, launch.jvmArguments(),
                options.launchJvmArgs);
        SettingsPage.bindVisible(warning, memoryOverLimit);
        var classpath = SettingsPage.text(launch.classpath(), "");
        classpath.setTooltip(new javafx.scene.control.Tooltip("需要使用绝对路径。若有多个，请以半角分号分隔。"));
        var advanced = new VBox(9, SettingsPage.field("JVM 参数", jvm), SettingsPage.field("游戏参数", args),
                SettingsPage.field("Classpath 头部附加", classpath),
                SettingsPage.preLaunchField(launch.preLaunchCommand(), launch.preLaunchWait()),
                SettingsPage.check("关闭模组更新功能", launch.disableModUpdate()),
                SettingsPage.check("忽略 Java 兼容性警告", launch.ignoreJavaCompatibility()),
                SettingsPage.check("使用调试 Log4j 配置", launch.debugLogging()));
        var global = button("打开全局启动设置", () -> { if (extraResources != null) extraResources.globalSettings().run(); });
        global.getStyleClass().add("pcl-icon-text-button");
        PclArtwork.setIcon(global, "lucide/arrow-right", 14);
        var more = new HBox(global);
        more.setAlignment(Pos.CENTER);
        return content(isolatedHint, PclCard.fixed("启动选项", SettingsPage.field("实例隔离", isolationChoice()),
                        SettingsPage.windowTitleField(launch.title(), launch.defaultTitle()),
                        SettingsPage.versionInfoField(launch.info(), "跟随全局设置"),
                        JavaPicker.field("Java", "跟随全局设置", launch.javaPath(), installer::root)),
                PclCard.fixed("游戏内存", warning, choices, memory, initial,
                        SettingsPage.instanceMemoryOptimization(launch.memoryOptimization())),
                serverSettings(), PclCard.foldable("高级启动选项", advanced, false), more);
    }

    private PclCard serverSettings() {
        var server = launch.server();
        var modes = new ComboBox<String>();
        modes.setId("instanceServerLoginMode");
        modes.getStyleClass().add("account-input");
        modes.getItems().setAll("无限制", "仅正版验证", "仅第三方验证（Authlib-Injector）",
                "正版验证与第三方验证（Authlib-Injector）");
        modes.getSelectionModel().select(server.mode().get());
        modes.getSelectionModel().selectedIndexProperty().addListener((ignored, old, value) -> {
            if (value.intValue() >= 0) server.mode().set(value.intValue());
        });
        server.mode().addListener((ignored, old, value) -> modes.getSelectionModel().select(value.intValue()));
        modes.disableProperty().bind(server.locked());
        var api = SettingsPage.text(server.api(), "Yggdrasil API 认证服务器的完整地址");
        api.focusedProperty().addListener((ignored, old, focused) -> {
            if (focused || api.getText().isBlank()) return;
            try {
                server.api().set(io.pclnt.minecraft.Yggdrasil.server(api.getText()).toString());
            } catch (IllegalArgumentException invalid) {
                // Keep incomplete input visible while the user edits it.
            }
        });
        var register = SettingsPage.text(server.register(), "注册账号的网页地址，如 https://xxxxx.xxx/auth/register");
        var name = SettingsPage.text(server.name(), "显示在登录页面的服务器名称");
        var authentication = new VBox(8, SettingsPage.field("目标验证服务器", api), SettingsPage.field("注册链接", register),
                SettingsPage.field("服务器名称", name));
        authentication.disableProperty().bind(server.locked());
        var authVisible = server.mode().greaterThanOrEqualTo(2);
        SettingsPage.bindVisible(authentication, authVisible);
        var lockHint = hint("当前实例的验证方式已锁定，无法再次更改。请使用要求的验证方式启动游戏。", "yellow");
        SettingsPage.bindVisible(lockHint, server.locked());
        var insecure = hint("使用 HTTP 可能明文传输登录密码。请使用 HTTPS 验证服务器。", "yellow");
        SettingsPage.bindVisible(insecure, authVisible.and(javafx.beans.binding.Bindings.createBooleanBinding(
                () -> server.api().get().strip().regionMatches(true, 0, "http://", 0, 7), server.api())));
        var autoJoin = SettingsPage.text(server.autoJoin(), "");
        autoJoin.setTooltip(new javafx.scene.control.Tooltip("打开 Minecraft 后自动进入指定服务器。地址可以包含端口。"));
        var littleSkin = actionButton("设置为 LittleSkin", () -> {
            String little = "https://littleskin.cn/api/yggdrasil";
            if (!server.api().get().isBlank() && !server.api().get().equals(little)
                    && !PclDialogs.confirm(owner, "设置覆盖确认", "即将把第三方登录设置覆盖为 LittleSkin 登录。是否继续？")) return;
            server.api().set(little);
            server.register().set("https://littleskin.cn/auth/register");
            server.name().set("LittleSkin 登录");
        });
        littleSkin.getStyleClass().add("accent-button");
        var lock = actionButton("锁定验证方式", () -> {
            if (validServerApi(server.api().get()) && PclDialogs.confirm(owner, "锁定验证方式确认",
                    "锁定之后，将无法再更改此实例的验证方式要求。是否继续？", true)) {
                server.locked().set(true);
                options.flush();
            }
        });
        lock.getStyleClass().add("danger-button");
        var create = actionButton("新建档案", () -> {
            if (extraResources != null) extraResources.createServerProfile().accept(server);
        });
        SettingsPage.bindVisible(littleSkin, server.locked().not());
        SettingsPage.bindVisible(lock, server.locked().not());
        var validApi = javafx.beans.binding.Bindings.createBooleanBinding(() -> validServerApi(server.api().get()), server.api());
        lock.disableProperty().bind(validApi.not());
        create.disableProperty().bind(validApi.not());
        var actions = overviewActions(littleSkin, lock, create);
        SettingsPage.bindVisible(actions, authVisible);
        return PclCard.fixed("服务器", lockHint, SettingsPage.field("限制验证方式", modes), authentication, insecure,
                SettingsPage.field("自动进入服务器", autoJoin), actions);
    }

    private static boolean validServerApi(String address) {
        try {
            io.pclnt.minecraft.Yggdrasil.server(address);
            return true;
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    private static HBox hint(String text, String color, Node... actions) {
        var message = label(text, "card-text");
        message.setWrapText(true);
        message.setMinWidth(0);
        HBox.setHgrow(message, Priority.ALWAYS);
        var banner = new HBox(8, message);
        banner.getChildren().addAll(actions);
        banner.getStyleClass().addAll("instance-setting-hint", "instance-setting-hint-" + color);
        banner.setAlignment(Pos.CENTER_LEFT);
        banner.setMinHeight(30);
        return banner;
    }

    private Path gameDirectory() {
        return installer.gameDirectory(instance, launch.isolated().get());
    }

    private ComboBox<String> isolationChoice() {
        var choice = new ComboBox<String>();
        choice.setId("instanceIsolation");
        choice.getStyleClass().add("account-input");
        choice.getItems().addAll("启用", "禁用");
        choice.getSelectionModel().select(launch.isolated().get() ? 0 : 1);
        choice.setOnAction(event -> {
            int selection = choice.getSelectionModel().getSelectedIndex();
            boolean isolated = selection == 0;
            if (selection < 0 || isolated == launch.isolated().get()) return;
            if (instanceBusy.getAsBoolean()) {
                choice.getSelectionModel().select(launch.isolated().get() ? 0 : 1);
                notifications.post("请等待当前游戏、安装或补全任务结束。", Notifications.Kind.INFO);
                return;
            }
            choice.setDisable(true);
            PclDialogs.openMessage(owner, "实例隔离",
                    "更改实例隔离后，游戏会从新的目录读取存档、模组和设置。原有文件留在原目录，可手动迁移或恢复原设置。",
                    false, result -> {
                if (result == ButtonType.OK && !instanceBusy.getAsBoolean()) {
                    launch.isolated().set(isolated);
                }
                choice.getSelectionModel().select(launch.isolated().get() ? 0 : 1);
                choice.setDisable(false);
            }, ButtonType.OK, ButtonType.CANCEL);
        });
        return choice;
    }

    private Node openButton(String name, Path path) {
        return actionButton(name, () -> {
            try {
                if (!Files.isDirectory(instance.directory())) throw new IOException("实例目录已移动或删除");
                Files.createDirectories(path);
                FileManager.open(path);
            } catch (IOException error) {
                notifications.post("无法打开文件夹：" + VanillaDownloadPage.message(error), Notifications.Kind.ERROR);
            }
        });
    }

    private void reset() {
        if (PclDialogs.confirm(owner, "初始化确认", "是否要初始化该实例的独立设置？")) {
            launch.reset();
        }
    }
}
