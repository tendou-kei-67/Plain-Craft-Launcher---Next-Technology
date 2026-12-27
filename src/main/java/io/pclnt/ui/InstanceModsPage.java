package io.pclnt.ui;

import io.pclnt.minecraft.LocalMods;
import io.pclnt.minecraft.LocalMods.Archive;
import io.pclnt.minecraft.LocalMods.State;
import io.pclnt.minecraft.ModRelations;
import io.pclnt.minecraft.CommunityResources;
import io.pclnt.minecraft.CommunityResources.Kind;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.concurrent.Task;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.AccessibleAttribute;
import javafx.scene.AccessibleRole;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.MenuButton;
import javafx.scene.control.MenuItem;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.TextField;
import javafx.scene.control.ToggleGroup;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseEvent;
import javafx.scene.input.TransferMode;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;

import static io.pclnt.ui.LauncherController.content;
import static io.pclnt.ui.LauncherController.label;
import static io.pclnt.ui.InstanceSelectionBar.action;
import static io.pclnt.ui.VanillaDownloadPage.button;

final class InstanceModsPage {
    private enum Filter {
        ALL("全部"), ENABLED("启用"), DISABLED("禁用"), UPDATE("可更新"), ERROR("错误"), DUPLICATE("重复");
        private final String text;
        Filter(String text) { this.text = text; }
    }

    private final Path game;
    private final Parent owner;
    private final Notifications notifications;
    private final BooleanSupplier instanceBusy;
    private final Consumer<Boolean> resourceWrite;
    private final TaskMonitor tasks;
    private final Kind kind;
    private final CommunityResources catalog;
    private final Callable<io.pclnt.minecraft.VanillaInstaller.InstanceInfo> instanceInfo;
    private final Callable<ModRelations.Runtime> modRuntime;
    private final BooleanSupplier checkUpdates;
    private final Consumer<CommunityResources.Project> projectPage;
    private final java.util.function.IntSupplier nameStyle;
    private Task<?> identifying;
    private Map<Archive, CommunityResources.InstalledResource> matches = Map.of();
    private Map<String, CommunityResources.File> updates = Map.of();
    private record ResourceIcon(Archive archive, java.net.URI remote) {}
    private final Map<ResourceIcon, Task<javafx.scene.image.Image>> icons = new LinkedHashMap<>(128, .75f, true);
    private final TextField search = new TextField();
    private final ToggleGroup filters = new ToggleGroup();
    private final Map<Filter, ToggleButton> filterButtons = new LinkedHashMap<>();
    private final VBox rows = new VBox();
    private final Map<Archive, ResourceRow> visibleRows = new LinkedHashMap<>();
    private final LinkedHashSet<Archive> selected = new LinkedHashSet<>();
    private final SimpleBooleanProperty working = new SimpleBooleanProperty();
    private final SimpleBooleanProperty emptyLibrary = new SimpleBooleanProperty();
    private final SimpleBooleanProperty deletePermanently = new SimpleBooleanProperty();
    private final Button selectAll = button("全选", this::selectAll);
    private final Button enable = action("启用", "lucide/circle-check", () -> changeEnabled(selection(State.DISABLED), true));
    private final Button disable = action("禁用", "lucide/circle-minus", () -> changeEnabled(selection(State.ENABLED), false));
    private final Button update = action("更新", "lucide/upload", () -> update(List.copyOf(selected)));
    private final Button share = action("分享所选", "lucide/share-2", this::share);
    private final Button favorite = action("收藏", "lucide/heart-filled", this::favorites);
    private final ResourceFavorites favorites;
    private final Button delete = action("删除", "lucide/trash-2", () -> {
        boolean permanently = deletePermanently.get();
        deletePermanently.set(false);
        remove(List.copyOf(selected), permanently);
    });
    private InstanceSelectionBar selectionBar;
    private final Button cancel = action("取消选择", "lucide/x", this::clearSelection);
    private List<Archive> archives = List.of();
    private List<Archive> shown = List.of();
    private Comparator<Archive> order = Comparator.comparing(this::title, String.CASE_INSENSITIVE_ORDER);
    private Task<List<Archive>> scan;
    private ServerAdmin server;
    private Consumer<InstanceModsPage> claimSelection;
    private Consumer<Path> rename;

    InstanceModsPage(Path game, Kind kind, Parent owner, Notifications notifications, BooleanSupplier instanceBusy,
                     Consumer<Boolean> resourceWrite, TaskMonitor tasks, CommunityResources catalog,
                     Callable<io.pclnt.minecraft.VanillaInstaller.InstanceInfo> instanceInfo, BooleanSupplier checkUpdates,
                     Consumer<CommunityResources.Project> projectPage, ResourceFavorites favorites, java.util.function.IntSupplier nameStyle,
                     Callable<ModRelations.Runtime> modRuntime) {
        this.game = game;
        this.owner = owner;
        this.notifications = notifications;
        this.instanceBusy = instanceBusy;
        this.resourceWrite = resourceWrite;
        this.tasks = tasks;
        this.kind = kind;
        this.catalog = catalog;
        this.instanceInfo = instanceInfo;
        this.modRuntime = modRuntime;
        this.checkUpdates = checkUpdates;
        this.projectPage = projectPage;
        this.favorites = favorites;
        this.nameStyle = nameStyle;
        captureShift(delete, deletePermanently);
        working.addListener(ignored -> refreshSelection());
    }

