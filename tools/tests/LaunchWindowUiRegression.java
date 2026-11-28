package io.pclnt.ui;

import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.ptr.IntByReference;
import com.sun.jna.win32.StdCallLibrary;
import io.pclnt.LauncherApp;
import io.pclnt.minecraft.PlayerProfile;
import java.nio.file.Files;
import java.nio.file.Path;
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

/** Verifies actual window gating and that cancellation and close stop the child JVM. */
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
                + root.toString().replace('\\', '/') + "\n");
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
                    var icon = ((javafx.scene.layout.StackPane) disc).getChildren().getLast();
                    check(icon.getLayoutBounds().getWidth() == 16 && icon.getLayoutBounds().getHeight() == 16,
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
            fx(() -> { stage.hide(); return null; });
            System.out.println("Launch cancellation, real window gating, native maximize, floating button geometry and process closure passed");
        } finally {
            Platform.exit();
        }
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
        return ProcessHandle.current().children().filter(process -> process.pid() == pid).findFirst().orElseThrow();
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
            var window = new java.awt.Frame("SDL_app");
            java.awt.EventQueue.invokeAndWait(() -> {
                window.setSize(400, 250);
                window.setLocation(-1000, -1000);
                window.setVisible(true);
            });
            Files.writeString(Path.of("fixture.pid.tmp"), Long.toString(ProcessHandle.current().pid()));
            Files.move(Path.of("fixture.pid.tmp"), Path.of("fixture.pid"));
            while (!Files.exists(Path.of("fixture.splash"))) Thread.sleep(100);
            java.awt.EventQueue.invokeAndWait(() -> window.setTitle("FML Test Fixture"));
            Files.createFile(Path.of("fixture.splash-shown"));
            while (!Files.exists(Path.of("fixture.ready"))) Thread.sleep(100);
            java.awt.EventQueue.invokeAndWait(() -> window.setTitle("Minecraft Fixture"));
        }
    }
}
