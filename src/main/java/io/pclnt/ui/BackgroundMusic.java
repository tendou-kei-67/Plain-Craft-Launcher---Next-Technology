package io.pclnt.ui;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import javafx.animation.PauseTransition;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.beans.property.SimpleDoubleProperty;
import javafx.beans.property.SimpleIntegerProperty;
import javafx.concurrent.Task;
import javafx.scene.Node;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import javafx.scene.media.Media;
import javafx.scene.media.MediaPlayer;
import javafx.util.Duration;

import static io.pclnt.ui.VanillaDownloadPage.button;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** Plays the launcher data directory's Musics library. All player state is owned by the FX thread. */
final class BackgroundMusic implements AutoCloseable {
    private static final Set<String> MEDIA_EXTENSIONS = Set.of("mp3", "wav", "flac", "m4a", "aac", "wma");
    private final AppearanceOptions options;
    private final Notifications notifications;
    private final SimpleIntegerProperty count = new SimpleIntegerProperty();
    private final SimpleDoubleProperty progress = new SimpleDoubleProperty();
    private final SimpleBooleanProperty busy = new SimpleBooleanProperty();
    private final SimpleBooleanProperty systemAvailable = new SimpleBooleanProperty(WindowsMusicPlayer.supported());
    private final PauseTransition nativeOpening = new PauseTransition(Duration.seconds(10));
    private final List<Path> tracks = new ArrayList<>();
    private final ArrayDeque<Path> waiting = new ArrayDeque<>();
    private FloatingDiscButton floating;
    private MediaPlayer player;
    private WindowsMusicPlayer nativePlayer;
    private Task<?> fileTask, conversion;
    private Path converted, current;
    private int playback;
    private boolean wanted, playing, gaming, closed;

    BackgroundMusic(AppearanceOptions options, Notifications notifications) {
        this.options = options;
        this.notifications = notifications;
        nativeOpening.setOnFinished(event -> {
            System.getLogger(BackgroundMusic.class.getName()).log(System.Logger.Level.WARNING,
                    "Windows background music did not finish opening the current track");
            retryWithInternalPlayer();
        });
        options.musicVolume.addListener((obs, old, value) -> {
            if (player != null) player.setVolume(volume());
            if (nativePlayer != null) nativePlayer.volume(volume());
        });
        options.musicShuffle.addListener((obs, old, value) -> rebuildQueue(current));
        options.musicSystemControls.addListener((obs, old, value) -> {
            if (nativePlayer != null) nativePlayer.system(value);
        });
    }

    Node floatingButton() {
        floating = new FloatingDiscButton("backgroundMusicFloat", "背景音乐", "pcl2.common.IconMusic",
                count.greaterThan(0).and(options.visible(AppearanceOptions.MUSIC_FLOAT)), this::toggle);
        floating.rightClick(() -> next(true, true));
        floating.showProgress(progress);
        updateFloating();
        return floating;
    }