    Node view(Runnable browse, Consumer<Node> navigate) {
        selectionBar = kind == Kind.MOD || kind == Kind.DATAPACK
                ? new InstanceSelectionBar(update, enable, disable, favorite, share, delete, cancel)
                : new InstanceSelectionBar(update, favorite, share, delete, cancel);
        search.setAccessibleText("搜索资源");
        search.setAccessibleHelp("按名称、描述或标签搜索");
        search.setPromptText("搜索资源：名称 / 描述 / 标签");
        search.setTextFormatter(new javafx.scene.control.TextFormatter<>(change ->
                change.getControlNewText().length() <= 50 ? change : null));
        search.textProperty().addListener(ignored -> render());
        search.disableProperty().bind(working);
        var searchCard = PillSearch.wrap(search);
        searchCard.getStyleClass().add("instance-resource-search");
        var export = button("导出信息", this::export);
        var tools = toolbar(browse, export);
        var management = PclCard.fixedBody("", tools);
        var list = PclCard.fixedBody("", library());
        list.getStyleClass().add("instance-resource-list-card");
        var scroll = content(searchCard, management, list);
        scroll.getStyleClass().add("instance-resources-scroll");
        var empty = emptyLibraryCard(browse);
        SettingsPage.bindVisible(empty, emptyLibrary);
        SettingsPage.bindVisible(scroll, emptyLibrary.not());
        var view = new StackPane(scroll, empty);
        StackPane.setMargin(empty, new Insets(40));
        selectionBar.overlay(view, list);
        interactions(view, tools, export, navigate, view);
        return view;
    }

    private FlowPane toolbar(Runnable browse, Button export) {
        var open = button("打开文件夹", this::openFolder);
        open.getStyleClass().add("accent-button");
        var install = button("从文件安装", this::chooseFiles);
        var browseButton = button("下载新资源", browse);
        for (var item : List.of(open, install, browseButton, selectAll, export)) formatManageButton(item);
        install.disableProperty().bind(working);
        var tools = new FlowPane(15, 7, open, install, browseButton, selectAll, export);
        tools.getStyleClass().add("instance-resource-tools");
        return tools;
    }

    private VBox library() {
        var filterBox = new FlowPane(4, 3);
        filterBox.getStyleClass().add("instance-resource-filters");
        for (var filter : Filter.values()) {
            var option = new FilterPill(filter.text, filters);
            option.setUserData(filter);
            filterButtons.put(filter, option);
            filterBox.getChildren().add(option);
        }
        filters.selectToggle(filterButtons.get(Filter.ALL));
        filters.selectedToggleProperty().addListener(ignored -> render());
        var sort = new MenuButton("排序：资源名称");
        sort.getStyleClass().add("instance-resource-sort");
        PclButtonSkin.animateStandalone(sort);
        PclArtwork.setIcon(sort, "lucide/arrow-up-down", 14);
        sort.getItems().setAll(sort(sort, "文件名", Comparator.comparing(Archive::fileName, String.CASE_INSENSITIVE_ORDER)),
                sort(sort, "资源名称", order), sort(sort, "标签数量", Comparator.comparingInt(this::tagCount).reversed()),
                sort(sort, "加入时间", Comparator.comparing(Archive::created).reversed()),
                sort(sort, "文件大小", Comparator.comparingLong(Archive::size).reversed()));
        var heading = new HBox(5, filterBox, sort);
        heading.setAlignment(Pos.TOP_LEFT);
        heading.getStyleClass().add("instance-resource-list-heading");
        HBox.setHgrow(filterBox, Priority.ALWAYS);
        rows.getStyleClass().add("instance-resource-rows");
        var listBody = new VBox(10, heading, rows);
        listBody.getStyleClass().add("instance-resource-list-body");
        return listBody;
    }

    PclCard serverCard(String title, ServerAdmin admin, TextField query, ServerViewport viewport,
                       Runnable browse, Consumer<InstanceModsPage> claim, Consumer<Path> rename) {
        this.server = admin;
        selectionBar = new InstanceSelectionBar(update, enable, disable, favorite, share, delete, cancel);
        this.claimSelection = claim;
        this.rename = rename;
        search.textProperty().bind(query.textProperty());
        search.textProperty().addListener(ignored -> render());
        var export = button("导出信息", this::export);
        var tools = toolbar(browse, export);
        var list = PclCard.fixedBody(title, new VBox(11, tools, library()));
        list.getStyleClass().add("sd-library");
        var controls = new HBox(TaskMonitor.iconButton("刷新并检查更新", "lucide/refresh-cw", 15, this::refresh));
        controls.setAlignment(Pos.CENTER_RIGHT);
        list.setHeaderContent(controls);
        selectionBar.overlayServer(viewport.actions, list, ((ScrollPane)viewport.current()).getContent());
        interactions(list, tools, export, viewport::show, viewport.current());
        return list;
    }

    void clearSelection() {
        if (!selected.isEmpty()) {
            selected.clear();
            refreshSelection();
        }
    }

    private void interactions(Node view, FlowPane tools, Button export, Consumer<Node> navigate, Node back) {
        if (kind == Kind.MOD) {
            Runnable openRelations = () -> navigate.accept(new ModRelationsPage(this::scanRelations, this::title,
                    () -> navigate.accept(back)).view());
            var relations = button("模组关系", openRelations);
            formatManageButton(relations);
            relations.disableProperty().bind(working);
            SettingsPage.bindVisible(relations, tools.widthProperty().greaterThanOrEqualTo(765));
            tools.getChildren().add(relations);
            var relationsItem = new MenuItem("模组关系");
            relationsItem.disableProperty().bind(working);
            relationsItem.setOnAction(event -> openRelations.run());
            var overflow = new ContextMenu(relationsItem);
            export.setContextMenu(overflow);
            var exportTip = new javafx.scene.control.Tooltip();
            exportTip.textProperty().bind(relations.visibleProperty().map(visible -> visible ? "导出已安装资源的信息"
                    : "导出已安装资源的信息。右键可打开模组关系。"));
            export.setTooltip(exportTip);
            tools.setOnContextMenuRequested(event -> {
                if (!event.isConsumed()) {
                    overflow.show(tools, event.getScreenX(), event.getScreenY());
                    event.consume();
                }
            });
        }
        view.addEventFilter(KeyEvent.KEY_PRESSED, event -> {
            if (!working.get() && event.getCode() == KeyCode.A && event.isShortcutDown()) {
                selectAll();
                event.consume();
            }
        });
        view.setOnDragOver(event -> {
            if (!working.get() && event.getDragboard().hasFiles()) event.acceptTransferModes(TransferMode.COPY);
            event.consume();
        });
        view.setOnDragDropped(event -> {
            var files = event.getDragboard().getFiles();
            boolean accepted = !files.isEmpty() && !busy();
            if (accepted) install(files);
            event.setDropCompleted(accepted);
            event.consume();
        });
        refreshSelection();
        refresh();
    }

