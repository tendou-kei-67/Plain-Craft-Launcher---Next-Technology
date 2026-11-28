package io.pclnt.ui;

import io.pclnt.minecraft.CommunityResources;
import io.pclnt.minecraft.CommunityResources.Kind;
import io.pclnt.minecraft.ModDependenciesRegression.Catalog;
import io.pclnt.minecraft.VanillaInstaller;
import io.pclnt.minecraft.VanillaInstaller.Instance;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Label;
import javafx.scene.control.RadioButton;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.StackPane;
import javafx.stage.Stage;

public final class QuickResourceDownloadUiRegression {
    public static void main(String[] args) throws Exception {
        Path data = Files.createTempDirectory(Path.of("target"), "quick-resource-ui-").toAbsolutePath();
        System.setProperty("pclnt.dataDir", data.toString());
        var busy = new AtomicInteger();
        var isolated = new AtomicBoolean(true);
        var behavior = new AtomicInteger(1);
        Platform.startup(() -> Platform.setImplicitExit(false));
        try (var http = new Catalog(true)) {
            var installer = new VanillaInstaller(http, data);
            var current = instance(installer, "z-current", "1.20.1", true);
            instance(installer, "a-second", "1.20.1", true);
            instance(installer, "b-vanilla", "1.20.1", false);
            instance(installer, "c-old", "1.18.2", true);
            var scene = fx(() -> {
                var stage = new Stage();
                var frame = new BorderPane();
                frame.setId("frame");
                frame.getStyleClass().add("launcher");
                var scene1 = new Scene(frame, 900, 550);
                scene1.getStylesheets().add(QuickResourceDownloadUiRegression.class.getResource("launcher.css").toExternalForm());
                stage.setOpacity(0);
                stage.setScene(scene1);
                var options = new AppearanceOptions();
                check(options.quickDownloadBehavior.get() == 0, "Original quick-download default changed");
                options.quickDownloadBehavior.set(2);
                options.flush();
                check(new AppearanceOptions().quickDownloadBehavior.get() == 2, "Quick-download setting was not persisted");
                var notifications = new Notifications(frame, new Button());
                var title = new DetailTitle(new StackPane(), new Label(), new StackPane());
                var page = new CommunityResourcePage(new CommunityResources(http, ""), notifications, null, Kind.MOD,
                        installer, () -> current, id -> isolated.get(), () -> true, behavior::get, ignored -> {}, () -> {},
                        active -> busy.addAndGet(active ? 1 : -1), new TaskMonitor(options), title, new ResourceFavorites(data, notifications));
                frame.setCenter(page.view());
                stage.show();
                return scene1;
            });
            await(() -> scene.getRoot().lookupAll(".pcl-action-icon").stream()
                    .anyMatch(node -> QuickResourceDownload.TOOLTIP.equals(node.getAccessibleText())));
            fx(() -> { quickButton(scene).fire(); return null; });
            Path currentMods = current.directory().resolve("mods");
            await(() -> busy.get() == 0 && Files.isRegularFile(currentMods.resolve("stable.jar")));
            check(Files.readString(currentMods.resolve("stable.jar")).equals("stable.jar") && http.downloads() == 1
                    && !Files.exists(currentMods.resolve("beta.jar")) && !Files.exists(currentMods.resolve("second.jar")),
                    "Quick download did not pick the compatible release without checking prerequisites");

            behavior.set(0);
            isolated.set(false);
            fx(() -> { quickButton(scene).fire(); return null; });
            await(() -> dialogButton(scene, "继续") != null);
            fx(() -> {
                check(dialogButton(scene, "继续").isDisabled(), "Method dialog continued without a selection");
                scene.getRoot().lookupAll("#pcl-dialog-overlay .radio-button").stream().map(RadioButton.class::cast)
                        .filter(button -> button.getText().equals("选择实例…")).findFirst().orElseThrow().fire();
                dialogButton(scene, "继续").fire();
                return null;
            });
            await(() -> scene.getRoot().lookupAll("#pcl-dialog-overlay .check-box").size() == 2);
            fx(() -> {
                var options = scene.getRoot().lookupAll("#pcl-dialog-overlay .check-box").stream().map(CheckBox.class::cast).toList();
                check(options.stream().map(CheckBox::getText).toList().equals(List.of("z-current", "a-second")),
                        "The instance picker did not prioritize the current instance or filter incompatible instances");
                check(dialogButton(scene, "继续").isDisabled(), "Instance dialog continued without a selection");
                options.forEach(CheckBox::fire);
                dialogButton(scene, "继续").fire();
                return null;
            });
            await(() -> busy.get() == 0 && Files.isRegularFile(data.resolve("mods/stable.jar")));
            check(http.downloads() == 2, "Shared mods path was downloaded more than once");

            fx(() -> { quickButton(scene).fire(); return null; });
            await(() -> dialogButton(scene, "取消") != null);
            fx(() -> { dialogButton(scene, "取消").fire(); return null; });
            await(() -> busy.get() == 0);
            check(http.downloads() == 2, "Cancelling the dialog still started a download");
            fx(() -> { scene.getWindow().hide(); return null; });
        } finally {
            Platform.exit();
        }
        System.out.println("Quick download button, current instance, method picker, multi-select, shared-path dedupe and cancel passed");
    }

    private static Instance instance(VanillaInstaller installer, String name, String version, boolean fabric) throws Exception {
        var instance = new Instance(name, installer.root().resolve("versions").resolve(name));
        Files.createDirectories(instance.directory());
        String libraries = fabric ? "[{\"name\":\"net.fabricmc:fabric-loader:0.16.0\"}]" : "[]";
        Files.writeString(instance.directory().resolve(name + ".json"), """
                {"id":"%s","mainClass":"fixture.Game","type":"release","libraries":%s}
                """.formatted(version, libraries));
        Files.createFile(instance.directory().resolve(name + ".jar"));
        return instance;
    }

    private static Button quickButton(Scene scene) {
        return scene.getRoot().lookupAll(".pcl-action-icon").stream().map(Button.class::cast)
                .filter(button -> QuickResourceDownload.TOOLTIP.equals(button.getAccessibleText())).findFirst().orElseThrow();
    }

    private static Button dialogButton(Scene scene, String title) {
        return scene.getRoot().lookupAll(".pcl-dialog-button").stream().map(Button.class::cast)
                .filter(button -> title.equals(button.getText())).findFirst().orElse(null);
    }

    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }

    private static void await(Callable<Boolean> condition) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        do {
            if (fx(condition)) return;
            Thread.sleep(50);
        } while (System.nanoTime() < deadline);
        throw new AssertionError("Timed out waiting for quick-download UI");
    }

    private static <T> T fx(Callable<T> action) throws Exception {
        var task = new FutureTask<>(action);
        Platform.runLater(task);
        return task.get(8, TimeUnit.SECONDS);
    }
}
