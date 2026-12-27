package io.pclnt.ui;

import io.pclnt.minecraft.*;
import io.pclnt.minecraft.ServerCatalog.*;
import java.io.IOException;
import java.net.http.HttpClient;
import java.nio.file.*;
import java.util.*;
import javafx.animation.PauseTransition;
import javafx.application.*;
import javafx.beans.property.SimpleStringProperty;
import javafx.concurrent.Task;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.image.ImageView;
import javafx.scene.layout.*;
import javafx.stage.*;
import javafx.util.Duration;
import static io.pclnt.ui.LauncherController.*;

final class ServerCreatePage {
    private final StackPane root=new StackPane();
    private final LocalServerPage local;
    private final HostServices links;
    private final TaskMonitor tasks;
    private final Notifications notifications;
    private final Runnable showTasks;
    private final ServerCatalog catalog;
    private final VanillaInstaller downloads;
    private final TextField name=text(""), path=text(""), players=text("20"), host=text("127.0.0.1"),
            port=text("25565"), world=text("world"), seed=text(""), heap=text("8192"), min=text("512"), jvm=text("");
    private final TextArea motd=new TextArea("A Minecraft Server");
    private final ComboBox<String> version=combo(), mode=combo("生存","创造","冒险","旁观"),
            difficulty=combo("和平","简单","普通","困难"), memory=combo("弹性分配","固定内存","自定义初始内存");
    private final ComboBox<Core> core=new ComboBox<>();
    private final CheckBox bedrock=check("使用基岩版",false), structures=check("生成建筑",true),
            online=check("开启正版验证",true), nogui=check("启动时添加 -nogui 参数",false);
    private final ImageView image=PclArtwork.image("reference-icons/Duke-A.png",78);
    private final SimpleStringProperty javaPath=new SimpleStringProperty("");
    private final Button importWorld=new Button("导入存档");
    private final Button clearWorld=TaskMonitor.iconButton("取消导入","task-cancel",12,()->setWorld(null));
    private Path source;
    private byte[] multiplayerIcon;
    private final javafx.beans.property.BooleanProperty convertingIcon=new javafx.beans.property.SimpleBooleanProperty();
    private final Map<String,Game> games=new LinkedHashMap<>();
    private final List<Thread> requests=new ArrayList<>();
    private final PauseTransition delay=new PauseTransition(Duration.millis(280));
    private final List<String> failures=new ArrayList<>();
    private int generation,remaining;
    private boolean loading;
    private int acknowledged;

    ServerCreatePage(LocalServerPage local,HttpClient client,DownloadPreferences preferences,VanillaInstaller downloads,
                     HostServices links,TaskMonitor tasks,Notifications notifications,Runnable showTasks) {
        this.local=local;
        this.links=links;
        this.tasks=tasks;
        this.notifications=notifications;
        this.showTasks=showTasks;
        this.catalog=new ServerCatalog(client,preferences);
        this.downloads=downloads;
        var install=new FloatingPillButton("开始安装","lucide/download",21.6,this::submit);
        var footer=new HBox(install);
        footer.getStyleClass().add("install-footer");
        footer.setAlignment(Pos.CENTER);
        footer.setMaxHeight(Region.USE_PREF_SIZE);
        footer.setPickOnBounds(false);
        StackPane.setAlignment(footer,Pos.BOTTOM_CENTER);
        var gap=new Region();
        gap.minHeightProperty().bind(footer.heightProperty().add(10));
        root.getChildren().addAll(content(basic(),settings(),launch(),gap),footer);
        install.disableProperty().bind(convertingIcon);
        root.sceneProperty().addListener((o,old,scene)->{
            if(scene==null)cancelQueries();
            else if(old==null)reload();
        });
    }
    Node view(){return root;}

