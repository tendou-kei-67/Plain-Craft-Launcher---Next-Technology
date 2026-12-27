package io.pclnt.ui;

import io.pclnt.minecraft.LocalServers.Server;
import io.pclnt.minecraft.MinecraftServerStatus;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.regex.Pattern;

/** Instance display metadata lives outside the game directory. Only explicit game options edit server.properties. */
final class ServerData {
    enum State {
        OFF("未开启","关闭"), STARTING("启动中","正在启动"), RUNNING("运行中","开启"), STOPPING("停止中","正在关闭");

        final String listText, detailText;
        State(String listText,String detailText) { this.listText=listText; this.detailText=detailText; }
    }
    final javafx.beans.property.ObjectProperty<State> state=new javafx.beans.property.SimpleObjectProperty<>(State.OFF);
    final Server server;
    final Path root, config;
    final Properties options = new Properties();
    final ServerMetrics metrics;
    ServerAdmin admin;
    volatile int maxPlayers,configuredPort;
    volatile String motd;
    Runnable onConfig=()->{};

    ServerData(Server server, Path root) {
        this.server=server;
        this.root=root;
        config=server.directory().resolve("server.properties");
        var file=root.resolve("detail.properties");
        if (Files.isRegularFile(file)) {
            try (var input=Files.newInputStream(file)) { options.load(input); }
            catch(IOException | IllegalArgumentException e) { log(e); }
        }
        reload();
        metrics=new ServerMetrics(this);
    }

    static void log(Exception e) {
        System.getLogger(ServerData.class.getName()).log(System.Logger.Level.WARNING,"读取或保存服务器信息失败",e);
    }

    void reload() {
        var values=new Properties();
        if (Files.isRegularFile(config)) {
            try(var reader=Files.newBufferedReader(config)) { values.load(reader); }
            catch(IOException | IllegalArgumentException e) { log(e); }
        }
        maxPlayers=number(values,"max-players",bedrock()?10:20,1,Integer.MAX_VALUE);
        configuredPort=number(values,"server-port",server.port()>0?server.port():bedrock()?19132:25565,1,65535);
        motd=values.getProperty(motdKey(),server.description());
        onConfig.run();
    }

    boolean bedrock() { return server.type().equals("基岩版 BDS") || server.type().equals("基岩版"); }
    String motdKey() { return bedrock()?"server-name":"motd"; }
    boolean javaServer() { return !bedrock() && !server.type().equals("PocketMine-MP"); }
    String versionLabel() {
        String version=metrics.version.isBlank()?"未识别":metrics.version;
        return switch(server.type()) {
            case "基岩版 BDS","基岩版","PocketMine-MP","Nukkit","PowerNukkitX" -> version+" · 基岩";
            case "不可用" -> version;
            default -> version+" · Java";
        };
    }
    String name() { return options.getProperty("name",server.name()); }
    Path worldFolder() throws IOException {
        return bedrock() ? ServerBackups.safe(server.directory(),"worlds") : server.directory();
    }
    Path world() throws IOException {
        String name=configValues().getProperty("level-name",bedrock()?"Bedrock level":"world");
        if(!validName(name)||name.startsWith("."))throw new IOException("存档名无效");
        return ServerBackups.safe(worldFolder(),name);
    }
    String address() { return options.getProperty("address","127.0.0.1:"+port()); }
    int port() { return configuredPort; }

    static String parseAddress(String value,int port) throws IOException {
        if (value.isBlank()) return "";
        if (value.contains("/") || value.contains("\\")) throw new IOException("请输入域名或 IP，可附带端口");
        var address=MinecraftServerStatus.address(value);
        String host=address.host();
        if (host.matches("[0-9.]+") && !ipv4(host)) throw new IOException("IPv4 地址无效");
        if (host.contains(":")) {
            if (!host.matches("[a-fA-F0-9:.]+")) throw new IOException("IPv6 地址无效");
            java.net.InetAddress.getByName(host);
        }
        return address.explicitPort()?address.display():address.display()+":"+port;
    }

    private static boolean ipv4(String host) {
        String[] parts=host.split("\\.",-1);
        return parts.length==4 && Arrays.stream(parts).allMatch(s->s.matches("[0-9]{1,3}") && Integer.parseInt(s)<256);
    }

    static int number(Properties props,String key,int def,int min,int max) {
        try { int n=Integer.parseInt(props.getProperty(key,"").strip()); return n<min || n>max?def:n; }
        catch (NumberFormatException e) { return def; }
    }