    private static void formatManageButton(Button button) {
        button.getStyleClass().add("instance-resource-manage-button");
        button.setMinSize(110, 31);
        button.setPrefSize(110, 31);
        button.setMaxSize(110, 31);
    }

    private PclCard emptyLibraryCard(Runnable browse) {
        var heading = label("尚未安装资源", "instance-select-message-title");
        var rule = new Region();
        rule.getStyleClass().add("instance-select-message-rule");
        var caption = label("你可以下载新的资源，也可以从已经下载好的文件安装资源。\n"
                + "如果你已经安装了资源，可能是实例隔离设置有误，请在设置中调整实例隔离选项。", "card-text");
        var install = button("从文件安装", this::chooseFiles);
        install.getStyleClass().add("accent-button");
        var download = button("下载新资源", browse);
        var folder = button("打开文件夹", this::openFolder);
        for (var action : List.of(install, download, folder)) action.setMinSize(130, 35);
        var buttons = new FlowPane(10, 7, install, download, folder);
        buttons.setAlignment(Pos.CENTER);
        VBox.setMargin(heading, new Insets(0, 0, 9, 0));
        VBox.setMargin(caption, new Insets(10, 10, 0, 10));
        VBox.setMargin(buttons, new Insets(20, 10, 5, 10));
        var body = new VBox(heading, rule, caption, buttons);
        body.setAlignment(Pos.CENTER);
        body.getStyleClass().add("instance-select-message");
        var card = PclCard.fixedBody("", body);
        card.setMaxSize(495, Region.USE_PREF_SIZE);
        return card;
    }

    private MenuItem sort(MenuButton menu, String name, Comparator<Archive> comparator) {
        var action = new MenuItem(name);
        action.setOnAction(event -> {
            order = comparator;
            menu.setText("排序：" + name);
            render();
        });
        return action;
    }

    void refresh() {
        if (working.get()) return;
        if (scan != null) scan.cancel();
        if (identifying != null) identifying.cancel();
        identifying = null;
        icons.clear();
        matches = Map.of();
        updates = Map.of();
        emptyLibrary.set(false);
        rows.getChildren().setAll(new PclLoading("正在获取列表"));
        var next = new Task<List<Archive>>() {
            @Override protected List<Archive> call() throws Exception { return LocalMods.scan(game, kind); }
        };
        scan = next;
        next.setOnSucceeded(event -> {
            if (scan != next) return;
            scan = null;
            archives = next.getValue();
            emptyLibrary.set(archives.isEmpty());
            selected.retainAll(archives);
            render();
            identify(archives);
        });
        next.setOnFailed(event -> {
            if (scan != next) return;
            scan = null;
            archives = List.of();
            shown = List.of();
            selected.clear();
            refreshSelection();
            rows.getChildren().setAll(label("读取资源失败：" + VanillaDownloadPage.message(next.getException()), "card-text"));
        });
        Thread.startVirtualThread(next);
    }

    private void identify(List<Archive> installed) {
        if (catalog == null || installed.isEmpty()) return;
        boolean includeUpdates = checkUpdates.getAsBoolean();
        var task = new Task<Map<Archive, CommunityResources.InstalledResource>>() {
            @Override protected Map<Archive, CommunityResources.InstalledResource> call() throws Exception {
                var hashes = new LinkedHashMap<Archive, io.pclnt.minecraft.WorldDatapacks.Fingerprint>();
                for (var archive : installed) {
                    if (archive.unpacked() || archive.state() == LocalMods.State.UNAVAILABLE) continue;
                    try {
                        hashes.put(archive, LocalMods.fingerprint(archive, catalog.canIdentifyCurseForge()));
                    } catch (IOException changed) {
                        // The refreshed list will identify any externally replaced file.
                    }
                }
                var result = catalog.identifyResources(kind, List.copyOf(hashes.values())).matches();
                var recognized = new LinkedHashMap<Archive, CommunityResources.InstalledResource>();
                hashes.forEach((archive, fingerprint) -> {
                    var item = result.get(fingerprint.sha1());
                    if (item != null) recognized.put(archive, item);
                });
                return Map.copyOf(recognized);
            }
        };
        identifying = task;
        task.setOnSucceeded(event -> {
            if (identifying != task) return;
            identifying = null;
            matches = task.getValue();
            render();
            if (includeUpdates && !matches.isEmpty()) checkResourceUpdates(List.copyOf(matches.values()));
        });
        task.setOnFailed(event -> { if (identifying == task) identifying = null; });
        Thread.startVirtualThread(task);
    }

    private void checkResourceUpdates(List<CommunityResources.InstalledResource> resources) {
        var task = new Task<Map<String, CommunityResources.File>>() {
            @Override protected Map<String, CommunityResources.File> call() throws Exception {
                var info = instanceInfo.call();
                if (kind == Kind.DATAPACK) return catalog.datapackUpdates(resources, info.gameVersion()).candidates();
                var loaders = info.loaders().stream().map(value -> switch (value) {
                    case "Legacy Fabric" -> "fabric";
                    case "Cleanroom" -> "forge";
                    default -> value.toLowerCase(Locale.ROOT);
                }).toList();
                return catalog.localResourceUpdates(kind, resources, info.gameVersion(), loaders);
            }
        };
        identifying = task;
        task.setOnSucceeded(event -> {
            if (identifying != task) return;
            identifying = null;
            updates = task.getValue();
            render();
        });
        task.setOnFailed(event -> { if (identifying == task) identifying = null; });
        Thread.startVirtualThread(task);
    }

