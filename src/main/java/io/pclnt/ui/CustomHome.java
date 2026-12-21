package io.pclnt.ui;

import java.io.IOException;
import java.io.StringReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.ResourceBundle;
import java.util.concurrent.CompletableFuture;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javafx.application.HostServices;
import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Hyperlink;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.scene.paint.CycleMethod;
import javafx.scene.paint.LinearGradient;
import javafx.scene.paint.Stop;
import javafx.geometry.Insets;
import org.w3c.dom.Element;
import org.xml.sax.InputSource;

import static io.pclnt.ui.LauncherController.*;

/** Renders the declarative subset of original PCL home pages on JavaFX. */
final class CustomHome {
    record Preset(int id, String title, String url) { }
    static final List<Preset> PRESETS = readPresets();
    private static final int MAX_BYTES = 2 * 1024 * 1024;
    private static final System.Logger LOG = System.getLogger(CustomHome.class.getName());

    private final AppearanceOptions options;
    private final BorderPane launch;
    private final HostServices links;
    private final java.util.function.Function<String, Button> helpRow;
    private HomeImages images;
    private HttpClient client;
    private CompletableFuture<?> pending;
    private long generation;
    private boolean loaded;

    CustomHome(AppearanceOptions options, BorderPane launch, HostServices links,
               java.util.function.Function<String, Button> helpRow) {
        this.options = options;
        this.launch = launch;
        this.links = links;
        this.helpRow = helpRow;
        options.homeType.addListener(observable -> loaded = false);
        options.homePreset.addListener(observable -> loaded = false);
        options.homeUrl.addListener(observable -> loaded = false);
    }

    void show() {
        if (!loaded) {
            refresh();
        }
    }

    void refresh() {
        long request = ++generation;
        loaded = true;
        if (images != null) images.close();
        if (pending != null) {
            pending.cancel(true);
        }
        switch (options.homeType.get()) {
            case 1 -> loadLocal();
            case 2 -> loadRemote(options.homeUrl.get(), request);
            case 3 -> {
                var preset = PRESETS.stream().filter(item -> item.id() == options.homePreset.get()).findFirst()
                        .orElse(PRESETS.getFirst());
                if (preset.id() <= 1) {
                    var refresh = new Button("刷新主页");
                    refresh.getStyleClass().add("outline-button");
                    UiMotion.installPress(refresh);
                    refresh.setOnAction(event -> refresh());
                    launch.setCenter(content(PclCard.fixed(preset.title(), label(
                            "为便于维护，开源内容中不包含百宝箱功能……", "card-text"), refresh)));
                } else {
                    loadRemote(preset.url(), request);
                }
            }
            default -> clear();
        }
    }

