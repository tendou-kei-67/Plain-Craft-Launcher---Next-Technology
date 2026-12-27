package io.pclnt.ui;

import javafx.beans.binding.Bindings;

import io.pclnt.minecraft.LaunchOptions;
import io.pclnt.minecraft.VanillaInstaller;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.function.IntFunction;
import javafx.application.HostServices;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.IntegerProperty;
import javafx.beans.value.ObservableBooleanValue;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.RadioButton;
import javafx.scene.control.Slider;
import javafx.scene.control.TextField;
import javafx.scene.control.ToggleGroup;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;

import static io.pclnt.ui.AppearanceOptions.*;
import static io.pclnt.ui.LauncherController.*;

final class SettingsPage {
    private record Choice(int id, String name) {
        @Override public String toString() { return name; }
    }

    private static final List<Choice> FIT = List.of(
            new Choice(0, "自动"), new Choice(4, "平铺"), new Choice(1, "居中"), new Choice(3, "拉伸"),
            new Choice(5, "左上 (保持长宽比)"), new Choice(9, "左中 (保持长宽比)"), new Choice(7, "左下 (保持长宽比)"),
            new Choice(11, "中上 (保持长宽比)"), new Choice(2, "居中 (保持长宽比)"), new Choice(12, "中下 (保持长宽比)"),
            new Choice(6, "右上 (保持长宽比)"), new Choice(10, "右中 (保持长宽比)"), new Choice(8, "右下 (保持长宽比)"));
    private static final List<Choice> COLOR_MODES = List.of(
            new Choice(0, "浅色"), new Choice(1, "深色"), new Choice(2, "跟随系统"), new Choice(3, "跟随时间"));
    private static final List<Choice> THEME_COLORS = List.of(
            new Choice(0, "天空蓝"), new Choice(1, "龙猫蓝"), new Choice(2, "死机蓝"));

    private final AppearanceOptions settings;
    private final WindowAppearance appearance;
    private final CustomHome home;
    private final HostServices links;
    private final Parent owner;
    private final Runnable openHome;
    private final Runnable openVersionSettings;
    private final java.util.function.Supplier<VanillaInstaller.Instance> instance;
    private final BackgroundMusic music;
    private final ViewTransition details = new ViewTransition(new StackPane(), ViewTransition.Type.CONTENT);
    private SidebarItem launchTab;

    SettingsPage(AppearanceOptions settings, WindowAppearance appearance, CustomHome home,
                 HostServices links, Parent owner, Runnable openHome, Runnable openVersionSettings,
                 java.util.function.Supplier<VanillaInstaller.Instance> instance, BackgroundMusic music) {
        this.settings = settings;
        this.appearance = appearance;
        this.home = home;
        this.links = links;
        this.owner = owner;
        this.openHome = openHome;
        this.openVersionSettings = openVersionSettings;
        this.instance = instance;
        this.music = music;
    }

    Parent view() {
        var group = new ToggleGroup();
        var launchPage = launchSettings();
        var launch = SidebarItem.page("启动", "setup-launch", 16, group, () -> details.show(launchPage));
        launchTab = launch;
        var linkPage = linkSettings();
        var link = SidebarItem.page("联机", "setup-link", 15.4, group, () -> details.show(linkPage));
        var personal = personalization();
        var ui = SidebarItem.page("个性化", "setup-ui", 18, group, () -> details.show(personal),
                "初始化本页设置", "setup-reset", 13.5, () -> {
                    if (confirm("初始化本页设置", "是否将个性化设置恢复为默认值？")) {
                        settings.reset();
                        notify("已初始化个性化设置");
                    }
                });
        var rates = List.of(new Choice(0, "byte/s（字节）"), new Choice(1, "bit/s（比特）"));
        var startup = new CheckBox("开机自启动PCL-NT");
        LoginStartup.shared.bind(startup,settings.directory);
        AppearanceControlMotion.install(startup);
        var taskSettings = content(PclCard.fixed("任务管理",
                taskSetting("下载速度单位", combo(settings.downloadSpeedUnit, rates)),
                taskSetting("磁盘使用量单位", combo(settings.diskSpeedUnit, rates)),
                taskSetting("任务管理悬浮球", combo(settings.taskFloatMode, List.of(
                        new Choice(0, "有任务时显示"), new Choice(1, "始终显示"), new Choice(2, "隐藏"))))),
                PclCard.fixed("杂项",startup));
        var system = SidebarItem.page("其他", "setup-system", 16, group, () -> details.show(taskSettings));
        var gameManagement = managementSettings();
        var manage = SidebarItem.page("管理", "lucide/book-marked", 17, group, () -> details.show(gameManagement),
                "初始化本页设置", "lucide/rotate-ccw", 13.5, () -> {
                    if (confirm("初始化本页设置", "是否将管理设置恢复为默认值？")) {
                        settings.resetManagement();
                        notify("已初始化管理设置");
                    }
                });
        var themePage = content(materialCard());
        var theme = SidebarItem.page("主题", "settings", 16, group, () -> details.show(themePage));
        var sidebar = sidebar(launch, manage, link, ui, system, theme);
        sidebar.getStyleClass().addAll("pcl-sidebar", "settings-sidebar");
        bindVisible(launch, settings.visible(SETUP_LAUNCH));
        bindVisible(manage, settings.visible(SETUP_MANAGE));
        bindVisible(link, settings.visible(SETUP_LINK));
        bindVisible(ui, settings.visible(SETUP_UI));
        bindVisible(system, settings.visible(SETUP_OTHER));
        bindVisible(theme, settings.visible(SETUP_THEME));
        SidebarItem.showVisiblePage(List.of(ui, launch, manage, link, system, theme), group, () -> details.show(new Region()));
        return section(sidebar, details.host());
    }

