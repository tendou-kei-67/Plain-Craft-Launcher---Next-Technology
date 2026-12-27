package io.pclnt.ui;

import io.pclnt.minecraft.TaskIo;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import javafx.animation.Animation;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.concurrent.Task;
import javafx.concurrent.Worker;
import javafx.concurrent.WorkerStateEvent;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.effect.*;
import javafx.scene.paint.*;
import javafx.scene.layout.Region;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressBar;
import javafx.scene.control.Separator;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.util.Duration;

import static io.pclnt.ui.LauncherController.*;

final class TaskMonitor {
    private final AppearanceOptions options;
    private final List<Job> jobs = new ArrayList<>();
    private final VBox cards = new VBox(15);
    private final Label percent = label("0.00 %", "task-stat");
    private final Label speed = label("", "task-stat");
    private final Label disk = label("", "task-disk");
    private final Label remaining = label("—", "task-stat");
    private final Label threads = label("0", "task-stat");
    private final Label summary = label("", "task-summary");
    private final ProgressBar total = new ProgressBar(0);
    private final SimpleBooleanProperty busy = new SimpleBooleanProperty();
    private final javafx.beans.property.DoubleProperty floatingProgress = new javafx.beans.property.SimpleDoubleProperty();
    private Timeline floatingMotion;
    private FloatingDiscButton floatingButton;
    private final Timeline sampler;
    private final BorderPane view;
    private long sampledAt;

    TaskMonitor(AppearanceOptions options) {
        this.options = options;
        var stats = new VBox(12, metric("总进度", percent), metric("下载速度", speed),
                metric("磁盘使用量", disk), metric("剩余文件", remaining), metric("剩余线程", threads));
        stats.getStyleClass().add("task-stats");
        stats.setAlignment(Pos.CENTER);
        total.setMaxWidth(Double.MAX_VALUE);
        total.setAccessibleText("总进度");
        var footer = new VBox(5, summary, total);
        footer.getStyleClass().add("task-footer");
        footer.setMaxHeight(Region.USE_PREF_SIZE);
        var clearance = new Region();
        clearance.minHeightProperty().bind(footer.heightProperty());
        var scroll = content(cards, clearance);
        // Scroll through the glass, but never click a hidden cancel/delete button.
        footer.addEventFilter(javafx.scene.input.ScrollEvent.ANY,event->{
            scroll.fireEvent(event.copyFor(scroll,scroll));
            event.consume();
        });
        var right = new StackPane(scroll,footer);
        right.getProperties().put(javafx.scene.control.ScrollPane.class,scroll);
        StackPane.setAlignment(footer,Pos.BOTTOM_CENTER);
        frost(scroll,footer);
        view = section(stats, right);
        cards.getChildren().add(PclCard.fixed("暂无任务"));
        sampler = new Timeline(new KeyFrame(Duration.millis(350), event -> refresh()));
        sampler.setCycleCount(Animation.INDEFINITE);
        options.downloadSpeedUnit.addListener(ignored -> refresh());
        options.diskSpeedUnit.addListener(ignored -> refresh());
        refresh();
    }

    Node view() { return view; }

    // Keep the footer sharp. Prism only needs to blur the masked bottom strip.
    private static void frost(javafx.scene.control.ScrollPane scroll, Region footer) {
        var mask = new ColorInput();
        mask.widthProperty().bind(scroll.widthProperty().subtract(7));
        // Extend by more than the kernel radius so the last few pixels cannot bleed through.
        mask.heightProperty().bind(footer.heightProperty().add(72));
        mask.yProperty().bind(scroll.heightProperty().subtract(footer.heightProperty()).subtract(48));
        var clip = new javafx.scene.shape.Rectangle();
        clip.widthProperty().bind(scroll.widthProperty());
        clip.heightProperty().bind(scroll.heightProperty());
        scroll.setClip(clip);
        var dark = ThemeMode.observeDark(scroll);
        Runnable tint = () -> {
            var base = dark.get() ? Color.web("#292b30") : Color.web("#f4f7fb");
            mask.setPaint(new LinearGradient(0,0,0,1,true,CycleMethod.NO_CYCLE,
                    new Stop(0,Color.TRANSPARENT), new Stop(.19,base.deriveColor(0,1,1,.26)),
                    new Stop(.42,base), new Stop(1,base)));
        };
        dark.addListener(o->tint.run());
        tint.run();
        var blur = new GaussianBlur(15);
        blur.setInput(new Blend(BlendMode.SRC_ATOP,mask,null));
        var composite = new Blend(BlendMode.SRC_OVER,null,blur);
        Runnable refresh = () -> {
            double extent = Math.max(0,scroll.getContent().getLayoutBounds().getHeight()-scroll.getViewportBounds().getHeight());
            double remaining = extent*(1-scroll.getVvalue());
            composite.setOpacity(Math.clamp(remaining/32,0,1));
            scroll.setEffect(remaining>0.5 ? composite : null);
        };
        scroll.vvalueProperty().addListener(o->refresh.run());
        scroll.viewportBoundsProperty().addListener(o->refresh.run());
        scroll.getContent().layoutBoundsProperty().addListener(o->refresh.run());
    }