    private void render() {
        if (scan != null) return;
        String searchTerm = search.getText().strip().toLowerCase(Locale.ROOT);
        var matching = archives.stream().filter(mod -> {
            var recognized = matches.get(mod);
            return java.util.stream.Stream.of(title(mod), mod.name(), mod.fileName(), String.join(" ", mod.ids()),
                            mod.description(), recognized == null ? "" : recognized.project().summary(),
                            String.join(" ", tags(mod)))
                    .anyMatch(value -> value.toLowerCase(Locale.ROOT).contains(searchTerm));
        }).toList();
        var counts = new HashMap<String, Integer>();
        matching.forEach(mod -> mod.ids().forEach(id -> counts.merge(id, 1, Integer::sum)));
        var filter = filters.getSelectedToggle() == null ? Filter.ALL : (Filter) filters.getSelectedToggle().getUserData();
        filterButtons.forEach((mode, control) -> {
            long count = matching.stream().filter(mod -> accepts(mod, mode, counts)).count();
            control.setText(mode == Filter.ALL && !searchTerm.isBlank() ? "搜索结果" : mode.text + " (" + count + ")");
            control.setVisible(mode == Filter.ALL || mode == filter || count > 0
                    && (mode != Filter.ENABLED || count < matching.size()));
            control.setManaged(control.isVisible());
        });
        shown = matching.stream().filter(mod -> accepts(mod, filter, counts))
                .sorted(Comparator.comparing((Archive entry) -> !entry.unpacked()).thenComparing(order)
                        .thenComparing(Archive::fileName, String.CASE_INSENSITIVE_ORDER)).toList();
        visibleRows.clear();
        for (var mod : shown) visibleRows.put(mod, row(mod, accepts(mod, Filter.DUPLICATE, counts)));
        rows.getChildren().setAll(visibleRows.values());
        if (shown.isEmpty()) rows.getChildren().add(label(archives.isEmpty() ? "尚未安装资源" : "没有匹配的资源", "card-text"));
        refreshSelection();
    }

    private boolean accepts(Archive mod, Filter filter, Map<String, Integer> counts) {
        return switch (filter) {
            case ALL -> true;
            case ENABLED -> (kind == Kind.MOD || server != null) && mod.state() == State.ENABLED;
            case DISABLED -> (kind == Kind.MOD || server != null) && mod.state() == State.DISABLED;
            case UPDATE -> updateFor(mod) != null;
            case ERROR -> mod.state() == State.UNAVAILABLE;
            case DUPLICATE -> mod.ids().stream().anyMatch(id -> counts.getOrDefault(id, 0) > 1);
        };
    }

    private String title(Archive entry) {
        if (kind == Kind.MOD && nameStyle.getAsInt() == 1) return entry.fileName();
        var recognized = matches.get(entry);
        if (recognized != null) return recognized.project().localizedTitle();
        if (server != null && entry.name().startsWith("未识别"))
            return entry.fileName().replaceFirst("(?i)[.](jar|zip|litemod)([.](disabled|old))?$", "");
        return entry.name();
    }

    private int tagCount(Archive entry) {
        var recognized = matches.get(entry);
        return recognized == null ? 0 : recognized.project().categories().size();
    }

    private List<String> tags(Archive entry) {
        if (entry.unpacked()) return List.of("文件夹");
        var recognized = matches.get(entry);
        return recognized == null ? List.of() : CommunityResourcePage.categoryNames(kind, recognized.project());
    }

    private CommunityResources.File updateFor(Archive entry) {
        var recognized = matches.get(entry);
        return recognized == null ? null : updates.get(recognized.sha1());
    }

