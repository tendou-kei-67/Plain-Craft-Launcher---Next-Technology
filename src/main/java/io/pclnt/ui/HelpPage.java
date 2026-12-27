package io.pclnt.ui;

import java.io.IOException;
import java.net.URI;
import java.net.HttpURLConnection;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import javafx.application.HostServices;
import javafx.beans.binding.BooleanExpression;
import javafx.concurrent.Task;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Hyperlink;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextField;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import org.w3c.dom.Element;
import org.xml.sax.SAXException;

import static io.pclnt.ui.LauncherController.*;

final class HelpPage {
    private static final System.Logger LOG = System.getLogger(HelpPage.class.getName());
    private static final int MAX_IMAGE_BYTES = 8 * 1024 * 1024;
    private static final java.util.concurrent.Executor IMAGE_LOADERS = Executors.newFixedThreadPool(4, Thread.ofVirtual().factory());
    private final HostServices links;
    private final Consumer<Article> showArticle;
    private final Runnable backToIndex;
    private final TextField search = new TextField();
    private final VBox results = new VBox(15);
    private final ScrollPane index;
    private Map<String, Element> topics;

    record Article(String title, ScrollPane view, Runnable back) {}

    HelpPage(HostServices links, Consumer<Article> showArticle, Runnable backToIndex) {
        this.links = links;
        this.showArticle = showArticle;
        this.backToIndex = backToIndex;
        search.setPromptText("搜索帮助");
        search.setAccessibleText("搜索帮助");
        search.getStyleClass().addAll("account-input", "help-search");
        search.textProperty().addListener((observable, before, after) -> updateResults());
        index = scroll(PillSearch.wrap(search), results);
    }

    void show(ViewTransition pages) {
        if (topics == null) reload();
        if (results.getChildren().isEmpty()) updateResults();
        pages.show(index);
    }

    Button homeRow(String id) {
        if (topics == null) reload();
        var topic = topics.get(id);
        return topic == null ? null : row(topic);
    }

    void refresh(ViewTransition pages) {
        reload();
        search.clear();
        updateResults();
        index.setVvalue(0);
        show(pages);
    }

    private void reload() {
        try (var source = HelpPage.class.getResourceAsStream("help/catalog.xml")) {
            if (source == null) {
                throw new IOException("Missing help/catalog.xml");
            }
            var factory = DocumentBuilderFactory.newInstance();
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            var catalog = factory.newDocumentBuilder().parse(source).getDocumentElement();
            topics = new LinkedHashMap<>();
            for (var topic : children(catalog)) {
                topics.put(topic.getAttribute("id"), topic);
            }
        } catch (IOException | ParserConfigurationException | SAXException exception) {
            topics = Map.of();
            LOG.log(System.Logger.Level.WARNING, "Could not load the bundled help catalog", exception);
        }
    }

    private void updateResults() {
        results.getChildren().clear();
        if (topics.isEmpty()) {
            results.getChildren().add(card("无法加载帮助", "请使用侧栏的刷新按钮重试。"));
            return;
        }

        String query = search.getText().strip().toLowerCase(Locale.ROOT);
        if (!query.isEmpty()) {
            var rows = new VBox(3);
            for (var topic : topics.values()) {
                String searchable = String.join(" ", topic.getAttribute("title"), topic.getAttribute("description"),
                        topic.getAttribute("keywords"), topic.getAttribute("categories")).toLowerCase(Locale.ROOT);
                if (!"false".equals(topic.getAttribute("searchable"))
                        && Arrays.stream(query.split("\\s+")).allMatch(searchable::contains)) {
                    rows.getChildren().add(row(topic));
                }
            }
            results.getChildren().add(rows.getChildren().isEmpty() ? card("无搜索结果", "试试其他关键词。")
                    : category("搜索结果", rows, true));
            index.setVvalue(0);
            return;
        }

        var categories = new LinkedHashMap<String, VBox>();
        categories.put("指南", new VBox(3));
        for (var topic : topics.values()) {
            for (var name : topic.getAttribute("categories").split("\\|")) {
                if (!name.isBlank()) {
                    categories.computeIfAbsent(name, ignored -> new VBox(3)).getChildren().add(row(topic));
                }
            }
        }
        categories.forEach((name, rows) -> {
            if (!rows.getChildren().isEmpty()) {
                results.getChildren().add(category(name, rows, name.equals("指南")));
            }
        });
    }

