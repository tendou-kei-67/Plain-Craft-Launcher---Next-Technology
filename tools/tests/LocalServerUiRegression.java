package io.pclnt.ui;

import io.pclnt.minecraft.LocalServers;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import java.util.zip.ZipEntry;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javafx.application.Platform;
import javafx.fxml.FXMLLoader;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ToggleButton;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.VBox;

public class LocalServerUiRegression {
    // A real subprocess without opening ports or touching a Minecraft world.
    public static class TestCore {
        public static void main(String[] args) throws Exception {
            if (args.length != 0) throw new AssertionError("unexpected server arguments");
            Files.writeString(Path.of("started"), "ok");
            if (Files.exists(Path.of("exit-now"))) System.exit(2);
            String command = new java.io.BufferedReader(new java.io.InputStreamReader(System.in)).readLine();
            if (!"stop".equals(command)) throw new AssertionError(command);
            Files.writeString(Path.of("stopped"), command);
        }
    }

    private static void writeCore(Path path) throws Exception {
        var manifest = new Manifest();
        manifest.getMainAttributes().putValue("Manifest-Version", "1.0");
        manifest.getMainAttributes().putValue("Main-Class", TestCore.class.getName());
        manifest.getMainAttributes().putValue("Implementation-Title", "Paper");
        String name = TestCore.class.getName().replace('.', '/') + ".class";
        try (var out = new JarOutputStream(Files.newOutputStream(path), manifest);
             var in = TestCore.class.getResourceAsStream("/" + name)) {
            out.putNextEntry(new ZipEntry(name));
            in.transferTo(out);
        }
    }

    private static void waitForState(BorderPane frame, Path marker, boolean running) throws Exception {
        for (int i = 0; i < 150; i++) {
            if (Files.exists(marker) && fx(() -> {
                frame.applyCss();
                frame.layout();
                var start = frame.lookup("#startServer");
                var stop = frame.lookup("#stopServer");
                var status = (Label)frame.lookup("#serverstatus");
                if (start.isVisible() == running || stop.isVisible() != running || start.isManaged() == running
                        || stop.isManaged() != running || (running ? stop : start).isDisabled()) return false;
                if (status.getTextFill().equals(javafx.scene.paint.Color.web("#00bbff")) != running
                        || status.getFont().getStyle().toLowerCase().contains("bold") != running)
                    throw new AssertionError(status.getTextFill() + " " + status.getFont());
                return status.getText().equals(running ? "状态：运行中" : "状态：未开启");
            })) return;
            Thread.sleep(40);
        }
        throw new AssertionError("server state " + running + " marker " + Files.exists(marker));
    }

    private static <T> T fx(java.util.concurrent.Callable<T> work) throws Exception {
        var task = new FutureTask<>(work);
        Platform.runLater(task);
        return task.get(8, TimeUnit.SECONDS);
    }

    private static void launch(BorderPane frame) throws Exception {
        fx(() -> {
            var start = (Button)frame.lookup("#startServer");
            start.fire();
            start.fire();
            if (!start.isDisabled()) throw new AssertionError("launch must block duplicate clicks");
            return null;
        });
    }

    private static void waitForRows(BorderPane frame, int count) throws Exception {
        for (int i = 0; i < 100; i++) {
            if (fx(() -> {
                frame.applyCss();
                frame.layout();
                var button = frame.lookup("#importServer");
                return button != null && !button.isDisabled() && frame.lookupAll(".server-row").size() == count;
            })) return;
            Thread.sleep(40);
        }
        throw new AssertionError("server count " + count);
    }

    public static void main(String[] args) throws Exception {
        var data = Files.createTempDirectory(Path.of("target"), "servers-ui-").toAbsolutePath();
        System.setProperty("pclnt.dataDir", data.toString());
        var directory = Files.createDirectory(data.resolve("生存服务器"));
        writeCore(directory.resolve("Paper 本地测试.jar"));
        Files.writeString(directory.resolve("server.properties"), "server-port=25565\nmotd=我的生存服务器\n");
        var selected = new AtomicReference<LocalServers.Server>();
        Platform.startup(() -> Platform.setImplicitExit(false));
        try {
            var frame = fx(() -> {
                BorderPane preview = FXMLLoader.load(LauncherController.class.getResource("server.fxml"));
                if (preview.lookupAll(".server-row").size() != 1) throw new AssertionError("design preview");
                var root = new BorderPane();
                root.setId("frame");
                root.getStyleClass().add("launcher");
                root.setStyle("-blue: #00bbff;");
                var page = new LocalServerPage(data, new Notifications(root, new Button()), selected::set);
                root.setUserData(page);
                root.setCenter(page.view());
                var scene = new Scene(root, 864, 466);
                scene.getStylesheets().add(LauncherController.class.getResource("launcher.css").toString());
                return root;
            });
            waitForRows(frame, 0);
            fx(() -> {
                if (!frame.lookup("#empty").isVisible()) throw new AssertionError("empty state");
                ((LocalServerPage)frame.getUserData()).load(directory);
                return null;
            });
            waitForRows(frame, 1);
            launch(frame);
            waitForState(frame, directory.resolve("started"), true);
            fx(() -> {
                ((Button)frame.lookup("#stopServer")).fire();
                return null;
            });
            waitForState(frame, directory.resolve("stopped"), false);
            Files.delete(directory.resolve("started"));
            Files.createFile(directory.resolve("exit-now"));
            launch(frame);
            waitForState(frame, directory.resolve("started"), false);
            Files.move(directory.resolve("Paper 本地测试.jar"), directory.resolve("core.backup"));
            launch(frame);
            waitForState(frame, directory.resolve("core.backup"), false);
            if (fx(() -> ((LocalServerPage)frame.getUserData()).active())) throw new AssertionError("stale process");
            if (selected.get() != null) throw new AssertionError("action opened detail");
            fx(() -> {
                var row = (Button)frame.lookup(".server-row");
                if (frame.lookup("#empty").isVisible() || row.getHeight() != 64 ||
                        !"Paper".equals(((Label)row.lookup("#type")).getText())) throw new AssertionError(row);
                row.fire();
                if (!selected.get().name().equals("生存服务器")) throw new AssertionError("selection");
                BorderPane detail = FXMLLoader.load(LauncherController.class.getResource("server-detail.fxml"));
                if (!"serverDetail".equals(detail.getId())) throw new AssertionError();
                var sidebar = (VBox)frame.lookup("#serverSidebar");
                ((ToggleButton)sidebar.getChildren().get(1).lookup(".toggle-button")).fire();
                return null;
            });
            Thread.sleep(650);
            fx(() -> {
                if (frame.lookup("#serverSettings") == null) throw new AssertionError("settings");
                ((ToggleButton)frame.lookup("#serverSidebar").lookup(".toggle-button")).fire();
                return null;
            });
            waitForRows(frame, 1);
            System.out.println("Local server preview, import, start, stop, failure, exit, selection and settings OK");
        } finally {
            Platform.exit();
        }
    }
}
