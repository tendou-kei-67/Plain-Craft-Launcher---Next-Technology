package io.pclnt.ui;

import io.pclnt.minecraft.*;
import io.pclnt.minecraft.CommunityResources.Kind;
import java.io.*;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** Authenticated web views over the same server model and resource locks used by the desktop. */
final class ServerWeb {
    static final Set<String> OPERATIONS=Set.of("chart","profile","worldCopy","worldSettings","icon",
            "enableSelected","disableSelected","trashSelected","applyUpdates","favorite","installProject");
    private final ServerData data;
    private final ServerAdmin admin;
    private final Path root;
    private final ServerWebLibrary library;

    ServerWeb(ServerData data,CommunityResources catalog,ResourceFavorites favorites){
        this.data=data;
        admin=data.admin;
        root=data.server.directory();
        library=new ServerWebLibrary(data,catalog,favorites);
    }

    Map<String,Object> live(Map<String,String> args)throws IOException{
        var m=admin.view("overview",true);
        var metrics=data.metrics;
        long now=System.currentTimeMillis(), first=now-1000L*metrics.seconds();
        long since=time(args.getOrDefault("since","0"));
        long from=Math.max(first,Math.min(since,now)+1);
        m.put("name",data.name());
        m.put("type",data.server.type());
        m.put("extensions",data.extensions());
        m.put("limit",ServerMetrics.playerLimit(ServerMetrics.totalRam()));
        m.put("icon",data.options.getProperty("icon","server"));
        m.put("now",now);
        m.put("interval",metrics.interval());
        m.put("seconds",metrics.seconds());
        m.put("mask",metrics.mask());
        m.put("days",metrics.retention());
        m.put("colors",ServerMetrics.COLORS);
        m.put("labels",ServerMetrics.LABELS);
        var latest=metrics.latest;
        if(since>0 && (latest==null || latest.time()<=since))m.put("samples",List.of());
        else if(since>0 && latest!=null && latest.time()-since<=metrics.interval()*1500L+500)m.put("samples",List.of(latest));
        else {
            var samples=metrics.read(from,now);
            // Bound full-day responses while preserving gaps. Hourly history remains lossless.
            int step=(samples.size()+4799)/4800;
            if(step>1){
                var compact=new ArrayList<ServerMetrics.Sample>();
                for(int i=0;i<samples.size()-1;i+=step)compact.add(samples.get(i));
                compact.add(samples.getLast());
                samples=compact;
            }
            m.put("stride",Math.max(1,step));
            m.put("samples",samples);
        }
        return m;
    }

    private static long time(String raw)throws IOException{
        if(raw==null||!raw.matches("[0-9]{1,14}"))throw new IOException("时间无效");
        return Long.parseLong(raw);
    }

    Object inspect(Map<String,String> args)throws Exception{
        String target=args.getOrDefault("target","");
        return switch(args.getOrDefault("op","")){
            case "history" -> {
                long from=time(args.get("from"));
                yield data.metrics.read(from,from+3599999);
            }
            case "resources" -> resources(args);
            case "world" -> worldInfo(world(target));
            case "directory" -> directory(target);
            case "relations","affected","projects","files","export" -> library.inspect(args);
            default -> throw new IOException("未知的查看操作");
        };
    }

    private Path world(String id)throws IOException{
        return findWorld(admin,id);
    }
    static Path findWorld(ServerAdmin admin,String id)throws IOException{
        if(admin.resources().stream().noneMatch(r->r.group().equals("存档")&&r.id().equals(id)))
            throw new IOException("存档已变更，请刷新后重试");
        return ServerBackups.safe(admin.data.server.directory(),id);
    }

    private Object resources(Map<String,String> args)throws Exception{
        var items=admin.resources();
        var worlds=new ArrayList<Map<String,Object>>();
        var groups=new LinkedHashMap<String,String>();
        if(!data.extensions().isBlank())groups.put(data.extensions(),data.extensions().equals("mods")?"模组":"插件");
        groups.put(data.bedrock()?"resource_packs":"resourcepacks","资源包");
        if(data.bedrock())groups.put("behavior_packs","行为包");
        for(var item:items){
            if(item.group().equals("存档")){
                var path=ServerBackups.safe(root,item.id());
                var a=Files.readAttributes(path,BasicFileAttributes.class,NOFOLLOW_LINKS);
                worlds.add(Map.of("id",item.id(),"name",item.name(),"current",item.current(),
                    "created",a.creationTime().toMillis(),"modified",a.lastModifiedTime().toMillis(),
                    "icon",ServerWebLibrary.thumbnail(ServerIcons.world(data,path))));
                if(item.current()&&!data.bedrock())groups.put("world:"+item.id(),"数据包 · "+item.name());
            }else {
                var folder=Path.of(item.id()).getParent();
                if(folder!=null&&folder.getNameCount()==1)groups.putIfAbsent(folder.toString(),item.group());
            }
        }
        if(!data.bedrock()&&Files.isDirectory(root.resolve("datapacks"),NOFOLLOW_LINKS))groups.put("datapacks","数据包 · 服务器根目录");
        String requested=args.getOrDefault("scope","");
        if(requested.startsWith("world:")){
            var path=world(requested.substring(6));
            groups.put(requested,"数据包 · "+path.getFileName());
        }
        var cards=new ArrayList<Object>();
        for(var group:groups.entrySet()){
            if(!requested.isEmpty()&&!group.getKey().equals(requested))continue;
            cards.add(library.card(group.getKey(),group.getValue(),items,args.get("refresh")));
        }
        return Map.of("active",admin.hasProcess(),"bedrock",data.bedrock(),"worlds",worlds,"cards",cards);
    }

