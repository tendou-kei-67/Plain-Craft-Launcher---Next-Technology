package io.pclnt.ui;

import io.pclnt.LauncherApp;
import io.pclnt.minecraft.InstanceServers;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPOutputStream;
import javafx.application.Platform;
import javafx.fxml.FXMLLoader;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.control.ToggleButton;
import javafx.scene.image.Image;
import javafx.scene.text.Text;
import javafx.stage.Stage;
import javafx.stage.StageStyle;

public final class InstanceExtraResourcesUiRegression {
    public static void main(String[] args) throws Exception {
        var data = Files.createTempDirectory(Path.of("target"), "instance-extra-ui-").toAbsolutePath();
        System.setProperty("pclnt.dataDir", data.toString());
        var game = data.resolve(".minecraft");
        var instance = Files.createDirectories(game.resolve("versions/Fixture"));
        Files.writeString(instance.resolve("Fixture.json"), """
                {"id":"1.21.1","mainClass":"fixture.Game","type":"release","libraries":[]}
                """);
        Files.createFile(instance.resolve("Fixture.jar"));
        Files.writeString(data.resolve("appearance.properties"), "LaunchFolderSelect=" + game.toString().replace('\\', '/') + "\n");
        Platform.startup(() -> Platform.setImplicitExit(false));
        try (var server = new ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"))) {
            Thread.startVirtualThread(() -> mockStatus(server));
            var address = "127.0.0.1:" + server.getLocalPort();
            var scene = fx(() -> {
                var loader = new FXMLLoader(LauncherApp.class.getResource("/io/pclnt/ui/launcher.fxml"));
                var view = new Scene(loader.load(), 900, 550);
                view.getStylesheets().add(LauncherApp.class.getResource("/io/pclnt/ui/launcher.css").toExternalForm());
                var stage = new Stage(StageStyle.TRANSPARENT);
                stage.setOpacity(0);
                stage.setScene(view);
                stage.getIcons().add(new Image(LauncherApp.class.getResourceAsStream("/io/pclnt/ui/pcl-icon-32.png")));
                ((LauncherController) loader.getController()).showWindow(stage, new LauncherApp().getHostServices());
                ((Button) view.lookup("#versionSettingsButton")).fire();
                return view;
            });
            await(() -> tab(scene, "投影原理图") != null && tab(scene, "服务器") != null, "New resource tabs");
            fx(() -> { tab(scene, "投影原理图").fire(); return null; });
            await(() -> label(scene, "该实例不可用投影原理图"), "Missing schematic folder state");

            fx(() -> { tab(scene, "服务器").fire(); return null; });
            await(() -> label(scene, "暂时没有服务器"), "Empty server state", scene);
            fx(() -> { Platform.runLater(button(scene, "添加新服务器")::fire); return null; });
            answer(scene, "请输入新的服务器名称：", "Loopback Server");
            answer(scene, "请输入新的服务器地址：", address);
            await(() -> label(scene, "Loopback Server"), "Saved server card");
            await(() -> label(scene, "7 / 20"), "Player count from local ping");
            fx(() -> {
                var root = scene.getRoot();
                var quick = root.lookup(".instance-server-quick-actions");
                var serverCard = root.lookup(".instance-server-card");
                var refresh = button(scene, "刷新所有服务器");
                InstanceManagementUiRegression.near(refresh.getLayoutBounds().getHeight(), 35, "Quick action height");
                InstanceManagementUiRegression.near(refresh.localToScene(0, 0).getX() - quick.localToScene(0, 0).getX(), 25,
                        "Server quick action inset");
                InstanceManagementUiRegression.near(serverCard.getLayoutBounds().getHeight(), 44, "Server card height");
                InstanceManagementUiRegression.near(root.lookup(".instance-server-name").localToScene(0, 0).getX()
                        - serverCard.localToScene(0, 0).getX(), 47, "Server icon and title offset");
                return null;
            });
            await(() -> scene.getRoot().lookupAll(".instance-server-motd").stream()
                    .map(javafx.scene.text.TextFlow.class::cast).flatMap(node -> node.getChildren().stream()).anyMatch(node ->
                            node instanceof Text text && text.getText().contains("Local Fixture MOTD")), "Color MOTD");
            check(InstanceServers.read(instance).servers().getFirst().address().equals(address), "Server addition was not saved in this instance");
            fx(() -> {
                var menu = scene.getRoot().lookupAll(".pcl-action-icon").stream().filter(Button.class::isInstance).map(Button.class::cast)
                        .filter(control -> "服务器操作".equals(control.getAccessibleText())).findFirst().orElseThrow().getContextMenu();
                check(menu.getItems().stream().anyMatch(item -> "复制地址".equals(item.getText())), "Copy server address is unavailable");
                var edit = menu.getItems().stream().filter(item -> "编辑".equals(item.getText())).findFirst().orElseThrow();
                Platform.runLater(edit::fire);
                return null;
            });
            answer(scene, "请输入新的服务器名称：", "Renamed Loopback");
            answer(scene, "请输入新的服务器地址：", address);
            await(() -> label(scene, "Renamed Loopback"), "Server edit");
            fx(() -> {
                var menu = scene.getRoot().lookupAll(".pcl-action-icon").stream().filter(Button.class::isInstance).map(Button.class::cast)
                        .filter(control -> "服务器操作".equals(control.getAccessibleText())).findFirst().orElseThrow().getContextMenu();
                var remove = menu.getItems().stream().filter(item -> "移除".equals(item.getText())).findFirst().orElseThrow();
                Platform.runLater(remove::fire);
                return null;
            });
            await(() -> label(scene, "移除服务器确认"), "Remove confirmation");
            fx(() -> { button(scene, "取消").fire(); return null; });
            await(() -> scene.lookup("#pcl-dialog-overlay") == null, "Cancel removal");
            check(InstanceServers.read(instance).servers().size() == 1, "Cancelling removed a server entry");

            var folder = Files.createDirectories(instance.resolve("schematics/Structures"));
            try (var bytes = new DataOutputStream(new GZIPOutputStream(Files.newOutputStream(folder.resolve("fixture.nbt"))))) {
                bytes.writeByte(10); bytes.writeUTF("");
                bytes.writeByte(9); bytes.writeUTF("size"); bytes.writeByte(3); bytes.writeInt(3);
                bytes.writeInt(4); bytes.writeInt(5); bytes.writeInt(6); bytes.writeByte(0);
            }
            fx(() -> { tab(scene, "投影原理图").fire(); return null; });
            await(() -> label(scene, "Structures"), "Schematic folder row");
            fx(() -> {
                scene.getRoot().lookupAll(".help-search").stream().map(TextField.class::cast).findFirst().orElseThrow()
                        .setText("fixture.nbt");
                return null;
            });
            await(() -> label(scene, "fixture.nbt"), "Recursive schematic search");
            fx(() -> {
                scene.getRoot().lookupAll(".pcl-action-icon").stream().filter(Button.class::isInstance).map(Button.class::cast)
                        .filter(control -> "详情 fixture.nbt".equals(control.getAccessibleText())).findFirst().orElseThrow().fire();
                return null;
            });
            await(() -> scene.getRoot().lookupAll(".pcl-dialog-caption").stream().map(Label.class::cast)
                    .anyMatch(caption -> caption.getText().contains("4 × 5 × 6")), "Schematic NBT details");
            fx(() -> { button(scene, "返回").fire(); return null; });
            await(() -> scene.lookup("#pcl-dialog-overlay") == null, "Schematic details close");
            fx(() -> { scene.getWindow().hide(); return null; });
        } finally {
            Platform.exit();
        }
        System.out.println("Real instance sidebar, schematic search/details and server add/edit/ping/remove confirmation passed");
    }