    private static TextField text(String value){
        var input=new TextField(value);
        input.getStyleClass().add("account-input");
        input.setMinWidth(0);
        return input;
    }
    private static CheckBox check(String title,boolean selected){
        var box=new CheckBox(title);
        box.setSelected(selected);
        AppearanceControlMotion.install(box);
        return box;
    }
    private static ComboBox<String> combo(String... values){
        var box=new ComboBox<String>();
        box.getStyleClass().add("account-input");
        box.setMinWidth(0);
        box.getItems().setAll(values);
        if(values.length>0)box.getSelectionModel().selectFirst();
        return box;
    }
    private static HBox required(String title,Region input,Node... suffix){
        var row=SettingsPage.field(title,input,suffix);
        var caption=(Label)row.getChildren().getFirst();
        var mark=new Label("*");
        mark.setStyle("-fx-text-fill: #f04444; -fx-font-weight: bold;");
        mark.setTranslateY(-3);
        caption.setGraphic(mark);
        caption.setContentDisplay(ContentDisplay.RIGHT);
        caption.setGraphicTextGap(2);
        caption.setMinWidth(Region.USE_PREF_SIZE);
        return row;
    }
    private static HBox pair(Region left,Region right){
        HBox.setHgrow(left,Priority.ALWAYS);
        HBox.setHgrow(right,Priority.ALWAYS);
        left.setPrefWidth(365);
        right.setPrefWidth(278);
        var row=new HBox(20,left,right);
        row.setAlignment(Pos.CENTER_LEFT);
        return row;
    }
    private PclCard basic(){
        version.setEditable(true);
        version.setVisibleRowCount(10);
        version.setPromptText("选择或输入 Minecraft 版本");
        version.getEditor().setPromptText(version.getPromptText());
        delay.setOnFinished(e->resolve());
        version.getEditor().textProperty().addListener((o,b,a)->{
            if(!loading){
                cancelQueries();
                resetTypes("正在匹配服务端……");
                delay.playFromStart();
            }
        });
        core.getStyleClass().add("account-input");
        core.setMinWidth(0);
        core.valueProperty().addListener((o,b,a)->image.setImage(a==null?PclArtwork.image("reference-icons/Duke-A.png"):
                PclArtwork.blockImage(a.kind().icon)));
        bedrock.setOnAction(e->{
            setWorld(null);
            if(bedrock.isSelected()){
                if(mode.getSelectionModel().getSelectedIndex()==3)mode.getSelectionModel().selectFirst();
                mode.getItems().remove("旁观");
            }else if(!mode.getItems().contains("旁观"))mode.getItems().add("旁观");
            reload();
        });
        path.setPromptText("选择空文件夹或输入新目录的完整路径");
        name.setPromptText("输入服务器显示名称");
        var browse=TaskMonitor.iconButton("选择服务器文件夹","lucide/folder-open",16,()->{
            var picker=new DirectoryChooser();
            picker.setTitle("选择服务器存放目录（空文件夹）");
            var selected=picker.showDialog(root.getScene().getWindow());
            if(selected!=null)path.setText(selected.getAbsolutePath());
        });
        var refresh=TaskMonitor.iconButton("重新获取可用版本和服务端","help-refresh",15,this::reload);
        var fields=new VBox(10,required("服务器名称",name),required("Minecraft 版本",version,bedrock),
                required("服务端类型",core,refresh),required("服务端存放地址",path,browse));
        for(var item:fields.getChildren())((Region)((HBox)item).getChildren().getFirst()).setMinWidth(112);
        HBox.setHgrow(fields,Priority.ALWAYS);
        var slot=new StackPane(image);
        slot.setMinSize(78,78);
        var row=new HBox(22,slot,fields);
        row.setAlignment(Pos.CENTER_LEFT);
        return PclCard.fixed("基本",row);
    }
    private PclCard settings(){
        players.focusedProperty().addListener((o,b,focused)->{
            if(!focused)Platform.runLater(()->{
                if(!players.getText().matches("[1-9][0-9]{0,8}") || root.getScene()==null || root.getScene().lookup("#pcl-dialog-overlay")!=null)return;
                int count=Integer.parseInt(players.getText());
                if(!acceptCount(count))players.setText(""+ServerMetrics.playerLimit(ServerMetrics.totalRam()));
            });
        });
        online.setOnAction(e->{
            if(!online.isSelected()&&!PclDialogs.confirm(root,"关闭正版验证？",
                    "服务器将无法核验玩家身份。恶意玩家可能冒用管理员身份，增加服务器受到攻击或感染恶意软件的风险。确定关闭吗？",true))
                online.setSelected(true);
        });
        var help=TaskMonitor.iconButton("查看 MOTD 颜色代码","lucide/circle-question-mark",17,()->
                links.showDocument("https://zh.minecraft.wiki/w/%E6%A0%BC%E5%BC%8F%E5%8C%96%E4%BB%A3%E7%A0%81#%E9%A2%9C%E8%89%B2%E4%BB%A3%E7%A0%81"));
        motd.setWrapText(true);
        motd.setMinWidth(0);
        motd.setPrefRowCount(2);
        motd.getStyleClass().add("server-create-motd");
        difficulty.getSelectionModel().select(1);
        seed.setPromptText("留空则随机生成");
        importWorld.getStyleClass().add("outline-button");
        importWorld.setOnAction(e->chooseWorld());
        clearWorld.managedProperty().bind(clearWorld.visibleProperty());
        setWorld(null);
        structures.disableProperty().bind(bedrock.selectedProperty());
        structures.setTooltip(new Tooltip("基岩版 BDS 不提供生成建筑开关"));
        var imports=new HBox(8,importWorld,clearWorld);
        imports.setAlignment(Pos.CENTER_LEFT);
        var iconRow=ServerIcons.multiplayerRow(null,notifications,png->multiplayerIcon=png,convertingIcon);
        iconRow.disableProperty().bind(bedrock.selectedProperty());
        var card=PclCard.fixed("服务器设置",
                SettingsPage.field("最大在线玩家数量",players),
                pair(SettingsPage.field("服务器连接地址（域名/IP）",host),SettingsPage.field("服务器使用端口",port)),
                SettingsPage.field("服务器 MOTD",motd,help),
                pair(SettingsPage.field("存档名称",world),SettingsPage.field("世界种子",seed)),
                pair(imports,structures),
                pair(SettingsPage.field("默认游戏模式",mode),SettingsPage.field("游戏难度",difficulty)),online,iconRow);
        for(var input:List.of(players,host,motd,world,mode)){
            var caption=(Label)((HBox)input.getParent()).getChildren().getFirst();
            caption.setMinWidth(162);
        }
        for(var input:List.of(port,seed,difficulty)){
            var caption=(Label)((HBox)input.getParent()).getChildren().getFirst();
            caption.setMinWidth(92);
        }
        return card;
    }
    private boolean acceptCount(int count){
        int limit=ServerMetrics.playerLimit(ServerMetrics.totalRam());
        if(count<=limit || acknowledged==count)return true;
        if(!PclDialogs.confirm(root,"玩家人数较高","当前主机建议不超过 "+limit+
                " 人。容纳更多玩家可能需要更多 RAM 和单核性能更强的 CPU，否则可能导致服务器严重卡顿，甚至造成服务器或操作系统崩溃。\n\n仍要使用此人数吗？",true))return false;
        acknowledged=count;
        return true;
    }
    private void chooseWorld(){
        var kind=PclDialogs.choose(root,"导入存档","存档文件夹",List.of("存档文件夹","存档压缩包"));
        if(kind.isEmpty())return;
        var owner=root.getScene().getWindow();
        if(kind.get().equals("存档文件夹")){
            var dir=new DirectoryChooser().showDialog(owner);
            if(dir!=null)setWorld(dir.toPath());
        }else{
            var picker=new FileChooser();
            picker.getExtensionFilters().add(new FileChooser.ExtensionFilter("存档","*.zip","*.mcworld"));
            var file=picker.showOpenDialog(owner);
            if(file!=null)setWorld(file.toPath());
        }
    }
    private void setWorld(Path file){
        source=file;
        importWorld.setText(file==null?"导入存档":"已选择："+file.getFileName());
        importWorld.setTooltip(file==null?null:new Tooltip(file.toString()));
        clearWorld.setVisible(file!=null);
        seed.setDisable(file!=null);
    }
    private PclCard launch(){
        var initial=SettingsPage.field("初始内存（MiB）",min);
        initial.visibleProperty().bind(memory.getSelectionModel().selectedIndexProperty().isEqualTo(2));
        initial.managedProperty().bind(initial.visibleProperty());
        jvm.setPromptText("例如 -XX:+UseG1GC -XX:MaxGCPauseMillis=100");
        var fields=new VBox(10,required("分配内存（MiB）",heap),SettingsPage.field("内存管理",memory),initial,
                JavaPicker.field("Java 版本","根据游戏版本自动选择",javaPath,downloads::root),SettingsPage.field("JVM 参数",jvm),nogui);
        fields.visibleProperty().bind(bedrock.selectedProperty().not());
        fields.managedProperty().bind(fields.visibleProperty());
        var note=label("基岩版服务端由系统直接运行，无需配置 Java 或 JVM 内存。","card-text");
        note.visibleProperty().bind(bedrock.selectedProperty());
        note.managedProperty().bind(note.visibleProperty());
        return PclCard.fixed("启动设置",fields,note);
    }

