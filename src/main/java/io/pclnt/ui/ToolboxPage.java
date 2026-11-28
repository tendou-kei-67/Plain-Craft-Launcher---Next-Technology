package io.pclnt.ui;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.HashSet;
import java.util.Locale;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.function.Supplier;
import javafx.concurrent.Task;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Parent;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Hyperlink;
import javafx.scene.control.TextField;
import javafx.scene.control.ToggleGroup;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.DirectoryChooser;

import static io.pclnt.ui.LauncherController.content;
import static io.pclnt.ui.LauncherController.label;
import static io.pclnt.ui.LauncherController.section;
import static io.pclnt.ui.LauncherController.sidebar;
import static io.pclnt.ui.VanillaDownloadPage.button;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

final class ToolboxPage {
    private final AppearanceOptions options;
    private final Notifications notifications;
    private final Parent owner;
    private final Parent view;
    private final TaskMonitor tasks;
    private final Supplier<String> cleanupUnavailableMessage;
    private final Runnable restartAfterCleanup;
    private final HttpClient client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL)
            .connectTimeout(Duration.ofSeconds(15)).build();
    private final TextField url = input("下载地址");
    private final TextField folder = input("保存到");
    private final TextField name = input("文件名");
    private final Button start = button("开始下载", this::download);
    private final Button open = button("打开文件夹", this::openFolder);
    private final Set<Path> downloadTargets = new HashSet<>();
    private String suggestedName = "";

    ToolboxPage(AppearanceOptions options, Notifications notifications, Parent owner, TaskMonitor tasks,
                Runnable openTasks, Supplier<String> cleanupUnavailableMessage, Runnable restartAfterCleanup) {
        this.options = options;
        this.notifications = notifications;
        this.owner = owner;
        this.tasks = tasks;
        this.cleanupUnavailableMessage = cleanupUnavailableMessage;
        this.restartAfterCleanup = restartAfterCleanup;

        var clean = new Button("清理游戏垃圾");
        clean.setId("cleanGameJunk");
        clean.getStyleClass().add("outline-button");
        UiMotion.installPress(clean);
        clean.setMinWidth(120);
        clean.setTooltip(new Tooltip("清理 PCL-NT 的缓存与 MC 的日志、崩溃报告等垃圾文件"));
        clean.setOnAction(event -> startCleanup(clean));
        var luck = button("今日人品", this::dailyLuck);
        luck.setMinWidth(100);
        var tools = new FlowPane(15, 15, clean, luck);
        boolean windows = WindowsMemory.supported();
        if (windows) {
            var shortcut = new Button("创建快捷方式");
            shortcut.getStyleClass().add("outline-button");
            UiMotion.installPress(shortcut);
            shortcut.setOnAction(event -> createShortcut(shortcut));
            shortcut.setId("createLauncherShortcut");
            shortcut.setMinWidth(120);
            shortcut.setTooltip(new Tooltip("创建一个指向 PCL-NT 的快捷方式"));
            tools.getChildren().add(shortcut);
        }
        var count = button("查看启动计数", this::launchCount);
        count.setMinWidth(120);
        tools.getChildren().add(count);
        if (windows) {
            var optimize = new Button("内存优化");
            optimize.getStyleClass().add("outline-button");
            UiMotion.installPress(optimize);
            optimize.setOnAction(event -> optimizeMemory(optimize));
            optimize.setMinWidth(112);
            tools.getChildren().add(optimize);
        }
        tools.getStyleClass().add("toolbox-actions");
        var officialSkin = new io.pclnt.minecraft.OfficialSkin(HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10)).build());
        var cards = content(PclCard.fixedBody("百宝箱", tools), downloadCard(),
                new OfficialSkinTool(owner, notifications, officialSkin).card(), new ServerQueryTool().card(),
                new AchievementTool(owner, notifications, client).card(),
                new SkinAvatarTool(owner, notifications).card());
        var group = new ToggleGroup();
        var toolbox = SidebarItem.page("百宝箱", "toolbox", 17, group, () -> {});
        toolbox.toggle().setSelected(true);
        var heading = label("奇妙小工具", "settings-group-title");
        javafx.scene.layout.VBox.setMargin(heading, new javafx.geometry.Insets(0, 0, 0, 13));
        var taskPage = SidebarItem.action("任务管理", "task-manager", 17, openTasks);
        SettingsPage.bindVisible(toolbox, options.visible(AppearanceOptions.TOOLS_BOX));
        SettingsPage.bindVisible(cards, options.visible(AppearanceOptions.TOOLS_BOX));
        SettingsPage.bindVisible(taskPage, options.visible(AppearanceOptions.TOOLS_TASKS));
        var navigation = sidebar(heading, toolbox, taskPage);
        navigation.getStyleClass().add("pcl-sidebar");
        view = section(navigation, cards);
    }

    Parent view() { return view; }

    private void startCleanup(Button button) {
        if (!canClean()) return;
        button.setDisable(true);
        if (!PclDialogs.confirm(owner, "清理确认", "即将清理游戏日志、错误报告、缓存等文件。\n"
                + "是否确认继续？\n\n清理完成后，PCL-NT 将自动重启。") || !canClean()) {
            button.setDisable(false);
            return;
        }
        var roots = options.gameFolders.entries().stream().map(GameFolders.Folder::path).toList();
        var progress = PclDialogs.openForm(owner, "清理游戏垃圾", PclDialogs.caption("正在清理游戏日志和缓存……"), ignored -> {});
        var task = new Task<GameCleanup.Result>() {
            @Override protected GameCleanup.Result call() { return GameCleanup.run(roots); }
        };
        task.setOnSucceeded(event -> {
            progress.close();
            button.setDisable(false);
            var result = task.getValue();
            if (result.skipped() > 0) {
                notifications.post("已清理 " + result.deleted() + " 个文件，" + result.skipped() + " 项无法清理。", Notifications.Kind.ERROR);
            } else if (result.deleted() == 0) {
                notifications.post("没有找到任何可以清理的文件！", Notifications.Kind.INFO);
            } else {
                PclDialogs.openMessage(owner, "缓存已清理", "清理了 " + result.deleted() + " 个文件！\nPCL-NT 即将自动重启……",
                        false, answer -> { if (answer == ButtonType.OK) restartAfterCleanup.run(); }, ButtonType.OK);
            }
        });
        task.setOnFailed(event -> {
            progress.close();
            button.setDisable(false);
            notifications.post("清理游戏垃圾失败：" + VanillaDownloadPage.message(task.getException()), Notifications.Kind.ERROR);
        });
        Thread.startVirtualThread(task);
    }

    private boolean canClean() {
        String message = cleanupUnavailableMessage.get();
        if (message.isBlank()) return true;
        notifications.post(message, Notifications.Kind.INFO);
        return false;
    }

    private void createShortcut(Button button) {
        button.setDisable(true);
        boolean started = false;
        try {
            var locations = WindowsLauncherShortcut.locations();
            var desktop = new ButtonType("桌面");
            var startMenu = new ButtonType("开始菜单");
            var choice = PclDialogs.waitForMessage(owner, "选择快捷方式位置",
                    "这个快捷方式不会自动移除，在删除或移动启动器前请手动移除快捷方式。\n\n"
                    + "桌面位置：" + locations.desktop() + "\n开始菜单位置：" + locations.startMenu(),
                    false, ButtonType.CANCEL, desktop, startMenu);
            if (choice != desktop && choice != startMenu) return;
            var task = new Task<Void>() {
                @Override protected Void call() throws IOException, InterruptedException {
                    WindowsLauncherShortcut.create(choice == desktop ? locations.desktop() : locations.startMenu(), options.directory);
                    return null;
                }
            };
            task.setOnSucceeded(event -> {
                button.setDisable(false);
                notifications.post("已在" + choice.getText() + "创建快捷方式", Notifications.Kind.SUCCESS);
            });
            task.setOnFailed(event -> {
                button.setDisable(false);
                notifications.post("创建快捷方式失败：" + VanillaDownloadPage.message(task.getException()), Notifications.Kind.ERROR);
            });
            Thread.startVirtualThread(task);
            started = true;
        } catch (IOException | LinkageError failure) {
            notifications.post("创建快捷方式失败：" + failure.getMessage(), Notifications.Kind.ERROR);
        } finally {
            if (!started) button.setDisable(false);
        }
    }

    private void optimizeMemory(Button button) {
        button.setDisable(true);
        button.setText("优化中……");
        var task = new Task<WindowsMemory.Result>() {
            @Override protected WindowsMemory.Result call() throws Exception {
                return WindowsMemory.optimize();
            }
        };
        task.setOnSucceeded(event -> {
            button.setDisable(false);
            button.setText("内存优化");
            var result = task.getValue();
            if (result.processes() == 0) {
                notifications.post("没有可优化的后台进程。", Notifications.Kind.INFO);
            } else {
                notifications.post(String.format(Locale.ROOT, "已优化 %d 个后台进程，工作集减少约 %.0f MB。",
                        result.processes(), result.reducedBytes() / 1048576.0), Notifications.Kind.SUCCESS);
            }
        });
        task.setOnFailed(event -> {
            button.setDisable(false);
            button.setText("内存优化");
            notifications.post(VanillaDownloadPage.message(task.getException()), Notifications.Kind.ERROR);
        });
        Thread.startVirtualThread(task);
    }

    private Parent downloadCard() {
        folder.setText(options.toolDownloadFolder.get());
        if (folderPath() == null) folder.setText(options.directory.resolve("MyDownload").toString());
        folder.textProperty().addListener((observable, old, value) -> {
            if (folderPath() != null) options.toolDownloadFolder.set(value.strip());
            updateButtons();
        });
        url.textProperty().addListener((observable, old, value) -> {
            var source = downloadSource(value);
            if (name.getText().isEmpty() || name.getText().equals(suggestedName)) {
                suggestedName = source != null && validFileName(source.name()) ? source.name() : "";
                name.setText(suggestedName);
            }
            updateButtons();
        });
        name.textProperty().addListener(ignored -> updateButtons());

        var fields = new GridPane();
        fields.setHgap(0);
        fields.setVgap(10);
        var select = new Hyperlink("选择");
        select.setOnAction(event -> chooseFolder());
        GridPane.setMargin(select, new Insets(0, 5, 0, 10));
        fields.addRow(0, downloadLabel("下载地址", url), url);
        fields.addRow(1, downloadLabel("保存到", folder), folder, select);
        fields.addRow(2, downloadLabel("文件名", name), name);
        GridPane.setColumnSpan(url, 2);
        GridPane.setColumnSpan(name, 2);
        for (var input : new TextField[]{url, folder, name}) {
            GridPane.setHgrow(input, Priority.ALWAYS);
        }
        start.getStyleClass().add("accent-button");
        start.setPrefWidth(140);
        open.setPrefWidth(140);
        var actions = new HBox(15, start, open);
        actions.setAlignment(Pos.CENTER);
        updateButtons();
        var description = label("输入文件地址、保存位置和文件名即可下载。部分网站（例如百度网盘）可能返回 403，拒绝直接下载。", "card-text");
        description.setWrapText(true);
        VBox.setMargin(fields, new Insets(10, 0, 0, 0));
        VBox.setMargin(actions, new Insets(15, 15, 0, 0));
        var body = new VBox(description, fields, actions);
        body.getStyleClass().add("toolbox-download-body");
        return PclCard.fixedBody("下载自定义文件", body);
    }

    private static javafx.scene.control.Label downloadLabel(String text, TextField field) {
        var label = label(text, "card-text");
        label.setLabelFor(field);
        GridPane.setMargin(label, new Insets(0, 25, 0, 0));
        return label;
    }

    private void updateButtons() {
        var destination = folderPath();
        var source = downloadSource(url.getText());
        var target = downloadTarget(destination);
        boolean duplicate = target != null && targetInUse(target);
        validation(url, source == null ? "输入的网址无效！" : null);
        validation(folder, destination == null ? "文件夹路径存在错误！" : null);
        validation(name, !validFileName(name.getText().strip()) ? "文件名无效！"
                : duplicate ? "不可与现有文件或下载任务重名！" : null);
        start.setDisable(source == null || target == null || duplicate);
        open.setDisable(destination == null);
    }

    private static void validation(TextField field, String error) {
        boolean invalid = error != null && !field.getText().isBlank();
        field.pseudoClassStateChanged(javafx.css.PseudoClass.getPseudoClass("download-invalid"), invalid);
        field.setTooltip(invalid ? new Tooltip(error) : null);
    }

    private void chooseFolder() {
        var chooser = new DirectoryChooser();
        chooser.setTitle("选择文件保存位置");
        var current = folderPath();
        if (current != null && Files.isDirectory(current)) {
            chooser.setInitialDirectory(current.toFile());
        }
        var selected = chooser.showDialog(owner.getScene().getWindow());
        if (selected != null) {
            folder.setText(selected.getAbsolutePath());
        }
    }

    private void openFolder() {
        var directory = folderPath();
        if (directory == null) return;
        Thread.startVirtualThread(() -> {
            try {
                Files.createDirectories(directory);
                FileManager.open(directory);
            } catch (IOException failure) {
                notifications.post("打开下载文件夹失败：" + VanillaDownloadPage.message(failure), Notifications.Kind.ERROR);
            }
        });
    }

    record DownloadSource(URI url, Path share, String name) {}

    static DownloadSource downloadSource(String text) {
        String value = text.strip();
        try {
            if (WindowsMemory.supported() && value.startsWith("\\\\")) {
                String[] unc = value.substring(2).split("[\\\\/]", -1);
                if (unc.length < 3 || !validFileName(unc[0]) || !validFileName(unc[1])) return null;
                Path file = Path.of(value).normalize();
                return file.getFileName() == null ? null : new DownloadSource(null, file, file.getFileName().toString());
            }
            var source = URI.create(value);
            var scheme = source.getScheme();
            if (source.getHost() == null || !("https".equalsIgnoreCase(scheme) || "http".equalsIgnoreCase(scheme))) return null;
            // Decode only the final segment so an escaped slash cannot turn into a different name.
            String path = source.getRawPath();
            String name = URI.create("/" + path.substring(path.lastIndexOf('/') + 1)).getPath().substring(1);
            return new DownloadSource(source, null, name);
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    private Path folderPath() {
        try {
            var path = Path.of(folder.getText().strip());
            return path.isAbsolute() && (isUnc(path) || !Files.isRegularFile(path)) ? path.normalize() : null;
        } catch (InvalidPathException ignored) {
            return null;
        }
    }

    private static boolean validFileName(String value) {
        return !value.isBlank() && !value.endsWith(".")
                && !value.matches("(?i)(CON|PRN|AUX|NUL|COM[1-9¹²³]|LPT[1-9¹²³])(?:\\..*)?")
                && value.codePoints().noneMatch(code -> Character.isISOControl(code) || "<>:\"/\\|?*".indexOf(code) >= 0);
    }

    private Path downloadTarget(Path directory) {
        var filename = name.getText().strip();
        return directory == null || !validFileName(filename) ? null : directory.resolve(filename);
    }

    private boolean targetInUse(Path target) {
        return downloadTargets.contains(target) || !isUnc(target) && Files.exists(target, NOFOLLOW_LINKS);
    }

    private static boolean isUnc(Path path) {
        return path.getRoot().toString().startsWith("\\\\");
    }

    private void download() {
        var source = downloadSource(url.getText());
        var target = downloadTarget(folderPath());
        if (source == null || target == null || targetInUse(target)) return;
        downloadTargets.add(target);
        var filename = target.getFileName().toString();
        var task = new Task<Void>() {
            @Override protected Void call() throws Exception {
                downloadFile(source, target, this::updateProgress);
                return null;
            }
        };
        task.setOnSucceeded(event -> {
            downloadTargets.remove(target);
            updateButtons();
            notifications.post("自定义下载文件：" + filename + " 完成！", Notifications.Kind.SUCCESS);
        });
        task.setOnFailed(event -> {
            downloadTargets.remove(target);
            updateButtons();
            if (task.getException() instanceof InterruptedException) {
                notifications.post("自定义下载文件：" + filename + " 已取消！", Notifications.Kind.INFO);
            } else {
                PclDialogs.message(owner, "下载失败", "自定义下载文件：" + filename + "\n"
                        + VanillaDownloadPage.message(task.getException()), true);
            }
        });
        tasks.start("自定义下载文件：" + filename, filename, task, source.url() != null, true);
        url.clear();
        name.clear();
        updateButtons();
    }

    private void downloadFile(DownloadSource source, Path target, BiConsumer<Long, Long> progress) throws Exception {
        if (Thread.interrupted()) throw new InterruptedException();
        Files.createDirectories(target.getParent());
        if (Files.exists(target, NOFOLLOW_LINKS)) throw new IOException("目标文件已存在，请使用其他文件名。");
        var temporary = Files.createTempFile(target.getParent(), ".pcl-nt-", ".part");
        try {
            if (source.url() != null) downloadHttp(source.url(), temporary, target);
            else copyShare(source.share(), temporary, target, progress);
            if (Thread.interrupted()) throw new InterruptedException();
            Files.move(temporary, target);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private void downloadHttp(URI source, Path temporary, Path target) throws Exception {
        var request = HttpRequest.newBuilder(source).timeout(Duration.ofMinutes(10)).build();
        var handler = io.pclnt.minecraft.TaskIo.download(temporary, target);
        var transfer = client.sendAsync(request, info -> info.statusCode() == 200
                ? handler.apply(info) : HttpResponse.BodySubscribers.replacing(temporary));
        try {
            var response = transfer.get(10, TimeUnit.MINUTES);
            if (response.statusCode() != 200) throw new IOException("HTTP " + response.statusCode());
        } catch (ExecutionException failure) {
            if (failure.getCause() instanceof IOException error) throw error;
            throw failure;
        } finally {
            transfer.cancel(true);
        }
    }

    private static void copyShare(Path source, Path temporary, Path target, BiConsumer<Long, Long> progress)
            throws IOException, InterruptedException {
        if (!Files.isRegularFile(source)) throw new IOException("共享路径中没有找到文件");
        long size = Files.size(source), copied = 0;
        io.pclnt.minecraft.TaskIo.currentFile(target);
        try (var input = io.pclnt.minecraft.TaskIo.read(Files.newInputStream(source));
             var output = io.pclnt.minecraft.TaskIo.write(Files.newOutputStream(temporary))) {
            var buffer = new byte[64 * 1024];
            for (int count; (count = input.read(buffer)) >= 0;) {
                if (Thread.interrupted()) throw new InterruptedException();
                output.write(buffer, 0, count);
                copied += count;
                progress.accept(copied, size);
            }
        } catch (java.io.InterruptedIOException | java.nio.channels.ClosedByInterruptException failure) {
            throw new InterruptedException(failure.getMessage());
        }
    }

    private void dailyLuck() {
        var day = LocalDate.now();
        int hash = 5381;
        for (char character : (day.format(DateTimeFormatter.BASIC_ISO_DATE) + options.directory).toCharArray()) {
            hash = hash * 33 + character;
        }
        int score = new Random(hash & Integer.MAX_VALUE).nextInt(101);
        String rating = switch (score) {
            case 100 -> "100！100！";
            default -> score >= 95 ? "差一点就到100了呢..." : score >= 90 ? "好评如潮！"
                    : score >= 60 ? "还行啦，还行啦" : score >= 40 ? "勉强还行吧..."
                    : score >= 30 ? "呜..." : score >= 10 ? "不会吧！" : "（是百分制哦）";
        };
        PclDialogs.message(owner, "今日人品 - " + day,
                "你今天的人品值是：" + score + (score >= 60 ? "！" : "... ") + rating, score <= 30);
    }

    private void launchCount() {
        var count = String.format(Locale.getDefault(), "%,d", options.launchCount.get());
        PclDialogs.message(owner, "查看启动计数", "PCL-NT 已经为你启动了 " + count + " 次游戏了。", false);
    }

    private static TextField input(String title) {
        var field = new TextField();
        field.getStyleClass().add("account-input");
        field.setAccessibleText(title);
        return field;
    }
}
