package io.pclnt.ui;

import io.pclnt.minecraft.JavaInstallations;
import io.pclnt.minecraft.LauncherRelease;
import io.pclnt.minecraft.ModpackExport;
import io.pclnt.minecraft.ModpackExportConfig;
import io.pclnt.minecraft.ModpackExportOptions;
import io.pclnt.minecraft.TaskIo;
import io.pclnt.minecraft.VanillaInstaller;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import javafx.application.Platform;
import javafx.concurrent.Task;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.control.TextFormatter;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;

import static io.pclnt.ui.LauncherController.content;
import static io.pclnt.ui.LauncherController.label;
import static io.pclnt.ui.SettingsPage.bindVisible;
import static io.pclnt.ui.VanillaDownloadPage.button;
import static io.pclnt.ui.VanillaDownloadPage.message;

final class InstanceExportPage {
    private static final String SHADER_SETTINGS = "光影包设置";
    private static final String ZIP = ".zip";
    private static final String MRPACK = ".mrpack";

    private record Entry(ModpackExportOptions.Choice choice, CheckBox check, List<Entry> children) {}
    private record Inventory(String basics, boolean optifine, String javaWarning, boolean javaMissing,
                             JavaInstallations.Installation java, List<ModpackExportOptions.Choice> choices) {}

    private final VanillaInstaller.Instance instance;
    private final VanillaInstaller installer;
    private final Path root;
    private final String javaPreference;
    private final String summary;
    private final Path launcherData;
    private final Notifications notifications;
    private final Node owner;
    private final BooleanSupplier busy;
    private final Consumer<Boolean> resourceWrite;
    private final InstanceResourcesPage.DatapackServices services;
    private final Runnable showTasks;
    private final TextField name;
    private final TextField version = textField("整合包版本", "1.0.0");
    private final VBox options = new VBox();
    private final List<Entry> entries = new ArrayList<>();
    private final CheckBox embed = checkbox("打包资源文件，以避免在导入时下载", "", false);
    private final CheckBox modrinth = checkbox("仅从 Modrinth 下载资源文件", "", false);
    private final CheckBox includeLauncher = checkbox("PCL-NT 启动器程序", "从 GitHub Releases 获取目标系统的 JAR", false);
    private final CheckBox launcherCustom = checkbox("PCL-NT 个性化内容", "附带本机的主页、背景和音乐等", true);
    private final CheckBox includeJava = checkbox("版本文件夹中的 Java", "", true);
    private final ComboBox<LauncherRelease> launcherPlatform = new ComboBox<>();
    private ModpackExportConfig imported;
    private Path javaHome;
    private Path lastConfig;

    InstanceExportPage(VanillaInstaller.Instance instance, VanillaInstaller installer, Path root, String javaPreference,
                       String summary, Path launcherData, Notifications notifications, Node owner, BooleanSupplier busy,
                       Consumer<Boolean> resourceWrite, InstanceResourcesPage.DatapackServices services, Runnable showTasks) {
        this.instance = instance;
        this.installer = installer;
        this.root = root;
        this.javaPreference = javaPreference;
        this.summary = summary;
        this.launcherData = launcherData;
        this.notifications = notifications;
        this.owner = owner;
        this.busy = busy;
        this.resourceWrite = resourceWrite;
        this.services = services;
        this.showTasks = showTasks;
        launcherPlatform.getItems().setAll(LauncherRelease.values());
        launcherPlatform.setValue(LauncherRelease.current());
        launcherPlatform.setAccessibleText("启动器目标系统");
        launcherPlatform.getStyleClass().add("account-input");
        name = textField("整合包名称", instance.id());
        name.focusedProperty().addListener((ignored, before, focused) -> {
            if (focused && name.getText().isEmpty()) {
                name.setText(name.getPromptText());
                name.end();
            }
        });
    }

