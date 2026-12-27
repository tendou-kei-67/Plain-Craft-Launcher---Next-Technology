package io.pclnt.ui;

import io.pclnt.server.PanelHost;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.*;
import java.util.*;
import javafx.beans.binding.Bindings;
import javafx.concurrent.Task;
import javafx.fxml.FXMLLoader;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.layout.*;

final class ServerSettings {
    private final Path data, file;
    private final Properties options = new Properties();
    private final Notifications notifications;
    private final PanelHost.Controls controls;
    private final java.net.InetAddress bindAddress;
    private final Node owner;
    private final TextField port;
    private final PasswordField password;
    private final CheckBox enabled, allowHttp, autoRemote;
    private final HBox info;
    private final Button apply, copy;
    private final Label address;
    private final FlowPane webBackground;
    final ServerBackgrounds backgrounds = new ServerBackgrounds();
    private PanelHost host;
    private PanelHost starting;
    private boolean disposed;
    private volatile int generation;
    private static final List<String> LEVELS = List.of("高", "中", "低", "关闭", "自定义");
    private static final List<String> EVENTS = List.of("desktop","normal","unexpected","crash","players","errors","memory","cpu","lag");
    private static final Set<String> LOW = Set.of("crash","unexpected","memory");
    private static final Set<String> MEDIUM = Set.of("crash","unexpected","memory","cpu","errors","players");
    private final CheckBox beginner;
    final ServerAlerts alerts;

    ServerSettings(Path data, FXMLLoader loader, Node owner, Notifications notifications, PanelHost.Controls controls) {
        this(data,loader,owner,notifications,controls,null);
    }

