package io.pclnt.ui;

import io.pclnt.minecraft.*;
import java.net.*;
import java.net.http.*;
import java.nio.file.*;
import java.time.OffsetDateTime;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import java.util.stream.Stream;
import javax.net.ssl.SSLSession;
import javafx.animation.*;
import javafx.application.Platform;
import javafx.scene.*;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.stage.Stage;
import javafx.util.Duration;

public final class LiteLoaderUiRegression {
    static BorderPane frame; static Stage stage; static VanillaDownloadPage page;
    static Fixture http; static long deadline;
    static VanillaInstaller.Instance installedCleanroom;
    static void check(boolean value,String message) { if (!value) throw new AssertionError(message); }
    static Stream<Node> nodes(Node node) {
        return node instanceof Parent p ? Stream.concat(Stream.of(node),p.getChildrenUnmodifiable().stream().flatMap(LiteLoaderUiRegression::nodes)) : Stream.of(node);
    }
    static void later(int ms,Runnable action) {
        var pause = new PauseTransition(Duration.millis(ms)); pause.setOnFinished(event -> {
            try { action.run(); } catch (Throwable failure) { failure.printStackTrace(); System.exit(1); }
        }); pause.play();
    }
    static void await(BooleanSupplier test,Runnable done) {
        if (test.getAsBoolean()) done.run();
        else if (System.nanoTime() > deadline) throw new AssertionError("UI request did not complete");
        else later(50,() -> await(test,done));
    }
    static PclCard card(String title) { return nodes(frame).filter(PclCard.class::isInstance).map(PclCard.class::cast).filter(item -> item.title().equals(title)).findFirst().orElseThrow(); }
    static Button clear(String name) { return nodes(frame).filter(Button.class::isInstance).map(Button.class::cast).filter(button -> ("取消安装 " + name).equals(button.getAccessibleText())).findFirst().orElseThrow(); }
    static Button row(PclCard card,String prefix) { return nodes(card).filter(Button.class::isInstance).map(Button.class::cast).filter(button -> button.getAccessibleText() != null && button.getAccessibleText().startsWith(prefix)).findFirst().orElseThrow(); }
    static void show(String id) {
        try {
            var method = VanillaDownloadPage.class.getDeclaredMethod("showInstall",VanillaCatalog.Version.class); method.setAccessible(true);
            method.invoke(page,new VanillaCatalog.Version(id,VanillaCatalog.Category.RELEASE,OffsetDateTime.parse("2017-09-18T00:00:00Z"),URI.create("https://fixture.invalid/version.json"),"0".repeat(40)));
        } catch (ReflectiveOperationException failure) { throw new RuntimeException(failure); }
    }
    public static void main(String[] args) throws Exception {
        String index = Files.readString(Path.of(args[0],"versions.json"));
        System.setProperty("pclnt.dataDir",Files.createTempDirectory(Path.of("target"),"liteloader-ui-").toAbsolutePath().toString());
        Platform.startup(() -> later(10,() -> start(index)));
    }
    static void start(String index) {
        try {
            frame = new BorderPane(); frame.setId("frame"); frame.getStyleClass().add("launcher");
            stage = new Stage(); stage.setOpacity(0); var scene = new Scene(frame,860,650);
            scene.getStylesheets().add(LiteLoaderUiRegression.class.getResource("launcher.css").toExternalForm()); stage.setScene(scene);
            http = new Fixture(index); var options = new AppearanceOptions();
            var game = Files.createTempDirectory(Path.of("target"),"liteloader-ui-game-").toAbsolutePath().normalize();
            Files.createDirectories(game.resolve("versions/1.12.2"));
            Path existing = Files.createDirectories(game.resolve("versions/RenamedCleanroom"));
            Files.writeString(existing.resolve("RenamedCleanroom.json"), """
                    {"id":"RenamedCleanroom","mainClass":"top.outlands.foundation.boot.Foundation",
                     "libraries":[{"name":"com.cleanroommc:cleanroom:0.7.16-alpha:universal"}]}
                    """);
            installedCleanroom = new VanillaInstaller.Instance("RenamedCleanroom", existing);
            page = new VanillaDownloadPage(http,new VanillaInstaller(http,game),options,
                    new Notifications(frame,new Button()),ignored -> {},() -> false,new TaskMonitor(options),() -> {},
                    OptiFabricRegression.resources(http,"a".repeat(40),1));
            var field = VanillaDownloadPage.class.getDeclaredField("view"); field.setAccessible(true); frame.setCenter((Node)field.get(page));
            show("1.12.2"); stage.show(); deadline = System.nanoTime() + java.time.Duration.ofSeconds(15).toNanos();
            await(() -> nodes(card("LiteLoader")).anyMatch(node -> node instanceof Button button && button.getAccessibleText() != null && button.getAccessibleText().startsWith("1.12.2 ")),
                    LiteLoaderUiRegression::selectLite);
        } catch (Exception failure) { throw new RuntimeException(failure); }
    }
    static void selectLite() {
        var name = (TextField) frame.lookup("#installVersionName");
        var install = (Button) frame.lookup(".floating-pill");
        var error = (Label) frame.lookup(".install-name-error .home-hint-text");
        check(name.getText().equals("1.12.2") && install.isDisabled()
                && error.getText().equals("不可与现有文件夹重名！"), "Initial name conflict not shown");
        var lite = card("LiteLoader"); double closed = lite.getHeight();
        ((Button)lite.lookup(".pcl-card-toggle")).fire();
        check(lite.getHeight() == closed,"Card jumped directly to expanded height");
        later(300,() -> {
            check(lite.getHeight() > closed + 30,"LiteLoader card did not animate open");
            row(lite,"1.12.2 ").fire();
            check(name.getText().equals("1.12.2-LiteLoader") && !install.isDisabled()
                    && !error.getParent().isManaged(), "Automatic name or collapsed error failed");
            later(300,() -> {
                check(clear("LiteLoader").isVisible() && Math.abs(lite.getHeight()-closed) < 1,"Selection did not collapse LiteLoader card");
                check(nodes(lite).filter(javafx.scene.image.ImageView.class::isInstance).map(javafx.scene.image.ImageView.class::cast)
                        .anyMatch(image -> image.getImage() != null && image.getImage().getUrl().endsWith("/Egg.png")),"Original egg artwork missing");
                var forge = card("Forge"); ((Button)forge.lookup(".pcl-card-toggle")).fire();
                later(300,() -> {
                    row(forge,"14.23.5.2854 ").fire();
                    check(name.getText().equals("1.12.2-Forge_14.23.5.2854-LiteLoader"), "Combined name: " + name.getText());
                    name.setText("bad/name");
                    check(install.isDisabled() && error.getText().contains("/"), "Invalid name accepted");
                    name.setText("我的整合包");
                    check(!install.isDisabled(), "Valid name rejected");
                    check(clear("LiteLoader").isVisible(),"Forge selection cleared compatible LiteLoader");
                    var opti = card("OptiFine"); ((Button)opti.lookup(".pcl-card-toggle")).fire();
                    later(300,() -> {
                        row(opti,"HD U G5 ").fire();
                        check(name.getText().equals("我的整合包"), "Loader selection replaced the custom name");
                        check(clear("LiteLoader").isVisible() && clear("Forge").isVisible(),"Compatible three-component selection lost");
                        clear("LiteLoader").fire();
                        check(!clear("LiteLoader").isVisible() && clear("Forge").isVisible(),"Clear changed other components");
                        var cleanroom = card("Cleanroom");
                        check(cleanroom.isManaged() && cleanroom.isVisible(), "1.12.2 Cleanroom card missing");
                        ((Button)cleanroom.lookup(".pcl-card-toggle")).fire();
                        later(350,() -> {
                            row(cleanroom,"0.7.16-alpha ").fire();
                            check(clear("Cleanroom").isVisible() && !clear("Forge").isVisible() && !clear("OptiFine").isVisible(),
                                    "Cleanroom selection did not clear the incompatible loaders");
                            clear("Cleanroom").fire();
                            check(!clear("Cleanroom").isVisible(), "Cleanroom clear did not reset selection");
                            show("1.20.1");
                            later(350,() -> {
                                check(!card("LiteLoader").isVisible() && !card("LiteLoader").isManaged(),"Modern version reserves LiteLoader space");
                                check(!card("Cleanroom").isVisible() && !card("Cleanroom").isManaged(),"Other versions reserve Cleanroom space");
                                check(http.liteRequests == 1 && http.cleanroomRequests == 1,"Unsupported version queried a loader catalog");
                                verifyOptiFabric();
                            });
                        });
                    });
                });
            });
        });
    }

