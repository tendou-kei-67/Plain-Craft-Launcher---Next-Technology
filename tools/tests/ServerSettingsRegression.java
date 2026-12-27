package io.pclnt.ui;

import io.pclnt.server.PanelHost;
import javafx.application.Platform;
import javafx.scene.*;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.stage.Stage;
import java.nio.file.*;
import java.net.InetSocketAddress;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;

public class ServerSettingsRegression {
    static BorderPane root;
    static LocalServerPage page;
    static Stage stage;
    static final List<String> ids=List.of("desktop","normal","unexpected","crash","players","errors","memory","cpu","lag");
    static void check(boolean ok,String message) { if(!ok) throw new AssertionError(message); }
    static <T> T fx(Callable<T> work) throws Exception {
        var task = new FutureTask<>(work);
        Platform.runLater(task);
        return task.get(8,TimeUnit.SECONDS);
    }
    static void until(BooleanSupplier condition) throws Exception {
        for(int i=0;i<120;i++) {
            if (fx(() -> {root.applyCss(); root.layout(); return condition.getAsBoolean();})) return;
            Thread.sleep(70);
        }
        throw new AssertionError("timeout: "+fx(() -> root.lookupAll(".pcl-dialog-button").toString()));
    }
    static CheckBox box(String id){ return (CheckBox)root.lookup("#"+id); }
    static void expected(String... selected) {
        for(String id:ids) check(box(id).isSelected()==List.of(selected).contains(id),"wrong state "+id);
    }
    static Button dialog(String text) {
        return root.lookupAll(".pcl-dialog-button").stream().map(n->(Button)n)
            .filter(b->b.getText().equals(text)&&!b.isDisabled()).findFirst().orElse(null);
    }
    static void click(String text) throws Exception {
        until(()->dialog(text)!=null);
        Thread.sleep(300);
        Platform.runLater(()->dialog(text).fire());
        Thread.sleep(350);
    }
    static void importFrom(int port,String password,boolean first) throws Exception {
        Platform.runLater(()->((Button)root.lookup("#importserveronline")).fire());
        until(()->root.lookup("#pcl-dialog-overlay .password-field")!=null);
        fx(()->{
            for (var n:root.lookup("#pcl-dialog-overlay").lookupAll(".text-field")) {
                var f=(TextField)n;
                f.setText(f instanceof PasswordField ? password : f.getText().equals("8080")? Integer.toString(port):"127.0.0.1");
            }
            return null;
        });
        click("连接");
        if (first) click("确定");
        until(()->dialog("全部添加")!=null);
        if(first) fx(()->{
            var rows=root.lookup("#pcl-dialog-overlay").lookupAll(".check-box");
            check(rows.size()==2,"remote entries");
            ((CheckBox)rows.iterator().next()).fire();
            return null;
        });
        click(first?"添加所选":"全部添加");
        until(()->root.lookup("#rows1").lookupAll(".server-row").size()==(first?1:2));
    }
    static void tab(int i) {
        var sidebar=(VBox)root.lookup("#serverSidebar");
        ((ToggleButton)sidebar.getChildren().get(i).lookup(".toggle-button")).fire();
    }
    static void load(Path dir) throws Exception {
        page=new LocalServerPage(dir,new Notifications(root,new Button()),s->{});
        root.setCenter(page.view());
        tab(1);
    }
    static void checkDelivery() throws Exception {
        var config = new Properties();
        config.setProperty("unexpected","true");
        config.setProperty("crash","true");
        var frame = fx(BorderPane::new);
        var alerts = fx(()->new ServerAlerts(config,new Notifications(frame,new Button())));
        var history = fx(()->((ScrollPane)frame.lookup(".notification-scroll")).getContent());
        var opened = new ArrayList<ServerAlerts.Target>();
        alerts.onOpen(opened::add);
        try {
            alerts.exit("s","A",0,true);
            alerts.exit("s","B",0,false);
            alerts.exit("s","C",1,false);
            check(fx(()->history.lookupAll(".notification-entry").size())==2,"unexpected and crash alerts");
            config.setProperty("crash","false");
            alerts.exit("s","D",1,false);
            check(fx(()->history.lookupAll(".notification-entry").size())==2,"disabled alert");
            for (String host : List.of("cpu","memory")) {
                check(ServerAlerts.target("a",host).equals(new ServerAlerts.Target("",ServerAlerts.Destination.LIST)),host);
            }
            for (String failure : List.of("errors","unexpected","crash"))
                check(ServerAlerts.target("a",failure).destination()==ServerAlerts.Destination.CONSOLE,failure);
            check(ServerAlerts.target("a","players").destination()==ServerAlerts.Destination.PLAYERS,"players");
            check(ServerAlerts.target("a","lag").destination()==ServerAlerts.Destination.LOAD,"lag");
            config.setProperty("normal","true");
            alerts.started("first","相同名称");
            alerts.started("second","相同名称");
            fx(()->{
                var entries = ((VBox)history).getChildren();
                for (int i : List.of(1,0,2)) {
                    entries.get(i).fireEvent(new javafx.scene.input.MouseEvent(javafx.scene.input.MouseEvent.MOUSE_CLICKED,
                            0,0,0,0,javafx.scene.input.MouseButton.PRIMARY,1,false,false,false,false,
                            false,false,false,false,false,true,null));
                }
                check(opened.equals(List.of(new ServerAlerts.Target("first",ServerAlerts.Destination.INFO),
                        new ServerAlerts.Target("second",ServerAlerts.Destination.INFO),
                        new ServerAlerts.Target("s",ServerAlerts.Destination.CONSOLE))),"wrong server or destination "+opened);
                return null;
            });
        } finally { alerts.close(); }
    }
    @SuppressWarnings("unchecked")
    public static void main(String[] args) throws Exception {
        var dir=Files.createTempDirectory(Path.of("target"),"settings-ui-").toAbsolutePath();
        System.setProperty("pclnt.dataDir",dir.toString());
        Platform.startup(()->Platform.setImplicitExit(false));
        try {
            checkDelivery();
            fx(()->{
                root=new BorderPane();
                root.setId("frame");
                root.getStyleClass().add("launcher");
                var scene=new Scene(root,864,466);
                scene.getStylesheets().add(LauncherController.class.getResource("launcher.css").toString());
                stage=new Stage();
                stage.setScene(scene);
                load(dir);
                return null;
            });
            until(()->box("remoteEnabled")!=null);
            fx(()->{
                check(!box("remoteEnabled").isSelected(),"default off");
                for(String id:List.of("remotePort","remotePassword","applyRemote","copyAddress","allowHttp","webBackground"))
                    check(root.lookup("#"+id).isDisabled(),"lock "+id);
                check(!box("allowHttp").isSelected() && box("allowHttp").getLayoutX()>box("remoteEnabled").getLayoutX(),"HTTP box position and default");
                var level=(ComboBox<String>)root.lookup("#level");
                check(level.getItems().equals(List.of("高","中","低","关闭","自定义")),"five levels");
                level.setValue("高"); expected(ids.toArray(String[]::new));
                level.setValue("中"); expected("crash","unexpected","memory","cpu","errors","players");
                level.setValue("低"); expected("crash","unexpected","memory");
                box("players").fire();
                check(level.getValue().equals("自定义"),"custom");
                level.setValue("关闭"); expected();
                level.setValue("自定义"); expected("crash","unexpected","memory","players");
                check(level.getTooltip()!=null && box("normal").getTooltip()!=null,"help on");
                box("beginner").fire();
                check(level.getTooltip()==null && box("normal").getTooltip()==null,"help off");
                return null;
            });
            Platform.runLater(()->box("remoteEnabled").fire());
            until(()->root.lookup("#pcl-dialog-overlay .password-field")!=null);
            fx(()->{
                check(dialog("确定")==null,"reject empty password");
                ((PasswordField)root.lookup("#pcl-dialog-overlay .password-field")).setText("test-only-password");
                return null;
            });
            click("确定"); click("取消");
            var confirmed=new java.util.concurrent.atomic.AtomicBoolean();
            Runnable warning=()->PclDialogs.delayedWarning(root,"确认关闭强制 HTTPS？","测试兼容模式",10,()->confirmed.set(true));
            Platform.runLater(warning);
            click("取消");
            check(!confirmed.get(),"cancel countdown");
            long start=System.nanoTime();
            Platform.runLater(warning);
            until(()->dialog("取消")!=null);
            fx(()->{
                check(dialog("确定")==null,"initial countdown");
                root.fireEvent(new javafx.scene.input.KeyEvent(javafx.scene.input.KeyEvent.KEY_PRESSED,"","",
                        javafx.scene.input.KeyCode.ENTER,false,false,false,false));
                return null;
            });
            Thread.sleep(8000);
            check(!confirmed.get()&&fx(()->dialog("取消")!=null && dialog("确定")==null),"enter cannot bypass countdown");
            until(()->dialog("确定")!=null);
            check(System.nanoTime()-start>=TimeUnit.SECONDS.toNanos(10),"wait ten seconds");
            click("确定");
            check(confirmed.get(),"explicit confirmation");
            System.out.println("HTTP checkbox, cancellation, Enter lock and ten-second confirmation OK");
            fx(()->{
                check(!box("remoteEnabled").isSelected() && root.lookup("#remotePort").isDisabled(),"cancelled");
                page.dispose(); load(dir); return null;
            });
            until(()->box("remoteEnabled")!=null);
            fx(()->{
                expected("crash","unexpected","memory","players");
                check(!box("beginner").isSelected(),"saved preferences");
                box("beginner").fire();
                tab(0); return null;
            });
            until(()->root.lookup("#importserveronline")!=null);
            check(fx(()->((Button)root.lookup("#importServer")).getTooltip()!=null),"live tooltip");
            System.out.println("Notification levels, help, lock, cancellation, persistence OK");
            var pw=UUID.randomUUID().toString();
            var items=List.of(new PanelHost.Item(UUID.randomUUID().toString(),"A","Paper","1",25565,"未开启"),
                    new PanelHost.Item(UUID.randomUUID().toString(),"B","Paper","2",25566,"未开启"));
            var controls=new PanelHost.Controls() {
                public List<PanelHost.Item> list(){return items;}
                public List<String> tail(String id){return List.of();}
                public boolean action(String id,String command){return false;}
            };
            try(var host=new PanelHost(dir,new InetSocketAddress("127.0.0.1",0),PanelHost.passwordHash(pw),controls,System.out::println)) {
                importFrom(host.port(),pw,true);
                importFrom(host.port(),pw,false);
                check(!Files.readString(dir.resolve("remote-servers.json")).contains(pw),"password leak");
            }
            System.out.println("Remote connection, certificate, select and add all OK");
        } finally {
            fx(()->{if(page!=null)page.dispose();return null;});
            Platform.exit();
        }
    }
}
