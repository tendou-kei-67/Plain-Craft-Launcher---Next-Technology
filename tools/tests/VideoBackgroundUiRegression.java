package io.pclnt.ui;

import io.pclnt.LauncherApp;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import javafx.application.Platform;
import javafx.fxml.FXMLLoader;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Label;
import javafx.scene.control.ToggleButton;
import javafx.scene.image.Image;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.scene.media.MediaPlayer;
import javafx.scene.media.MediaView;
import javafx.scene.shape.Rectangle;
import javafx.stage.Stage;
import javafx.stage.StageStyle;

/** Run with the path to a playable H.264 MP4 as the first argument. */
public final class VideoBackgroundUiRegression {
    private Stage stage;
    private Scene scene;
    private WindowAppearance appearance;
    private MediaView video;
    private Button refresh;
    private CheckBox pause;

    public static void main(String[] args) throws Exception {
        var data = Files.createTempDirectory(Path.of("target"), "video-background-ui-").toAbsolutePath();
        var pictures = Files.createDirectory(data.resolve("Pictures"));
        var source = Files.copy(Path.of(args[0]), pictures.resolve("背景 视频.mp4"));
        System.setProperty("pclnt.dataDir", data.toString());
        Platform.startup(() -> Platform.setImplicitExit(false));
        var regression = new VideoBackgroundUiRegression();
        try {
            regression.run(source);
        } finally {
            Platform.exit();
        }
    }

    private void run(Path source) throws Exception {
        var first = fx(() -> {
            var loader = new FXMLLoader(LauncherApp.class.getResource("/io/pclnt/ui/launcher.fxml"));
            scene = new Scene(loader.load(), 900, 550);
            scene.getStylesheets().add(LauncherApp.class.getResource("/io/pclnt/ui/launcher.css").toExternalForm());
            stage = new Stage(StageStyle.TRANSPARENT);
            stage.setOpacity(0);
            stage.setScene(scene);
            stage.getIcons().add(new Image(LauncherApp.class.getResourceAsStream("/io/pclnt/ui/pcl-icon-32.png")));
            var controller = (LauncherController) loader.getController();
            controller.showWindow(stage, new LauncherApp().getHostServices());
            var field = LauncherController.class.getDeclaredField("appearance");
            field.setAccessible(true);
            appearance = (WindowAppearance) field.get(controller);
            video = (MediaView) scene.lookup("#backgroundVideo");
            ((ToggleButton) scene.lookup("#settingsTab")).fire();
            return video.getMediaPlayer();
        });
        await(() -> first.getStatus() == MediaPlayer.Status.PLAYING, "Video did not start");
        await(() -> scene.lookup("#backgroundSettingsCard") != null, "Background settings did not open");
        var refreshed = fx(() -> {
            check(first.isMute() && first.getCycleCount() == MediaPlayer.INDEFINITE, "Video should loop silently");
            checkVideoSizing();
            var card = (PclCard) scene.lookup("#backgroundSettingsCard");
            var body = (VBox) card.lookup(".background-settings-body");
            check(body.getPadding().getLeft() == 25 && body.getPadding().getBottom() == 20, "Card insets");
            List<Double> heights = body.getChildren().stream().map(node -> ((Region) node).getHeight()).toList();
            check(heights.equals(List.of(28d, 22d, 22d, 22d, 22d, 35d)), "Card row heights: " + heights);
            pause = (CheckBox) body.getChildren().get(3);
            refresh = body.lookupAll(".button").stream().filter(Button.class::isInstance).map(Button.class::cast)
                    .filter(button -> button.getText().equals("刷新背景内容")).findFirst().orElseThrow();
            refresh.fire();
            check(video.getMediaPlayer() != first && first.getStatus() == MediaPlayer.Status.DISPOSED,
                    "Refreshing must dispose the previous player");
            check(!hasNotice("背景内容已刷新："), "Refresh reported success before the video was ready");
            return video.getMediaPlayer();
        });
        await(() -> refreshed.getStatus() == MediaPlayer.Status.PLAYING && hasNotice("背景内容已刷新：背景 视频.mp4"),
                "Refresh should play the video and report success");
        fx(() -> {
            appearance.setGaming(true);
            check(refresh.isDisabled(), "Refresh should be disabled during a game");
            return null;
        });
        await(() -> refreshed.getStatus() == MediaPlayer.Status.PAUSED, "Game should pause video");
        fx(() -> { pause.setSelected(false); return null; });
        await(() -> refreshed.getStatus() == MediaPlayer.Status.PLAYING && !refresh.isDisabled(),
                "Turning auto-pause off should resume video and enable refresh");
        fx(() -> { stage.setIconified(true); return null; });
        await(() -> refreshed.getStatus() == MediaPlayer.Status.PAUSED, "Minimize should pause even with auto-pause off");
        fx(() -> { stage.setIconified(false); return null; });
        await(() -> refreshed.getStatus() == MediaPlayer.Status.PLAYING, "Restoring window should resume video");
        MediaPlayer reopened = fx(() -> {
            stage.hide();
            check(refreshed.getStatus() == MediaPlayer.Status.DISPOSED && video.getMediaPlayer() == null,
                    "Hiding should release the player");
            stage.show();
            return video.getMediaPlayer();
        });
        await(() -> reopened != refreshed && reopened.getStatus() == MediaPlayer.Status.PLAYING,
                "Reopened window should create a fresh player");
        fx(() -> {
            stage.setWidth(1011);
            stage.setHeight(619);
            return null;
        });
        fx(() -> {
            scene.getRoot().layout();
            checkVideoSizing();
            appearance.clearPictures();
            check(reopened.getStatus() == MediaPlayer.Status.DISPOSED && !Files.exists(source), "Clear should release and delete video");
            check(appearance.pictureCount().get() == 0 && hasNotice("背景内容已清空！"), "Clear should update card and notify");
            stage.hide();
            return null;
        });
        System.out.println("Video background settings geometry, frame crop, refresh, game and window pause, and disposal passed");
    }

    private boolean hasNotice(String text) {
        return scene.getRoot().lookupAll(".notification-toast").stream().filter(Label.class::isInstance)
                .map(Label.class::cast).anyMatch(label -> label.getText().contains(text));
    }

    private void checkVideoSizing() {
        Region frame = (Region) scene.lookup("#frame");
        Region page = (Region) scene.lookup("#pageHost");
        var media = video.getMediaPlayer().getMedia();
        double scale = Math.max(page.getWidth() / media.getWidth(), frame.getHeight() / media.getHeight());
        check(Math.abs(video.getFitHeight() - scale * media.getHeight()) < 0.01, "Video must cover the full frame height");
        check(Math.abs(video.getFitWidth() - scale * media.getWidth()) < 0.01, "Video must retain its aspect ratio");
        check(((Rectangle) video.getParent().getClip()).getHeight() == page.getHeight(), "Clip should end at the content bounds");
    }

    private static void await(Callable<Boolean> predicate, String message) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!fx(predicate) && System.nanoTime() < deadline) Thread.sleep(50);
        check(fx(predicate), message);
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