    Node view() {
        var start = button("开始导出", this::start);
        start.setId("instanceExportStart");
        start.getStyleClass().add("instance-export-start");
        PclArtwork.setIcon(start, "lucide/package", 20);
        start.setDisable(true);
        var mainField = field("整合包名称", name);
        var versionField = field("整合包版本", version);
        var fields = new HBox(20, mainField, versionField);
        fields.getStyleClass().add("instance-export-fields");
        HBox.setHgrow(mainField, Priority.ALWAYS);
        versionField.prefWidthProperty().bind(fields.widthProperty().multiply(.27));
        versionField.setMinWidth(135);

        var notice = label("", "label");
        var banner = new HBox(notice);
        banner.getStyleClass().add("instance-setting-hint");
        banner.setVisible(false);
        banner.managedProperty().bind(banner.visibleProperty());
        var reset = button("重置", () -> {});
        var heading = new HBox(12, label("导出内容列表", "instance-export-title"), reset);
        heading.setAlignment(Pos.CENTER_LEFT);
        updateOverrideLabel(reset, false);
        var list = new VBox(4, heading, options);
        list.getStyleClass().add("instance-export-list");
        options.managedProperty().bind(options.visibleProperty());
        options.setId("instanceExportOptions");
        options.getChildren().add(label("正在检查可导出的内容……", "help-row-description"));
        var scroll = content(banner, PclCard.fixedBody("", fields), PclCard.fixedBody("", list), advanced(reset));
        scroll.getStyleClass().add("instance-export-scroll");
        reset.setOnAction(event -> {
            imported = null;
            options.setVisible(true);
            updateOverrideLabel(reset, false);
            scroll.setVvalue(0);
        });
        var surface = new StackPane(scroll, start);
        surface.setFocusTraversable(true);
        StackPane.setAlignment(start, Pos.BOTTOM_CENTER);
        StackPane.setMargin(start, new Insets(0, 0, 19, 0));
        scan(banner, notice, start);
        return surface;
    }

    private void scan(HBox banner, Label notice, javafx.scene.control.Button start) {
        var task = new Task<Inventory>() {
            @Override protected Inventory call() throws IOException {
                var metadata = installer.describe(instance);
                boolean optifine = metadata.loaders().contains("OptiFine");
                var result = ModpackExportOptions.scan(root, metadata.loaders().stream().anyMatch(l -> !l.equals("OptiFine")), optifine);
                var basics = io.pclnt.minecraft.InstanceMaintenance.components(installer, instance);
                String loader = String.join("、", metadata.loaders().stream().map(name -> name + " "
                        + basics.getOrDefault(name, "")).map(String::strip).toList());
                String gameType = switch (metadata.type()) {
                    case "release" -> "正式版 ";
                    case "snapshot" -> "快照 ";
                    case "old_alpha", "old_beta" -> "远古版 ";
                    default -> "";
                };
                var game = gameType + metadata.gameVersion() + (loader.isBlank() ? "" : "，" + loader);
                String warning = "";
                boolean missing = false;
                JavaInstallations.Installation bundled = null;
                if (!javaPreference.isBlank()) {
                    var selected = Path.of(javaPreference);
                    var folder = instance.directory().toAbsolutePath().normalize();
                    if (selected.toAbsolutePath().normalize().startsWith(folder)) {
                        try {
                            var runtime = JavaInstallations.inspect(selected);
                            if (runtime.executable().startsWith(folder.toRealPath())) bundled = runtime;
                            else warning = "所选 Java 指向版本文件夹以外的位置，接收者需自行选择 Java。";
                        } catch (IOException failure) {
                            missing = true;
                            warning = "版本文件夹中的 Java 不可用，请先在版本设置中重新选择。";
                        }
                    } else {
                        warning = "此版本使用了指定的 Java 路径，接收者需自行选择 Java。";
                    }
                }
                return new Inventory(game, optifine && new ModpackExport(installer).hasStandaloneOptiFine(instance),
                        warning, missing, bundled, result);
            }
        };
        task.setOnSucceeded(event -> {
            var data = task.getValue();
            var lines = new ArrayList<String>();
            if (data.optifine()) lines.add("Modrinth 整合包无法声明独立安装的 OptiFine 组件。");
            if (!data.javaWarning().isEmpty()) lines.add(data.javaWarning());
            if (!lines.isEmpty()) {
                notice.setText(String.join("\n", lines));
                banner.getStyleClass().add(data.javaMissing() ? "instance-setting-hint-red" : "instance-setting-hint-yellow");
                banner.setVisible(true);
            }
            var base = checkbox("游戏本体", data.basics(), true);
            base.setDisable(true);
            options.getChildren().setAll(base);
            for (var choice : data.choices()) add(options, entries, choice, choice.title().equals("游戏本体设置")
                    || choice.title().equals("游戏本体个人信息") || choice.title().equals("OptiFine 设置"));
            if (data.java() != null) {
                javaHome = data.java().executable().getParent().getParent();
                setCaption(includeJava, "版本文件夹中的 Java", "Java " + data.java().major() + " · "
                        + instance.directory().toAbsolutePath().normalize().relativize(javaHome));
                options.getChildren().add(includeJava);
            }
            var platform = new HBox(10, label("启动器目标系统", "label"), launcherPlatform);
            platform.setAlignment(Pos.CENTER_LEFT);
            var custom = new VBox(3, platform, launcherCustom);
            custom.setPadding(new Insets(0, 0, 0, 30));
            bindVisible(custom, includeLauncher.selectedProperty());
            options.getChildren().addAll(includeLauncher, custom);
            start.setDisable(data.javaMissing());
        });
        task.setOnFailed(event -> options.getChildren().setAll(label("无法读取版本内容：" + message(task.getException()),
                "help-row-description")));
        Thread.startVirtualThread(task);
    }

