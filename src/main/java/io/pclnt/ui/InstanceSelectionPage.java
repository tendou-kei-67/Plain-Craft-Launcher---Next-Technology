package io.pclnt.ui;

import io.pclnt.minecraft.VanillaInstaller;
import io.pclnt.minecraft.VanillaInstaller.Instance;
import java.awt.Desktop;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Supplier;
import javafx.application.HostServices;
import javafx.concurrent.Task;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Parent;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.MenuItem;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.TextField;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Tooltip;
import javafx.scene.input.ContextMenuEvent;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;

import static io.pclnt.ui.LauncherController.*;

final class InstanceSelectionPage {
    private enum Category {
        FAVORITES("收藏夹"), MODIFIED("可安装模组的实例"), REGULAR("常规实例"),
        LESS_USED("不常用实例"), APRIL_FOOLS("愚人节版本"), UNREADABLE("错误实例"), HIDDEN("隐藏的实例");

        private final String label;
        Category(String label) { this.label = label; }
    }

    private record Entry(Instance instance, String block, String details, Category category) {}

    private VanillaInstaller installer;
    private final AppearanceOptions options;
    private Instance selected;
    private final Consumer<Instance> select;
    private final Consumer<Instance> settings;
    private final Consumer<Instance> removed;
    private final BooleanSupplier busy;
    private final Consumer<Boolean> writing;
    private final HostServices links;
    private final Notifications notifications;
    private final Parent owner;
    private final Runnable download;
    private final javafx.scene.layout.BorderPane view = new javafx.scene.layout.BorderPane();
    private final VBox groups = new VBox(15);
    private final TextField filter = new TextField();
    private final VBox search = new VBox();
    private final ScrollPane list = content(groups);
    private final StackPane listHost = new StackPane(list);
    private List<Entry> entries = List.of();
    private Task<List<Entry>> loading;

    InstanceSelectionPage(VanillaInstaller installer, AppearanceOptions options, Instance selected,
                          Consumer<Instance> select, Consumer<Instance> settings, Consumer<Instance> removed,
                          BooleanSupplier busy, Consumer<Boolean> writing, HostServices links,
                          Notifications notifications, Parent owner, Runnable download, Runnable importPack,
                          Function<Path, Instance> activateFolder, Supplier<VanillaInstaller> activeInstaller, BedrockSession bedrockSession) {
        this.installer = installer;
        this.options = options;
        this.selected = selected;
        this.select = select;
        this.settings = settings;
        this.removed = removed;
        this.busy = busy;
        this.writing = writing;
        this.links = links;
        this.notifications = notifications;
        this.owner = owner;
        this.download = download;
        filter.setPromptText("搜索游戏实例");
        filter.setTooltip(new Tooltip("输入实例名称或 [游戏版本号] [模组加载器] 进行搜索"));
        filter.getStyleClass().addAll("account-input", "help-search");
        search.getChildren().add(PillSearch.wrap(filter));
        list.getStyleClass().add("instance-select-list");
        search.getStyleClass().add("instance-select-search");
        var javaList = new javafx.scene.layout.BorderPane(listHost);
        javaList.setTop(search);
        javaList.setMinSize(0, 0);
        var bedrock = new BedrockDownloadPage(links, bedrockSession);
        var navigation = new GameFolderSidebar(options, owner, notifications, links, busy, writing, path -> {
            view.setCenter(javaList);
            var current = activateFolder.apply(path);
            this.installer = activeInstaller.get();
            this.selected = current;
            reload();
        }, importPack, activeInstaller, bedrockSession.address.getReadOnlyProperty(), () -> view.setCenter(bedrock.view()));
        view.setCenter(javaList);
        view.setLeft(navigation.view());
        bedrockSession.probe();
        filter.textProperty().addListener((observable, old, value) -> {
            if (loading == null) render();
        });
        // F11 is handled by the launcher. Re-render on the next pulse when it changes.
        javafx.beans.value.ChangeListener<Boolean> hidden = (observable, old, value) -> render();
        view.sceneProperty().addListener((observable, old, scene) -> {
            if (old != null) options.showHiddenInstances.removeListener(hidden);
            if (scene != null) { options.showHiddenInstances.addListener(hidden); if (loading == null) render(); }
        });
        reload();
    }

    Parent view() { return view; }

    private void reload() {
        if (loading != null) loading.cancel();
        searchVisible(false);
        showState(PclCard.fixed("", new PclLoading("正在获取实例列表")));
        var source = installer;
        var task = new Task<List<Entry>>() {
            @Override protected List<Entry> call() throws IOException {
                return source.instances().stream().map(instance -> entry(source, instance)).toList();
            }
        };
        loading = task;
        task.setOnSucceeded(event -> {
            if (loading != task) return;
            loading = null;
            entries = task.getValue();
            render();
        });
        task.setOnFailed(event -> {
            if (loading != task) return;
            loading = null;
            entries = List.of();
            showMessage("读取版本失败", VanillaDownloadPage.message(task.getException()), VanillaDownloadPage.button("重试", this::reload));
        });
        Thread.startVirtualThread(task);
    }