    void openLaunch() { if (launchTab.isVisible()) launchTab.toggle().fire(); }

    private Node linkSettings() {
        var mode = combo(settings.linkLatency, List.of(new Choice(0, "优先直连"), new Choice(1, "优先低延迟")));
        var peers = text(settings.linkPeers, "自动选择");
        peers.setTooltip(new javafx.scene.control.Tooltip("仅连接此处指定的节点。多个地址用逗号分隔，例如 tcp://public.easytier.cn:11010。\n房主和加入者至少需要一个共同节点。"));
        var contribute = button("光荣地贡献节点！", () -> links.showDocument("https://easytier.cn/guide/network/host-public-server.html"));
        var status = button("节点状态", () -> links.showDocument("https://uptime.easytier.cn/"));
        contribute.setMinWidth(140);
        status.setMinWidth(140);
        return content(PclCard.fixed("连接选项", taskSetting("模式", mode)),
                PclCard.foldable("高级设置", new VBox(15, taskSetting("自定义节点", peers),
                        new HBox(20, contribute, status)), false));
    }

    private Node managementSettings() {
        var folderHint = label("请在 启动 → 版本选择 → 文件夹列表 中更改下载目标文件夹。\n"
                + "在某个文件夹或游戏实例上右键，即可选择打开对应文件夹。", "card-text");
        folderHint.setWrapText(true);
        var game = PclCard.fixed("游戏资源获取行为",
                taskSetting("文件下载源", sourceChoices(settings.downloadFileSource, "尽量使用镜像源",
                        "优先使用官方源，在加载缓慢时换用镜像源")),
                taskSetting("版本列表源", sourceChoices(settings.downloadVersionSource, "尽量使用镜像源（可能缺少刚刚更新的版本）",
                        "优先使用官方源，在加载缓慢时换用镜像源")),
                taskSetting("文件下载协议", combo(settings.downloadProtocol, List.of(new Choice(0, "自动选择（推荐）"),
                        new Choice(1, "HTTP/1.1"), new Choice(2, "优先使用 HTTP/2")))),
                taskSetting("最大并发连接数", managementSlider(settings.downloadConcurrency, 255, value -> Integer.toString(value + 1))),
                taskSetting("速度限制", managementSlider(settings.downloadSpeedLimit, 42, value -> value == 42
                        ? "不限速" : String.format(java.util.Locale.ROOT, "%.1f MiB/s", AppearanceOptions.downloadLimitMib(value)))),
                taskSetting("目标文件夹", folderHint),
                label("安装行为", "card-text"),
                new FlowPane(20, 5, check("安装新实例后自动选定该实例", settings.selectNewInstance),
                        check("升级部分版本的 Authlib", settings.upgradeAuthlib)));
        var community = PclCard.fixed("社区资源获取行为",
                taskSetting("下载源", sourceChoices(settings.communityDownloadSource, "尽量使用镜像源",
                        "仅在官方源加载缓慢时改用镜像源")),
                taskSetting("文件名格式", combo(settings.translatedFilenameStyle, List.of(
                        new Choice(0, "【机械动力】create-1.21.1-6.0.4"), new Choice(1, "[机械动力] create-1.21.1-6.0.4"),
                        new Choice(2, "机械动力-create-1.21.1-6.0.4"), new Choice(3, "create-1.21.1-6.0.4-机械动力"),
                        new Choice(4, "create-1.21.1-6.0.4")))),
                taskSetting("模组管理样式", combo(settings.localResourceNameStyle, List.of(
                        new Choice(0, "标题显示译名，详情显示文件名"), new Choice(1, "标题显示文件名，详情显示译名")))),
                taskSetting("快速下载行为", combo(settings.quickDownloadBehavior, List.of(new Choice(0, "总是询问"),
                        new Choice(1, "下载到当前选中实例"), new Choice(2, "询问并下载到选择的实例"),
                        new Choice(3, "询问并下载到一个路径")))),
                check("不显示 Quilt 加载器", settings.hideQuilt),
                check("下载模组时自动检查并安装必需前置", settings.autoInstallModDependencies));
        var notices = new javafx.scene.layout.FlowPane(20, 5, check("正式版更新提示", settings.releaseNotice),
                check("测试版更新提示", settings.snapshotNotice));
        return content(game, community, PclCard.fixed("辅助功能",
                taskSetting("游戏更新提示", notices),
                taskSetting("游戏语言", check("自动设置为启动器语言", settings.autoGameLanguage)),
                check("识别跳转剪贴板中的社区资源链接", settings.resourceClipboard)));
    }

    private static HBox managementSlider(IntegerProperty setting, int max, IntFunction<String> format) {
        var slider = new Slider(0, max, setting.get());
        slider.setBlockIncrement(1);
        slider.setMaxWidth(Double.MAX_VALUE);
        slider.valueProperty().addListener((obs, old, value) -> setting.set((int) Math.round(value.doubleValue())));
        setting.addListener((obs, old, value) -> {
            if (Math.round(slider.getValue()) != value.intValue()) slider.setValue(value.doubleValue());
        });
        var value = label("", "card-text");
        value.textProperty().bind(Bindings.createStringBinding(() -> format.apply(setting.get()), setting));
        var row = new HBox(10, slider, value);
        row.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(slider, Priority.ALWAYS);
        return row;
    }