    private void cancelQueries(){
        generation++;
        delay.stop();
        requests.forEach(Thread::interrupt);
        requests.clear();
    }
    private void resetTypes(String prompt){
        core.setValue(null);
        core.getItems().clear();
        core.setPromptText(prompt);
        core.setDisable(true);
        core.setTooltip(null);
    }
    private void reload(){
        cancelQueries();
        int token=generation;
        boolean bds=bedrock.isSelected();
        String previous=version.getEditor().getText().strip();
        loading=true;
        games.clear();
        version.getItems().clear();
        version.setValue(null);
        version.getEditor().clear();
        resetTypes("正在读取版本列表……");
        version.setDisable(true);
        requests.add(Thread.startVirtualThread(()->{
            try{
                var entries=catalog.games(bds);
                Platform.runLater(()->{
                    if(token!=generation)return;
                    entries.forEach(g->games.put(g.id(),g));
                    version.getItems().setAll(games.keySet());
                    version.setDisable(false);
                    loading=false;
                    if(games.containsKey(previous))version.setValue(previous);
                    else if(bds && !entries.isEmpty())version.setValue(entries.getFirst().id());
                    if(version.getValue()!=null){
                        version.getEditor().setText(version.getValue());
                        delay.playFromStart();
                    }else resetTypes("请先选择 Minecraft 版本");
                });
            }catch(Exception error){
                Platform.runLater(()->{
                    if(token!=generation)return;
                    loading=false;
                    resetTypes("获取版本失败，点击右侧刷新");
                    notifications.post(VanillaDownloadPage.message(error),Notifications.Kind.ERROR);
                });
            }
        }));
    }
    private void resolve(){
        cancelQueries();
        int token=generation;
        var game=games.get(version.getEditor().getText().strip());
        if(game==null){resetTypes("请选择列表中的 Minecraft 版本");return;}
        resetTypes("正在查询可用服务端……");
        failures.clear();
        var kinds=Arrays.stream(Kind.values()).filter(k->(k==Kind.BDS)==bedrock.isSelected()).toList();
        remaining=kinds.size();
        for(var k:kinds) requests.add(Thread.startVirtualThread(()->{
            try{
                var result=catalog.resolve(k,game);
                Platform.runLater(()->finishQuery(token,result,null));
            }catch(Exception e){
                Platform.runLater(()->finishQuery(token,null,k.title+"："+VanillaDownloadPage.message(e)));
            }
        }));
    }
    private void finishQuery(int token,Core result,String error){
        if(token!=generation)return;
        if(error!=null)failures.add(error);
        if(result!=null){
            core.getItems().add(result);
            core.setDisable(false);
            if(result.kind()==Kind.BDS)core.setValue(result);
        }
        remaining--;
        if(!core.getItems().isEmpty())
            core.setPromptText(remaining>0?"已找到 "+core.getItems().size()+" 种，继续查询中……":"请选择服务端类型");
        else if(remaining==0)core.setPromptText(failures.isEmpty()?"该版本无可用服务端":"获取失败，点击右侧刷新");
        if(!failures.isEmpty())core.setTooltip(new Tooltip(String.join("\n",failures)));
    }

