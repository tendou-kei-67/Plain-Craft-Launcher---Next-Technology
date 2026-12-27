package io.pclnt.ui;

import io.pclnt.minecraft.LocalServerProcess;
import io.pclnt.minecraft.CommunityResources;
import io.pclnt.minecraft.LocalServers;
import io.pclnt.minecraft.LocalServers.Server;
import io.pclnt.server.PanelHost;
import io.pclnt.ui.ServerData.State;
import java.io.IOException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import javafx.application.Platform;
import javafx.concurrent.Task;
import javafx.css.PseudoClass;
import javafx.fxml.FXML;
import javafx.fxml.FXMLLoader;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.ToggleGroup;
import javafx.scene.control.Tooltip;
import javafx.scene.image.ImageView;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.Pane;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.shape.Rectangle;
import javafx.scene.shape.Shape;
import javafx.stage.DirectoryChooser;

final class LocalServerPage implements PanelHost.Controls {
    private static final PseudoClass RUNNING = PseudoClass.getPseudoClass("running");
    private final Map<Path, LocalServerProcess> sessions = new HashMap<>();
    @FXML private BorderPane serverPage;
    @FXML private VBox serverSidebar, serverContent, serverCard, rows;
    @FXML private Label heading, listTitle, settingsTitle, empty;
    @FXML private Button importServer, createServer1;
    @FXML private VBox serverCard1, rows1;
    @FXML private Label heading1, empty1;
    @FXML private Button importserveronline;
    private final ServerSettings settingsModel;
    private final SidebarItem list;
    private final RemoteServerList remote;
    private final Map<String, LocalRow> instances = new LinkedHashMap<>();
    private record LocalRow(Server server, Button start, Button stop, Label name, Label description, ServerData data,ServerWeb web) {}
    private final CommunityResources catalog;
    private final ResourceFavorites favorites;
    private final Path storage;
    private final java.util.Set<Path> restarting=new java.util.HashSet<>();
    private boolean disposed;
    private final java.util.concurrent.ScheduledExecutorService timer=java.util.concurrent.Executors
            .newScheduledThreadPool(2,Thread.ofVirtual().name("server-jobs-",0).factory());
    private final LocalServers servers;
    private final Notifications notifications;
    private final Consumer<Server> openDetail;

    LocalServerPage(Path data, Notifications notifications, Consumer<Server> openDetail) throws IOException {
        this(data,notifications,openDetail,null,null);
    }

    LocalServerPage(Path data, Notifications notifications, Consumer<Server> openDetail,
                    CommunityResources catalog,ResourceFavorites favorites) throws IOException {
        this.catalog=catalog;
        this.favorites=favorites;
        this.servers = new LocalServers(data);
        this.storage = data.resolve("server-details");
        this.notifications = notifications;
        this.openDetail = openDetail;
        var loader = new FXMLLoader(getClass().getResource("server.fxml"));
        loader.setController(this);
        loader.load();
        // Scene Builder gets a standalone preview. At runtime use the launcher's live theme and controls.
        serverPage.getStyleClass().remove("server-page");
        serverCard.getStyleClass().add("pcl-card");
        CardHover.install(serverCard, heading);
        importServer.getStyleClass().addAll("outline-button", "accent-button");
        createServer1.getStyleClass().add("outline-button");
        createServer1.disableProperty().bind(importServer.disabledProperty());
        importServer.setOnAction(event -> chooseFolder());
        rows.getChildren().clear();
        empty.managedProperty().bind(empty.visibleProperty());
        var scroll = sectionScroll(serverContent);
        var content = new ViewTransition(new StackPane(), ViewTransition.Type.CONTENT);
        var settingsLoader = new FXMLLoader(getClass().getResource("server-settings.fxml"));
        BorderPane settings = settingsLoader.load();
        settingsModel = new ServerSettings(data, settingsLoader, serverPage, notifications, this);
        settingsModel.help(importServer,"选择包含服务端核心或 server.properties 的根目录。导入只登记位置，请仅启动来源可信的服务端。");
        settingsModel.help(importserveronline,"输入另一台 PCL-NT 的主机地址、远程端口和管理员密码，选择要管理的实例。");
        serverCard1.getStyleClass().add("pcl-card");
        CardHover.install(serverCard1,heading1);
        importserveronline.getStyleClass().addAll("outline-button","accent-button");
        remote = new RemoteServerList(data, serverPage, rows1, empty1, importserveronline, notifications, settingsModel);
        settings.getStyleClass().remove("server-settings-preview");
        var compact = PseudoClass.getPseudoClass("compact");
        settings.heightProperty().addListener((obs, old, height) ->
                settings.pseudoClassStateChanged(compact, height.doubleValue() < 420));
        for (var node : settings.lookupAll(".check-box")) {
            if (node instanceof CheckBox check) AppearanceControlMotion.install(check);
        }
        for (var node : settings.lookupAll(".pcl-card")) {
            if (node instanceof Pane card) {
                var title = card.lookup(".card-title");
                CardHover.install(card, title instanceof Label label ? label : null);
            }
        }
        settings.setCenter(sectionScroll(settings.getCenter()));
        serverPage.setCenter(content.host());
        var group = new ToggleGroup();
        list = SidebarItem.page(listTitle.getText(), "lucide/server", 17, group, () -> content.show(scroll));
        var setup = SidebarItem.page(settingsTitle.getText(), "lucide/settings", 18, group, () -> content.show(settings));
        serverSidebar.getChildren().setAll(list, setup);
        list.toggle().fire();
        load(null);
    }

