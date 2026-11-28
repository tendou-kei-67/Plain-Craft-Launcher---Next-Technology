package io.pclnt.ui;

import io.pclnt.LauncherApp;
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
import javafx.scene.layout.BorderPane;
import javafx.stage.Stage;
import javafx.stage.StageStyle;

/** Uses an isolated game folder and verifies that cleanup leaves game data and redirected folders intact. */
public final class GameCleanupRegression {
    public static void main(String[] args) throws Exception {
        var fixture = Path.of(args[0]).toRealPath();
        var data = fixture.resolve("data");
        var game = data.resolve(".minecraft");
        var version = game.resolve("versions/fixture");
        var external = fixture.resolve("outside");
        var junk = List.of(game.resolve("logs/latest.log"), game.resolve("launcher.log"),
                game.resolve(".pcl-nt-cache/installers/fixture.jar"), version.resolve("crash-reports/crash.txt"),
                version.resolve("natives/fixture.dll"), version.resolve("hs_err_pid12.txt"), version.resolve("WailaErrorOutput.txt"));
        var preserved = List.of(version.resolve("fixture.jar"), version.resolve("fixture.json"), version.resolve("options.txt"),
                version.resolve("saves/World/level.dat"), version.resolve("mods/fixture.jar"),
                version.resolve("config/fixture.toml"), external.resolve("important.log"));
        for (Path path : java.util.stream.Stream.concat(junk.stream(), preserved.stream()).toList()) {
            Files.createDirectories(path.getParent());
            Files.writeString(path, "fixture");
        }
        Path linkedCache = game.resolve("crash-reports");
        Path linkedVersion = game.resolve("versions/redirected");
        createLink(linkedCache, external);
        createLink(linkedVersion, external);
        System.setProperty("pclnt.dataDir", data.toString());
        Platform.startup(() -> Platform.setImplicitExit(false));
        var unavailable = new AtomicBoolean(true);
        var restarts = new AtomicInteger();
        try {
            var stage = fx(() -> {
                var owner = new BorderPane();
                owner.setId("frame");
                owner.getStyleClass().add("launcher");
                var options = new AppearanceOptions();
                check(options.gameFolders.entries().stream().allMatch(entry -> entry.path().startsWith(fixture)),
                        "Cleanup test discovered a game folder outside its fixture");
                var scene = new Scene(owner, 900, 550);
                scene.getStylesheets().add(LauncherApp.class.getResource("/io/pclnt/ui/launcher.css").toExternalForm());
                var stageWindow = new Stage(StageStyle.TRANSPARENT);
                stageWindow.setOpacity(0);
                stageWindow.setScene(scene);
                var toolbox = new ToolboxPage(options, new Notifications(owner, new Button()), owner,
                        new TaskMonitor(options), () -> {}, () -> unavailable.get() ? "测试任务正在运行" : "", restarts::incrementAndGet);
                owner.setCenter(toolbox.view());
                stageWindow.show();
                return stageWindow;
            });
            var scene = stage.getScene();
            var action = fx(() -> (Button) scene.lookup("#cleanGameJunk"));
            fx(() -> { action.fire(); return null; });
            check(fx(() -> scene.lookup("#pcl-dialog-overlay") == null), "Busy launcher opened a confirmation");
            check(junk.stream().allMatch(Files::exists), "Busy launcher changed files");

            unavailable.set(false);
            var cancel = fire(action);
            respond(scene, "取消");
            cancel.get(8, TimeUnit.SECONDS);
            check(junk.stream().allMatch(Files::exists), "Cancellation changed files");

            var confirm = fire(action);
            respond(scene, "确定");
            confirm.get(8, TimeUnit.SECONDS);
            respond(scene, "确定");
            await(() -> restarts.get() == 1, "Successful cleanup did not request a restart");
            check(junk.stream().noneMatch(Files::exists), "Cleanup missed generated files");
            check(preserved.stream().allMatch(Files::exists), "Cleanup removed protected data");
            check(Files.exists(linkedCache) && Files.exists(linkedVersion), "Cleanup removed redirected directories");
            fx(() -> { stage.hide(); return null; });
            System.out.println("Cleanup busy guard, cancellation, file scope, junctions and restart callback passed");
        } finally {
            Platform.exit();
        }
    }

    private static void createLink(Path link, Path target) throws Exception {
        if (!WindowsMemory.supported()) {
            Files.createSymbolicLink(link, target);
            return;
        }
        // A junction exercises the Windows redirect case without requiring developer mode.
        var shell = Path.of(System.getenv("SystemRoot"), "System32", "WindowsPowerShell", "v1.0", "powershell.exe");
        var command = new ProcessBuilder(shell.toString(), "-NoProfile", "-NonInteractive", "-Command",
                "New-Item -ErrorAction Stop -ItemType Junction -Path $env:PCLNT_TEST_LINK -Target $env:PCLNT_TEST_TARGET");
        command.environment().put("PCLNT_TEST_LINK", link.toString());
        command.environment().put("PCLNT_TEST_TARGET", target.toString());
        var process = command.redirectErrorStream(true).start();
        try {
            check(process.waitFor(8, TimeUnit.SECONDS), "Junction creation timed out");
            check(process.exitValue() == 0, new String(process.getInputStream().readAllBytes()));
        } finally {
            if (process.isAlive()) process.destroyForcibly();
        }
    }

    private static FutureTask<Void> fire(Button button) {
        var task = new FutureTask<Void>(() -> { button.fire(); return null; });
        Platform.runLater(task);
        return task;
    }

    private static void respond(Scene scene, String text) throws Exception {
        await(() -> {
            var overlay = scene.lookup("#pcl-dialog-overlay");
            if (overlay == null) return false;
            var button = overlay.lookupAll(".pcl-dialog-button").stream().map(Button.class::cast)
                    .filter(candidate -> text.equals(candidate.getText())).findFirst();
            button.ifPresent(Button::fire);
            return button.isPresent();
        }, "Missing dialog button " + text);
    }

    private static void await(Callable<Boolean> condition, String message) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        do {
            if (fx(condition)) return;
            Thread.sleep(80);
        } while (System.nanoTime() < deadline);
        throw new AssertionError(message);
    }

    private static <T> T fx(Callable<T> work) throws Exception {
        var task = new FutureTask<>(work);
        Platform.runLater(task);
        return task.get(10, TimeUnit.SECONDS);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
