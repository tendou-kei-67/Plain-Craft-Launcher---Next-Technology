package io.pclnt.ui;

import io.pclnt.minecraft.*;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.Base64;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;
import java.util.stream.Stream;
import javax.imageio.ImageIO;
import javax.net.ssl.SSLSession;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.scene.*;
import javafx.scene.canvas.Canvas;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.scene.paint.Color;
import javafx.stage.Stage;
import javafx.util.Duration;

/** Restarts actual account panes from protected files and switches the original profile UI. */
public final class AccountSessionUiRegression {
    static Stage stage;
    static Path data;
    static BorderPane frame;
    static StackPane host;
    static ViewTransition transition;
    static Notifications notifications;
    static AppearanceOptions options;
    static PlayerProfiles profiles;
    static AccountPane accounts;
    static byte[] skinFixture;
    static boolean skinServerOnline = true;
    static final PlayerProfile THIRD = new PlayerProfile(UUID.randomUUID(), "Fixture", YggdrasilSessionRegression.UUID_A,
            YggdrasilSessionRegression.API.toString());
    static final PlayerProfile MS = new PlayerProfile(UUID.randomUUID(), "MicrosoftRole", YggdrasilSessionRegression.UUID_A, "", true);
    static final PlayerProfile OFFLINE = new PlayerProfile(UUID.randomUUID(), "OfflineRole", PlayerProfile.standardUuid("OfflineRole"));
    static Yggdrasil.Session renewed;
    static void check(boolean value, String message) { if (!value) throw new AssertionError(message); }
    static Stream<Node> nodes(Node node) {
        return node instanceof Parent parent ? Stream.concat(Stream.of(node), parent.getChildrenUnmodifiable().stream()
                .flatMap(AccountSessionUiRegression::nodes)) : Stream.of(node);
    }
    static boolean text(String value) { return nodes(host).filter(Label.class::isInstance).map(Label.class::cast).anyMatch(label -> value.equals(label.getText())); }
    static Button action(String accessible) {
        return nodes(host).filter(Button.class::isInstance).map(Button.class::cast)
                .filter(button -> accessible.equals(button.getAccessibleText())).findFirst().orElseThrow();
    }
    static void later(int ms, Runnable action) {
        var wait = new PauseTransition(Duration.millis(ms));
        wait.setOnFinished(event -> { try { action.run(); } catch (Throwable failure) { failure.printStackTrace(); System.exit(1); } });
        wait.play();
    }
    static void await(BooleanSupplier condition, Runnable next) { await(condition, next, System.nanoTime()+5_000_000_000L); }
    static void await(BooleanSupplier condition, Runnable next, long deadline) {
        if (condition.getAsBoolean()) { later(270, next); return; }
        check(System.nanoTime() < deadline, "Timed out waiting for profile UI");
        later(40, () -> await(condition, next, deadline));
    }
    public static void main(String[] args) throws Exception {
        data = Files.createTempDirectory(Path.of("target"), "account-ui-regression-").toAbsolutePath();
        System.setProperty("pclnt.dataDir", data.toString());
        var skin = new BufferedImage(64, 64, BufferedImage.TYPE_INT_ARGB);
        for (int y = 8; y < 16; y++) {
            for (int x = 8; x < 16; x++) skin.setRGB(x, y, 0xff7145b2);
        }
        var png = new ByteArrayOutputStream();
        ImageIO.write(skin, "png", png);
        skinFixture = png.toByteArray();
        Platform.startup(() -> later(10, AccountSessionUiRegression::start));
    }
    static void restartPane() {
        host = new StackPane();
        frame.setCenter(host);
        transition = new ViewTransition(host, ViewTransition.Type.LOGIN);
        profiles = new PlayerProfiles(data, "", notifications);
        accounts = new AccountPane(transition, profiles, options, notifications, () -> {},
                ignored -> { throw new AssertionError("Unexpected browser authentication"); }, () -> false,
                new OfficialSkin(officialSkinFixture(skinServerOnline)),
                YggdrasilSessionRegression.appearanceService(), new MicrosoftLogin("fixture-client"));
        accounts.show();
    }
    static void start() {
        try {
            stage = new Stage();
            stage.setOpacity(0);
            frame = new BorderPane();
            frame.setId("frame"); frame.getStyleClass().add("launcher");
            notifications = new Notifications(frame, new Button());
            options = new AppearanceOptions();
            profiles = new PlayerProfiles(data, "", notifications);
            profiles.put(OFFLINE); profiles.put(MS); profiles.putAndSelect(THIRD);
            new YggdrasilTokenCache(data).save(THIRD, YggdrasilSessionRegression.session("Fixture", "initial-fixture"));
            new MicrosoftTokenCache(data).save(MS.id(), YggdrasilSessionRegression.microsoftSession(MS.name(), "microsoft-fixture"));
            restartPane();
            var scene = new Scene(frame, 420, 520);
            scene.getStylesheets().add(AccountSessionUiRegression.class.getResource("launcher.css").toExternalForm());
            stage.setScene(scene); stage.show();
            check(accounts.canLaunch(THIRD) && accounts.session(THIRD) != null, "Restarted third-party profile cannot launch");
            check(accounts.canLaunch(MS) && accounts.microsoftSession(MS) != null, "Microsoft cache no longer restored");
            var currentView = transition.current();
            renewed = YggdrasilSessionRegression.session("Renamed", "renewed-fixture");
            accounts.session(THIRD, renewed);
            check(profiles.selected().name().equals("Renamed"), "Refreshed server name not saved");
            check(transition.current() == currentView, "Name update recreated skin controls during authentication");
            String publicProfiles = Files.readString(data.resolve("offline-profiles.json"));
            check(!publicProfiles.contains("initial-fixture") && !publicProfiles.contains("renewed-fixture")
                    && !publicProfiles.contains("microsoft-fixture"), "Tokens leaked into public profile metadata");
            await(() -> text("Renamed"), AccountSessionUiRegression::switchProfiles);
        } catch (Exception failure) { throw new RuntimeException(failure); }
    }
    static void switchProfiles() {
        check(transition.current().getOpacity() == 1, "Profile transition did not settle");
        assertIdentityCentered();
        stage.setWidth(580);
        stage.setHeight(720);
        later(320, () -> {
            assertIdentityCentered();
            stage.setWidth(408);
            stage.setHeight(430);
            later(320, () -> {
                assertIdentityCentered();
                verifyProfileSwitches();
            });
        });
    }
    private static void assertIdentityCentered() {
        var area = host.lookup("#profileIdentityArea");
        var identity = host.lookup("#profileIdentity");
        var controls = host.lookup("#profileIdentityControls");
        var bounds = identity.localToParent(identity.getLayoutBounds());
        check(Math.abs(bounds.getCenterX() - area.getLayoutBounds().getCenterX()) < 1.5, "Profile not centered horizontally");
        check(Math.abs(bounds.getCenterY() - area.getLayoutBounds().getCenterY()) < 1.5, "Profile not centered vertically");
        check(controls.getBoundsInParent().getMinY() >= bounds.getMaxY(), "Profile buttons overlap the identity");
    }
    private static void verifyProfileSwitches() {
        restartPane();
        check(accounts.selected().name().equals("Renamed") && accounts.canLaunch(accounts.selected()), "Second restart lost name or session");
        action("选择档案").fire();
        await(() -> host.lookup(".profile-list-select") != null, () -> {
            checkProfileRows();
            await(AccountSessionUiRegression::microsoftHeadVisible, () -> {
                var cache = data.resolve("cache/profile-skins/" + MS.id() + ".png");
                await(() -> Files.isRegularFile(cache), AccountSessionUiRegression::verifyCachedProfileHead);
            });
        });
    }

