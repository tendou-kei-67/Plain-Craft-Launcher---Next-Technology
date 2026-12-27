package io.pclnt.ui;

import java.lang.management.ManagementFactory;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.IntSupplier;
import java.util.regex.Pattern;

final class ServerMetrics {
    static final String[] LABELS={"CPU","JVM 内存","物理内存","TPS","在线玩家"};
    static final String[] COLORS={"#2885ff","#00bdd1","#344ec5","#ee5253","#eab620"};
    static final double MIB=1024*1024;
    private static final long HOUR=3600000;
    private static final Pattern PLAYER=Pattern.compile("(?:^|\\s)([a-zA-Z0-9_]{1,16}) (joined|left) the game\\s*$");
    private static final Pattern BEDROCK=Pattern.compile("Player (connected|disconnected): ([^,]+)");
    private static final Pattern VERSION=Pattern.compile("(?i)Starting minecraft server version (\\S+)");
    private static final Pattern BEDROCK_VERSION=Pattern.compile("(?i)\\bVersion:\\s*([0-9]+(?:\\.[0-9]+){2,3})\\b");
    private static final Pattern READY=Pattern.compile(
            "(?i)(?:^|[\\s:])(?:Done\\s*\\([0-9.,]+\\s*(?:s|ns|ms)\\)[!.]?|Server started\\.?)(?:\\s|$)");
    private static final Pattern PROXY_READY=Pattern.compile("(?i)\\bListening on (?:/|\\[)?\\S+:\\d+\\s*$");
    private static final Pattern FORMAT=Pattern.compile("\\x1B\\[[0-9;]*m|§.");
    private static final Pattern TPS=Pattern.compile("(?i)(?:^|[\\s:])(?:TPS from last [^:]+:|Mean TPS:|TPS:)\\s*\\*?([0-9]+(?:\\.[0-9]+)?)");
    private static final com.sun.management.OperatingSystemMXBean OS=
            ManagementFactory.getOperatingSystemMXBean() instanceof com.sun.management.OperatingSystemMXBean bean?bean:null;
    private static long checked;
    private static double load=-1;
    static synchronized double cpu() {
        if (OS!=null && System.currentTimeMillis()-checked>=800) {
            checked=System.currentTimeMillis();
            load=OS.getCpuLoad();
        }
        return load<0?-1:load*100;
    }
    static long totalRam() { return OS==null?0:OS.getTotalMemorySize(); }
    static int playerLimit(long bytes) {
        long gb=Math.round(bytes/1073741824d);
        return gb<=8?20:gb<=16?30:gb<=32?50:gb<=64?80:100;
    }

    record Sample(long time,double cpu,double heap,double ram,double tps,double players) {
        double get(int index) {
            return switch(index) {case 0 -> cpu;case 1 -> heap;case 2 -> ram;case 3 -> tps;default -> players;};
        }
        void write(DataOutputStream out) throws IOException {
            out.writeLong(time);
            for(int i=0;i<5;i++) out.writeFloat((float)get(i));
        }
        static Sample read(DataInputStream in) throws IOException {
            return new Sample(in.readLong(),in.readFloat(),in.readFloat(),in.readFloat(),in.readFloat(),in.readFloat());
        }
    }

    private record Probe(long time,double used,double max,double tps,int players,double ping) {}
    private final ServerData data;
    private final Path files;
    private final Object io = new Object();
    private final Deque<Sample> window=new ArrayDeque<>();
    final Set<String> names=ConcurrentHashMap.newKeySet();
    private volatile Probe probe;
    private volatile long logTpsTime, lastPing, lastSaved;
    private volatile double logTps=-1;
    private volatile boolean ready;
    private Runnable onReady;
    volatile long started;
    volatile double latency=-1;
    volatile String version;
    volatile Sample latest;
    private volatile Process running;
    private volatile boolean warned;

    ServerMetrics(ServerData data) {
        this.data=data;
        version=data.server.version().isBlank()?data.options.getProperty("installedVersion",""):data.server.version();
        files=data.root.resolve("metrics");
        Thread.startVirtualThread(this::purge);
    }

    int interval() { return data.option("interval",1,1,60); }
    int seconds() { return data.option("seconds",60,60,86400); }
    int retention() { return data.option("days",7,1,365); }
    int mask() { return data.option("mask",3,1,31); }
    double allocated() { var p=probe; return p!=null?p.max: data.javaServer()?data.option("heap",2048,128,1048576)*MIB:0; }

    synchronized void begin(Process process,IntSupplier pingInterval,Runnable onReady) {
        running=process;
        ready=false;
        this.onReady=onReady;
        started=System.currentTimeMillis();
        probe=null;
        latest=null;
        logTpsTime=lastPing=lastSaved=0;
        latency=-1;
        names.clear();
        synchronized(window) {window.clear();}
        Thread.startVirtualThread(()->{
            long next=System.nanoTime();
            while (running==process && process.isAlive()) {
                sample(pingInterval.getAsInt());
                next+=1_000_000_000L;
                try {TimeUnit.NANOSECONDS.sleep(Math.max(0,next-System.nanoTime()));}
                catch (InterruptedException e){return;}
                if (next<System.nanoTime()-1_000_000_000L) next=System.nanoTime();
            }
        });
    }

    synchronized void end() {
        running=null; onReady=null; ready=false;
        started=0; latency=-1; latest=null; probe=null; names.clear();
    }

    private void markReady() {
        if (ready) return;
        ready=true;
        var callback=onReady;
        onReady=null;
        callback.run();
    }