    private static ComboBox<Choice> sourceChoices(IntegerProperty setting, String mirror, String automatic) {
        return combo(setting, List.of(new Choice(0, mirror), new Choice(1, automatic), new Choice(2, "尽量使用官方源")));
    }

    private static HBox taskSetting(String title, Node input) {
        var caption = label(title, "card-text");
        caption.setMinWidth(136);
        input.setAccessibleText(title);
        var row = new HBox(10, caption, input);
        row.setAlignment(javafx.geometry.Pos.CENTER_LEFT);
        if (input instanceof Region region) {
            region.setMinWidth(0);
            region.setMaxWidth(Double.MAX_VALUE);
            HBox.setHgrow(region, Priority.ALWAYS);
        }
        return row;
    }

    private Node launchSettings() {
        var isolation = combo(settings.defaultIsolation, List.of(new Choice(0, "关闭"),
                new Choice(1, "隔离可安装模组的实例"), new Choice(2, "隔离非正式版"),
                new Choice(3, "隔离可安装模组的实例与非正式版"), new Choice(4, "隔离所有实例")));
        isolation.setId("defaultInstanceIsolation");
        isolation.setTooltip(new javafx.scene.control.Tooltip("默认策略只会对今后新安装的实例生效。已有实例可在版本设置中调整。"));
        isolation.setOnAction(event -> {
            var choice = isolation.getValue();
            if (choice != null && choice.id() != settings.defaultIsolation.get()) {
                settings.defaultIsolation.set(choice.id());
                notify("默认策略只会对今后新安装的实例生效。已有实例可在版本设置中调整。");
            }
        });
        var window = combo(settings.launchWindow, List.of(new Choice(0, "全屏"), new Choice(1, "默认"),
                new Choice(2, "与启动器尺寸一致"), new Choice(3, "自定义尺寸"), new Choice(4, "最大化")));
        var width = dimension(settings.launchWidth, "宽度");
        var height = dimension(settings.launchHeight, "高度");
        var dimensions = new HBox(4, width, new Label("×"), height);
        dimensions.setAlignment(Pos.CENTER_LEFT);
        bindVisible(dimensions, settings.launchWindow.isEqualTo(3));
        var visibility = combo(settings.launchVisibility, List.of(new Choice(0, "游戏启动后立即关闭"),
                new Choice(2, "游戏启动后隐藏，游戏退出后自动关闭"),
                new Choice(3, "游戏启动后隐藏，游戏退出后重新打开"),
                new Choice(4, "游戏启动后最小化"), new Choice(5, "游戏启动后仍保持不变")));
        var priority = combo(settings.launchPriority, List.of(
                new Choice(4, "实时（使游戏以最高优先级运行，谨慎使用，可能严重影响系统运行）"),
                new Choice(3, "极高（谨慎使用，可能严重影响其他程序运行）"),
                new Choice(0, "高（优先保证游戏运行，游戏性能更佳，但可能造成其他程序卡顿）"),
                new Choice(1, "中（平衡）"),
                new Choice(2, "低（优先保证其他程序运行，但可能让游戏卡顿，适合挂机时使用）")));
        priority.setAccessibleText("进程优先级");
        var authentication = combo(settings.microsoftAuthType, List.of(
                new Choice(0, "Web 账户管理器（暂时强制设备代码流）"), new Choice(1, "设备代码流")));
        authentication.setAccessibleText("正版验证方式");
        authentication.setDisable(true);
        var authRow = field("正版验证方式", authentication);
        javafx.scene.control.Tooltip.install(authRow, new javafx.scene.control.Tooltip("与 PCL-CE 一致，目前固定使用设备代码流验证。"));
        var ip = combo(settings.launchIpStack, List.of(new Choice(0, "IPv4 优先"),
                new Choice(1, "Java 默认"), new Choice(2, "IPv6 优先")));
        ip.setAccessibleText("IP 协议偏好");
        ip.setTooltip(new javafx.scene.control.Tooltip("通过 Java 虚拟机参数选择 Minecraft 的 IP 协议偏好。"));
        var arguments = PclCard.fixed("启动选项", field("默认实例隔离", isolation),
                windowTitleField(settings.launchTitle, null),
                versionInfoField(settings.launchInfo, ""),
                field("启动器可见性", visibility), field("进程优先级", priority),
                field("窗口大小", window, dimensions), authRow, field("IP 协议偏好", ip));

        var allocation = radio(settings.launchMemoryMode, List.of(new Choice(0, "自动配置"), new Choice(1, "自定义")));
        var custom = slider("最大内存（-Xmx）", settings.launchMemory, 49, 1, value -> gb(LaunchOptions.customGigabytes(value)));
        custom.disableProperty().bind(settings.launchMemoryMode.isNotEqualTo(1));
        var initial = initialMemorySlider(settings.launchInitialMemory, settings.launchMemory);
        initial.disableProperty().bind(settings.launchMemoryMode.isNotEqualTo(1).or(settings.launchLockMemory)
                .or(Bindings.createBooleanBinding(() -> hasCustomInitialMemory(settings.launchJvmArgs.get()),
                        settings.launchJvmArgs)));
        var memoryBar = new HBox(0);
        var used = new Region();
        used.getStyleClass().add("launch-ram-used");
        var game = new Region();
        game.getStyleClass().add("launch-ram-game");
        var free = new Region();
        free.getStyleClass().add("launch-ram-free");
        HBox.setHgrow(free, Priority.ALWAYS);
        memoryBar.getChildren().addAll(used, game, free);
        memoryBar.setMinHeight(12);
        var memoryLabels = new Label();
        memoryLabels.getStyleClass().add("card-text");
        Runnable update = () -> {
            double total = Math.max(1, LaunchOptions.totalMemory());
            double inUse = Math.clamp(total - LaunchOptions.availableMemory(), 0, total);
            var current = instance.get();
            var directory = current == null ? null : current.directory();
            if (current != null && !settings.isolated(current.id())) {
                directory = directory.getParent().getParent();
            }
            int heap = new LaunchOptions(settings.launchMemoryMode.get(), settings.launchMemory.get(), 4, "", "", "",
                    1, 854, 480).heapMegabytes(current, directory);
            used.setPrefWidth(memoryBar.getWidth() * inUse / total);
            game.setPrefWidth(memoryBar.getWidth() * Math.min(1 - inUse / total, heap * 1048576.0 / total));
            memoryLabels.setText("已使用内存  " + gb(inUse / 1073741824) + " / " + gb(total / 1073741824)
                    + "      游戏分配  " + gb(heap / 1024.0));
        };
        memoryBar.widthProperty().addListener(ignored -> update.run());
        var timer = new javafx.animation.Timeline(new javafx.animation.KeyFrame(javafx.util.Duration.seconds(1),
                event -> update.run()));
        timer.setCycleCount(javafx.animation.Timeline.INDEFINITE);
        memoryBar.sceneProperty().addListener((observable, old, scene) -> {
            if (scene == null) timer.stop();
            else {
                update.run();
                timer.play();
            }
        });
        var optimizeMemory = new CheckBox("启动游戏前进行内存优化");
        AppearanceControlMotion.install(optimizeMemory);
        optimizeMemory.setSelected(settings.optimizeMemoryBeforeLaunch.get());
        settings.optimizeMemoryBeforeLaunch.addListener((observable, old, enabled) -> optimizeMemory.setSelected(enabled));
        optimizeMemory.setOnAction(event -> {
            if (!optimizeMemory.isSelected()) {
                settings.optimizeMemoryBeforeLaunch.set(false);
                return;
            }
            optimizeMemory.setSelected(false);
            if (confirm("提醒", "内存优化会延长启动耗时，建议仅在内存不足时开启。\n"
                    + "如果你在使用机械硬盘，这还可能导致一小段时间的严重卡顿。")) {
                settings.optimizeMemoryBeforeLaunch.set(true);
            }
        });
        optimizeMemory.setId("optimizeMemoryBeforeLaunch");
        optimizeMemory.setDisable(!WindowsMemory.supported());
        optimizeMemory.setTooltip(memoryOptimizationTooltip());
        optimizeMemory.setMinHeight(22);
        var memory = PclCard.fixed("内存分配", allocation, custom, initial, optimizeMemory, memoryBar, memoryLabels);

        var collector = combo(settings.launchCollector, List.of(new Choice(0, "尽量使用 ZGC"),
                new Choice(1, "尽量使用分代 ZGC"), new Choice(2, "标准 G1GC"), new Choice(4, "调优 G1GC"),
                new Choice(3, "不指定（可自定义）")));
        var useJavaExe = check("使用 java.exe 而不是 javaw.exe", settings.launchUseJavaExe);
        useJavaExe.setId("launchUseJavaExe");
        useJavaExe.setDisable(!WindowsMemory.supported());
        useJavaExe.setTooltip(new javafx.scene.control.Tooltip(WindowsMemory.supported()
                ? "如果游戏窗口长时间不出现，可以尝试使用 java.exe 启动并检查日志。\n部分 Java 发行版的 HDR 等特性只在使用 javaw.exe 时可用。"
                : "此选项仅适用于 Windows。"));
        var advanced = PclCard.foldable("高级选项", new VBox(10,
                field("Java 虚拟机参数", text(settings.launchJvmArgs, "默认")),
                field("游戏参数", text(settings.launchGameArgs, "")),
                JavaPicker.field("Java 列表", "自动选择", settings.launchJava, settings.gameFolders::active),
                preLaunchField(settings.preLaunchCommand, settings.preLaunchWait),
                field("内存管理", collector), useJavaExe, check("锁定内存分配（-Xms = -Xmx）", settings.launchLockMemory),
                label("版本独立设置中还有更多高级选项可供调整。", "help-hint")), false);
        var version = new FloatingPillButton("版本独立设置", "lucide/arrow-right", 14.4, openVersionSettings);
        version.setDisable(instance.get() == null);
        var switchRow = new HBox(version);
        switchRow.setAlignment(Pos.CENTER);
        return content(arguments, memory, advanced, switchRow);
    }

