package io.pclnt.ui;

import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.ptr.IntByReference;
import com.sun.jna.win32.StdCallLibrary;
import io.pclnt.LauncherApp;
import io.pclnt.minecraft.PlayerProfile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import javafx.application.Platform;
import javafx.fxml.FXMLLoader;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Label;
import javafx.scene.control.ToggleButton;
import javafx.scene.image.Image;
import javafx.stage.Stage;
import javafx.stage.StageStyle;

/** Verifies real window gating, cancellation and lifecycle handling for concurrent game JVMs. */
public final class LaunchWindowUiRegression {
    public interface Windows extends StdCallLibrary {
        interface WindowVisitor extends StdCallCallback { boolean visit(Pointer window, Pointer data); }
        boolean EnumWindows(WindowVisitor visitor, Pointer data);
        int GetWindowThreadProcessId(Pointer window, IntByReference pid);
        boolean IsZoomed(Pointer window);
        int GetWindowTextW(Pointer window, char[] buffer, int capacity);
    }

    public static void main(String[] args) throws Exception {
        if (!WindowsMemory.supported()) throw new IllegalStateException("This regression uses the Windows AWT window class");
        Path data = Files.createTempDirectory(Path.of("target"), "launch-window-ui-").toAbsolutePath();
        Path root = Files.createDirectories(data.resolve(".minecraft"));
        Path instance = Files.createDirectories(root.resolve("versions/fixture"));
        Files.writeString(instance.resolve("fixture.json"), """
                {"id":"fixture","type":"release","mainClass":"io.pclnt.ui.LaunchWindowUiRegression$FixtureGame",
                 "libraries":[],"javaVersion":{"majorVersion":21}}
                """);
        String fixture = "io/pclnt/ui/LaunchWindowUiRegression$FixtureGame.class";
        try (var jar = new JarOutputStream(Files.newOutputStream(instance.resolve("fixture.jar")));
             var contents = LaunchWindowUiRegression.class.getClassLoader().getResourceAsStream(fixture)) {
            jar.putNextEntry(new JarEntry(fixture));
            contents.transferTo(jar);
            jar.closeEntry();
        }
        System.setProperty("pclnt.dataDir", data.toString());
        Files.writeString(data.resolve("appearance.properties"), "LaunchArgumentVisible=1\nLaunchArgumentWindowType=4\n"
                + "LaunchArgumentTitle=FML custom title\nLaunchRamType=1\nLaunchRamCustom=2\nLaunchFolderSelect="
                + root.toString().replace('\\', '/') + "\nLaunchAdvanceJvm=-Xms24m -Xmx128m -XX:+UseSerialGC\n");
        Platform.startup(() -> Platform.setImplicitExit(false));
        try {
            var stage = fx(() -> {
                new PlayerProfiles(data, "", null).putAndSelect(PlayerProfile.fromLegacyName("LaunchFixture"));
                var loader = new FXMLLoader(LauncherApp.class.getResource("/io/pclnt/ui/launcher.fxml"));
                var scene = new Scene(loader.load(), 900, 550);
                scene.getStylesheets().add(LauncherApp.class.getResource("/io/pclnt/ui/launcher.css").toExternalForm());
                var window = new Stage(StageStyle.TRANSPARENT);
                window.setOpacity(0);
                window.setScene(scene);
                window.getIcons().add(new Image(LauncherApp.class.getResourceAsStream("/io/pclnt/ui/pcl-icon-32.png")));
                ((LauncherController) loader.getController()).showWindow(window, new LauncherApp().getHostServices());
                return window;
            });
            Scene scene = stage.getScene();
            Path pidFile = instance.resolve("fixture.pid");
            Path show = instance.resolve("fixture.ready");
            chooseJavaExecutable(scene, true);
            await(() -> !button(scene, "playButton").isDisabled(), "Fixture is not launchable");
            fx(() -> {
                button(scene, "playButton").fire();
                button(scene, "cancelMinecraftLaunch").fire();
                return null;
            });
            await(() -> scene.lookup("#cancelMinecraftLaunch") == null && !button(scene, "playButton").isDisabled(),
                    "Cancel before process creation did not restore the launch controls");
            check(!Files.exists(pidFile), "Game was started after early cancellation");
            fx(() -> { button(scene, "playButton").fire(); return null; });
            await(() -> Files.exists(pidFile), "First fixture process did not create its splash window");
            var first = fixtureProcess(pidFile);
            try {
                check(executable(first).equalsIgnoreCase("java.exe"), "Advanced setting did not select java.exe");
                Thread.sleep(350);
                fx(() -> {
                    check(button(scene, "cancelMinecraftLaunch").isVisible() && !notice(scene, "已启动 Minecraft"),
                            "SDL helper window was mistaken for successful launch");
                    button(scene, "cancelMinecraftLaunch").fire();
                    return null;
                });
                await(() -> !first.isAlive() && scene.lookup("#cancelMinecraftLaunch") == null,
                        "Cancel while waiting left the game process alive");
            } finally {
                if (first.isAlive()) first.destroyForcibly();
            }
            Files.delete(pidFile);
            chooseJavaExecutable(scene, false);
            fx(() -> { button(scene, "playButton").fire(); return null; });
            await(() -> Files.exists(pidFile), "Retry did not start the game JVM");
            var second = fixtureProcess(pidFile);
            try {
                if (Files.isRegularFile(Path.of(System.getProperty("java.home"), "bin", "javaw.exe"))) {
                    check(executable(second).equalsIgnoreCase("javaw.exe"), "Default launch did not select javaw.exe");
                }
                await(() -> button(scene, "closeMinecraftFloat").getParent().isVisible(),
                        "Floating button did not appear for the active game process");
                check(fx(() -> !notice(scene, "已启动 Minecraft")), "Success toast appeared before the game window");
                Files.createFile(instance.resolve("fixture.splash"));
                await(() -> Files.exists(instance.resolve("fixture.splash-shown")),
                        "Fixture did not show its loader splash");
                await(() -> scene.getRoot().lookupAll(".launch-loading .card-text").stream()
                                .map(Label.class::cast).anyMatch(label -> label.getText().equals("等待游戏窗口出现")),
                        "The launcher did not show the wait-for-window stage");
                Thread.sleep(350);
                check(fx(() -> !notice(scene, "已启动 Minecraft") && button(scene, "cancelMinecraftLaunch").isVisible()),
                        "FML splash was mistaken for successful launch");
                fx(() -> {
                    var panel = scene.lookup(".launch-loading");
                    var title = (Label) panel.lookup(".launch-title");
                    var version = (Label) panel.lookup(".launch-instance");
                    var bar = panel.lookup(".pcl-launch-progress");
                    var info = panel.lookup(".launch-status");
                    var tip = panel.lookup(".launch-trivia");
                    check(tip != null && tip.isVisible() && tip.getOpacity() == 1
                            && tip.getLayoutBounds().getHeight() > 0 && tip.getBoundsInParent().getMaxY() <= panel.getLayoutBounds().getHeight()
                            && !((Label) tip.lookup(".launch-trivia-text")).getText().isBlank(),
                            "Enabled launch tip did not render in the launcher sidebar");
                    check("正在启动游戏".equals(title.getText()) && "fixture".equals(version.getText()),
                            "Launch heading and instance name are missing");
                    check(panel.lookup(".launch-pickaxe") != null && panel.lookup(".pcl-loading-text") == null,
                            "The launch pickaxe has a duplicate caption");
                    check(title.getLayoutY() < version.getLayoutY() && version.getLayoutY() < bar.getLayoutY()
                            && bar.getLayoutY() < info.getLayoutY(), "Launch panel is out of order");
                    check(Math.abs(bar.getLayoutBounds().getWidth() - 240) <= 1 && bar.getLayoutBounds().getHeight() == 4,
                            "Incorrect launch progress bar size");
                    var labels = info.lookupAll(".label").stream().map(Label.class::cast).map(Label::getText).toList();
                    check(labels.containsAll(java.util.List.of("当前步骤", "登录方式", "离线登录", "启动进度"))
                            && labels.stream().anyMatch(value -> value.matches("\\d+\\.\\d{2} %")),
                            "Missing launch status fields " + labels);
                    return null;
                });
                Files.writeString(show, "show game window");
                await(() -> notice(scene, "已启动 Minecraft fixture") && scene.lookup("#cancelMinecraftLaunch") == null,
                        "Actual game window was not recognized");
                var windows = Native.load("user32", Windows.class);
                check(!maximized(windows, second.pid()), "Window maximized before the reference delay");
                await(() -> maximized(windows, second.pid()), "Windows never reported a maximized game window");
                await(() -> hasWindowTitle(windows, second.pid(), "FML custom title"),
                        "The recognized game window did not get its configured title");
                await(() -> Math.abs(button(scene, "closeMinecraftFloat").getParent().getScaleX() - 1) < .001,
                        "Floating button did not settle");
                fx(() -> {
                    var floating = button(scene, "closeMinecraftFloat");
                    var frame = scene.lookup("#frame");
                    var disc = floating.getGraphic();
                    var bounds = disc.localToScene(disc.getLayoutBounds());
                    var frameBounds = frame.localToScene(frame.getLayoutBounds());
                    check(bounds.getWidth() == 40 && bounds.getHeight() == 40
                            && Math.abs(frameBounds.getMaxX() - bounds.getMaxX() - 15) < .25
                            && Math.abs(frameBounds.getMaxY() - bounds.getMaxY() - 15) < .25, "Floating button geometry: " + bounds);
                    check(floating.getWidth() == 40 && floating.getHeight() == 50
                                    && Math.abs(bounds.getMinY() - floating.localToScene(0, 0).getY() - 10) < .25,
                            "Floating button did not reserve the reference's top inset");
                    var artwork = (javafx.scene.layout.StackPane) ((javafx.scene.layout.StackPane) disc).getChildren().getLast();
                    var icon = artwork.getChildren().getFirst();
                    check(icon.getLayoutBounds().getWidth() == 18 && icon.getLayoutBounds().getHeight() == 18,
                            "The shutdown icon has the wrong slot size");
                    check(floating.getTooltip().getText().equals("关闭 Minecraft")
                                    && floating.getTooltip().getShowDelay().toMillis() == 1000,
                            "The shutdown tooltip does not match the reference");
                    floating.arm();
                    return null;
                });
                await(() -> button(scene, "closeMinecraftFloat").getGraphic().getScaleX() < .90,
                        "Floating button did not animate while pressed");
                fx(() -> {
                    var floating = button(scene, "closeMinecraftFloat");
                    check(floating.getScaleX() == 1 && floating.getScaleY() == 1
                                    && floating.contains(2, 6) && floating.contains(38, 48),
                            "Pressing the floating button changed its click area");
                    floating.disarm();
                    floating.fire();
                    return null;
                });
                await(() -> !second.isAlive() && notice(scene, "已关闭运行中的 Minecraft"), "Floating button did not close Minecraft");
                await(() -> !button(scene, "closeMinecraftFloat").getParent().isVisible() && !button(scene, "playButton").isDisabled(),
                        "Close did not restore launch controls or hide the floating button");
            } finally {
                if (second.isAlive()) second.destroyForcibly();
            }
            exerciseSameInstance(scene, instance);
            exerciseConcurrentLaunch(scene, instance);
            fx(() -> { stage.hide(); return null; });
            System.out.println("Window gating, cancellation, same and distinct instances, independent exits and close-all passed");
        } finally {
            Platform.exit();
        }
    }