    private ResourceRow row(Archive mod, boolean duplicate) {
        var details = new ArrayList<String>();
        var recognized = matches.get(mod);
        String description = recognized != null && !recognized.project().summary().isBlank()
                ? recognized.project().summary() : mod.description();
        String file = mod.fileName().replaceFirst("(?i)\\.(jar|zip|litemod)(\\.(disabled|old))?$", "");
        if (kind == Kind.MOD && nameStyle.getAsInt() == 1) {
            details.add(recognized == null ? mod.name() : recognized.project().localizedTitle());
        } else if (!mod.unpacked() && (server == null || description.isBlank())) details.add(file);
        if (!description.isBlank()) {
            String singleLine = description.replaceAll("\\R+", " ");
            if (details.isEmpty()) details.add(singleLine);
            else details.set(0, details.getFirst() + ": " + singleLine);
        }
        if (mod.state() == State.DISABLED) details.add("已禁用");
        if (mod.state() == State.UNAVAILABLE) details.add("错误");
        if (duplicate) details.add("Mod ID 重复");
        var name = singleLine(title(mod), "instance-resource-name");
        if (mod.state() != State.ENABLED) name.getStyleClass().add("instance-resource-inactive");
        var version = singleLine(mod.version().isBlank() ? "" : "  |  " + mod.version(), "instance-resource-version");
        var top = new HBox(name);
        if (!mod.version().isBlank()) top.getChildren().add(version);
        if (updateFor(mod) != null) {
            var updateIcon = TaskMonitor.iconButton("更新 " + title(mod), "lucide/upload", 13, () -> update(List.of(mod)));
            updateIcon.getStyleClass().add("instance-resource-update-icon");
            updateIcon.disableProperty().bind(working);
            top.getChildren().add(updateIcon);
        }
        top.setAlignment(Pos.CENTER_LEFT);
        top.getStyleClass().add("instance-resource-row-title");
        var summary = singleLine(String.join(" · ", details), "instance-resource-description");
        var bottom = new HBox(3);
        for (String tag : tags(mod).stream().limit(3).toList()) bottom.getChildren().add(singleLine(tag, "instance-resource-tag"));
        bottom.getChildren().add(summary);
        bottom.setAlignment(Pos.CENTER_LEFT);
        bottom.getStyleClass().add("instance-resource-row-detail");
        var text = new VBox(top, bottom);
        text.setMinWidth(0);
        HBox.setHgrow(text, Priority.ALWAYS);
        var info = TaskMonitor.iconButton("详情 " + mod.fileName(), "lucide/info", 15, () ->
                PclDialogs.message(owner, title(mod), mod.fileName() + "\n" + String.join(" / ", mod.ids())
                        + "\n" + mod.version() + "\n\n" + String.join("\n", details)
                        + (mod.problem().isBlank() ? "" : "\n\n" + mod.problem()),
                        mod.state() == State.UNAVAILABLE));
        var actions = new HBox(2, info);
        actions.getChildren().add(TaskMonitor.iconButton("打开文件位置 " + mod.fileName(), "lucide/folder-open", 15,
                () -> reveal(mod.path())));
        if (recognized != null && projectPage != null) actions.getChildren().add(TaskMonitor.iconButton(
                "打开项目 " + title(mod), "lucide/globe", 15, () -> projectPage.accept(recognized.project())));
        actions.setAlignment(Pos.CENTER_RIGHT);
        if (rename != null) actions.getChildren().add(TaskMonitor.iconButton("重命名", "lucide/pencil", 15, () -> rename.accept(mod.path())));
        if ((kind == Kind.MOD || server != null) && mod.state() != State.UNAVAILABLE) {
            boolean makeEnabled = mod.state() == State.DISABLED;
            var change = TaskMonitor.iconButton((makeEnabled ? "启用 " : "禁用 ") + mod.fileName(),
                    makeEnabled ? "lucide/circle-check" : "lucide/circle-minus", 15,
                    () -> changeEnabled(List.of(mod), makeEnabled));
            change.disableProperty().bind(working);
            actions.getChildren().add(change);
        }
        var permanently = new SimpleBooleanProperty();
        var remove = TaskMonitor.iconButton("删除 " + mod.fileName(), "lucide/trash-2", 14, () -> {
            boolean shift = permanently.get();
            permanently.set(false);
            remove(List.of(mod), shift);
        });
        captureShift(remove, permanently);
        remove.disableProperty().bind(working);
        actions.getChildren().add(remove);
        var image = PclArtwork.image("resource-icons/NoIcon.png", 34);
        loadIcon(mod, recognized == null ? null : recognized.project().icon(), image);
        var iconClip = new javafx.scene.shape.Rectangle(34, 34);
        iconClip.setArcWidth(12);
        iconClip.setArcHeight(12);
        image.setClip(iconClip);
        var icon = new StackPane(image);
        icon.setMinSize(34, 34);
        icon.setMaxSize(34, 34);
        if (mod.state() != State.ENABLED) {
            var badge = PclArtwork.image(mod.state() == State.DISABLED ? "resource-icons/Disabled.png" : "resource-icons/Unavailable.png", 20);
            badge.setTranslateX(5);
            badge.setTranslateY(3);
            StackPane.setAlignment(badge, Pos.BOTTOM_RIGHT);
            icon.getChildren().add(badge);
        }
        var body = new HBox(7, icon, text);
        body.setAlignment(Pos.CENTER_LEFT);
        body.setPickOnBounds(false);
        var row = new ResourceRow(body, actions, selected.contains(mod));
        row.setAccessibleText(title(mod));
        Runnable toggle = () -> {
            if (working.get()) return;
            if (!selected.add(mod)) selected.remove(mod);
            refreshSelection();
        };
        row.setOnMouseClicked(event -> {
            if (working.get()) return;
            Node hit = event.getPickResult().getIntersectedNode();
            while (hit != null && hit != row) {
                if (hit == actions || hit instanceof javafx.scene.control.ButtonBase) return;
                hit = hit.getParent();
            }
            if (event.getButton() == javafx.scene.input.MouseButton.PRIMARY) toggle.run();
            else if (event.getButton() == javafx.scene.input.MouseButton.SECONDARY) info.fire();
        });
        row.setOnKeyPressed(event -> {
            if (event.getTarget() == row && (event.getCode() == KeyCode.SPACE || event.getCode() == KeyCode.ENTER)) {
                toggle.run();
                event.consume();
            }
        });
        return row;
    }

    private static javafx.scene.control.Label singleLine(String text, String style) {
        var value = label(text, style);
        value.setWrapText(false);
        value.setMinWidth(0);
        return value;
    }

    private static final class ResourceRow extends StackPane {
        private static final javafx.css.PseudoClass SELECTED = javafx.css.PseudoClass.getPseudoClass("selected");
        private static final javafx.css.PseudoClass PRESSED = javafx.css.PseudoClass.getPseudoClass("pressed");
        private final Region backdrop = new Region();
        private final Region marker = new Region();
        private final javafx.beans.property.SimpleDoubleProperty markerHeight = new javafx.beans.property.SimpleDoubleProperty();
        private javafx.animation.Animation selectionMotion, backgroundMotion, paddingMotion;
        private boolean selected;