    private static int number(TextField input,String label,int min,int max)throws IOException{
        String value=input.getText().strip();
        if(value.matches("[0-9]{1,9}")){
            int n=Integer.parseInt(value);
            if(n>=min && n<=max)return n;
        }
        throw new IOException(label+"应为 "+min+" 至 "+max+" 之间的整数");
    }
    private ServerInstaller.Plan plan()throws IOException{
        String display=name.getText().strip(),folder=world.getText().strip(),address=host.getText().strip();
        if(!ServerData.validName(display))throw new IOException("请填写有效的服务器名称（最多 80 个字符）");
        var selected=core.getValue();
        if(selected==null || !selected.version().equals(version.getEditor().getText().strip()))
            throw new IOException("请选择 Minecraft 版本和对应的服务端类型");
        Path directory=Path.of(path.getText().strip()).normalize();
        if(!directory.isAbsolute())throw new IOException("请填写完整的服务器存放地址");
        ServerInstaller.checkDirectory(directory);
        int count=number(players,"最大在线玩家数量",1,999999999);
        int p=number(port,"端口",1,65535);
        if(address.isEmpty()||MinecraftServerStatus.address(address).explicitPort())throw new IOException("连接地址只需填写域名或 IP，端口请单独填写");
        if(!ServerData.validName(folder)||folder.startsWith("."))throw new IOException("请填写有效的存档名称");
        var options=new HashMap<String,String>();
        options.put("name",display);
        options.put("address",ServerData.parseAddress(address,p));
        options.put("installedVersion",selected.version());
        boolean bds=bedrock.isSelected();
        if(!bds){
            int ram=number(heap,"分配内存（MiB）",128,1048576);
            int strategy=memory.getSelectionModel().getSelectedIndex();
            int start=strategy==2?number(min,"初始内存（MiB）",64,ram):Math.min(512,ram);
            LocalServerProcess.extraArgs(jvm.getText().strip());
            options.put("heap",""+ram);
            options.put("initial",""+start);
            options.put("memory",List.of("elastic","fixed","custom").get(strategy));
            options.put("jvm",jvm.getText().strip());
            options.put("java",javaPath.get());
            options.put("nogui",""+nogui.isSelected());
        }
        String description=motd.getText();
        if(!ServerData.validMotd(description.replace("\n"," ")))throw new IOException("MOTD 最长 256 个字符，不能包含特殊控制字符");
        var config=new HashMap<String,String>();
        config.put("server-port",""+p);
        config.put("max-players",""+count);
        config.put(bds?"server-name":"motd",bds?description.replace('\n',' '):description);
        config.put("online-mode",""+online.isSelected());
        config.put("level-name",folder);
        config.put("level-seed",source==null?seed.getText().strip():"");
        if(!bds)config.put("generate-structures",""+structures.isSelected());
        int gm=mode.getSelectionModel().getSelectedIndex(), level=difficulty.getSelectionModel().getSelectedIndex();
        boolean numeric=!bds && selected.version().matches("1\\.(?:[0-9]|1[0-2])(?:\\.[0-9]+)?");
        config.put("gamemode",numeric?""+gm:List.of("survival","creative","adventure","spectator").get(gm));
        config.put("difficulty",numeric?""+level:List.of("peaceful","easy","normal","hard").get(level));
        String conflict=local.conflict(p);
        if(conflict!=null)throw new IOException("端口 "+p+" 已被「"+conflict+"」使用，请更换端口");
        if(!acceptCount(count))return null;
        var eula=new Hyperlink("阅读 Minecraft 最终用户许可协议（EULA）");
        eula.setOnAction(e->links.showDocument("https://www.minecraft.net/zh-hans/eula"));
        var message=PclDialogs.caption("将在以下目录安装 "+selected.version()+" · "+selected+"：\n"+directory+
                (selected.installer()?"\n将运行对应发行方的 Java 安装器。":"")+
                (bds?"\n基岩版将把多行 MOTD 合并为一行。":"\n同意后将写入 eula=true。")+"\n是否同意协议并开始安装？");
        var accept=new ButtonType("同意并安装",ButtonBar.ButtonData.OK_DONE);
        if(PclDialogs.waitForForm(root,"创建服务器",new VBox(8,message,eula),null,eula,accept,ButtonType.CANCEL)!=accept)return null;
        options.put("acceptedEula","true");
        return new ServerInstaller.Plan(selected,directory,config,options,source);
    }
    private void submit(){
        try{
            var plan=plan();
            if(plan==null)return;
            int p=Integer.parseInt(plan.properties().get("server-port"));
            byte[] icon=bedrock.isSelected()?null:multiplayerIcon;
            if(!local.reserve(p,plan.directory()))throw new IOException("已有安装任务使用该端口或目录");
            var task=new Task<LocalServers.Server>(){
                private LocalServers.Server created;
                @Override protected LocalServers.Server call()throws Exception{
                    new ServerInstaller(downloads).install(plan,icon,folder->created=local.register(folder,plan.options()));
                    return created;
                }
            };
            task.setOnSucceeded(e->{local.release(p);local.installed(task.getValue());});
            task.setOnFailed(e->{
                local.release(p);
                if(!(task.getException() instanceof InterruptedException))
                    notifications.post("服务器安装失败："+VanillaDownloadPage.message(task.getException()),Notifications.Kind.ERROR);
            });
            task.setOnCancelled(e->local.release(p));
            tasks.start(plan.options().get("name")+" · "+plan.core().version()+" "+plan.core()+" 安装",
                    plan.core().kind().title,task,false,true);
            showTasks.run();
        }catch(IOException|InvalidPathException error){
            PclDialogs.message(root,"无法创建服务器",error.getMessage(),true);
        }
    }
}