    private static String gb(double value) {
        return String.format(java.util.Locale.ROOT, "%.1f GB", value);
    }

    static HBox initialMemorySlider(IntegerProperty initial, IntegerProperty maximum) {
        var row = slider("初始内存（-Xms）", initial, 49, 1,
                value -> initialMemoryLabel(value, maximum.get()));
        var readout = (Label) row.getChildren().getLast();
        readout.textProperty().bind(Bindings.createStringBinding(
                () -> initialMemoryLabel(initial.get(), maximum.get()), initial, maximum));
        return row;
    }

    private static String initialMemoryLabel(int value, int maximum) {
        return value == 0 ? "默认" : gb(LaunchOptions.customGigabytes(Math.min(value, maximum)));
    }

    static boolean hasCustomInitialMemory(String arguments) {
        return arguments != null && arguments.matches("(?s).*(?:^|[\\s\"'])-Xms[0-9].*");
    }

    static TextField text(javafx.beans.property.StringProperty value, String hint) {
        var field = new TextField();
        field.setPromptText(hint);
        field.getStyleClass().add("account-input");
        field.textProperty().bindBidirectional(value);
        return field;
    }

    private static TextField dimension(IntegerProperty value, String caption) {
        var field = new TextField(Integer.toString(value.get()));
        field.getStyleClass().add("account-input");
        field.setAccessibleText(caption);
        field.setPrefWidth(65);
        field.setTextFormatter(new javafx.scene.control.TextFormatter<>(change ->
                change.getControlNewText().matches("[0-9]{0,5}") ? change : null));
        field.textProperty().addListener((observable, old, next) -> {
            if (!next.isEmpty() && Integer.parseInt(next) > 0) value.set(Integer.parseInt(next));
        });
        field.focusedProperty().addListener((observable, old, focused) -> {
            if (!focused) field.setText(Integer.toString(value.get()));
        });
        return field;
    }
    private Node personalization() {
        var hints = check("在游戏启动时显示“你知道吗”", settings.showLaunchingHint);
        hints.setId("checkShowLaunchingHint");
        var switches = new VBox(7);
        for (var item : List.of(check("打开启动器时显示 PCL 图标", settings.startupLogo),
                check("锁定启动器大小", settings.lockWindowSize), hints)) {
            item.setPrefHeight(22);
            VBox.setMargin(item, new javafx.geometry.Insets(0, 0, 0, -1));
            switches.getChildren().add(item);
        }
        var basic = PclCard.fixed("基础",
                slider("不透明度", settings.windowOpacity, 600, 10, value -> Math.round(40 + value * .1) + "%"),
                themeRow(), switches);
        var background = background();
        var title = title();
        var homepage = homepage();
        var hidden = hidden();
        var scroll = content(basic, background, music.card(owner), title, homepage, hidden);
        scroll.getStyleClass().addAll("about-scroll", "personalization");
        return scroll;
    }