    private void add(VBox box, List<Entry> list, ModpackExportOptions.Choice choice, boolean indented) {
        var check = checkbox(choice.title(), choice.description(), choice.checked());
        if (indented) check.setPadding(new Insets(0, 0, 0, 30));
        box.getChildren().add(check);
        var children = new ArrayList<Entry>();
        if (!choice.children().isEmpty()) {
            var group = new VBox();
            group.setPadding(new Insets(0, 0, 0, 30));
            choice.children().forEach(child -> add(group, children, child, false));
            bindVisible(group, check.selectedProperty());
            box.getChildren().add(group);
        }
        list.add(new Entry(choice, check, children));
    }

    private PclCard advanced(javafx.scene.control.Button reset) {
        var embedWarning = label("资源文件将随包分发。公开发布前，请核对各资源的再分发许可。", "help-hint");
        bindVisible(embedWarning, embed.selectedProperty());
        embed.setTooltip(new Tooltip("直接打包 Mod、资源包和光影包，导入时无需重新下载这些文件。"));
        modrinth.setTooltip(new Tooltip("只查询 Modrinth。未匹配的文件仍会随包保存。"));
        modrinth.disableProperty().bind(embed.selectedProperty());
        embed.selectedProperty().addListener((ignored, before, selected) -> { if (selected) modrinth.setSelected(false); });
        var formatHint = label("取消附带 PCL-NT 启动器后，可以使用 .mrpack 格式。", "help-hint");
        bindVisible(formatHint, modrinth.selectedProperty().and(includeLauncher.selectedProperty()));
        var tip = label("配置文件可以精确指定导出规则、输出位置和附加文件。先保存配置，编辑后再读取。", "help-hint");
        tip.setMaxWidth(Double.MAX_VALUE);
        var dismiss = TaskMonitor.iconButton("关闭提示", "lucide/x", 12, () -> {});
        var tipRow = new HBox(8, tip, dismiss);
        tipRow.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(tip, Priority.ALWAYS);
        dismiss.setOnAction(event -> { tipRow.setVisible(false); tipRow.setManaged(false); });
        var read = button("读取配置", () -> readConfig(reset));
        read.getStyleClass().add("accent-button");
        var actions = new FlowPane(20, 8, read, button("保存配置", this::saveConfig), button("整合包制作指南", this::guide));
        actions.getStyleClass().add("instance-export-actions");
        var tail = new VBox(10, tipRow, actions);
        var body = new VBox(3, embedWarning, embed, modrinth, formatHint, tail);
        body.getStyleClass().add("instance-export-advanced");
        VBox.setMargin(tail, new Insets(15, 0, 0, 0));
        return PclCard.foldable("高级选项", body, false);
    }

