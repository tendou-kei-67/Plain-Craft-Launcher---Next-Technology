package io.pclnt.ui;

import io.pclnt.minecraft.*;
import java.nio.file.*;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.stream.Stream;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.scene.*;
import javafx.scene.control.*;
import javafx.scene.layout.*;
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
        Platform.startup(() -> later(10, AccountSessionUiRegression::start));
    }
    static void restartPane() {
        host = new StackPane();
        frame.setCenter(host);
        transition = new ViewTransition(host, ViewTransition.Type.LOGIN);
        profiles = new PlayerProfiles(data, "", notifications);
        accounts = new AccountPane(transition, profiles, options, notifications, () -> {},
                ignored -> { throw new AssertionError("Unexpected browser authentication"); }, () -> false,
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
        });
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
