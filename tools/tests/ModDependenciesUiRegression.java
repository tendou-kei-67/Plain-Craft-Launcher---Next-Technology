package io.pclnt.ui;

import io.pclnt.minecraft.CommunityResources;
import io.pclnt.minecraft.CommunityResources.File;
import io.pclnt.minecraft.CommunityResources.Kind;
import io.pclnt.minecraft.CommunityResources.Project;
import io.pclnt.minecraft.CommunityResources.ReleaseType;
import io.pclnt.minecraft.CommunityResources.Source;
import io.pclnt.minecraft.ModDependenciesRegression.Catalog;
import io.pclnt.minecraft.VanillaInstaller;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.StackPane;
import javafx.stage.Stage;

public final class ModDependenciesUiRegression {
    public static void main(String[] args) throws Exception {
        Path data = Files.createTempDirectory(Path.of("target"), "mod-dependencies-ui-").toAbsolutePath();
        System.setProperty("pclnt.dataDir", data.toString());
        Path mods = Files.createDirectory(data.resolve("mods"));
        var transfer = new AtomicInteger();
        var resolve = CommunityResourcePage.class.getDeclaredMethod("resolveModDownload", Project.class, File.class, Path.class);
        resolve.setAccessible(true);
        Platform.startup(() -> Platform.setImplicitExit(false));
        try (var http = new Catalog()) {
            var page = fx(() -> {
                var stage = new Stage();
                var frame = new BorderPane();
                frame.setId("frame");
                frame.getStyleClass().add("launcher");
                var scene = new Scene(frame, 900, 550);
                scene.getStylesheets().add(ModDependenciesUiRegression.class.getResource("launcher.css").toExternalForm());
                stage.setOpacity(0);
                stage.setScene(scene);
                var options = new AppearanceOptions();
                if (!options.autoInstallModDependencies.get()) throw new AssertionError("Automatic dependency checks should default to on");
                options.autoInstallModDependencies.set(false);
                options.flush();
                if (new AppearanceOptions().autoInstallModDependencies.get()) throw new AssertionError("Opt-out was not saved");
                var notifications = new Notifications(frame, new Button());
                var title = new DetailTitle(new StackPane(), new Label(), new StackPane());
                var result = new CommunityResourcePage(new CommunityResources(http, ""), notifications, null, Kind.MOD,
                        new VanillaInstaller(http, data), () -> null, id -> true,
                        () -> true, () -> 0, ignored -> {}, () -> {}, active -> transfer.addAndGet(active ? 1 : -1),
                        new TaskMonitor(options), title, new ResourceFavorites(data, notifications));
                frame.setCenter(result.view());
                stage.show();
                return result;
            });
            var source = new Project(Source.MODRINTH, "root", "Example Mod", "", null, null, List.of(), List.of(), 0, "", "root");
            var file = new File("Example Mod", "main.jar", URI.create("https://fixture.invalid/main.jar"), 8, "",
                    List.of("1.20.1"), List.of("fabric"), ReleaseType.RELEASE, "main", List.of("first"));
            var scene = fx(() -> page.view().getScene());
            var target = mods.resolve(file.name());
            for (String choice : List.of("取消安装", "仅下载模组本体（不建议）", "安装模组与必需前置")) {
                fx(() -> {
                    transfer.incrementAndGet();
                    resolve.invoke(page, source, file, target);
                    return null;
                });
                await(() -> action(scene, choice) != null);
                fx(() -> {
                    if (scene.getRoot().lookupAll(".pcl-dialog-caption").stream().map(Label.class::cast)
                            .noneMatch(label -> label.getText().contains("stable.jar") && label.getText().contains("second.jar"))) {
                        throw new AssertionError("Dialog did not show the resolved dependency files");
                    }
                    action(scene, choice).fire();
                    return null;
                });
                await(() -> transfer.get() == 0);
                boolean all = choice.equals("安装模组与必需前置");
                if (Files.exists(target) != !choice.equals("取消安装") || Files.exists(mods.resolve("stable.jar")) != all
                        || Files.exists(mods.resolve("second.jar")) != all) throw new AssertionError("Wrong files for choice " + choice);
                Files.deleteIfExists(target);
            }
            fx(() -> {
                scene.getWindow().hide();
                return null;
            });
        } finally {
            Platform.exit();
        }
        System.out.println("Dependency confirmation, cancel, download main only, download dependencies and persisted setting passed");
    }

    private static Button action(Scene scene, String title) {
        return scene.getRoot().lookupAll(".pcl-dialog-button").stream().map(Button.class::cast)
                .filter(button -> title.equals(button.getText())).findFirst().orElse(null);
    }

    private static void await(Callable<Boolean> condition) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        do {
            if (fx(condition)) return;
            Thread.sleep(50);
        } while (System.nanoTime() < end);
        throw new AssertionError("Timed out waiting for dependency UI");
    }

    private static <T> T fx(Callable<T> action) throws Exception {
        var task = new FutureTask<>(action);
        Platform.runLater(task);
        return task.get(8, TimeUnit.SECONDS);
    }
}