    Node view() { return serverPage; }

    void onAlert(java.util.function.Consumer<ServerAlerts.Target> open) { settingsModel.alerts.onOpen(open); }
    void showList() { list.toggle().fire(); }
    Server serverForAlert(String id) {
        var row = instances.get(id);
        return row == null ? null : row.server();
    }

    void onCreate(Runnable open) { createServer1.setOnAction(event -> open.run()); }

    private final Map<Integer,Path> pending = new LinkedHashMap<>();

    String conflict(int port) {
        if (pending.containsKey(port)) return "正在安装的服务器";
        for (var row : instances.values()) if (row.data.port()==port) return row.data.name();
        return null;
    }

    boolean reserve(int port, Path path) {
        if (pending.containsKey(port) || pending.values().stream().anyMatch(p->p.startsWith(path)||path.startsWith(p))) return false;
        pending.put(port,path);
        return true;
    }

    void release(int port) { pending.remove(port); }

    Server register(Path directory,Map<String,String> options) throws IOException {
        var server=LocalServers.inspect(directory);
        var data=new ServerData(server,storage.resolve(id(server)));
        data.save(options);
        return servers.add(directory);
    }

    void installed(Server server) {
        if (disposed || instances.containsKey(id(server))) return;
        try {
            rows.getChildren().add(row(server));
            empty.setVisible(false);
            notifications.post("已创建服务器 "+data(server).name(),Notifications.Kind.SUCCESS);
        } catch(IOException e){error("服务器条目加载失败",e);}
    }

    private static ScrollPane sectionScroll(Node body) {
        var scroll = new SpringScrollPane(body);
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroll.getStyleClass().add("section-scroll");
        return scroll;
    }

    boolean active() { return !sessions.isEmpty(); }