        ResourceRow(HBox body, HBox actions, boolean selected) {
            setAccessibleRole(AccessibleRole.LIST_ITEM);
            setFocusTraversable(true);
            setMinHeight(44);
            setPrefHeight(44);
            setMaxHeight(44);
            getStyleClass().add("instance-resource-row");
            backdrop.getStyleClass().add("instance-resource-row-backdrop");
            backdrop.setMouseTransparent(true);
            backdrop.scaleYProperty().bind(backdrop.scaleXProperty());
            backdrop.setScaleX(selected ? 1 : .8);
            backdrop.setOpacity(selected ? 1 : 0);

            marker.getStyleClass().add("instance-resource-marker");
            marker.setMouseTransparent(true);
            marker.setMaxWidth(5);
            marker.prefHeightProperty().bind(markerHeight);
            marker.maxHeightProperty().bind(markerHeight);
            StackPane.setAlignment(marker, Pos.CENTER_LEFT);
            marker.setTranslateX(-3);
            markerHeight.set(selected ? 32 : 0);
            marker.setOpacity(selected ? 1 : 0);
            this.selected = selected;
            pseudoClassStateChanged(SELECTED, selected);

            var right = new javafx.beans.property.SimpleDoubleProperty(4);
            body.paddingProperty().bind(right.map(value -> new Insets(0, value.doubleValue(), 0, 6)));
            actions.getStyleClass().add("instance-resource-row-actions");
            actions.setMaxSize(Region.USE_PREF_SIZE, Region.USE_PREF_SIZE);
            StackPane.setAlignment(actions, Pos.CENTER_RIGHT);
            StackPane.setMargin(actions, new Insets(0, 5, 0, 0));
            UiMotion.revealActions(this, actions, 36, 84, 72);
            Runnable layoutActions = () -> {
                boolean over = isHover() || isFocusWithin();
                if (paddingMotion != null) paddingMotion.stop();
                paddingMotion = UiMotion.track(right, over ? Math.ceil(actions.prefWidth(-1)) + 5 : 4,
                        over ? 84 : 0, over ? 36 : 72, javafx.animation.Interpolator.LINEAR);
                paddingMotion.play();
            };
            hoverProperty().addListener(ignored -> layoutActions.run());
            focusWithinProperty().addListener(ignored -> layoutActions.run());
            getChildren().addAll(backdrop, body, marker, actions);
            hoverProperty().addListener(ignored -> refreshBackground(false));
            focusVisibleProperty().addListener(ignored -> refreshBackground(false));
            addEventFilter(MouseEvent.MOUSE_PRESSED, event -> {
                boolean action = false;
                for (Node hit = event.getPickResult().getIntersectedNode(); hit != null && hit != this; hit = hit.getParent()) {
                    if (hit == actions || hit instanceof javafx.scene.control.ButtonBase) {
                        action = true;
                        break;
                    }
                }
                if (event.isPrimaryButtonDown() && !action) {
                    requestFocus();
                    refreshBackground(true);
                }
            });
            addEventFilter(MouseEvent.MOUSE_RELEASED, event -> refreshBackground(false));
        }

        void setSelected(boolean value) {
            if (selected == value) return;
            selected = value;
            pseudoClassStateChanged(SELECTED, value);
            notifyAccessibleAttributeChanged(AccessibleAttribute.SELECTED);
            if (selectionMotion != null) selectionMotion.stop();
            selectionMotion = new javafx.animation.ParallelTransition(
                    UiMotion.track(markerHeight, value ? 32 : 0, 0, value ? 300 : 120,
                            value ? UiMotion.BACK_WEAK : UiMotion.IN_WEAK),
                    UiMotion.track(marker.opacityProperty(), value ? 1 : 0, value ? 0 : 40, value ? 30 : 70,
                            javafx.animation.Interpolator.LINEAR));
            selectionMotion.play();
            refreshBackground(false);
        }

        private void refreshBackground(boolean pressed) {
            pseudoClassStateChanged(PRESSED, pressed);
            boolean show = selected || isHover() || isFocusVisible();
            if (backgroundMotion != null) backgroundMotion.stop();
            int duration = isHover() ? 120 : 180;
            backgroundMotion = new javafx.animation.ParallelTransition(
                    UiMotion.track(backdrop.opacityProperty(), show ? 1 : 0, 0, duration, UiMotion.OUT_WEAK),
                    UiMotion.track(backdrop.scaleXProperty(), pressed ? .996 : show ? 1 : .8, 0, duration, UiMotion.OUT_WEAK));
            backgroundMotion.play();
        }

        @Override public Object queryAccessibleAttribute(AccessibleAttribute attribute, Object... parameters) {
            if (attribute == AccessibleAttribute.SELECTED) return selected;
            return super.queryAccessibleAttribute(attribute, parameters);
        }
    }

    private void loadIcon(Archive entry, java.net.URI remote, javafx.scene.image.ImageView image) {
        if (entry.icon().isBlank() && remote == null) return;
        var key = new ResourceIcon(entry, remote);
        var task = icons.computeIfAbsent(key, resource -> {
            var read = new Task<javafx.scene.image.Image>() {
                @Override protected javafx.scene.image.Image call() throws Exception {
                    try {
                        byte[] local = LocalMods.icon(resource.archive());
                        if (local != null) return ResourceIconImages.decode(local, 48);
                    } catch (IOException invalidImage) {
                        if (resource.remote() == null) throw invalidImage;
                    }
                    return resource.remote() == null ? null : ResourceIconImages.decode(catalog.iconBytes(resource.remote()), 48);
                }
            };
            Thread.startVirtualThread(read);
            return read;
        });
        if (icons.size() > 512) icons.remove(icons.keySet().iterator().next());
        if (task.getState() == javafx.concurrent.Worker.State.SUCCEEDED) {
            if (task.getValue() != null) image.setImage(task.getValue());
        } else if (task.getState() != javafx.concurrent.Worker.State.FAILED
                && task.getState() != javafx.concurrent.Worker.State.CANCELLED) {
            task.stateProperty().addListener(new javafx.beans.value.ChangeListener<javafx.concurrent.Worker.State>() {
                @Override public void changed(javafx.beans.value.ObservableValue<? extends javafx.concurrent.Worker.State> state,
                                              javafx.concurrent.Worker.State old, javafx.concurrent.Worker.State next) {
                    switch (next) {
                        case SUCCEEDED -> {
                            if (task.getValue() != null) image.setImage(task.getValue());
                            state.removeListener(this);
                        }
                        case FAILED, CANCELLED -> state.removeListener(this);
                        default -> { }
                    }
                }
            });
        }
    }

    private static void captureShift(Button button, SimpleBooleanProperty state) {
        button.addEventFilter(MouseEvent.MOUSE_PRESSED, event -> state.set(event.isShiftDown()));
        button.addEventFilter(KeyEvent.KEY_PRESSED, event -> state.set(event.isShiftDown()));
    }