    private static void exerciseSameInstance(Scene scene, Path instance) throws Exception {
        var children = new ArrayList<ProcessHandle>();
        try {
            prepareFixture(instance, true);
            var first = startFixture(scene, instance, children);
            await(() -> scene.lookup("#cancelMinecraftLaunch") == null && !button(scene, "playButton").isDisabled(),
                    "The same instance could not be launched again");
            var log = instance.resolve("logs/pcl-nt-launch.log");
            var otherLog = instance.resolve("logs/pcl-nt-2/pcl-nt-launch.log");
            var firstOutput = Files.readString(log);
            check(firstOutput.contains("fixture-" + first.pid() + " natives"), "First game did not use the default paths");

            prepareFixture(instance, false);
            var pending = startFixture(scene, instance, children);
            await(() -> Files.exists(instance.resolve("fixture.splash-shown")), "No second loader splash");
            fx(() -> { button(scene, "cancelMinecraftLaunch").fire(); return null; });
            await(() -> !pending.isAlive() && scene.lookup("#cancelMinecraftLaunch") == null,
                    "Canceling the second copy did not work");
            check(first.isAlive(), "Canceling the second copy stopped the first");

            prepareFixture(instance, true);
            var second = startFixture(scene, instance, children);
            await(() -> scene.lookup("#cancelMinecraftLaunch") == null && first.isAlive() && second.isAlive(),
                    "Two copies of the same instance did not reach the running state");
            var secondOutput = Files.readString(otherLog);
            check(secondOutput.contains("fixture-" + second.pid() + " pcl-nt-2") && firstOutput.equals(Files.readString(log)),
                    "Game copies shared output or native files");
            Files.createFile(instance.resolve("fixture.end." + first.pid()));
            await(() -> !first.isAlive() && !button(scene, "playButton").isDisabled(), "First copy failed to exit");
            prepareFixture(instance, true);
            var third = startFixture(scene, instance, children);
            await(() -> scene.lookup("#cancelMinecraftLaunch") == null && third.isAlive() && second.isAlive(),
                    "Restarting the first copy affected the second");
            check(secondOutput.equals(Files.readString(otherLog)), "A still active log was overwritten");
            fx(() -> { button(scene, "closeMinecraftFloat").fire(); return null; });
            await(() -> !second.isAlive() && !third.isAlive() && !button(scene, "playButton").isDisabled(),
                    "Close-all did not stop both copies");
        } finally {
            children.stream().filter(ProcessHandle::isAlive).forEach(ProcessHandle::destroyForcibly);
        }
    }

