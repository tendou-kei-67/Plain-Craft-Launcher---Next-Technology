package io.pclnt.probe;

import java.io.PrintStream;
import java.lang.instrument.Instrumentation;
import java.lang.reflect.Method;
import java.util.Collection;

/** Java 8 compatible, read-only metrics for the JVM we start. No class transformation or network listener. */
public final class ServerProbe implements Runnable {
    private final Instrumentation instrumentation;
    private final PrintStream pipe = System.out;
    private final String prefix;
    private Object server;
    private Class<?> bukkit;
    private long lastTicks = -1, lastTime;
    private int passes;

    private ServerProbe(String marker, Instrumentation instrumentation) {
        this.prefix = marker + " ";
        this.instrumentation = instrumentation;
    }

    public static void premain(String marker, Instrumentation instrumentation) {
        try {
            Thread thread = new Thread(new ServerProbe(marker, instrumentation), "PCL-NT server metrics");
            thread.setDaemon(true);
            thread.start();
        } catch (Exception ignored) { /* Monitoring must never prevent startup. */ }
    }

    private static Object call(Object receiver, String... names) {
        if (receiver == null) return null;
        Class<?> type = receiver instanceof Class ? (Class<?>)receiver : receiver.getClass();
        for (String name : names) {
            try {
                Method method = type.getMethod(name);
                return method.invoke(receiver instanceof Class ? null : receiver);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {}
        }
        return null;
    }

    private static Object field(Object receiver, String... names) {
        if (receiver != null) for (String name : names) {
            try { return receiver.getClass().getField(name).get(receiver); }
            catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {}
        }
        return null;
    }

    private void discover() {
        if (server != null || bukkit != null || passes >= 300 || passes++ % 5 != 0) return;
        for (Class<?> c : instrumentation.getAllLoadedClasses()) {
            switch (c.getName()) {
                case "org.bukkit.Bukkit":
                    if (call(c,"getServer") != null) bukkit = c;
                    break;
                case "net.fabricmc.loader.api.FabricLoader":
                    server = call(call(c,"getInstance"),"getGameInstance");
                    break;
                case "net.minecraftforge.server.ServerLifecycleHooks":
                case "net.neoforged.neoforge.server.ServerLifecycleHooks":
                case "net.minecraftforge.fml.server.ServerLifecycleHooks":
                    server = call(c,"getCurrentServer");
                    break;
                case "net.minecraft.server.MinecraftServer":
                    server = call(c,"getServer");
                    break;
                default: continue;
            }
            if (bukkit != null || server != null) break;
        }
    }

    private double tps() {
        Object ticks = bukkit != null ? call(bukkit,"getCurrentTick") :
                call(server,"getTickCount","getTicks","method_3780","m_129921_");
        if (ticks instanceof Number) {
            long current = ((Number) ticks).longValue();
            long now = System.nanoTime();
            double expected = (now-lastTime)/50_000_000d;
            double rate = lastTicks >= 0 && current >= lastTicks && expected>0
                    ? 20d*(current-lastTicks)/Math.round(expected) : -1;
            lastTime = now;
            lastTicks = current;
            return Math.min(20,rate);
        }
        Object value = call(bukkit,"getTPS");
        return value instanceof double[] && ((double[])value).length > 0 ? Math.min(20,((double[])value)[0]) : -1;
    }

    private static int ping(Object player) {
        Object value = call(player,"getPing");
        if (value == null) value = field(player,"pingMilliseconds","field_13967","latency","f_8941_");
        if (value == null) value = call(field(player,"connection","networkHandler","field_13987","f_8906_"),
                "latency","getLatency","method_52405","m_295773_");
        return value instanceof Number ? ((Number)value).intValue() : -1;
    }

    public void run() {
        while (!Thread.currentThread().isInterrupted()) {
            try { Thread.sleep(1000); } catch (InterruptedException e) { return; }
            int count = -1;
            double rate = -1, delay = -1;
            try {
                discover();
                rate = tps();
                Object list = bukkit != null ? call(bukkit,"getOnlinePlayers") :
                        call(call(server,"getPlayerManager","getPlayerList","method_3760","m_6846_"),
                                "getPlayerList","getPlayers","method_14571","m_11314_");
                if (list instanceof Collection) {
                    Object[] players = ((Collection<?>)list).toArray();
                    count = players.length;
                    long total = 0;
                    int found = 0;
                    for (Object player : players) {
                        int ms = ping(player);
                        reportPlayer(player,ms);
                        if (ms >= 0) { total += ms; found++; }
                    }
                    if (found == count && count > 0) delay = (double)total/count;
                }
            } catch (RuntimeException | LinkageError ignored) {}
            Runtime vm = Runtime.getRuntime();
            pipe.println(prefix + (vm.totalMemory()-vm.freeMemory()) + " " + vm.maxMemory() + " " +
                    rate + " " + count + " " + delay);
        }
    }

    private void reportPlayer(Object player,int ping) {
        Object profile=call(player,"getGameProfile","method_7334","m_36316_");
        Object name=call(profile,"getName","name");
        if(name==null)name=call(player,"getName");
        if(name==null||!name.toString().matches("[A-Za-z0-9_]{1,16}"))return;
        Object uuid=call(player,"getUniqueId","getUUID","getUuid","method_5667","m_20148_");
        Object location=call(player,"getLocation");
        Object entity=location==null?player:location;
        Object mode=call(player,"getGameMode","gameMode");
        if(mode==null)mode=call(field(player,"gameMode","interactionManager","field_13974"),"getGameMode","getGameModeForPlayer","method_14257");
        pipe.println(prefix+"player "+name+" "+uuid+" "+ping+" "+String.valueOf(mode).replace(' ','_')+" "+
            coord(call(entity,"getX","method_23317","m_20185_"))+" "+coord(call(entity,"getY","method_23318","m_20186_"))+" "+
            coord(call(entity,"getZ","method_23321","m_20189_"))+" "+call(player,"isOp"));
    }
    private static String coord(Object x){return x instanceof Number?Long.toString((long)Math.floor(((Number)x).doubleValue())):"-";}
}