    FloatingDiscButton floating(Runnable open, SimpleBooleanProperty onTaskPage) {
        var tasksVisible = options.visible(AppearanceOptions.TOOLS_TASKS);
        var show = javafx.beans.binding.Bindings.createBooleanBinding(() -> {
            int mode = options.taskFloatMode.get();
            return tasksVisible.get() && !onTaskPage.get() && (mode == 1 || mode == 0 && busy.get());
        }, tasksVisible, onTaskPage, options.taskFloatMode, busy);
        floatingButton = new FloatingDiscButton("taskManagerFloat", "任务管理", "pcl2.FormMain.BtnExtraDownload", show, open);
        floatingButton.updateIcon("pcl2.FormMain.BtnExtraDownload", 17.6, "任务管理");
        floatingButton.showProgress(floatingProgress);
        return floatingButton;
    }

    void start(String title, String file, Task<?> task, boolean singleTransfer, boolean canCancel) {
        start(title, file, task, singleTransfer, canCancel, () -> {});
    }

    Runnable start(String title, String file, Task<?> task, boolean singleTransfer, boolean canCancel, Runnable onCancel) {
        var job = new Job(title, file, task, singleTransfer, canCancel, onCancel);
        if (jobs.isEmpty()) cards.getChildren().clear();
        jobs.addFirst(job);
        cards.getChildren().addFirst(job.card);
        if (jobs.size() > 50) {
            for (int i = jobs.size() - 1; i >= 0; i--) {
                if (jobs.get(i).active()) continue;
                jobs.remove(i);
                cards.getChildren().remove(i);
                break;
            }
        }
        task.addEventHandler(WorkerStateEvent.ANY, event -> refresh());
        if (sampler.getStatus() == Animation.Status.STOPPED) {
            sampledAt = System.nanoTime();
            sampler.play();
        }
        job.thread = Thread.startVirtualThread(() -> TaskIo.run(job.io, task));
        refresh();
        if (floatingButton != null) floatingButton.ripple();
        return job::requestCancel;
    }

    boolean isBusy() { return busy.get(); }

    private void remove(Job job) {
        if (job.active() || !jobs.remove(job)) return;
        cards.getChildren().remove(job.card);
        if (jobs.isEmpty()) cards.getChildren().setAll(PclCard.fixed("暂无任务"));
        refresh();
    }

    private void refresh() {
        long now = System.nanoTime();
        double elapsed = (now - sampledAt) / 1e9;
        boolean sample = elapsed >= .25;
        int active = 0, known = 0, files = 0, activeTransfers = 0;
        boolean hasFiles = false;
        double sum = 0, in = 0, reads = 0, writes = 0;
        String current = "";
        for (var job : jobs) {
            if (sample) job.sample(elapsed);
            job.refresh();
            if (!job.active()) continue;
            active++;
            activeTransfers += job.io.activeTransfers();
            if (current.isBlank()) current = job.file();
            double progress = job.progress();
            if (progress >= 0) {
                sum += progress;
                known++;
            }
            double count = job.task.getTotalWork();
            if (job.countsFiles && count >= 0) {
                files += (int) Math.max(0, count - Math.max(0, job.task.getWorkDone()));
                hasFiles = true;
            } else if (job.singleTransfer) {
                files++;
                hasFiles = true;
            }
            in += job.inRate;
            reads += job.readRate;
            writes += job.writeRate;
        }
        if (sample) sampledAt = now;
        double progress = known == 0 ? (active == 0 && !jobs.isEmpty()
                && jobs.getFirst().task.getState() == Worker.State.SUCCEEDED ? 1 : 0) : sum / active;
        String displayPercent = String.format(Locale.ROOT, "%.2f", progress * 100);
        percent.setText(displayPercent + " %");
        total.setProgress(active > 0 && known == 0 ? ProgressBar.INDETERMINATE_PROGRESS : progress);
        double target = active == 0 ? 0 : progress;
        if (floatingMotion != null) floatingMotion.stop();
        floatingMotion = UiMotion.track(floatingProgress, target, 0, 260, UiMotion.OUT_MIDDLE);
        floatingMotion.play();
        summary.setText("总进度：" + displayPercent + "%  当前文件：" + (current.isBlank() ? "—" : current));
        speed.setText(rate(in, options.downloadSpeedUnit.get()));
        disk.setText("读取 " + rate(reads, options.diskSpeedUnit.get()) + "\n写入 " + rate(writes, options.diskSpeedUnit.get()));
        remaining.setText(hasFiles ? Integer.toString(files) : "—");
        threads.setText(Integer.toString(activeTransfers));
        busy.set(active > 0);
        if (!busy.get()) sampler.stop();
    }