    private static void exerciseConcurrentLaunch(Scene scene, Path firstInstance) throws Exception {
        var otherInstance = Files.createDirectory(firstInstance.resolveSibling("fixture-other"));
        Files.copy(firstInstance.resolve("fixture.jar"), otherInstance.resolve("fixture-other.jar"));
        Files.writeString(otherInstance.resolve("fixture-other.json"),
                Files.readString(firstInstance.resolve("fixture.json")).replace("\"id\":\"fixture\"", "\"id\":\"fixture-other\""));
        // Model Oracle javapath: only the child JVM of the second launch has a window.
        Files.createFile(otherInstance.resolve("fixture.wrapper"));
        var children = new ArrayList<ProcessHandle>();
        try {
            prepareFixture(firstInstance, true);
            var first = startFixture(scene, firstInstance, children);
            await(() -> scene.lookup("#cancelMinecraftLaunch") == null && !button(scene, "playButton").isDisabled(),
                    "The first game did not release the launch controls");

            chooseInstance(scene, "fixture-other");
            prepareFixture(otherInstance, false);
            var pending = startFixture(scene, otherInstance, children);
            await(() -> Files.exists(otherInstance.resolve("fixture.splash-shown")), "Child splash did not appear");
            Thread.sleep(350);
            check(fx(() -> first.isAlive() && button(scene, "cancelMinecraftLaunch").isVisible()),
                    "Starting the second game interrupted the first one");
            fx(() -> { button(scene, "cancelMinecraftLaunch").fire(); return null; });
            await(() -> !pending.isAlive() && scene.lookup("#cancelMinecraftLaunch") == null
                    && !button(scene, "playButton").isDisabled(), "Second launch did not cancel");
            check(fx(() -> first.isAlive() && button(scene, "closeMinecraftFloat").getParent().isVisible()),
                    "Canceling the second launch stopped the first game or hid its close button");

            prepareFixture(otherInstance, true);
            var other = startFixture(scene, otherInstance, children);
            await(() -> scene.lookup("#cancelMinecraftLaunch") == null && first.isAlive() && other.isAlive(),
                    "Two distinct instances did not reach the running state together");

            Files.createFile(firstInstance.resolve("fixture.end"));
            chooseInstance(scene, "fixture");
            await(() -> !first.isAlive() && !button(scene, "playButton").isDisabled(),
                    "Exiting the first instance did not release its launch controls");
            check(fx(() -> other.isAlive() && button(scene, "closeMinecraftFloat").getParent().isVisible()),
                    "Exiting the first instance affected the second game");

            prepareFixture(firstInstance, true);
            var restarted = startFixture(scene, firstInstance, children);
            await(() -> scene.lookup("#cancelMinecraftLaunch") == null && restarted.isAlive() && other.isAlive(),
                    "Restarting the first instance interrupted the second game");
            fx(() -> { button(scene, "closeMinecraftFloat").fire(); return null; });
            await(() -> !other.isAlive() && !restarted.isAlive()
                            && !button(scene, "closeMinecraftFloat").getParent().isVisible()
                            && !button(scene, "playButton").isDisabled(),
                    "The close button did not stop both game JVMs and restore the launch controls");
        } finally {
            children.stream().filter(ProcessHandle::isAlive).forEach(ProcessHandle::destroyForcibly);
        }
    }