    private static void verifyCachedProfileHead() {
        skinServerOnline = false;
        restartPane();
        await(AccountSessionUiRegression::microsoftHeadVisible, AccountSessionUiRegression::selectEachProfile);
    }

    private static void selectEachProfile() {
        action("OfflineRole，离线验证").fire();
        await(() -> text("OfflineRole") && host.lookup(".profile-list-select") == null, () -> {
            check(accounts.selected().equals(OFFLINE) && accounts.canLaunch(OFFLINE), "Offline profile switch failed");
            action("选择档案").fire();
            await(() -> host.lookup(".profile-list-select") != null, () -> {
                action("MicrosoftRole，正版验证").fire();
                await(() -> text("MicrosoftRole") && host.lookup(".profile-list-select") == null, () -> {
                    check(accounts.selected().equals(MS) && accounts.canLaunch(MS), "Microsoft profile switch failed");
                    action("选择档案").fire();
                    await(() -> host.lookup(".profile-list-select") != null, () -> {
                        action("Renamed，第三方验证 / fixture.invalid").fire();
                        await(() -> text("Renamed") && host.lookup(".profile-list-select") == null, AccountSessionUiRegression::expiration);
                    });
                });
            });
        });
    }

    private static void checkProfileRows() {
        var thirdParty = action("Renamed，第三方验证 / fixture.invalid").getGraphic();
        var name = (Label) thirdParty.lookup(".profile-row-name");
        var type = (Label) thirdParty.lookup(".profile-row-type");
        check(name.getFont().getSize() == 14 && type.getFont().getSize() == 12, "Incorrect profile text sizes");
        check(name.getFont().getFamily().equals("PCL English"), "Username does not use the reference font");
        var fallback = (Label) thirdParty.lookup(".profile-row-placeholder");
        check(fallback.isVisible() && fallback.getGraphic() != null, "Profile without a cached skin lost the original SVG");
        var offline = (Canvas) action("OfflineRole，离线验证").getGraphic().lookup("#profileListHead");
        check(offline.isVisible() && offline.getWidth() == 31 && offline.getHeight() == 32, "Incorrect offline avatar size");
    }

