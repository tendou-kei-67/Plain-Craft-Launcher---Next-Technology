package io.pclnt.ui;

import io.pclnt.Main;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.ThreadLocalRandom;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Label;
import javafx.scene.control.OverrunStyle;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.shape.SVGPath;

/** PCL-CE PageLaunchLeft.PanLaunchingHint and PageLaunchRight.GetRandomHint(true, true). */
final class LaunchTrivia extends StackPane {
    private static final System.Logger LOG = System.getLogger(LaunchTrivia.class.getName());

    LaunchTrivia(String tip) {
        getStyleClass().add("launch-trivia");
        setAlignment(Pos.TOP_CENTER);
        setPrefWidth(260);
        var border = new Region();
        border.getStyleClass().add("launch-trivia-border");
        border.setOpacity(.5);
        setMargin(border, new Insets(8, 0, 0, 0));
        // Leave a 72 px gap for the title without painting over the wallpaper.
        var clip = new SVGPath();
        clip.setContent("M0 0 H94 V10 H166 V0 H260 V100 H0 Z");
        border.setClip(clip);
        var title = new Label("你知道吗");
        title.setOpacity(.5);
        var text = LauncherController.label(tip, "launch-trivia-text");
        text.setMaxHeight(54);
        text.setTextOverrun(OverrunStyle.ELLIPSIS);
        setMargin(text, new Insets(21, 11, 10, 11));
        getChildren().addAll(border, title, text);
    }

    static String choose() {
        Path base = Path.of("").toAbsolutePath();
        try {
            var source = Main.class.getProtectionDomain().getCodeSource();
            if (source != null) {
                var jar = Path.of(source.getLocation().toURI());
                if (Files.isRegularFile(jar)) base = jar.getParent();
            }
        } catch (URISyntaxException | IllegalArgumentException ignored) {
            // A non-file class loader has no launcher directory. Use the working directory.
        }
        return choose(base.resolve("PCL").resolve("hints.txt"));
    }

    static String choose(Path external) {
        if (Files.isRegularFile(external)) {
            try (var input = Files.newBufferedReader(external, StandardCharsets.UTF_8)) {
                String tip = pick(input);
                if (!tip.isEmpty()) return tip;
            } catch (IOException ex) {
                LOG.log(System.Logger.Level.WARNING, "无法读取 " + external + "，改用内置启动提示", ex);
            }
        }
        try (var input = LaunchTrivia.class.getResourceAsStream("launch-trivia.txt")) {
            if (input == null) return "";
            try (var reader = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8))) {
                return pick(reader);
            }
        } catch (IOException ex) {
            LOG.log(System.Logger.Level.WARNING, "无法读取内置启动提示", ex);
            return "";
        }
    }

    private static String pick(BufferedReader reader) throws IOException {
        // Sample uniformly without retaining the entire external file. Prefer lines under 50 characters.
        String selected = "";
        int count = 0;
        boolean shortOnly = false;
        for (String line; (line = reader.readLine()) != null; ) {
            if (line.startsWith("\uFEFF")) line = line.substring(1);
            line = line.strip();
            if (line.isEmpty()) continue;
            if (line.length() < 50 && !shortOnly) {
                shortOnly = true;
                count = 0;
            }
            if (shortOnly && line.length() >= 50) continue;
            if (ThreadLocalRandom.current().nextInt(++count) == 0) selected = line;
        }
        return selected;
    }
}