    private static void prepareFixture(Path instance, boolean ready) throws Exception {
        for (String file : new String[]{"fixture.pid", "fixture.splash", "fixture.splash-shown", "fixture.ready", "fixture.end"}) {
            Files.deleteIfExists(instance.resolve(file));
        }
        Files.createFile(instance.resolve("fixture.splash"));
        if (ready) Files.createFile(instance.resolve("fixture.ready"));
    }

    private static ProcessHandle startFixture(Scene scene, Path instance, ArrayList<ProcessHandle> children) throws Exception {
        fx(() -> {
            check(!button(scene, "playButton").isDisabled(), "Unable to launch " + instance.getFileName());
            button(scene, "playButton").fire();
            return null;
        });
        var pid = instance.resolve("fixture.pid");
        await(() -> Files.exists(pid), "The game JVM did not start for " + instance.getFileName());
        var child = fixtureProcess(pid);
        children.add(child);
        return child;
    }

    private static void chooseInstance(Scene scene, String name) throws Exception {
        fx(() -> {
            var select = scene.lookup("#versionButtons").lookupAll(".button").stream().map(Button.class::cast)
                    .filter(item -> item.getText().equals("版本选择")).findFirst().orElseThrow();
            select.fire();
            return null;
        });
        await(() -> {
            var row = scene.getRoot().lookupAll(".instance-row .help-row").stream().map(Button.class::cast)
                    .filter(item -> item.getAccessibleText().startsWith(name + " ")).findFirst();
            row.ifPresent(Button::fire);
            return row.isPresent();
        }, "Could not select " + name + " from the instance list");
        await(() -> scene.lookup("#playButton") != null && ((Label) scene.lookup("#versionCaption")).getText().equals(name),
                "Selecting " + name + " did not return to the launch page");
    }