    ServerSettings(Path data, FXMLLoader loader, Node owner, Notifications notifications, PanelHost.Controls controls,
                   java.net.InetAddress bindAddress) {
        this.bindAddress=bindAddress;
        this.data = data;
        this.owner = owner;
        this.notifications = notifications;
        this.controls = controls;
        file = data.resolve("server-settings.properties");
        if (Files.isRegularFile(file)) {
            try (var in = Files.newInputStream(file)) { options.load(in); }
            catch (IOException | IllegalArgumentException e) { warn("读取开服设置失败"); }
        }
        var fields = loader.getNamespace();
        port = (TextField)fields.get("remotePort");
        password = (PasswordField)fields.get("remotePassword");
        enabled = (CheckBox)fields.get("remoteEnabled");
        allowHttp = (CheckBox)fields.get("allowHttp");
        autoRemote = (CheckBox)fields.get("autoRemote");
        LoginStartup.shared.bind((CheckBox)fields.get("startAtLogin"),data);
        info = (HBox)fields.get("remoteInfo");
        address = (Label)fields.get("address");
        apply = (Button)fields.get("applyRemote");
        copy = (Button)fields.get("copyAddress");
        webBackground = (FlowPane)fields.get("webBackground");
        var source = (Label)fields.get("webSource");
        java.util.function.Consumer<String> change = path -> {
            if (!path.equals(options.getProperty("webBackground",""))) set("webBackground",path);
            source.setText(path.isBlank()?"内置 · 雪中小屋":path);
            source.setTooltip(new Tooltip(path.isBlank()?"新版网页默认显示雪中小屋，可在网页设置中关闭":path));
            backgrounds.select(path);
        };
        change.accept(options.getProperty("webBackground",""));
        ((Button)fields.get("webImage")).setOnAction(e -> {
            var picker=new javafx.stage.FileChooser();
            picker.setTitle("选择允许远程管理员查看的背景图片");
            picker.getExtensionFilters().add(new javafx.stage.FileChooser.ExtensionFilter("图片","*.jpg","*.jpeg","*.png","*.bmp","*.gif"));
            var file=picker.showOpenDialog(owner.getScene().getWindow());
            if(file!=null)change.accept(file.getAbsolutePath());
        });
        ((Button)fields.get("webFolder")).setOnAction(e -> {
            var picker=new javafx.stage.DirectoryChooser();
            picker.setTitle("选择图片文件夹（直接包含的图片将对远程管理员可见）");
            var folder=picker.showDialog(owner.getScene().getWindow());
            if(folder!=null && PclDialogs.confirm(owner,"共享网页背景","已登录的远程管理员可查看此文件夹内的图片（不包含子目录）。继续选择「"+folder+"」？"))
                change.accept(folder.getAbsolutePath());
        });
        ((Button)fields.get("webClear")).setOnAction(e->change.accept(""));
        @SuppressWarnings("unchecked") var level = (ComboBox<String>) fields.get("level");
        beginner = (CheckBox)fields.get("beginner");
        beginner.setSelected(Boolean.parseBoolean(options.getProperty("beginner","true")));
        beginner.setOnAction(e -> set("beginner",Boolean.toString(beginner.isSelected())));
        @SuppressWarnings("unchecked") var ping = (ComboBox<String>) fields.get("pingInterval");
        ping.getItems().setAll("1 秒","5 秒","10 秒","15 秒","30 秒","60 秒","120 秒","300 秒");
        ping.setValue(pingInterval()+" 秒");
        ping.setOnAction(e -> set("pingInterval",ping.getValue().split(" ")[0]));
        help(ping,"重新计算所有在线玩家的平均延迟。没有玩家或服务端未提供延迟数据时显示横线。");
        setupLevels(level, fields);
        setupHelp(fields);
        help((Button)fields.get("webImage"),"选择供已登录的网页管理员使用的背景。网页默认关闭背景，管理员可从右上角设置中选择。");
        alerts = new ServerAlerts(options, notifications);
        autoRemote.setOnAction(e -> {
            boolean requested = autoRemote.isSelected();
            autoRemote.setSelected(!requested);
            if (requested && (host==null || !PclDialogs.confirm(owner,"确认自动开启远程访问？",
                    "以后每次启动 PCL-NT 时，将自动在所有网卡上开启 HTTPS 远程访问，使用已保存的端口和管理员密码。持有密码的用户可以管理本机服务器。请仅在可信网络中启用。\n\n关闭本次远程访问不会取消下次自动开启。确定启用吗？",true))) return;
            options.setProperty("autoRemote",Boolean.toString(requested));
            try { persist(); }
            catch(IOException error){
                options.setProperty("autoRemote",Boolean.toString(!requested));
                warn("无法保存远程访问启动选项");
            }
            autoRemote.setSelected(Boolean.parseBoolean(options.getProperty("autoRemote")));
            autoRemote.setDisable(host==null && !autoRemote.isSelected());
        });
        enabled.setOnAction(e -> {
            if (enabled.isSelected()) {
                enabled.setSelected(false);
                prompt();
            } else disable();
        });
        allowHttp.setOnAction(e -> {
            var panel = host;
            if (panel == null) { allowHttp.setSelected(false); return; }
            if (!allowHttp.isSelected()) {
                switchHttp(panel, false);
                return;
            }
            allowHttp.setSelected(false);
            PclDialogs.delayedWarning(owner, "确认关闭强制 HTTPS？",
                    "同一端口将同时接受 HTTP 和 HTTPS。使用 HTTP 时，管理员密码、登录凭据和控制台内容会以明文传输，网络中的其他人可能截获或篡改这些数据。\n\n"
                    + "仅建议在可信的隔离网络中临时兼容旧浏览器。取消勾选会立即断开 HTTP 连接，重新开启远程访问时默认恢复强制 HTTPS。",
                    10, () -> switchHttp(panel, true));
        });
        apply.setOnAction(e -> configure(port.getText(),password.getText()));
        copy.setOnAction(e -> {
            if (host == null) return;
            var content = new ClipboardContent();
            content.putString(host.addresses().getFirst());
            Clipboard.getSystemClipboard().setContent(content);
            notifications.post("控制台地址已复制", Notifications.Kind.SUCCESS);
        });
        render(false);
        if(autoRemote.isSelected()){
            if(valid(port.getText(),""))start(port.getText(),"");
            else warn("无法自动开启远程访问，请重新设置端口和管理员密码");
        }
    }

    private void switchHttp(PanelHost panel, boolean allow) {
        if (disposed || host != panel) return;
        try {
            panel.allowHttp(allow);
            notifications.post(allow ? "已允许 HTTP 和 HTTPS 访问" : "已恢复强制 HTTPS", Notifications.Kind.INFO);
        } catch (IOException e) {
            warn("切换访问协议失败：" + VanillaDownloadPage.message(e));
        }
        showAddresses();
    }

    int pingInterval() { return ServerData.number(options,"pingInterval",30,1,300); }

    private void setupLevels(ComboBox<String> level, Map<String,Object> fields) {
        level.getItems().setAll(LEVELS);
        var checks = new LinkedHashMap<String,CheckBox>();
        for (String id : EVENTS) {
            var check = (CheckBox)fields.get(id);
            checks.put(id,check);
            check.setOnAction(e -> {
                options.setProperty("custom."+id, Boolean.toString(check.isSelected()));
                if ("自定义".equals(level.getValue())) set(id,Boolean.toString(check.isSelected()));
                else {
                    // A manual change starts from the currently visible preset.
                    checks.forEach((key,box) -> options.setProperty("custom."+key,Boolean.toString(box.isSelected())));
                    level.setValue("自定义");
                }
            });
        }
        String saved = options.getProperty("level","中");
        level.setValue(LEVELS.contains(saved) ? saved : "自定义");
        applyLevel(level.getValue(),checks);
        level.valueProperty().addListener((obs,old,value) -> {
            if (value == null) return;
            applyLevel(value,checks);
            save();
        });
    }

