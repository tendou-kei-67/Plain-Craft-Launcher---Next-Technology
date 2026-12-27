package io.pclnt.ui;

import java.awt.EventQueue;
import java.awt.SystemTray;
import java.awt.TrayIcon;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import javax.swing.Timer;

/** Native callbacks run outside JavaFX. Each callback belongs to one immutable destination. */
final class ServerDesktopNotifications {
    private static final String TITLE = "PCL-NT · 开服";
    private static final int LIMIT = 8;
    private static final int LIFETIME = 300;
    private final Set<Process> helpers = ConcurrentHashMap.newKeySet();
    private volatile boolean closed;

    void show(String text, int priority, ServerAlerts.Target target, Runnable open) {
        String os = System.getProperty("os.name","").toLowerCase(Locale.ROOT);
        Runnable tray = () -> EventQueue.invokeLater(() -> trayMessage(text, priority, target, open));
        if (os.startsWith("mac") || os.startsWith("darwin")) {
            var command = new ProcessBuilder("/usr/bin/osascript", "-l", "JavaScript", "-e", MAC_NOTIFICATION);
            command.environment().put("PCLNT_NOTICE", text.replace('\0',' '));
            nativeMessage(command, open, () -> {
                var plain = new ProcessBuilder("/usr/bin/osascript", "-e",
                        "display notification (system attribute \"PCLNT_NOTICE\") with title \"PCL-NT · 开服\"");
                plain.environment().put("PCLNT_NOTICE", text.replace('\0',' '));
                nativeMessage(plain, open, tray);
            });
        } else if (os.startsWith("linux") && Files.isExecutable(Path.of("/usr/bin/notify-send"))) {
            String message = text.replace('\0',' ');
            var command = new ProcessBuilder("/usr/bin/notify-send", "-a", "PCL-NT",
                    "--action=default=打开", "--wait", "--", TITLE, message);
            nativeMessage(command, open, () -> nativeMessage(new ProcessBuilder("/usr/bin/notify-send",
                    "-a","PCL-NT","--",TITLE,message), open, tray));
        } else tray.run();
    }

    private void nativeMessage(ProcessBuilder command, Runnable open, Runnable fallback) {
        Thread.startVirtualThread(() -> {
            Process process = null;
            try {
                synchronized (helpers) {
                    if (closed) return;
                    if (helpers.size() < LIMIT) {
                        process = command.redirectError(ProcessBuilder.Redirect.DISCARD).start();
                        helpers.add(process);
                    }
                }
                if (process != null) {
                    if (!process.waitFor(LIFETIME, TimeUnit.SECONDS)) return;
                    if (process.exitValue() == 0) {
                        if ("default".equals(process.inputReader(StandardCharsets.UTF_8).readLine())) open.run();
                        return;
                    }
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (IOException ignored) {
                // Try the desktop fallback below.
            } finally {
                if (process != null) {
                    helpers.remove(process);
                    if (process.isAlive()) process.destroyForcibly();
                }
            }
            if (!closed) fallback.run();
        });
    }

    // AWT sends the balloon click to the owning icon, without a message ID. Never
    // rebind a live icon to a different server, even when the displayed names match.
    private record Entry(TrayIcon icon, Timer expiry) {
        void remove() {
            expiry.stop();
            SystemTray.getSystemTray().remove(icon);
        }
    }
    private final LinkedHashMap<ServerAlerts.Target, Entry> icons = new LinkedHashMap<>();

    private void trayMessage(String text, int priority, ServerAlerts.Target target, Runnable open) {
        if (closed || !SystemTray.isSupported()) return;
        try {
            var entry = icons.get(target);
            if (entry == null) {
                var image = javax.imageio.ImageIO.read(getClass().getResource("pcl-icon-32.png"));
                var icon = new TrayIcon(image);
                icon.setImageAutoSize(true);
                icon.addActionListener(event -> open.run());
                var expiry = new Timer(LIFETIME * 1000, event -> {
                    var current = icons.get(target);
                    if (current != null && current.icon() == icon) icons.remove(target).remove();
                });
                expiry.setRepeats(false);
                SystemTray.getSystemTray().add(icon);
                entry = new Entry(icon, expiry);
            }
            icons.putLast(target, entry);
            if (icons.size() > LIMIT) icons.pollFirstEntry().getValue().remove();
            entry.expiry().restart();
            entry.icon().setToolTip(TITLE + "\n" + text);
            entry.icon().displayMessage(TITLE,text,priority==2 ? TrayIcon.MessageType.ERROR :
                    priority==1 ? TrayIcon.MessageType.WARNING : TrayIcon.MessageType.INFO);
        } catch (Exception ignored) { /* In-app notification is always available. */ }
    }

    void close() {
        closed = true;
        synchronized (helpers) { helpers.forEach(Process::destroyForcibly); }
        EventQueue.invokeLater(() -> {
            icons.values().forEach(Entry::remove);
            icons.clear();
        });
    }

    // Keep the delegate alive for activation. Never interpolate player/server text into the script.
    private static final String MAC_NOTIFICATION = """
            ObjC.import('Foundation');
            var clicked = false;
            var message = $.NSUserNotification.alloc.init;
            message.identifier = $.NSUUID.UUID.UUIDString;
            message.title = 'PCL-NT · 开服';
            message.informativeText = $.NSProcessInfo.processInfo.environment.objectForKey('PCLNT_NOTICE');
            ObjC.registerSubclass({
              name: 'PclNoticeDelegate', protocols: ['NSUserNotificationCenterDelegate'],
              methods: {
                'userNotificationCenter:didActivateNotification:': {
                  types: ['void', ['id', 'id']],
                  implementation: function(c, n) { clicked = n.identifier.isEqualToString(message.identifier); }
                },
                'userNotificationCenter:shouldPresentNotification:': {
                  types: ['bool', ['id', 'id']], implementation: function(c, n) { return true; }
                }
              }
            });
            var delegate = $.PclNoticeDelegate.alloc.init;
            var center = $.NSUserNotificationCenter.defaultUserNotificationCenter;
            center.delegate = delegate;
            center.deliverNotification(message);
            while (!clicked) $.NSRunLoop.currentRunLoop.runUntilDate($.NSDate.dateWithTimeIntervalSinceNow(0.2));
            'default';
            """;
}