    private PclCard materialCard() {
        var enabled = check("高级材质", settings.materialEnabled);
        enabled.setId("materialEnabled");
        enabled.setTooltip(new javafx.scene.control.Tooltip("启用后，卡片等半透明区域会模糊背后的画面。"));
        var radius = slider("模糊半径", settings.materialRadius, 40, 10, value -> value + " 像素");
        var method = combo(settings.materialMethod, List.of(new Choice(0, "高斯模糊"), new Choice(1, "方框模糊")));
        method.setId("materialMethod");
        method.setTooltip(new javafx.scene.control.Tooltip("高斯模糊使用加权采样，方框模糊使用均值采样。"));
        var sampling = slider("采样率", settings.materialSampling, 100, 5, value -> value + "%");
        HBox.setHgrow(sampling, Priority.ALWAYS);
        var methodAndSampling = field("模糊方法", method, sampling);
        var controls = new VBox(10, radius, methodAndSampling);
        bindVisible(controls, settings.materialEnabled);
        return PclCard.fixed("高级材质", enabled, controls);
    }

    private HBox themeRow() {
        var mode = combo(settings.colorMode, COLOR_MODES);
        mode.setId("themeColorMode");
        var light = combo(settings.lightColor, THEME_COLORS);
        light.setId("themeLightColor");
        var dark = combo(settings.darkColor, THEME_COLORS);
        dark.setId("themeDarkColor");
        var row = field("主题", mode);
        for (var group : List.of(field("浅色配色", light), field("深色配色", dark))) {
            var caption = (Label) group.getChildren().getFirst();
            caption.setMinWidth(64);
            caption.setAlignment(Pos.CENTER);
            HBox.setHgrow(group, Priority.ALWAYS);
            row.getChildren().add(group);
        }
        return row;
    }

    private PclCard background() {
        var sizing = field("内容自适应方式", combo(settings.imageFit, FIT));
        var opacity = slider("不透明度", settings.imageOpacity, 1000, 10, value -> Math.round(value * .1) + "%");
        var blur = slider("背景模糊", settings.imageBlur, 40, 1, String::valueOf);
        ((javafx.scene.control.Control) blur.getChildren().get(1)).setTooltip(new javafx.scene.control.Tooltip(
                "较强的模糊会导致启动器严重掉帧，请谨慎使用。\n不建议在制作整合包时开启模糊，以确保启动器在低性能电脑上可以流畅运行。"));
        var clear = new Button("清空背景内容");
        clear.getStyleClass().addAll("outline-button", "danger-button");
        clear.setOnAction(event -> {
            clear.setDisable(true);
            try {
                if (PclDialogs.confirm(owner, "警告", "即将删除背景内容文件夹中的所有文件。\n此操作不可撤销，是否确定？", true)) {
                    attempt(appearance::clearPictures);
                }
            } finally {
                clear.setDisable(false);
            }
        });
        var hasPicture = appearance.pictureCount().greaterThan(0);
        for (var item : List.of(sizing, opacity, blur, clear)) {
            bindVisible(item, hasPicture);
        }
        var pause = check("游戏启动后暂停视频背景，游戏退出后重新播放", settings.autoPauseVideo);
        pause.setTooltip(new javafx.scene.control.Tooltip("若启用此项设置，游戏时将无法刷新背景"));
        bindVisible(pause, hasPicture);
        var refresh = button("刷新背景内容", () -> attempt(() -> appearance.refreshPictures(true)));
        refresh.setTooltip(new javafx.scene.control.Tooltip("随机加载文件夹内的一张背景图片或视频\n视频推荐使用 H.264 编码"));
        refresh.disableProperty().bind(appearance.refreshBlocked());
        var open = button("打开文件夹", () -> openFolder(settings.pictures()));
        open.setTooltip(new javafx.scene.control.Tooltip("将背景图片和视频放到该文件夹，启动器每次打开时会随机加载一个。\n为提高播放时的流畅度，视频推荐使用 H.264 编码"));
        for (var item : List.of(open, refresh, clear)) {
            item.setMinSize(140, 35);
            item.setPrefSize(140, 35);
        }
        var overlay = check("叠加彩色背景", settings.colorfulBackground);
        var actions = new FlowPane(20, 6, open, refresh, clear);
        sizeBackgroundSetting(sizing, 28, 10);
        sizeBackgroundSetting(opacity, 22, 7);
        sizeBackgroundSetting(blur, 22, 10);
        for (var toggle : List.of(pause, overlay)) {
            sizeBackgroundSetting(toggle, 22, 8);
            toggle.setTranslateX(-1);
        }
        VBox.setMargin(actions, new Insets(2, 0, 0, 0));
        var body = new VBox(sizing, opacity, blur, pause, overlay, actions);
        body.getStyleClass().add("background-settings-body");
        var card = PclCard.fixedBody("背景图片/视频", body);
        card.setId("backgroundSettingsCard");
        card.titleLabel().textProperty().bind(appearance.pictureCount().map(count ->
                count.intValue() == 0 ? "背景图片/视频" : "背景图片/视频（" + count + " 张）"));
        return card;
    }