    PclCard card(Node owner) {
        var slider = AppearanceControlMotion.slider(1000, options.musicVolume.get());
        slider.setBlockIncrement(10);
        slider.setAccessibleText("音量");
        var percentage = new Tooltip();
        percentage.textProperty().bind(options.musicVolume.map(value -> (int) Math.ceil(value.intValue() / 10.0) + "%"));
        slider.setTooltip(percentage);
        slider.valueProperty().addListener((obs, old, value) -> options.musicVolume.set((int) Math.round(value.doubleValue())));
        options.musicVolume.addListener((obs, old, value) -> slider.setValue(value.doubleValue()));
        var level = SettingsPage.field("音量", slider);
        level.setId("musicVolume");
        var shuffle = SettingsPage.check("随机播放", options.musicShuffle);
        var auto = SettingsPage.check("打开启动器自动开始播放", options.musicAuto);
        var start = SettingsPage.check("游戏启动后自动开始播放，游戏退出后自动暂停播放", options.musicStartInGame);
        var stop = SettingsPage.check("游戏启动后自动暂停播放，游戏退出后自动开始播放", options.musicStopInGame);
        var system = SettingsPage.check("接入系统媒体传输控制 (SMTC) 控件", options.musicSystemControls);
        system.setId("musicSystemControls");
        system.disableProperty().bind(systemAvailable.not());
        for (var check : List.of(shuffle, auto, start, stop, system)) check.setMinHeight(22);
        var systemRow = new HBox(system);
        String unavailable = com.sun.jna.Platform.isWindows()
                ? "Windows 媒体控件连接失败。背景音乐会改用启动器内置播放器。"
                : "此选项适用于 Windows 的系统媒体控件。";
        var tip = new Tooltip();
        tip.textProperty().bind(systemAvailable.map(available -> available
                ? "启用后，可以使用 Windows 系统媒体控件和媒体快捷键控制 PCL-NT 的音乐播放。"
                : unavailable));
        Tooltip.install(systemRow, tip);
        system.accessibleHelpProperty().bind(tip.textProperty());
        var detail = new VBox(5, shuffle, auto, start, stop, systemRow);
        var open = button("打开文件夹", this::open);
        open.setTooltip(new Tooltip("将音乐放到该文件夹，PCL-NT 将会播放其中的音乐。"));
        var refresh = button("刷新背景音乐", () -> refresh(true));
        refresh.setTooltip(new Tooltip("刷新播放列表，并播放列表中的音乐。"));
        var clear = button("清空背景音乐", () -> clear(owner));
        clear.getStyleClass().add("danger-button");
        for (var action : List.of(open, refresh, clear)) {
            action.setMinWidth(140);
            action.setMinHeight(35);
            action.disableProperty().bind(busy);
        }
        var hasMusic = count.greaterThan(0);
        for (var control : List.of(level, detail, clear)) SettingsPage.bindVisible(control, hasMusic);
        var contents = new VBox(10, level, detail, new FlowPane(20, 7, open, refresh, clear));
        contents.getStyleClass().add("background-music-body");
        var card = PclCard.fixedBody("背景音乐", contents);
        card.setId("backgroundMusicCard");
        card.titleLabel().textProperty().bind(count.map(number ->
                number.intValue() == 0 ? "背景音乐" : "背景音乐（" + number + " 首）"));
        return card;
    }

    void refresh(boolean manual) {
        loadLibrary(manual, false);
    }

    private void loadLibrary(boolean manual, boolean clear) {
        if (busy.get() || closed) return;
        busy.set(true);
        stopTrack();
        var task = new Task<List<Path>>() {
            @Override protected List<Path> call() throws IOException {
                var root = musicDirectory();
                if (clear) empty(root);
                return list(root);
            }
        };
        fileTask = task;
        task.setOnSucceeded(event -> {
            if (fileTask != task || closed) return;
            fileTask = null;
            busy.set(false);
            tracks.clear();
            tracks.addAll(task.getValue());
            count.set(tracks.size());
            rebuildQueue(null);
            if (clear) {
                notifications.post("背景音乐已删除！", Notifications.Kind.SUCCESS);
            } else if (tracks.isEmpty()) {
                if (manual) notifications.post("未检测到背景音乐。", Notifications.Kind.INFO);
            } else {
                boolean autoplay = manual || (gaming ? !options.musicStopInGame.get()
                        && (options.musicStartInGame.get() || options.musicAuto.get()) : options.musicAuto.get());
                next(autoplay, false);
                if (manual && current != null) notifications.post("背景音乐已刷新：" + title(current), Notifications.Kind.SUCCESS);
            }
            updateFloating();
        });
        task.setOnFailed(event -> {
            if (fileTask != task || closed) return;
            fileTask = null;
            busy.set(false);
            notifications.post("无法" + (clear ? "清空" : "刷新") + "背景音乐：" + VanillaDownloadPage.message(task.getException()),
                    Notifications.Kind.ERROR);
            if (clear) refresh(false);
        });
        Thread.startVirtualThread(task);
    }

    private void open() {
        try {
            FileManager.open(musicDirectory());
        } catch (IOException error) {
            notifications.post("无法打开音乐文件夹：" + VanillaDownloadPage.message(error), Notifications.Kind.ERROR);
        }
    }

    private void clear(Node owner) {
        if (!busy.get() && PclDialogs.confirm(owner, "警告", "即将删除背景音乐文件夹中的所有文件。\n此操作不可撤销，是否确定？", true)) {
            loadLibrary(false, true);
        }
    }

    private Path musicDirectory() throws IOException {
        Files.createDirectories(options.directory);
        var root = options.directory.toRealPath().resolve(options.music().getFileName());
        Files.createDirectories(root);
        if (!Files.isDirectory(root, NOFOLLOW_LINKS) || !root.equals(root.toRealPath())) {
            throw new IOException("音乐文件夹不能指向其他目录");
        }
        return root;
    }