    private static void mockStatus(ServerSocket server) {
        while (!server.isClosed()) {
            try (var socket = server.accept()) {
                socket.setSoTimeout(3000);
                var input = socket.getInputStream();
                input.skipNBytes(varint(input));
                input.skipNBytes(varint(input));
                byte[] json = """
                        {"version":{"name":"Fixture","protocol":767},"players":{"online":7,"max":20},
                         "description":{"text":"Local Fixture MOTD","color":"green"}}
                        """.getBytes(StandardCharsets.UTF_8);
                var packet = new ByteArrayOutputStream();
                packet.write(0);
                varint(packet, json.length);
                packet.write(json);
                var output = socket.getOutputStream();
                varint(output, packet.size());
                packet.writeTo(output);
                output.flush();
                byte[] ping = input.readNBytes(varint(input));
                varint(output, ping.length);
                output.write(ping);
                output.flush();
            } catch (IOException ignored) {
                // Page changes may close an outstanding request before a response is read.
            }
        }
    }

    private static int varint(InputStream input) throws IOException {
        int value = 0;
        for (int i = 0; i < 5; i++) {
            int read = input.read();
            if (read < 0) throw new IOException("EOF");
            value |= (read & 127) << (7 * i);
            if ((read & 128) == 0) return value;
        }
        throw new IOException("Invalid fixture packet");
    }

    private static void varint(OutputStream output, int value) throws IOException {
        while (value > 127) {
            output.write((value & 127) | 128);
            value >>>= 7;
        }
        output.write(value);
    }

    private static void answer(Scene scene, String prompt, String value) throws Exception {
        await(() -> label(scene, prompt), prompt);
        fx(() -> {
            var field = (TextField) scene.lookup("#pcl-dialog-overlay .text-field");
            field.setText(value);
            button(scene, "确定").fire();
            return null;
        });
    }

    private static ToggleButton tab(Scene scene, String title) {
        return scene.getRoot().lookupAll(".pcl-side-button").stream().filter(ToggleButton.class::isInstance)
                .map(ToggleButton.class::cast).filter(control -> title.equals(control.getText())).findFirst().orElse(null);
    }

    private static Button button(Scene scene, String title) {
        return scene.getRoot().lookupAll(".button").stream().filter(Button.class::isInstance)
                .map(Button.class::cast).filter(control -> title.equals(control.getText())).findFirst().orElseThrow();
    }

    private static boolean label(Scene scene, String title) {
        return scene.getRoot().lookupAll(".label").stream().map(Label.class::cast).anyMatch(label -> title.equals(label.getText()));
    }

    private static void await(Callable<Boolean> condition, String name) throws Exception {
        await(condition, name, null);
    }

    private static void await(Callable<Boolean> condition, String name, Scene scene) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        do {
            if (fx(condition)) return;
            Thread.sleep(50);
        } while (System.nanoTime() < deadline);
        var labels = scene == null ? List.<String>of() : fx(() -> scene.getRoot().lookupAll(".label").stream()
                .map(Label.class::cast).map(Label::getText).toList());
        throw new AssertionError("Timed out: " + name + " " + labels);
    }

    private static <T> T fx(Callable<T> action) throws Exception {
        var task = new FutureTask<>(action);
        Platform.runLater(task);
        return task.get(10, TimeUnit.SECONDS);
    }

    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
}