    static void verifyOptiFabric() {
        deadline = System.nanoTime() + java.time.Duration.ofSeconds(10).toNanos();
        await(() -> nodes(card("Fabric")).anyMatch(node -> node instanceof Button button
                && button.getAccessibleText() != null && button.getAccessibleText().startsWith("0.16.14 "))
                && nodes(card("OptiFine")).anyMatch(node -> node instanceof Button button
                && button.getAccessibleText() != null && button.getAccessibleText().startsWith("HD U I6 ")), () -> {
            var bridge = card("OptiFabric");
            check(!bridge.isVisible() && !bridge.isManaged(), "OptiFabric is visible without prerequisites");
            row(card("OptiFine"),"HD U I6 ").fire();
            check(!bridge.isVisible(), "OptiFabric is visible before selecting Fabric");
            row(card("Fabric"),"0.16.14 ").fire();
            check(((TextField) frame.lookup("#installVersionName")).getText().equals("1.20.1-Fabric 0.16.14-OptiFine_HD_U_I6"),
                    "Incorrect Fabric and OptiFine name");
            check(clear("OptiFine").isVisible() && bridge.isVisible() && bridge.isManaged(), "Fabric deselected compatible OptiFine");
            await(() -> clear("OptiFabric").isVisible(), () -> {
                check(nodes(bridge).anyMatch(node -> node instanceof Label label && "1.14.3".equals(label.getText())),
                        "OptiFabric did not automatically choose the latest compatible version");
                check(nodes(bridge).anyMatch(node -> node instanceof javafx.scene.image.ImageView image
                        && image.getImage() != null && image.getImage().getUrl().endsWith("/OptiFabric.png")), "The official OptiFabric icon is missing");
                clear("OptiFabric").fire();
                check(bridge.isVisible() && !clear("OptiFabric").isVisible() && clear("OptiFine").isVisible(), "Clearing changed the parent choices");
                clear("Fabric").fire();
                check(!bridge.isVisible() && !bridge.isManaged(), "Clearing Fabric did not hide OptiFabric");
                System.out.println("PASS: OptiFabric conditional card, original icon, latest selection and clear transitions");
                verifyModification();
            });
        });
    }