    static List<Path> list(Path root) throws IOException {
        var found = new ArrayList<Path>();
        visit(root, false, found);
        return found.stream().sorted(Comparator.comparing(path -> root.relativize(path).toString(), String.CASE_INSENSITIVE_ORDER))
                .toList();
    }

    private static void empty(Path root) throws IOException { visit(root, true, null); }

    private static void visit(Path root, boolean remove, List<Path> found) throws IOException {
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override public FileVisitResult preVisitDirectory(Path folder, BasicFileAttributes attrs) throws IOException {
                if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException();
                if (!folder.toRealPath().startsWith(root)) {
                    if (remove) throw new IOException("无法清空指向其他位置的音乐子文件夹");
                    return FileVisitResult.SKIP_SUBTREE;
                }
                return FileVisitResult.CONTINUE;
            }

            @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException();
                if (remove) {
                    for (int attempt = 0; ; attempt++) {
                        try {
                            Files.delete(file);
                            break;
                        } catch (java.nio.file.AccessDeniedException locked) {
                            if (attempt >= 9) throw locked;
                            try {
                                Thread.sleep(100);
                            } catch (InterruptedException interrupted) {
                                Thread.currentThread().interrupt();
                                throw new java.io.InterruptedIOException();
                            }
                        }
                    }
                } else if (attrs.isRegularFile() && MEDIA_EXTENSIONS.contains(extension(file))) {
                    if (file.toRealPath().startsWith(root)) found.add(file);
                }
                return FileVisitResult.CONTINUE;
            }