    private static VBox metric(String title, Label value) {
        var metric = new VBox(6, label(title, "task-stat-heading"), new Separator(), value);
        metric.setAlignment(Pos.CENTER);
        return metric;
    }

    static Button iconButton(String title, String icon, double size, Runnable action) {
        var button = new Button();
        button.setAccessibleText(title);
        var tooltip = new Tooltip(title);
        tooltip.setShowDelay(Duration.millis(200));
        button.setTooltip(tooltip);
        button.setOnAction(event -> action.run());
        button.getStyleClass().add("pcl-action-icon");
        PclArtwork.setIcon(button, icon, size, size);
        UiMotion.installIconPress(button);
        return button;
    }

    static String rate(double bytes, int unit) {
        boolean bits = unit == 1;
        var units = bits ? List.of("bit/s", "kbit/s", "Mbit/s", "Gbit/s")
                : List.of("B/s", "KB/s", "MB/s", "GB/s");
        double value = bits ? bytes * 8 : bytes;
        int scale = 0;
        while (value >= 1_000 && scale < units.size() - 1) {
            value /= 1_000;
            scale++;
        }
        return String.format(Locale.ROOT, scale == 0 ? "%.0f %s" : "%.2f %s", value, units.get(scale));
    }

    private final class Job {
        final Task<?> task;
        final TaskIo.Counter io = new TaskIo.Counter();
        final String initialFile;
        final boolean singleTransfer, countsFiles;
        final Label state = label("", "task-state");
        final PclCard card;
        final Button cancel;
        final Runnable onCancel;
        final VBox stages = new VBox();
        List<TaskIo.Step> displayedSteps = List.of();
        Thread thread;
        boolean cancelRequested;
        long received, read, written;
        double inRate, readRate, writeRate;

        Job(String title, String initialFile, Task<?> task, boolean singleTransfer, boolean canCancel, Runnable onCancel) {
            this.task = task;
            this.initialFile = initialFile;
            this.singleTransfer = singleTransfer;
            countsFiles = !singleTransfer && canCancel;
            this.onCancel = onCancel;
            cancel = iconButton("取消任务", "task-cancel", 12, this::requestCancel);
            var line = new HBox(8, state);
            line.setAlignment(Pos.CENTER_LEFT);
            state.setMaxWidth(Double.MAX_VALUE);
            HBox.setHgrow(state, Priority.ALWAYS);
            var showCancel = javafx.beans.binding.Bindings.createBooleanBinding(
                    () -> canCancel && active(), task.stateProperty());
            cancel.visibleProperty().bind(showCancel);
            cancel.managedProperty().bind(showCancel);
            var delete = iconButton("删除任务记录", "lucide/trash-2", 12, () -> remove(this));
            var terminal = javafx.beans.binding.Bindings.createBooleanBinding(() -> !active(), task.stateProperty());
            delete.visibleProperty().bind(terminal);
            delete.managedProperty().bind(terminal);
            stages.getStyleClass().add("task-stage-list");
            stages.setVisible(false);
            stages.setManaged(false);
            card = PclCard.fixed(title, line, stages);
            card.getStyleClass().add("task-card");
            var actions = new HBox(cancel, delete);
            actions.setAlignment(Pos.CENTER_RIGHT);
            actions.getStyleClass().add("task-card-actions");
            card.setHeaderContent(actions);
        }

        private void requestCancel() {
            if (thread == null || !active() || cancelRequested) return;
            cancelRequested = true;
            state.setText("正在取消……");
            cancelState();
            onCancel.run();
            thread.interrupt();
        }

        boolean active() {
            return switch (task.getState()) {
                case READY, SCHEDULED, RUNNING -> true;
                default -> false;
            };
        }