    static void verifyModification() {
        page.modify(installedCleanroom, false, ignored -> {});
        deadline = System.nanoTime() + java.time.Duration.ofSeconds(10).toNanos();
        await(() -> nodes(frame).anyMatch(node -> node instanceof Label label && "0.7.16-alpha".equals(label.getText()))
                && nodes(frame).anyMatch(node -> node instanceof Button button && "开始修改".equals(button.getText()) && !button.isDisabled()), () -> {
            check(http.cleanroomRequests == 2, "Existing Cleanroom did not reload its official catalog");
            check(clear("Cleanroom").isVisible(), "Renamed Cleanroom instance was not preselected in modification");
            System.out.println("LiteLoader/Cleanroom transitions, compatibility, visibility and preselection for an existing renamed Cleanroom instance passed");
            verifySelectionMotion();
        });
    }

    static void verifySelectionMotion() {
        var options = new AppearanceOptions();
        var game = installedCleanroom.directory().getParent().getParent();
        page = new VanillaDownloadPage(http, new VanillaInstaller(http, game), options,
                new Notifications(frame, new Button()), ignored -> {}, () -> false, new TaskMonitor(options),
                () -> {}, OptiFabricRegression.resources(http, "a".repeat(40), 1));
        var view = (StackPane) page.view();
        frame.setCenter(view);
        await(() -> view.getChildren().getFirst() instanceof ScrollPane, () -> {
            var list = (ScrollPane) view.getChildren().getFirst();
            var category = card("正式版（1）");
            ((Button) category.lookup(".pcl-card-toggle")).fire();
            var open = row(card("最新版本"), "1.12.2 ");
            open.fire();
            open.fire();
            check(view.getChildren().size() == 2, "Repeated click created duplicate pages");
            var layout = (StackPane) view.getChildren().getLast();
            var details = (ScrollPane) layout.getChildren().getFirst();
            check(details.getOpacity() == 0 && details.getContent().getTranslateX() == 50
                    && list.isMouseTransparent(), "Install page did not start off to the right");
            await(() -> !layout.isMouseTransparent(), () -> {
                check(!list.isVisible() && list.getContent().getTranslateX() == -50
                        && details.getContent().getTranslateX() == 0 && details.getOpacity() == 1,
                        "Forward transition did not settle");
                var pill = (Button) layout.lookup(".floating-pill");
                var back = nodes(layout).filter(n -> "返回版本列表".equals(n.getAccessibleText())).findFirst().orElseThrow();
                ((Button) back).fire();
                check(list.isVisible() && list.getOpacity() == 0 && pill.isMouseTransparent(),
                        "Back did not animate or locked button remained clickable");
                await(() -> !list.isMouseTransparent(), () -> {
                    check(view.getChildren().size() == 1 && list.getContent().getTranslateX() == 0
                            && list.getOpacity() == 1 && category.isExpanded() && pill.getScene() == null,
                            "Catalog state lost or install overlay left behind");
                    System.out.println("PASS: catalog and install slide, repeat click, back and expanded category");
                    stage.close(); http.close(); Platform.exit();
                });
            });
        });
    }
    static final class Fixture extends RegressionHttpClient {
        final String index; volatile int liteRequests, cleanroomRequests;
        Fixture(String index) { this.index = index; }
        @Override public <T> HttpResponse<T> send(HttpRequest request,HttpResponse.BodyHandler<T> handler) {
            return sendAsync(request,handler).join();
        }
        @Override @SuppressWarnings("unchecked") public <T> CompletableFuture<HttpResponse<T>> sendAsync(HttpRequest request,HttpResponse.BodyHandler<T> handler) {
            String path = request.uri().getPath(); String body;
            if (path.endsWith("versions.json")) { liteRequests++; body = index; }
            else if (path.endsWith("version_manifest_v2.json")) {
                body = """
                        {"latest":{"release":"1.12.2","snapshot":"1.12.2"},"versions":[{
                         "id":"1.12.2","type":"release","releaseTime":"2017-09-18T00:00:00Z",
                         "url":"https://piston-meta.mojang.com/v1/packages/0000000000000000000000000000000000000000/1.12.2.json",
                         "sha1":"0000000000000000000000000000000000000000"}]}
                        """;
            }
            else if (path.equals("/repos/CleanroomMC/Cleanroom/releases")) {
                cleanroomRequests++;
                body = """
                        [{"tag_name":"0.7.16-alpha","draft":false,"assets":[{
                         "name":"cleanroom-0.7.16-alpha-installer.jar","size":15336798,
                         "digest":"sha256:1e9b4da8841d13c1c6753b8a609f367be1a9e8abe86077a4b5706b415a3b47b0",
                         "browser_download_url":"https://github.com/CleanroomMC/Cleanroom/releases/download/0.7.16-alpha/cleanroom-0.7.16-alpha-installer.jar"}]}]
                        """;
            }
            else if (path.endsWith("maven-metadata.xml")) body = "<metadata><versioning><versions><version>1.12.2-14.23.5.2854</version></versions></versioning></metadata>";
            else if (path.endsWith("/optifine/versionList")) body = "[{\"filename\":\"OptiFine_1.12.2_HD_U_G5.jar\",\"forge\":\"14.23.5.2854\"},"
                    + "{\"filename\":\"OptiFine_1.20.1_HD_U_I6.jar\",\"forge\":\"47.2.18\"}]";
            else if (path.endsWith("/v2/versions/loader/1.20.1")) body = "[{\"loader\":{\"version\":\"0.16.14\",\"stable\":true}}]";
            else if (path.endsWith("/downloads")) body = "<html></html>";
            else body = "[]";
            T value = (T)body;
            return CompletableFuture.completedFuture(new HttpResponse<T>() {
                public int statusCode(){return 200;} public HttpRequest request(){return request;}
                public Optional<HttpResponse<T>> previousResponse(){return Optional.empty();}
                public HttpHeaders headers(){return HttpHeaders.of(Map.of(),(a,b) -> true);}
                public T body(){return value;} public Optional<SSLSession> sslSession(){return Optional.empty();}
                public URI uri(){return request.uri();} public Version version(){return Version.HTTP_1_1;}
            });
        }
    }
}