    private static boolean microsoftHeadVisible() {
        if (host.lookup(".profile-list-select") == null) return false;
        var head = (Canvas) action("MicrosoftRole，正版验证").getGraphic().lookup("#profileListHead");
        if (!head.isVisible()) return false;
        var snapshot = head.snapshot(null, null);
        check(snapshot.getPixelReader().getColor(15, 16).equals(Color.web("#7145b2")),
                "Microsoft row did not render the fixture's actual skin face");
        return true;
    }

    private static RegressionHttpClient officialSkinFixture(boolean online) {
        return new RegressionHttpClient() {
            @Override @SuppressWarnings("unchecked")
            public <T> CompletableFuture<HttpResponse<T>> sendAsync(HttpRequest request, HttpResponse.BodyHandler<T> handler) {
                if (!online) return CompletableFuture.failedFuture(new IOException("Fixture offline"));
                byte[] payload;
                if (request.uri().getHost().equals("sessionserver.mojang.com")) {
                    check(request.uri().getPath().endsWith("/" + MS.uuid().replace("-", "")), "Requested the wrong profile skin");
                    var textures = """
                            {"textures":{"SKIN":{"url":"https://textures.minecraft.net/texture/1234"}}}
                            """;
                    var encoded = Base64.getEncoder().encodeToString(textures.getBytes(StandardCharsets.UTF_8));
                    payload = """
                            {"id":"%s","properties":[{"name":"textures","value":"%s"}]}
                            """.formatted(MS.uuid().replace("-", ""), encoded).getBytes(StandardCharsets.UTF_8);
                } else {
                    check(request.uri().equals(URI.create("https://textures.minecraft.net/texture/1234")), "Unexpected skin URL");
                    payload = skinFixture;
                }
                return CompletableFuture.completedFuture(new HttpResponse<T>() {
                    public int statusCode() { return 200; }
                    public HttpRequest request() { return request; }
                    public Optional<HttpResponse<T>> previousResponse() { return Optional.empty(); }
                    public HttpHeaders headers() { return HttpHeaders.of(Map.of(), (name, value) -> true); }
                    public T body() { return (T) payload; }
                    public Optional<SSLSession> sslSession() { return Optional.empty(); }
                    public URI uri() { return request.uri(); }
                    public HttpClient.Version version() { return HttpClient.Version.HTTP_1_1; }
                });
            }
        };
    }
    static void expiration() {
        try {
            var old = accounts.session(THIRD);
            renewed = YggdrasilSessionRegression.session("Renamed", "newest-fixture");
            accounts.session(THIRD, renewed);
            accounts.expireSession(THIRD, old);
            check(accounts.session(THIRD) == renewed && accounts.canLaunch(THIRD), "Older failure removed newer login");
            accounts.expireSession(THIRD, renewed);
            check(!accounts.canLaunch(THIRD) && accounts.session(THIRD) == null, "Expired session still usable");
            check(new YggdrasilTokenCache(data).read(THIRD) == null, "Expired disk token survived");
            await(() -> nodes(host).anyMatch(node -> node instanceof Button button && "登录".equals(button.getText())), () -> {
                restartPane();
                check(!accounts.canLaunch(THIRD) && accounts.canLaunch(MS) && accounts.canLaunch(OFFLINE), "Expiration leaked across profiles");
                System.out.println("PASS: account UI restarts, all three profile switches/animations, bound rename, expiration and stale-result protection");
                stage.close(); Platform.exit();
            });
        } catch (Exception failure) { throw new RuntimeException(failure); }
    }
}