        String file() { return io.file().isBlank() ? initialFile : io.file(); }

        double progress() {
            var stages = io.steps();
            if (!stages.isEmpty()) {
                if (task.getState() == Worker.State.SUCCEEDED) return 1;
                return stages.stream().mapToDouble(step -> Math.max(0, step.progress())).average().orElse(0);
            }
            double progress = task.getProgress();
            return progress >= 0 ? progress : singleTransfer ? io.fileProgress() : -1;
        }

        void sample(double elapsed) {
            long newReceived = io.received(), newRead = io.read(), newWritten = io.written();
            inRate = (newReceived - received) / elapsed;
            readRate = (newRead - read) / elapsed;
            writeRate = (newWritten - written) / elapsed;
            received = newReceived;
            read = newRead;
            written = newWritten;
        }

        void refresh() {
            String text = switch (task.getState()) {
                case READY, SCHEDULED -> "等待中";
                case SUCCEEDED -> "已完成";
                case CANCELLED -> "已取消";
                case FAILED -> cancelRequested ? "已取消" : "失败：" + VanillaDownloadPage.message(task.getException());
                case RUNNING -> cancelRequested ? "正在取消……" : runningText();
            };
            state.setText(text);
            var next = io.steps();
            if (!next.equals(displayedSteps) || !active()) {
                displayedSteps = next;
                stages.getChildren().setAll(next.stream().map(step -> {
                    boolean failed = task.getState() == Worker.State.FAILED && !cancelRequested;
                    boolean stopped = cancelRequested || task.getState() == Worker.State.CANCELLED;
                    String marker = step.progress() >= 1 ? "✓" : step.progress() < 0 ? "•••"
                            : failed ? "×" : stopped ? "—" : String.format(Locale.ROOT, "%.0f%%", step.progress() * 100);
                    var value = label(marker, "task-stage-marker");
                    value.setMinSize(50, 26);
                    value.setPrefSize(50, 26);
                    value.setMaxSize(50, 26);
                    value.setAlignment(Pos.TOP_CENTER);
                    if (step.progress() >= 1 || step.progress() < 0) {
                        boolean complete = step.progress() >= 1;
                        var graphic = new javafx.scene.Group();
                        if (complete) {
                            var path = new javafx.scene.shape.SVGPath();
                            path.setContent("M23.7501,33.25 L34.8334,44.3333 52.2499,22.1668 56.9999,26.9168 34.8334,53.8333 19.0001,38 Z");
                            var bounds = path.getLayoutBounds();
                            // PageSpeedLeft uses Stretch="Uniform" inside a 15 × 16 slot.
                            double scale = Math.min(15 / bounds.getWidth(), 16 / bounds.getHeight());
                            path.getTransforms().add(new javafx.scene.transform.Scale(scale, scale));
                            path.fillProperty().bind(value.textFillProperty());
                            graphic.getChildren().add(path);
                        } else {
                            // Keep the 18 px span and the same vertical center without stretching the dots.
                            for (int i = 0; i < 3; i++) {
                                var dot = new javafx.scene.shape.Circle(2 + i * 7, 2, 2);
                                dot.fillProperty().bind(value.textFillProperty());
                                graphic.getChildren().add(dot);
                            }
                        }
                        value.setGraphic(graphic);
                        value.setContentDisplay(javafx.scene.control.ContentDisplay.GRAPHIC_ONLY);
                        value.setPadding(new Insets(complete ? 3 : 8, 0, 0, 0));
                    }
                    var description = label(step.title(), "task-stage-description");
                    description.setMinWidth(0);
                    HBox.setHgrow(description, Priority.ALWAYS);
                    var row = new HBox(value, description);
                    row.setAlignment(Pos.TOP_LEFT);
                    return row;
                }).toList());
                stages.setVisible(!next.isEmpty());
                stages.setManaged(!next.isEmpty());
                // Retain a failure or cancellation explanation below the individual stages.
                boolean showState = next.isEmpty() || !active() && task.getState() != Worker.State.SUCCEEDED;
                state.getParent().setVisible(showState);
                state.getParent().setManaged(showState);
            }
            cancelState();
        }

        private String runningText() {
            String message = task.getMessage();
            String progress = progress() < 0 ? "" : String.format(Locale.ROOT, "%.0f%%  ", progress() * 100);
            return progress + (!message.isBlank() ? message : file().isBlank() ? "正在处理……" : file());
        }

        private void cancelState() {
            cancel.setDisable(!active() || cancelRequested);
        }
    }
}
