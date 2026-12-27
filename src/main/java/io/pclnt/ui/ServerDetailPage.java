package io.pclnt.ui;

import io.pclnt.minecraft.LocalServerProcess;
import io.pclnt.ui.ServerData.State;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.function.*;
import javafx.animation.*;
import javafx.application.Platform;
import javafx.fxml.FXMLLoader;
import javafx.geometry.Side;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.util.Duration;

final class ServerDetailPage {
    private final ServerData data;
    private final ServerSettings settings;
    private final Notifications notifications;
    private final Supplier<LocalServerProcess> session;
    private final BiConsumer<Boolean,Boolean> operate;
    private final Runnable changed;
    private final BorderPane root;
    private final Map<String,Object> nodes;
    private final ServerConsole console;
    private final ServerChart chart;
    private final Timeline pulse;
    private boolean narrow;

    ServerDetailPage(ServerData data,ServerSettings settings,Notifications notifications,
                     Supplier<LocalServerProcess> session,BiConsumer<Boolean,Boolean> operate,
                     Supplier<List<String>> log,Runnable changed,ServerLibraries.Services services) throws IOException {
        this.data=data;this.settings=settings;this.notifications=notifications;
        this.session=session;this.operate=operate;this.changed=changed;
        var loader=new FXMLLoader(getClass().getResource("server-detail.fxml"));
        root=loader.load(); nodes=loader.getNamespace();
        root.getStyleClass().remove("sd-preview");
        var body=(VBox)nodes.get("body");
        ((ScrollPane)root.getCenter()).setContent(null);
        var scroll=new SpringScrollPane(body);
        scroll.getStyleClass().add("section-scroll");
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroll.setFitToWidth(true);
        root.setCenter(scroll);
        body.widthProperty().addListener((o,old,width)->layout(width.doubleValue()));
        layout(864);
        for (String id:List.of("loadCard","operationCard","infoCard","consoleCard")) {
            var card=(VBox)nodes.get(id);
            CardHover.install(card,(Label)card.lookup(".card-title"));
        }
        chart=new ServerChart(data,(StackPane)nodes.get("plot"),(HBox)nodes.get("legend"),label("range"));
        @SuppressWarnings("unchecked") var output=(ListView<String>)nodes.get("console");
        console=new ServerConsole((TextField)nodes.get("command"),output,button("send"),data,session,log,notifications);
        setup();
        pulse=new Timeline(new KeyFrame(Duration.millis(250),e->refresh()));
        pulse.setCycleCount(Animation.INDEFINITE);
        javafx.beans.value.ChangeListener<State> listener=(o,old,state)->updateActions(state);
        root.sceneProperty().addListener((o,old,scene)->{
            if(old!=null) data.state.removeListener(listener);
            if(scene==null){pulse.stop();console.hide();}
            else {data.state.addListener(listener);updateActions(data.state.get());pulse.play();}
        });
        updateActions(data.state.get());
        var pages=new ServerAdminPage(root,(HBox)nodes.get("serverTabs"),data.admin,notifications,changed,services);
        console.sensitive=pages::command;
    }

    Node view(){return root;}
    private Button button(String id){return (Button)nodes.get(id);}
    private Label label(String id){return (Label)nodes.get(id);}

    private void layout(double width) {
        if(width<1)return;
        var info=(VBox)nodes.get("infoCard");
        var body=(VBox)nodes.get("body");
        var columns=(HBox)nodes.get("columns");
        boolean stack=width<846;
        if(stack!=narrow) {
            narrow=stack;
            if(stack){columns.getChildren().remove(info);body.getChildren().add(1,info);}
            else{body.getChildren().remove(info);columns.getChildren().add(info);}
        }
        double actual=width-54;
        info.setPrefWidth(stack?Region.USE_COMPUTED_SIZE:Math.max(364,actual*.382));
        ((StackPane)nodes.get("plot")).setPrefHeight(Math.clamp(160+(width-864)*.15,145,288));
        ((GridPane)nodes.get("facts")).setVgap(Math.clamp(6+(width-864)*.014,6,18));
        ((ListView<?>)nodes.get("console")).setPrefHeight(Math.clamp(312+(width-864)*.18,280,520));
    }

    private void bind(String key,String icon,String hint,Runnable run) {
        var b=button(key);
        if(icon!=null){
            if(key.endsWith("Menu")||key.equals("editAddress")||key.equals("chartSettings"))b.setText("");
            PclArtwork.setIcon(b,"lucide/"+icon,b.getStyleClass().contains("sd-file")?12:13);
        }
        settings.help(b,hint);
        UiMotion.installPress(b);
        b.setOnAction(e->run.run());
    }

