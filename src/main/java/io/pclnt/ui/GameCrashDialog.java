package io.pclnt.ui;

import io.pclnt.minecraft.GameCrashReport;
import java.awt.Desktop;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Map;
import javafx.concurrent.Task;
import javafx.scene.Node;
import javafx.scene.control.ButtonType;
import javafx.stage.FileChooser;
import javafx.stage.Stage;

final class GameCrashDialog {
    private static final ButtonType VIEW = new ButtonType("查看输出");
    private static final ButtonType EXPORT = new ButtonType("导出错误报告");
    private static final DateTimeFormatter REPORT_TIME = DateTimeFormatter.ofPattern("yyyy-M-d_HH.mm.ss");

    private GameCrashDialog() {}

    static void show(Node owner, GameCrashReport report, Notifications notifications) {
        var stage = (Stage) owner.getScene().getWindow();
        if (!stage.isShowing()) {
            stage.show();
            javafx.application.Platform.setImplicitExit(true);
        }
        stage.setIconified(false);
        stage.toFront();
        stage.requestFocus();
        boolean hasOutput = report.output().isPresent();
        var actions = hasOutput ? Map.<ButtonType, Runnable>of(VIEW,
                () -> view(report.output().orElseThrow(), notifications)) : Map.<ButtonType, Runnable>of();
        var buttons = hasOutput ? new ButtonType[]{ButtonType.OK, VIEW, EXPORT} : new ButtonType[]{ButtonType.OK, EXPORT};
        PclDialogs.openMessage(owner, "Minecraft 出现错误", report.message(), actions, reply -> {
            if (reply == EXPORT) export(stage, report, notifications);
        }, buttons);
    }

    private static void view(String output, Notifications notifications) {
        var task = new Task<Void>() {
            @Override protected Void call() throws IOException {
                Path file = Files.createTempFile("Minecraft-", ".txt");
                file.toFile().deleteOnExit();
                Files.writeString(file, output);
                if (com.sun.jna.Platform.isWindows()) {
                    Path editor = Path.of(System.getenv().getOrDefault("SystemRoot", "C:\\Windows"), "System32", "notepad.exe");
                    new ProcessBuilder(editor.toString(), file.toString()).start();
                } else if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.OPEN)) {
                    Desktop.getDesktop().open(file.toFile());
                } else {
                    new ProcessBuilder(com.sun.jna.Platform.isMac() ? "/usr/bin/open" : "xdg-open", file.toString()).start();
                }
                return null;
            }
        };
        task.setOnFailed(event -> notifications.post("无法查看输出：" + VanillaDownloadPage.message(task.getException()),
                Notifications.Kind.ERROR));
        Thread.startVirtualThread(task);
    }

    private static void export(Stage owner, GameCrashReport report, Notifications notifications) {
        var chooser = new FileChooser();
        chooser.setTitle("选择保存位置");
        chooser.setInitialFileName("错误报告-" + LocalDateTime.now().format(REPORT_TIME) + ".zip");
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("Minecraft 错误报告", "*.zip"));
        var destination = chooser.showSaveDialog(owner);
        if (destination == null) return;
        var task = new Task<Void>() {
            @Override protected Void call() throws IOException {
                report.export(destination.toPath());
                return null;
            }
        };
        task.setOnSucceeded(event -> {
            notifications.post("错误报告已导出！", Notifications.Kind.SUCCESS);
            Thread.startVirtualThread(() -> {
                try {
                    FileManager.reveal(destination.toPath());
                } catch (IOException failure) {
                    System.getLogger(GameCrashDialog.class.getName())
                            .log(System.Logger.Level.WARNING, "无法定位已导出的 Minecraft 错误报告", failure);
                }
            });
        });
        task.setOnFailed(event -> notifications.post("导出错误报告失败：" + VanillaDownloadPage.message(task.getException()),
                Notifications.Kind.ERROR));
        Thread.startVirtualThread(task);
    }
}
