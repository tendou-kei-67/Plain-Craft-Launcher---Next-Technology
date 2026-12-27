package io.pclnt.ui;

import io.pclnt.minecraft.JavaInstallations;
import io.pclnt.minecraft.LocalServerProcess;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

/** Shared command and validation boundary for JavaFX and the authenticated panel. */
final class ServerAdmin {
    final ServerData data;
    final ServerPlayers players;
    final ServerBackups backups;
    private final Consumer<String> notify;
    private final Path root;
    private volatile LocalServerProcess process;
    private volatile boolean ready;
    private volatile CountDownLatch flushed;
    private volatile boolean busy;
    private volatile List<JavaInstallations.Installation> runtimes;
    record Resource(String group,String name,String id,boolean enabled,boolean current) {}
    record Setting(String key,String label,String value,boolean toggle,boolean secret) {}
    ServerAdmin(ServerData data,Consumer<String> notify){
        this.data=data;this.notify=notify;root=data.server.directory();
        backups=new ServerBackups(data);players=new ServerPlayers(this);
        data.state.addListener((o,old,state)->ready=state==ServerData.State.RUNNING);
    }
    boolean running(){return ready && process!=null;}
    boolean hasProcess(){return process!=null;}
    boolean busy(){return busy;}
    <T> T writeResources(Callable<T> work) throws Exception {
        synchronized(this){
            if(busy)throw new IOException("正在执行其他操作，请稍后再试");
            busy=true;
        }
        try {
            T result=work.call();
            if(process==null)players.detectMods();
            return result;
        } finally {busy=false;}
    }
    synchronized boolean attach(LocalServerProcess session){
        if(busy || process!=null)return false;
        process=session;return true;
    }
    void detach(){process=null;ready=false;players.end();}
    void send(String command)throws IOException{
        var session=process;
        if(!ready||session==null)throw new IOException("请先启动服务器并等待启动完成");
        session.send(command);
    }
    void observe(String line){
        players.line(line);
        var latch=flushed;
        if(latch!=null&&(line.contains("Saved the game")||line.contains("Saved the world")||line.contains("已保存游戏")))latch.countDown();
    }
    static int number(String raw,int min,int max)throws IOException{
        try{int n=Integer.parseInt(raw);if(n>=min && n<=max)return n;}
        catch(NumberFormatException ignored){}
        throw new IOException("请输入 "+min+" 至 "+max+" 之间的整数");
    }
    void tick(){
        try {
            players.tick();
            long now=System.currentTimeMillis();
            if(!Boolean.parseBoolean(data.options.getProperty("auto"))||busy)return;
            long next=Long.parseLong(data.options.getProperty("next","0"));
            if(now<next || process!=null&&!running())return;
            int repeat=data.option("repeat",1440,1,525600);
            long step=repeat*60000L;
            long following=next==0||repeat==1440?backups.next(now):next+((now-next)/step+1)*step;
            data.save(Map.of("next",Long.toString(following)));
            if(next>0)execute(Map.of("op","backup"),false);
        }catch(Exception e){notify.accept("自动任务失败："+e.getMessage());}
    }
    private String createBackup()throws IOException{
        var session=process;
        if(session!=null&&!ready)throw new IOException("启动或关闭期间无法备份");
        if(Boolean.parseBoolean(backups.option("notifyStart","true")))notify.accept("正在备份 "+data.name());
        boolean pause=false;
        try {
            if(session!=null && data.javaServer() && !Set.of("BungeeCord","Velocity","Waterfall","Nukkit","PowerNukkitX").contains(data.server.type())){
                send("save-off");pause=true;
                var latch=new CountDownLatch(1);
                flushed=latch;
                send("save-all flush");
                try{if(!latch.await(45,TimeUnit.SECONDS)||process!=session)throw new IOException("未确认存档写入，请停服后备份");}
                catch(InterruptedException e){Thread.currentThread().interrupt();throw new InterruptedIOException();}
            } else if(session!=null && (data.bedrock()||!data.javaServer()||data.server.type().contains("Nukkit")))
                throw new IOException("该服务端请停服后备份，避免存档损坏");
            String name=backups.create();
            if(Boolean.parseBoolean(backups.option("notifyEnd","true")))notify.accept("备份已完成 · "+name);
            return "备份已完成";
        }finally{
            flushed=null;
            if(pause && process==session)session.send("save-on");
        }
    }
    private static final Map<String,String> TITLES=new LinkedHashMap<>();
    static {
        for(String line:"""
            motd 服务器欢迎语
            server-name 服务器名称
            server-ip 监听地址
            server-port 服务器端口
            server-portv6 IPv6 端口
            online-mode 正版验证
            max-players 最大在线人数
            gamemode 默认游戏模式
            force-gamemode 强制默认游戏模式
            difficulty 游戏难度
            hardcore 极限模式
            level-name 存档名称
            level-seed 世界种子
            level-type 世界类型
            generator-settings 世界生成器配置
            generate-structures 生成建筑
            allow-flight 允许飞行
            allow-nether 允许下界
            pvp 玩家对战
            spawn-protection 出生点保护范围
            spawn-animals 生成动物
            spawn-monsters 生成怪物
            spawn-npcs 生成村民
            view-distance 视距（区块）
            simulation-distance 模拟距离
            player-idle-timeout 空闲踢出时间（分钟）
            max-tick-time 单刻时间上限（毫秒）
            max-world-size 世界大小上限
            max-build-height 建造高度上限
            enable-command-block 启用命令方块
            enable-status 响应服务器状态查询
            enable-query 启用查询协议
            query.port 查询端口
            enable-rcon 启用 RCON
            rcon.password RCON 密码
            rcon.port RCON 端口
            broadcast-console-to-ops 向管理员广播控制台消息
            broadcast-rcon-to-ops 向管理员广播远程命令
            enable-jmx-monitoring 启用 JMX 监控
            enforce-secure-profile 强制安全档案
            enforce-whitelist 移除不在白名单的玩家
            hide-online-players 隐藏在线玩家
            resource-pack 资源包地址
            resource-pack-id 资源包标识
            resource-pack-prompt 资源包提示
            resource-pack-sha1 资源包 SHA-1
            require-resource-pack 强制使用资源包
            prevent-proxy-connections 阻止代理连接
            network-compression-threshold 网络压缩阈值
            op-permission-level 管理员权限等级
            function-permission-level 函数权限等级
            sync-chunk-writes 同步区块写入
            use-native-transport 使用原生网络传输
            entity-broadcast-range-percentage 实体广播范围百分比
            rate-limit 数据包速率限制
            log-ips 记录玩家 IP
            debug 调试模式
            allow-cheats 允许作弊
            default-player-permission-level 默认玩家权限
            tick-distance 模拟距离
            max-threads 最大线程数
            compression-threshold 压缩阈值
            compression-algorithm 压缩算法
            texturepack-required 强制纹理包
            text-filtering-config 文本过滤配置
            text-filtering-version 文本过滤版本
            pause-when-empty-seconds 无人时暂停延时（秒）
            accepts-transfers 接受跨服传送
            region-file-compression 区域文件压缩方式
            bug-report-link 问题反馈链接
            initial-enabled-packs 初始启用的数据包
            initial-disabled-packs 初始禁用的数据包
            management-server-enabled 开启管理服务
            management-server-host 管理服务地址
            management-server-port 管理服务端口
            management-server-secret 管理服务密钥
            management-server-tls-enabled 管理服务加密
            management-server-tls-keystore 管理证书库
            management-server-tls-keystore-password 证书库密码
            """.lines().toList()){
            String[] parts=line.strip().split(" ",2);TITLES.put(parts[0],parts[1]);
        }
    }
    private static boolean secret(String key){return key.matches("(?i).*(password|secret|token|api-key).*");}
    List<Setting> settings()throws IOException{
        var props=data.configValues();
        var result=new ArrayList<Setting>();
        for(String k:new TreeSet<>(props.stringPropertyNames())){
            if(!k.matches("[\\w.-]+") || k.equals("white-list")||k.equals("allow-list"))continue;
            String v=props.getProperty(k);
            result.add(new Setting(k,TITLES.getOrDefault(k,k.replace('-',' ')),secret(k)?"":v,
                    !secret(k)&&v.matches("(?i)true|false"),secret(k)));
        }
        return result;
    }
    private void config(Map<String,String> args)throws IOException{
        var updates=new HashMap<String,String>();
        for(var s:settings()){
            String k=s.key,v=args.get("p-"+k);
            if(v==null || v.equals(s.value)|| s.secret&&v.isBlank())continue;
            if(v.length()>4096 || v.chars().anyMatch(Character::isISOControl) || s.toggle&&!v.matches("true|false"))
                throw new IOException("请检查"+s.label);
            if(k.equals("level-name")&&(!ServerData.validName(v)||v.equals(".")||v.equals("..")))throw new IOException("存档名无效");
            if(k.matches("server-port(v6)?|query\\.port|rcon\\.port"))number(v,1,65535);
            if(k.equals("max-players"))number(v,1,999999999);
            if(k.matches("view-distance|simulation-distance|tick-distance"))number(v,2,96);
            updates.put(k,v);
        }
        if(!updates.isEmpty())data.writeConfig(updates);
    }
    private List<JavaInstallations.Installation> runtimes(){
        if(runtimes==null)runtimes=JavaInstallations.scan(root);
        return runtimes;
    }
    private void launch(Map<String,String> args,boolean web)throws IOException{
        if(!data.javaServer())throw new IOException("该服务端不使用 Java");
        int heap=number(args.get("heap"),128,1048576);
        String mode=args.getOrDefault("memory","elastic");
        if(!Set.of("elastic","custom","fixed").contains(mode))throw new IOException("内存管理方式无效");
        int min=mode.equals("custom")?number(args.get("initial"),64,heap):Math.min(512,heap);
        String java=args.getOrDefault("java",""),jvm=args.getOrDefault("jvm","").strip();
        if(!java.isBlank()){
            if(web && runtimes().stream().noneMatch(i->i.executable().toString().equals(java)))
                throw new IOException("请选择主机上已识别的 Java");
            JavaInstallations.inspect(Path.of(java));
        }
        LocalServerProcess.extraArgs(jvm);
        data.save(Map.of("heap",""+heap,"initial",""+min,"memory",mode,"java",java,"jvm",jvm,
                        "nogui",Boolean.toString("true".equals(args.get("nogui")))));
    }
    List<Resource> resources()throws IOException{
        List<Resource> out=new ArrayList<>();
        String current=data.configValues().getProperty("level-name",data.bedrock()?"Bedrock level":"world");
        var dirs=new LinkedHashMap<String,String>();
        dirs.put(data.bedrock()?"worlds":"","存档");
        for(String dir:List.of("mods","plugins","resourcepacks","resource_packs","behavior_packs","datapacks")){
            dirs.put(dir,switch(dir){case "mods"->"模组";case "plugins"->"插件";case "behavior_packs"->"行为包";case "datapacks"->"数据包";default->"资源包";});
        }
        if(!data.bedrock()&&ServerData.validName(current)&&!current.startsWith("."))dirs.put(current+"/datapacks","数据包");
        for(var pair:dirs.entrySet()){
            Path folder=pair.getKey().isEmpty()?root:ServerBackups.safe(root,pair.getKey());
            if(!Files.isDirectory(folder))continue;
            try(var paths=Files.list(folder)){
                for(Path p:paths.sorted().toList()){
                    if(Files.isSymbolicLink(p)||p.getFileName().toString().startsWith("."))continue;
                    String name=p.getFileName().toString();
                    boolean world=pair.getValue().equals("存档");
                    if(world&&(!Files.isDirectory(p,LinkOption.NOFOLLOW_LINKS)
                            || !Files.isRegularFile(p.resolve("level.dat"),LinkOption.NOFOLLOW_LINKS)))continue;
                    boolean enabled=true;
                    if(!world){
                        if(Files.isDirectory(p,LinkOption.NOFOLLOW_LINKS)){
                            if(pair.getKey().matches("mods|plugins"))continue;
                            enabled=data.bedrock() ? !name.endsWith(".disabled") :
                                    !Files.isRegularFile(p.resolve("pack.mcmeta.disabled"),LinkOption.NOFOLLOW_LINKS)
                                    || Files.exists(p.resolve("pack.mcmeta"),LinkOption.NOFOLLOW_LINKS);
                        }else{
                            String formats=switch(pair.getKey()){
                                case "mods" -> "jar|litemod|zip";
                                case "plugins" -> "jar|phar";
                                default -> "zip|mcpack";
                            };
                            if(!name.matches("(?i).+\\.("+formats+")(\\.(disabled|old))?"))continue;
                            enabled=!name.matches("(?i).+\\.(disabled|old)");
                        }
                    }
                    out.add(new Resource(pair.getValue(),name,root.relativize(p).toString(),enabled,world&&name.equals(current)));
                }
            }
        }
        return out;
    }
    private void manage(Map<String,String> args)throws IOException{
        Resource r=resources().stream().filter(item->item.id.equals(args.get("target"))).findFirst().orElseThrow(()->new IOException("资源不存在"));
        Path p=ServerBackups.safe(root,r.id);
        boolean world=r.group.equals("存档");
        switch(args.get("op")){
            case "activate" -> {
                if(!world||!ServerData.validName(r.name))throw new IOException("请选择有效的存档");
                data.writeConfig(Map.of("level-name",r.name));
            }
            case "trash" -> {
                if(r.current || world&&process!=null)throw new IOException("请停服并切换当前存档后再删除");
                ServerBackups.recycle(p);
            }
            case "rename" -> {
                String name=args.getOrDefault("value","").strip();
                if(!ServerData.validName(name)||name.startsWith(".") || world&&process!=null)throw new IOException("名称无效或存档仍在运行");
                if(!world&&!Files.isDirectory(p)){
                    String stem=r.name.replaceFirst("(?i)\\.(disabled|old)$","");
                    if(!name.endsWith(r.name.substring(stem.lastIndexOf('.'))))throw new IOException("请保留原文件扩展名");
                }
                Path next=p.resolveSibling(name);
                Files.move(p,next);
                if(r.current)try{data.writeConfig(Map.of("level-name",name));}
                catch(IOException e){Files.move(next,p);throw e;}
            }
            case "switch" -> {
                if(world)throw new IOException("该条目无法禁用");
                if(!data.bedrock()&&Files.isDirectory(p,LinkOption.NOFOLLOW_LINKS)){
                    io.pclnt.minecraft.LocalMods.setPackDirectoryEnabled(p,!r.enabled);
                    return;
                }
                String name=r.enabled?r.name+".disabled":r.name.replaceFirst("(?i)\\.(disabled|old)$","");
                if(!ServerData.validName(name))throw new IOException("无法切换此文件");
                Files.move(p,p.resolveSibling(name));
                if(r.group.equals("模组")&&process==null)players.detectMods();
            }
            default -> throw new IOException("无效的资源操作");
        }
    }
    Map<String,Object> view(String tab,boolean web)throws IOException {
        var m=new LinkedHashMap<String,Object>();
        m.put("active",process!=null);m.put("ready",running());m.put("busy",busy);
        switch(tab){
            case "manage" -> {
                var items=resources();
                m.put("resources",items);
                if(!web)m.put("worlds",ServerWorlds.scan(data,items));
            }
            case "players" -> {
                var rows=players.rows();
                m.put("players",rows);m.put("headers",ServerPlayers.HEADERS);m.put("hammer",players.canMute());
                if(web)m.put("faces",rows.stream().map(row->players.avatar(row.getFirst())).toList());
            }
            case "backup" -> {
                m.put("backups",backups.list());
                m.put("destination",backups.location().toString());
                m.put("time",backups.option("time","03:00"));m.put("repeat",backups.option("repeat","1440"));
                m.put("pattern",backups.option("pattern","Server-{time}"));
                for(String k:List.of("auto","incremental","notifyStart","notifyEnd"))
                    m.put(k,Boolean.parseBoolean(backups.option(k,k.startsWith("notify")?"true":"false")));
            }
            case "settings" -> {
                m.put("javaServer",data.javaServer());
                if(web&&data.javaServer())m.put("runtimes",runtimes().stream().map(i->List.of(i.executable().toString(),i.toString())).toList());
                for(var e:Map.of("java","","jvm","","heap","2048","initial","512","nogui","false","memory","elastic").entrySet())
                    m.put(e.getKey(),data.options.getProperty(e.getKey(),e.getValue()));
                m.put("settings",settings());
                m.put("allowed",players.allowed());
                m.put("allow",Boolean.parseBoolean(data.configValues().getProperty(data.bedrock()?"allow-list":"white-list")));
            }
            default -> {
                var metrics=data.metrics;
                m.put("version",data.versionLabel());m.put("tps",metrics.stability());
                m.put("max",data.maxPlayers);m.put("motd",data.motd);m.put("address",data.address());
                m.put("latency",Math.round(metrics.latency));m.put("memory",Math.round(metrics.allocated()/ServerMetrics.MIB));
                m.put("uptime",metrics.started==0?0:(System.currentTimeMillis()-metrics.started)/1000);
                if(metrics.latest!=null)m.put("load",metrics.latest);
            }
        }
        return m;
    }
    String execute(Map<String,String> args,boolean web)throws IOException{
        String op=args.getOrDefault("op","");
        if(data.server.type().equals("不可用"))throw new IOException("服务器不可用");
        synchronized(this){
            if(busy)throw new IOException("正在执行其他操作，请稍后再试");
            busy=true;
        }
        try {
            String target=args.getOrDefault("target","");
            switch(op){
                case "command" -> {send(args.getOrDefault("value",""));return "命令已提交";}
                case "backup" -> {return createBackup();}
                case "schedule" -> {backups.configure(args,web);return "备份设置已保存";}
                case "removeBackup" -> {backups.remove(target);return "备份已移至回收站";}
                case "restore" -> {
                    if(process!=null)throw new IOException("还原前请关闭服务器");
                    Path old=backups.restore(target);data.reload();
                    return "已还原，原目录保留在 "+old;
                }
                case "player" -> {players.act(args);return "已处理玩家操作，请查看控制台";}
                case "allowAdd","allowRemove","allowSwitch" -> {
                    if(process!=null&&!running())throw new IOException("请等待服务器完成启动或关闭后再修改白名单");
                    players.whitelist(op,target);
                    if(op.equals("allowSwitch")&&data.bedrock()&&running())return "白名单已保存，请重启基岩版服务器使更改生效";
                    return "已提交白名单更改";
                }
                case "config" -> config(args);
                case "launch" -> launch(args,web);
                case "activate","switch","trash","rename" -> manage(args);
                default -> throw new IOException("无效操作");
            }
            return process==null?"已保存":"修改已保存，请重启服务器使更改生效";
        } finally {busy=false;}
    }
}
