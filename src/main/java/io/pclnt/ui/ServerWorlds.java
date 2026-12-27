package io.pclnt.ui;

import io.pclnt.minecraft.CommunityResources.Kind;
import io.pclnt.minecraft.WorldArchiveInstaller;
import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;
import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.scene.control.*;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.input.Clipboard;
import javafx.scene.input.TransferMode;
import javafx.scene.layout.*;
import javafx.stage.DirectoryChooser;
import javafx.stage.FileChooser;
import static io.pclnt.ui.VanillaDownloadPage.button;
import static io.pclnt.ui.TaskMonitor.iconButton;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

final class ServerWorlds {
    private static final DateTimeFormatter DATE=DateTimeFormatter.ofPattern("yyyy/M/d").withZone(ZoneId.systemDefault());
    record World(ServerAdmin.Resource item, Path folder, BasicFileAttributes attributes, Image image) {
        String subtitle(){
            return (item.current()?"当前存档  ·  ":"")+"创建时间："+DATE.format(attributes.creationTime().toInstant())
                    +"，最后修改时间："+DATE.format(attributes.lastModifiedTime().toInstant());
        }
    }
    record Snapshot(List<World> worlds,boolean legacyPacks){}

    static Snapshot scan(ServerData data,List<ServerAdmin.Resource> resources)throws IOException{
        var result=new ArrayList<World>();
        for(var item:resources){
            if(!item.group().equals("存档"))continue;
            try{
                Path path=ServerBackups.safe(data.server.directory(),item.id());
                var attr=Files.readAttributes(path,BasicFileAttributes.class,NOFOLLOW_LINKS);
                result.add(new World(item,path,attr,ServerIcons.image(ServerIcons.world(data,path),32)));
            }catch(NoSuchFileException ignored){}
        }
        return new Snapshot(List.copyOf(result),Files.isDirectory(data.server.directory().resolve("datapacks"),NOFOLLOW_LINKS));
    }

    private final ServerLibraries ui;
    private final Snapshot snapshot;
    private final Runnable reload;
    private final VBox rows=new VBox(3);
    private final MenuButton sort=new MenuButton();
    private Comparator<World> order=Comparator.comparing(w->w.item().name(),String.CASE_INSENSITIVE_ORDER);
    private final PclCard card;
    private boolean importing;
    private Thread watcher;

    ServerWorlds(ServerLibraries ui,Snapshot snapshot,Runnable reload){
        this.ui=ui;this.snapshot=snapshot;this.reload=reload;
        var tools=new FlowPane(10,7);
        var install=button("导入存档",this::choose);
        install.getStyleClass().add("accent-button");
        tools.getChildren().addAll(install,button("粘贴剪贴板文件",()->importFiles(Clipboard.getSystemClipboard().getFiles())),
                button("打开存档文件夹",()->{
                    try{ui.open(Files.createDirectories(ui.admin.data.worldFolder()));}
                    catch(IOException e){error(e);}
                }));
        if(!ui.admin.data.bedrock())tools.getChildren().add(button("下载新资源",()->ui.browse(Kind.WORLD,null,null)));
        card=PclCard.fixed("存档",tools,rows);
        card.getStyleClass().addAll("sd-card","sd-worlds");
        sort.getStyleClass().add("instance-resource-sort");
        PclButtonSkin.animateStandalone(sort);
        PclArtwork.setIcon(sort,"lucide/arrow-up-down",14);
        sort.setText("排序：文件名");
        option("文件名",order);
        option("创建时间",Comparator.comparing((World w)->w.attributes().creationTime()).reversed().thenComparing(order));
        option("修改时间",Comparator.comparing((World w)->w.attributes().lastModifiedTime()).reversed().thenComparing(order));
        var header=new HBox(6,sort,iconButton("刷新存档","lucide/refresh-cw",15,reload));
        header.setAlignment(Pos.CENTER_RIGHT);
        card.setHeaderContent(header);
        ui.search.textProperty().addListener(o->render());
        card.setOnDragOver(event->{
            if(!importing&&event.getDragboard().hasFiles())event.acceptTransferModes(TransferMode.COPY);
            event.consume();
        });
        card.setOnDragDropped(event->{
            var files=event.getDragboard().getFiles();
            event.setDropCompleted(!files.isEmpty()&&!importing);
            if(!files.isEmpty())importFiles(files);
            event.consume();
        });
        observeWorlds();
        render();
    }

    private void observeWorlds(){
        var known=snapshot.worlds().stream().map(World::folder).collect(java.util.stream.Collectors.toSet());
        var delay=new javafx.animation.PauseTransition(javafx.util.Duration.millis(350));
        var directory=ui.admin.data.server.directory();
        Path saves=ui.admin.data.bedrock()?directory.resolve("worlds"):directory;
        delay.setOnFinished(event->{
            if(importing||watcher==null)return;
            var current=watcher;
            Thread.startVirtualThread(()->{
                try{
                    Set<Path> found=Set.of();
                    if(Files.isDirectory(saves,NOFOLLOW_LINKS))try(var paths=Files.list(saves)){
                        found=paths.filter(p->!p.getFileName().toString().startsWith(".")&&Files.isDirectory(p,NOFOLLOW_LINKS)
                                &&Files.isRegularFile(p.resolve("level.dat"),NOFOLLOW_LINKS)).collect(java.util.stream.Collectors.toSet());
                    }
                    if(!found.equals(known))Platform.runLater(()->{if(watcher==current&&!importing)reload.run();});
                }catch(IOException ignored){ /* The manual refresh button remains available. */ }
            });
        });
        card.sceneProperty().addListener((o,old,scene)->{
            delay.stop();
            if(watcher!=null)watcher.interrupt();
            watcher=null;
            if(scene!=null)watcher=Thread.startVirtualThread(()->InstanceSavesPage.watchDirectory(saves,()->{
                var current=Thread.currentThread();
                Platform.runLater(()->{if(watcher==current)delay.playFromStart();});
            }));
        });
    }

