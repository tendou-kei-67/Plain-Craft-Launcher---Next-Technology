package io.pclnt.ui;

import io.pclnt.minecraft.InstanceSchematics;
import io.pclnt.minecraft.InstanceSchematics.Entry;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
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
import javafx.scene.control.CheckBox;
import javafx.scene.control.MenuButton;
import javafx.scene.control.MenuItem;
import javafx.scene.control.TextField;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.TransferMode;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;

import static io.pclnt.ui.LauncherController.content;
import static io.pclnt.ui.LauncherController.label;
import static io.pclnt.ui.VanillaDownloadPage.button;

final class InstanceSchematicsPage {
    private final Path game;
    private final String instanceName;
    private final Parent owner;
    private final Notifications notices;
    private final BooleanSupplier instanceBusy;
    private final Consumer<Boolean> writing;
    private final Runnable downloadMod;
    private final Runnable chooseInstance;
    private final BorderPane view = new BorderPane();
    private final TextField search = new TextField();
    private final javafx.animation.PauseTransition searchDelay = new javafx.animation.PauseTransition(javafx.util.Duration.millis(350));
    private final VBox rows = new VBox(2);
    private final LinkedHashSet<Entry> selected = new LinkedHashSet<>();
    private final javafx.scene.control.Label selectedCount = label("", "card-text");
    private final Button selectAll = button("全选", this::selectAll);
    private final SimpleBooleanProperty working = new SimpleBooleanProperty();
    private final SimpleBooleanProperty shift = new SimpleBooleanProperty();
    private final Button delete = selectionButton("删除", "lucide/trash-2", () -> {
        boolean permanently = shift.get();
        shift.set(false);
        remove(List.copyOf(selected), permanently);
    });
    private final Button back = button("返回上级", this::back);
    private final PclCard selectionBar;
    private final Node listView;
    private Path folder;
    private Task<InstanceSchematics.Listing> scan;
    private List<Entry> entries = List.of(), shown = List.of();
    private boolean exists;
    private Comparator<Entry> order = Comparator.comparing(Entry::name, String.CASE_INSENSITIVE_ORDER);

    InstanceSchematicsPage(Path game, String instanceName, Parent owner, Notifications notices, BooleanSupplier instanceBusy,
                           Consumer<Boolean> writing, Runnable downloadMod, Runnable chooseInstance) {
        this.game = game;
        this.instanceName = instanceName;
        this.owner = owner;
        this.notices = notices;
        this.instanceBusy = instanceBusy;
        this.writing = writing;
        this.downloadMod = downloadMod;
        this.chooseInstance = chooseInstance;

        search.setPromptText("搜索资源");
        search.getStyleClass().addAll("account-input", "help-search");
        searchDelay.setOnFinished(event -> refresh());
        search.textProperty().addListener(ignored -> searchDelay.playFromStart());
        var open = button("打开文件夹", this::open);
        open.getStyleClass().add("accent-button");
        var install = button("从文件安装", this::chooseFiles);
        var export = button("导出信息", this::export);
        for (var control : List.of(back, open, install, selectAll, export)) control.setMinWidth(110);
        install.disableProperty().bind(working);
        var actions = new FlowPane(15, 7, back, open, install, selectAll, export);
        var sort = new MenuButton("排序：资源名称");
        sort.getStyleClass().addAll("account-input", "pcl-icon-text-button");
        PclArtwork.setIcon(sort, "lucide/arrow-up-down", 14);
        PclButtonSkin.animateStandalone(sort);
        sort.getItems().setAll(sort(sort, "文件名", order), sort(sort, "资源名称", order),
                sort(sort, "加入时间", Comparator.comparing(Entry::created).reversed()),
                sort(sort, "文件大小", Comparator.comparingLong(Entry::bytes).reversed()));
        var header = new HBox(sort);
        header.setAlignment(Pos.CENTER_RIGHT);
        listView = content(search, PclCard.fixedBody("", actions), PclCard.fixedBody("", new VBox(8, header, rows)));

        delete.addEventFilter(javafx.scene.input.MouseEvent.MOUSE_PRESSED, event -> shift.set(event.isShiftDown()));
        delete.addEventFilter(KeyEvent.KEY_PRESSED, event -> shift.set(event.isShiftDown()));
        var buttons = new HBox(8, delete, selectionButton("取消选择", "lucide/x", () -> {
            selected.clear();
            render();
        }));
        buttons.setAlignment(Pos.CENTER);
        var bar = new VBox(6, selectedCount, buttons);
        bar.setAlignment(Pos.CENTER);
        selectionBar = PclCard.fixedBody("", bar);
        selectionBar.getStyleClass().add("datapack-selection");
        selectionBar.managedProperty().bind(selectionBar.visibleProperty());
        view.setBottom(selectionBar);
        BorderPane.setMargin(selectionBar, new Insets(0, 25, 12, 25));
        view.addEventFilter(KeyEvent.KEY_PRESSED, event -> {
            if (view.getCenter() == listView && !working.get() && event.isShortcutDown() && event.getCode() == KeyCode.A) {
                selectAll();
                event.consume();
            }
        });
        view.setOnDragOver(event -> {
            if (exists && !working.get() && event.getDragboard().hasFiles()) event.acceptTransferModes(TransferMode.COPY);
            event.consume();
        });
        view.setOnDragDropped(event -> {
            var files = event.getDragboard().getFiles();
            boolean accept = exists && !files.isEmpty() && !busy();
            if (accept) install(files);
            event.setDropCompleted(accept);
            event.consume();
        });
        working.addListener(ignored -> updateSelection());
        updateSelection();
        refresh();
    }