    private static String id(Server server) {
        return UUID.nameUUIDFromBytes(server.directory().toString().getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
    }

    static <T> T onFx(Callable<T> work) throws Exception {
        if (Platform.isFxApplicationThread()) return work.call();
        var task = new FutureTask<>(work);
        Platform.runLater(task);
        try { return task.get(5,TimeUnit.SECONDS); }
        finally { task.cancel(false); }
    }

    @Override public List<PanelHost.Item> list() throws Exception {
        return onFx(() -> instances.entrySet().stream().map(entry -> {
            var row = entry.getValue();
            var s = row.server();
            var data=row.data();
            return new PanelHost.Item(entry.getKey(),data.name(),s.type(),data.metrics.version,data.port(),
                    s.type().equals("不可用") ? "不可用" : data.state.get().listText,data.options.getProperty("address",s.address()));
        }).toList());
    }

    @Override public byte[] icon(String id) throws Exception {
        var row = onFx(() -> instances.get(id));
        return row == null ? null : ServerIcons.display(row.data());
    }

    @Override public boolean action(String id,String command) throws Exception {
        return onFx(() -> {
            var row = instances.get(id);
            if (row == null || !List.of("start","stop").contains(command)) return false;
            var button = command.equals("start") ? row.start() : row.stop();
            if (!button.isVisible() || button.isDisabled()) return false;
            button.fire();
            return true;
        });
    }

    @Override public List<String> tail(String id) {
        var lines=settingsModel.alerts.tail(id);
        return lines.subList(Math.max(0,lines.size()-80),lines.size());
    }

    ServerData data(Server server) { return instances.get(id(server)).data; }

    @Override public Map<String,String> backgrounds(){return settingsModel.backgrounds.names();}
    @Override public byte[] background(String key)throws IOException{return settingsModel.backgrounds.jpeg(key);}
    @Override public Object inspect(String id,Map<String,String> args)throws Exception{
        var row=onFx(()->instances.get(id));
        if(row==null)throw new IOException("实例不存在");
        if("live".equals(args.get("op"))){
            var result=row.web.live(args);
            result.put("state",onFx(()->row.data.state.get().detailText));
            result.put("log",tail(id));
            return result;
        }
        return row.web.inspect(args);
    }

    @Override public String upload(String id,Map<String,String> args,java.io.InputStream input)throws Exception{
        var row=onFx(()->instances.get(id));
        if(row==null)throw new IOException("实例不存在");
        return row.web.upload(args,input);
    }

    @Override public Map<String,Object> view(String id,String tab)throws Exception{
        var row=onFx(()->instances.get(id));
        return row==null?Map.of():row.data.admin.view(tab,true);
    }

    @Override public String manage(String id,Map<String,String> args)throws Exception{
        var row=onFx(()->instances.get(id));
        if(row==null)throw new IOException("实例不存在");
        var op=args.getOrDefault("op","");
        if(List.of("restart","forceStop","forceRestart").contains(op)){
            return onFx(()->{
                if(row.data.state.get()==State.OFF || op.equals("restart") && row.data.state.get()!=State.RUNNING)
                    throw new IOException("服务器状态已更改");
                operate(row,!op.equals("forceStop"),!op.equals("restart"));
                return "操作已提交";
            });
        }
        if(op.equals("command")){
            String cmd=args.getOrDefault("value","").strip();
            return row.data.admin.execute(Map.of("op","command","value",cmd.startsWith("/")?cmd.substring(1):cmd),true);
        }
        if(ServerWeb.OPERATIONS.contains(op))return row.web.manage(args);
        return row.data.admin.execute(args,true);
    }

    Node detail(Server server,Consumer<String> title) throws IOException {
        return detail(server,title,ServerLibraries.Services.OFFLINE);
    }

    Node detail(Server server,Consumer<String> title,ServerLibraries.Services services) throws IOException {
        var row=instances.get(id(server));
        row.data.reload();
        return new ServerDetailPage(row.data,settingsModel,notifications,
                ()->sessions.get(server.directory()),(restart,force)->operate(row,restart,force),
                ()->settingsModel.alerts.tail(id(server)),()->{
                    row.name.setText(row.data.name());
                    row.description.setText(row.data.motd.replaceAll("§.",""));
                    title.accept(row.data.name());
                },services).view();
    }

    private void operate(LocalRow row,boolean restart,boolean force) {
        var path=row.server.directory();
        var session=sessions.get(path);
        if (session==null) { if(!restart&&!force)row.start.fire(); return; }
        if (!force && row.data.state.get()!=State.RUNNING) return;
        if(restart)restarting.add(path); else restarting.remove(path);
        if(force){
            row.data.state.set(State.STOPPING);
            // Before start() returns, its success handler will honour this request.
            if (row.data.metrics.started!=0) session.forceStop();
        } else if (!row.stop.isDisabled()) row.stop.fire();
    }

    private void chooseFolder() {
        var chooser = new DirectoryChooser();
        chooser.setTitle("选择已有的服务器根目录");
        var folder = chooser.showDialog(serverPage.getScene().getWindow());
        if (folder != null) load(folder.toPath());
    }

    void load(Path folder) {
        if (importServer.isDisabled()) return;
        boolean initial = folder == null;
        importServer.setDisable(true);
        String caption = importServer.getText();
        importServer.setText(initial ? "正在读取…" : "正在识别…");
        var task = new Task<List<Server>>() {
            @Override protected List<Server> call() throws IOException {
                return initial ? servers.list() : List.of(servers.add(folder));
            }
        };
        task.setOnSucceeded(event -> {
            if (initial) { rows.getChildren().clear(); instances.clear(); }
            try {
                for (var server : task.getValue()) rows.getChildren().add(row(server));
                if (!initial) notifications.post("已导入 " + task.getValue().getFirst().name(), Notifications.Kind.SUCCESS);
            } catch (IOException e) {
                error("服务器条目加载失败", e);
            } finally {
                finish(caption);
            }
        });
        task.setOnFailed(event -> {
            if (initial) empty.setText("读取服务器列表失败");
            error(initial ? "读取服务器列表失败" : "导入失败", task.getException());
            finish(caption);
        });
        Thread.startVirtualThread(task);
    }

    private void finish(String caption) {
        importServer.setText(caption);
        importServer.setDisable(false);
        empty.setVisible(rows.getChildren().isEmpty());
    }

    private void error(String title, Throwable failure) {
        notifications.post(title + "：" + VanillaDownloadPage.message(failure), Notifications.Kind.ERROR);
    }

    private Node row(Server server) throws IOException {
        var loader = new FXMLLoader(getClass().getResource("server-row.fxml"));
        Node row = loader.load();
        var fields = loader.getNamespace();
        var button = (Button) fields.get("openServer");
        var icon = (ImageView) fields.get("icon");
        icon.setImage(PclArtwork.image(server.defaultIcon()));
        var clip = new Rectangle(50, 50);
        clip.setArcWidth(12);
        clip.setArcHeight(12);
        icon.getParent().setClip(clip);
        var data=new ServerData(server,storage.resolve(id(server)));
        data.admin=new ServerAdmin(data,msg->Platform.runLater(()->{
            if(!disposed)notifications.post(msg,Notifications.Kind.INFO);
        }));
        timer.execute(data.admin.players::detectMods);
        timer.scheduleWithFixedDelay(data.admin::tick,2,2,TimeUnit.SECONDS);
        var name=(Label) fields.get("name");
        name.setText(data.name());
        ((Label) fields.get("type")).setText(server.type());
        ((Label) fields.get("description")).setText(server.description());
        metric((Label) fields.get("version"), data.metrics.version, "resource-version");
        var portLabel=(Label) fields.get("port");
        metric(portLabel,"端口 "+data.port(),"lucide/server");
        data.onConfig=()->Platform.runLater(()->{
            name.setText(data.name());
            ServerIcons.refresh(data, icon);
            portLabel.setText("端口 "+data.port());
            ((Label) fields.get("description")).setText(data.motd.replaceAll("§.",""));
        });
        ServerIcons.refresh(data, icon);
        metric((Label) fields.get("directory"), server.directory().toString(), "instance-folder");
        button.setAccessibleText(server.name() + "，" + server.type());
        button.setTooltip(new Tooltip(server.name() + "\n" + server.directory()));
        button.setOnAction(event -> openDetail.accept(server));
        var start = (Button) fields.get("startServer");
        var stop = (Button) fields.get("stopServer");
        settingsModel.help(button,server.name()+"\n"+server.directory()+"\n点击打开本地服务器详情。");
        settingsModel.help(start,"使用此目录的服务端核心启动服务器。首次开服前请检查配置和服务端许可。");
        settingsModel.help(stop,"发送 stop 指令，让服务器保存世界并正常退出。请等待状态变为未开启。");
        ((Shape) fields.get("startIcon")).strokeProperty().bind(start.textFillProperty());
        ((Shape) fields.get("stopIcon")).strokeProperty().bind(stop.textFillProperty());
        var status = (Label) fields.get("serverstatus");
        ((Label) fields.get("directory11")).setText("本机");
        instances.put(id(server),new LocalRow(server,start,stop,name,(Label)fields.get("description"),data,new ServerWeb(data,catalog,favorites)));
        start.managedProperty().bind(start.visibleProperty());
        stop.managedProperty().bind(stop.visibleProperty());
        start.visibleProperty().bind(stop.visibleProperty().not());
        start.setDisable(server.type().equals("不可用"));
        data.state.addListener((o,old,state)->{
            boolean live=state==State.RUNNING || state==State.STOPPING;
            status.setText("状态："+state.listText);
            status.pseudoClassStateChanged(RUNNING,live);
            ServerStartGraphic.update(start,state==State.STARTING,"启动");
            start.setDisable(state!=State.OFF || server.type().equals("不可用"));
            stop.setVisible(live);
            stop.setDisable(state!=State.RUNNING);
        });
        start.setOnAction(event -> launch(server, start, stop, data));
        return row;
    }

    private void launch(Server server, Button start, Button stop, ServerData data) {
        var session = new LocalServerProcess(server,data.options);
        if (sessions.containsKey(server.directory()))return;
        if (!data.admin.attach(session)){
            notifications.post("正在处理服务器文件，请稍后再试",Notifications.Kind.INFO);
            return;
        }
        sessions.put(server.directory(),session);
        data.state.set(State.STARTING);
        var task = new Task<Process>() {
            @Override protected Process call() throws IOException { data.admin.players.detectMods();return session.start(); }
        };
        Runnable reset = () -> {
            sessions.remove(server.directory(), session);
            data.admin.detach();
            stop.setOnAction(null);
            data.state.set(State.OFF);
            if (restarting.remove(server.directory()) && !disposed) start.fire();
        };
        task.setOnFailed(event -> {
            reset.run();
            error(server.name() + " 启动失败", task.getException());
        });
        task.setOnSucceeded(event -> {
            var process = task.getValue();
            data.metrics.begin(process,settingsModel::pingInterval,()->Platform.runLater(()->{
                if (disposed || sessions.get(server.directory())!=session || !process.isAlive()
                        || data.state.get()!=State.STARTING) return;
                data.state.set(State.RUNNING);
                settingsModel.alerts.started(id(server),data.name());
            }));
            settingsModel.alerts.monitor(id(server),data.name(),process,
                    line->data.metrics.accept(process,session.marker(),line));
            if(data.state.get()==State.STOPPING) session.forceStop();
            stop.setOnAction(click -> {
                data.state.set(State.STOPPING);
                Thread.startVirtualThread(() -> {
                    try {
                        session.stop();
                        if (process.waitFor(30, TimeUnit.SECONDS)) return;
                        throw new IOException("服务端尚未退出，请查看控制台或稍后重试");
                    } catch (IOException | InterruptedException e) {
                        Platform.runLater(() -> {
                            if (!process.isAlive() || session.wasForced()) return;
                            restarting.remove(server.directory());
                            data.state.set(State.RUNNING);
                            error(server.name() + " 停止失败", e);
                        });
                    }
                });
            });
            process.onExit().thenAccept(exited -> Platform.runLater(() -> {
                boolean requested = data.state.get()==State.STOPPING || disposed;
                data.metrics.end();
                settingsModel.alerts.exit(id(server),data.name(),exited.exitValue(),requested,session.wasForced());
                reset.run();
            }));
        });
        Thread.startVirtualThread(task);
    }

    void dispose() {
        disposed=true;
        timer.shutdownNow();
        restarting.clear();
        settingsModel.dispose();
        remote.dispose();
        for (var session : sessions.values()) {
            try {
                session.close();
            } catch (IOException e) {
                System.getLogger(getClass().getName()).log(System.Logger.Level.WARNING, "无法发送关服命令", e);
            }
        }
    }

    static void metric(Label label, String text, String artwork) {
        label.setText(text);
        label.setVisible(!text.isBlank());
        label.setManaged(label.isVisible());
        if (label.isVisible()) PclArtwork.setIcon(label, artwork, 10, 12);
    }
}
