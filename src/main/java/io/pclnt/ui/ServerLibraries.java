package io.pclnt.ui;

import io.pclnt.minecraft.CommunityResources;
import io.pclnt.minecraft.CommunityResources.Kind;
import io.pclnt.minecraft.LocalMods;
import io.pclnt.minecraft.ModRelations;
import io.pclnt.minecraft.VanillaInstaller;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import javafx.application.HostServices;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.control.*;
import javafx.scene.layout.*;

/** Adapts the instance resource manager to a server directory and its active world. */
final class ServerLibraries {
    @FunctionalInterface interface Browser {
        void open(Kind kind,Path folder,CommunityResources.Project project);
    }
    record Services(HostServices links, TaskMonitor tasks, CommunityResources catalog, ResourceFavorites favorites,
                    BooleanSupplier checkMods, Browser browser) {
        static final Services OFFLINE=new Services(null,null,null,null,()->false,null);
    }

    final ServerAdmin admin;
    final Services services;
    final Parent owner;
    final ServerViewport viewport;
    final Notifications notifications;
    final TextField search;
    final Consumer<Map<String,String>> run;
    private final List<InstanceModsPage> cards=new ArrayList<>();
    private final Node main;
    private final Path root;

    ServerLibraries(ServerAdmin admin,Services services,Parent owner,ServerViewport viewport,
                    Notifications notifications,TextField search,Consumer<Map<String,String>> run){
        this.admin=admin;this.services=services;this.owner=owner;this.viewport=viewport;
        this.notifications=notifications;this.search=search;this.run=run;
        main=viewport.current();
        root=admin.data.server.directory();
    }

    boolean add(VBox body,String title,ServerWorlds.Snapshot snapshot){
        switch(title){
            case "模组" -> body.getChildren().add(library(title,Kind.MOD,root,search));
            case "资源包" -> body.getChildren().add(library(title,Kind.RESOURCEPACK,root,search));
            case "数据包" -> {
                var active=snapshot.worlds().stream().filter(w->w.item().current()).findFirst();
                active.ifPresent(w->body.getChildren().add(library("数据包 · "+w.item().name(),Kind.DATAPACK,w.folder(),search)));
                if(snapshot.legacyPacks())body.getChildren().add(library("数据包 · 服务器根目录",Kind.DATAPACK,root,search));
                if(active.isEmpty())body.getChildren().add(PclCard.fixed("数据包",LauncherController.label(
                        "请先启动服务器生成存档，或导入并切换到已有存档。","card-text")));
            }
            default -> {return false;}
        }
        return true;
    }

    static List<String> loaders(ServerData data){
        return switch(data.server.type()){
            case "Fabric","Forge","Quilt","NeoForge" -> List.of(data.server.type());
            case "Arclight","Mohist","Magma","CatServer" -> List.of("Forge");
            default -> List.of();
        };
    }

    private List<String> loaders(){return loaders(admin.data);}

    static ModRelations.Runtime runtime(ServerData data){
        var providers=new HashMap<String,String>();
        providers.put("minecraft",data.metrics.version);
        providers.put("java",data.options.getProperty("java","").isBlank()?Integer.toString(Runtime.version().feature()):"");
        for(String loader:loaders(data))switch(loader){
            case "Fabric" -> providers.put("fabricloader","");
            case "Quilt" -> {providers.put("quilt_loader","");providers.put("quilt","");providers.put("fabricloader","");}
            case "Forge" -> {providers.put("forge","");providers.put("mcp","");}
            case "NeoForge" -> providers.put("neoforge","");
        }
        return new ModRelations.Runtime(loaders(data),providers);
    }

    void browse(Kind kind,Path game,CommunityResources.Project project){
        try{
            if(services.browser()==null)throw new IOException("社区下载当前不可用");
            Path folder=kind==Kind.WORLD ? admin.data.worldFolder() : LocalMods.folder(game,kind,true);
            services.browser().open(kind,folder,project);
        }catch(IOException e){notifications.post(e.getMessage(),Notifications.Kind.ERROR);}
    }

    private PclCard library(String title, Kind kind, Path game,TextField query){
        var page=new InstanceModsPage(game,kind,owner,notifications,admin::busy,ignored->{},
                services.tasks(),services.catalog(),()->new VanillaInstaller.InstanceInfo(admin.data.metrics.version,
                admin.data.server.type(),loaders()),()->kind!=Kind.MOD||services.checkMods().getAsBoolean(),
                p->browse(kind,game,p),services.favorites(),()->0,()->runtime(admin.data));
        cards.add(page);
        return page.serverCard(title,admin,query,viewport,()->browse(kind,game,null),active->{
            for(var other:cards)if(other!=active)other.clearSelection();
        },path->rename(root.relativize(path).toString(),path.getFileName().toString()));
    }

    void rename(String id,String name){
        PclDialogs.input(owner,"重命名","请输入新名称，文件需保留原扩展名",name,ServerData::validName)
                .ifPresent(value->run.accept(Map.of("op","rename","target",id,"value",value)));
    }

    void details(ServerWorlds.World world){
        Path path=world.folder();
        if(admin.data.bedrock()){
            PclDialogs.message(owner,"存档详细信息",world.item().name()+"\n"+world.subtitle()+"\n"+path,false);
            return;
        }
        cards.forEach(InstanceModsPage::clearSelection);
        var details=new InstanceSaveInfoPage(path,services.links(),notifications,
                ()->admin.busy()||admin.data.state.get()!=ServerData.State.OFF,ignored->{},admin);
        viewport.show(details.view(()->viewport.show(main),()->open(path),()->{
            var filter=new TextField();
            filter.setPromptText("搜索数据包名称、描述或标签");
            var back=TaskMonitor.iconButton("返回存档信息","lucide/arrow-left",16,()->details(world));
            var heading=new HBox(8,back,LauncherController.label(world.item().name(),"card-title"));
            heading.setAlignment(javafx.geometry.Pos.CENTER_LEFT);
            var sub=LauncherController.content(heading,PillSearch.wrap(filter));
            viewport.show(sub);
            var packs=new ServerLibraries(admin,services,owner,viewport,notifications,filter,run);
            ((VBox)sub.getContent()).getChildren().add(packs.library("数据包",Kind.DATAPACK,path,filter));
        }));
    }

    void open(Path folder){
        try{FileManager.open(folder);}
        catch(IOException e){notifications.post(e.getMessage(),Notifications.Kind.ERROR);}
    }
}
