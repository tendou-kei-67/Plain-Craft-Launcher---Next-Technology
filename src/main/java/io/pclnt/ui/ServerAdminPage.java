package io.pclnt.ui;

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.Callable;
import java.util.function.*;
import javafx.animation.*;
import javafx.application.Platform;
import javafx.beans.property.*;
import javafx.geometry.*;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.image.ImageView;
import javafx.scene.layout.*;
import javafx.stage.DirectoryChooser;
import javafx.util.Duration;

/** The original detail view remains mounted as the overview whenever that tab is selected. */
final class ServerAdminPage {
    private final BorderPane root;
    private final Node overview;
    private final ServerViewport content;
    private final ServerAdmin admin;
    private final ServerLibraries.Services services;
    private final Notifications notifications;
    private final Runnable changed;
    private final List<ToggleButton> buttons=new ArrayList<>();
    private final Timeline poll;
    private String pendingCard;
    private Node highlighted;
    private final PauseTransition highlight = new PauseTransition(Duration.seconds(2));
    private int tab,generation;
    private boolean reading,working,expanded;
    private String filter="";
    private TableView<List<String>> table;
    private Button expand;
    private List<List<String>> people=List.of();
    private static final String[] TABS={"overview","manage","players","backup","settings"};

    ServerAdminPage(BorderPane root,HBox tabs,ServerAdmin admin,Notifications notifications,Runnable changed,ServerLibraries.Services services){
        this.services=services;
        this.root=root;this.overview=root.getCenter();this.admin=admin;
        root.getProperties().put(ServerAdminPage.class, this);
        overview.sceneProperty().addListener((o,old,scene)->{
            if (scene != null && pendingCard != null) Platform.runLater(this::scrollToAlert);
        });
        highlight.setOnFinished(e -> clearHighlight());
        this.notifications=notifications;this.changed=changed;
        content=new ServerViewport(root,tabs);
        content.show(overview);
        String[] icons={"layout-dashboard","boxes","user","file-archive","settings"};
        for(int i=0;i<icons.length;i++){
            int index=i;
            var b=(ToggleButton)tabs.getChildren().get(i);
            PclArtwork.setIcon(b,"lucide/"+icons[i],14);
            b.setOnAction(e->select(index));
            buttons.add(b);
        }
        root.widthProperty().addListener((o,old,w)->buttons.forEach(b->{
            boolean compact=w.doubleValue()<540;
            b.setStyle(compact?"-fx-padding: 5 9;":"");
            b.setContentDisplay(w.doubleValue()<445?ContentDisplay.TEXT_ONLY:ContentDisplay.LEFT);
        }));
        poll=new Timeline(new KeyFrame(Duration.seconds(2),e->refreshPlayers()));
        poll.setCycleCount(Animation.INDEFINITE);
        root.sceneProperty().addListener((o,old,scene)->{
            if(scene==null)poll.stop();else if(tab==2)poll.play();
        });
    }

    static void reveal(Node view, ServerAlerts.Destination destination) {
        var page = (ServerAdminPage) view.getProperties().get(ServerAdminPage.class);
        page.reveal(destination);
    }

    private void reveal(ServerAlerts.Destination destination) {
        clearHighlight();
        if (destination == ServerAlerts.Destination.PLAYERS) {
            filter = "";
            select(2);
            ((ScrollPane) content.current()).setVvalue(0);
            return;
        }
        pendingCard = switch (destination) {
            case LOAD -> "loadCard";
            case INFO -> "infoCard";
            case CONSOLE -> "consoleCard";
            default -> throw new IllegalArgumentException("Not a detail card: " + destination);
        };
        if (tab != 0) select(0);
        if (overview.getScene() != null) Platform.runLater(this::scrollToAlert);
    }

    private void clearHighlight() {
        highlight.stop();
        if (highlighted != null) highlighted.pseudoClassStateChanged(CardHover.ALERT_TARGET, false);
        highlighted = null;
    }

