package io.pclnt.minecraft;

import io.pclnt.minecraft.LocalServers.Server;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.ArrayList;
import java.util.jar.*;
import java.util.regex.Pattern;

/** Owns exactly one child. A stop request is sent to that child's console, never to a port or process name. */
public final class LocalServerProcess implements AutoCloseable {
    private static final boolean WINDOWS = java.io.File.separatorChar == '\\';
    private static final Pattern VERSION = Pattern.compile("^(\\d{1,2})\\.(\\d{1,2})(?:\\.(\\d{1,2}))?.*$");
    private final Server server;
    private final java.util.Properties options=new java.util.Properties();
    private Process child;
    private boolean closed;
    private volatile boolean forced;
    private final String marker = "PCL-METRIC-" + java.util.UUID.randomUUID();

    public String marker() { return marker+" "; }

    private static Path probeJar() throws IOException {
        String probe = "io/pclnt/probe/ServerProbe.class";
        try (var input = LocalServerProcess.class.getResourceAsStream("/" + probe)) {
            if (input == null) return null;
            byte[] bytes=input.readAllBytes();
            // An IDE can compile this helper with the launcher's target instead of the Maven Java 8 target.
            if (bytes.length<8 || java.nio.ByteBuffer.wrap(bytes).getShort(6)>52)
                throw new IOException("监控组件需要使用 Maven 的 server-probe 编译配置");
            var manifest = new Manifest();
            manifest.getMainAttributes().putValue("Manifest-Version","1.0");
            manifest.getMainAttributes().putValue("Premain-Class","io.pclnt.probe.ServerProbe");
            var jar = Files.createTempFile("pclnt-probe-", ".jar");
            jar.toFile().deleteOnExit();
            try (var output = new JarOutputStream(Files.newOutputStream(jar),manifest)) {
                output.putNextEntry(new JarEntry(probe));
                output.write(bytes);
            }
            return jar;
        }
    }

    public LocalServerProcess(Server server) {
        this.server = server;
    }
    public LocalServerProcess(Server server, java.util.Properties settings) {
        this(server);
        options.putAll(settings);
    }

    public Process start() throws IOException {
        var args = new ArrayList<>(command(server,options));
        Path probe = null;
        if (!server.type().equals("基岩版 BDS") && !server.type().equals("PocketMine-MP")) {
            try {
                probe = probeJar();
                if (probe != null) args.add(1,"-javaagent:" + probe + "=" + marker);
            } catch (IOException e) {
                System.getLogger(getClass().getName()).log(System.Logger.Level.WARNING,"无法加载服务端监控",e);
            }
        }
        var builder = new ProcessBuilder(args).directory(server.directory().toFile())
                .redirectErrorStream(true);
        if (server.type().equals("基岩版 BDS") && !WINDOWS) {
            var env = builder.environment();
            env.put("LD_LIBRARY_PATH", server.directory() + ":" + env.getOrDefault("LD_LIBRARY_PATH", ""));
        }
        synchronized (this) {
            if (closed || child != null) throw new IOException("此启动请求已结束或已执行");
            child = builder.start();
            if (probe != null) {
                Path temp = probe;
                child.onExit().thenRun(() -> { try { Files.deleteIfExists(temp); } catch (IOException ignored) {} });
            }
            return child;
        }
    }

    static List<String> command(Server server) throws IOException {
        return command(server,new java.util.Properties());
    }

