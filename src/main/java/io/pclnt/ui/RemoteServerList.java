package io.pclnt.ui;

import com.google.gson.Gson;
import io.pclnt.server.PanelClient;
import io.pclnt.server.PanelHost.Item;
import java.io.IOException;
import java.net.URI;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.Callable;
import java.util.function.Consumer;
import javafx.animation.*;
import javafx.beans.binding.Bindings;
import javafx.concurrent.Task;
import javafx.css.PseudoClass;
import javafx.fxml.FXMLLoader;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.image.ImageView;
import javafx.scene.layout.VBox;
import javafx.scene.shape.Shape;
import javafx.util.Duration;

/** Stores only selected peer IDs and display data. Credentials and sessions are never serialized. */
final class RemoteServerList {
    private record Saved(String endpoint,String fingerprint,Item item) {}
    private record Connection(PanelClient client,List<Item> items) {}
    private final Node owner;
    private final VBox rows;
    private final Button add;
    private final Label empty;
    private final Notifications notifications;
    private final ServerSettings settings;
    private final Path index;
    private final Map<String,Saved> saved = new LinkedHashMap<>();
    private final Map<String,PanelClient> clients = new HashMap<>();
    private final Map<String,Map<String,Object>> views = new HashMap<>();
    private final Map<String,Long> iconRefresh = new HashMap<>();
    private final java.util.concurrent.Semaphore iconSlots = new java.util.concurrent.Semaphore(3);
    private final Set<String> busy = new HashSet<>();
    private final Timeline polling;
    private boolean disposed;

    RemoteServerList(Path data,Node owner,VBox rows,Label empty,Button add,Notifications notifications,ServerSettings settings) {
        this.owner=owner;
        this.rows=rows;
        this.add=add;
        this.empty=empty;
        this.notifications=notifications;
        this.settings=settings;
        index=data.resolve("remote-servers.json");
        empty.managedProperty().bind(empty.visibleProperty());
        empty.setText("暂无远程服务器");
        add.setOnAction(e -> connect(null));
        try {
            if (Files.exists(index)) {
                var entries = new Gson().fromJson(Files.readString(index),Saved[].class);
                for (var entry : entries) {
                    var uri = URI.create(entry.endpoint);
                    if (!PanelClient.endpoint(uri.getHost(),uri.getPort()).equals(uri)) throw new IOException("地址无效");
                    saved.put(entry.endpoint + entry.item.id(),entry);
                }
            }
            rebuild();
        } catch (Exception e) {
            empty.setText("远程服务器列表读取失败，已保留原文件");
            empty.setVisible(true);
            add.setDisable(true);
        }
        polling = new Timeline(new KeyFrame(Duration.seconds(8),event -> {
            if (rows.getScene()!=null) for (String endpoint : List.copyOf(clients.keySet())) refresh(endpoint,null,null);
        }));
        polling.setCycleCount(Animation.INDEFINITE);
    }

    private static TextField field(TextField input,String value) {
        input.setText(value);
        input.getStyleClass().add("account-input");
        return input;
    }

    private void connect(Saved prior) {
        var uri = prior == null ? null : URI.create(prior.endpoint);
        var host = field(new TextField(),uri == null ? "" : uri.getHost());
        host.setPromptText("目标主机的 IP 或主机名");
        var port = field(new TextField(),uri==null?"8080":Integer.toString(uri.getPort()));
        var key = field(new PasswordField(),"");
        var body = new VBox(10, SettingsPage.field("主机地址",host),SettingsPage.field("远程端口",port),
                SettingsPage.field("管理员密码",key));
        settings.help(host,"输入对方 PCL-NT 所在电脑的 IP 或域名，无需加端口和路径。");
        settings.help(port,"填写对方在「开服 → 设置」中开启远程访问时使用的端口。");
        settings.help(key,"填写对方设置的管理员密码，密码不会保存在导入列表里。");
        var disabled = Bindings.createBooleanBinding(() -> host.getText().isBlank() || key.getText().isBlank()
                || !port.getText().matches("[0-9]{1,5}"),host.textProperty(),port.textProperty(),key.textProperty());
        var scan = new ButtonType("连接");
        if (PclDialogs.waitForForm(owner,"导入远程服务器",body,disabled,uri==null?host:key,scan,ButtonType.CANCEL)!=scan) {
            key.clear(); return;
        }
        URI endpoint;
        try { endpoint=PanelClient.endpoint(host.getText(),Integer.parseInt(port.getText())); }
        catch (IllegalArgumentException e) { error(e); return; }
        String password=key.getText();
        key.clear();
        add.setDisable(true);
        add.setText("正在连接…");
        async(() -> PanelClient.probe(endpoint),peer -> {
            if (disposed || owner.getScene()==null) { finish(); return; }
            boolean known=saved.values().stream().anyMatch(s -> s.endpoint.equals(endpoint.toString()) && s.fingerprint.equals(peer.fingerprint()));
            if (!known && !PclDialogs.confirm(owner,"核对远程主机证书",
                    endpoint + "\n首次连接或证书已更换。请与对方「开服 → 设置 → 查看证书」中的 SHA-256 指纹逐一核对，一致后再发送密码。\n\n"
                            + peer.fingerprint(),true)) { finish(); return; }
            async(() -> {
                var client=new PanelClient(peer);
                try {
                    client.login(password);
                    return new Connection(client,client.list());
                } catch (Exception failure) { client.close(); throw failure; }
            }, connection -> {
                finish();
                if (disposed || owner.getScene()==null) { Thread.startVirtualThread(connection.client::close); return; }
                String address=endpoint.toString();
                var previous=clients.put(address,connection.client);
                if (previous!=null) Thread.startVirtualThread(previous::close);
                update(address,connection.items);
                boolean reconnect=prior!=null && prior.endpoint.equals(address) && known;
                if (!reconnect) select(address,peer.fingerprint(),connection.items);
                if (saved.values().stream().noneMatch(s -> s.endpoint.equals(address))) disconnect(address);
                if (!clients.isEmpty()) polling.play();
            },e -> { finish(); error(e); });
        },e -> { finish(); error(e); });
    }

