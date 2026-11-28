package io.pclnt.ui;

import io.pclnt.minecraft.BedrockEdition;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.function.Consumer;
import javafx.animation.PauseTransition;
import javafx.beans.property.ReadOnlyBooleanWrapper;
import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.concurrent.Task;
import javafx.stage.Stage;
import javafx.util.Duration;

/** Installation and launch state shared by the download page and the instance picker. */
final class BedrockSession {
    static final String GAME = "Minecraft for Windows";
    private static final String WAITING = "请在 Microsoft Store 中完成安装，完成后将自动刷新。";
    final ReadOnlyBooleanWrapper busy = new ReadOnlyBooleanWrapper();
    final ReadOnlyBooleanWrapper known = new ReadOnlyBooleanWrapper();
    final ReadOnlyBooleanWrapper installed = new ReadOnlyBooleanWrapper();
    final ReadOnlyStringWrapper status = new ReadOnlyStringWrapper("正在检测已安装版本……");
    final ReadOnlyStringWrapper address;
    private final Notifications notifications;
    private final TaskMonitor tasks;
    private final Backend backend;
    private final PauseTransition poll = new PauseTransition();
    private boolean showing;
    private boolean probing;
    private boolean waitingForStore;
    private int polls;
    private long revision;

    interface Backend {
        default boolean supported() { return BedrockEdition.supported(); }
        default Optional<BedrockEdition.Installation> detect() throws Exception { return BedrockEdition.detect(); }
        default Optional<BedrockEdition.Installation> install() throws Exception { return BedrockEdition.install(); }
        default void launch(BedrockEdition.Installation game) throws Exception { BedrockEdition.launch(game); }
        default void openStore() throws Exception { BedrockEdition.openStore(); }
    }

    BedrockSession(Notifications notifications, TaskMonitor tasks) {
        this(notifications, tasks, new Backend() {});
    }

    BedrockSession(Notifications notifications, TaskMonitor tasks, Backend backend) {
        this.notifications = notifications;
        this.tasks = tasks;
        this.backend = backend;
        address = new ReadOnlyStringWrapper(supported() ? "正在检测……" : "此系统不支持");
        poll.setOnFinished(event -> probe());
    }

    boolean supported() { return backend.supported(); }

    void watch(Stage stage) {
        showing = stage.isShowing();
        stage.showingProperty().addListener((observable, old, visible) -> {
            showing = visible;
            if (showing) schedulePoll();
            else poll.stop();
        });
    }

    void refresh() {
        if (busy.get()) return;
        status.set("正在检测已安装版本……");
        run(backend::detect, this::display, null);
    }

    void probe() {
        if (!supported() || busy.get() || probing) return;
        probing = true;
        poll.stop();
        long observedRevision = revision;
        var task = new Task<Optional<BedrockEdition.Installation>>() {
            @Override protected Optional<BedrockEdition.Installation> call() throws Exception { return backend.detect(); }
        };
        task.setOnSucceeded(event -> {
            probing = false;
            if (observedRevision == revision && !busy.get()) display(task.getValue());
            else schedulePoll();
        });
        task.setOnFailed(event -> {
            probing = false;
            if (observedRevision == revision && !busy.get()) {
                if (waitingForStore) status.set(WAITING);
                else failed(task.getException());
            }
            schedulePoll();
        });
        Thread.startVirtualThread(task);
    }

    private void schedulePoll() {
        if (!showing || !waitingForStore || busy.get() || probing) return;
        poll.setDuration(Duration.seconds(polls < 5 ? 3 : 15));
        polls++;
        poll.playFromStart();
    }

    private void display(Optional<BedrockEdition.Installation> result) {
        boolean found = result.isPresent();
        boolean completed = waitingForStore && found;
        if (found) {
            waitingForStore = false;
            poll.stop();
        }
        address.set(result.map(BedrockEdition.Installation::driveLabel).filter(value -> !value.isBlank())
                .orElse(found ? "未能读取安装驱动器" : "尚未安装"));
        installed.set(found);
        known.set(true);
        status.set(result.map(game -> "已安装 · " + game.version())
                .orElse(waitingForStore ? WAITING : "尚未安装。点击「安装游戏」即可从 Microsoft Store 下载并安装。"));
        if (completed) notifications.post(GAME + " 安装完成", Notifications.Kind.SUCCESS);
        schedulePoll();
    }

    void launch() {
        if (busy.get() || !installed.get()) return;
        status.set("正在启动游戏……");
        run(() -> {
            var game = backend.detect();
            if (game.isPresent()) backend.launch(game.get());
            return game;
        }, game -> {
            display(game);
            if (game.isPresent()) notifications.post("已请求启动 " + GAME, Notifications.Kind.INFO);
        }, "启动 " + GAME);
    }

    void install() {
        if (busy.get() || installed.get()) return;
        status.set("Microsoft Store 正在下载安装……");
        run(backend::install, game -> {
            waitingForStore = true;
            polls = 0;
            display(game);
            if (game.isEmpty()) notifications.post("已打开 Microsoft Store，请在商店中完成安装。", Notifications.Kind.INFO);
        }, "请求安装 " + GAME);
    }

    void openStore() {
        run(() -> {
            backend.openStore();
            return null;
        }, ignored -> {
            if (!installed.get()) {
                waitingForStore = true;
                polls = 0;
                display(Optional.empty());
            }
        }, null);
    }

    private <T> void run(Callable<T> work, Consumer<T> success, String taskTitle) {
        if (busy.get()) return;
        busy.set(true);
        revision++;
        poll.stop();
        var task = new Task<T>() {
            @Override protected T call() throws Exception {
                if (taskTitle != null) updateMessage(taskTitle + "……");
                return work.call();
            }
        };
        task.setOnSucceeded(event -> {
            busy.set(false);
            success.accept(task.getValue());
        });
        task.setOnFailed(event -> {
            busy.set(false);
            failed(task.getException());
            schedulePoll();
        });
        if (taskTitle == null) Thread.startVirtualThread(task);
        else tasks.start(taskTitle, "", task, false, false);
    }

    private void failed(Throwable failure) {
        status.set(VanillaDownloadPage.message(failure));
        notifications.post(status.get(), Notifications.Kind.ERROR);
    }
}