    private void applyLevel(String value, Map<String,CheckBox> checks) {
        synchronized (options) {
            options.setProperty("level",value);
            checks.forEach((id,box) -> {
                boolean selected = switch (value) {
                    case "高" -> true;
                    case "中" -> MEDIUM.contains(id);
                    case "低" -> LOW.contains(id);
                    case "关闭" -> false;
                    default -> Boolean.parseBoolean(options.getProperty("custom."+id,options.getProperty(id,"false")));
                };
                box.setSelected(selected);
                options.setProperty(id, Boolean.toString(selected));
                if ("自定义".equals(value)) options.setProperty("custom."+id, Boolean.toString(selected));
            });
        }
    }

    void help(Control control, String message) {
        var tip = new Tooltip(message);
        tip.setMaxWidth(320);
        tip.setWrapText(true);
        tip.setShowDelay(javafx.util.Duration.millis(350));
        control.tooltipProperty().bind(Bindings.when(beginner.selectedProperty()).then(tip).otherwise(control.getTooltip()));
    }

    private void setupHelp(Map<String,Object> fields) {
        help(beginner,"开启后，鼠标停在开服页面的设置和管理按钮上，会显示用途和操作说明。");
        help(enabled,"开启后可以通过浏览器或另一台 PCL-NT 管理本地服务器。关闭会立即断开远程连接。");
        help(autoRemote,"每次启动 PCL-NT 时使用已保存的管理员密码和端口开启 HTTPS，不会自动开放明文 HTTP。");
        help((CheckBox)fields.get("startAtLogin"),"当前用户登录系统时启动 PCL-NT，与设置中的杂项同步。");
        help(allowHttp,"允许旧浏览器通过 HTTP 明文访问同一端口。HTTPS 仍可使用，启动器远程导入始终使用 HTTPS。");
        help(port,"网页和远程导入共用的控制台端口，范围 1 到 65535。它与玩家连接游戏的端口相互独立。");
        help(password,"仅用于远程管理。本机启动器直接管理服务器时无需密码。设置 8 到 128 个字符，留空保留原密码。");
        help(copy,"复制本机控制台的 HTTPS 地址。点击左侧地址可查看所有网卡地址和证书指纹。");
        help(apply,"按新端口或密码重启远程访问，已登录的设备需要重新连接。");
        help((Control)fields.get("level"),"高开启全部提醒，中包括玩家动态与常见故障，低只提醒异常退出和内存不足。手动勾选会切换到自定义。");
        help((Control)fields.get("desktop"),"点击系统通知可打开对应的服务器详情。主机 CPU 和物理内存告警会打开服务器列表。");
        help((Control)fields.get("normal"),"服务端进程启动或按要求正常停止时提醒。");
        help((Control)fields.get("unexpected"),"没有点击停止，服务器却自行退出时提醒。");
        help((Control)fields.get("crash"),"服务端异常退出或生成崩溃报告时提醒。");
        help((Control)fields.get("players"),"从服务端日志识别玩家加入和离开，并显示对应记录。");
        help((Control)fields.get("errors"),"日志出现 ERROR 或 FATAL 时提醒，同类报错每分钟最多提醒一次。");
        help((Control)fields.get("memory"),"运行服务器期间，主机可用物理内存不足 10% 时提醒。");
        help((Control)fields.get("cpu"),"运行服务器期间，主机 CPU 使用率达到 95% 时提醒。");
        help((Control)fields.get("lag"),"日志提示服务器跟不上游戏刻或长时间无响应时提醒。");
    }

    private void set(String name, String value) {
        options.setProperty(name,value);
        save();
    }

    private synchronized void persist() throws IOException {
        Files.createDirectories(data);
        var temp = Files.createTempFile(data, "settings-", ".tmp");
        try (var out = Files.newOutputStream(temp)) { options.store(out, "PCL-NT server settings"); }
        Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
    }

    private void save() {
        try {
            persist();
        } catch (IOException e) { warn("无法保存开服设置"); }
    }

    private void warn(String message) { notifications.post(message, Notifications.Kind.ERROR); }

    private void render(boolean pending) {
        boolean on = host != null;
        port.setDisable(!on || pending);
        password.setDisable(!on || pending);
        enabled.setSelected(on);
        enabled.setDisable(pending);
        allowHttp.setDisable(!on || pending);
        autoRemote.setSelected(Boolean.parseBoolean(options.getProperty("autoRemote")));
        autoRemote.setDisable(pending || (!on && !autoRemote.isSelected()));
        webBackground.setDisable(!on || pending);
        allowHttp.setSelected(on && host.httpAllowed());
        info.setVisible(on || pending);
        info.setManaged(on || pending);
        apply.setDisable(!on || pending);
        copy.setDisable(!on || pending);
        if (!pending) {
            port.setText(options.getProperty("port","8080"));
            password.clear();
            password.setPromptText(options.containsKey("admin") ? "已设置，留空保留原密码" : "至少 8 个字符");
        }
        if (on) showAddresses();
    }

