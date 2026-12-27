package io.pclnt.minecraft;

import io.pclnt.minecraft.ServerCatalog.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.zip.*;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** Builds in a private sibling directory. No existing server files are replaced. */
public final class ServerInstaller {
    public record Plan(Core core, Path directory, Map<String,String> properties, Map<String,String> options, Path world) {
        public Plan {
            properties=Map.copyOf(properties);
            options=Map.copyOf(options);
        }
    }
    @FunctionalInterface public interface Registration { void register(Path root) throws IOException; }
    private final VanillaInstaller downloads;
    private final Map<String,String> steps=new LinkedHashMap<>();
    private static final boolean WINDOWS=com.sun.jna.Platform.isWindows();

    public ServerInstaller(VanillaInstaller downloads){this.downloads=downloads;}

    public static void checkDirectory(Path path) throws IOException {
        if(!path.isAbsolute() || path.getParent()==null)throw new IOException("请选择服务器的专用目录");
        if(Files.notExists(path,NOFOLLOW_LINKS))return;
        if(!Files.isDirectory(path,NOFOLLOW_LINKS))throw new IOException("服务器路径不是普通文件夹");
        try(var contents=Files.list(path)){
            if(contents.findAny().isPresent())throw new IOException("请选择一个空文件夹或尚未创建的新目录，避免覆盖已有文件");
        }
    }

    public void install(Plan plan,Registration registration) throws IOException,InterruptedException {
        install(plan,null,registration);
    }

    public void install(Plan plan,byte[] multiplayerIcon,Registration registration) throws IOException,InterruptedException {
        Core core=plan.core();
        boolean bedrock=core.kind()==Kind.BDS;
        var destination=plan.directory().normalize();
        String world=plan.properties().get("level-name");
        if(world==null || world.isBlank() || world.startsWith(".") || world.matches(".*[\\\\/:*?\"<>|].*")
                || world.matches("(?i)config|mods|plugins|libraries|logs|versions|cache|worlds|resourcepacks|.*\\.(jar|properties|txt)"))
            throw new IOException("请更换存档名称，不能与服务端文件冲突");
        String title=core.kind().title;
        steps.clear();
        steps.put("prepare","检查安装目录"+(core.installer()?"和 Java":""));
        steps.put("download","下载 "+title+(core.installer()?" 安装器":bedrock?" 压缩包":" 服务端核心"));
        steps.put("verify","检查 "+title+(bedrock?" 并解压服务端":" 文件"));
        if(core.installer())steps.put("loader","安装 "+title+" 和支持库");
        if(plan.world()!=null){
            steps.put("world","导入存档 "+world);
            steps.put("world-clean","清理缓存");
        }
        steps.put("settings","写入服务器配置");
        steps.put("publish","添加至本地服务器列表");
        steps.forEach((id,label)->TaskIo.stage(id,label,-1,1));
        step("prepare",0);
        checkDirectory(destination);
        Files.createDirectories(destination.getParent());
        Path runtime=null;
        if(core.installer()){
            String java=plan.options.getOrDefault("java","");
            runtime=java.isBlank()?LocalServerProcess.javaExecutable(core.version()):JavaInstallations.inspect(Path.of(java)).executable();
        }
        var temp=Files.createTempDirectory(destination.getParent(),".pcl-nt-install-");
        try {
            Path root=Files.createDirectory(temp.resolve("server"));
            step("prepare",1);
            step("download",0);
            var file=bedrock?temp.resolve("bedrock.zip"):core.installer()?temp.resolve("installer.jar"):
                    root.resolve((core.kind()==Kind.VANILLA?"server":core.kind().name().toLowerCase(Locale.ROOT))+"-"+VanillaInstaller.fileName(core.version())+".jar");
            TaskIo.downloadStep("download");
            try {
                if(core.installer())downloads.fetchVerified(core.url(),file);
                else {
                    String algorithm=switch(core.kind()){case PURPUR->"MD5";case VANILLA->"SHA-1";default->"SHA-256";};
                    if(!bedrock && core.kind()!=Kind.FABRIC && core.hash().isBlank())throw new IOException("服务端缺少校验信息");
                    downloads.fetch(new VanillaInstaller.Download(core.url(),file,core.hash(),core.size(),algorithm));
                }
            } finally {TaskIo.downloadStep(null);}
            step("download",1);
            step("verify",0);
            if(bedrock)unpack(file,root);
            else try(var jar=new java.util.jar.JarFile(file.toFile())){
                if(jar.getManifest()==null || jar.getManifest().getMainAttributes().getValue("Main-Class")==null)
                    throw new IOException("下载的文件不是可启动的服务端 JAR");
            }
            step("verify",1);
            if(core.installer()){
                step("loader",0);
                runInstaller(runtime,file,root,core);
                step("loader",1);
            }
            if(!bedrock){
                var installed=LocalServers.inspect(root);
                if(core.installer() && !Set.of("Forge","NeoForge").contains(installed.type()))
                    throw new IOException("安装器没有生成 "+title+" 服务端启动文件");
                LocalServers.javaEntry(installed,WINDOWS);
            }
            if(plan.world()!=null){
                step("world",0);
                Path incoming=Files.createDirectory(temp.resolve("incoming"));
                var saves=WorldArchiveInstaller.importLocal(plan.world(),incoming,bedrock);
                if(saves.size()!=1)throw new IOException("请选择只含一个世界的存档");
                Path folder=bedrock?Files.createDirectories(root.resolve("worlds")):root;
                Files.move(saves.getFirst(),folder.resolve(world));
                step("world",1);
            }
            step("settings",0);
            var config=root.resolve("server.properties");
            if(bedrock){
                var lines=Files.exists(config)?new ArrayList<>(Files.readAllLines(config)):new ArrayList<String>();
                lines.removeIf(line->plan.properties.containsKey(line.split("=",2)[0].strip()));
                plan.properties.forEach((k,v)->lines.add(k+"="+v));
                Files.write(config,lines);
            }else{
                var props=new Properties();
                if(Files.exists(config))try(var in=Files.newInputStream(config)){props.load(in);}
                props.putAll(plan.properties);
                try(var out=Files.newOutputStream(config)){props.store(out,"Minecraft server properties");}
                if(multiplayerIcon!=null)Files.write(root.resolve("server-icon.png"),multiplayerIcon,StandardOpenOption.CREATE_NEW);
                if("true".equals(plan.options.get("acceptedEula")))Files.writeString(root.resolve("eula.txt"),"eula=true\n");
            }
            step("settings",1);
            step("publish",0);
            checkDirectory(destination);
            // Preserve an existing empty folder's permissions and never move over an existing entry.
            if(Files.notExists(destination,NOFOLLOW_LINKS))Files.move(root,destination);
            else {
                var moved=new ArrayList<Path>();
                try(var children=Files.list(root)){
                    for(var child:children.toList())moved.add(Files.move(child,destination.resolve(child.getFileName())));
                }catch(IOException failure){
                    for(var path:moved)try{Files.move(path,root.resolve(path.getFileName()));}
                    catch(IOException rollback){failure.addSuppressed(rollback);}
                    throw failure;
                }
            }
            try{registration.register(destination.toRealPath());}
            catch(IOException error){throw new IOException("文件已安装至 "+destination+"，请手动导入："+error.getMessage(),error);}
            TaskIo.stage("publish",steps.get("publish"),1,1);
        } finally {
            try{cleanup(temp);}
            catch(IOException|UncheckedIOException error){
                System.getLogger(getClass().getName()).log(System.Logger.Level.WARNING,"无法清理安装暂存目录 "+temp,error);
            }
        }
    }

