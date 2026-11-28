package io.pclnt.ui;

import io.pclnt.minecraft.VanillaInstaller;
import java.net.http.HttpClient;
import java.nio.file.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.scene.*;
import javafx.scene.control.*;
import javafx.scene.layout.BorderPane;
import javafx.stage.Stage;
import javafx.util.Duration;

/** Checks synchronization through the actual JavaFX page and its normal controls. */
public final class InstanceManagementUiRegression {
    static Stage stage;
    static BorderPane frame;
    static AppearanceOptions options;
    static Notifications notifications;
    static VanillaInstaller installer;
    static VanillaInstaller.Instance instance;
    static final AtomicInteger modifications = new AtomicInteger();

    static Stream<Node> descendants(Node node) {
        return node instanceof Parent parent ? Stream.concat(Stream.of(node), parent.getChildrenUnmodifiable().stream()
                .flatMap(InstanceManagementUiRegression::descendants)) : Stream.of(node);
    }
    static ButtonBase button(String text) {
        return descendants(frame).filter(ButtonBase.class::isInstance).map(ButtonBase.class::cast)
                .filter(item -> text.equals(item.getText()) || text.equals(item.getAccessibleText())).findFirst().orElseThrow();
    }
    static boolean label(String text) {
        return descendants(frame).anyMatch(node -> node instanceof Label label && text.equals(label.getText())
                || node instanceof PclCard card && text.equals(card.title()));
    }
    static void check(boolean condition, String error) { if (!condition) throw new AssertionError(error); }
    static void later(int milliseconds, Runnable action) {
        var pause = new PauseTransition(Duration.millis(milliseconds));
        pause.setOnFinished(event -> {
            try { action.run(); } catch (Throwable failure) { failure.printStackTrace(); System.exit(1); }
        });
        pause.play();
    }
    public static void main(String[] args) throws Exception {
        var isolated = Files.createTempDirectory(Path.of("target"), "instance-ui-").toAbsolutePath();
        System.setProperty("pclnt.dataDir", isolated.toString());
        var game = isolated.resolve(".minecraft");
        var folder = Files.createDirectories(game.resolve("versions/Fixture"));
        Files.writeString(folder.resolve("Fixture.json"), "{\"id\":\"Fixture\",\"clientVersion\":\"1.8.8\",\"type\":\"release\"}");
        Files.createDirectories(folder.resolve("saves/Test World"));
        resource(folder.resolve("mods/fixture.jar"), "fabric.mod.json",
                "{\"id\":\"test-fixture\",\"name\":\"模组测试\",\"description\":\"示例介绍\",\"depends\":{\"required-fixture\":\">=2\"}}");
        resource(folder.resolve("resourcepacks/fixture.zip"), "pack.mcmeta",
                "{\"pack\":{\"name\":\"资源包测试\",\"description\":\"示例介绍\"}}");
        resource(folder.resolve("shaderpacks/something.zip"), "pack.mcmeta",
                "{\"pack\":{\"name\":\"Shader Fixture\",\"description\":\"Example shader\"}}");
        instance = new VanillaInstaller.Instance("Fixture", folder);
        installer = new VanillaInstaller(HttpClient.newHttpClient(), game);
        Platform.startup(() -> later(1, InstanceManagementUiRegression::start));
    }