    Node view() { return view; }

    void refresh() {
        searchDelay.stop();
        if (working.get()) return;
        if (scan != null) scan.cancel();
        if (view.getCenter() == null) view.setCenter(new StackPane(new PclLoading("正在获取列表")));
        var current = folder;
        var query = search.getText().strip();
        var job = new Task<InstanceSchematics.Listing>() {
            @Override protected InstanceSchematics.Listing call() throws IOException {
                return InstanceSchematics.list(game, current, !query.isEmpty());
            }
        };
        scan = job;
        job.setOnSucceeded(event -> {
            if (scan != job) return;
            scan = null;
            var listing = job.getValue();
            exists = listing.exists();
            folder = listing.directory();
            entries = listing.entries();
            if (query.isEmpty()) selected.retainAll(entries);
            render();
        });
        job.setOnFailed(event -> {
            if (scan != job) return;
            scan = null;
            exists = false;
            selected.clear();
            updateSelection();
            view.setCenter(centered("读取投影原理图失败", VanillaDownloadPage.message(job.getException()),
                    button("刷新", () -> { folder = null; refresh(); })));
        });
        Thread.startVirtualThread(job);
    }

    private void render() {
        String query = search.getText().strip().toLowerCase(Locale.ROOT);
        if (!exists) {
            view.setCenter(centered("该实例不可用投影原理图",
                    "你可能需要先安装投影模组，如果已经安装过了投影模组请先启动一次游戏。\n也可能是你选择错了实例，请点击实例选择按钮切换实例。",
                    button("下载投影模组", downloadMod), button("实例选择", chooseInstance)));
            return;
        }
        boolean subfolder = !sameRoot(folder);
        back.setVisible(subfolder);
        back.setManaged(subfolder);
        shown = entries.stream().filter(entry -> entry.name().toLowerCase(Locale.ROOT).contains(query))
                .sorted(Comparator.comparing((Entry entry) -> !entry.folder()).thenComparing(order)).toList();
        if (entries.isEmpty() && query.isEmpty()) {
            var install = button("从文件安装", this::chooseFiles);
            install.getStyleClass().add("accent-button");
            var open = button("打开文件夹", this::open);
            String title = subfolder ? "该文件夹为空" : "尚未安装资源";
            String message = subfolder ? "你可以从已经下载好的文件安装资源"
                    : "你可以从已经下载好的文件安装资源。\n如果你已经安装了资源，可能是实例隔离设置有误，请在设置中调整实例隔离选项。";
            view.setCenter(subfolder ? centered(title, message, button("返回上级", this::back), install, open)
                    : centered(title, message, install, open));
        } else {
            rows.getChildren().setAll(shown.stream().map(this::row).toList());
            if (shown.isEmpty()) rows.getChildren().add(label("没有匹配的原理图", "card-text"));
            if (view.getCenter() != listView) view.setCenter(listView);
        }
        updateSelection();
    }

    private boolean sameRoot(Path path) {
        try {
            return path.equals(InstanceSchematics.root(game));
        } catch (IOException failure) {
            return false;
        }
    }

    private void back() { if (folder != null && !sameRoot(folder)) enter(folder.getParent()); }

    private void enter(Path path) {
        folder = path;
        selected.clear();
        search.clear();
        refresh();
    }