    private void showAddresses() {
        boolean plain = host.httpAllowed();
        allowHttp.setSelected(plain);
        address.setText(host.addresses().getFirst() + (plain ? "  ·  HTTP 已开启" : "") + "  ·  查看证书");
        address.setTooltip(new Tooltip("点击查看全部地址与 SHA-256 证书指纹"));
        address.setOnMouseClicked(e -> {
            if (host == null) return;
            String urls = String.join("\n", host.addresses());
            if (host.httpAllowed()) urls += "\n\nHTTP（明文）\n" + urls.replace("https://", "http://");
            PclDialogs.message(owner,"远程控制台", urls + "\n\nSHA-256 证书指纹\n" + host.fingerprint(),false);
        });
    }

    private void prompt() {
        var p = new TextField(port.getText());
        var key = new PasswordField();
        key.setPromptText(password.getPromptText());
        help(p,"输入控制台监听端口，网页和远程导入共用。");
        help(key,"请使用独立的管理员密码。此密码也用于另一台 PCL-NT 导入本机实例。");
        p.getStyleClass().add("account-input");
        key.getStyleClass().add("account-input");
        var body = new VBox(10, SettingsPage.field("监听端口",p),SettingsPage.field("管理员密码",key),
                PclDialogs.caption("密码至少 8 个字符。可在开启后单独设置是否随 PCL-NT 自动开启。"));
        var invalid = Bindings.createBooleanBinding(() -> !valid(p.getText(),key.getText()),p.textProperty(),key.textProperty());
        if (PclDialogs.waitForForm(owner,"设置远程访问",body,invalid,key,ButtonType.OK,ButtonType.CANCEL)==ButtonType.OK)
            configure(p.getText(),key.getText());
        key.clear();
    }

    private boolean valid(String number,String key) {
        return number.matches("[0-9]{1,5}") && Integer.parseInt(number)>0 && Integer.parseInt(number)<=65535
                && (key.isEmpty() && options.containsKey("admin") || !key.isBlank() && key.length()>=8 && key.length()<=128);
    }

    private void configure(String number, String key) {
        if (!valid(number,key)) { warn("请输入 1 至 65535 的端口和 8 至 128 位管理员密码"); return; }
        if (!PclDialogs.confirm(owner,host==null ? "确认开启远程访问" : "确认重启远程访问",
                "将在所有网卡上监听 HTTPS 端口 " + number + "。持有密码的人可以查看本机服务器和控制台输出、启动及停止实例。请仅在可信网络使用，首次连接时核对证书指纹。\n\n"
                + "缺少 PHP 时将自动安装。Windows 下载官方便携包，Linux 或 macOS 使用系统包管理器，可能需要系统授权。",true)) return;
        start(number,key);
    }

    private void start(String number,String key) {
        disable();
        int current = generation;
        address.setText("正在检查 PHP 环境…");
        render(true);
        var hash = options.getProperty("admin");
        var task = new Task<PanelHost>() {
            String secret;
            @Override protected PanelHost call() throws Exception {
                secret = key.isEmpty() ? hash : PanelHost.passwordHash(key);
                var panel = new PanelHost(data,new InetSocketAddress(bindAddress,Integer.parseInt(number)),secret,controls,message -> {
                    if (generation!=current) throw new java.util.concurrent.CancellationException();
                    updateMessage(message);
                });
                synchronized (ServerSettings.this) {
                    if (generation!=current) panel.close();
                    else starting=panel;
                }
                return panel;
            }
        };
        task.messageProperty().addListener((obs,old,value) -> address.setText(value));
        task.setOnSucceeded(e -> {
            if (disposed || generation!=current) return;
            starting = null;
            host = task.getValue();
            options.setProperty("admin",task.secret);
            set("port",Integer.toString(host.port()));
            render(false);
            notifications.post("远程访问已开启 · " + host.addresses().getFirst(),Notifications.Kind.SUCCESS);
        });
        task.setOnFailed(e -> {
            if (disposed || generation!=current) return;
            render(false);
            warn("远程访问已关闭，启动失败：" + VanillaDownloadPage.message(task.getException()));
        });
        Thread.startVirtualThread(task);
    }

    private synchronized void disable() {
        generation++;
        if (starting != null) starting.close();
        starting = null;
        if (host != null) host.close();
        host = null;
        render(false);
    }

    void dispose() { disposed = true; disable(); alerts.close(); }
}