    private void setup() {
        bind("chartSettings","settings","选择曲线、刷新频率和时间范围，查看往期记录。",chart::settings);
        bind("editAddress","settings","设置对外展示的域名或 IP，不会更改服务器监听地址。",this::address);
        bind("rename",null,"设置该实例在启动器和网页中的名称，保留原目录。",this::rename);
        bind("editMotd",null,"修改客户端多人游戏列表里显示的欢迎语。",this::motd);
        bind("editMax",null,"修改可同时在线的最大玩家数量。",this::maxPlayers);
        bind("restart","refresh-cw","等待服务器保存世界并完全退出后重新启动。",()->operate.accept(true,false));
        bind("toggle","power","使用当前配置启动，或保存后关闭服务器。",()->operate.accept(false,false));
        for(String key:List.of("restartMenu","toggleMenu")){
            boolean restart=key.equals("restartMenu");
            var b=button(key);
            var item=new MenuItem(restart?"强制重启":"强制关机");
            var menu=new ContextMenu(item);
            bind(key,"chevron-right","强制操作会中断服务端进程，可能损坏存档。",()->menu.show(b,Side.BOTTOM,0,4));
            b.getGraphic().setRotate(90);
            item.setOnAction(e->{
                var launched=session.get();
                if(launched==null)return;
                if(PclDialogs.confirm(root,item.getText()+"？","将立即终止「"+data.name()+"」的进程。未保存的世界和玩家数据可能丢失，甚至损坏服务器存档。请优先使用正常关闭。",true)
                        && session.get()==launched)operate.accept(restart,true);
            });
        }
        bind("folder","folder-open","在文件管理器中打开此服务器的根目录。",()->open(""));
        bind("mods","box","打开当前服务端的模组或插件目录。",()->open(data.extensions()));
        bind("config","file-input","用文本编辑器打开 server.properties。",()->open("server.properties"));
        bind("editIcon","image","选择启动器列表中使用的服务器图标。",()->ServerIcons.choose(root,data,notifications));
        for(String id:List.of("folder","mods","config","editIcon"))button(id).setMaxWidth(Double.MAX_VALUE);
        button("mods").setDisable(data.extensions().isEmpty());
        if(data.extensions().equals("plugins"))button("mods").setText("服务器插件文件夹");
        if(data.server.type().equals("不可用"))for(String key:List.of("folder","mods","config","editMax","editMotd"))button(key).setDisable(true);
        settings.help(button("send"),"将一条命令发给当前实例的服务端控制台。");
        settings.help((TextField)nodes.get("command"),"输入 / 查看常用指令，↑ ↓ 选择，Tab 补全，回车发送。");
        settings.help(label("tps"),"按最近 5 分钟的实际 TPS 分级。未收到数据时显示横线。");
        settings.help(label("latency"),"在线玩家的平均游戏延迟，可在开服设置中修改刷新间隔。");
        settings.help(label("memory"),"服务端 JVM 的最大堆内存，运行时使用实际数值。");
        for(String key:List.of("serverName","address","version","type")){
            var l=label(key);var tip=new Tooltip();tip.textProperty().bind(l.textProperty());l.setTooltip(tip);
        }
    }

    private void updateActions(State state) {
        label("status").setText(state.detailText);
        label("status").getStyleClass().remove("sd-accent");
        if(state==State.RUNNING)label("status").getStyleClass().add("sd-accent");
        ServerStartGraphic.update(button("toggle"),state==State.STARTING,state==State.OFF?"开启服务器":"关闭服务器");
        button("toggle").setDisable(state==State.STARTING || state==State.STOPPING || data.server.type().equals("不可用"));
        button("restart").setDisable(state!=State.RUNNING);
        button("restartMenu").setDisable(state==State.OFF);
        button("toggleMenu").setDisable(state==State.OFF);
        refresh();
    }

    static void showGrade(Label label,String grade) {
        if(grade.equals(label.getText()))return;
        label.setText(grade);
        label.getStyleClass().removeIf(name->name.startsWith("sd-tps-"));
        String style=switch(grade) {
            case "稳定" -> "stable";
            case "较为稳定" -> "good";
            case "较小波动" -> "minor";
            case "较大波动" -> "major";
            case "卡顿" -> "lag";
            case "十分卡顿" -> "severe";
            default -> null;
        };
        if(style!=null)label.getStyleClass().add("sd-tps-"+style);
    }

