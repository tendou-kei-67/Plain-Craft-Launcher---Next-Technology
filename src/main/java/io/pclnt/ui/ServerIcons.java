package io.pclnt.ui;

import io.pclnt.minecraft.LocalServers.Server;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.*;
import java.nio.file.*;
import java.util.Map;
import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;
import javax.imageio.ImageIO;

final class ServerIcons {
    private ServerIcons() {}

    static byte[] world(ServerData data, Path folder) throws IOException {
        byte[] bytes=Server.readIcon(folder.resolve("icon.png"));
        if(bytes==null && data.bedrock())bytes=Server.readIcon(folder.resolve("world_icon.png"));
        return bytes==null ? data.server.iconPng() : bytes;
    }

    static byte[] display(ServerData data) throws IOException {
        return switch(data.options.getProperty("icon","server")) {
            case "A","B" -> Server.duke("reference-icons/Duke-"+data.options.getProperty("icon")+".png");
            case "world" -> {
                try { yield world(data,data.world()); }
                catch(IOException | IllegalArgumentException invalid){yield data.server.iconPng();}
            }
            case "custom" -> {
                byte[] bytes=Server.readIcon(data.root.resolve("display.png"));
                yield bytes==null ? data.server.iconPng() : bytes;
            }
            default -> data.server.iconPng();
        };
    }

    static Image image(byte[] bytes, int size) {
        return new Image(new ByteArrayInputStream(bytes),size,size,true,true);
    }

    static void refresh(ServerData data,ImageView view) {
        var ticket=new Object();
        view.getProperties().put(ServerIcons.class,ticket);
        Thread.startVirtualThread(()->{
            try {
                var icon=image(display(data),50);
                Platform.runLater(()->{
                    if(view.getProperties().get(ServerIcons.class)==ticket)view.setImage(icon);
                });
            } catch(IOException e){ServerData.log(e);}
        });
    }

