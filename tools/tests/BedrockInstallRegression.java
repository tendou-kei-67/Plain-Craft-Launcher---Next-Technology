package io.pclnt.minecraft;

import java.io.IOException;
import java.util.Optional;

/** Exercises official Store handoff without uninstalling or changing the user's game. */
public final class BedrockInstallRegression {
    static final BedrockEdition.Installation GAME = new BedrockEdition.Installation("1.26.6501.0",
            "Microsoft.MinecraftUWP_8wekyb3d8bbwe!Game", "O:", "游戏");

    static void check(boolean value, String message) { if (!value) throw new AssertionError(message); }

    static final class Store implements BedrockEdition.StoreAccess {
        int detects, downloads, opens, pauses;
        int installedAt = Integer.MAX_VALUE;
        boolean accepted = true;
        IOException downloadFailure, openFailure;
        boolean interrupted;

        @Override public Optional<BedrockEdition.Installation> installed() {
            return ++detects >= installedAt ? Optional.of(GAME) : Optional.empty();
        }
        @Override public boolean download() throws IOException, InterruptedException {
            downloads++;
            if (interrupted) throw new InterruptedException("cancelled");
            if (downloadFailure != null) throw downloadFailure;
            return accepted;
        }
        @Override public void open() throws IOException {
            opens++;
            if (openFailure != null) throw openFailure;
        }
        @Override public void awaitRegistration() { pauses++; }
    }

    public static void main(String[] args) throws Exception {
        var store = new Store();
        store.installedAt = 1;
        check(BedrockEdition.install(store).orElseThrow().equals(GAME), "Existing game not returned");
        check(store.downloads == 0 && store.opens == 0, "Existing installation was changed");

        store = new Store();
        store.installedAt = 4;
        check(BedrockEdition.install(store).isPresent(), "Delayed registration not detected");
        check(store.downloads == 1 && store.pauses == 2 && store.opens == 0, "Registration polling");

        store = new Store();
        check(BedrockEdition.install(store).isEmpty(), "Unregistered request reported as installed");
        check(store.opens == 1 && store.pauses == 4, "Pending request did not open official Store");

        store = new Store();
        store.accepted = false;
        check(BedrockEdition.install(store).isEmpty(), "Missing CLI reported as installed");
        check(store.opens == 1 && store.pauses == 0, "Missing CLI did not hand off immediately");

        store = new Store();
        store.downloadFailure = new IOException("CLI not available");
        check(BedrockEdition.install(store).isEmpty() && store.opens == 1, "CLI failure fallback");

        store = new Store();
        store.accepted = false;
        store.installedAt = 2;
        check(BedrockEdition.install(store).isPresent() && store.opens == 0, "Late success after CLI failure");

        store = new Store();
        store.accepted = false;
        store.openFailure = new IOException("Store disabled");
        try { BedrockEdition.install(store); throw new AssertionError("Store launch failure swallowed"); }
        catch (IOException expected) { check(expected.getMessage().equals("Store disabled"), "Wrong failure"); }

        store = new Store();
        store.interrupted = true;
        try { BedrockEdition.install(store); throw new AssertionError("Interruption swallowed"); }
        catch (InterruptedException expected) { check(store.opens == 0, "Cancelled request opened Store"); }

        var parsed = BedrockEdition.parseInstallation("1.26.6501.0|" + GAME.appId() + "|O:|游戏\r\n");
        check(parsed.equals(GAME) && parsed.driveLabel().equals("O: 游戏"), "Drive/Unicode label changed");
        for (String invalid : new String[] { "", "1.2|" + GAME.appId() + "|C:|", "1.26.6501.0|Other!Game|C:|",
                "1.26.6501.0|" + GAME.appId() + "';evil|C:|" }) {
            try { BedrockEdition.parseInstallation(invalid); throw new AssertionError("Invalid identity accepted"); }
            catch (IOException expected) {}
        }
        System.out.println("PASS: Bedrock Store install, registration, fallback, cancellation and identity validation");
    }
}