            @Override public FileVisitResult postVisitDirectory(Path folder, IOException failed) throws IOException {
                if (failed != null) throw failed;
                if (remove && !root.equals(folder)) Files.delete(folder);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    private void rebuildQueue(Path after) {
        var copy = new ArrayList<>(tracks);
        if (options.musicShuffle.get()) {
            java.util.Collections.shuffle(copy);
            if (copy.size() > 1 && copy.getFirst().equals(after)) java.util.Collections.swap(copy, 0, copy.size() - 1);
        } else {
            int index = copy.indexOf(after);
            if (index >= 0) java.util.Collections.rotate(copy, -(index + 1));
        }
        waiting.clear();
        waiting.addAll(copy);
    }

    private void next(boolean play, boolean showHint) {
        if (closed || busy.get()) return;
        boolean replay = tracks.size() == 1 && current != null;
        if (waiting.isEmpty()) rebuildQueue(current);
        Path path = waiting.poll();
        if (path == null) return;
        start(path, play);
        if (showHint) notifications.post((replay ? "重新播放：" : "正在播放：") + title(path), Notifications.Kind.SUCCESS);
    }

    private void start(Path path, boolean play) {
        stopTrack();
        current = path;
        wanted = play;
        playing = play;
        int generation = playback;
        updateFloating();
        if (systemAvailable.get()) {
            if (nativePlayer == null) nativePlayer = new WindowsMusicPlayer(options.directory.resolve(".media-tmp"), this::nativeEvent);
            nativePlayer.load(generation, path, title(path), play, volume(), options.musicSystemControls.get());
            nativeOpening.playFromStart();
        } else {
            startInternal(path, generation);
        }
    }

    private void startInternal(Path path, int generation) {
        if (extension(path).equals("flac")) {
            convert(path, generation);
        } else {
            javaFxStart(path, generation);
        }
    }

    private void retryWithInternalPlayer() {
        if (current == null || closed) return;
        Path path = current;
        boolean play = wanted;
        stopTrack();
        current = path;
        wanted = playing = play;
        updateFloating();
        startInternal(path, playback);
    }

    private void convert(Path path, int generation) {
        var result = new java.util.concurrent.atomic.AtomicReference<Path>();
        var task = new Task<Path>() {
            @Override protected Path call() throws Exception {
                Path output = flacToWave(path, options.directory);
                result.set(output);
                if (isCancelled()) {
                    Path abandoned = result.getAndSet(null);
                    if (abandoned != null) deleteTemp(abandoned);
                    return null;
                }
                return output;
            }
        };
        conversion = task;
        task.setOnSucceeded(event -> {
            if (generation != playback || closed) {
                Path abandoned = result.getAndSet(null);
                if (abandoned != null) deleteTemp(abandoned);
                return;
            }
            conversion = null;
            converted = task.getValue();
            javaFxStart(converted, generation);
        });
        task.setOnFailed(event -> failed(generation));
        task.setOnCancelled(event -> {
            Path abandoned = result.getAndSet(null);
            if (abandoned != null) deleteTemp(abandoned);
        });
        Thread.startVirtualThread(task);
    }

    static Path flacToWave(Path input, Path temporaryDirectory) throws IOException {
        var pending = Files.createTempFile(temporaryDirectory, ".pcl-nt-music-", ".wav");
        boolean success = false;
        try (var source = Files.newInputStream(input, NOFOLLOW_LINKS);
             var output = new java.io.RandomAccessFile(pending.toFile(), "rw")) {
            var decoder = new org.jflac.FLACDecoder(source);
            var info = decoder.readStreamInfo();
            org.jflac.metadata.Metadata metadata = info;
            while (!metadata.isLast()) {
                if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException();
                metadata = decoder.readNextMetadata();
            }
            int channels = info.getChannels(), rate = info.getSampleRate();
            if (channels < 1 || channels > 8 || rate < 1 || rate > 655350) throw new IOException("无效的 FLAC 音频参数");
            output.seek(44);
            var pcm = java.nio.ByteBuffer.allocate(65536 * channels * 2).order(java.nio.ByteOrder.LITTLE_ENDIAN);
            int written = 0;
            for (var frame = decoder.readNextFrame(); frame != null; frame = decoder.readNextFrame()) {
                if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException();
                int depth = frame.header.bitsPerSample, frames = frame.header.blockSize;
                if (frame.header.channels != channels || depth < 4 || depth > 32 || frames < 1 || frames > 65536) {
                    throw new IOException("无效的 FLAC 音频帧");
                }
                int bytes = frames * channels * 2;
                if (written > 1024 * 1024 * 1024 - bytes) throw new IOException("无损音频解码后超过 1 GiB");
                pcm.clear();
                var decoded = decoder.getChannelData();
                for (int sample = 0; sample < frames; sample++) {
                    for (int channel = 0; channel < channels; channel++) {
                        int value = decoded[channel].getOutput()[sample];
                        pcm.putShort((short) (depth >= 16 ? value >> (depth - 16) : value << (16 - depth)));
                    }
                }
                output.write(pcm.array(), 0, bytes);
                written += bytes;
            }
            if (written == 0 || info.getTotalSamples() > 0 && info.getTotalSamples() != written / (channels * 2)) {
                throw new IOException("FLAC 音频不完整");
            }
            var header = java.nio.ByteBuffer.allocate(44).order(java.nio.ByteOrder.LITTLE_ENDIAN);
            header.put("RIFF".getBytes(java.nio.charset.StandardCharsets.US_ASCII)).putInt(36 + written);
            header.put("WAVEfmt ".getBytes(java.nio.charset.StandardCharsets.US_ASCII)).putInt(16);
            header.putShort((short) 1).putShort((short) channels).putInt(rate).putInt(rate * channels * 2);
            header.putShort((short) (channels * 2)).putShort((short) 16);
            header.put("data".getBytes(java.nio.charset.StandardCharsets.US_ASCII)).putInt(written);
            output.seek(0);
            output.write(header.array());
            success = true;
            return pending;
        } finally {
            if (!success) Files.deleteIfExists(pending);
        }
    }

    private void javaFxStart(Path path, int generation) {
        try {
            var media = new Media(path.toUri().toASCIIString());
            var next = new MediaPlayer(media);
            player = next;
            next.setVolume(volume());
            media.setOnError(() -> failed(generation));
            next.setOnError(() -> failed(generation));
            next.setOnReady(() -> { if (generation == playback && wanted) next.play(); });
            next.setOnEndOfMedia(() -> { if (generation == playback) next(wanted, false); });
            next.currentTimeProperty().addListener((obs, old, position) -> {
                if (generation != playback) return;
                double duration = next.getTotalDuration().toMillis();
                if (Double.isFinite(duration) && duration > 0) progress.set(Math.clamp(position.toMillis() / duration, 0, 1));
            });
            if (wanted) next.play();
        } catch (RuntimeException unsupported) {
            failed(generation);
        }
    }

    private void nativeEvent(String line) {
        if (closed || nativePlayer == null) return;
        if (line.equals("unavailable")) {
            nativePlayer.close();
            nativePlayer = null;
            systemAvailable.set(false);
            if (current != null) start(current, wanted);
            return;
        }
        var fields = line.split(" ", 5);
        if (fields.length < 3) return;
        try {
            if (Integer.parseInt(fields[1]) != playback) return;
            if (fields[0].equals("state") && fields.length == 5) {
                long duration = Long.parseLong(fields[4]);
                long time = Long.parseLong(fields[3]);
                if (duration > 0) {
                    nativeOpening.stop();
                    progress.set(Math.clamp(time / (double) duration, 0, 1));
                }
                if (fields[2].equals("Playing") || fields[2].equals("Paused")) {
                    playing = fields[2].equals("Playing");
                    updateFloating();
                }
            } else if (fields[0].equals("event")) {
                switch (fields[2]) {
                    case "MediaOpened" -> nativeOpening.stop();
                    case "MediaEnded" -> next(wanted, false);
                    case "MediaFailed" -> {
                        if (fields.length > 3) System.getLogger(BackgroundMusic.class.getName()).log(System.Logger.Level.WARNING,
                                fields[3] + (fields.length == 5 ? " " + fields[4] : ""));
                        retryWithInternalPlayer();
                    }
                    case "ButtonPressed" -> {
                        if (fields.length < 4) return;
                        switch (fields[3].strip()) {
                            case "Play" -> play(true);
                            case "Pause" -> play(false);
                            case "Next" -> next(true, true);
                            default -> { }
                        }
                    }
                    default -> { }
                }
            }
        } catch (NumberFormatException ignored) { }
    }

    private void failed(int generation) {
        if (generation != playback || current == null || closed) return;
        Path failed = current;
        boolean resume = wanted;
        stopTrack();
        tracks.remove(failed);
        waiting.remove(failed);
        count.set(tracks.size());
        notifications.post("播放失败：" + title(failed), Notifications.Kind.ERROR);
        javafx.application.Platform.runLater(() -> {
            if (current == null && !busy.get()) next(resume, false);
        });
    }

    private void toggle() { play(!wanted); }

    private void play(boolean play) {
        if (closed || tracks.isEmpty()) return;
        wanted = play;
        playing = play;
        if (current == null && play) next(true, false);
        else if (player != null) {
            if (play) player.play(); else player.pause();
        } else if (nativePlayer != null && conversion == null) nativePlayer.action(play ? "play" : "pause");
        updateFloating();
    }

    void gameStarted() {
        if (gaming) return;
        gaming = true;
        if (options.musicStopInGame.get()) play(false);
        else if (options.musicStartInGame.get()) play(true);
    }

    void gameEnded() {
        if (!gaming) return;
        gaming = false;
        if (options.musicStopInGame.get()) play(true);
        else if (options.musicStartInGame.get()) play(false);
    }

    private void stopTrack() {
        nativeOpening.stop();
        playback++;
        current = null;
        wanted = playing = false;
        progress.set(0);
        if (nativePlayer != null) nativePlayer.action("stop");
        if (player != null) {
            player.dispose();
            player = null;
        }
        if (conversion != null) {
            conversion.cancel();
            conversion = null;
        }
        if (converted != null) {
            deleteTemp(converted);
            converted = null;
        }
        updateFloating();
    }

    private void updateFloating() {
        if (floating == null) return;
        String text = current == null ? "背景音乐" : (playing ? "正在播放：" : "已暂停：") + title(current)
                + "\n左键" + (playing ? "暂停" : "恢复播放") + "，右键" + (tracks.size() == 1 ? "重新从头播放。" : "播放下一曲。");
        floating.updateIcon(playing ? "pcl2.common.IconMusic" : "pcl2.common.IconPlay", playing ? 16 : 12.8, text);
    }

    private static String title(Path path) {
        String name = path.getFileName().toString();
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    private static String extension(Path path) {
        String name = path.getFileName().toString();
        int dot = name.lastIndexOf('.');
        return dot >= 0 ? name.substring(dot + 1).toLowerCase(Locale.ROOT) : "";
    }

    private double volume() { return options.musicVolume.get() / 1000.0; }

    private static void deleteTemp(Path file) {
        try {
            Files.deleteIfExists(file);
        } catch (IOException error) {
            System.getLogger(BackgroundMusic.class.getName()).log(System.Logger.Level.DEBUG, "Could not delete converted music", error);
        }
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        if (fileTask != null) fileTask.cancel();
        stopTrack();
        if (nativePlayer != null) nativePlayer.close();
    }
}