    private static void resource(Path path, String descriptor, String metadata) throws Exception {
        Files.createDirectories(path.getParent());
        try (var archive = new java.util.zip.ZipOutputStream(Files.newOutputStream(path))) {
            archive.putNextEntry(new java.util.zip.ZipEntry(descriptor));
            archive.write(metadata.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            archive.closeEntry();
        }
    }
    static void start() {
        stage = new Stage(); stage.setOpacity(0);
        frame = new BorderPane(); frame.setId("frame"); frame.getStyleClass().add("launcher");
        options = new AppearanceOptions();
        notifications = new Notifications(frame, new Button());
        var page = new InstanceSettingsPage(instance, installer, options, null, notifications, frame, ignored -> {},
                () -> false, ignored -> {}, ignored -> {}, () -> false, ignored -> {}, ignored -> {}, null, (path, project) -> {},
                ignored -> {}, () -> {}, () -> {}, () -> {}, reset -> {
                    modifications.incrementAndGet();
                    return new Label(reset ? "重置页" : "修改页");
                }, null);
        frame.setCenter(page.view());
        var scene = new Scene(frame, 864, 520);
        scene.getStylesheets().add(InstanceManagementUiRegression.class.getResource("launcher.css").toExternalForm());
        stage.setScene(scene); stage.show();
        later(250, () -> {
            for (String name : new String[]{"实例文件夹", "存档文件夹", "模组文件夹", "修改实例名", "修改实例描述", "导出启动脚本",
                    "测试游戏", "补全文件", "重置", "删除实例", "修补核心"}) button(name);
            var combos = descendants(frame.getCenter()).filter(node -> node instanceof ComboBox<?>).map(node -> (ComboBox<?>) node).toList();
            var icon = combos.stream().filter(combo -> combo.getItems().stream().anyMatch(item -> item.toString().equals("草方块"))).findFirst().orElseThrow();
            icon.getSelectionModel().select(2);
            check(options.instanceIcon("Fixture").equals("Cobblestone"), "Icon not saved");
            var category = combos.stream().filter(combo -> combo.getItems().contains("不常用实例")).findFirst().orElseThrow();
            category.getSelectionModel().select(4);
            check(options.instanceCategory("Fixture") == 4, "Category not saved");
            button("加入收藏夹").fire();
            check(options.favorite("Fixture"), "Favorite not saved");
            button("取消收藏");
            lamp();
        });
    }
    static void lamp() {
        var lamp = (Button) frame.lookup("#instanceLaunchLamp");
        var art = (javafx.scene.image.ImageView) lamp.getGraphic();
        var off = art.getImage();
        check(label("从未启动") && off == PclArtwork.blockImage("RedstoneLampOff"), "Unused launch count should be unlit");
        lamp.fire();
        check(art.getImage() == PclArtwork.blockImage("RedstoneLampOn"), "Click should light the lamp");
        later(1500, () -> {
            check(art.getImage() != off && label("从未启动"), "Lamp turned off early or changed the launch counter");
            later(1150, () -> {
                check(art.getImage() == off, "Lamp did not switch back after 2.5 seconds");
                options.recordLaunch(installer.root(), instance.id());
                check(art.getImage() != off && label("已启动 1 次"), "Successful launch did not update the statistic");
                options.flush();
                check(new AppearanceOptions().instanceLaunchCount(installer.root(), instance.id()).get() == 1,
                        "Launch count did not survive a settings reload");
                button("存档").fire();
                later(850, InstanceManagementUiRegression::saveAndSettings);
            });
        });
    }
    static void saveAndSettings() {
        var row = (javafx.scene.layout.Region) frame.lookup(".instance-save-entry");
        check(row != null && Math.abs(row.getHeight() - 42) < .1, "Save entry did not measure 42 px");
        button("设置").fire();
        later(700, () -> {
            check(frame.lookup("#instanceIsolationHint").isVisible(), "Missing isolation hint");
            check(!frame.lookup("#instanceMemoryWarning").isVisible(), "Default state should not show the memory warning");
            options.launchJvmArgs.set("-Xmx4096G");
            check(frame.lookup("#instanceMemoryWarning").isVisible(), "Excessive JVM heap should show the memory warning");
            check(frame.lookup("#instanceServerLoginMode") != null, "Missing server settings");
            resourcePages(0);
        });
    }

    static void resourcePages(int index) {
        var tabs = new String[]{"模组", "资源包", "光影包"};
        var names = new String[]{"模组测试", "资源包测试", "Shader Fixture"};
        if (index == tabs.length) {
            button("修改").fire();
            later(650, () -> {
                check(label("修改页") && modifications.get() == 1, "Modification route did not open");
                selection();
            });
            return;
        }
        button(tabs[index]).fire();
        later(760, () -> {
            check(label(names[index]), tabs[index] + " did not display the metadata name");
            var search = frame.lookup(".instance-resource-search");
            var tools = frame.lookup(".instance-resource-tools");
            var heading = frame.lookup(".instance-resource-list-heading");
            var list = frame.lookup(".instance-resource-list-card");
            var row = frame.lookup(".instance-resource-row");
            check(row.lookup(".check-box") == null, "A resource row still has a checkbox");
            near(search.getLayoutBounds().getHeight(), 40, "Search box height");
            var open = button("打开文件夹");
            near(open.getLayoutBounds().getWidth(), 110, "Toolbar button width");
            near(open.getLayoutBounds().getHeight(), 31, "Toolbar button height");
            near(open.localToScene(0, 0).getY() - tools.localToScene(0, 0).getY(), 15, "Toolbar top padding");
            near(tools.localToScene(0, 0).getY() - search.localToScene(0, 40).getY(), 15, "Search to toolbar gap");
            near(list.localToScene(0, 0).getY() - tools.localToScene(0, tools.getLayoutBounds().getHeight()).getY(),
                    15, "Toolbar to resource list gap");
            near(heading.localToScene(0, 0).getY() - list.localToScene(0, 0).getY(), 13, "List heading top padding");
            near(row.localToScene(0, 0).getY() - heading.localToScene(0, heading.getLayoutBounds().getHeight()).getY(),
                    10, "List heading to row gap");
            near(row.getLayoutBounds().getHeight(), 44, "Resource row height");
            var title = row.lookup(".instance-resource-name");
            near(title.localToScene(0, 0).getX() - row.localToScene(0, 0).getX(), 47, "Resource icon and title offset");
            if (index == 0 && Boolean.getBoolean("pclnt.resourceLayoutSnapshot")) captureResources();
            javafx.event.Event.fireEvent(row, new javafx.scene.input.MouseEvent(javafx.scene.input.MouseEvent.MOUSE_CLICKED,
                    20, 20, 20, 20, javafx.scene.input.MouseButton.PRIMARY, 1,
                    false, false, false, false, false, false, false, false, false, true,
                    new javafx.scene.input.PickResult(row, 20, 20)));
            check(Boolean.TRUE.equals(row.queryAccessibleAttribute(javafx.scene.AccessibleAttribute.SELECTED)) &&
                    label("已选择 1 个文件"), "Clicking a row must select it");
            later(380, () -> {
                var marker = row.lookup(".instance-resource-marker");
                near(marker.getLayoutBounds().getHeight(), 32, "Selected bar height");
                near(marker.getLayoutBounds().getWidth(), 5, "Selected bar width");
                check(marker.getOpacity() == 1 && row.lookup(".instance-resource-row-backdrop").getOpacity() == 1,
                        "Selection should display both the marker and row background");
                button("取消选择").fire();
                check(Boolean.FALSE.equals(row.queryAccessibleAttribute(javafx.scene.AccessibleAttribute.SELECTED)),
                        "Cancelling selection should keep the row and clear its selection");
                button("全选").fire();
                check(label("已选择 1 个文件"), tabs[index] + " selection did not reach the batch operation bar");
                button("取消选择").fire();
                if (index == 0) relationships();
                else resourcePages(index + 1);
            });
        });
    }
    static void relationships() {
        ((Button) button("导出信息")).getContextMenu().getItems().getFirst().fire();
        later(850, () -> {
            var page = frame.lookup("#modRelationsPage");
            check(page != null && label("模组关系") && label("required-fixture  >=2  ·  缺少"),
                    "Relationships page did not show a missing dependency");
            var query = descendants(page).filter(TextField.class::isInstance).map(TextField.class::cast).findFirst().orElseThrow();
            query.setText("absent");
            check(label("没有匹配的模组关系"), "Relationships search did not filter the page");
            query.setText("required-fixture");
            check(label("required-fixture  >=2  ·  缺少"), "Relationships search should match dependency IDs");
            button("返回上一级").fire();
            later(650, () -> {
                check(label("模组测试"), "Back did not restore the mod list");
                resourcePages(1);
            });
        });
    }

    static void near(double value, double expected, String label) {
        check(Math.abs(value - expected) < 1.05, label + " expected " + expected + " px, measured " + value);
    }

    private static void captureResources() {
        var image = frame.snapshot(null, null);
        var pixels = new java.awt.image.BufferedImage((int) image.getWidth(), (int) image.getHeight(),
                java.awt.image.BufferedImage.TYPE_INT_ARGB);
        image.getPixelReader().getPixels(0, 0, pixels.getWidth(), pixels.getHeight(),
                javafx.scene.image.PixelFormat.getIntArgbInstance(),
                ((java.awt.image.DataBufferInt) pixels.getRaster().getDataBuffer()).getData(), 0, pixels.getWidth());
        try {
            javax.imageio.ImageIO.write(pixels, "png", Path.of("target/instance-resource-layout.png").toFile());
        } catch (java.io.IOException error) {
            throw new java.io.UncheckedIOException(error);
        }
    }
    static void selection() {
        var page = new InstanceSelectionPage(installer, options, instance, ignored -> {}, ignored -> {}, ignored -> {},
                () -> false, ignored -> {}, null, notifications, frame, () -> {}, () -> {}, ignored -> instance,
                () -> installer, new BedrockSession(notifications, new TaskMonitor(options)));
        frame.setCenter(page.view());
        later(700, () -> {
            check(label("收藏夹"), "Overview favorite not visible in version selection");
            button("取消收藏").fire();
            check(!options.favorite("Fixture"), "Version selection favorite action did not update the setting");
            check(label("不常用实例（1）"), "Removing favorite lost custom category");
            options.instanceCategory("Fixture", 1);
            options.showHiddenInstances.set(true);
            check(label("隐藏的实例（1）"), "F11 state did not show hidden category");
            options.showHiddenInstances.set(false);
            check(!label("隐藏的实例（1）"), "Hidden category remained visible");
            System.out.println("PASS: overview controls, modification route, icon/category, favorites sync and hidden versions");
            stage.close(); Platform.exit();
        });
    }
}
