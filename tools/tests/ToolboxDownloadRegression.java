package io.pclnt.ui;

import com.sun.net.httpserver.HttpServer;
import io.pclnt.LauncherApp;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.layout.BorderPane;
import javafx.stage.Stage;
import javafx.stage.StageStyle;

/** Exercises the custom download card against a local, controllable HTTP server. */
public final class ToolboxDownloadRegression {
    public static void main(String[] args) throws Exception {
        Path work = Files.createTempDirectory(Path.of("target"), "toolbox-download-").toAbsolutePath();
        Path destination = work.resolve("保存 文件");
        System.setProperty("pclnt.dataDir", work.toString());
        check(ToolboxPage.downloadSource("http://localhost/%E6%B5%8B%E8%AF%95+sample.zip?x=1").name().equals("测试+sample.zip"),
                "Encoded URL name or literal plus was lost");
        check(ToolboxPage.downloadSource("http://localhost/original%2Fname.zip").name().equals("original/name.zip"),
                "Encoded separator was mistaken for part of the URL path hierarchy");
        if (WindowsMemory.supported()) {
            check(ToolboxPage.downloadSource("\\\\test-host\\share\\Game File.zip").name().equals("Game File.zip"), "UNC source rejected");
            check(ToolboxPage.downloadSource("\\\\?\\C:\\secret.txt") == null, "Device path accepted as a share");
        }
        var firstStarted = new CountDownLatch(1);
        var releaseFirst = new CountDownLatch(1);
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            server.setExecutor(workers);
            server.createContext("/", exchange -> {
                try (exchange) {
                    if (exchange.getRequestURI().getPath().equals("/slow.bin")) {
                        exchange.sendResponseHeaders(200, 1_000_000);
                        exchange.getResponseBody().write(new byte[4096]);
                        exchange.getResponseBody().flush();
                        firstStarted.countDown();
                        releaseFirst.await(12, TimeUnit.SECONDS);
                        return;
                    }
                    byte[] payload = "second download".getBytes(java.nio.charset.StandardCharsets.UTF_8);
                    exchange.sendResponseHeaders(exchange.getRequestURI().getPath().equals("/denied.bin") ? 403 : 200,
                            payload.length);
                    exchange.getResponseBody().write(payload);
                } catch (IOException ignored) {
                    // The canceled fixture may disconnect before the server closes its response.
                } catch (InterruptedException error) {
                    Thread.currentThread().interrupt();
                }
            });
            server.start();
            try {
                exercise("http://127.0.0.1:" + server.getAddress().getPort(), destination, firstStarted);
            } finally {
                releaseFirst.countDown();
                server.stop(0);
            }
        }
    }

    private static void exercise(String base, Path destination, CountDownLatch firstStarted) throws Exception {
        Platform.startup(() -> Platform.setImplicitExit(false));
        try {
            var owner = fx(() -> {
                var frame = new BorderPane();
                frame.setId("frame");
                frame.getStyleClass().add("launcher");
                var appearance = new AppearanceOptions();
                var tasks = new TaskMonitor(appearance);
                var toolbox = new ToolboxPage(appearance, new Notifications(frame, new Button()), frame, tasks,
                        () -> frame.setCenter(tasks.view()), () -> "", () -> {});
                frame.setCenter(toolbox.view());
                var scene = new Scene(frame, 900, 550);
                scene.getStylesheets().add(LauncherApp.class.getResource("/io/pclnt/ui/launcher.css").toExternalForm());
                var window = new Stage(StageStyle.TRANSPARENT);
                window.setOpacity(0);
                window.setScene(scene);
                window.show();
                return frame;
            });
            fx(() -> {
                var address = field(owner, "下载地址");
                var name = field(owner, "文件名");
                field(owner, "保存到").setText(destination.toString());
                check(!button(owner, "打开文件夹").isDisabled() && !Files.exists(destination), "New folder cannot be opened");
                address.setText(base + "/slow.bin");
                var start = button(owner, "开始下载");
                check(name.getText().equals("slow.bin") && !start.isDisabled(), "First file name not populated");
                start.fire();
                check(address.getText().isEmpty() && name.getText().isEmpty(), "Submitted fields were not cleared");
                address.setText(base + "/slow.bin");
                check(start.isDisabled(), "Duplicate active download accepted");
                address.setText(base + "/%E6%B5%8B%E8%AF%95+%20file.bin?token=fixture");
                check(name.getText().equals("测试+ file.bin") && !start.isDisabled(), "Independent download was blocked");
                start.fire();
                return null;
            });
            check(firstStarted.await(8, TimeUnit.SECONDS), "Slow download never received a response");
            Path finished = destination.resolve("测试+ file.bin");
            await(() -> Files.isRegularFile(finished), "Second download was queued behind first");
            check(Files.readString(finished).equals("second download"), "Wrong contents written to destination");
            fx(() -> {
                field(owner, "下载地址").setText(base + "/%E6%B5%8B%E8%AF%95+%20file.bin");
                check(button(owner, "开始下载").isDisabled(), "Existing file may be overwritten");
                field(owner, "下载地址").setText(base + "/denied.bin");
                button(owner, "开始下载").fire();
                return null;
            });
            await(() -> {
                var dialog = owner.lookup("#pcl-dialog-overlay");
                if (dialog == null || dialog.lookupAll(".pcl-dialog-caption").stream().map(Label.class::cast)
                        .noneMatch(label -> label.getText().contains("HTTP 403"))) return false;
                var dismiss = (Button) dialog.lookup(".pcl-dialog-button");
                if (dismiss == null) return false;
                dismiss.fire();
                return true;
            }, "HTTP failure was not shown in the launcher dialog");
            await(() -> owner.lookup("#pcl-dialog-overlay") == null, "Failure dialog did not close");
            fx(() -> {
                button(owner, "任务管理").fire();
                return null;
            });
            await(() -> {
                var cancel = owner.lookupAll(".button").stream().map(Button.class::cast)
                        .filter(control -> "取消任务".equals(control.getAccessibleText()) && control.isVisible() && !control.isDisabled())
                        .findFirst();
                cancel.ifPresent(Button::fire);
                return cancel.isPresent();
            }, "Cancellable job was missing from Task Manager");
            await(() -> owner.lookupAll(".notification-toast").stream().map(Label.class::cast)
                    .anyMatch(label -> label.getText().contains("slow.bin 已取消")), "Cancellation was not reported");
            try (var files = Files.list(destination)) {
                check(files.toList().equals(java.util.List.of(finished)), "Cancel left a partial file or an unwanted target");
            }
            fx(() -> { owner.getScene().getWindow().hide(); return null; });
            System.out.println("Custom download URL/UNC parsing, independent transfers, duplicate guard, and cancellation passed");
        } finally {
            Platform.exit();
        }
    }

    private static Button button(BorderPane owner, String text) {
        return owner.lookupAll(".button").stream().map(Button.class::cast)
                .filter(button -> text.equals(button.getText())).findFirst().orElseThrow();
    }

    private static TextField field(BorderPane owner, String text) {
        return owner.lookupAll(".text-field").stream().map(TextField.class::cast)
                .filter(field -> text.equals(field.getAccessibleText())).findFirst().orElseThrow();
    }

    private static void await(Callable<Boolean> condition, String message) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        do {
            if (fx(condition)) return;
            Thread.sleep(80);
        } while (System.nanoTime() < deadline);
        throw new AssertionError(message);
    }

    private static <T> T fx(Callable<T> call) throws Exception {
        var task = new FutureTask<>(call);
        Platform.runLater(task);
        return task.get(10, TimeUnit.SECONDS);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