    private void guide() {
        PclDialogs.message(owner, "整合包制作指南",
                "选择游戏设置、Mod 和希望分享的资源。游戏文件和加载器由接收方的启动器按索引安装。\n\n"
                + "使用 .mrpack 在兼容启动器中导入。若要附带 PCL-NT，选择目标系统并导出 ZIP，启动器会自动从 GitHub 获取。\n\n"
                + "高级选项允许保存文本配置。规则越靠后优先级越高，使用 ! 排除文件，追加内容可放到归档根目录。", false);
    }

    private void updateOverrideLabel(javafx.scene.control.Button reset, boolean override) {
        reset.setVisible(override);
        reset.setManaged(override);
        var header = (HBox) reset.getParent();
        if (header != null) ((Label) header.getChildren().getFirst()).setText(
                override ? "导出内容列表 · 从配置文件中读取" : "导出内容列表");
    }

    private void readConfig(javafx.scene.control.Button reset) {
        var chooser = configChooser("选择配置文件");
        var file = chooser.showOpenDialog(owner.getScene().getWindow());
        if (file == null) return;
        try {
            var config = ModpackExportConfig.read(file.toPath());
            name.setText(config.name());
            version.setText(config.version());
            includeJava.setSelected(config.includeJava());
            includeLauncher.setSelected(config.includeLauncher());
            launcherPlatform.setValue(config.launcherPlatform());
            launcherCustom.setSelected(config.includeLauncherCustom());
            embed.setSelected(config.embedResources());
            modrinth.setSelected(config.modrinthOnly());
            imported = config;
            lastConfig = file.toPath();
            options.setVisible(false);
            updateOverrideLabel(reset, true);
            notifications.post("已读取配置文件：" + file.getName(), Notifications.Kind.SUCCESS);
        } catch (IOException | RuntimeException failure) {
            PclDialogs.message(owner, "读取配置失败", message(failure), true);
        }
    }