    static byte[] convert(Path file,int size)throws IOException {
        if(!Files.isRegularFile(file)||Files.size(file)>32*1024*1024)throw new IOException("请选择 32 MiB 以内的图片");
        try(var stream=ImageIO.createImageInputStream(file.toFile())){
            if(stream==null)throw new IOException("无法打开图片");
            var formats=ImageIO.getImageReaders(stream);
            if(!formats.hasNext())throw new IOException("无法识别这张图片");
            var reader=formats.next();
            try{
                reader.setInput(stream);
                int index=0;
                if(reader.getFormatName().equalsIgnoreCase("ico")){
                    int count=reader.getNumImages(true);
                    for(int i=1;i<count;i++){
                        int old=reader.getWidth(index), candidate=reader.getWidth(i);
                        if(old<size ? candidate>old : candidate>=size && candidate<old)index=i;
                    }
                }
                int w=reader.getWidth(index),h=reader.getHeight(index);
                if(w<1||h<1||(long)w*h>32_000_000)throw new IOException("图片尺寸过大");
                var params=reader.getDefaultReadParam();
                int step=Math.max(1,Math.max(w,h)/512);
                params.setSourceSubsampling(step,step,0,0);
                var source=reader.read(index,params);
                var output=new BufferedImage(size,size,BufferedImage.TYPE_INT_ARGB);
                var g=output.createGraphics();
                try{
                    g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,RenderingHints.VALUE_INTERPOLATION_BICUBIC);
                    double ratio=(double)size/Math.max(w,h);
                    int dw=Math.max(1,(int)Math.round(w*ratio)),dh=Math.max(1,(int)Math.round(h*ratio));
                    g.drawImage(source,(size-dw)/2,(size-dh)/2,dw,dh,null);
                }finally{g.dispose();}
                var bytes=new ByteArrayOutputStream();
                ImageIO.write(output,"png",bytes);
                return bytes.toByteArray();
            }finally{reader.dispose();}
        }
    }

    static void save(ServerData data,String key,Path custom)throws IOException {
        if(key.equals("custom") && custom!=null){
            byte[] png=convert(custom,128);
            Files.createDirectories(data.root);
            ServerData.replace(data.root.resolve("display.png"),png);
        }
        data.save(Map.of("icon",key));
        data.onConfig.run();
    }

    static void writeMultiplayer(ServerData data,byte[] png)throws IOException {
        if(!data.javaServer())throw new IOException("此服务端不支持 Java 版多人游戏图标");
        ServerData.replace(data.server.directory().resolve("server-icon.png"),png);
        data.onConfig.run();
    }

    static javafx.scene.layout.HBox multiplayerRow(ServerData data,Notifications notifications,
                                                   java.util.function.Consumer<byte[]> pending,
                                                   javafx.beans.property.BooleanProperty converting){
        var button=new Button("修改图标");
        button.getStyleClass().add("outline-button");
        UiMotion.installPress(button);
        var preview=new ImageView();
        preview.setFitWidth(30);
        preview.setFitHeight(30);
        preview.setSmooth(false);
        var row=new javafx.scene.layout.HBox(8,new Label("服务器在多人游戏列表中显示的图标："),button,preview);
        row.setAlignment(javafx.geometry.Pos.CENTER_LEFT);
        if(data!=null){
            button.setDisable(!data.javaServer());
            if(data.javaServer())Thread.startVirtualThread(()->{
                var current=Server.readIcon(data.server.directory().resolve("server-icon.png"));
                if(current!=null)Platform.runLater(()->{
                    if(preview.getImage()==null)preview.setImage(image(current,30));
                });
            });
        }
        button.setTooltip(new Tooltip("自动等比缩放为 64 × 64 PNG，保留透明区域。仅适用于 Java 版服务端。"));
        button.setOnAction(event->{
            var picker=new FileChooser();
            picker.setTitle("选择多人游戏列表图标");
            picker.getExtensionFilters().add(new FileChooser.ExtensionFilter("图片","*.png","*.jpg","*.jpeg",
                    "*.ico","*.icon","*.gif","*.bmp","*.webp"));
            var file=picker.showOpenDialog(row.getScene().getWindow());
            if(file==null)return;
            button.setDisable(true);
            if(converting!=null)converting.set(true);
            Thread.startVirtualThread(()->{
                try{
                    var png=convert(file.toPath(),64);
                    if(data!=null)writeMultiplayer(data,png);
                    Platform.runLater(()->{
                        preview.setImage(image(png,30));
                        if(data==null)pending.accept(png);
                        else notifications.post(data.state.get()==ServerData.State.OFF?"已修改多人游戏列表图标":
                                "已修改多人游戏列表图标，请重启服务器使更改生效",Notifications.Kind.SUCCESS);
                    });
                }catch(Exception failure){
                    Platform.runLater(()->notifications.post("图标保存失败："+VanillaDownloadPage.message(failure),Notifications.Kind.ERROR));
                }finally{Platform.runLater(()->{
                    if(converting!=null)converting.set(false);
                    button.setDisable(false);
                });}
            });
        });
        return row;
    }

    static void choose(Node owner, ServerData data, Notifications notifications) {
        var group=new ToggleGroup();
        var box=new VBox(10);
        String current=data.options.getProperty("icon","server");
        for(var option:new String[][]{{"A","默认图标 Duke-A"},{"B","默认图标 Duke-B"},
                {"server","多人游戏列表图标（server-icon.png）"},{"world","当前存档图标（跟随存档切换）"},
                {"custom","自定义图片…"}}) {
            var b=new RadioButton(option[1]);
            b.setToggleGroup(group);b.setUserData(option[0]);b.setSelected(current.equals(option[0]));
            if(option[0].length()==1)b.setGraphic(PclArtwork.image("reference-icons/Duke-"+option[0]+".png",28));
            box.getChildren().add(b);
        }
        box.getChildren().add(PclDialogs.caption("仅更改 PCL-NT 列表中的显示，不会覆盖服务器和存档的原图。"));
        if(PclDialogs.waitForForm(owner,"修改服务器显示图标",box,group.selectedToggleProperty().isNull(),null,
                ButtonType.OK,ButtonType.CANCEL)!=ButtonType.OK)return;
        String key=(String)group.getSelectedToggle().getUserData();
        Path path=null;
        if(key.equals("custom")){
            var picker=new FileChooser();picker.setTitle("选择服务器显示图标");
            picker.getExtensionFilters().add(new FileChooser.ExtensionFilter("图片","*.png","*.jpg","*.jpeg","*.gif","*.bmp"));
            var file=picker.showOpenDialog(owner.getScene().getWindow());
            if(file==null)return;
            path=file.toPath();
        }
        Path selected=path;
        Thread.startVirtualThread(()->{
            try{
                save(data,key,selected);
                Platform.runLater(()->notifications.post("已修改服务器显示图标",Notifications.Kind.SUCCESS));
            }catch(Exception e){
                Platform.runLater(()->notifications.post("图标保存失败："+VanillaDownloadPage.message(e),Notifications.Kind.ERROR));
            }
        });
    }
}
