package io.pclnt.ui;

import io.pclnt.minecraft.BedrockEdition;
import java.nio.file.*;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.stream.Stream;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.scene.*;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.stage.Stage;
import javafx.util.Duration;

/** Tests Store handoff and automatic registration refresh in an isolated JavaFX window. */
public final class BedrockUiRegression {
    static Stage stage;
    static BedrockDownloadPage page;
    static BedrockSession session;
    static StackPane root;
    static final BedrockEdition.Installation GAME = new BedrockEdition.Installation("1.26.6501.0",
            "Microsoft.MinecraftUWP_8wekyb3d8bbwe!Game", "O:", "游戏");
    static volatile boolean installed, fail, direct, probeFailure;
    static final AtomicInteger launches = new AtomicInteger(), stores = new AtomicInteger(), requests = new AtomicInteger();
    static final AtomicInteger detects = new AtomicInteger();
    static final java.util.concurrent.CountDownLatch releaseFirstInstall = new java.util.concurrent.CountDownLatch(1);

    static void check(boolean value, String message) { if (!value) throw new AssertionError(message); }
    static Stream<Node> nodes(Node node) {
        return node instanceof Parent parent ? Stream.concat(Stream.of(node), parent.getChildrenUnmodifiable().stream()
                .flatMap(BedrockUiRegression::nodes)) : Stream.of(node);
    }
    static Button button(String text) {
        return nodes(page.view()).filter(Button.class::isInstance).map(Button.class::cast)
                .filter(value -> value.getText().equals(text)).findFirst().orElseThrow();
    }
    static boolean text(String value) {
        return nodes(root).filter(Labeled.class::isInstance).map(Labeled.class::cast)
                .anyMatch(label -> label.getText().contains(value));
    }
    static void later(int ms, Runnable action) {
        var wait = new PauseTransition(Duration.millis(ms));
        wait.setOnFinished(event -> {
            try { action.run(); } catch (Throwable failure) { failure.printStackTrace(); System.exit(1); }
        });
        wait.play();
    }
    static void await(BooleanSupplier condition, Runnable next) { await(condition, next, System.nanoTime() + 8_000_000_000L); }
    static void await(BooleanSupplier condition, Runnable next, long deadline) {
        if (condition.getAsBoolean()) { next.run(); return; }
        check(System.nanoTime() < deadline, "Timed out waiting for UI");
        later(50, () -> await(condition, next, deadline));
    }
    public static void main(String[] args) throws Exception {
        System.setProperty("pclnt.dataDir", Files.createTempDirectory(Path.of("target"), "bedrock-ui-regression-").toAbsolutePath().toString());
        Platform.startup(() -> later(10, BedrockUiRegression::start));
    }
    static void start() {
        stage = new Stage();
        stage.setOpacity(0);
        root = new StackPane();
        var frame = new BorderPane();
        frame.setId("frame");
        frame.getStyleClass().add("launcher");
        var notifications = new Notifications(frame, new Button());
        var monitor = new TaskMonitor(new AppearanceOptions());
        session = new BedrockSession(notifications, monitor, new BedrockSession.Backend() {
            @Override public boolean supported() { return true; }
            @Override public Optional<BedrockEdition.Installation> detect() throws Exception {
                if (detects.incrementAndGet() > 1) Thread.sleep(300);
                if (probeFailure) {
                    probeFailure = false;
                    throw new java.io.IOException("安装包状态暂时不可用");
                }
                return installed ? Optional.of(GAME) : Optional.empty();
            }
            @Override public Optional<BedrockEdition.Installation> install() throws Exception {
                if (requests.incrementAndGet() == 1) check(releaseFirstInstall.await(5, java.util.concurrent.TimeUnit.SECONDS), "No install release");
                if (fail) throw new java.io.IOException("商店不可用");
                if (direct) { installed = true; return Optional.of(GAME); }
                return Optional.empty();
            }
            @Override public void launch(BedrockEdition.Installation game) { check(game.equals(GAME), "Wrong game"); launches.incrementAndGet(); }
            @Override public void openStore() { stores.incrementAndGet(); }
        });
        session.watch(stage);
        page = new BedrockDownloadPage(null, session);
        var downloadPage = page;
        frame.setCenter(page.view());
        root.getChildren().add(frame);
        var scene = new Scene(root, 864, 520);
        scene.getStylesheets().add(BedrockUiRegression.class.getResource("launcher.css").toExternalForm());
        stage.setScene(scene);
        stage.show();
        await(() -> text("尚未安装。") && !button("安装游戏").isDisabled(), () -> {
            check(button("启动游戏").isDisabled(), "Missing game can launch");
            button("安装游戏").fire();
            page = new BedrockDownloadPage(null, session);
            frame.setCenter(page.view());
            frame.applyCss();
            frame.layout();
            check(button("安装游戏").isDisabled(), "Version picker did not share the active install");
            frame.setCenter(new Region());
            probeFailure = true;
            releaseFirstInstall.countDown();
            await(() -> session.status.get().contains("请在 Microsoft Store 中完成安装"), () -> {
                check(!session.installed.get(), "Store handoff reported installation success");
                await(() -> !probeFailure, () -> {
                    installed = true;
                    await(() -> session.installed.get(), () -> {
                        check(session.address.get().equals("O: 游戏"), "Directory drive/label");
                        frame.setCenter(downloadPage.view());
                        page = downloadPage;
                        check(!button("安装游戏").isVisible(), "Installed game still offers install");
                        button("启动游戏").fire();
                        await(() -> launches.get() == 1 && !button("刷新").isDisabled(), BedrockUiRegression::failureAndRetry);
                    });
                });
            });
        });
    }
    static void failureAndRetry() {
        installed = false;
        button("刷新").fire();
        await(() -> text("尚未安装。") && !button("安装游戏").isDisabled(), () -> {
            fail = true;
            button("安装游戏").fire();
            await(() -> text("商店不可用") && !button("安装游戏").isDisabled(), () -> {
                check(button("启动游戏").isDisabled(), "Failure enabled launch");
                button("打开 Microsoft Store").fire();
                await(() -> stores.get() == 1 && text("请在 Microsoft Store 中完成安装") && !button("安装游戏").isDisabled(), () -> {
                    fail = false; direct = true;
                    button("安装游戏").fire();
                    await(() -> text("已安装 ·") && !button("启动游戏").isDisabled(), () -> {
                        check(requests.get() == 3, "Missing or duplicate install request");
                        System.out.println("PASS: shared Bedrock install, background retry while off-page, launch, Store handoff and direct install");
                        stage.close(); Platform.exit();
                    });
                });
            });
        });
    }
}