    private Button row(Element topic) {
        String title = topic.getAttribute("title");
        String description = topic.getAttribute("description");
        var heading = new Label(title);
        var summary = new Label(description);
        summary.getStyleClass().add("help-row-description");
        var captions = new VBox(2, heading, summary);
        captions.setAlignment(Pos.CENTER_LEFT);
        captions.setMinWidth(0);
        HBox.setHgrow(captions, Priority.ALWAYS);
        var graphic = new HBox(10, icon(topic.getAttribute("icon")), captions);
        graphic.setAlignment(Pos.CENTER_LEFT);
        var button = new Button(null, graphic);
        button.setAccessibleText(title + " " + description);
        button.setMaxWidth(Double.MAX_VALUE);
        button.getStyleClass().add("help-row");
        button.setOnAction(event -> open(topic, backToIndex));
        return button;
    }

    private void open(Element topic, Runnable back) {
        String url = topic.getAttribute("url");
        if (!url.isBlank()) {
            openWeb(url);
            return;
        }
        var article = new Article(topic.getAttribute("title"), scroll(), back);
        article.view().setId("helpArticle");
        var blocks = (VBox) article.view().getContent();
        Runnable returnToArticle = () -> showArticle.accept(article);
        for (var block : children(topic)) {
            blocks.getChildren().add(render(block, returnToArticle, blocks.visibleProperty()));
        }
        showArticle.accept(article);
    }

    private Node render(Element block, Runnable returnToArticle, BooleanExpression shown) {
        String title = block.getAttribute("title");
        String value = block.getTextContent();
        return switch (block.getTagName()) {
            case "section" -> {
                var body = new VBox(7);
                var sectionShown = shown.and(body.visibleProperty());
                for (var item : children(block)) {
                    body.getChildren().add(render(item, returnToArticle, sectionShown));
                }
                if (title.isBlank()) {
                    yield body;
                }
                yield block.hasAttribute("expanded") ? category(title, body, !"false".equals(block.getAttribute("expanded")))
                        : PclCard.fixed(title, body);
            }
            case "link" -> link(title, () -> openWeb(value));
            case "image" -> illustration(block, value, shown);
            case "topic" -> {
                var target = topics.get(value);
                yield target == null ? label(title, "card-text")
                        : link(title.isBlank() ? target.getAttribute("title") : title, () -> open(target, returnToArticle));
            }
            case "copy" -> link(title, () -> {
                var content = new ClipboardContent();
                content.putString(value);
                Clipboard.getSystemClipboard().setContent(content);
            });
            case "hint" -> label(value, "help-hint");
            default -> label(value, "card-text");
        };
    }

    private void openWeb(String url) {
        try {
            var uri = URI.create(url);
            if (uri.getHost() != null && ("https".equalsIgnoreCase(uri.getScheme())
                    || "http".equalsIgnoreCase(uri.getScheme()))) {
                links.showDocument(uri.toASCIIString());
            }
        } catch (IllegalArgumentException exception) {
            LOG.log(System.Logger.Level.WARNING, "Invalid link in the bundled help catalog", exception);
        }
    }

    private static Hyperlink link(String title, Runnable open) {
        var link = new Hyperlink(title);
        link.getStyleClass().add("about-link");
        link.setWrapText(true);
        link.setOnAction(event -> open.run());
        return link;
    }

    private static ImageView icon(String name) {
        var asset = HelpPage.class.getResource("help/" + name);
        var image = new ImageView(asset == null ? null : new Image(asset.toExternalForm()));
        image.setFitWidth(28);
        image.setFitHeight(28);
        image.setPreserveRatio(true);
        image.setSmooth(false);
        return image;
    }