    private Node row(Entry entry) {
        var checkbox = new CheckBox();
        checkbox.setAccessibleText("选择 " + entry.name());
        checkbox.setSelected(selected.contains(entry));
        checkbox.disableProperty().bind(working);
        AppearanceControlMotion.install(checkbox);
        checkbox.setOnAction(event -> {
            if (checkbox.isSelected()) selected.add(entry);
            else selected.remove(entry);
            updateSelection();
        });
        var heading = label(entry.name(), "card-text");
        var detail = label(entry.folder() ? "文件夹" : entry.bytes() + " 字节", "help-row-description");
        var text = new VBox(2, heading, detail);
        text.setMinWidth(0);
        HBox.setHgrow(text, Priority.ALWAYS);
        var info = TaskMonitor.iconButton("详情 " + entry.name(), "lucide/info", 15, () -> info(entry));
        var reveal = TaskMonitor.iconButton("打开文件位置 " + entry.name(), "lucide/folder-open", 16, () -> reveal(entry));
        var actions = new HBox(2, info, reveal);
        if (entry.folder()) actions.getChildren().addFirst(TaskMonitor.iconButton("进入 " + entry.name(), "lucide/arrow-right",
                14, () -> enter(entry.path())));
        actions.setAlignment(Pos.CENTER_RIGHT);
        var image = PclArtwork.menuIcon(entry.folder() ? "lucide/folder-open" : "lucide/file-box", 22);
        var line = new HBox(8, checkbox, image, text, actions);
        line.getStyleClass().add("datapack-row");
        line.setMinHeight(42);
        line.setAlignment(Pos.CENTER_LEFT);
        UiMotion.revealActions(line, actions, 35, 85, 72);
        line.setOnMouseClicked(event -> {
            if (event.getButton() != javafx.scene.input.MouseButton.PRIMARY) return;
            for (var hit = event.getPickResult().getIntersectedNode(); hit != null && hit != line; hit = hit.getParent()) {
                if (hit == checkbox || hit == actions) return;
            }
            if (entry.folder()) enter(entry.path());
            else checkbox.fire();
        });
        return line;
    }

    private Node centered(String title, String message, Button... actions) {
        var heading = label(title, "instance-select-message-title");
        var divider = new Region();
        divider.getStyleClass().add("instance-select-message-rule");
        var text = label(message, "card-text");
        text.setWrapText(true);
        var buttons = new FlowPane(10, 8);
        for (var control : actions) {
            control.setMinWidth(130);
            buttons.getChildren().add(control);
        }
        buttons.setAlignment(Pos.CENTER);
        var body = new VBox(10, heading, divider, text, buttons);
        body.setAlignment(Pos.CENTER);
        body.getStyleClass().add("instance-select-message");
        var card = PclCard.fixedBody("", body);
        card.setMaxSize(500, Region.USE_PREF_SIZE);
        var pane = new StackPane(card);
        StackPane.setMargin(card, new Insets(40));
        return pane;
    }

    private MenuItem sort(MenuButton menu, String name, Comparator<Entry> comparator) {
        var option = new MenuItem(name);
        option.setOnAction(event -> {
            menu.setText("排序：" + name);
            order = comparator;
            render();
        });
        return option;
    }

    private static Button selectionButton(String text, String icon, Runnable action) {
        var control = button(text, action);
        control.getStyleClass().add("pcl-icon-text-button");
        PclArtwork.setIcon(control, icon, 15);
        return control;
    }

    private void updateSelection() {
        selectedCount.setText("已选择 " + selected.size() + " 个文件");
        selectionBar.setVisible(!selected.isEmpty());
        boolean all = !shown.isEmpty() && selected.containsAll(shown);
        selectAll.setText(all ? "取消全选" : "全选");
        selectAll.setDisable(working.get() || shown.isEmpty());
        delete.setDisable(working.get());
    }

    private void selectAll() {
        if (selected.containsAll(shown)) selected.removeAll(shown);
        else selected.addAll(shown);
        render();
    }

    private void info(Entry entry) {
        var task = new Task<String>() {
            @Override protected String call() throws Exception {
                return InstanceSchematics.details(game, entry).entrySet().stream()
                        .map(item -> item.getKey() + "：" + item.getValue()).collect(java.util.stream.Collectors.joining("\n"));
            }
        };
        task.setOnSucceeded(event -> {
            if (view.getScene() != null) PclDialogs.waitForMessage(owner, entry.name(), task.getValue(), false, new ButtonType("返回"));
        });
        task.setOnFailed(event -> notices.post("读取原理图详情失败：" + VanillaDownloadPage.message(task.getException()), Notifications.Kind.ERROR));
        Thread.startVirtualThread(task);
    }

    private void reveal(Entry entry) {
        try {
            FileManager.reveal(InstanceSchematics.locate(game, entry));
        } catch (IOException error) {
            notices.post("无法打开文件位置：" + error.getMessage(), Notifications.Kind.ERROR);
        }
    }

