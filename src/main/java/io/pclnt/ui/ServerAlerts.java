package io.pclnt.ui;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import javafx.application.Platform;

final class ServerAlerts {
    private final Properties options;
    private final Notifications messages;
    private final Map<String,Long> last = new HashMap<>();
    private final Map<String,Deque<String>> tails = new ConcurrentHashMap<>();
    private final Set<String> crashed = ConcurrentHashMap.newKeySet();
    enum Destination { LIST, INFO, LOAD, CONSOLE, PLAYERS }
    record Target(String id, Destination destination) {}
    private final ServerDesktopNotifications desktop = new ServerDesktopNotifications();
    private Consumer<Target> onOpen = ignored -> {};
    private volatile boolean closed;

    ServerAlerts(Properties options, Notifications messages) {
        this.options = options;
        this.messages = messages;
    }

    void onOpen(Consumer<Target> handler) { onOpen = handler; }

    static Target target(String id, String category) {
        return switch (category) {
            case "normal" -> new Target(id, Destination.INFO);
            case "players" -> new Target(id, Destination.PLAYERS);
            case "lag" -> new Target(id, Destination.LOAD);
            case "errors", "crash", "unexpected" -> new Target(id, Destination.CONSOLE);
            case "cpu", "memory" -> new Target("", Destination.LIST);
            default -> throw new IllegalArgumentException("Unknown server alert: " + category);
        };
    }

    void started(String id, String name) { event(id,"normal", name + " 已启动",0); }

    void monitor(String id, String name, Process process, java.util.function.Predicate<String> consume) {
        var lines = new ArrayDeque<String>();
        tails.put(id, lines);
        crashed.remove(id);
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
                        event(id,"players",name + " · " + line,0);
                    else if (lower.contains("can't keep up") || lower.contains("server has stopped responding"))
                        event(id,"lag",name + " 严重卡顿",1);
                    else if (lower.contains("/error]") || lower.contains("[error]") || lower.contains("/fatal]"))
                        event(id,"errors",name + " · " + line,2);
                }
            } catch (IOException ignored) {}
        });
        Thread.startVirtualThread(() -> {
            if (!(ManagementFactory.getOperatingSystemMXBean() instanceof com.sun.management.OperatingSystemMXBean os)) return;
            try {
                while (!closed && process.isAlive()) {
                    Thread.sleep(5000);
                    if (!process.isAlive()) break;
                    if (ServerMetrics.cpu() >= 95) event(id,"cpu","主机 CPU 占用达到 95%",1);
                    if (os.getTotalMemorySize()>0 && os.getFreeMemorySize()<os.getTotalMemorySize()*.1)
                        event(id,"memory","主机可用物理内存不足 10%",1);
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
        if (forced) event(id,"normal",name+" 已强制关闭",0);
        else if (requested && status==0) event(id,"normal",name + " 已关闭",0);
        else if (crash || status!=0) event(id,"crash",name+" 异常退出，退出码 " + status,2);
        else event(id,"unexpected",name+" 已自行退出",1);
    }

    private void event(String id,String category,String message,int priority) {
        if (closed || !Boolean.parseBoolean(options.getProperty(category))) return;
        var target = target(id, category);
        long now=System.currentTimeMillis();
        if (List.of("cpu","memory","lag","errors").contains(category)) {
            String key = category + ":" + target.id();
            synchronized (last) {
                if (now-last.getOrDefault(key,0L)<60000) return;
                last.put(key,now);
            }
        }
        String text = message.length()>150 ? message.substring(0,150)+"…" : message;
        Platform.runLater(()->{
            if (closed || !Boolean.parseBoolean(options.getProperty(category))) return;
            Runnable open = () -> { if (!closed) onOpen.accept(target); };
            messages.post(text,priority==2 ? Notifications.Kind.ERROR : Notifications.Kind.INFO,open);
            if (Boolean.parseBoolean(options.getProperty("desktop")))
                desktop.show(text,priority,target,() -> Platform.runLater(open));
        });
    }

    void close() {
        closed=true;
        desktop.close();
    }
}
