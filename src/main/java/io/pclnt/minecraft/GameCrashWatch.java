package io.pclnt.minecraft;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Locale;

/** Watches the redirected game output used by both ordinary and test launches. */
public final class GameCrashWatch implements AutoCloseable {
    public enum State { LOADING, RUNNING, CRASHED, ENDED }

    public static final String OUTPUT = "logs/pcl-nt-launch.log";
    private static final int OUTPUT_LINES = 500;
    private static final int MAX_LINE_BYTES = 128 * 1024;
    private static final int MAX_POLL_BYTES = 1024 * 1024;
    private final BufferedInputStream output;
    private final byte[] buffer = new byte[8192];
    private final boolean checkExitCode;
    private final ArrayDeque<String> tail = new ArrayDeque<>();
    private final ByteArrayOutputStream line = new ByteArrayOutputStream();
    private State state = State.LOADING;
    private int logProgress;

    public GameCrashWatch(Path file, boolean checkExitCode) throws IOException {
        this.output = new BufferedInputStream(Files.newInputStream(file));
        this.checkExitCode = checkExitCode;
    }

    public static boolean checksExitCode(String releaseTime) {
        try {
            return !Instant.parse(releaseTime).isBefore(Instant.parse("2012-01-01T00:00:00Z"));
        } catch (RuntimeException invalid) {
            // Custom versions without a release date receive the usual exit-code check.
            return true;
        }
    }

    public State poll(boolean windowAppeared, boolean useLogProgress, Integer exitCode) throws IOException {
        // Check a window before applying the exit-code rules, as the original watcher does.
        if (state == State.LOADING && windowAppeared) state = State.RUNNING;
        int read = 0;
        while (exitCode != null || read < MAX_POLL_BYTES) {
            int available = output.available();
            if (available == 0) break;
            int count = output.read(buffer, 0, Math.min(buffer.length, available));
            if (count < 0) break;
            read += count;
            for (int i = 0; i < count; i++) {
                if (buffer[i] == '\n') acceptLine();
                else if (line.size() < MAX_LINE_BYTES) line.write(buffer[i]);
            }
        }
        if (exitCode != null && line.size() > 0) acceptLine();
        if (state == State.LOADING && useLogProgress && logProgress == 5) state = State.RUNNING;
        if (exitCode != null && state != State.CRASHED && state != State.ENDED) {
            state = state == State.LOADING || exitCode != 0 && checkExitCode ? State.CRASHED : State.ENDED;
        }
        return state;
    }

    private void acceptLine() {
        String text = decode(line.toByteArray());
        line.reset();
        if (text.endsWith("\r")) text = text.substring(0, text.length() - 1);
        if (tail.size() == OUTPUT_LINES) tail.removeFirst();
        tail.addLast(text);

        if (logProgress == 0) logProgress = 1;
        if (logProgress < 2 && text.contains("Setting user:")) logProgress = 2;
        else if (logProgress < 3 && text.toLowerCase(Locale.ROOT).contains("lwjgl version")) logProgress = 3;
        else if (logProgress < 4 && (text.contains("OpenAL initialized") || text.contains("Starting up SoundSystem"))) logProgress = 4;
        else if (logProgress < 5 && (text.contains("Created") && text.contains("textures") && text.contains("-atlas")
                || text.contains("Found animation info"))) logProgress = 5;

        if (state == State.CRASHED || state == State.ENDED || text.contains("[CHAT]")) return;
        if (text.contains("Someone is closing me!") || text.contains("Restarting Minecraft with command")) {
            state = State.ENDED;
        } else if (text.contains("Crash report saved to") || text.contains("This crash report has been saved to:")
                || text.contains("Could not save crash report to") || text.contains("/ERROR]: Unable to launch")
                || text.contains("An exception was thrown, the game will display an error screen and halt.")) {
            state = State.CRASHED;
        }
    }

    public List<String> output() { return List.copyOf(tail); }

    static String decode(byte[] bytes) {
        String utf8 = new String(bytes, StandardCharsets.UTF_8);
        if (utf8.startsWith("\uFEFF")) return utf8.substring(1);
        if (bytes.length > 1 && ((bytes[0] & 255) == 255 && (bytes[1] & 255) == 254
                || (bytes[0] & 255) == 254 && (bytes[1] & 255) == 255)) return new String(bytes, StandardCharsets.UTF_16);
        if (utf8.indexOf('\uFFFD') >= 0) return new String(bytes, Charset.forName(System.getProperty("native.encoding", "UTF-8")));
        return utf8;
    }

    @Override public void close() throws IOException { output.close(); }
}
