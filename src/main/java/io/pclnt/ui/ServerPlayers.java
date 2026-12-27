package io.pclnt.ui;

import com.google.gson.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.regex.*;
import java.util.zip.ZipFile;

final class ServerPlayers {
    static final List<String> HEADERS=List.of("玩家名称","权限","游戏模式","在线时长","状态","位置","延迟","连接 IP","IP 区域","账号类型");
    static final String NAME="[A-Za-z0-9_]{1,16}";
    private static final Pattern LOGIN=Pattern.compile("("+NAME+")\\[/([\\da-fA-F:.]+):\\d+\\] logged in with entity id .*? at \\((?:\\[.*?])?([-\\d.]+), ([-\\d.]+), ([-\\d.]+)\\)");
    private static final Pattern JOIN=Pattern.compile("(?:^|\\s)("+NAME+") (joined|left) the game\\s*$");
    private static final Pattern ID=Pattern.compile("UUID of player ("+NAME+") is ([a-fA-F\\d-]{36})");
    private static final Pattern BDS=Pattern.compile("Player (connected|disconnected): ([^,]+)");
    private static final Gson JSON=new GsonBuilder().setPrettyPrinting().create();
    private final ServerData data;
    private final ServerAdmin admin;
    private final Path root;
    private final Properties history=new Properties();
    private final Map<String,Long> online=new LinkedHashMap<>();
    private final Map<String,String[]> live=new HashMap<>();
    private final Map<String,String> cachedFaces=new java.util.concurrent.ConcurrentHashMap<>();
    private boolean dirty;
    private long lastSave;
    private volatile boolean hammer;
    ServerPlayers(ServerAdmin admin) {
        this.admin=admin;data=admin.data;root=data.server.directory();
        Path file=data.root.resolve("players.properties");
        if(Files.isRegularFile(file))try(var in=Files.newInputStream(file)){history.load(in);}
        catch(Exception e){ServerData.log(e);}
    }
    private void put(String name,String key,String value){
        if(!Objects.equals(history.setProperty(key+"."+name,value),value))dirty=true;
    }
    private String get(String name,String key){return history.getProperty(key+"."+name,"");}
    synchronized void flush() throws IOException {
        if(!dirty)return;
        Files.createDirectories(data.root);
        var bytes=new ByteArrayOutputStream();
        history.store(bytes,"PCL-NT server player history");
        ServerData.replace(data.root.resolve("players.properties"),bytes.toByteArray());
        lastSave=System.currentTimeMillis();dirty=false;
    }
    synchronized void end(){
        online.clear();live.clear();
        try{flush();}catch(IOException e){ServerData.log(e);}
    }
    private void join(String name) {
        if(!valid(name))return;
        history.remove("hidden."+name);
        online.putIfAbsent(name,System.currentTimeMillis());
        put(name,"seen",String.valueOf(System.currentTimeMillis()));
    }
    private boolean valid(String name){
        return name.matches(NAME) || data.bedrock() && name.matches("[\\p{L}0-9_ -]{1,32}");
    }
    synchronized void line(String raw) {
        String line=raw.replaceAll("\\x1b\\[[0-9;]*m|§.","");
        if(line.contains("> "))return;
        var id=ID.matcher(line);
        if(id.find())put(id.group(1),"uuid",id.group(2));
        var login=LOGIN.matcher(line);
        if(login.find()){
            String n=login.group(1);
            join(n);put(n,"ip",login.group(2));
            try{put(n,"pos",String.format(Locale.ROOT,"X:%.0f Y:%.0f Z:%.0f",Double.valueOf(login.group(3)),Double.valueOf(login.group(4)),Double.valueOf(login.group(5))));}
            catch(NumberFormatException ignored){}
        }
        var j=JOIN.matcher(line);
        if(j.find())presence(j.group(1),j.group(2).equals("joined"));
        var b=BDS.matcher(line);
        if(b.find())presence(b.group(2),b.group(1).equals("connected"));
    }
    private void presence(String n,boolean active){
        if(active)join(n);else {online.remove(n);live.remove(n);}
    }
    synchronized void probe(String line) {
        String[] f=line.split(" ",-1);
        if(f.length!=8 || !f[0].matches(NAME))return;
        if(!online.containsKey(f[0]))join(f[0]);
        if(f[1].matches("[a-fA-F0-9-]{36}"))put(f[0],"uuid",f[1]);
        live.put(f[0],f);
    }
    private JsonArray array(String file)throws IOException{
        Path path=ServerBackups.safe(root,file);
        if(!Files.exists(path))return new JsonArray();
        try(var r=Files.newBufferedReader(path)){return JsonParser.parseReader(r).getAsJsonArray();}
        catch(RuntimeException e){throw new IOException(file+" 格式异常，已保留原文件");}
    }
    static String field(JsonElement entry,String key){
        var value=entry.getAsJsonObject().get(key);
        return value==null||value.isJsonNull()?"":value.getAsString();
    }
    private boolean detect() {
        if(!Files.isDirectory(root.resolve("mods")))return false;
        try(var mods=Files.newDirectoryStream(root.resolve("mods"),"*.jar")){
            for(var jar:mods)try(var zip=new ZipFile(jar.toFile())){
                var meta=zip.getEntry("fabric.mod.json");
                if(meta!=null)try(var in=new InputStreamReader(zip.getInputStream(meta),StandardCharsets.UTF_8)){
                    if("banhammer".equalsIgnoreCase(field(JsonParser.parseReader(in),"id")))return true;
                }
            }catch(IOException|RuntimeException ignored){}
        }catch(IOException ignored){}
        return false;
    }
    void detectMods(){hammer=detect();}
    boolean canMute(){return hammer;}
    String avatar(String name){
        String id=get(name,"uuid");
        String fallback=name.hashCode()%2==0?"Steve":"Alex";
        if(!id.matches("[a-fA-F0-9-]{32,36}"))return fallback;
        return cachedFaces.computeIfAbsent(id,key->{
            Path dir=data.root.getParent().getParent().resolve("cache/profile-skins");
            for(String candidate:List.of(key,key.replace("-",""))){
                Path path=dir.resolve(candidate+".png");
                if(!Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS))continue;
                try(var in=Files.newInputStream(path)){
                    var bytes=in.readNBytes(1048577);
                    if(bytes.length>1048576)continue;
                    var img=javax.imageio.ImageIO.read(new ByteArrayInputStream(bytes));
                    if(img==null||img.getWidth()!=64||img.getHeight()<32)continue;
                    var face=new java.awt.image.BufferedImage(8,8,java.awt.image.BufferedImage.TYPE_INT_ARGB);
                    var g=face.createGraphics();
                    try{
                        g.drawImage(img.getSubimage(8,8,8,8),0,0,null);
                        if(img.getHeight()==64)g.drawImage(img.getSubimage(40,8,8,8),0,0,null);
                    }finally{g.dispose();}
                    var out=new ByteArrayOutputStream();
                    javax.imageio.ImageIO.write(face,"png",out);
                    return Base64.getEncoder().encodeToString(out.toByteArray());
                }catch(IOException ignored){}
            }
            return fallback;
        });
    }
    private static String mode(String s){
        return switch(s.toLowerCase(Locale.ROOT)){
            case "0","survival"->"生存";case "1","creative"->"创造";
            case "2","adventure"->"冒险";case "3","spectator"->"旁观";default->"—";
        };
    }
    private static String value(String s){return s.isBlank()?"—":s;}
    synchronized List<List<String>> rows() throws IOException {
        var ops=new HashSet<String>();
        for(var e:array("ops.json"))ops.add(field(e,"name"));
        var names=new LinkedHashSet<>(online.keySet());
        for(var key:history.stringPropertyNames())if(key.startsWith("seen."))names.add(key.substring(5));
        for(var e:array("usercache.json")){
            String n=field(e,"name");
            if(valid(n)&&get(n,"hidden").isEmpty()){names.add(n);put(n,"uuid",field(e,"uuid"));}
        }
        var rows=new ArrayList<List<String>>();
        for(String n:names){
            avatar(n);
            Long start=online.get(n);
            long t=start==null?0:(System.currentTimeMillis()-start)/1000;
            String ip=get(n,"ip"),id=get(n,"uuid"),pos=get(n,"pos");
            String[] f=live.get(n);
            if(f!=null && !f[4].equals("-"))pos="X:"+f[4]+" Y:"+f[5]+" Z:"+f[6];
            String account="—";
            try{
                if(!id.isBlank())account=switch(UUID.fromString(id).version()){case 3->"离线";case 4->"正版";default->"—";};
            }catch(IllegalArgumentException ignored){}
            rows.add(List.of(n,ops.contains(n)||f!=null&&f[7].equals("true")?"OP":"玩家",
                    f==null?"—":mode(f[3]),start==null?"—":String.format(Locale.ROOT,"%02d:%02d:%02d",t/3600,t/60%60,t%60),
                    start==null?"离线":"在线",start==null?"—":value(pos),f==null||f[2].equals("-1")?"—":f[2]+" ms",
                    value(ip),ServerRegions.lookup(ip),account));
        }
        return rows;
    }
    private String target(String name)throws IOException{
        if(!valid(name))throw new IOException("玩家名称不可用");
        return name.contains(" ")?"\""+name+"\"":name;
    }
    private static String undo(String op,boolean hammer){
        return switch(op){
            case "ban"->hammer?"unban":"pardon";
            case "ban-ip"->hammer?"unban-ip":"pardon-ip";
            case "mute"->"unmute";
            default->throw new IllegalArgumentException();
        };
    }
    synchronized void tick()throws IOException{
        long now=System.currentTimeMillis();
        if(admin.running())for(String key:history.stringPropertyNames()){
            if(!key.startsWith("until."))continue;
            long expiry=Long.parseLong(history.getProperty(key));
            if(expiry<=0||now<expiry)continue;
            var parts=key.split("\\.",3);
            String arg=get(parts[2],parts[1]+"Target");
            if(arg.isEmpty())continue;
            admin.send(undo(parts[1],false)+" "+arg);
            history.remove(key);dirty=true;
        }
        if(now-lastSave>5000)flush();
    }
    synchronized void act(Map<String,String> args)throws IOException{
        String n=args.getOrDefault("target",""),who=target(n),op=args.getOrDefault("kind",""),value=args.getOrDefault("value","").strip();
        if(rows().stream().noneMatch(row->row.getFirst().equals(n))) throw new IOException("请选择列表中的玩家");
        if(op.equals("forget")){
            if(online.containsKey(n))throw new IOException("只能删除离线记录");
            for(String key:List.of("seen","uuid","ip","pos"))history.remove(key+"."+n);
            put(n,"hidden","true");flush();return;
        }
        if(Set.of("tp","gamemode","kick").contains(op)&&!online.containsKey(n))throw new IOException("玩家已下线");
        String reason=args.getOrDefault("reason","").strip();
        if(!ServerData.validMotd(reason))throw new IOException("理由应为 256 字以内的单行文本");
        String suffix=reason.isEmpty()?"":" "+reason;
        switch(op){
            case "tp" -> {
                if(!online.containsKey(value)&&!value.matches("-?\\d{1,8}(?:\\.\\d+)?(?: +-?\\d{1,8}(?:\\.\\d+)?){2}"))
                    throw new IOException("请输入在线玩家名或 X Y Z 坐标");
                admin.send("tp "+who+" "+(online.containsKey(value)?target(value):value));
            }
            case "gamemode" -> {
                value=args.getOrDefault("mode",value);
                if(!Set.of("survival","creative","adventure","spectator").contains(value))throw new IOException("无效模式");
                admin.send("gamemode "+value+" "+who);
            }
            case "op","deop" -> admin.send(op+" "+who);
            case "kick" -> admin.send("kick "+who+suffix);
            case "ban","ban-ip","mute" -> {
                if(op.equals("mute")&&!hammer)throw new IOException("未检测到 BanHammer");
                int minutes=ServerAdmin.number(args.getOrDefault("minutes","0"),0,5256000);
                String arg=who;
                if(op.equals("ban-ip")&&!hammer){
                    arg=get(n,"ip");
                    if(!arg.matches("[a-fA-F0-9.:]+"))throw new IOException("无可用 IP");
                }
                String command=hammer && minutes>0?"temp"+op+" "+arg+" "+minutes+"m":op+" "+arg;
                admin.send(command+suffix);
                put(n,op+"Target",arg);
                put(n,"until."+op,Long.toString(minutes==0||hammer?0:System.currentTimeMillis()+minutes*60000L));
            }
            case "unban","unban-ip","unmute" -> {
                if(op.equals("unmute")&&!hammer)throw new IOException("未检测到 BanHammer");
                String kind=op.substring(2);
                String arg=kind.equals("ban-ip")&&!hammer?get(n,"ban-ipTarget"):who;
                if(arg.isEmpty())arg=get(n,"ip");
                if(arg.isEmpty())throw new IOException("无可用 IP");
                admin.send(undo(kind,hammer)+" "+arg);
                history.remove("until."+kind+"."+n);dirty=true;
            }
            default -> throw new IOException("无效操作");
        }
        flush();
    }
    String listFile(){return data.bedrock()?"allowlist.json":"whitelist.json";}
    synchronized List<List<String>> allowed()throws IOException{
        var out=new ArrayList<List<String>>();
        for(var e:array(listFile()))out.add(List.of(field(e,"name"),field(e,data.bedrock()?"xuid":"uuid")));
        return out;
    }
    void whitelist(String op,String input)throws IOException{
        String command=data.bedrock()?"allowlist ":"whitelist ";
        if(op.equals("allowSwitch")){
            if(!Set.of("true","false").contains(input))throw new IOException("无效开关");
            data.writeConfig(Map.of(data.bedrock()?"allow-list":"white-list",input));
            if(admin.running()&&!data.bedrock())admin.send(command+(Boolean.parseBoolean(input)?"on":"off"));
            return;
        }
        String name=input.strip(),id="";
        if(name.isBlank())throw new IOException("请输入玩家名称或 UUID");
        if(name.matches("[0-9a-fA-F]{32}"))name=name.replaceFirst("(.{8})(.{4})(.{4})(.{4})(.{12})","$1-$2-$3-$4-$5");
        var list=array(listFile());
        var sources=new JsonArray();sources.addAll(list);sources.addAll(array("usercache.json"));
        for(var e:sources)if(field(e,"name").equalsIgnoreCase(name)||field(e,"uuid").equalsIgnoreCase(name)){
            name=field(e,"name");id=field(e,"uuid");break;
        }
        for(String key:history.stringPropertyNames())if(key.startsWith("uuid.")&&history.getProperty(key).equalsIgnoreCase(name)){
            id=name;name=key.substring(5);break;
        }
        if(!data.bedrock() && name.matches("[\\da-fA-F]{8}-(?:[\\da-fA-F]{4}-){3}[\\da-fA-F]{12}")){
            var profile=lookup(name);
            name=profile.get("name").getAsString();id=uuid(profile);
        }
        if(!valid(name))throw new IOException("请输入用户名或有效的玩家 UUID");
        if(admin.running()){admin.send(command+(op.equals("allowAdd")?"add ":"remove ")+target(name));return;}
        for(int i=list.size()-1;i>=0;i--)if(field(list.get(i),"name").equalsIgnoreCase(name))list.remove(i);
        if(op.equals("allowAdd")){
            var entry=new JsonObject();entry.addProperty("name",name);
            if(!data.bedrock()){
                if(id.isBlank())id=get(name,"uuid");
                if(id.isBlank()&&"false".equalsIgnoreCase(data.configValues().getProperty("online-mode")))
                    id=UUID.nameUUIDFromBytes(("OfflinePlayer:"+name).getBytes(StandardCharsets.UTF_8)).toString();
                if(id.isBlank())id=uuid(lookup(name));
                entry.addProperty("uuid",UUID.fromString(id).toString());
            }else entry.addProperty("ignoresPlayerLimit",false);
            list.add(entry);
        }
        ServerData.replace(ServerBackups.safe(root,listFile()),JSON.toJson(list).getBytes(StandardCharsets.UTF_8));
    }

    private static String uuid(JsonObject obj){
        return obj.get("id").getAsString().replaceFirst("(.{8})(.{4})(.{4})(.{4})(.{12})","$1-$2-$3-$4-$5");
    }
    private static JsonObject lookup(String key)throws IOException{
        boolean byName=key.matches(NAME);
        String url=byName?"https://api.minecraftservices.com/minecraft/profile/lookup/name/"+key:
                "https://sessionserver.mojang.com/session/minecraft/profile/"+key.replace("-","");
        try(var client=java.net.http.HttpClient.newBuilder().connectTimeout(java.time.Duration.ofSeconds(4)).build()){
            var request=java.net.http.HttpRequest.newBuilder(java.net.URI.create(url)).timeout(java.time.Duration.ofSeconds(7)).build();
            var response=client.send(request,java.net.http.HttpResponse.BodyHandlers.ofString());
            if(response.statusCode()!=200)throw new IOException("无法查询该正版玩家，请检查用户名、UUID 或网络连接");
            var obj=JsonParser.parseString(response.body()).getAsJsonObject();
            if(!field(obj,"name").matches(NAME)||!field(obj,"id").matches("[a-fA-F0-9]{32}")||
                    !key.equalsIgnoreCase(byName?field(obj,"name"):uuid(obj)))throw new IOException("玩家档案不匹配");
            return obj;
        }catch(InterruptedException e){Thread.currentThread().interrupt();throw new InterruptedIOException();}
        catch(RuntimeException e){throw new IOException("官方玩家档案格式异常",e);}
    }
}