    private void refresh() {
        var metrics=data.metrics;
        label("serverName").setText(data.name());
        label("type").setText(data.server.type());
        label("players").setText(Integer.toString(data.maxPlayers));
        label("address").setText(data.address());
        label("version").setText(data.versionLabel());
        label("memory").setText(metrics.allocated()>0?Math.round(metrics.allocated()/ServerMetrics.MIB)+" MiB":"—");
        showGrade(label("tps"),metrics.stability());
        label("latency").setText(metrics.latency<0?"—":Math.round(metrics.latency)+" ms");
        long seconds=Math.max(0,(System.currentTimeMillis()-metrics.started)/1000);
        label("uptime").setText(metrics.started==0?(data.state.get()==State.OFF?"未启动":data.state.get().detailText)
                :String.format(Locale.ROOT,"%02d:%02d:%02d:%02d",seconds/86400,seconds/3600%24,seconds/60%60,seconds%60));
        chart.update();
        console.update(data.state.get()==State.RUNNING);
    }

    private void open(String child) {
        try {
            Path path=data.server.directory().resolve(child);
            if(child.equals("server.properties")){
                if(!Files.isRegularFile(path))throw new IOException("服务端尚未生成 server.properties");
                if (com.sun.jna.Platform.isWindows())
                    new ProcessBuilder(Path.of(System.getenv().getOrDefault("SystemRoot","C:\\Windows"),"System32","notepad.exe").toString(),path.toString()).start();
                else if(java.awt.Desktop.isDesktopSupported() && java.awt.Desktop.getDesktop().isSupported(java.awt.Desktop.Action.EDIT))
                    java.awt.Desktop.getDesktop().edit(path.toFile());
                else java.awt.Desktop.getDesktop().open(path.toFile());
            } else {
                if(!child.isBlank() && Files.isDirectory(data.server.directory()))Files.createDirectories(path);
                FileManager.open(path);
            }
        }catch(Exception e){error(e);}
    }

    private void error(Exception e) {
        notifications.post("服务器操作失败："+VanillaDownloadPage.message(e),Notifications.Kind.ERROR);
    }
    private void save(String key,String value) {
        try {
            if(key.equals("name")||key.equals("address"))data.save(Map.of(key,value));
            else data.edit(key,value);
            changed.run();refresh();
            if(!key.equals("address") && data.state.get()!=State.OFF)
                PclDialogs.message(root,"修改已保存","请重启服务器使修改生效。",false);
            else notifications.post("修改已保存",Notifications.Kind.SUCCESS);
        } catch(Exception e){error(e);}
    }

    private void rename(){
        PclDialogs.input(root,"修改名称","输入 1–80 个字符，不含文件名禁用字符。仅修改显示名，保留服务器目录。",data.name(),
                s->ServerData.validName(s.strip())).ifPresent(s->save("name",s.strip()));
    }

    private void motd(){
        PclDialogs.input(root,"修改 MOTD","请输入单行欢迎语，最多 256 个字符。",data.motd,ServerData::validMotd)
                .ifPresent(s->save(data.motdKey(),s));
    }

    private void maxPlayers(){
        PclDialogs.input(root,"修改最大在线玩家数量","请输入正整数。",Integer.toString(data.maxPlayers),
                s->s.matches("[1-9][0-9]{0,8}")).ifPresent(s->{
            int limit=ServerMetrics.playerLimit(ServerMetrics.totalRam());
            if(Integer.parseInt(s)>limit && !PclDialogs.confirm(root,"玩家人数较高",
                    "当前主机建议不超过 "+limit+" 人。容纳更多玩家可能需要更多 RAM 和单核性能更强的 CPU，否则可能导致服务器严重卡顿，甚至造成服务器或操作系统崩溃。\n\n仍要保存吗？",true))return;
            save("max-players",s);
        });
    }

    private void address(){
        PclDialogs.input(root,"设置服务器连接地址","可填写域名、IP 或地址和端口，留空恢复默认值。不会修改服务端监听配置。",
                data.options.getProperty("address",""),s->{
                    try{ServerData.parseAddress(s,data.port());return true;}catch(IOException e){return false;}
                }).ifPresent(s->{
                    try{save("address",ServerData.parseAddress(s,data.port()));}catch(IOException e){error(e);}
                });
    }
}