    private static Node illustration(Element block, String source, BooleanExpression shown) {
        var box = new javafx.scene.layout.StackPane();
        box.getStyleClass().add("help-illustration");
        box.setAlignment(switch (block.getAttribute("HorizontalAlignment")) {
            case "Left" -> Pos.CENTER_LEFT;
            case "Right" -> Pos.CENTER_RIGHT;
            default -> Pos.CENTER;
        });
        source = source.strip();
        boolean remote = source.startsWith("https://") || source.startsWith("http://");
        var asset = remote ? null : HelpPage.class.getResource("help/" + source);
        double width = dimension(block, "Width", dimension(block, "MaxWidth", Double.MAX_VALUE));
        double height = dimension(block, "Height", dimension(block, "MaxHeight", Double.MAX_VALUE));
        var view = new ImageView();
        view.setPreserveRatio(true);
        view.setSmooth(true);
        box.setMinWidth(0);
        view.fitWidthProperty().bind(javafx.beans.binding.Bindings.createDoubleBinding(() -> view.getImage() == null ? 0
                : Math.min(box.getWidth(), Math.min(view.getImage().getWidth(), width)), box.widthProperty(), view.imageProperty()));
        view.setFitHeight(height == Double.MAX_VALUE ? 0 : height);
        var progress = new javafx.scene.control.ProgressIndicator();
        progress.setMaxSize(24, 24);
        progress.managedProperty().bind(progress.visibleProperty());
        var error = label("配图加载失败", "help-row-description");
        error.setVisible(false);
        error.managedProperty().bind(error.visibleProperty());
        box.getChildren().addAll(view, progress, error);
        if (remote) {
            String imageSource = source;
            var load = new Task<Image>() {
                @Override protected Image call() throws IOException { return loadRemoteImage(imageSource); }
            };
            load.setOnSucceeded(event -> {
                view.setImage(load.getValue());
                progress.setVisible(false);
            });
            load.setOnFailed(event -> {
                progress.setVisible(false);
                error.setVisible(true);
            });
            Runnable submit = new Runnable() {
                private boolean submitted;

                @Override public void run() {
                    if (!submitted && box.getScene() != null && shown.get()) {
                        submitted = true;
                        IMAGE_LOADERS.execute(load);
                    }
                }
            };
            shown.addListener(ignored -> submit.run());
            box.sceneProperty().addListener(ignored -> submit.run());
        } else {
            var image = asset == null ? null : new Image(asset.toExternalForm());
            if (image != null && !image.isError()) view.setImage(image);
            else error.setVisible(true);
            progress.setVisible(false);
        }
        return box;
    }

    static Image loadRemoteImage(String source) throws IOException {
        // The legacy help catalog contains HTTP Bilibili links whose CDN also serves HTTPS.
        URI uri = URI.create(source.replaceFirst("^http://(i[0-9]+\\.hdslb\\.com/)", "https://$1"));
        var connection = (HttpURLConnection) uri.toURL().openConnection();
        connection.setConnectTimeout(5_000);
        connection.setReadTimeout(8_000);
        try {
            if (connection.getResponseCode() != 200) throw new IOException("HTTP " + connection.getResponseCode());
            if (connection.getContentLengthLong() > MAX_IMAGE_BYTES) throw new IOException("配图文件过大");
            try (var stream = connection.getInputStream()) {
                var bytes = stream.readNBytes(MAX_IMAGE_BYTES + 1);
                if (bytes.length > MAX_IMAGE_BYTES) throw new IOException("配图文件过大");
                return ResourceIconImages.decode(bytes, 1600);
            }
        } finally {
            connection.disconnect();
        }
    }

    private static double dimension(Element block, String name, double fallback) {
        try {
            double value = Double.parseDouble(block.getAttribute(name));
            return Double.isFinite(value) && value > 0 ? value : fallback;
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    private static PclCard category(String title, VBox body, boolean expanded) {
        var pane = PclCard.foldable(title, body, expanded);
        pane.getStyleClass().add("help-category");
        pane.setExpanded(expanded);
        return pane;
    }

    private static ScrollPane scroll(Node... children) {
        var scroll = content(children);
        scroll.getStyleClass().addAll("about-scroll", "help-scroll");
        return scroll;
    }

    private static List<Element> children(Element parent) {
        var elements = new ArrayList<Element>();
        for (var node = parent.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (node instanceof Element element) {
                elements.add(element);
            }
        }
        return elements;
    }
}