    void writeTutorial() throws IOException {
        Files.createDirectories(options.directory);
        try (var stream = CustomHome.class.getResourceAsStream("custom-home-example.xaml")) {
            if (stream == null) {
                throw new IOException("找不到内置教学文件");
            }
            Files.copy(stream, options.customHome(), StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private void loadLocal() {
        if (!Files.isRegularFile(options.customHome())) {
            clear();
            return;
        }
        try (var stream = Files.newInputStream(options.customHome())) {
            render(readLimited(stream), null);
        } catch (Exception exception) {
            showFailure(exception);
        }
    }

    private void loadRemote(String url, long request) {
        if (url.isBlank()) {
            clear();
            return;
        }
        URI address = webUri(url.strip());
        if (address == null) {
            launch.setCenter(content(card("无法加载主页", "请输入有效的 HTTP 或 HTTPS 地址。")));
            return;
        }
        launch.setCenter(content(card("主页", "正在加载主页……")));
        if (client == null) {
            client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8))
                    .followRedirects(HttpClient.Redirect.NORMAL).build();
        }
        record Document(String markup, URI origin) {}
        pending = CompletableFuture.supplyAsync(() -> {
            var fetch = HttpRequest.newBuilder(address).timeout(Duration.ofSeconds(12)).GET().build();
            try {
                var response = client.send(fetch, HttpResponse.BodyHandlers.ofInputStream());
                try (var stream = response.body()) {
                    if (response.statusCode() / 100 != 2) {
                        throw new IOException("HTTP " + response.statusCode());
                    }
                    return new Document(readLimited(stream), response.uri());
                }
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new java.util.concurrent.CompletionException(exception);
            } catch (IOException exception) {
                throw new java.util.concurrent.CompletionException(exception);
            }
        }).whenComplete((document, error) -> Platform.runLater(() -> {
            if (generation != request || !loaded) {
                return;
            }
            try {
                if (error != null) {
                    throw new IOException(error.getCause() == null ? error.getMessage() : error.getCause().getMessage());
                }
                render(document.markup(), document.origin());
            } catch (Exception exception) {
                showFailure(exception);
            }
        }));
    }

    private static String readLimited(java.io.InputStream stream) throws IOException {
        byte[] bytes = stream.readNBytes(MAX_BYTES + 1);
        if (bytes.length > MAX_BYTES) {
            throw new IOException("主页文件超过 2 MB");
        }
        String text = new String(bytes, StandardCharsets.UTF_8);
        return text.startsWith("\ufeff") ? text.substring(1) : text;
    }

    private void render(String markup, URI origin) throws Exception {
        if (markup.isBlank()) {
            clear();
            return;
        }
        var factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        var xml = markup.strip().replaceFirst("^<\\?xml[^?]+\\?>", "");
        var wrapped = "<home xmlns:local=\"urn:pcl\" xmlns:x=\"http://schemas.microsoft.com/winfx/2006/xaml\""
                + " xmlns:sys=\"urn:sys\" xmlns:core=\"urn:core\" xmlns:corewpf=\"urn:corewpf\">" + xml + "</home>";
        var root = factory.newDocumentBuilder().parse(new InputSource(new StringReader(wrapped))).getDocumentElement();
        images = new HomeImages(options.directory, origin);
        var children = renderChildren(root, 0);
        var scroll = content(children.toArray(Node[]::new));
        ((VBox) scroll.getContent()).setSpacing(0);
        launch.setCenter(scroll);
    }

    private List<Node> renderChildren(Element parent, int depth) {
        var children = new ArrayList<Node>();
        if (depth >= 35) {
            return children;
        }
        for (var node = parent.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (node instanceof Element element) {
                if ("Collapsed".equalsIgnoreCase(element.getAttribute("Visibility"))) continue;
                var view = renderElement(element, depth + 1);
                if (view != null) {
                    boolean overlay = switch (parent.getLocalName()) {
                        case "Grid", "MyCard", "Border" -> true;
                        default -> false;
                    };
                    var alignment = alignment(element, overlay);
                    if (view instanceof Region region) {
                        double width = number(element.getAttribute("Width"), -1);
                        double height = number(element.getAttribute("Height"), -1);
                        if (width > 0) {
                            region.setPrefWidth(width);
                            region.setMaxWidth(width);
                        }
                        if (height > 0) {
                            region.setPrefHeight(height);
                            region.setMaxHeight(height);
                        }
                        if (!overlay && alignment != Pos.TOP_LEFT
                                && !"Horizontal".equalsIgnoreCase(parent.getAttribute("Orientation"))
                                && !"WrapPanel".equals(parent.getLocalName())) {
                            var box = new StackPane(view);
                            box.setAlignment(alignment);
                            view = box;
                        }
                    }
                    var margin = insets(element.getAttribute("Margin"));
                    if (parent.getLocalName().equals("MyCard") && !parent.getAttribute("Title").isBlank()
                            && margin.getTop() >= PclCard.HEADER_HEIGHT) {
                        margin = new Insets(margin.getTop() - PclCard.HEADER_HEIGHT, margin.getRight(),
                                margin.getBottom(), margin.getLeft());
                    }
                    VBox.setMargin(view, margin);
                    FlowPane.setMargin(view, margin);
                    StackPane.setMargin(view, margin);
                    StackPane.setAlignment(view, alignment);
                    children.add(view);
                }
            }
        }
        return children;
    }

    private static Pos alignment(Element element, boolean overlay) {
        String x = element.getAttribute("HorizontalAlignment"), y = element.getAttribute("VerticalAlignment");
        boolean centerX = "Center".equalsIgnoreCase(x) || x.isBlank() && element.hasAttribute("Width");
        // Grid centers an explicit height in the space remaining after margins.
        boolean centerY = overlay && ("Center".equalsIgnoreCase(y) || y.isBlank() && element.hasAttribute("Height"));
        if (overlay && "Bottom".equalsIgnoreCase(y)) {
            return centerX ? Pos.BOTTOM_CENTER : "Right".equalsIgnoreCase(x) ? Pos.BOTTOM_RIGHT : Pos.BOTTOM_LEFT;
        }
        if (centerY) return centerX ? Pos.CENTER : "Right".equalsIgnoreCase(x) ? Pos.CENTER_RIGHT : Pos.CENTER_LEFT;
        return centerX ? Pos.TOP_CENTER : "Right".equalsIgnoreCase(x) ? Pos.TOP_RIGHT : Pos.TOP_LEFT;
    }

    private Node renderElement(Element element, int depth) {
        String title = element.getAttribute("Title");
        String text = first(element.getAttribute("Text"), title, element.getAttribute("Content"));
        return switch (element.getLocalName()) {
            case "MyCard" -> {
                // PCL's MyCard derives from Grid. Its direct children share the same origin.
                var body = new StackPane();
                body.getStyleClass().add("home-preset-body");
                body.getChildren().addAll(renderChildren(element, depth));
                String collapsed = first(element.getAttribute("IsSwapped"), element.getAttribute("IsSwaped"));
                boolean foldable = "true".equalsIgnoreCase(element.getAttribute("CanSwap"));
                var card = foldable ? PclCard.foldable(title, body, !"true".equalsIgnoreCase(collapsed))
                        : PclCard.fixedBody(title, body);
                if ("true".equalsIgnoreCase(element.getAttribute("SwapLogoRight"))) card.pointRightWhenCollapsed();
                if (!foldable && "打开网页".equals(element.getAttribute("EventType"))) {
                    var address = webUri(element.getAttribute("EventData"));
                    if (address != null) {
                        card.setCursor(javafx.scene.Cursor.HAND);
                        card.setOnMouseClicked(event -> {
                            if (event.isStillSincePress() && event.getButton() == javafx.scene.input.MouseButton.PRIMARY) {
                                links.showDocument(address.toASCIIString());
                            }
                        });
                    }
                }
                yield card;
            }
            case "MyHint" -> {
                String value = first(text, element.getTextContent().strip());
                if (value.isBlank()) yield null;
                var banner = new StackPane(label(value, "home-hint-text"));
                banner.setAlignment(javafx.geometry.Pos.CENTER_LEFT);
                banner.getStyleClass().add("home-hint");
                String theme = element.getAttribute("Theme");
                if (theme.equalsIgnoreCase("Red") || "true".equalsIgnoreCase(element.getAttribute("IsWarn"))) {
                    banner.getStyleClass().add("home-hint-red");
                } else if (theme.equalsIgnoreCase("Yellow")) {
                    banner.getStyleClass().add("home-hint-yellow");
                }
                yield banner;
            }
            case "TextBlock", "Label" -> {
                String value = first(text, element.getTextContent().strip());
                var line = label(value, "card-text");
                line.setMinWidth(0);
                line.setWrapText(element.getAttribute("TextWrapping").startsWith("Wrap"));
                styleText(line, element);
                double height = number(element.getAttribute("LineHeight"), 0);
                if (height > 0) line.setLineSpacing(Math.max(0, height - 16));
                yield value.isBlank() ? null : line;
            }
            case "MyListItem", "MyButton", "MyTextButton", "MyIconButton", "MyIconTextButton" -> action(element, text);
            case "Image", "MyImage" -> {
                String source = element.getAttribute("Source");
                yield source.isBlank() ? null : new HomePicture(images, element, element, source, false);
            }
            case "StackPanel", "WrapPanel" -> {
                var nodes = renderChildren(element, depth);
                if (element.getLocalName().equals("WrapPanel") || "Horizontal".equalsIgnoreCase(element.getAttribute("Orientation"))) {
                    var row = new FlowPane();
                    row.setAlignment(alignment(element, false));
                    row.getChildren().setAll(nodes);
                    yield row;
                }
                yield new VBox(0, nodes.toArray(Node[]::new));
            }
            case "Rectangle" -> rectangle(element);
            case "Grid", "Border" -> {
                var layers = renderChildren(element, depth);
                for (var node = element.getFirstChild(); node != null; node = node.getNextSibling()) {
                    if (!(node instanceof Element property) || !property.getLocalName().endsWith(".Background")) continue;
                    var brushes = property.getElementsByTagNameNS("*", "ImageBrush");
                    if (brushes.item(0) instanceof Element brush && brush.hasAttribute("ImageSource")) {
                        layers.addFirst(new HomePicture(images, element, brush, brush.getAttribute("ImageSource"), false));
                    }
                }
                yield new StackPane(layers.toArray(Node[]::new));
            }
            case "DockPanel", "ScrollViewer" -> new VBox(0, renderChildren(element, depth).toArray(Node[]::new));
            default -> null;
        };
    }

    // A number of PCL feeds place white headings over a Rectangle.Fill gradient.
    private static Node rectangle(Element element) {
        var panel = new Region();
        panel.setMinSize(0, 0);
        panel.setMouseTransparent(true);
        var stops = new ArrayList<Stop>();
        var nodes = element.getElementsByTagNameNS("*", "GradientStop");
        for (int i = 0; i < nodes.getLength(); i++) {
            var stop = (Element) nodes.item(i);
            String color = color(stop.getAttribute("Color"));
            if (!color.isEmpty()) stops.add(new Stop(number(stop.getAttribute("Offset"), 0), Color.web(color)));
        }
        var fill = color(element.getAttribute("Fill"));
        if (!stops.isEmpty()) {
            var brush = (Element) element.getElementsByTagNameNS("*", "LinearGradientBrush").item(0);
            String[] start = brush == null ? new String[0] : brush.getAttribute("StartPoint").split(",");
            String[] end = brush == null ? new String[0] : brush.getAttribute("EndPoint").split(",");
            panel.setBackground(javafx.scene.layout.Background.fill(new LinearGradient(
                    start.length == 2 ? number(start[0], 0) : 0, start.length == 2 ? number(start[1], 0) : 0,
                    end.length == 2 ? number(end[0], 1) : 1, end.length == 2 ? number(end[1], 1) : 1,
                    true, CycleMethod.NO_CYCLE, stops)));
        } else if (!fill.isEmpty()) {
            panel.setBackground(javafx.scene.layout.Background.fill(Color.web(fill)));
        }
        return panel;
    }

    private Node action(Element element, String text) {
        String type = first(element.getAttribute("EventType"), element.getAttribute("local:CustomEventService.EventType"));
        String data = first(element.getAttribute("EventData"), element.getAttribute("local:CustomEventService.EventData"));
        if ("打开帮助".equals(type) && "MyListItem".equals(element.getLocalName())) {
            var row = helpRow.apply(data.replace('\\', '/'));
            if (row != null) return row;
        }
        if (text.isBlank()) {
            text = type;
        }
        var action = switch (type) {
            case "打开网页" -> {
                URI uri = webUri(data);
                yield uri == null ? null : (Runnable) () -> links.showDocument(uri.toASCIIString());
            }
            case "刷新主页" -> (Runnable) this::refresh;
            case "复制文本" -> (Runnable) () -> {
                var content = new ClipboardContent();
                content.putString(data);
                Clipboard.getSystemClipboard().setContent(content);
            };
            case "弹出窗口" -> (Runnable) () -> {
                var parts = data.split("\\|", 2);
                PclDialogs.message(launch, parts.length == 2 ? parts[0] : "主页",
                        parts[parts.length - 1].replace("\\n", "\n"), false);
            };
            default -> null;
        };
        if ("MyListItem".equals(element.getLocalName())) {
            var captions = new VBox(2, label(text, "card-text"));
            String info = element.getAttribute("Info");
            if (!info.isBlank()) captions.getChildren().add(label(info, "help-row-description"));
            var graphic = new HBox(10);
            graphic.setAlignment(Pos.CENTER_LEFT);
            String logo = element.getAttribute("Logo");
            if (!logo.isBlank()) graphic.getChildren().add(new HomePicture(images, element, element, logo, true));
            graphic.getChildren().add(captions);
            if (action == null) return graphic;
            var row = new Button(null, graphic);
            row.setAccessibleText(text);
            row.setMaxWidth(Double.MAX_VALUE);
            row.getStyleClass().add("help-row");
            row.setOnAction(event -> action.run());
            row.setOnMouseClicked(event -> event.consume());
            return row;
        }
        if ("MyTextButton".equals(element.getLocalName()) && action != null) {
            var link = new Hyperlink(text);
            link.getStyleClass().add("about-link");
            link.setPadding(Insets.EMPTY);
            styleText(link, element);
            link.setOnAction(event -> action.run());
            link.setOnMouseClicked(event -> event.consume());
            return link;
        }
        if (action == null && !type.isBlank()) {
            return text.isBlank() ? null : label(text, "card-text");
        }
        var button = new Button(text);
        button.getStyleClass().addAll("outline-button", "home-preset-button");
        if ("Highlight".equalsIgnoreCase(element.getAttribute("ColorType"))) button.getStyleClass().add("accent-button");
        if ("Red".equalsIgnoreCase(element.getAttribute("ColorType"))) button.getStyleClass().add("danger-button");
        double minWidth = number(element.getAttribute("MinWidth"), 0);
        if (minWidth > 0) button.setMinWidth(minWidth);
        var padding = element.getAttribute("Padding");
        if (!padding.isBlank()) button.setPadding(insets(padding));
        UiMotion.installPress(button);
        if (action != null) button.setOnAction(event -> action.run());
        button.setOnMouseClicked(event -> event.consume());
        return button;
    }

    private static void styleText(javafx.scene.control.Labeled line, Element element) {
        var style = new StringBuilder();
        double size = number(element.getAttribute("FontSize"), 0);
        if (size > 0 && size <= 128) style.append("-fx-font-size: ").append(size).append("px;");
        if ("Bold".equalsIgnoreCase(element.getAttribute("FontWeight"))) style.append("-fx-font-weight: bold;");
        String foreground = element.getAttribute("Foreground").strip();
        if (foreground.equals("{DynamicResource ColorBrush2}")) {
            style.append("-fx-text-fill: -blue;");
        } else if (!color(foreground).isEmpty()) {
            style.append("-fx-text-fill: ").append(color(foreground)).append(';');
        }
        if (!style.isEmpty()) line.setStyle(style.toString());
    }

    private static String color(String value) {
        if (!value.matches("#([a-fA-F0-9]{3}|[a-fA-F0-9]{6}|[a-fA-F0-9]{8})")) return "";
        return value.length() == 9 ? "#" + value.substring(3) + value.substring(1, 3) : value;
    }

    private static Insets insets(String raw) {
        var values = raw.strip().split("[,\\s]+");
        double left = number(values[0], 0);
        return switch (values.length) {
            case 1 -> new Insets(left);
            case 2 -> new Insets(number(values[1], 0), left, number(values[1], 0), left);
            case 4 -> new Insets(number(values[1], 0), number(values[2], 0), number(values[3], 0), left);
            default -> Insets.EMPTY;
        };
    }

    static double number(String raw, double fallback) {
        try {
            double value = Double.parseDouble(raw);
            return Double.isFinite(value) && Math.abs(value) <= 4096 ? value : fallback;
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    private void showFailure(Exception exception) {
        LOG.log(System.Logger.Level.DEBUG, "Unable to load custom home", exception);
        launch.setCenter(content(card("无法加载主页", first(exception.getMessage(), "请检查主页文件。"))));
    }

    private void clear() {
        var empty = new Region();
        empty.getStyleClass().add("home-background");
        launch.setCenter(empty);
    }

    private static URI webUri(String address) {
        try {
            var uri = URI.create(address);
            if (uri.getHost() != null && ("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))) {
                return uri;
            }
        } catch (IllegalArgumentException ignored) {
            // A non-web URI is not a homepage network source.
        }
        return null;
    }

    private static String first(String... values) {
        for (var value : values) {
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        return "";
    }

    private static List<Preset> readPresets() {
        var catalog = ResourceBundle.getBundle("io.pclnt.ui.home-presets");
        return catalog.keySet().stream().map(key -> {
            var fields = catalog.getString(key).split("\\|", 2);
            return new Preset(Integer.parseInt(key), fields[0], fields[1]);
        }).sorted(Comparator.comparingInt(Preset::id)).toList();
    }
}