    private Entry entry(VanillaInstaller source, Instance instance) {
        try {
            var info = source.describe(instance);
            var block = PclArtwork.instanceBlock(info);
            boolean modded = info.loaders().stream().anyMatch(loader -> !loader.equals("OptiFine"));
            var category = modded ? Category.MODIFIED : block.equals("GoldBlock") ? Category.APRIL_FOOLS : Category.REGULAR;
            var details = info.gameVersion() + (info.loaders().isEmpty() ? "" : " · " + String.join(" / ", info.loaders()));
            return new Entry(instance, block, details, category);
        } catch (IOException | com.google.gson.JsonParseException failure) {
            return new Entry(instance, "RedstoneBlock", VanillaDownloadPage.message(failure), Category.UNREADABLE);
        }
    }

    private void render() {
        groups.getChildren().clear();
        searchVisible(entries.stream().anyMatch(entry -> options.instanceCategory(entry.instance().id()) != 1 || options.showHiddenInstances.get()));
        if (entries.isEmpty()) {
            var action = VanillaDownloadPage.button("下载游戏", download);
            action.getStyleClass().add("accent-button");
            showMessage("无可用实例", "未找到任何游戏实例，请先下载一个游戏实例。\n若有已存在的实例，请在左边添加 .minecraft 文件夹。", action);
            return;
        }
        var byCategory = new EnumMap<Category, VBox>(Category.class);
        var query = filter.getText().strip().toLowerCase(Locale.ROOT);
        for (var entry : entries) {
            var id = entry.instance().id();
            var custom = options.description(id);
            var description = custom.isBlank() ? entry.details() : custom;
            if (!(id + " " + entry.details() + " " + custom).toLowerCase(Locale.ROOT).contains(query)) continue;
            int override = options.instanceCategory(id);
            if (override == 1 && !options.showHiddenInstances.get()) continue;
            var category = override == 1 ? Category.HIDDEN : entry.category() == Category.UNREADABLE ? Category.UNREADABLE
                    : options.favorite(id) ? Category.FAVORITES : switch (override) {
                        case 2 -> Category.MODIFIED;
                        case 3 -> Category.REGULAR;
                        case 4 -> Category.LESS_USED;
                        case 5 -> Category.APRIL_FOOLS;
                        default -> entry.category();
                    };
            var row = VanillaDownloadPage.row(id, description, PclArtwork.instanceIcon(entry.instance(), options.instanceIcon(id),
                    entry.block(), 28), () -> select.accept(entry.instance()));
            if (entry.instance().equals(selected)) {
                row.getStyleClass().add("instance-selected");
                row.setAccessibleHelp("当前启动版本");
            }
            boolean unreadable = entry.category() == Category.UNREADABLE;
            row.setDisable(unreadable);
            boolean starred = options.favorite(id);
            String favoriteText = starred ? "取消收藏" : "加入收藏夹";
            String favoriteIcon = starred ? "instance-star-filled" : "instance-star";
            Runnable favoriteAction = () -> {
                options.favorite(id, !starred);
                render();
            };
            var favorite = new MenuItem(favoriteText, PclArtwork.menuIcon(favoriteIcon, 14));
            favorite.setOnAction(event -> favoriteAction.run());
            Runnable openFolder = () -> openFolder(entry.instance());
            Runnable openSettings = () -> settings.accept(entry.instance());
            var keyboardMenu = new ContextMenu(favorite);
            row.setContextMenu(keyboardMenu);
            var actions = new HBox(2, action(favoriteText, favoriteIcon, favoriteAction),
                    action("打开文件夹", "instance-open", openFolder),
                    action("删除", "instance-delete", () -> trash(entry.instance())));
            actions.setAlignment(Pos.CENTER_RIGHT);
            actions.getStyleClass().add("instance-row-actions");
            if (!unreadable) actions.getChildren().add(action("设置", "instance-settings", openSettings));
            var line = new HBox(4, row, actions);
            line.setAlignment(Pos.CENTER_LEFT);
            line.getStyleClass().add("instance-row");
            HBox.setHgrow(row, Priority.ALWAYS);
            row.setMinWidth(0);
            line.addEventFilter(ContextMenuEvent.CONTEXT_MENU_REQUESTED, event -> {
                if (!event.isKeyboardTrigger()) {
                    event.consume();
                    if (unreadable) openFolder.run();
                    else openSettings.run();
                }
            });
            // Keep hover visible when focus moves from the item to its sibling buttons.
            var showActions = line.hoverProperty().or(row.focusedProperty());
            for (var action : actions.getChildren()) {
                showActions = showActions.or(action.focusedProperty());
            }
            actions.opacityProperty().bind(javafx.beans.binding.Bindings.when(showActions).then(1.0).otherwise(0.0));
            actions.mouseTransparentProperty().bind(showActions.not());
            byCategory.computeIfAbsent(category, key -> new VBox(2)).getChildren().add(line);
        }
        byCategory.forEach((category, rows) -> groups.getChildren().add(PclCard.foldable(
                category == Category.FAVORITES ? category.label : category.label + "（" + rows.getChildren().size() + "）",
                rows, category != Category.LESS_USED && category != Category.HIDDEN)));
        if (byCategory.isEmpty()) {
            String input = filter.getText().strip();
            if (input.isEmpty()) showMessage("无可用实例", "当前可见列表没有游戏实例。", null);
            else showMessage("无匹配的游戏实例", "没有找到与 ‘" + input + "’ 匹配的实例", null);
        } else if (list.getParent() != listHost) listHost.getChildren().setAll(list);
    }