    private void selectAll() {
        if (shown.isEmpty()) return;
        if (selected.containsAll(shown)) selected.removeAll(shown);
        else selected.addAll(shown);
        refreshSelection();
    }

    private void refreshSelection() {
        if (!selected.isEmpty() && claimSelection != null) claimSelection.accept(this);
        visibleRows.forEach((archive, row) -> row.setSelected(selected.contains(archive)));
        selectionBar.update(selected.size());
        boolean all = !shown.isEmpty() && selected.containsAll(shown);
        selectAll.setText(all ? "取消全选" : "全选");
        selectAll.setDisable(working.get() || scan != null || shown.isEmpty());
        enable.setDisable(working.get() || selection(State.DISABLED).isEmpty());
        disable.setDisable(working.get() || selection(State.ENABLED).isEmpty());
        update.setDisable(working.get() || selected.stream().noneMatch(entry -> updateFor(entry) != null));
        share.setDisable(selected.isEmpty() || selected.stream().anyMatch(entry -> !matches.containsKey(entry)));
        favorite.setDisable(favorites == null || share.isDisabled());
        delete.setDisable(working.get() || selected.isEmpty());
    }

    private List<Archive> selection(State state) {
        return selected.stream().filter(mod -> mod.state() == state).toList();
    }

    private void changeEnabled(List<Archive> mods, boolean makeEnabled) {
        if (mods.isEmpty()) return;
        if (kind != Kind.MOD) {
            modify(makeEnabled ? "启用" : "禁用", () -> LocalMods.setEnabled(game, kind, mods, makeEnabled));
            return;
        }
        if (makeEnabled) {
            modify("启用", () -> LocalMods.setEnabled(game, mods, true));
        } else {
            assessAffected(mods, affected -> {
                var choice = cascadeChoice(affected, false);
                if (choice == 0) modify("禁用", () -> LocalMods.setEnabled(game, mods, false));
                if (choice == 1) modify("禁用", () -> {
                    var prerequisites = LocalMods.setEnabled(game, affected, false);
                    if (!prerequisites.failures().isEmpty()) return prerequisites;
                    var targets = LocalMods.setEnabled(game, mods, false);
                    return new LocalMods.Batch(prerequisites.changed() + targets.changed(), targets.failures());
                });
            });
        }
    }

    private void update(List<Archive> archives) {
        var plan = archives.stream().filter(entry -> updateFor(entry) != null)
                .map(entry -> new LocalMods.Update(entry, matches.get(entry).sha1(), updateFor(entry))).toList();
        if (plan.isEmpty() || busy()) return;
        String details = plan.stream().map(item -> title(item.archive()) + " → " + item.file().name())
                .collect(java.util.stream.Collectors.joining("\n"));
        if (PclDialogs.confirm(owner, "更新资源", details)) {
            modify("更新", () -> LocalMods.update(game, kind, plan, catalog));
        }
    }

    private void share() {
        String addresses = selected.stream().map(matches::get).filter(java.util.Objects::nonNull)
                .map(CommunityResources.InstalledResource::project).map(CommunityResources.Project::website)
                .filter(java.util.Objects::nonNull).distinct().map(Object::toString).collect(java.util.stream.Collectors.joining("\n"));
        if (addresses.isEmpty()) return;
        var clipboard = new javafx.scene.input.ClipboardContent();
        clipboard.putString(addresses);
        if (javafx.scene.input.Clipboard.getSystemClipboard().setContent(clipboard)) {
            notifications.post("已复制资源链接", Notifications.Kind.SUCCESS);
        }
    }

    private void favorites() {
        var choices = List.copyOf(favorites.folders());
        if (choices.isEmpty()) return;
        var entries = selected.stream().map(matches::get).filter(java.util.Objects::nonNull)
                .map(item -> new ResourceFavorites.Entry(kind, item.project(), "")).distinct().toList();
        PclDialogs.choose(owner, "选择收藏夹", choices.getFirst(), choices).ifPresent(folder -> {
            try {
                favorites.merge(folder, entries);
                notifications.post("已添加到收藏夹", Notifications.Kind.SUCCESS);
            } catch (IOException failure) {
                notifications.post(VanillaDownloadPage.message(failure), Notifications.Kind.ERROR);
            }
        });
    }

    private void reveal(Path path) {
        try {
            FileManager.reveal(path);
        } catch (IOException failure) {
            notifications.post("无法打开文件位置：" + failure.getMessage(), Notifications.Kind.ERROR);
        }
    }

    private void remove(List<Archive> mods, boolean permanently) {
        if (mods.isEmpty() || busy()) return;
        Consumer<List<Archive>> confirmRemoval = affected -> {
            int choice = cascadeChoice(affected, true);
            if (choice < 0) return;
            int count = mods.size() + (choice == 2 ? affected.size() : 0);
            String message = (permanently ? "永久删除选中的 " : "将选中的 ") + count + " 个" + kind
                    + (permanently ? "？此操作无法撤销。" : "移至回收站？");
            if (PclDialogs.confirm(owner, "删除" + kind, message, true)) {
                modify("删除", () -> choice == 0 ? LocalMods.remove(game, kind, mods, permanently)
                        : LocalMods.removeWithDependents(game, mods, affected, choice == 2, permanently));
            }
        };
        if (kind == Kind.MOD) assessAffected(mods, confirmRemoval);
        else confirmRemoval.accept(List.of());
    }

    private ModRelations scanRelations() throws Exception {
        return ModRelations.scan(game, modRuntime.call());
    }

