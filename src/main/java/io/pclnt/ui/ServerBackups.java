package io.pclnt.ui;

import com.google.gson.Gson;
import java.io.*;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.*;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.zip.*;

/** Each snapshot is independently restorable. Incrementals hard-link unchanged compressed blobs. */
final class ServerBackups {
    private static final Gson JSON = new Gson();
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    record Blob(String hash,long size) {}
    record Snapshot(String owner,long time,boolean incremental,Map<String,Blob> files,List<String> directories) {}
    record Entry(String id,String time,String type,int count,long bytes) {}
    private final ServerData data;
    private final Path source;
    private final String owner;
    ServerBackups(ServerData data) {
        this.data=data;
        source=data.server.directory().toAbsolutePath().normalize();
        owner=data.root.getFileName().toString();
    }
    Path location() {
        return Path.of(data.options.getProperty("destination",data.root.resolve("backups").toAbsolutePath().toString()));
    }
    static Path safe(Path root,String relative) throws IOException {
        Path path=root.resolve(relative).normalize();
        if (relative.isBlank() || Path.of(relative).isAbsolute() || !path.startsWith(root) || path.equals(root)
                || relative.contains(":") || Files.isSymbolicLink(root)) throw new IOException("路径不可用");
        for(Path p=path; !p.equals(root); p=p.getParent())
            if(Files.isSymbolicLink(p) || Files.exists(p) && !p.toRealPath().startsWith(root.toRealPath()))
                throw new IOException("不支持链接目录");
        return path;
    }
    static void recycle(Path path) throws IOException {
        if (!java.awt.Desktop.isDesktopSupported() ||
                !java.awt.Desktop.getDesktop().isSupported(java.awt.Desktop.Action.MOVE_TO_TRASH) ||
                !java.awt.Desktop.getDesktop().moveToTrash(path.toFile()))
            throw new IOException("系统无法移入回收站，已保留原文件");
    }
    Path validate(Path dest) throws IOException {
        dest=dest.toAbsolutePath().normalize();
        Path p=dest;
        while (p!=null && !Files.exists(p)) p=p.getParent();
        if(p==null || !Files.isDirectory(p) || Files.isSymbolicLink(dest) || !Files.isDirectory(source)
                || dest.startsWith(source) || p.toRealPath().resolve(p.relativize(dest)).startsWith(source.toRealPath()))
            throw new IOException("备份位置必须在服务器目录之外");
        return dest;
    }
    String option(String k,String fallback) {return data.options.getProperty(k,fallback);}
    long next(long after) {return next(after,LocalTime.parse(option("time","03:00")),data.option("repeat",1440,1,525600));}
    private static long next(long after,LocalTime time,int minutes) {
        var zone=ZoneId.systemDefault();
        var now=Instant.ofEpochMilli(after).atZone(zone);
        var start=now.toLocalDate().atTime(time).atZone(zone);
        if(start.isAfter(now))return start.toInstant().toEpochMilli();
        if(minutes==1440)return start.plusDays(1).toInstant().toEpochMilli();
        return start.plusMinutes((Duration.between(start,now).toMinutes()/minutes+1)*minutes).toInstant().toEpochMilli();
    }
    void configure(Map<String,String> args,boolean web) throws IOException {
        String name=args.getOrDefault("pattern","").strip();
        if(!ServerData.validName(name.replace("{time}","0")))throw new IOException("备份名不能包含文件名禁用字符");
        try { LocalTime.parse(args.get("time"),DateTimeFormatter.ofPattern("HH:mm").withResolverStyle(java.time.format.ResolverStyle.STRICT)); }
        catch(Exception e){throw new IOException("时间格式应为 HH:mm");}
        int repeat=ServerAdmin.number(args.get("repeat"),1,525600);
        Path dest=Path.of(args.getOrDefault("destination","")).normalize();
        if(!dest.isAbsolute())throw new IOException("请选择绝对路径");
        // Remote users may select a subdirectory, but cannot write to arbitrary paths on the host.
        Path base=web?Path.of(option("backupBase",location().toString())):dest;
        if(web && !dest.equals(base)) {
            if(!dest.startsWith(base))throw new IOException("网页端只能使用主机指定的备份目录及其子目录");
            safe(base,base.relativize(dest).toString());
        }
        var changes=new HashMap<String,String>();
        changes.put("destination",validate(dest).toString());
        changes.put("backupBase",base.toString());
        changes.put("time",args.get("time"));
        changes.put("repeat",Integer.toString(repeat));
        changes.put("pattern",name);
        for(String k:List.of("auto","incremental","notifyStart","notifyEnd"))changes.put(k,Boolean.toString("true".equals(args.get(k))));
        changes.put("next",Long.toString(next(System.currentTimeMillis(),LocalTime.parse(args.get("time")),repeat)));
        data.save(changes);
    }
    private Snapshot read(String id) throws IOException {
        if(!id.endsWith(".pclbackup") || !Path.of(id).getFileName().toString().equals(id))throw new IOException("无效备份");
        Path folder=safe(validate(location()),id);
        try(var reader=Files.newBufferedReader(safe(folder,"snapshot.json"))){
            Snapshot s=JSON.fromJson(reader,Snapshot.class);
            if(s==null || !owner.equals(s.owner) || s.files==null || s.directories==null)throw new IOException("备份不属于此服务器");
            return s;
        }
    }
    List<Entry> list() throws IOException {
        if(!Files.isDirectory(location()))return List.of();
        List<Entry> result=new ArrayList<>();
        try(var dirs=Files.newDirectoryStream(validate(location()),"*.pclbackup")){
            for(Path dir:dirs)try {
                var id=dir.getFileName().toString();
                var s=read(id);
                result.add(new Entry(id,DATE.format(Instant.ofEpochMilli(s.time).atZone(ZoneId.systemDefault())),
                        s.incremental?"增量":"全量",s.files.size(),s.files.values().stream().mapToLong(Blob::size).sum()));
            } catch(IOException|RuntimeException ignored) { /* incomplete or another instance */ }
        }
        result.sort(Comparator.comparing(Entry::time).reversed());
        return result;
    }
    void remove(String id)throws IOException {
        read(id);
        recycle(safe(location(),id));
    }
    private static MessageDigest digest() {
        try { return MessageDigest.getInstance("SHA-256"); } catch(NoSuchAlgorithmException e){throw new IllegalStateException(e);}
    }
    private static Blob copy(Path file,OutputStream dest,long limit) throws IOException {
        try(var stream=new DigestInputStream(Files.newInputStream(file,LinkOption.NOFOLLOW_LINKS),digest())) {
            long written=0;
            byte[] buffer=new byte[65536];
            while(written<limit) {
                int n=stream.read(buffer,0,(int)Math.min(buffer.length,limit-written));
                if(n<0)throw new IOException("备份时文件发生变化："+file.getFileName());
                dest.write(buffer,0,n);
                written+=n;
            }
            return new Blob(HexFormat.of().formatHex(stream.getMessageDigest().digest()),written);
        }
    }
    String create() throws IOException {
        Path dest=Files.createDirectories(validate(location()));
        boolean incremental=Boolean.parseBoolean(option("incremental","false"));
        var prior=incremental?list():List.<Entry>of();
        Path previous=prior.isEmpty()?null:safe(dest,prior.getFirst().id());
        var now=LocalDateTime.now();
        String stamp=now.format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"));
        String name=option("pattern","Server-{time}");
        if(!name.contains("{time}"))name+="-{time}";
        name=name.replace("{time}",stamp)+"-"+UUID.randomUUID().toString().substring(0,6)+".pclbackup";
        Path out=safe(dest,name);
        var dirs=new ArrayList<String>();
        var files=new LinkedHashMap<String,Blob>();
        if(Files.isSymbolicLink(source))throw new IOException("无法备份链接目录");
        Files.createDirectory(out);
        try {
            Files.walkFileTree(source,new SimpleFileVisitor<>() {
                @Override public FileVisitResult preVisitDirectory(Path p,BasicFileAttributes a)throws IOException{
                    if(!p.equals(source)){
                        if(!p.toRealPath().startsWith(source.toRealPath()))throw new IOException("不支持链接目录");
                        dirs.add(source.relativize(p).toString());
                    }
                    return FileVisitResult.CONTINUE;
                }
                @Override public FileVisitResult visitFile(Path p,BasicFileAttributes a)throws IOException {
                    if(!a.isRegularFile())throw new IOException("不支持链接或特殊文件："+p.getFileName());
                    if(p.getFileName().toString().equals("session.lock"))return FileVisitResult.CONTINUE;
                    if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
                    Blob item=previous==null?null:copy(p,OutputStream.nullOutputStream(),a.size());
                    if(item!=null && Files.isRegularFile(previous.resolve(item.hash),LinkOption.NOFOLLOW_LINKS)){
                        Path blob=out.resolve(item.hash);
                        if(!Files.exists(blob))try {Files.createLink(blob,previous.resolve(item.hash));}
                        catch(IOException|UnsupportedOperationException e){Files.copy(previous.resolve(item.hash),blob);}
                    }else{
                        Path tmp=out.resolve("writing");
                        try(var stream=new GZIPOutputStream(Files.newOutputStream(tmp,StandardOpenOption.CREATE_NEW))) {
                            item=copy(p,stream,a.size());
                        }
                        Path blob=out.resolve(item.hash);
                        if(Files.exists(blob))Files.delete(tmp);else Files.move(tmp,blob);
                    }
                    files.put(source.relativize(p).toString(),item);
                    return FileVisitResult.CONTINUE;
                }
            });
            var snapshot=new Snapshot(owner,System.currentTimeMillis(),previous!=null,files,dirs);
            ServerData.replace(out.resolve("snapshot.json"),JSON.toJson(snapshot).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return name;
        } catch(IOException|RuntimeException e){clearTemporary(out);throw e;}
    }
    private static void clearTemporary(Path dir)throws IOException {
        try(var paths=Files.walk(dir)){for(Path f:paths.sorted(Comparator.reverseOrder()).toList())Files.deleteIfExists(f);}
    }
    Path restore(String id)throws IOException {
        Snapshot s=read(id);
        Path from=safe(location(),id);
        if(source.getParent()==null || Files.isSymbolicLink(source) || data.root.toAbsolutePath().startsWith(source)
                || s.files.isEmpty())throw new IOException("服务器位置或备份内容不支持还原");
        Path stage=Files.createTempDirectory(source.getParent(),".pcl-restore-");
        Path old=source.resolveSibling(source.getFileName()+".before-"+UUID.randomUUID());
        try {
            for(String dir:s.directories)Files.createDirectories(safe(stage,dir));
            for(var entry:s.files.entrySet()){
                var b=entry.getValue();
                if(!b.hash.matches("[a-f0-9]{64}")||b.size<0)throw new IOException("无效备份索引");
                Path target=safe(stage,entry.getKey());
                try(var in=new GZIPInputStream(Files.newInputStream(safe(from,b.hash)));
                    var out=new DigestOutputStream(Files.newOutputStream(target,StandardOpenOption.CREATE_NEW),digest())){
                    byte[] buf=new byte[65536];
                    long size=0;
                    for(int n;(n=in.read(buf))!=-1;){
                        if((size+=n)>b.size)throw new IOException("文件大小异常");
                        out.write(buf,0,n);
                    }
                    if(size!=b.size || !HexFormat.of().formatHex(out.getMessageDigest().digest()).equals(b.hash))
                        throw new IOException("备份校验失败，已保留原服务器");
                }
                if(Files.isExecutable(source.resolve(entry.getKey())))target.toFile().setExecutable(true,true);
            }
            Files.move(source,old);
            try { Files.move(stage,source); }
            catch(IOException e){Files.move(old,source);throw e;}
            return old;
        } finally {if(Files.exists(stage))clearTemporary(stage);}
    }
}