    private void searchVisible(boolean visible) {
        search.setVisible(visible);
        search.setManaged(visible);
    }

    private void showMessage(String title, String message, Button action) {
        var heading = label(title, "instance-select-message-title");
        var separator = new Region();
        separator.getStyleClass().add("instance-select-message-rule");
        var description = label(message, "card-text");
        VBox.setMargin(heading, new Insets(0, 0, 9, 0));
        VBox.setMargin(description, new Insets(15, 10, 5, 10));
        var body = new VBox(heading, separator, description);
        body.setAlignment(Pos.CENTER);
        if (action != null) {
            action.setMinWidth(140);
            action.setPrefHeight(35);
            VBox.setMargin(action, new Insets(10, 0, 0, 0));
            body.getChildren().add(action);
        }
        body.getStyleClass().add("instance-select-message");
        var card = PclCard.fixedBody("", body);
        card.setMaxWidth(460);
        showState(card);
    }

    private void showState(PclCard card) {
        card.setMaxHeight(Region.USE_PREF_SIZE);
        if (card.getMaxWidth() == Region.USE_COMPUTED_SIZE) card.setMaxWidth(Region.USE_PREF_SIZE);
        StackPane.setMargin(card, new Insets(40));
        listHost.getChildren().setAll(card);
    }

    private static Button action(String text, String icon, Runnable run) {
        var button = TaskMonitor.iconButton(text, icon, 14, run);
        button.getStyleClass().add("instance-row-action");
        return button;
    }

    private void openFolder(Instance instance) {
        try { FileManager.open(instance.directory()); }
        catch (IOException error) {
            notifications.post("无法打开文件夹：" + VanillaDownloadPage.message(error), Notifications.Kind.ERROR);
        }
    }

    private void trash(Instance instance) {
        if (busy.getAsBoolean()) {
            notifications.post("请等待当前游戏、安装或补全任务结束。", Notifications.Kind.INFO);
            return;
        }
        PclDialogs.openMessage(owner, "删除实例",
                "将「" + instance.id() + "」的实例文件夹移入回收站？文件夹内的存档和设置也会一起移动。",
                true, result -> {
                    if (result == ButtonType.OK) moveInstanceToTrash(instance);
                }, ButtonType.OK, ButtonType.CANCEL);
    }

    private void moveInstanceToTrash(Instance instance) {
        if (busy.getAsBoolean()) {
            notifications.post("请等待当前游戏、安装或补全任务结束。", Notifications.Kind.INFO);
            return;
        }
        var task = new Task<Void>() {
            @Override protected Void call() throws IOException {
                var directory = instance.directory().toAbsolutePath().normalize();
                var versions = installer.root().resolve("versions").toAbsolutePath().normalize();
                if (!versions.equals(directory.getParent()) || Files.isSymbolicLink(versions)
                        || !Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
                    throw new IOException("实例目录不存在或不是普通文件夹");
                }
                if (!Desktop.isDesktopSupported() || !Desktop.getDesktop().isSupported(Desktop.Action.MOVE_TO_TRASH)
                        || !Desktop.getDesktop().moveToTrash(directory.toFile())) {
                    throw new IOException("系统无法将实例移入回收站");
                }
                return null;
            }
        };
        writing.accept(true);
        task.setOnSucceeded(event -> {
            if (instance.equals(selected)) selected = null;
            removed.accept(instance);
            writing.accept(false);
            reload();
            notifications.post("已将「" + instance.id() + "」移入回收站。", Notifications.Kind.SUCCESS);
        });
        task.setOnFailed(event -> {
            writing.accept(false);
            notifications.post("删除失败：" + VanillaDownloadPage.message(task.getException()), Notifications.Kind.ERROR);
        });
        Thread.startVirtualThread(task);
    }
}
