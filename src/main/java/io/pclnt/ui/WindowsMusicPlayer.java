package io.pclnt.ui;

import com.google.gson.JsonObject;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.BufferedReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.function.Consumer;
import javafx.application.Platform;

/** Out-of-process WinRT player. Only fixed commands and local media URIs cross the pipe. */
final class WindowsMusicPlayer implements AutoCloseable {
    private final LinkedBlockingQueue<String> commands = new LinkedBlockingQueue<>();
    private final Path temporary;
    private final Consumer<String> events;
    private volatile boolean closed;

    WindowsMusicPlayer(Path temporary, Consumer<String> events) {
        this.temporary = temporary;
        this.events = events;
        Thread.startVirtualThread(this::run);
    }

    static boolean supported() {
        return com.sun.jna.Platform.isWindows() && Files.isRegularFile(executable());
    }

    private static Path executable() {
        return Path.of(System.getenv().getOrDefault("SystemRoot", "C:\\Windows"),
                "System32", "WindowsPowerShell", "v1.0", "powershell.exe");
    }

    void load(int id, Path path, String title, boolean play, double volume, boolean system) {
        var json = new JsonObject();
        json.addProperty("op", "load");
        json.addProperty("id", id);
        json.addProperty("uri", path.toUri().toASCIIString());
        json.addProperty("title", title);
        json.addProperty("play", play);
        json.addProperty("volume", volume);
        json.addProperty("system", system);
        send(json);
    }

    void action(String name) {
        var json = new JsonObject();
        json.addProperty("op", name);
        send(json);
    }

    void volume(double volume) {
        var json = new JsonObject();
        json.addProperty("op", "volume");
        json.addProperty("value", volume);
        send(json);
    }

    void system(boolean on) {
        var json = new JsonObject();
        json.addProperty("op", "system");
        json.addProperty("value", on);
        send(json);
    }

    private void send(JsonObject command) {
        if (!closed) commands.offer(command.toString());
    }

    private void run() {
        Process process = null;
        Thread writer = null;
        Path script = null;
        try (var resource = WindowsMusicPlayer.class.getResourceAsStream("windows-background-music.ps1")) {
            if (resource == null) throw new IOException("缺少 Windows 音乐播放器资源");
            Files.createDirectories(temporary);
            script = Files.createTempFile(temporary, "pcl-nt-music-", ".ps1").toAbsolutePath();
            script.toFile().deleteOnExit();
            Files.write(script, resource.readAllBytes());
            var builder = new ProcessBuilder(executable().toString(), "-NoProfile", "-NonInteractive", "-WindowStyle",
                    "Hidden", "-File", script.toString()).redirectErrorStream(true);
            builder.environment().put("TEMP", temporary.toString());
            builder.environment().put("TMP", temporary.toString());
            if (closed) return;
            process = builder.start();
            Process child = process;
            writer = Thread.startVirtualThread(() -> write(child));
            String diagnostic = null;
            try (var input = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                for (String line; (line = input.readLine()) != null;) {
                    if (line.equals("ready") || line.startsWith("event ") || line.startsWith("state ")) notifyEvent(line);
                    else if (diagnostic == null && !line.isBlank() && !line.startsWith("#< CLIXML")) diagnostic = line;
                }
            }
            if (!closed) {
                System.getLogger(WindowsMusicPlayer.class.getName()).log(System.Logger.Level.WARNING,
                        "Windows background music bridge exited" + (diagnostic == null ? "" : ": " + diagnostic));
            }
        } catch (IOException | RuntimeException failed) {
            if (!closed) System.getLogger(WindowsMusicPlayer.class.getName())
                    .log(System.Logger.Level.WARNING, "Could not start the Windows background music bridge", failed);
        } finally {
            if (writer != null) writer.interrupt();
            if (process != null && process.isAlive()) process.destroyForcibly();
            if (script != null) {
                try {
                    Files.deleteIfExists(script);
                } catch (IOException failed) {
                    System.getLogger(WindowsMusicPlayer.class.getName())
                            .log(System.Logger.Level.DEBUG, "Could not delete the temporary Windows music script", failed);
                }
            }
            notifyEvent("unavailable");
        }
    }

    private void write(Process process) {
        try (var output = new OutputStreamWriter(process.getOutputStream(), StandardCharsets.UTF_8)) {
            while (true) {
                String line = commands.take();
                output.write(line);
                output.write('\n');
                output.flush();
                if (closed && commands.isEmpty()) break;
            }
        } catch (IOException ignored) {
            // The reader reports process termination.
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private void notifyEvent(String line) {
        if (!closed) Platform.runLater(() -> { if (!closed) events.accept(line); });
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        commands.clear();
        commands.offer("{\"op\":\"quit\"}");
    }
}
