package io.pclnt.ui;

import io.pclnt.LauncherApp;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.event.Event;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBase;
import javafx.scene.control.CheckBox;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.stage.Stage;
import javafx.util.Duration;

public final class BackgroundMusicRegression {
    private static final String FLAC16 = "ZkxhQ4AAACIQABAAAAANAAANAfQA8AAAEAAAAAAAAAAAAAAAAAAAAAAA//h0CAAP/6UAAAAv7A==";
    private static final String FLAC24 = "ZkxhQ4AAACIQABAAAAAOAAAOAfQBcAAAEAAAAAAAAAAAAAAAAAAAAAAA//h0DAAP//0AAAAAbyE=";
    private static Path data;
    private static Stage stage;
    private static Parent root;
    private static LauncherApp launcher;

    public static void main(String[] args) throws Exception {
        data = Files.createTempDirectory(Path.of("target"), "appearance-music-").toRealPath();
        System.setProperty("pclnt.dataDir", data.toString());
        Files.writeString(data.resolve("appearance.properties"), """
                UiMusicVolume=0
                UiMusicAuto=false
                UiMusicRandom=false
                """);
        for (String fixture : new String[]{FLAC16, FLAC24}) {
            var source = data.resolve("fixture.flac");
            Files.write(source, Base64.getDecoder().decode(fixture));
            var result = BackgroundMusic.flacToWave(source, data);
            try (var stream = javax.sound.sampled.AudioSystem.getAudioInputStream(result.toFile())) {
                check(stream.getFrameLength() == 4096 && stream.getFormat().getSampleSizeInBits() == 16,
                        "FLAC conversion should preserve the correct PCM duration");
            }
            Files.delete(result);
        }
        Platform.startup(() -> later(0, BackgroundMusicRegression::start));
    }

    private static void start() throws Exception {
        launcher = new LauncherApp();
        stage = new Stage();
        stage.setOpacity(0);
        launcher.start(stage);
        root = stage.getScene().getRoot();
        ((ButtonBase) root.lookup("#settingsTab")).fire();
        await(() -> root.lookup("#backgroundMusicCard") != null, () -> {
            check(card().title().equals("背景音乐"), "Empty library title");
            check(!find(card(), "#musicVolume").isVisible(), "Music settings should be collapsed with no tracks");
            var folder = Files.createDirectories(data.resolve("Musics/nested"));
            silentWave(data.resolve("Musics/01.wav"));
            silentWave(folder.resolve("02.wav"));
            Files.writeString(folder.resolve("cover.txt"), "Fixture");
            check(BackgroundMusic.list(data.resolve("Musics")).size() == 2, "Scan music folders and ignore text");
            button(card(), "刷新背景音乐").fire();
            await(() -> card().title().equals("背景音乐（2 首）") && music() != null && music().isVisible(), () -> {
                check(find(card(), "#musicVolume").isVisible(), "Music settings should appear with tracks");
                check(music().getTooltip().getText().contains("01"), "Sequential playback should start from the first track");
                music().fire();
                check(music().getTooltip().getText().startsWith("已暂停"), "Click should pause playback");
                Event.fireEvent(music(), new MouseEvent(MouseEvent.MOUSE_CLICKED, 20, 20, 20, 20,
                        MouseButton.SECONDARY, 1, false, false, false, false, false, false, false, false, true, true, null));
                check(music().getTooltip().getText().contains("02"), "Right-click should play the next track");
                verifyHidden();
            });
        });
    }

    private static void verifyHidden() throws Exception {
        var musicToggle = (CheckBox) root.lookup("#UiHiddenFunctionMusicFloat");
        musicToggle.fire();
        ((CheckBox) root.lookup("#UiHiddenFunctionNotificationCenter")).fire();
        await(() -> !effectivelyVisible(music()) && !root.lookup("#notificationButton").isVisible(), () -> {
            f12();
            await(() -> effectivelyVisible(music()) && root.lookup("#notificationButton").isVisible(), () -> {
                check(((PclCard) root.lookup("#featureHideCard")).title().contains("已暂时关闭"), "F12 state should be visible on card");
                f12();
                check(!root.lookup("#notificationButton").isVisible(), "F12 should restore persistent hide options");
                ((CheckBox) root.lookup("#UiHiddenVersionSave")).fire();
                ((CheckBox) root.lookup("#UiHiddenSetupTheme")).fire();
                check(root.lookupAll(".pcl-side-button").stream().filter(ButtonBase.class::isInstance)
                        .map(ButtonBase.class::cast).noneMatch(tab -> tab.getText().equals("主题") && effectivelyVisible(tab)),
                        "Theme sidebar should respond immediately");
                later(300, () -> Platform.runLater(BackgroundMusicRegression::clear));
            });
        });
    }