    private static void chooseJavaExecutable(Scene scene, boolean console) throws Exception {
        fx(() -> { ((ToggleButton) scene.lookup("#settingsTab")).fire(); return null; });
        await(() -> {
            var settings = scene.lookup(".settings-sidebar");
            if (settings == null) return false;
            var launch = settings.lookupAll(".toggle-button").stream().map(ToggleButton.class::cast)
                    .filter(button -> button.getText().equals("启动")).findFirst();
            launch.ifPresent(ToggleButton::fire);
            return launch.isPresent();
        }, "Launch settings were not reachable");
        await(() -> scene.lookup("#launchUseJavaExe") != null, "Windows Java executable option was missing");
        fx(() -> {
            var advanced = scene.getRoot().lookupAll(".pcl-card").stream().map(PclCard.class::cast)
                    .filter(card -> card.title().equals("高级选项")).findFirst().orElseThrow();
            advanced.setExpanded(true);
            var choice = (CheckBox) scene.lookup("#launchUseJavaExe");
            if (choice.isSelected() != console) choice.fire();
            check(choice.isSelected() == console, "Windows Java executable option did not toggle");
            ((ToggleButton) scene.lookup("#launchTab")).fire();
            return null;
        });
        await(() -> scene.lookup("#playButton") != null, "Returning from launch settings failed");
    }