    private static void sizeBackgroundSetting(Region row, double height, double gap) {
        row.setMinHeight(height);
        row.setPrefHeight(height);
        row.setMaxHeight(height);
        VBox.setMargin(row, new Insets(0, 0, gap, 0));
    }

    private PclCard title() {
        var type = new ToggleGroup();
        var choices = new FlowPane(12, 6);
        String[] labels = {"无", "默认", "文本", "图片"};
        for (int i = 0; i < labels.length; i++) {
            final int id = i;
            var radio = new RadioButton(labels[i]);
            AppearanceControlMotion.install(radio);
            radio.setToggleGroup(type);
            radio.setUserData(id);
            radio.setOnAction(event -> {
                if (id == 3 && WindowAppearance.loadImage(settings.logo()) == null && !chooseLogo()) {
                    type.selectToggle(type.getToggles().get(settings.logoType.get()));
                    return;
                }
                settings.logoType.set(id);
            });
            choices.getChildren().add(radio);
        }
        type.selectToggle(type.getToggles().get(settings.logoType.get()));
        settings.logoType.addListener((observable, old, id) -> type.selectToggle(type.getToggles().get(id.intValue())));
        var left = check("标题栏居左", settings.logoLeft);
        bindVisible(left, settings.logoType.isEqualTo(0));
        var name = new TextField();
        name.getStyleClass().add("account-input");
        name.setAccessibleText("标题栏文本");
        name.textProperty().bindBidirectional(settings.logoText);
        var text = field("标题栏文本", name);
        bindVisible(text, settings.logoType.isEqualTo(2));
        var clearLogo = button("清空图片", () -> attempt(() -> {
            Files.deleteIfExists(settings.logo());
            settings.logoType.set(1);
            notify("标题栏图片已清空！");
        }));
        clearLogo.getStyleClass().add("danger-button");
        var images = flow(button("更改图片", this::chooseLogo), clearLogo);
        bindVisible(images, settings.logoType.isEqualTo(3));
        return PclCard.fixed("标题栏", choices, left, text, images);
    }