    synchronized boolean accept(Process owner,String marker,String line) {
        if (owner!=running) return line.startsWith(marker);
        if (line.startsWith(marker)) {
            if(data.admin!=null && line.startsWith(marker+"player ")) {
                data.admin.players.probe(line.substring(marker.length()+7));
                return true;
            }
            String[] values=line.substring(marker.length()).split(" ");
            if (values.length==5) try {
                probe=new Probe(System.currentTimeMillis(),Long.parseLong(values[0]),Long.parseLong(values[1]),
                        Double.parseDouble(values[2]),Integer.parseInt(values[3]),Double.parseDouble(values[4]));
                // The agent also reports heap usage before the game has started ticking.
                if (probe.tps>0 && Double.isFinite(probe.tps)) markReady();
            } catch(NumberFormatException ignored) {}
            return true;
        }
        var clean=FORMAT.matcher(line).replaceAll("").stripLeading();
        if (clean.startsWith("> ")) clean=clean.substring(2);
        if(clean.contains("> "))return false;
        if(data.admin!=null)data.admin.observe(clean);
        if (!ready && (READY.matcher(clean).find() ||
                (Set.of("BungeeCord","Waterfall","Velocity").contains(data.server.type())
                        && PROXY_READY.matcher(clean).find()))) markReady();
        var v=(data.bedrock()?BEDROCK_VERSION:VERSION).matcher(clean);
        if (v.find()) version=v.group(1);
        var p=PLAYER.matcher(clean);
        var b=BEDROCK.matcher(clean);
        if (p.find()) { if(p.group(2).equals("joined")) names.add(p.group(1)); else names.remove(p.group(1)); }
        if (b.find()) { if(b.group(1).equals("connected")) names.add(b.group(2)); else names.remove(b.group(2)); }
        var tick=TPS.matcher(clean);
        if (tick.find()) {
            logTps=Math.min(20,Double.parseDouble(tick.group(1)));
            logTpsTime=System.currentTimeMillis();
            if (logTps>0) markReady();
        }
        return false;
    }

    private void sample(int pingSeconds) {
        long now=System.currentTimeMillis();
        var p=probe;
        if (p!=null && now-p.time>3500) p=null;
        double ram=totalRam()>0?100d*(1-OS.getFreeMemorySize()/(double)totalRam()):-1;
        double heap=p==null||p.max<=0?-1:p.used*100/p.max;
        double tps=p!=null && p.tps>=0?p.tps:now-logTpsTime<2500?logTps:-1;
        int count=p!=null && p.players>=0?p.players:ready||!names.isEmpty()?names.size():-1;
        if (count<=0 || p==null || p.ping<0) {latency=-1;lastPing=0;}
        else if (now-lastPing>=pingSeconds*1000L) {latency=p.ping;lastPing=now;}
        var s=new Sample(now,cpu(),heap,ram,tps,count);
        synchronized(window) {
            window.addLast(s);
            while(!window.isEmpty() && now-window.getFirst().time>300000)window.removeFirst();
        }
        if (now-lastSaved<interval()*1000L-100) return;
        latest=s;
        long previous=lastSaved;
        lastSaved=now;
        if(previous/HOUR!=now/HOUR)purge();
        synchronized(io) {
            try {
                Files.createDirectories(files);
                try(var output=new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(
                        files.resolve(now/HOUR+".bin"),StandardOpenOption.CREATE,StandardOpenOption.APPEND)))) {
                    s.write(output);
                }
            } catch(IOException e) { if(!warned) ServerData.log(e); warned=true; }
        }
    }

    String stability() {
        if (started==0) return "—";
        synchronized(window) {
            if (window.isEmpty() || window.getLast().tps<0) return "—";
            if (window.getLast().time-window.getFirst().time<298000) return "采样中";
            return grade(window);
        }
    }

    static String grade(Collection<Sample> values) {
        int total=0,full=0,below16=0;
        double min=20;
        for (var s:values) if(s.tps>=0) {
            total++;
            if (s.tps>=20) full++;
            if (s.tps<16) below16++;
            min=Math.min(min,s.tps);
        }
        if(total==0 || total<values.size()*.95) return "采样不足";
        double ratio=(double)full/total;
        if(full==total)return "稳定";
        if(ratio>=.9 && min>=18)return "较为稳定";
        if(ratio>=.7 && min>=15.5)return "较小波动";
        if(ratio>=.5 && min>=13)return "较大波动";
        if(ratio<.1 && (min<13 || below16>total*.5))return "十分卡顿";
        return "卡顿";
    }

    void purge() {
        synchronized(io) {
            if(!Files.isDirectory(files))return;
            try(var list=Files.newDirectoryStream(files,"*.bin")) {
                long earliest=System.currentTimeMillis()/HOUR-retention()*24L;
                for(Path path:list) {
                    String name=path.getFileName().toString();
                    if(name.matches("[0-9]{1,12}\\.bin") && Long.parseLong(name.split("\\.")[0])<earliest) Files.deleteIfExists(path);
                }
            } catch(IOException e) { ServerData.log(e); }
        }
    }

    List<Sample> read(long from,long to) throws IOException {
        from=Math.max(from,System.currentTimeMillis()-retention()*24L*HOUR);
        List<Sample> samples=new ArrayList<>();
        for(long h=from/HOUR;h<=to/HOUR;h++) {
            Path file=files.resolve(h+".bin");
            synchronized(io) {
                if(!Files.isRegularFile(file))continue;
                try(var input=new DataInputStream(new BufferedInputStream(Files.newInputStream(file)))) {
                    while(true) {
                        Sample s=Sample.read(input);
                        if(s.time>=from && s.time<=to)samples.add(s);
                    }
                } catch(EOFException ignored) {}
            }
        }
        return samples;
    }
}