    private static void cleanup(Path temp)throws IOException{
        List<Path> owned;
        try(var files=Files.walk(temp)){
            owned=files.sorted(Comparator.reverseOrder()).toList();
        }
        // On Windows a file can still be pending deletion when removing its parent.
        boolean interrupted=Thread.interrupted();
        try {
            for(var path:owned){
                for(int attempt=0;;attempt++){
                    try{Files.deleteIfExists(path);break;}
                    catch(DirectoryNotEmptyException|AccessDeniedException busy){
                        if(attempt>=4)throw busy;
                        try{Thread.sleep(50L<<attempt);}
                        catch(InterruptedException e){interrupted=true;}
                    }
                }
            }
        } finally {
            if(interrupted)Thread.currentThread().interrupt();
        }
    }
    private void step(String id,int done)throws InterruptedException{
        if(Thread.interrupted())throw new InterruptedException();
        TaskIo.stage(id,steps.get(id),done,1);
    }

    private static void runInstaller(Path executable,Path installer,Path root,Core core)throws IOException,InterruptedException{
        var log=root.resolve("pcl-install.log");
        String option=core.kind()==Kind.FORGE || core.version().equals("1.20.1")?"--installServer":"--install-server";
        var child=new ProcessBuilder(executable.toString(),"-Djava.awt.headless=true","-jar",installer.toString(),option)
                .directory(root.toFile()).redirectErrorStream(true).redirectOutput(log.toFile()).start();
        try{
            if(!child.waitFor(30,TimeUnit.MINUTES))throw new IOException("安装器运行超时");
            if(child.exitValue()!=0){
                try(var input=new RandomAccessFile(log.toFile(),"r")){
                    input.seek(Math.max(0,input.length()-800));
                    byte[] tail=new byte[(int)(input.length()-input.getFilePointer())];
                    input.readFully(tail);
                    throw new IOException(core.kind().title+" 安装失败："+new String(tail,java.nio.charset.StandardCharsets.UTF_8).strip());
                }
            }
        }finally{
            if(child.isAlive()){
                child.descendants().forEach(ProcessHandle::destroyForcibly);
                child.destroyForcibly().waitFor();
            }
        }
    }
    static void unpack(Path file,Path root)throws IOException,InterruptedException{
        try(var zip=new ZipFile(file.toFile())){
            if(zip.size()>100000)throw new IOException("压缩包条目过多");
            long left=4L<<30;
            byte[] buf=new byte[65536];
            for(var entries=zip.entries();entries.hasMoreElements();){
                var entry=entries.nextElement();
                String name=entry.getName().replace('\\','/');
                var path=root.resolve(name).normalize();
                if(!path.startsWith(root)||name.contains(":")||name.startsWith("/")||Arrays.asList(name.split("/")).contains(".."))
                    throw new IOException("服务端压缩包路径无效");
                if(entry.isDirectory()){Files.createDirectories(path);continue;}
                Files.createDirectories(path.getParent());
                try(var in=zip.getInputStream(entry);var out=TaskIo.write(Files.newOutputStream(path,StandardOpenOption.CREATE_NEW))){
                    for(int n;(n=in.read(buf))!=-1;){
                        if(Thread.interrupted())throw new InterruptedException();
                        if((left-=n)<0)throw new IOException("解压大小超出限制");
                        out.write(buf,0,n);
                    }
                }
            }
        }
        var binary=root.resolve(WINDOWS?"bedrock_server.exe":"bedrock_server");
        if(!Files.isRegularFile(binary)||Files.size(binary)==0||!WINDOWS&&!binary.toFile().setExecutable(true,true))
            throw new IOException("未找到当前系统可用的基岩版服务端程序");
    }
}