    private static void clear() {
        later(280, () -> button(root.lookup("#pcl-dialog-overlay"), "取消").fire());
        button(card(), "清空背景音乐").fire();
        check(Files.exists(data.resolve("Musics/01.wav")), "Cancelling clear must preserve files");
        later(280, () -> button(root.lookup("#pcl-dialog-overlay"), "确定").fire());
        button(card(), "清空背景音乐").fire();
        await(() -> card().title().equals("背景音乐"), () -> {
            check(Files.isDirectory(data.resolve("Musics")) && !Files.exists(data.resolve("Musics/nested"))
                    && Files.exists(data.resolve("fixture.flac")), "Only confirmed music directory contents should be cleared");
            launcher.stop();
            var saved = new AppearanceOptions();
            check(!saved.forceShow.get() && saved.hiddenFlag(AppearanceOptions.SAVES).get()
                    && saved.hiddenFlag(AppearanceOptions.SETUP_THEME).get(), "Checkbox values should persist independently of F12");
            check(!saved.musicAuto.get() && saved.musicVolume.get() == 0, "Music preferences should persist");
            stage.close();
            Platform.exit();
            System.out.println("PASS: FLAC PCM conversion, music card, refresh, next, clear confirmation, hidden features and F12");
        });
    }

    private static void silentWave(Path path) throws Exception {
        var format = new javax.sound.sampled.AudioFormat(8000, 16, 1, true, false);
        var pcm = new byte[8000 * 2 * 20];
        try (var input = new javax.sound.sampled.AudioInputStream(new java.io.ByteArrayInputStream(pcm), format, pcm.length / 2)) {
            javax.sound.sampled.AudioSystem.write(input, javax.sound.sampled.AudioFileFormat.Type.WAVE, path.toFile());
        }
    }

    private static boolean effectivelyVisible(Node node) {
        if (node == null) return false;
        while (node != null) {
            if (!node.isVisible()) return false;
            node = node.getParent();
        }
        return true;
    }

    private static void f12() {
        Event.fireEvent(root, new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.F12, false, false, false, false));
    }

    private static PclCard card() { return (PclCard) root.lookup("#backgroundMusicCard"); }
    private static Button music() { return (Button) root.lookup("#backgroundMusicFloat"); }
    private static Node find(Node node, String selector) { return java.util.Objects.requireNonNull(node.lookup(selector)); }
    private static Button button(Node node, String text) {
        return node.lookupAll(".button").stream().filter(Button.class::isInstance).map(Button.class::cast)
                .filter(button -> text.equals(button.getText())).findFirst().orElseThrow();
    }

    private static void await(BooleanSupplier condition, Checked action) { await(condition, action, new AtomicInteger(200)); }
    private static void await(BooleanSupplier condition, Checked action, AtomicInteger remaining) {
        if (condition.getAsBoolean()) later(0, action);
        else if (remaining.getAndDecrement() > 0) later(60, () -> await(condition, action, remaining));
        else throw new AssertionError("UI state did not arrive. Card=" + card().title() + ", float="
                + (music() == null ? "absent" : effectivelyVisible(music()) + " " + music().getAccessibleText())
                + ", notification=" + root.lookup("#notificationButton").isVisible()
                + ", hiding=" + ((PclCard) root.lookup("#featureHideCard")).title());
    }

    private static void later(int milliseconds, Checked action) {
        var delay = new PauseTransition(Duration.millis(milliseconds));
        delay.setOnFinished(event -> {
            try { action.run(); } catch (Throwable failure) { failure.printStackTrace(); System.exit(1); }
        });
        delay.play();
    }

    private static void check(boolean condition, String detail) { if (!condition) throw new AssertionError(detail); }
    @FunctionalInterface private interface Checked { void run() throws Exception; }
}