    private void open() {
        try {
            FileManager.open(folder);
        } catch (IOException error) {
            notices.post("无法打开文件夹：" + error.getMessage(), Notifications.Kind.ERROR);
        }
    }

    private void chooseFiles() {
        if (busy()) return;
        var picker = new FileChooser();
        picker.setTitle("选择要安装的投影原理图");
        picker.getExtensionFilters().add(new FileChooser.ExtensionFilter("投影原理图", "*.litematic", "*.schem", "*.schematic", "*.nbt"));
        var files = picker.showOpenMultipleDialog(owner.getScene().getWindow());
        if (files != null) install(files);
    }

    private void install(List<java.io.File> files) {
        var destination = folder;
        modify("安装", () -> InstanceSchematics.install(game, destination, files.stream().map(java.io.File::toPath).toList()));
    }

    private void remove(List<Entry> targets, boolean permanently) {
        if (targets.isEmpty() || busy()) return;
        String message = permanently ? "永久删除选中的 " + targets.size() + " 项？此操作无法撤销。"
                : "将选中的 " + targets.size() + " 项移至回收站？";
        if (PclDialogs.confirm(owner, "删除投影原理图", message, permanently)) {
            modify("删除", () -> InstanceSchematics.remove(game, targets, permanently));
        }
    }

    private void modify(String action, Callable<List<String>> work) {
        if (busy()) return;
        if (scan != null) scan.cancel();
        scan = null;
        working.set(true);
        writing.accept(true);
        var task = new Task<List<String>>() {
            @Override protected List<String> call() throws Exception { return work.call(); }
        };
        task.setOnSucceeded(event -> {
            finishWrite();
            var failures = task.getValue();
            if (failures.isEmpty()) notices.post(action + "完成", Notifications.Kind.SUCCESS);
            else PclDialogs.message(owner, action + "结果", String.join("\n", failures), true);
        });
        task.setOnFailed(event -> {
            finishWrite();
            notices.post(action + "失败：" + VanillaDownloadPage.message(task.getException()), Notifications.Kind.ERROR);
        });
        Thread.startVirtualThread(task);
    }

    private void finishWrite() {
        selected.clear();
        working.set(false);
        writing.accept(false);
        refresh();
    }

    private boolean busy() {
        if (!working.get() && !instanceBusy.getAsBoolean()) return false;
        notices.post("请等当前游戏、安装或补全任务结束。", Notifications.Kind.INFO);
        return true;
    }

    private void export() {
        var directory = folder;
        var txt = new ButtonType("TXT 格式");
        var csv = new ButtonType("CSV 格式");
        var choice = PclDialogs.waitForMessage(owner, "选择导出模式", "请选择资源信息的导出格式。", false,
                txt, csv, ButtonType.CANCEL);
        if (choice != txt && choice != csv) return;
        String suffix = choice == csv ? ".csv" : ".txt";
        var picker = new FileChooser();
        picker.setTitle("选择保存位置");
        picker.setInitialFileName(instanceName + "已安装的资源信息" + suffix);
        picker.getExtensionFilters().add(new FileChooser.ExtensionFilter(choice.getText(), "*" + suffix));
        var file = picker.showSaveDialog(owner.getScene().getWindow());
        if (file == null) return;
        Thread.startVirtualThread(() -> {
            try {
                var copy = InstanceSchematics.list(game, directory, true).entries();
                if (choice == txt) Files.write(file.toPath(), copy.stream().map(Entry::name).toList());
                else {
                    try (var out = Files.newBufferedWriter(file.toPath())) {
                        out.write("\ufeff文件名,资源名称,资源版本,此版本更新时间,Mod ID,对应平台工程 ID,文件大小（字节）,文件路径,内嵌模组\n");
                        for (var entry : copy) {
                            out.write(csvValue(entry.name()) + ",,,,,," + entry.bytes() + "," + csvValue(entry.path().toString()) + ",");
                            out.newLine();
                        }
                    }
                }
                try {
                    FileManager.reveal(file.toPath());
                } catch (IOException error) {
                    notices.post("已导出 " + file.getName() + "，无法打开文件位置", Notifications.Kind.INFO);
                }
            } catch (IOException error) {
                notices.post("导出资源信息失败：" + error.getMessage(), Notifications.Kind.ERROR);
            }
        });
    }

    private static String csvValue(String value) {
        String trimmed = value.stripLeading();
        if (!trimmed.isEmpty() && "=+-@".indexOf(trimmed.charAt(0)) >= 0) value = "'" + value;
        return "\"" + value.replace("\"", "\"\"") + "\"";
    }
}