    private FileChooser configChooser(String title) {
        var chooser = new FileChooser();
        chooser.setTitle(title);
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("整合包导出配置", "*.txt"));
        if (lastConfig != null && Files.isDirectory(lastConfig.toAbsolutePath().getParent()))
            chooser.setInitialDirectory(lastConfig.toAbsolutePath().getParent().toFile());
        return chooser;
    }

    private void saveConfig() {
        var chooser = configChooser("选择文件位置");
        chooser.setInitialFileName("export_config.txt");
        var file = chooser.showSaveDialog(owner.getScene().getWindow());
        if (file == null) return;
        try {
            configuration(false).write(file.toPath());
            lastConfig = file.toPath();
            notifications.post("已保存配置文件：" + file.getName(), Notifications.Kind.SUCCESS);
            reveal(lastConfig);
        } catch (IOException failure) {
            PclDialogs.message(owner, "保存配置失败", message(failure), true);
        }
    }

    private ModpackExportConfig configuration(boolean defaults) {
        var rules = new ArrayList<String>();
        if (imported == null) {
            rules.add("# 使用 *、?、[] 匹配文件，以 ! 排除，靠后的规则优先。");
            appendRules(entries, rules);
            rules.addAll(List.of("", "# 忽略日志、备份及会话锁", "!*.log", "!*.dat_old", "!*.BakaCoreInfo",
                    "!hmclversion.cfg", "!log4j2.xml", "!*/session.lock"));
        }
        return new ModpackExportConfig(
                defaults && name.getText().isBlank() ? instance.id() : name.getText().strip(),
                defaults && version.getText().isBlank() ? "1.0.0" : version.getText().strip(),
                includeJava.isSelected(), includeLauncher.isSelected(), launcherCustom.isSelected(),
                embed.isSelected(), modrinth.isSelected(), imported == null ? "" : imported.packPath(),
                imported == null ? rules : imported.rules(), imported == null ? List.of() : imported.extraFiles(),
                launcherPlatform.getValue());
    }

    private void appendRules(List<Entry> source, List<String> rules) {
        for (var item : source) {
            if (!item.check().isSelected()) continue;
            if (!item.choice().rules().isEmpty()) {
                rules.add("# " + item.choice().title());
                rules.addAll(item.choice().rules());
            }
            appendRules(item.children(), rules);
            if (item.choice().title().equals("光影包") && item.children().stream().anyMatch(
                    child -> child.choice().title().equals(SHADER_SETTINGS) && child.check().isSelected())) {
                item.children().stream().filter(child -> child.check().isSelected())
                        .map(Entry::choice).filter(child -> !child.title().equals(SHADER_SETTINGS))
                        .map(child -> ModpackExportConfig.literal("shaderpacks/" + child.title() + ".txt"))
                        .forEach(rules::add);
            }
        }
    }

    private void start() {
        if (busy.getAsBoolean()) {
            notifications.post("请等待当前游戏或安装任务结束。", Notifications.Kind.INFO);
            return;
        }
        var config = configuration(true);
        try {
            var destination = destination(config);
            if (destination == null || busy.getAsBoolean()) return;
            if (!config.extraPaths().isEmpty() && !PclDialogs.confirm(owner, "确认附加文件",
                    "配置要求把下列文件或目录放入整合包。请确认这些内容可以分享。\n\n"
                    + String.join("\n", config.extraPaths()), true)) return;
            Files.createDirectories(destination.toAbsolutePath().getParent());
            startTask(config, destination);
        } catch (IOException | RuntimeException error) {
            PclDialogs.message(owner, "无法开始导出", message(error), true);
        }
    }

    private Path destination(ModpackExportConfig config) throws IOException {
        if (!config.packPath().isBlank() && !config.packPath().endsWith("/") && !config.packPath().endsWith("\\")) {
            try {
                var path = Path.of(config.packPath()).toAbsolutePath().normalize();
                validateExtension(path, config.includeLauncher());
                if (Files.exists(path) && !PclDialogs.confirm(owner, "替换整合包", "是否替换已有文件？\n" + path)) return null;
                Files.createDirectories(path.getParent());
                return path;
            } catch (RuntimeException | IOException invalid) {
                if (!PclDialogs.confirm(owner, "无法使用配置的导出位置", config.packPath() + "\n" + message(invalid)
                        + "\n\n是否手动选择位置？", true)) return null;
            }
        }
        var chooser = new FileChooser();
        chooser.setTitle("选择导出位置");
        var zip = new FileChooser.ExtensionFilter("压缩文件", "*.zip");
        var pack = new FileChooser.ExtensionFilter("Modrinth 整合包文件", "*.mrpack");
        if (!config.includeLauncher() && config.modrinthOnly()) chooser.getExtensionFilters().add(pack);
        chooser.getExtensionFilters().add(zip);
        if (!config.includeLauncher() && !config.modrinthOnly()) chooser.getExtensionFilters().add(pack);
        String fileName = config.name() + (version.getText().isBlank() ? "" : " " + config.version());
        chooser.setInitialFileName(fileName.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_").stripTrailing());
        var file = chooser.showSaveDialog(owner.getScene().getWindow());
        if (file == null) return null;
        var path = file.toPath();
        String lower = file.getName().toLowerCase(Locale.ROOT);
        if (!lower.endsWith(MRPACK) && !lower.endsWith(ZIP))
            path = path.resolveSibling(file.getName() + (chooser.getSelectedExtensionFilter() == pack ? MRPACK : ZIP));
        validateExtension(path, config.includeLauncher());
        if (!path.equals(file.toPath()) && Files.exists(path)
                && !PclDialogs.confirm(owner, "替换整合包", "是否替换已有文件？\n" + path)) return null;
        return path;
    }

    private static void validateExtension(Path path, boolean launcher) throws IOException {
        String filename = path.getFileName().toString().toLowerCase(Locale.ROOT);
        if (!filename.endsWith(ZIP) && (launcher || !filename.endsWith(MRPACK)))
            throw new IOException(launcher ? "附带启动器时须使用 .zip" : "请选择 .zip 或 .mrpack");
    }

    private void startTask(ModpackExportConfig config, Path destination) {
        resourceWrite.accept(true);
        var platform = config.launcherPlatform();
        var runtime = javaHome;
        var task = new Task<List<String>>() {
            @Override protected List<String> call() throws IOException, InterruptedException {
                Path launcher = null;
                if (config.includeLauncher()) {
                    TaskIo.stage("launcher-release", "获取 PCL-NT 发布版", 0, 1);
                    updateMessage("正在获取 PCL-NT " + platform + " 发布版");
                    launcher = installer.fetchLauncherRelease(platform, launcherData.resolve(".release-cache"));
                    TaskIo.stage("launcher-release", "获取 PCL-NT 发布版", 1, 1);
                }
                var request = new ModpackExport.Request(config, destination, launcher, launcherData, runtime, summary);
                return new ModpackExport(installer).write(instance, root, request,
                        services == null ? null : services.catalog(), InstanceExportPage.this::confirmOffline,
                        (file, progress) -> { updateMessage(file); updateProgress(progress, 1); });
            }
        };
        task.setOnSucceeded(event -> {
            resourceWrite.accept(false);
            notifications.post("已导出 " + destination.getFileName(), Notifications.Kind.SUCCESS);
            if (!task.getValue().isEmpty()) PclDialogs.message(owner, "部分附加内容未找到", String.join("\n", task.getValue()), true);
            reveal(destination);
        });
        task.setOnFailed(event -> {
            resourceWrite.accept(false);
            if (task.getException() instanceof InterruptedException)
                notifications.post("已取消导出", Notifications.Kind.INFO);
            else notifications.post("导出失败：" + message(task.getException()), Notifications.Kind.ERROR);
        });
        task.setOnCancelled(event -> resourceWrite.accept(false));
        if (services != null && services.tasks() != null) {
            services.tasks().start("导出整合包：" + config.name(), destination.getFileName().toString(), task, false, true);
            showTasks.run();
        } else {
            Thread.startVirtualThread(task);
        }
    }

    private boolean confirmOffline(List<String> failures) throws InterruptedException {
        var result = new CompletableFuture<Boolean>();
        Platform.runLater(() -> {
            if (result.isCancelled()) return;
            try {
                result.complete(PclDialogs.confirm(owner, "获取资源链接失败", String.join("\n", failures)
                        + "\n\n继续时，未匹配的文件会直接打包。", true));
            } catch (RuntimeException failure) {
                result.completeExceptionally(failure);
            }
        });
        try {
            return result.get();
        } catch (ExecutionException failure) {
            throw new IllegalStateException(failure.getCause());
        } finally {
            result.cancel(false);
        }
    }

    private void reveal(Path path) {
        try {
            FileManager.reveal(path);
        } catch (IOException failure) {
            notifications.post("文件保存在 " + path.toAbsolutePath(), Notifications.Kind.INFO);
        }
    }

    private static HBox field(String title, TextField editor) {
        var result = new HBox(18, label(title, "label"), editor);
        result.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(editor, Priority.ALWAYS);
        return result;
    }

    private static TextField textField(String title, String prompt) {
        var result = new TextField();
        result.setAccessibleText(title);
        result.setPromptText(prompt);
        result.setTextFormatter(new TextFormatter<String>(change -> change.getControlNewText().length() <= 100 ? change : null));
        result.getStyleClass().add("account-input");
        result.setMinWidth(0);
        return result;
    }

    private static CheckBox checkbox(String title, String description, boolean selected) {
        var result = new CheckBox();
        result.getStyleClass().add("instance-export-check");
        result.setSelected(selected);
        AppearanceControlMotion.install(result);
        var caption = new HBox(7, result.getGraphic());
        caption.setAlignment(Pos.CENTER_LEFT);
        caption.setMouseTransparent(true);
        result.setGraphic(caption);
        setCaption(result, title, description);
        return result;
    }

    private static void setCaption(CheckBox check, String title, String description) {
        var primary = label(title, "label");
        primary.setWrapText(false);
        primary.textFillProperty().bind(check.textFillProperty());
        var note = label(description, "instance-export-description");
        note.setWrapText(false);
        HBox.setMargin(note, new Insets(0, 0, 0, 3));
        var caption = (HBox) check.getGraphic();
        caption.getChildren().setAll(caption.getChildren().getFirst(), primary, note);
        check.setAccessibleText(description.isBlank() ? title : title + "，" + description);
    }
}