    private boolean chooseLogo() {
        var chooser = new FileChooser();
        chooser.setTitle("选择图片");
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("常用图片文件",
                "*.png", "*.jpg", "*.jpeg", "*.gif", "*.bmp", "*.webp"));
        var selected = chooser.showOpenDialog(owner.getScene().getWindow());
        if (selected == null) {
            return false;
        }
        if (WindowAppearance.loadImage(selected.toPath()) == null) {
            notify("无法读取这张图片，请尝试 PNG 或 JPEG 格式。");
            return false;
        }
        try {
            Files.createDirectories(settings.directory);
            Files.copy(selected.toPath(), settings.logo(), StandardCopyOption.REPLACE_EXISTING);
            appearance.refreshLogo();
            return true;
        } catch (IOException exception) {
            notify("设置标题栏图片失败：" + exception.getMessage());
            return false;
        }
    }

    private PclCard homepage() {
        var choices = radio(settings.homeType, List.of(new Choice(0, "空白"), new Choice(3, "预设"),
                new Choice(1, "读取本地文件"), new Choice(2, "联网更新")));
        var refresh = button("刷新主页", () -> {
            home.refresh();
            openHome.run();
        });
        var local = new VBox(8, label("从启动器数据目录下的 Custom.xaml 读取主页内容。", "card-text"),
                flow(button("生成教学文件", () -> attempt(() -> {
                    if (!Files.exists(settings.customHome()) || confirm("覆盖确认", "继续生成会覆盖现有的 Custom.xaml。")) {
                        home.writeTutorial();
                        openFolder(settings.directory);
                    }
                })), button("查看教程", () -> notify("生成教学文件后，用文本编辑器打开 Custom.xaml。\n"
                        + "保存修改后，点击「刷新主页」查看效果。")), button("打开主页文件夹", () -> openFolder(settings.directory))));
        var address = new TextField();
        address.getStyleClass().add("account-input");
        address.setAccessibleText("下载地址");
        address.setPromptText("https://");
        address.textProperty().bindBidirectional(settings.homeUrl);
        var online = new VBox(8, label("从指定网址联网获取主页内容。", "card-text"), field("下载地址", address));
        var presets = field("主页预设", combo(settings.homePreset,
                CustomHome.PRESETS.stream().map(preset -> new Choice(preset.id(), preset.title())).toList()));
        var caution = label("请谨慎使用陌生人提供的主页。", "help-hint");
        bindVisible(local, settings.homeType.isEqualTo(1));
        bindVisible(online, settings.homeType.isEqualTo(2));
        bindVisible(presets, settings.homeType.isEqualTo(3));
        bindVisible(caution, settings.homeType.isEqualTo(1).or(settings.homeType.isEqualTo(2)));
        bindVisible(refresh, settings.homeType.isNotEqualTo(0));
        return PclCard.fixed("主页", choices, caution, local, online, presets, refresh);
    }

    private PclCard hidden() {
        var status = label("你可以隐藏不需要的页面或关闭特定功能。在任意界面按 F12 可以暂时显示被隐藏的功能。", "card-text");
        status.setWrapText(true);
        var resourceNames = java.util.Arrays.stream(io.pclnt.minecraft.CommunityResources.Kind.values()).map(Object::toString).toList();
        var card = PclCard.fixed("功能隐藏", status,
                hiddenGroup("主页面", List.of("下载", "联机", "开服", "工具", "设置", "更多"), List.of(DOWNLOAD, LINK, SERVER, TOOLS, SETTINGS, MORE)),
                hiddenGroup("子页面 设置", List.of("启动", "管理", "联机", "个性化", "其他", "主题"), SETTINGS_ROWS),
                hiddenGroup("子页面 下载", java.util.stream.Stream.concat(java.util.stream.Stream.of("原版游戏", "基岩版", "收藏夹"),
                        resourceNames.stream()).toList(), DOWNLOAD_ROWS),
                hiddenGroup("子页面 工具", List.of("百宝箱", "任务管理"), TOOLS_ROWS),
                hiddenGroup("子页面 更多", List.of("帮助", "关于与鸣谢", "百宝箱", "反馈", "新功能投票"), MORE_ROWS),
                hiddenGroup("子页面 版本设置", List.of("设置", "修改", "导出", "存档", "截图", "模组", "资源包", "光影包",
                        "投影原理图", "服务器"), INSTANCE_ROWS),
                hiddenGroup("特定功能", List.of("版本管理", "模组更新", "功能隐藏", "背景音乐悬浮按钮", "通知中心"),
                        List.of(VERSION, MOD_UPDATE, HIDE, MUSIC_FLOAT, NOTIFICATION_CENTER)));
        card.setId("featureHideCard");
        settings.forceShow.addListener((obs, old, show) -> card.setHeading(show
                ? "功能隐藏（已暂时关闭，按 F12 以重新启用）" : "功能隐藏"));
        if (settings.forceShow.get()) card.setHeading("功能隐藏（已暂时关闭，按 F12 以重新启用）");
        bindVisible(card, settings.visible(HIDE));
        return card;
    }

    private Node hiddenGroup(String title, List<String> names, List<String> keys) {
        var checks = new FlowPane(12, 4);
        for (int i = 0; i < names.size(); i++) {
            var key = keys.get(i);
            var option = check(names.get(i), settings.hiddenFlag(key));
            option.setId(key);
            option.setMinHeight(22);
            switch (key) {
                case VERSION -> option.setTooltip(new javafx.scene.control.Tooltip("隐藏启动按钮下方的版本选择与版本设置入口。"));
                case MOD_UPDATE -> option.setTooltip(new javafx.scene.control.Tooltip("禁止在模组管理页面更新模组。"));
                case HIDE -> option.setTooltip(new javafx.scene.control.Tooltip("隐藏此卡片，已勾选的隐藏设置依然有效。按 F12 可恢复。"));
                default -> { }
            }
            if (List.of(HIDE, SETTINGS, SETUP_UI).contains(key)) {
                option.setOnAction(event -> {
                    if (option.isSelected()) {
                        notify("按 F12 可以暂时关闭功能隐藏设置。");
                    }
                });
            }
            checks.getChildren().add(option);
        }
        return new VBox(4, label(title, "settings-group-title"), checks);
    }

    private static FlowPane radio(IntegerProperty value, List<Choice> choices) {
        var group = new ToggleGroup();
        var flow = new FlowPane(12, 6);
        for (var choice : choices) {
            var option = new RadioButton(choice.name());
            AppearanceControlMotion.install(option);
            option.setToggleGroup(group);
            option.setSelected(value.get() == choice.id());
            option.setOnAction(event -> value.set(choice.id()));
            value.addListener((observable, old, next) -> {
                if (next.intValue() == choice.id()) {
                    option.setSelected(true);
                }
            });
            flow.getChildren().add(option);
        }
        return flow;
    }

    private static ComboBox<Choice> combo(IntegerProperty value, List<Choice> choices) {
        var box = new ComboBox<Choice>();
        box.getItems().setAll(choices);
        box.getStyleClass().add("account-input");
        Runnable select = () -> box.getSelectionModel().select(choices.stream()
                .filter(choice -> choice.id() == value.get()).findFirst().orElse(choices.getFirst()));
        select.run();
        value.addListener(observable -> select.run());
        box.setOnAction(event -> {
            if (box.getValue() != null) {
                value.set(box.getValue().id());
            }
        });
        return box;
    }

    static Node instanceMemoryOptimization(IntegerProperty value) {
        var modes = combo(value, List.of(new Choice(0, "跟随全局设置"), new Choice(1, "开启"), new Choice(2, "关闭")));
        modes.setId("instanceMemoryOptimization");
        modes.setDisable(!WindowsMemory.supported());
        modes.setTooltip(memoryOptimizationTooltip());
        return field("启动游戏前进行内存优化", modes);
    }

    private static javafx.scene.control.Tooltip memoryOptimizationTooltip() {
        return new javafx.scene.control.Tooltip(WindowsMemory.supported()
                ? "启动时尝试减少后台进程的工作集。\n如果使用机械硬盘，这还可能会导致一小段时间的严重卡顿。\n"
                        + "使用 --memory 参数启动 PCL-NT 可以静默执行内存优化。"
                : "启动前内存优化目前仅支持 Windows。");
    }

    static CheckBox check(String text, BooleanProperty value) {
        var box = new CheckBox(text);
        box.selectedProperty().bindBidirectional(value);
        AppearanceControlMotion.install(box);
        return box;
    }

    static VBox preLaunchField(javafx.beans.property.StringProperty command, BooleanProperty wait) {
        var input = text(command, "");
        input.setTooltip(new javafx.scene.control.Tooltip(
                "在 .minecraft 目录执行，先运行全局命令，再运行实例命令。Windows 使用 cmd，macOS 和 Linux 使用 sh。\n"
                        + "路径标记：{path}、{minecraft}、{verpath}、{verindie}、{java}。路径请使用双引号。\n"
                        + "其他标记：{user}、{login}、{uuid}、{name}、{version}、{date}、{time}。"));
        var waitControl = check("等待命令执行完成后再继续启动", wait);
        bindVisible(waitControl, command.isNotEmpty());
        var waitRow = new HBox(waitControl);
        waitRow.setPadding(new javafx.geometry.Insets(0, 0, 0, 88));
        bindVisible(waitRow, waitControl.visibleProperty());
        return new VBox(4, field("启动前执行命令", input), waitRow);
    }

    static HBox windowTitleField(javafx.beans.property.StringProperty title, BooleanProperty defaultTitle) {
        var input = text(title, defaultTitle == null ? "默认" : "跟随全局设置");
        boolean windows = System.getProperty("os.name").toLowerCase(java.util.Locale.ROOT).startsWith("windows");
        input.setTooltip(new javafx.scene.control.Tooltip(windows
                ? "支持 {user}、{login}、{name}、{version}、{date} 和 {time}。"
                : "游戏窗口标题目前仅支持 Windows。"));
        if (defaultTitle == null) {
            input.setDisable(!windows);
            return field("游戏窗口标题", input);
        }
        var keep = check("默认窗口标题", defaultTitle);
        input.disableProperty().bind(defaultTitle.or(new javafx.beans.property.SimpleBooleanProperty(!windows)));
        keep.setDisable(!windows);
        return field("游戏窗口标题", input, keep);
    }

    static HBox versionInfoField(javafx.beans.property.StringProperty info, String prompt) {
        var input = text(info, prompt);
        input.setTooltip(new javafx.scene.control.Tooltip("显示在游戏主界面与 F3 调试界面。"));
        return field("自定义信息", input);
    }

    static HBox slider(String name, IntegerProperty value, int max, int step, IntFunction<String> format) {
        var slider = AppearanceControlMotion.slider(max, value.get());
        slider.setAccessibleText(name);
        slider.setBlockIncrement(step);
        slider.valueProperty().addListener((obs, old, next) -> value.set((int) Math.round(next.doubleValue())));
        value.addListener((obs, old, next) -> slider.setValue(next.doubleValue()));
        var readout = new Label();
        readout.setMinWidth(36);
        readout.textProperty().bind(value.map(number -> format.apply(number.intValue())));
        return field(name, slider, readout);
    }

    static HBox field(String name, Region control, Node... suffix) {
        var title = label(name, "settings-field-label");
        title.setMinWidth(80);
        title.setLabelFor(control);
        HBox.setHgrow(control, Priority.ALWAYS);
        control.setMaxWidth(Double.MAX_VALUE);
        var row = new HBox(8, title, control);
        row.setAlignment(Pos.CENTER_LEFT);
        row.getChildren().addAll(suffix);
        return row;
    }

    private static FlowPane flow(Node... items) {
        return new FlowPane(8, 6, items);
    }

    private static Button button(String title, Runnable run) {
        var button = new Button(title);
        button.getStyleClass().add("outline-button");
        UiMotion.installPress(button);
        button.setOnAction(event -> run.run());
        return button;
    }

    static void bindVisible(Node item, ObservableBooleanValue show) {
        item.visibleProperty().bind(show);
        item.managedProperty().bind(item.visibleProperty());
    }

    private void openFolder(Path folder) {
        attempt(() -> {
            Files.createDirectories(folder);
            if (java.awt.Desktop.isDesktopSupported()
                    && java.awt.Desktop.getDesktop().isSupported(java.awt.Desktop.Action.OPEN)) {
                java.awt.Desktop.getDesktop().open(folder.toFile());
            } else {
                links.showDocument(folder.toUri().toString());
            }
        });
    }

    private void attempt(IoAction action) {
        try {
            action.run();
        } catch (IOException exception) {
            notify("操作失败：" + exception.getMessage());
        }
    }

    private boolean confirm(String title, String message) {
        return PclDialogs.confirm(owner, title, message);
    }

    private void notify(String message) {
        PclDialogs.message(owner, "PCL-NT", message, false);
    }

    private interface IoAction { void run() throws IOException; }
}