    private void scrollToAlert() {
        if (pendingCard == null || tab != 0 || overview.getScene() == null) return;
        var sceneRoot = overview.getScene().getRoot();
        sceneRoot.applyCss();
        sceneRoot.layout();
        var scroll = (ScrollPane) overview;
        var body = (VBox) scroll.getContent();
        var card = body.lookup("#" + pendingCard);
        pendingCard = null;
        if (card == null) return;
        // Ignore entrance animation translations and leave room for the floating tabs.
        double y = -body.getInsets().getTop();
        for (Node node = card; node != body; node = node.getParent()) y += node.getLayoutY();
        double extent = body.getHeight() - scroll.getViewportBounds().getHeight();
        scroll.setVvalue(extent > 0 ? Math.clamp(y / extent, 0, 1) : 0);
        highlighted = card;
        card.pseudoClassStateChanged(CardHover.ALERT_TARGET, true);
        highlight.playFromStart();
    }

    private static <T> void async(Callable<T> task,Consumer<T> ok,Consumer<Exception> fail){
        Thread.startVirtualThread(()->{
            try{var v=task.call();Platform.runLater(()->ok.accept(v));}
            catch(Exception e){Platform.runLater(()->fail.accept(e));}
        });
    }
    private void error(Exception e){notifications.post("操作失败："+VanillaDownloadPage.message(e),Notifications.Kind.ERROR);}
    @SuppressWarnings("unchecked")
    private void select(int index){
        if (index != 0) {
            pendingCard = null;
            clearHighlight();
        }
        boolean entering=tab!=index || index==1 && content.current()!=management;
        if(index!=1)management=null;
        tab=index;
        int ticket=++generation;
        poll.stop();
        for(int i=0;i<buttons.size();i++)buttons.get(i).setSelected(i==index);
        if(index==0){content.show(overview);return;}
        var body=new VBox(14);
        body.getStyleClass().add("sd-form");
        body.getStyleClass().add("sd-under-tabs");
        body.getChildren().add(new Label("正在读取…"));
        ScrollPane scroll;
        if(entering){
            scroll=new SpringScrollPane(body);
            scroll.getStyleClass().add("section-scroll");
            scroll.setFitToWidth(true);scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
            content.show(scroll);
        }else{
            // Reloading data in the active tab should not replay the page transition.
            scroll=(ScrollPane)content.current();
            scroll.setContent(body);
        }
        if(index==1)management=scroll;
        async(()->admin.view(TABS[index],false),model->{
            if(ticket!=generation)return;
            body.getChildren().clear();
            try{switch(index){
                case 1->manage(body,(List<ServerAdmin.Resource>)model.get("resources"),(ServerWorlds.Snapshot)model.get("worlds"));
                case 2->{people=(List<List<String>>)model.get("players");players(body);}
                case 3->backups(body,model);
                case 4->preferences(body,model);
            }}catch(RuntimeException e){body.getChildren().setAll(note("页面加载失败："+VanillaDownloadPage.message(e)));ServerData.log(e);}
            if(entering&&!root.isMouseTransparent())content.contentReady(scroll);
        },e->{if(ticket==generation)body.getChildren().setAll(note("读取失败："+VanillaDownloadPage.message(e)),button("重试",()->select(index)));});
    }
    void command(String command){
        run(Map.of("op","command","value",command));
    }
    private void run(Map<String,String> args){
        if(working)return;
        String op=args.get("op");
        working=true;
        int ticket=generation;
        async(()->admin.execute(args,false),msg->{
            working=false;
            if(!op.equals("backup")||!Boolean.parseBoolean(admin.backups.option("notifyEnd","true")))notifications.post(msg,Notifications.Kind.SUCCESS);
            if(op.equals("config")||op.equals("restore"))changed.run();
            if(ticket==generation && tab!=0){
                if(tab==2)refreshPlayers();
                else select(tab);
            }
        },e->{working=false;error(e);});
    }
    private void action(String op,String target){run(Map.of("op",op,"target",target));}
    private static Button button(String title,Runnable action){
        var b=new Button(title);b.getStyleClass().add("outline-button");UiMotion.installPress(b);b.setOnAction(e->action.run());return b;
    }
    private static Button icon(String title,String icon,Runnable action){return TaskMonitor.iconButton(title,"lucide/"+icon,15,action);}
    private static TextField field(String value){
        var t=new TextField(value);t.getStyleClass().add("account-input");t.setMinWidth(0);return t;
    }
    private static CheckBox check(String title,boolean on){
        var c=new CheckBox(title);c.setSelected(on);AppearanceControlMotion.install(c);return c;
    }
    private static Label note(String s){var l=new Label(s);l.getStyleClass().add("sd-note");l.setWrapText(true);return l;}
    private static HBox line(Node... items){
        var row=new HBox(8,items);row.setAlignment(Pos.CENTER_LEFT);return row;
    }
    private static VBox card(VBox parent,String title){
        var label=new Label(title);label.getStyleClass().add("card-title");
        var box=new VBox(10,label);box.getStyleClass().addAll("pcl-card","sd-card");
        CardHover.install(box,label);parent.getChildren().add(box);return box;
    }
    private static HBox record(Node icon,String title,String subtitle,Node... tools){
        var name=new Label(title);
        var text=new VBox(2,name);
        if(!subtitle.isBlank())text.getChildren().add(note(subtitle));
        text.setMinWidth(0);HBox.setHgrow(text,Priority.ALWAYS);
        var row=line(icon,text);row.getChildren().addAll(tools);row.getStyleClass().add("sd-record");return row;
    }
    private void open(Path path){
        try{Files.createDirectories(path);FileManager.open(path);}
        catch(Exception e){error(e);}
    }
    private ScrollPane management;
    private void manage(VBox body,List<ServerAdmin.Resource> assets,ServerWorlds.Snapshot worlds){
        if(admin.data.state.get()!=ServerData.State.OFF)body.getChildren().add(note("服务器正在运行，修改后请重启服务器使更改生效。"));
        var search=field("");search.setPromptText("搜索存档、模组、插件、资源包或数据包");search.setId("serverSearch");
        body.getChildren().add(PillSearch.wrap(search));
        var libraries=new ServerLibraries(admin,services,root,content,notifications,search,this::run);
        body.getChildren().add(new ServerWorlds(libraries,worlds,()->{if(content.current()==management&&body.getScene()!=null)select(1);}).card());
        var groups=new LinkedHashMap<String,String>();
        if(!admin.data.extensions().isEmpty())groups.put(admin.data.extensions().equals("mods")?"模组":"插件",admin.data.extensions());
        groups.put("资源包",admin.data.bedrock()?"resource_packs":"resourcepacks");
        if(admin.data.bedrock())groups.put("行为包","behavior_packs");
        else groups.put("数据包","datapacks");
        for(var asset:assets)groups.putIfAbsent(asset.group(),Objects.toString(Path.of(asset.id()).getParent(),""));
        groups.forEach((title,dir)->{
            if(title.equals("存档"))return;
            if(!admin.data.bedrock() && libraries.add(body,title,worlds))return;
            var box=card(body,title);
            var head=(Label)box.lookup(".card-title");
            box.getChildren().remove(head);
            var pad=new Region();HBox.setHgrow(pad,Priority.ALWAYS);
            box.getChildren().add(line(head,pad,icon("刷新","refresh-cw",()->select(1)),icon("打开文件夹","folder-open",()->{
                try{open(dir.isEmpty()?admin.data.server.directory():ServerBackups.safe(admin.data.server.directory(),dir));}
                catch(Exception e){error(e);}
            })));
            for(var r:assets)if(r.group().equals(title)){
                var image=new Label();PclArtwork.setIcon(image,"lucide/package",21,27);
                var toggle=icon(r.enabled()?"禁用":"启用",r.enabled()?"circle-minus":"circle-check",()->action("switch",r.id()));
                toggle.setDisable(r.current());
                var row=record(image,r.name(),r.enabled()?"已启用":"已禁用",toggle,
                        icon("重命名","pencil",()->PclDialogs.input(root,"重命名","请保留原扩展名",r.name(),ServerData::validName)
                                .ifPresent(name->run(Map.of("op","rename","target",r.id(),"value",name)))),
                        icon("移到回收站","trash-2",()->{
                            if(PclDialogs.confirm(root,"移到回收站？",r.name(),true))action("trash",r.id());
                        }));
                row.managedProperty().bind(row.visibleProperty());
                search.textProperty().addListener((o,old,v)->row.setVisible(r.name().toLowerCase(Locale.ROOT).contains(v.toLowerCase(Locale.ROOT))));
                box.getChildren().add(row);
            }
            if(box.getChildren().stream().noneMatch(child->child.getStyleClass().contains("sd-record")))box.getChildren().add(note("暂无"+title));
        });
    }
    private void players(VBox body){
        var search=field(filter);search.setId("playerSearch");search.setPromptText("搜索玩家名称或 IP");
        body.getChildren().add(PillSearch.wrap(search));
        var box=card(body,"玩家列表");
        table=new TableView<>();table.setId("playerList");table.getStyleClass().add("sd-table");
        table.setPlaceholder(note("没有匹配的玩家"));table.setFixedCellSize(36);
        double[] sizes={112,48,68,75,48,121,54,109,67,69};
        for(int i=0;i<sizes.length;i++){
            int col=i;
            var c=new TableColumn<List<String>,String>(ServerPlayers.HEADERS.get(i));
            c.setCellValueFactory(v->new ReadOnlyStringWrapper(v.getValue().get(col)));
            c.setPrefWidth(sizes[i]);c.setMinWidth(48);
            if(col==0 || col==5 || col==7){
                double weight=col==5?.42:.29;
                c.prefWidthProperty().bind(javafx.beans.binding.Bindings.max(0,table.widthProperty().subtract(783).multiply(weight)).add(sizes[i]));
            }
            c.setCellFactory(column->new TableCell<>(){
                @Override protected void updateItem(String text,boolean empty){
                    super.updateItem(text,empty);setText(empty?null:text);
                    pseudoClassStateChanged(javafx.css.PseudoClass.getPseudoClass("unknown"),
                            !empty && ("—".equals(text)||"——".equals(text)));
                    setTooltip(empty?null:new Tooltip(text));
                    if(col==0 && !empty){
                        var face=new javafx.scene.canvas.Canvas(24,24);
                        String avatar=admin.players.avatar(text);
                        if(avatar.length()<10)AccountPane.drawProfileListHead(face,PclArtwork.image("skins/"+avatar+".png"));
                        else{
                            var graphics=face.getGraphicsContext2D();
                            graphics.setImageSmoothing(false);
                            graphics.drawImage(new javafx.scene.image.Image(new java.io.ByteArrayInputStream(Base64.getDecoder().decode(avatar))),2,2,20,20);
                        }
                        setGraphic(face);
                    }else setGraphic(null);
                    getStyleClass().remove("sd-online");
                    if(col==4 && "在线".equals(text))getStyleClass().add("sd-online");
                }
            });
            table.getColumns().add(c);
        }
        table.setRowFactory(list->{
            var row=new TableRow<List<String>>();
            row.setOnContextMenuRequested(e->{
                if(row.isEmpty())return;
                table.getSelectionModel().select(row.getIndex());
                menu(row.getItem()).show(row,e.getScreenX(),e.getScreenY());e.consume();
            });
            return row;
        });
        expand=button("",()->{expanded=!expanded;filterPlayers();});
        expand.getStyleClass().setAll("sd-link");expand.setId("offlinePlayers");expand.setMaxWidth(Double.MAX_VALUE);
        expand.setAlignment(Pos.CENTER);
        box.getChildren().addAll(table,expand);
        search.textProperty().addListener((o,old,v)->{filter=v;filterPlayers();});
        filterPlayers();if(root.getScene()!=null)poll.play();
    }
    private void refreshPlayers(){
        if(reading||tab!=2)return;
        reading=true;
        async(admin.players::rows,rows->{reading=false;if(tab==2&&!rows.equals(people)){people=rows;filterPlayers();}},e->{reading=false;poll.stop();error(e);});
    }
    private void filterPlayers(){
        String term=filter.strip().toLowerCase(Locale.ROOT);
        var items=people.stream().filter(r->(r.get(4).equals("在线")||expanded||!term.isBlank())&&
                (r.get(0).toLowerCase(Locale.ROOT).contains(term)||r.get(7).toLowerCase(Locale.ROOT).contains(term))).toList();
        table.getItems().setAll(items);table.sort();
        table.setPrefHeight(58+36*Math.clamp(items.size(),2,13));
        expand.setText(expanded?"收起离线玩家":"展开所有离线玩家");
    }
    private ContextMenu menu(List<String> row){
        var menu=new ContextMenu();
        String n=row.getFirst();boolean online=row.get(4).equals("在线");
        String[][] actions={{"tp","传送"},{"ban","封禁"},{"ban-ip","封禁 IP"},{"kick","踢出服务器"},{"op","授予管理员权限"},{"deop","撤销管理员权限"},
                {"gamemode","更改游戏模式"},{"mute","禁言"},{"unmute","解除禁言"},{"unban","解除封禁"},{"unban-ip","解除 IP 封禁"},{"forget","删除条目"}};
        for(var pair:actions){
            String op=pair[0];
            var item=new MenuItem(pair[1]);
            item.setDisable(op.equals("forget")?online:!admin.running() || !online&&Set.of("tp","kick","gamemode").contains(op)
                    || op.contains("mute")&&!admin.players.canMute());
            item.setOnAction(e->player(n,op,pair[1]));
            menu.getItems().add(item);
        }
        return menu;
    }
    private void player(String n,String kind,String title){
        var args=new HashMap<>(Map.of("op","player","target",n,"kind",kind));
        if(kind.equals("tp")){
            var v=PclDialogs.input(root,title,"传送 "+n+" 到玩家名或 X Y Z 坐标","",s->!s.isBlank());
            if(v.isEmpty())return;
            args.put("value",v.get());
        }else if(kind.equals("gamemode")){
            var modes=List.of("生存","创造","冒险","旁观");
            var selection=PclDialogs.choose(root,title,"生存",modes);
            if(selection.isEmpty())return;
            args.put("value",List.of("survival","creative","adventure","spectator").get(modes.indexOf(selection.get())));
        }else if(Set.of("kick","ban","ban-ip","mute").contains(kind)){
            var reason=field("");reason.setPromptText("理由（可不填）");
            var form=new VBox(10,PclDialogs.caption("玩家："+n),reason);
            var minutes=field("60");var permanent=check("永久",false);
            if(!kind.equals("kick")){
                minutes.disableProperty().bind(permanent.selectedProperty());
                form.getChildren().addAll(SettingsPage.field("时长（分钟）",minutes,permanent),note("可在玩家菜单中手动解除。"));
            }
            if(PclDialogs.waitForForm(root,title,form,null,reason,ButtonType.OK,ButtonType.CANCEL)!=ButtonType.OK)return;
            if(!kind.equals("kick")&&!permanent.isSelected()&&!minutes.getText().matches("[1-9][0-9]{0,6}")){
                notifications.post("限时处罚请输入正整数分钟，永久处罚请勾选「永久」",Notifications.Kind.ERROR);return;
            }
            args.put("reason",reason.getText());args.put("minutes",permanent.isSelected()?"0":minutes.getText());
        }else if(!PclDialogs.confirm(root,title+"？",n,true))return;
        run(args);
    }