    private Map<String,Object> worldInfo(Path folder)throws IOException{
        var out=new LinkedHashMap<String,Object>();
        var attr=Files.readAttributes(folder,BasicFileAttributes.class,NOFOLLOW_LINKS);
        out.put("created",attr.creationTime().toMillis());out.put("modified",attr.lastModifiedTime().toMillis());
        out.put("name",folder.getFileName().toString());
        out.put("bedrock",data.bedrock());
        if(data.bedrock())return out;
        var w=WorldSave.read(folder);
        if(w.name()!=null)out.put("name",w.name());
        out.put("version",w.version());out.put("dataVersion",w.dataVersion());
        if(w.seed()!=null)out.put("seed",w.seed().toString());
        if(w.lastPlayed()!=null)out.put("lastPlayed",w.lastPlayed().toEpochMilli());
        out.put("spawn",w.spawn());out.put("playSeconds",w.playSeconds());
        out.put("mode",w.hardcore()?"极限模式":switch(w.gameMode()){
            case 1->"创造模式";case 2->"冒险模式";case 3->"旁观模式";default->"生存模式";});
        out.put("commands",w.commands());out.put("difficulty",w.difficulty());
        out.put("locked",w.difficultyLocked());out.put("backup",w.recoveredFromBackup());
        return out;
    }

    private Object directory(String folder)throws IOException{
        Path path=switch(folder){
            case "root"->root;
            case "worlds"->data.worldFolder();
            default->folder.startsWith("save:")?world(folder.substring(5)):library.folder(folder,false);
        };
        if(!Files.exists(path,NOFOLLOW_LINKS))return List.of();
        try(var files=Files.list(path)){
            return files.filter(p->!Files.isSymbolicLink(p)&&!p.getFileName().toString().startsWith("."))
                .sorted().limit(5000).map(p->Map.of("name",p.getFileName().toString(),"directory",Files.isDirectory(p,NOFOLLOW_LINKS))).toList();
        }
    }

    String manage(Map<String,String> args)throws Exception{
        return admin.writeResources(()->{
            String op=args.get("op"),target=args.getOrDefault("target",""),value=args.getOrDefault("value","");
            switch(op){
                case "chart" -> {
                    int interval=ServerAdmin.number(args.get("interval"),1,60),seconds=ServerAdmin.number(args.get("seconds"),60,86400);
                    int mask=ServerAdmin.number(args.get("mask"),1,31),days=ServerAdmin.number(args.get("days"),1,365);
                    if(seconds%60!=0)throw new IOException("请选择整分钟");
                    data.save(Map.of("interval",""+interval,"seconds",""+seconds,"mask",""+mask,"days",""+days));
                    data.metrics.purge();
                    return "负载设置已保存";
                }
                case "profile" -> {
                    switch(target){
                        case "name"->{
                            if(!ServerData.validName(value.strip()))throw new IOException("服务器名称无效");
                            data.save(Map.of("name",value.strip()));
                        }
                        case "address"->data.save(Map.of("address",ServerData.parseAddress(value.strip(),data.port())));
                        case "motd"->data.edit(data.motdKey(),value);
                        case "max-players"->data.edit(target,value);
                        default->throw new IOException("无效的服务器配置");
                    }
                    data.onConfig.run();
                }
                case "icon" -> {
                    if(!Set.of("A","B","server","world").contains(value))throw new IOException("无效图标");
                    ServerIcons.save(data,value,null);
                    return "已修改服务器显示图标";
                }
                case "worldCopy" -> {
                    if(admin.hasProcess())throw new IOException("请先停服再复制存档");
                    var copied=WorldArchiveInstaller.importLocal(world(target),data.worldFolder(),data.bedrock());
                    return "已复制为 "+copied.getFirst().getFileName();
                }
                case "worldSettings" -> {
                    if(admin.hasProcess()||data.bedrock())throw new IOException("仅可修改已停服的 Java 存档");
                    var path=world(target);
                    var original=WorldSave.read(path);
                    WorldSave.update(path,new WorldSave.Settings(
                        original.commands()==null?null:"true".equals(args.get("commands")),
                        original.difficulty()==null?null:ServerAdmin.number(args.get("difficulty"),0,3),
                        original.difficultyLocked()==null?null:"true".equals(args.get("locked"))));
                }
                default->{return library.manage(args);}
            }
            return admin.hasProcess()?"修改已保存，请重启服务器使更改生效":"已保存";
        });
    }

    String upload(Map<String,String> args,InputStream input)throws Exception{
        try(var upload=ServerWebUpload.receive(input)){
            var files=upload.files();
            return admin.writeResources(()->{
                var scope=args.getOrDefault("scope","");
                if(scope.equals("icon") || scope.equals("multiplayerIcon")){
                    if(files.size()!=1)throw new IOException("请只选择一张图片");
                    if(scope.equals("multiplayerIcon")){
                        ServerIcons.writeMultiplayer(data,ServerIcons.convert(files.getFirst(),64));
                        return "已修改多人游戏列表图标，运行中的服务器请重启后查看";
                    }
                    ServerIcons.save(data,"custom",files.getFirst());
                    return "已修改服务器显示图标";
                }
                return library.install(scope,files);
            });
        }
    }
}