    PclCard card(){return card;}

    private void option(String text,Comparator<World> comparator){
        var item=new MenuItem(text);
        item.setOnAction(e->{order=comparator;sort.setText("排序："+text);render();});
        sort.getItems().add(item);
    }

    private void render(){
        var term=ui.search.getText().strip().toLowerCase(Locale.ROOT);
        var visible=snapshot.worlds().stream().filter(w->w.item().name().toLowerCase(Locale.ROOT).contains(term)).sorted(order).toList();
        card.setHeading("存档 ("+visible.size()+")");
        rows.getChildren().setAll(visible.stream().map(this::row).toList());
        if(visible.isEmpty())rows.getChildren().add(LauncherController.label(snapshot.worlds().isEmpty()?"暂无存档文件":"没有匹配的存档","card-text"));
    }

    private HBox row(World world){
        var item=world.item();
        var activate=iconButton("切换存档","lucide/play",16,()->{
            if(PclDialogs.confirm(ui.owner,"切换服务器存档","将服务器使用的存档改为「"+item.name()+"」？下次启动服务器时生效。"))
                ui.run.accept(Map.of("op","activate","target",item.id()));
        });
        activate.setDisable(item.current());
        var remove=iconButton("删除","lucide/trash-2",16,()->{
            if(PclDialogs.confirm(ui.owner,"移到回收站？",item.name(),true))
                ui.run.accept(Map.of("op","trash","target",item.id()));
        });
        remove.setDisable(item.current());
        var actions=new HBox(2,iconButton("打开文件位置","lucide/folder-open",16,()->ui.open(world.folder())),remove,
                iconButton("复制存档","lucide/copy",16,()->InstanceSavesPage.copyFolder(world.folder(),ui.notifications)),
                iconButton("详情","lucide/info",16,()->ui.details(world)),
                iconButton("重命名","lucide/pencil",16,()->ui.rename(item.id(),item.name())),activate);
        var icon=new ImageView(world.image());icon.setFitWidth(32);icon.setFitHeight(32);
        return InstanceSavesPage.saveRow(icon,item.name(),world.subtitle(),()->ui.details(world),actions);
    }

    private void choose(){
        var folder=new ButtonType("存档文件夹");
        var zip=new ButtonType("压缩包");
        var choice=PclDialogs.waitForMessage(ui.owner,"导入存档","导入会复制存档，已有的同名存档会保留。",false,folder,zip,ButtonType.CANCEL);
        var window=ui.owner.getScene().getWindow();
        if(choice==folder){
            var picker=new DirectoryChooser();picker.setTitle("选择包含 level.dat 的存档文件夹");
            var source=picker.showDialog(window);
            if(source!=null)importFiles(List.of(source));
        }else if(choice==zip){
            var picker=new FileChooser();picker.setTitle("选择存档压缩包");
            picker.getExtensionFilters().add(new FileChooser.ExtensionFilter("存档文件",ui.admin.data.bedrock()?List.of("*.zip","*.mcworld"):List.of("*.zip")));
            var files=picker.showOpenMultipleDialog(window);
            if(files!=null)importFiles(files);
        }
    }

    private void importFiles(List<java.io.File> files){
        if(importing)return;
        if(files==null||files.isEmpty()){ui.notifications.post("剪贴板中没有存档文件",Notifications.Kind.INFO);return;}
        var sources=files.stream().map(java.io.File::toPath).toList();
        importing=true;
        card.setDisable(true);
        Thread.startVirtualThread(()->{
            try{
                var failures=new ArrayList<String>();
                int count=ui.admin.writeResources(()->{
                    int added=0;
                    var data=ui.admin.data;
                    var dest=Files.createDirectories(data.worldFolder());
                    for(var source:sources){
                        try{added+=WorldArchiveInstaller.importLocal(source,dest,data.bedrock()).size();}
                        catch(IOException ex){failures.add(source.getFileName()+"："+ex.getMessage());}
                    }
                    return added;
                });
                Platform.runLater(()->{
                    if(failures.isEmpty())ui.notifications.post("已导入 "+count+" 个存档",Notifications.Kind.SUCCESS);
                    else PclDialogs.message(ui.owner,"已导入 "+count+" 个存档",String.join("\n",failures),true);
                });
            }catch(Exception e){Platform.runLater(()->error(e));}
            finally{Platform.runLater(()->{importing=false;card.setDisable(false);reload.run();});}
        });
    }

    private void error(Exception e){ui.notifications.post(VanillaDownloadPage.message(e),Notifications.Kind.ERROR);}
}
