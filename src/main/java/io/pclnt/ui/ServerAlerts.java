package io.pclnt.ui;

import java.awt.SystemTray;
import java.awt.TrayIcon;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import javafx.application.Platform;

final class ServerAlerts {
    private final Properties options;
    private final Notifications messages;
    private final Map<String,Long> last = new ConcurrentHashMap<>();
    private final Map<String,Deque<String>> tails = new ConcurrentHashMap<>();
    private final Set<String> crashed = ConcurrentHashMap.newKeySet();
    private TrayIcon icon;
    private volatile boolean closed;

    ServerAlerts(Properties options, Notifications messages) {
        this.options = options;
        this.messages = messages;
    }

    void monitor(String id, String name, Process process, java.util.function.Predicate<String> consume) {
        var lines = new ArrayDeque<String>();
        tails.put(id, lines);
        crashed.remove(id);
        event("normal", name + " 已启动",0);
        Thread.startVirtualThread(() -> {
            try (var output = process.inputReader(StandardCharsets.UTF_8)) {
                for (String line; (line = output.readLine()) != null;) {
                    if(consume.test(line)) continue;
                    System.out.println(line);
                    if (line.length()>1024) line = line.substring(0,1024);
                    synchronized (lines) {
                        if (lines.size() >= 500) lines.removeFirst();
                        lines.addLast(line);
                    }
                    var lower = line.toLowerCase(Locale.ROOT);
                    if (lower.contains("crash report") || lower.contains("fatal error") || lower.contains("crash-reports/"))
                        crashed.add(id);
                    if (lower.contains("joined the game") || lower.contains("left the game") ||
                            lower.contains("player connected:") || lower.contains("player disconnected:"))
                        event("players",name + " · " + line,0);
                    else if (lower.contains("can't keep up") || lower.contains("server has stopped responding"))
                        event("lag",name + " 严重卡顿",1);
                    else if (lower.contains("/error]") || lower.contains("[error]") || lower.contains("/fatal]"))
                        event("errors",name + " · " + line,2);
                }
            } catch (IOException ignored) {}
        });
        Thread.startVirtualThread(() -> {
            if (!(ManagementFactory.getOperatingSystemMXBean() instanceof com.sun.management.OperatingSystemMXBean os)) return;
            try {
                while (!closed && process.isAlive()) {
                    Thread.sleep(5000);
                    if (!process.isAlive()) break;
                    if (ServerMetrics.cpu() >= 95) event("cpu","主机 CPU 占用达到 95%",1);
                    if (os.getTotalMemorySize()>0 && os.getFreeMemorySize()<os.getTotalMemorySize()*.1)
                        event("memory","主机可用物理内存不足 10%",1);
                }
            } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        });
    }

    List<String> tail(String id) {
        var lines = tails.get(id);
        if (lines==null) return List.of();
        synchronized (lines) { return List.copyOf(lines); }
    }

    void exit(String id,String name,int status,boolean requested) {
        exit(id,name,status,requested,false);
    }

    void exit(String id,String name,int status,boolean requested,boolean forced) {
        boolean crash = crashed.remove(id);
        if (forced) event("normal",name+" 已强制关闭",0);
        else if (requested && status==0) event("normal",name + " 已关闭",0);
        else if (crash || status!=0) event("crash",name+" 异常退出，退出码 " + status,2);
        else event("unexpected",name+" 已自行退出",1);
    }

    private void event(String category,String message,int priority) {
        if (closed || !Boolean.parseBoolean(options.getProperty(category))) return;
        long now=System.currentTimeMillis();
        if (List.of("cpu","memory","lag","errors").contains(category)) {
            String key = category.equals("lag") || category.equals("errors") ? category + message.split(" ",2)[0] : category;
            if (now-last.getOrDefault(key,0L)<60000) return;
            last.put(key,now);
        }
        String text = message.length()>150 ? message.substring(0,150)+"…" : message;
        Platform.runLater(()->{
            if (closed || !Boolean.parseBoolean(options.getProperty(category))) return;
            messages.post(text,priority==2 ? Notifications.Kind.ERROR : Notifications.Kind.INFO);
            if (Boolean.parseBoolean(options.getProperty("desktop")))
                desktop(text,priority);
        });
    }

    private void desktop(String text,int priority) {
        String os = System.getProperty("os.name","").toLowerCase(Locale.ROOT);
        if (os.startsWith("mac") || os.startsWith("darwin")) {
            // Keep server output out of the AppleScript source.
            var command = new ProcessBuilder("/usr/bin/osascript", "-e",
                    "display notification (system attribute \"PCLNT_NOTICE\") with title \"PCL-NT · 开服\"");
            command.environment().put("PCLNT_NOTICE",text.replace('\0',' '));
            nativeMessage(command,text,priority);
        } else if (os.startsWith("linux") && Files.isExecutable(Path.of("/usr/bin/notify-send"))) {
            nativeMessage(new ProcessBuilder("/usr/bin/notify-send","-a","PCL-NT","--","PCL-NT · 开服",text),text,priority);
        } else {
            // Windows Shell renders TrayIcon.displayMessage as banners on 10/11 and balloons on Vista/7/8.x.
            java.awt.EventQueue.invokeLater(() -> trayMessage(text,priority));
        }
    }

    private void nativeMessage(ProcessBuilder command,String text,int priority) {
        Thread.startVirtualThread(() -> {
            if (closed) return;
            try {
                var process = command.redirectOutput(ProcessBuilder.Redirect.DISCARD)
                        .redirectError(ProcessBuilder.Redirect.DISCARD).start();
                if (!process.waitFor(5,TimeUnit.SECONDS)) process.destroyForcibly();
                else if (process.exitValue()==0) return;
            } catch (InterruptedException e) { Thread.currentThread().interrupt(); return; }
            catch (IOException ignored) {}
            java.awt.EventQueue.invokeLater(() -> trayMessage(text,priority));
        });
    }

    private void trayMessage(String text,int priority) {
        if (closed || !SystemTray.isSupported()) return;
        try {
            if (icon==null) {
                var image = javax.imageio.ImageIO.read(getClass().getResource("pcl-icon-32.png"));
                var tray = new TrayIcon(image, "PCL-NT");
                tray.setImageAutoSize(true);
                SystemTray.getSystemTray().add(tray);
                icon=tray;
            }
            icon.displayMessage("PCL-NT · 开服",text,priority==2 ? TrayIcon.MessageType.ERROR :
                    priority==1 ? TrayIcon.MessageType.WARNING : TrayIcon.MessageType.INFO);
        } catch (Exception ignored) { /* In-app notification is always available. */ }
    }

    void close() {
        closed=true;
        java.awt.EventQueue.invokeLater(()->{
            if (icon!=null) SystemTray.getSystemTray().remove(icon);
            icon=null;
        });
    }
}