    @SuppressWarnings("unchecked")
    private void backups(VBox body,Map<String,Object> model){
        var box=card(body,"备份设置");
        var auto=check("自动备份",(boolean)model.get("auto"));
        var start=check("开始时通知",(boolean)model.get("notifyStart"));
        var end=check("完成时通知",(boolean)model.get("notifyEnd"));
        var mode=new ComboBox<String>();mode.getItems().addAll("全量备份","增量备份");
        mode.getSelectionModel().select((boolean)model.get("incremental")?1:0);
        mode.getStyleClass().add("account-input");
        var time=field((String)model.get("time"));
        var repeat=field((String)model.get("repeat"));
        var dest=field((String)model.get("destination"));
        var name=field((String)model.get("pattern"));
        var browse=icon("选择备份目录","folder-open",()->{
            var chooser=new DirectoryChooser();chooser.setTitle("选择备份目录");
            var file=chooser.showDialog(root.getScene().getWindow());
            if(file!=null)dest.setText(file.getAbsolutePath());
        });
        var save=button("保存更改",()->run(Map.of("op","schedule","auto",""+auto.isSelected(),"incremental",""+(mode.getSelectionModel().getSelectedIndex()==1),
                "notifyStart",""+start.isSelected(),"notifyEnd",""+end.isSelected(),"time",time.getText(),"repeat",repeat.getText(),
                "destination",dest.getText(),"pattern",name.getText())));
        save.getStyleClass().add("accent-button");
        var manual=button("手动备份",()->action("backup",""));manual.setDisable((boolean)model.get("busy"));
        var timing=line(SettingsPage.field("开始时间",time),SettingsPage.field("重复间隔（分钟）",repeat));
        for(Node n:timing.getChildren())HBox.setHgrow(n,Priority.ALWAYS);
        timing.disableProperty().bind(auto.selectedProperty().not());
        box.getChildren().addAll(line(auto,start,end),timing,SettingsPage.field("备份方式",mode),SettingsPage.field("备份位置",dest,browse),
                SettingsPage.field("文件名称",name),note("使用 {time} 插入日期和时间。自动备份需要保持启动器运行，手动备份使用已保存的设置。"),
                line(save,manual,icon("刷新列表","refresh-cw",()->select(3))));
        var list=card(body,"服务器备份列表");
        for(var b:(List<ServerBackups.Entry>)model.get("backups")){
            var image=new ImageView(PclArtwork.image("reference-icons/default-server.png"));
            image.setFitWidth(38);image.setFitHeight(38);image.setPreserveRatio(true);
            var row=record(image,b.time(),b.type()+"备份 · "+b.count()+" 个文件",
                    icon("详细信息","info",()->PclDialogs.message(root,"备份详情",b.id()+"\n"+b.time()+" · "+b.type()+"备份\n"+b.count()+" 个文件 · "+
                            String.format(Locale.ROOT,"%.2f MiB",b.bytes()/1048576d)+"\n"+admin.backups.location(),false)),
                    icon("还原备份","rotate-ccw",()->{
                        if(PclDialogs.confirm(root,"还原备份？","将用 "+b.time()+" 的文件替换服务器目录，当前目录将另行保留。请先停服。",true))action("restore",b.id());
                    }),icon("删除备份","trash-2",()->{
                        if(PclDialogs.confirm(root,"删除备份？","将 "+b.time()+" 的备份移至回收站。",true))action("removeBackup",b.id());
                    }));
            list.getChildren().add(row);
        }
        if(((List<?>)model.get("backups")).isEmpty())list.getChildren().add(note("此位置还没有备份"));
    }
    @SuppressWarnings("unchecked")
    private void preferences(VBox body,Map<String,Object> model){
        var launch=card(body,"启动设置");
        if((boolean)model.get("javaServer")){
            var heap=field((String)model.get("heap"));var min=field((String)model.get("initial"));
            var args=field((String)model.get("jvm"));args.setPromptText("例如 -XX:+UseG1GC -XX:MaxGCPauseMillis=100");
            var java=new SimpleStringProperty((String)model.get("java"));
            var nogui=check("启动时添加 -nogui 参数",Boolean.parseBoolean((String)model.get("nogui")));
            var memory=new ComboBox<String>();memory.getStyleClass().add("account-input");
            var modes=List.of("elastic","fixed","custom");
            memory.getItems().addAll("弹性分配","固定内存","自定义初始内存");
            memory.getSelectionModel().select(modes.indexOf(model.get("memory")));
            var initial=SettingsPage.field("初始内存（MiB）",min);
            initial.visibleProperty().bind(memory.getSelectionModel().selectedIndexProperty().isEqualTo(2));
            initial.managedProperty().bind(initial.visibleProperty());
            launch.getChildren().addAll(SettingsPage.field("分配内存（MiB）",heap),SettingsPage.field("内存管理",memory),initial,
                    JavaPicker.field("Java 版本","根据游戏版本自动选择",java,()->admin.data.server.directory()),SettingsPage.field("JVM 参数",args),nogui,
                    button("保存启动设置",()->run(Map.of("op","launch","heap",heap.getText(),"memory",modes.get(memory.getSelectionModel().getSelectedIndex()),
                            "initial",min.getText(),"java",java.get(),"jvm",args.getText(),"nogui",""+nogui.isSelected()))));
        }else launch.getChildren().add(note("当前服务端不使用 Java"));
        var config=card(body,"服务器配置");
        config.getChildren().add(ServerIcons.multiplayerRow(admin.data,notifications,null,null));
        var values=new LinkedHashMap<String,Supplier<String>>();
        var filter=field("");filter.setPromptText("搜索中文名称或配置键");
        var searchBox=PillSearch.wrap(filter);
        config.getChildren().add(searchBox);
        for(var s:(List<ServerAdmin.Setting>)model.get("settings")){
            Region input;
            if(s.toggle()){
                var check=check(s.label(),Boolean.parseBoolean(s.value()));
                values.put(s.key(),()->""+check.isSelected());input=check;
            }else{
                TextField txt=s.secret()?new PasswordField():field(s.value());
                if(s.secret()){txt.setPromptText("留空保持原值");txt.getStyleClass().add("account-input");}
                values.put(s.key(),txt::getText);input=SettingsPage.field(s.label(),txt);
            }
            Tooltip.install(input,new Tooltip(s.key()));
            input.managedProperty().bind(input.visibleProperty());
            filter.textProperty().addListener((o,old,v)->input.setVisible((s.label()+s.key()).toLowerCase(Locale.ROOT).contains(v.toLowerCase(Locale.ROOT))));
            config.getChildren().add(input);
        }
        if(values.isEmpty()){config.getChildren().remove(searchBox);config.getChildren().add(note("未找到配置项，请先启动服务端生成 server.properties"));}
        else config.getChildren().add(button("保存服务器配置",()->{
            var args=new HashMap<String,String>();args.put("op","config");
            values.forEach((k,v)->args.put("p-"+k,v.get()));run(args);
        }));
        var allowed=card(body,"白名单设置");
        var toggle=check("启用白名单",(boolean)model.get("allow"));
        toggle.setOnAction(e->{
            boolean enable=toggle.isSelected();toggle.setSelected(!enable);
            if(PclDialogs.confirm(root,enable?"启用白名单？":"关闭白名单？",enable?"仅允许白名单中的玩家加入。":"关闭后，白名单外的玩家也可以加入。",true))
                action("allowSwitch",""+enable);
        });
        var name=field("");name.setPromptText("玩家名称或 UUID");
        HBox.setHgrow(name,Priority.ALWAYS);
        allowed.getChildren().addAll(line(toggle,icon("刷新","refresh-cw",()->select(4))),line(name,button("添加",()->action("allowAdd",name.getText().strip()))));
        for(var entry:(List<List<String>>)model.get("allowed")){
            var img=new Label();PclArtwork.setIcon(img,"lucide/user",17);
            allowed.getChildren().add(record(img,entry.getFirst(),entry.get(1),icon("移出白名单","trash-2",()->{
                if(PclDialogs.confirm(root,"移出白名单？",entry.getFirst(),true))action("allowRemove",entry.getFirst());
            })));
        }
    }
}