    static List<String> command(Server server,java.util.Properties options) throws IOException {
        var root = server.directory();
        if (!Files.isDirectory(root)) throw new IOException("服务器目录不存在或不可访问");
        if (server.type().equals("基岩版 BDS")) {
            var binary = root.resolve(WINDOWS ? "bedrock_server.exe" : "bedrock_server");
            if (!Files.isExecutable(binary)) throw new IOException("找不到当前系统可执行的基岩版服务端");
            return List.of(binary.toString());
        }
        if (server.type().equals("PocketMine-MP")) {
            var phar = root.resolve("PocketMine-MP.phar");
            if (!Files.isRegularFile(phar)) throw new IOException("未找到 PocketMine-MP.phar");
            var php = root.resolve(WINDOWS ? "bin/php/php.exe" : "bin/php7/bin/php");
            return List.of(Files.isExecutable(php) ? php.toString() : "php", phar.toString());
        }
        var entry = LocalServers.javaEntry(server, WINDOWS);
        String java = options.getProperty("java","");
        if(java.isBlank())java=javaExecutable(server.version().isBlank()?options.getProperty("installedVersion",""):server.version()).toString();
        else java=JavaInstallations.inspect(Path.of(java)).executable().toString();
        String relative = root.relativize(entry).toString();
        int max=Integer.parseInt(options.getProperty("heap","2048"));
        int min=switch(options.getProperty("memory","elastic")){
            case "fixed"->max;
            case "custom"->Integer.parseInt(options.getProperty("initial","512"));
            default->Math.min(512,max);
        };
        var result=new ArrayList<>(List.of(java,"-Xms"+min+"M","-Xmx"+(max%1024==0?max/1024+"G":max+"M")));
        result.addAll(extraArgs(options.getProperty("jvm","")));
        if(relative.endsWith("_args.txt"))result.add("@"+relative);
        else result.addAll(List.of("-jar",relative));
        if(Boolean.parseBoolean(options.getProperty("nogui","false")))result.add("-nogui");
        return result;
    }

    public static List<String> extraArgs(String line)throws IOException {
        if(line.isBlank())return List.of();
        var args=List.of(line.strip().split("\\s+"));
        for(String arg:args)if(!arg.matches("-XX:(?:[+-](?:UseG1GC|UseZGC|UseParallelGC|UseSerialGC|AlwaysPreTouch|UseStringDeduplication|DisableExplicitGC|UnlockExperimentalVMOptions|ParallelRefProcEnabled|PerfDisableSharedMem|UseNUMA|ZGenerational)|(?:MaxGCPauseMillis|G1[A-Za-z]+|InitiatingHeapOccupancyPercent|ParallelGCThreads|ConcGCThreads|MaxMetaspaceSize|MaxDirectMemorySize|MaxTenuringThreshold|SurvivorRatio|ActiveProcessorCount|ReservedCodeCacheSize)=[0-9]+[kKmMgG]?)|-Xss[0-9]+[kKmMgG]?|-D(?:file.encoding|user.language|user.country|user.timezone|java.net.preferIPv4Stack)=[A-Za-z0-9_./+-]+"))
            throw new IOException("不支持的 JVM 参数："+arg+"。内存请用上方设置，支持 GC、线程和编码参数。");
        return args;
    }

    static Path javaExecutable(String version) throws IOException {
        var current = Path.of(System.getProperty("java.home"), "bin", WINDOWS ? "java.exe" : "java");
        var match = VERSION.matcher(version);
        if (!match.matches()) return current;
        int major = Integer.parseInt(match.group(1));
        int minor = Integer.parseInt(match.group(2));
        int patch = match.group(3) == null ? 0 : Integer.parseInt(match.group(3));
        int target = major >= 26 ? 25 : minor > 20 || minor == 20 && patch >= 5 ? 21
                : minor >= 18 ? 17 : minor == 17 ? 16 : 8;
        if (target == Runtime.version().feature()) return current;
        try {
            return GameLaunch.javaExecutable(target);
        } catch (IOException missing) {
            if (target >= 16 && Runtime.version().feature() > target) return current;
            throw new IOException("未找到适用于 " + version + " 的 Java " + target, missing);
        }
    }

    public synchronized void stop() throws IOException {
        if (child == null || !child.isAlive()) return;
        String command = switch (server.type()) {
            case "BungeeCord", "Waterfall" -> "end";
            case "Velocity" -> "shutdown";
            default -> "stop";
        };
        send(command);
    }

    public synchronized void forceStop() {
        if (child != null && child.isAlive()) {
            child.destroyForcibly();
            forced=true;
        }
    }

    public boolean wasForced() { return forced; }

    public synchronized void send(String command) throws IOException {
        if (child == null || !child.isAlive()) throw new IOException("服务器未运行");
        if (command.isBlank() || command.length()>32767 || command.chars().anyMatch(Character::isISOControl))
            throw new IOException("命令为空、过长或含控制字符");
        var console = child.getOutputStream();
        console.write((command + "\n").getBytes(StandardCharsets.UTF_8));
        console.flush();
    }

    @Override public synchronized void close() throws IOException {
        if (closed) return;
        closed = true;
        stop();
    }
}
