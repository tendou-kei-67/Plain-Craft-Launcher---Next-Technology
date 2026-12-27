package io.pclnt.ui;

import io.pclnt.minecraft.*;
import io.pclnt.minecraft.CommunityResources.*;
import io.pclnt.minecraft.CommunityResources.File;
import io.pclnt.minecraft.LocalMods.Archive;
import java.io.*;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;
import java.util.concurrent.*;
import javax.imageio.ImageIO;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** Each server has its own resource snapshots. Browser-supplied download URLs and disk paths are never used. */
final class ServerWebLibrary {
    private final ServerData data;
    private final Path root;
    private final CommunityResources catalog;
    private final ResourceFavorites favorites;
    private final Map<String,Scan> scans=new LinkedHashMap<>();
    private record Choice(String scope,Project project,File file){}
    private final Map<String,Choice> choices=new LinkedHashMap<>();

    ServerWebLibrary(ServerData data,CommunityResources catalog,ResourceFavorites favorites){
        this.data=data;root=data.server.directory();this.catalog=catalog;this.favorites=favorites;
    }
    private static Kind kind(String scope){
        if(scope.startsWith("world:"))return Kind.DATAPACK;
        return switch(scope){
            case "mods"->Kind.MOD;
            case "resourcepacks"->Kind.RESOURCEPACK;
            case "datapacks"->Kind.DATAPACK;
            case "worlds"->Kind.WORLD;
            default->null;
        };
    }
    Path folder(String scope,boolean create)throws IOException{
        if(scope.equals("worlds"))return data.worldFolder();
        Path path;
        if(scope.startsWith("world:")){
            var world=ServerWeb.findWorld(data.admin,scope.substring(6));
            path=ServerBackups.safe(world,"datapacks");
        }else if(Set.of("mods","plugins","datapacks","resourcepacks","resource_packs","behavior_packs").contains(scope))
            path=ServerBackups.safe(root,scope);
        else throw new IOException("未知资源目录");
        if(create)Files.createDirectories(path);
        return path;
    }
    static String thumbnail(byte[] bytes){
        if(bytes==null)return "";
        try(var input=new javax.imageio.stream.MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))){
            var readers=ImageIO.getImageReaders(input);
            if(!readers.hasNext())return "";
            var reader=readers.next();
            try {
                reader.setInput(input,true,true);
                int width=reader.getWidth(0),height=reader.getHeight(0);
                if(width<=0||height<=0||(long)width*height>16_000_000)return "";
                int step=Math.max(1,Math.max(width,height)/64);
                var params=reader.getDefaultReadParam();params.setSourceSubsampling(step,step,0,0);
                var image=reader.read(0,params);
                var out=new java.awt.image.BufferedImage(44,44,java.awt.image.BufferedImage.TYPE_INT_ARGB);
                var g=out.createGraphics();
                try{g.drawImage(image,0,0,44,44,null);}finally{g.dispose();}
                var raw=new ByteArrayOutputStream();
                ImageIO.write(out,"png",raw);
                return "data:image/png;base64,"+Base64.getEncoder().encodeToString(raw.toByteArray());
            }finally{reader.dispose();}
        }catch(IOException|RuntimeException badIcon){return "";}
    }

    private final class Scan {
        final List<Archive> archives;
        final Kind kind;
        final long created=System.currentTimeMillis();
        final Map<Archive,String> icons=new ConcurrentHashMap<>();
        volatile Map<Archive,InstalledResource> matches=Map.of();
        volatile Map<String,File> updates=Map.of();
        volatile boolean pending;
        volatile String warning="";
        Scan(Kind kind,List<Archive> archives){
            this.kind=kind;this.archives=archives;
            for(var a:archives)try{if(!a.icon().isBlank())icons.put(a,thumbnail(LocalMods.icon(a)));}
            catch(IOException ignored){}
            if(catalog!=null&&!archives.isEmpty()){
                pending=true;
                Thread.startVirtualThread(this::identify);
            }
        }
        void identify(){
            try{
                var fingerprints=new LinkedHashMap<Archive,WorldDatapacks.Fingerprint>();
                for(var a:archives)if(!a.unpacked() && a.state()!=LocalMods.State.UNAVAILABLE)
                    try{fingerprints.put(a,LocalMods.fingerprint(a,catalog.canIdentifyCurseForge()));}
                    catch(IOException changed){warning="部分文件已更改，请刷新";}
                if(fingerprints.isEmpty())return;
                var result=catalog.identifyResources(kind,List.copyOf(fingerprints.values()));
                if(!result.unavailable().isEmpty())warning="部分资源源暂不可用";
                var recognized=new HashMap<Archive,InstalledResource>();
                fingerprints.forEach((a,f)->{var match=result.matches().get(f.sha1());if(match!=null)recognized.put(a,match);});
                matches=Map.copyOf(recognized);
                if(matches.isEmpty())return;
                var installed=List.copyOf(matches.values());
                var loaders=ServerLibraries.loaders(data).stream().map(s->s.toLowerCase(Locale.ROOT)).toList();
                updates=kind==Kind.DATAPACK?catalog.datapackUpdates(installed,data.metrics.version).candidates()
                    :catalog.localResourceUpdates(kind,installed,data.metrics.version,loaders);
                try(var pool=Executors.newFixedThreadPool(4,Thread.ofVirtual().factory())){
                    matches.forEach((a,m)->{
                        if(icons.getOrDefault(a,"").isEmpty()&&m.project().icon()!=null)
                            pool.submit(()->{
                                try{icons.put(a,thumbnail(catalog.iconBytes(m.project().icon())));}
                                catch(Exception ignored){}
                            });
                    });
                }
            }catch(Exception failure){warning="更新检测未完成，可点击刷新重试";}
            finally{pending=false;}
        }
        File update(Archive a){var m=matches.get(a);return m==null?null:updates.get(m.sha1());}

        Map<String,Object> row(Archive a){
            var r=new LinkedHashMap<String,Object>();
            var match=matches.get(a);
            var project=match==null?null:match.project();
            String title=project==null?a.name():project.localizedTitle();
            if(title.startsWith("未识别")||title.isBlank())title=a.fileName().replaceFirst("(?i)\\.(jar|litemod|zip)(\\.(disabled|old))?$","");
            r.put("id",root.relativize(a.path()).toString());r.put("file",a.fileName());
            r.put("name",title);r.put("english",project==null?a.name():project.title());
            r.put("version",a.version().isBlank()&&match!=null?match.version():a.version());
            r.put("description",project!=null&&!project.summary().isBlank()?project.summary():a.description());
            r.put("ids",a.ids());r.put("size",a.size());r.put("created",a.created().toMillis());r.put("modified",a.modified().toMillis());
            r.put("problem",a.problem());r.put("error",a.state()==LocalMods.State.UNAVAILABLE);r.put("enabled",a.state()==LocalMods.State.ENABLED);
            r.put("icon",icons.getOrDefault(a,""));
            if(project!=null){
                r.put("tags",CommunityResourcePage.categoryNames(kind,project));
                r.put("url",project.website());
            }
            if(update(a)!=null)r.put("update",update(a).name());
            return r;
        }
    }

    private synchronized Scan scan(String scope,boolean refresh)throws Exception{
        var current=scans.get(scope);
        if(current!=null&&(!refresh||current.pending)&&System.currentTimeMillis()-current.created<300000)return current;
        var path=folder(scope,false);
        var scan=new Scan(kind(scope),LocalMods.scan(path.getParent(),kind(scope)));
        if(scans.size()>=16)scans.remove(scans.keySet().iterator().next());
        scans.put(scope,scan);
        return scan;
    }
    synchronized void invalidate(){scans.clear();}
    Map<String,Object> card(String scope,String title,List<ServerAdmin.Resource> items,String refresh)throws Exception{
        var result=new LinkedHashMap<String,Object>();
        result.put("scope",scope);result.put("title",title);
        result.put("online",catalog!=null && kind(scope)!=null);
        if(kind(scope)!=null){
            var s=scan(scope,"1".equals(refresh));
            result.put("pending",s.pending);result.put("warning",s.warning);
            result.put("rows",s.archives.stream().map(s::row).toList());
            if(favorites!=null)result.put("folders",LocalServerPage.onFx(()->favorites.folders().stream()
                    .map(f->Map.of("name",f.name(),"id",f.id().toString())).toList()));
        }else{
            var rows=new ArrayList<Object>();
            for(var item:items)if(Path.of(item.id()).getParent()!=null && Path.of(item.id()).getParent().toString().equals(scope)){
                var path=ServerBackups.safe(root,item.id());
                var a=Files.readAttributes(path,BasicFileAttributes.class,NOFOLLOW_LINKS);
                rows.add(Map.of("name",item.name(),"file",item.name(),"id",item.id(),"enabled",item.enabled(),
                    "size",a.size(),"modified",a.lastModifiedTime().toMillis(),"created",a.creationTime().toMillis()));
            }
            result.put("rows",rows);
        }
        return result;
    }

    private synchronized String remember(Choice item){
        if(choices.size()>=256)choices.remove(choices.keySet().iterator().next());
        var id=UUID.randomUUID().toString();choices.put(id,item);return id;
    }
    private synchronized Choice choice(String scope,String id)throws IOException{
        var item=choices.get(id);
        if(item==null||!scope.equals(item.scope))throw new IOException("下载列表已过期，请重新搜索");
        return item;
    }
    private Object browse(String scope,Map<String,String> args)throws Exception{
        var kind=kind(scope);
        if(kind==null||catalog==null)throw new IOException("此类型不支持社区下载");
        folder(scope,false);
        var term=args.getOrDefault("value","").strip();
        if(term.length()>128)throw new IOException("搜索关键词过长");
        var loaders=ServerLibraries.loaders(data);
        var filter=new Filter(term,args.getOrDefault("version",data.metrics.version),
                kind==Kind.MOD&&!loaders.isEmpty()?loaders.getFirst().toLowerCase(Locale.ROOT):"");
        int offset=ServerAdmin.number(args.getOrDefault("offset","0"),0,10000);
        if("projects".equals(args.get("op"))){
            var page=catalog.searchAll(kind,filter,offset);
            return Map.of("more",page.more(),"rows",page.items().stream().map(p->Map.of(
                "id",remember(new Choice(scope,p,null)),"name",p.localizedTitle(),"description",p.summary())).toList());
        }
        var project=choice(scope,args.get("target")).project;
        var page=catalog.files(project,filter,offset);
        return Map.of("more",page.more(),"rows",page.items().stream().filter(f->f.url()!=null).map(f->Map.of(
                "id",remember(new Choice(scope,project,f)),"name",f.name(),"description",f.title())).toList());
    }

    Object inspect(Map<String,String> args)throws Exception{
        String scope=args.getOrDefault("scope","");
        switch(args.get("op")){
            case "affected" -> {
                var relations=ModRelations.scan(root,ServerLibraries.runtime(data));
                var ids=new HashSet<>(Arrays.asList(args.getOrDefault("target","").split("\n")));
                var selected=relations.hosts().stream().map(ModRelations.Host::archive)
                        .filter(a->ids.contains(root.relativize(a.path()).toString())).toList();
                return Map.of("affected",relations.affectedBy(selected).stream().map(Archive::fileName).toList(),
                        "warnings",relations.warnings());
            }
            case "relations"->{
                var relations=ModRelations.scan(root,ServerLibraries.runtime(data));
                var rows=new ArrayList<String>();
                for(var host:relations.hosts()){
                    for(var d:host.dependencies())rows.add(host.archive().name()+"  →  "+d.declaration().id()+" "+d.declaration().range()
                            +" · "+switch(d.declaration().relation()){case REQUIRED->"必需";case OPTIONAL->"可选";case BREAKS->"不兼容";case CONFLICTS->"冲突";}
                            +" · "+switch(d.status()){case INSTALLED->"已安装";case DISABLED->"已禁用";case BUNDLED->"内置";case VERSION_MISMATCH->"版本不匹配";case MISSING->"缺失";case CONDITIONAL->"条件依赖";});
                }
                for(var conflict:relations.conflicts())rows.add("冲突："+conflict.first().name()+" / "+conflict.second().name());
                rows.addAll(relations.warnings());
                return rows;
            }
            case "export"->{
                if(kind(scope)==null||kind(scope)==Kind.WORLD)throw new IOException("不支持此资源类型");
                var s=scan(scope,false);
                var file=Files.createTempFile("pcl-info-",".txt");
                try{
                    LocalMods.export(s.archives,s.matches,file,"csv".equals(args.get("value")));
                    return Files.readString(file);
                }finally{Files.deleteIfExists(file);}
            }
            default->{return browse(scope,args);}
        }
    }

    private static String report(LocalMods.Batch batch)throws IOException{
        if(!batch.failures().isEmpty()){
            var problem=batch.failures().getFirst();
            throw new IOException("成功 "+batch.changed()+" 项，失败 "+batch.failures().size()+" 项。"+problem.path().getFileName()+" · "+problem.cause().getMessage());
        }
        return "已处理 "+batch.changed()+" 个文件";
    }

    String manage(Map<String,String> args)throws Exception{
        String scope=args.getOrDefault("scope",""),op=args.get("op");
        try{
            if(op.equals("installProject")){
                var file=choice(scope,args.get("target")).file;
                if(file==null)throw new IOException("请选择文件版本");
                var temp=Files.createTempDirectory("pcl-download-");
                try{
                    Path archive=ServerBackups.safe(temp,file.name());
                    if(!archive.getParent().equals(temp)||file.name().startsWith("."))throw new IOException("无效的文件名");
                    catalog.download(file,archive);
                    try{return install(scope,List.of(archive));}
                    finally{Files.deleteIfExists(archive);}
                }finally{Files.deleteIfExists(temp);}
            }
            Set<String> ids=new LinkedHashSet<>(Arrays.asList(args.getOrDefault("target","").split("\n")));
            if(ids.contains("")||ids.size()>2000)throw new IOException("请选择 1 至 2000 个文件");
            Path dir=folder(scope,false);
            if(scope.equals("worlds"))throw new IOException("请从存档列表执行操作");
            if(kind(scope)==null){
                var entries=data.admin.resources().stream().filter(item->ids.contains(item.id())&&Path.of(item.id()).getParent()!=null
                    &&Path.of(item.id()).getParent().toString().equals(scope)).toList();
                if(entries.size()!=ids.size()||!Set.of("trashSelected","enableSelected","disableSelected").contains(op))throw new IOException("请刷新资源列表");
                int n=0;
                for(var entry:entries){
                    var p=ServerBackups.safe(root,entry.id());
                    if(op.equals("trashSelected"))ServerBackups.recycle(p);
                    else if(op.equals("enableSelected")==entry.enabled())continue;
                    else Files.move(p,p.resolveSibling(entry.enabled()?entry.name()+".disabled":entry.name().replaceFirst("(?i)\\.(disabled|old)$","")));
                    n++;
                }
                return "已处理 "+n+" 个文件";
            }
            var scan=scan(scope,false);
            var selected=scan.archives.stream().filter(a->ids.contains(root.relativize(a.path()).toString())).toList();
            if(selected.size()!=ids.size())throw new IOException("文件已更改，请刷新列表");
            Path game=dir.getParent();
            String cascade=args.getOrDefault("cascade","none");
            if(scan.kind==Kind.MOD && !cascade.equals("none") && Set.of("disableSelected","trashSelected").contains(op)){
                var affected=ModRelations.scan(game,ServerLibraries.runtime(data)).affectedBy(selected);
                if(!String.join("\n",affected.stream().map(Archive::fileName).sorted().toList()).equals(args.get("affected")))
                    throw new IOException("模组依赖已变化，请刷新并重新选择");
                if(op.equals("trashSelected"))
                    return report(LocalMods.removeWithDependents(game,selected,affected,cascade.equals("trash"),false));
                var all=new ArrayList<>(selected);
                all.addAll(affected);
                return report(LocalMods.setEnabled(game,all,false));
            }
            switch(op){
                case "favorite" -> {
                    var entries=selected.stream().map(scan.matches::get).filter(Objects::nonNull)
                            .map(m->new ResourceFavorites.Entry(scan.kind,m.project(),"")).toList();
                    if(favorites==null||entries.isEmpty())throw new IOException("尚未识别所选资源");
                    return LocalServerPage.onFx(()->{
                        var dest=favorites.folders().stream().filter(f->f.id().toString().equals(args.get("value"))).findFirst().orElseThrow();
                        favorites.merge(dest,entries);return "已收藏 "+entries.size()+" 个资源";
                    });
                }
                case "applyUpdates" -> {
                    var plan=selected.stream().filter(a->scan.update(a)!=null)
                        .map(a->new LocalMods.Update(a,scan.matches.get(a).sha1(),scan.update(a))).toList();
                    if(plan.isEmpty())throw new IOException("请等待更新检测完成并刷新");
                    return report(LocalMods.update(game,scan.kind,plan,catalog));
                }
                case "enableSelected","disableSelected"->{return report(LocalMods.setEnabled(game,scan.kind,selected,op.equals("enableSelected")));}
                case "trashSelected"->{return report(LocalMods.remove(game,scan.kind,selected,false));}
                default->throw new IOException("未知的批量操作");
            }
        }finally{if(!op.equals("favorite"))invalidate();}
    }

    String install(String scope,List<Path> files)throws Exception{
        Path dir=folder(scope,true);
        try{
            int count=0;
            if(kind(scope)==Kind.WORLD){
                for(var path:files)count+=WorldArchiveInstaller.importLocal(path,dir,data.bedrock()).size();
                return "已导入 "+count+" 个存档";
            }
            if(kind(scope)!=null)return report(LocalMods.install(dir.getParent(),kind(scope),files));
            String formats=scope.equals("plugins")?"jar|phar":"mcpack|zip";
            for(var file:files){
                var name=file.getFileName().toString();
                if(name.startsWith(".")||!name.matches("(?i).+\\.("+formats+")")||!Files.isRegularFile(file,NOFOLLOW_LINKS))
                    throw new IOException("不支持的文件类型");
                var target=ServerBackups.safe(dir,name);
                Path temp=Files.createTempFile(dir,".pcl-web-",".part");
                try{
                    Files.copy(file,temp,StandardCopyOption.REPLACE_EXISTING);
                    Files.move(temp,target);
                    count++;
                }finally{Files.deleteIfExists(temp);}
            }
            return "已安装 "+count+" 个文件";
        }finally{invalidate();}
    }
}
