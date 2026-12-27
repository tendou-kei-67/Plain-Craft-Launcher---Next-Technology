package io.pclnt.ui;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import static java.nio.charset.StandardCharsets.UTF_8;

/** A count followed by (UTF-8 path length, path, byte count, bytes), all integers big-endian. */
final class ServerWebUpload implements AutoCloseable {
    private final Path stage;
    private ServerWebUpload() throws IOException{stage=Files.createTempDirectory("pcl-web-");}
    static ServerWebUpload receive(InputStream body)throws IOException{
        var upload=new ServerWebUpload();
        try{upload.read(new DataInputStream(new BufferedInputStream(body)));return upload;}
        catch(IOException|RuntimeException failure){upload.close();throw failure;}
    }
    List<Path> files()throws IOException{
        try(var entries=Files.list(stage)){return entries.sorted().toList();}
    }
    private void read(DataInputStream in)throws IOException{
        int count=in.readInt();
        if(count<1||count>100000)throw new IOException("一次请选择 1 至 100000 个文件");
        long left=Math.min(2L<<30,Files.getFileStore(stage).getUsableSpace()-64*1024*1024);
        byte[] buffer=new byte[65536];
        for(int i=0;i<count;i++){
            int size=in.readInt();
            if(size<1||size>2048)throw new IOException("文件名长度无效");
            var path=new String(in.readNBytes(size),UTF_8);
            long bytes=in.readLong();
            if(bytes<0||bytes>left)throw new IOException("文件超过 2 GiB 或临时磁盘空间不足");
            left-=bytes;
            String[] parts=path.split("/",-1);
            if(parts.length>48)throw new IOException("文件夹嵌套过深");
            for(var name:parts){
                if(name.isBlank()||name.endsWith(".")||name.endsWith(" ")||name.matches(".*[\\p{Cntrl}<>:\"\\\\|?*].*")
                        ||name.matches("(?i)(con|prn|aux|nul|com[1-9]|lpt[1-9])(\\..*)?"))throw new IOException("无效的文件名");
            }
            var dest=ServerBackups.safe(stage,path);
            Files.createDirectories(dest.getParent());
            try(var out=Files.newOutputStream(dest,StandardOpenOption.CREATE_NEW)){
                while(bytes>0){
                    int n=in.read(buffer,0,(int)Math.min(buffer.length,bytes));
                    if(n<0)throw new EOFException("上传未完成");
                    out.write(buffer,0,n);bytes-=n;
                }
            }
        }
        if(in.read()!=-1)throw new IOException("文件长度不匹配");
    }
    public void close()throws IOException{
        try(var paths=Files.walk(stage)){
            for(Path p:paths.sorted(Comparator.reverseOrder()).toList())Files.deleteIfExists(p);
        }
    }
}
