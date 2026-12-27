package io.pclnt.ui;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** Only expose the explicitly selected picture or direct children. Strip paths and image metadata. */
final class ServerBackgrounds {
    private volatile String selection="";
    void select(String path){selection=path;}

    private Map<String,Path> images(){
        var value=selection;
        var paths=new LinkedHashMap<String,Path>();
        if(value.isBlank())return paths;
        try{
            var root=Path.of(value);
            boolean folder=Files.isDirectory(root,NOFOLLOW_LINKS);
            try(var files=folder?Files.list(root):java.util.stream.Stream.of(root)){
                files.filter(p->Files.isRegularFile(p,NOFOLLOW_LINKS)
                        &&p.getFileName().toString().matches("(?i)[^.].*\\.(jpg|jpeg|png|bmp|gif)"))
                    .sorted().limit(256).forEach(p->paths.put(UUID.nameUUIDFromBytes(p.toString()
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString(),p));
            }
        }catch(IOException|UncheckedIOException|InvalidPathException ignored){}
        return paths;
    }
    Map<String,String> names(){
        var names=new LinkedHashMap<String,String>();
        images().forEach((id,p)->names.put(id,p.getFileName().toString()));
        return names;
    }
    synchronized byte[] jpeg(String id)throws IOException{
        var p=images().get(id);
        if(p==null || Files.size(p)>32L*1024*1024)return null;
        try(var stream=Files.newInputStream(p,NOFOLLOW_LINKS);
            var image=new javax.imageio.stream.MemoryCacheImageInputStream(stream)){
            var readers=ImageIO.getImageReaders(image);
            if(!readers.hasNext())return null;
            var reader=readers.next();
            try{
                reader.setInput(image,true,true);
                int w=reader.getWidth(0),h=reader.getHeight(0);
                if(w<1||h<1||(long)w*h>48_000_000)return null;
                var params=reader.getDefaultReadParam();
                int step=Math.max(1,(Math.max(w,h)+3839)/3840);
                params.setSourceSubsampling(step,step,0,0);
                BufferedImage src=reader.read(0,params);
                var rgb=new BufferedImage(src.getWidth(),src.getHeight(),BufferedImage.TYPE_INT_RGB);
                var g=rgb.createGraphics();
                try{g.drawImage(src,0,0,null);}finally{g.dispose();}
                var bytes=new ByteArrayOutputStream();
                ImageIO.write(rgb,"jpeg",bytes);
                return bytes.toByteArray();
            }finally{reader.dispose();}
        }
    }
}