    private void finish() { add.setDisable(false); add.setText("导入远程服务器"); }

    private void select(String address,String fingerprint,List<Item> items) {
        if (items.isEmpty()) { notifications.post("对方尚未导入本地服务器",Notifications.Kind.INFO); return; }
        var choices=new VBox(8);
        Map<CheckBox,Item> options=new LinkedHashMap<>();
        for (var item : items) {
            var check=new CheckBox(item.name()+" · "+item.type()+" "+item.version()+" · "+item.state());
            check.setMnemonicParsing(false);
            settings.help(check,"勾选要添加的实例，再点击添加所选。全部添加会忽略勾选状态。");
            AppearanceControlMotion.install(check);
            check.setSelected(saved.containsKey(address+item.id()));
            options.put(check,item);
            choices.getChildren().add(check);
        }
        var scroll=new ScrollPane(choices);
        scroll.setFitToWidth(true);
        scroll.setPrefViewportHeight(Math.min(208,items.size()*32));
        scroll.getStyleClass().add("section-scroll");
        var some=new ButtonType("添加所选");
        var all=new ButtonType("全部添加");
        var result=PclDialogs.waitForForm(owner,"选择服务器",new VBox(8,PclDialogs.caption(address),scroll),
                null,null,some,all,ButtonType.CANCEL);
        if (result!=some && result!=all) return;
        var next=new LinkedHashMap<>(saved);
        options.forEach((check,item)-> {
            if (result==all || check.isSelected()) next.put(address+item.id(),new Saved(address,fingerprint,item));
        });
        if (result==some && options.keySet().stream().noneMatch(CheckBox::isSelected)) return;
        if (store(next)) notifications.post("已更新远程服务器列表",Notifications.Kind.SUCCESS);
    }

    private boolean store(Map<String,Saved> next) {
        try {
            Files.createDirectories(index.getParent());
            var temp=Files.createTempFile(index.getParent(),"remote-",".tmp");
            Files.writeString(temp,new Gson().toJson(next.values()));
            Files.move(temp,index,StandardCopyOption.REPLACE_EXISTING);
            saved.clear();
            saved.putAll(next);
            rebuild();
            return true;
        } catch (IOException e) { error(e); return false; }
    }

    private void rebuild() throws IOException {
        rows.getChildren().clear();
        views.clear();
        iconRefresh.clear();
        empty.setVisible(saved.isEmpty());
        for (var entry : saved.entrySet()) {
            String key=entry.getKey();
            Saved s=entry.getValue();
            var loader = new FXMLLoader(getClass().getResource("server-row.fxml"));
            Node row=loader.load();
            var fields=loader.getNamespace();
            views.put(key,fields);
            ((ImageView)fields.get("icon")).setImage(PclArtwork.image("reference-icons/Duke-"
                    + ((s.item.id().hashCode()&1)==0?"A":"B") + ".png"));
            ((Label)fields.get("directory11")).setText(URI.create(s.endpoint).getAuthority());
            LocalServerPage.metric((Label)fields.get("directory"),s.endpoint,"lucide/server");
            var open=(Button)fields.get("openServer");
            settings.help(open,"点击连接并打开网页控制台。右键可重新连接或从列表移除，不会删除对方的文件。");
            open.setOnAction(e -> {
                if (!clients.containsKey(s.endpoint)) connect(s);
                else {
                    String url=s.endpoint+"?server="+s.item.id();
                    try { java.awt.Desktop.getDesktop().browse(URI.create(url)); }
                    catch (Exception ex) { PclDialogs.message(owner,"远程控制台",url,false); }
                }
            });
            var forget=new MenuItem("从列表移除");
            forget.setOnAction(e -> {
                var next=new LinkedHashMap<>(saved);
                next.remove(key);
                if (store(next) && saved.values().stream().noneMatch(other -> other.endpoint.equals(s.endpoint))) disconnect(s.endpoint);
            });
            var reconnect=new MenuItem("重新连接");
            reconnect.setOnAction(e -> connect(s));
            open.setContextMenu(new ContextMenu(reconnect,forget));
            for (String action: List.of("start","stop")) {
                var b=(Button)fields.get(action+"Server");
                settings.help(b,action.equals("start") ? "连接后可以启动对方电脑上的这个实例。" : "请求远程主机保存世界并停止此服务器。");
                ((Shape)fields.get(action+"Icon")).strokeProperty().bind(b.textFillProperty());
                b.managedProperty().bind(b.visibleProperty());
                b.setOnAction(e -> {
                    if (!clients.containsKey(s.endpoint)) { connect(s); return; }
                    if (PclDialogs.confirm(owner,action.equals("start")?"启动远程服务器":"停止远程服务器",
                            s.item.name()+"\n"+s.endpoint,action.equals("stop"))) refresh(s.endpoint,s.item.id(),action);
                });
            }
            paint(key,s.item,clients.containsKey(s.endpoint) ? s.item.state() : "未连接");
            rows.getChildren().add(row);
        }
    }