    private void assessAffected(List<Archive> targets, Consumer<List<Archive>> continuation) {
        if (busy()) return;
        if (targets.stream().noneMatch(entry -> entry.state() == State.ENABLED)) {
            continuation.accept(List.of());
            return;
        }
        working.set(true);
        resourceWrite.accept(true);
        record Assessment(List<Archive> affected, List<String> warnings) {}
        var task = new Task<Assessment>() {
            @Override protected Assessment call() throws Exception {
                var relations = scanRelations();
                return new Assessment(relations.affectedBy(targets), relations.warnings());
            }
        };
        Runnable release = () -> {
            working.set(false);
            resourceWrite.accept(false);
        };
        task.setOnSucceeded(event -> {
            release.run();
            if (rows.getScene() == null) return;
            var result = task.getValue();
            if (!result.warnings().isEmpty() && !PclDialogs.confirm(owner, "模组关系扫描警告",
                    "有些内嵌声明无法确认，受影响的模组可能未全部列出。是否继续？\n\n"
                            + String.join("\n", result.warnings().stream().limit(4).toList()), true)) return;
            continuation.accept(result.affected());
        });
        task.setOnFailed(event -> {
            release.run();
            if (rows.getScene() != null) {
                PclDialogs.message(owner, "无法分析模组关系", VanillaDownloadPage.message(task.getException()), true);
            }
        });
        task.setOnCancelled(event -> release.run());
        if (tasks == null) Thread.startVirtualThread(task);
        else tasks.start("检查模组关系", game.getFileName().toString(), task, false, false);
    }

    private int cascadeChoice(List<Archive> affected, boolean removing) {
        if (affected.isEmpty()) return 0;
        var only = new ButtonType("仅操作此模组");
        var disable = new ButtonType("连带禁用依赖它的模组");
        var remove = new ButtonType("连带删除依赖它的模组");
        String title = (removing ? "删除" : "禁用") + "此模组会影响 " + affected.size() + " 个依赖它的模组";
        String message = affected.stream().limit(12).map(this::title).collect(java.util.stream.Collectors.joining("\n"));
        if (affected.size() > 12) message += "\n另有 " + (affected.size() - 12) + " 个模组";
        var answer = PclDialogs.waitForMessage(owner, title, message, true, removing
                ? new ButtonType[]{only, disable, remove, ButtonType.CANCEL} : new ButtonType[]{only, disable, ButtonType.CANCEL});
        if (answer == only) return 0;
        if (answer == disable) return 1;
        return answer == remove ? 2 : -1;
    }

    private void chooseFiles() {
        if (busy()) return;
        var picker = new FileChooser();
        picker.setTitle("选择要安装的" + kind);
        picker.getExtensionFilters().add(kind == Kind.MOD
                ? new FileChooser.ExtensionFilter("模组文件", "*.jar", "*.zip", "*.litemod")
                : new FileChooser.ExtensionFilter("ZIP 文件", "*.zip"));
        var files = picker.showOpenMultipleDialog(owner.getScene().getWindow());
        if (files != null) install(files);
    }

    private void install(List<java.io.File> files) {
        modify("安装", () -> LocalMods.install(game, kind, files.stream().map(java.io.File::toPath).toList()));
    }

    private void modify(String action, Callable<LocalMods.Batch> work) {
        if (busy()) return;
        working.set(true);
        resourceWrite.accept(true);
        var task = new Task<LocalMods.Batch>() {
            @Override protected LocalMods.Batch call() throws Exception {
                return server == null ? work.call() : server.writeResources(work);
            }
        };
        task.setOnSucceeded(event -> {
            finishWrite();
            var result = task.getValue();
            String message = "已" + action + " " + result.changed() + " 个" + kind
                    + (server != null && server.running() ? "，请重启服务器使更改生效" : "");
            if (result.failures().isEmpty()) notifications.post(message, Notifications.Kind.SUCCESS);
            else {
                var errors = result.failures().stream().limit(10).map(error ->
                        error.path().getFileName() + "：" + VanillaDownloadPage.message(error.cause())).toList();
                PclDialogs.message(owner, "批量" + action + "结果", message + "，" + result.failures().size() + " 个失败\n\n"
                        + String.join("\n", errors), true);
            }
        });
        task.setOnFailed(event -> {
            finishWrite();
            notifications.post(action + kind.toString() + "失败：" + VanillaDownloadPage.message(task.getException()), Notifications.Kind.ERROR);
        });
        if (tasks == null) Thread.startVirtualThread(task);
        else tasks.start(action + kind, game.getFileName().toString(), task, false, false);
    }

    private void finishWrite() {
        selected.clear();
        working.set(false);
        resourceWrite.accept(false);
        refresh();
    }

    private boolean busy() {
        if (!working.get() && !instanceBusy.getAsBoolean()) return false;
        notifications.post("请等当前游戏、安装或补全任务结束。", Notifications.Kind.INFO);
        return true;
    }

    private void openFolder() {
        try {
            FileManager.open(LocalMods.folder(game, kind, true));
        } catch (IOException error) {
            notifications.post("无法打开资源文件夹：" + VanillaDownloadPage.message(error), Notifications.Kind.ERROR);
        }
    }

    private void export() {
        var snapshot = List.copyOf(archives);
        if (snapshot.isEmpty()) return;
        var recognized = matches;
        var txt = new ButtonType("TXT 格式");
        var csv = new ButtonType("CSV 格式");
        var choice = PclDialogs.waitForMessage(owner, "选择导出模式", "请选择资源信息的导出格式。", false, txt, csv, ButtonType.CANCEL);
        if (choice != txt && choice != csv) return;
        String suffix = choice == csv ? ".csv" : ".txt";
        var picker = new FileChooser();
        picker.setTitle("选择保存位置");
        picker.setInitialFileName(game.getFileName() + "已安装的资源信息" + suffix);
        picker.getExtensionFilters().add(new FileChooser.ExtensionFilter(choice.getText(), "*" + suffix));
        var file = picker.showSaveDialog(owner.getScene().getWindow());
        if (file == null) return;
        Thread.startVirtualThread(() -> {
            try {
                LocalMods.export(snapshot, recognized, file.toPath(), choice == csv);
                notifications.post("已导出 " + file.getName(), Notifications.Kind.SUCCESS);
            } catch (IOException failure) {
                notifications.post("导出资源失败：" + VanillaDownloadPage.message(failure), Notifications.Kind.ERROR);
            }
        });
    }
}