    int option(String key,int def,int min,int max) { return number(options,key,def,min,max); }

    synchronized void save(Map<String,String> changes) throws IOException {
        var next=new Properties();
        next.putAll(options);
        changes.forEach((k,v)->{if(v.isBlank())next.remove(k);else next.setProperty(k,v);});
        Files.createDirectories(root);
        var bytes=new ByteArrayOutputStream();
        next.store(bytes,"PCL-NT");
        replace(root.resolve("detail.properties"),bytes.toByteArray());
        options.putAll(next);
        changes.forEach((k,v)->{if(v.isBlank())options.remove(k);});
    }

    static boolean validName(String name) {
        return !name.isBlank() && name.length()<=80 && !name.endsWith(".")
                && !Pattern.compile("[\\p{Cntrl}<>:\"/\\\\|?*\\p{Zl}\\p{Zp}]").matcher(name).find();
    }

    static boolean validMotd(String value) {
        return value.length()<=256 && value.chars().noneMatch(c->Character.isISOControl(c)||c==0x2028||c==0x2029);
    }

    void edit(String key,String value) throws IOException {
        if (key.equals("max-players")) {
            if(!value.matches("[1-9][0-9]{0,8}")) throw new IOException("人数必须为正整数");
        } else if (!key.equals(motdKey()) || !validMotd(value)) throw new IOException("无效的服务器配置");
        writeConfig(Map.of(key,value));
    }

    Properties configValues() throws IOException {
        Properties p=new Properties();
        if(Files.isSymbolicLink(config))throw new IOException("不支持链接配置文件");
        if(Files.exists(config))try(var in=Files.newBufferedReader(config)){p.load(in);}
        return p;
    }

    synchronized void writeConfig(Map<String,String> changes)throws IOException {
        if(Files.isSymbolicLink(config) || !Files.isDirectory(server.directory())) throw new IOException("配置文件位置不可写");
        String old=Files.exists(config)?Files.readString(config):"";
        String sep=old.contains("\r\n")?"\r\n":"\n";
        var lines=new ArrayList<>(old.lines().toList());
        for(var entry:changes.entrySet())update(lines,entry.getKey(),entry.getValue());
        replace(config,(String.join(sep,lines)+sep).getBytes(StandardCharsets.UTF_8));
        reload();
    }

    private void update(List<String> lines,String key,String value) throws IOException {
        String encoded=value;
        if (!bedrock()) {
            var p=new Properties();
            p.setProperty(key,value);
            var bytes=new ByteArrayOutputStream();
            p.store(bytes,null);
            encoded=bytes.toString(StandardCharsets.ISO_8859_1).lines().filter(l->l.startsWith(key+"="))
                    .findFirst().orElseThrow().substring(key.length()+1);
        }
        String replacement=key+"="+encoded;
        boolean found=false;
        for (int i=0;i<lines.size();i++) {
            if (!lines.get(i).matches("\\s*"+Pattern.quote(key)+"(?:\\s+.*|[=:].*|$)")) continue;
            int end=i;
            while (!bedrock() && end+1<lines.size() && continued(lines.get(end))) end++;
            lines.subList(i+1,end+1).clear();
            lines.set(i,replacement);
            found=true;
        }
        if (!found) lines.add(replacement);
    }

    private static boolean continued(String line) {
        int n=0;
        for(int i=line.length()-1;i>=0 && line.charAt(i)=='\\';i--) n++;
        return n%2==1;
    }

    static void replace(Path path,byte[] bytes) throws IOException {
        Path temp=Files.createTempFile(path.getParent(),".pclnt-",".tmp");
        try {
            Files.write(temp,bytes);
            try { Files.move(temp,path,StandardCopyOption.REPLACE_EXISTING,StandardCopyOption.ATOMIC_MOVE); }
            catch(AtomicMoveNotSupportedException e) { Files.move(temp,path,StandardCopyOption.REPLACE_EXISTING); }
        } finally { Files.deleteIfExists(temp); }
    }

    String extensions() {
        return switch(server.type()) {
            case "Fabric","Forge","NeoForge","Quilt" -> "mods";
            case "Paper","Folia","Purpur","Pufferfish","Spigot","CraftBukkit","Bukkit","Velocity","BungeeCord",
                 "Waterfall","Arclight","Mohist","Magma","CatServer","Nukkit","PowerNukkitX","PocketMine-MP" -> "plugins";
            default -> "";
        };
    }
}