    private static String executable(ProcessHandle process) {
        return Path.of(process.info().command().orElseThrow()).getFileName().toString();
    }

    private static boolean maximized(Windows windows, long pid) {
        return matchingWindow(windows, pid, windows::IsZoomed);
    }

    private static boolean hasWindowTitle(Windows windows, long pid, String title) {
        var buffer = new char[128];
        return matchingWindow(windows, pid, handle -> {
            int length = windows.GetWindowTextW(handle, buffer, buffer.length);
            return title.equals(new String(buffer, 0, length));
        });
    }

    private static boolean matchingWindow(Windows windows, long pid, java.util.function.Predicate<Pointer> matches) {
        var owner = new IntByReference();
        var found = new java.util.concurrent.atomic.AtomicBoolean();
        windows.EnumWindows((window, data) -> {
            if (windows.GetWindowThreadProcessId(window, owner) != 0 && Integer.toUnsignedLong(owner.getValue()) == pid
                    && matches.test(window)) {
                found.set(true);
                return false;
            }
            return true;
        }, null);
        return found.get();
    }

    private static ProcessHandle fixtureProcess(Path pidFile) throws Exception {
        long pid = Long.parseLong(Files.readString(pidFile));
        return ProcessHandle.current().descendants().filter(process -> process.pid() == pid).findFirst().orElseThrow();
    }

    private static Button button(Scene scene, String id) { return (Button) scene.lookup("#" + id); }

    private static boolean notice(Scene scene, String text) {
        return scene.getRoot().lookupAll(".notification-toast").stream().map(Label.class::cast)
                .anyMatch(label -> label.getText().contains(text));
    }

    private static void await(Callable<Boolean> predicate, String message) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        do {
            if (fx(predicate)) return;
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

    public static final class FixtureGame {
        public static void main(String[] args) throws Exception {
            if (Files.exists(Path.of("fixture.wrapper")) && !Boolean.getBoolean("fixture.child")) {
                var child = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "javaw.exe").toString(),
                        "-Xmx64m", "-Dfixture.child=true", "-Djava.library.path=" + System.getProperty("java.library.path"),
                        "-cp", System.getProperty("java.class.path"),
                        FixtureGame.class.getName()).inheritIO().start();
                System.exit(child.waitFor());
            }
            var window = new java.awt.Frame("SDL_app");
            java.awt.EventQueue.invokeAndWait(() -> {
                window.setSize(400, 250);
                window.setLocation(-1000, -1000);
                window.setVisible(true);
            });
            long pid = ProcessHandle.current().pid();
            System.out.println("fixture-" + pid + " " + Path.of(System.getProperty("java.library.path")).getFileName());
            Files.writeString(Path.of("fixture.pid.tmp"), Long.toString(pid));
            Files.move(Path.of("fixture.pid.tmp"), Path.of("fixture.pid"));
            while (!Files.exists(Path.of("fixture.splash"))) Thread.sleep(100);
            java.awt.EventQueue.invokeAndWait(() -> window.setTitle("FML Test Fixture"));
            Files.createFile(Path.of("fixture.splash-shown"));
            while (!Files.exists(Path.of("fixture.ready"))) Thread.sleep(100);
            java.awt.EventQueue.invokeAndWait(() -> window.setTitle("Minecraft Fixture"));
            while (!Files.exists(Path.of("fixture.end")) && !Files.exists(Path.of("fixture.end." + pid))) Thread.sleep(100);
            java.awt.EventQueue.invokeAndWait(window::dispose);
        }
    }
}