    private void paint(String key,Item item,String state) {
        var fields=views.get(key);
        if (fields==null) return;
        var record=saved.get(key);
        var client=record==null?null:clients.get(record.endpoint);
        if(client==null)iconRefresh.remove(key);
        else if(System.currentTimeMillis()>=iconRefresh.getOrDefault(key,0L)){
            iconRefresh.put(key,System.currentTimeMillis()+60_000);
            async(()->{
                iconSlots.acquire();
                try{
                    var bytes=client.icon(item.id());
                    return bytes==null?null:ServerIcons.image(bytes,50);
                }finally{iconSlots.release();}
            },image->{
                if(image!=null&&!image.isError()&&views.get(key)==fields&&clients.get(record.endpoint)==client)
                    ((ImageView)fields.get("icon")).setImage(image);
            },ignored->{ /* Older hosts may have no server icon. Keep the current image. */ });
        }
        ((Label)fields.get("name")).setText(item.name());
        ((Label)fields.get("description")).setText("远程");
        ((Label)fields.get("type")).setText(item.type());
        LocalServerPage.metric((Label)fields.get("version"),item.version(),"resource-version");
        LocalServerPage.metric((Label)fields.get("port"),item.port()>0?"端口 "+item.port():"","lucide/server");
        boolean live=state.equals("运行中")||state.equals("停止中");
        boolean offline=state.equals("未连接");
        var status=(Label)fields.get("serverstatus");
        status.setText("状态："+state);
        status.pseudoClassStateChanged(PseudoClass.getPseudoClass("running"),live);
        var start=(Button)fields.get("startServer");
        var stop=(Button)fields.get("stopServer");
        ServerStartGraphic.update(start,state.equals("启动中"),offline?"连接":"启动");
        start.setVisible(!live);
        start.setDisable(!offline && !state.equals("未开启"));
        stop.setVisible(live);
        stop.setDisable(!state.equals("运行中"));
    }

    private void update(String endpoint,List<Item> list) {
        Map<String,Item> byId=new HashMap<>();
        list.forEach(item->byId.put(item.id(),item));
        saved.replaceAll((key,s)->{
            if (!endpoint.equals(s.endpoint)) return s;
            var item=byId.get(s.item.id());
            if (item==null) { paint(key,s.item,"不可用"); return s; }
            paint(key,item,item.state());
            return new Saved(endpoint,s.fingerprint,item);
        });
    }

    private void refresh(String address,String id,String action) {
        var client=clients.get(address);
        if (client==null || !busy.add(address)) {
            if (id!=null) notifications.post("正在刷新，请稍后重试", Notifications.Kind.INFO);
            return;
        }
        async(()->{
            if (id!=null) client.action(id,action);
            return client.list();
        },list->{
            busy.remove(address);
            if (clients.get(address)==client) update(address,list);
        },e->{
            busy.remove(address);
            if (clients.get(address)!=client) return;
            if (id==null) disconnect(address);
            error(e);
        });
    }

    private void disconnect(String endpoint) {
        var old=clients.remove(endpoint);
        if (old!=null) Thread.startVirtualThread(old::close);
        saved.forEach((key,s)->{ if (s.endpoint.equals(endpoint)) paint(key,s.item,"未连接"); });
        if (clients.isEmpty()) polling.stop();
    }

    private static <T> void async(Callable<T> work,Consumer<T> success,Consumer<Throwable> failure) {
        var task=new Task<T>() { protected T call() throws Exception { return work.call(); } };
        task.setOnSucceeded(e -> success.accept(task.getValue()));
        task.setOnFailed(e -> failure.accept(task.getException()));
        Thread.startVirtualThread(task);
    }

    private void error(Throwable failure) {
        notifications.post("远程连接失败：" + VanillaDownloadPage.message(failure), Notifications.Kind.ERROR);
    }

    void dispose() {
        disposed=true;
        polling.stop();
        for (var endpoint:List.copyOf(clients.keySet())) disconnect(endpoint);
    }
}
