package io.pclnt.ui;

import io.pclnt.minecraft.LocalServers;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.layout.BorderPane;
import javafx.scene.image.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.jar.*;
import java.util.zip.ZipEntry;
import java.util.function.BooleanSupplier;
import java.awt.image.BufferedImage;
import javax.imageio.ImageIO;

public class ServerDetailRegression {
    public static class Core {
        public static void main(String[] args)throws Exception {
            Files.writeString(Path.of("started"),"1",StandardOpenOption.CREATE,StandardOpenOption.APPEND);
            while(Files.exists(Path.of("hold")))Thread.sleep(50);
            Class.forName("net.fabricmc.loader.api.FabricLoader");
            if (!Files.exists(Path.of("probe-only")))
                System.out.println("[Server thread/INFO]: Done (1.05s)! For help, type \"help\"");
            System.out.println("[Server thread/INFO]: Alex joined the game");
            System.out.println("[Server thread/INFO]: <Alex> hello");
            System.out.println("[Server thread/WARN]: Warning example");
            System.out.println("[Server thread/ERROR]: Error example");
            var in=new BufferedReader(new InputStreamReader(System.in));
            for(String s;(s=in.readLine())!=null;){
                if (s.equals("stop")){ Files.writeString(Path.of("stopped"),"1");return; }
                Files.writeString(Path.of("command"),s);
                if(s.equals("save-all flush"))System.out.println("[Server thread/INFO]: Saved the game");
                System.out.println("Received "+s);
            }
        }
    }
    static void core(Path jar)throws Exception{
        // A small API fixture exercises the Java 8 probe inside the launched JVM without a network or world.
        Path api=jar.getParent().resolve("FabricLoader.java");
        Files.writeString(api,"""
            package net.fabricmc.loader.api;
            public class FabricLoader {
                public static FabricLoader getInstance(){return new FabricLoader();}
                public FabricLoader getGameInstance(){return this;}
                public int method_3780(){return (int)(System.currentTimeMillis()/50);}
                public FabricLoader method_3760(){return this;}
                public java.util.List<FabricLoader> method_14571(){
                    var a=new FabricLoader();a.field_13967=28;
                    var b=new FabricLoader();b.field_13967=56;
                    return java.util.List.of(a,b);
                }
                public int field_13967;
            }
            """);
        check(javax.tools.ToolProvider.getSystemJavaCompiler().run(null,null,null,"-d",jar.getParent().toString(),api.toString())==0,"fixture");
        var manifest=new Manifest();
        manifest.getMainAttributes().putValue("Manifest-Version","1.0");
        manifest.getMainAttributes().putValue("Main-Class",Core.class.getName());
        manifest.getMainAttributes().putValue("Implementation-Title","Paper");
        var name=Core.class.getName().replace('.','/')+".class";
        try(var out=new JarOutputStream(Files.newOutputStream(jar),manifest);var input=Core.class.getResourceAsStream("/"+name)){
            out.putNextEntry(new ZipEntry(name));input.transferTo(out);
            String loader="net/fabricmc/loader/api/FabricLoader.class";
            out.putNextEntry(new ZipEntry(loader));Files.copy(jar.getParent().resolve(loader),out);
        }
    }
    static <T>T fx(Callable<T> c)throws Exception{
        var future=new FutureTask<>(c);Platform.runLater(future);return future.get(12,TimeUnit.SECONDS);
    }
    static void until(BooleanSupplier test)throws Exception{
        for(int i=0;i<160;i++){if(fx(test::getAsBoolean))return;Thread.sleep(100);}
        throw new AssertionError("timed out");
    }
    static void check(boolean value,String msg){if(!value)throw new AssertionError(msg);}
    static BorderPane frame;
    static LocalServerPage page;
    static ServerData state;
    static Button btn(String id){return (Button)frame.lookup("#"+id);}
    static String label(String id){return ((Label)frame.lookup("#"+id)).getText();}
    static Button dialog(String text) {
        return frame.lookupAll(".pcl-dialog-button").stream().map(Button.class::cast)
                .filter(b->b.getText().equals(text) && !b.isDisabled()).findFirst().orElse(null);
    }
    static void click(String text)throws Exception{
        until(()->{frame.applyCss();frame.layout();return dialog(text)!=null;});
        Thread.sleep(300);
        Platform.runLater(()->dialog(text).fire());
        Thread.sleep(300);
    }
    static void forced(String id, boolean accept)throws Exception {
        fx(()->{btn(id).fire();return null;});
        until(()->javafx.stage.Window.getWindows().stream().anyMatch(ContextMenu.class::isInstance));
        Platform.runLater(()->{
            var menu=javafx.stage.Window.getWindows().stream().filter(ContextMenu.class::isInstance)
                    .map(ContextMenu.class::cast).findFirst().orElseThrow();
            menu.hide();
            menu.getItems().getFirst().fire();
        });
        click(accept?"确定":"取消");
    }

    static void grades() {
        long gib=1024*1024*1024L;
        int[] ram={8,16,32,64,96},limit={20,30,50,80,100};
        for(int i=0;i<ram.length;i++)check(ServerMetrics.playerLimit(ram[i]*gib)==limit[i],"RAM threshold");
        int[] full={300,280,212,150,100,0};
        double[] low={20,18,15.5,13,14,6};
        String[] grades={"稳定","较为稳定","较小波动","较大波动","卡顿","十分卡顿"};
        for(int n=0;n<grades.length;n++){
            var points=new ArrayList<ServerMetrics.Sample>();
            for(int i=0;i<300;i++)points.add(new ServerMetrics.Sample(i*1000L,0,0,0,i<full[n]?20:low[n],2));
            check(ServerMetrics.grade(points).equals(grades[n]),grades[n]);
        }
    }
    static void capture(int w,int h,boolean dark)throws Exception{
        fx(()->{
            frame.pseudoClassStateChanged(javafx.css.PseudoClass.getPseudoClass("dark"),dark);
            frame.resize(w,h);
            frame.applyCss();frame.layout();
            var image=frame.snapshot(null,null);
            int width=(int)image.getWidth(),height=(int)image.getHeight();
            var output=new BufferedImage(width,height,BufferedImage.TYPE_INT_ARGB);
            int[] buffer=new int[width*height];
            image.getPixelReader().getPixels(0,0,width,height,PixelFormat.getIntArgbInstance(),buffer,0,width);
            output.setRGB(0,0,width,height,buffer,0,width);
            ImageIO.write(output,"png",Path.of("target","server-check","details-"+w+".png").toFile());
            return null;
        });
    }
    public static void main(String[] args)throws Exception {
        grades();
        Path data=Files.createTempDirectory(Path.of("target"),"detail-ui-").toAbsolutePath();
        System.setProperty("pclnt.dataDir",data.toString());
        Path root=Files.createDirectory(data.resolve("生存服务器"));
        core(root.resolve("Paper.jar"));
        Files.writeString(root.resolve("server.properties"),"# keep\nmotd=旧名称\nserver-port=25568\nmax-players=10\nonline-mode=true\n");
        var server=new LocalServers(data).add(root);
        Platform.startup(()->Platform.setImplicitExit(false));
        try{
            fx(()->{
                frame=new BorderPane();frame.setId("frame");
                frame.getStyleClass().add("launcher");frame.setStyle("-blue:#1370f3; -fx-background-color:#eef3f8;");
                page=new LocalServerPage(data,new Notifications(frame,new Button()),s->{});
                frame.setCenter(page.view());
                var scene=new Scene(frame,864,466);
                new javafx.stage.Stage().setScene(scene);
                scene.getStylesheets().add(LauncherController.class.getResource("launcher.css").toString());
                frame.applyCss();frame.layout();return null;
            });
            until(()->!btn("importServer").isDisabled());
            fx(()->{
                state=page.data(server);
                frame.setCenter(page.detail(server,name->{}));
                frame.applyCss();frame.layout();
                check(label("address").equals("127.0.0.1:25568"),"address");
                check(label("uptime").equals("未启动"),"uptime");
                check(label("version").endsWith(" · Java"),"edition");
                check(((TextField)frame.lookup("#command")).getPromptText().equals("输入命令、Enter发送"),"prompt");
                var tps=(Label)frame.lookup("#tps");
                for(boolean dark:List.of(true,false)) {
                    frame.pseudoClassStateChanged(javafx.css.PseudoClass.getPseudoClass("dark"),dark);
                    var colors=new HashSet<javafx.scene.paint.Paint>();
                    for(String grade:List.of("稳定","较为稳定","较小波动","较大波动","卡顿","十分卡顿")){
                        ServerDetailPage.showGrade(tps,grade);
                        frame.applyCss();
                        check(tps.getFont().getStyle().toLowerCase().contains("bold")&&colors.add(tps.getTextFill()),"TPS style: "+grade);
                    }
                }
                ServerDetailPage.showGrade(tps,"—");
                check(btn("mods").getText().contains("插件"),"plugins");
                return null;
            });
            fx(()->{
                ServerAdminPage.reveal(frame.getCenter(),ServerAlerts.Destination.PLAYERS);
                return null;
            });
            until(()->frame.lookup("#playerList")!=null);
            fx(()->{
                ServerAdminPage.reveal(frame.getCenter(),ServerAlerts.Destination.CONSOLE);
                return null;
            });
            until(()->frame.lookup("#consoleCard")!=null &&
                    frame.lookup("#consoleCard").getPseudoClassStates().contains(CardHover.ALERT_TARGET));
            fx(()->{
                check(((ScrollPane)frame.lookup(".section-scroll")).getVvalue()>.5,"console scroll");
                ServerAdminPage.reveal(frame.getCenter(),ServerAlerts.Destination.LOAD);
                return null;
            });
            fx(()->{
                check(((ScrollPane)frame.lookup(".section-scroll")).getVvalue()<.01,"load scroll");
                check(frame.lookup("#loadCard").getPseudoClassStates().contains(CardHover.ALERT_TARGET),"load highlight");
                check(!frame.lookup("#consoleCard").getPseudoClassStates().contains(CardHover.ALERT_TARGET),"stale highlight");
                return null;
            });
            state.edit("motd","新欢迎语 #1 = 你好\\world");
            state.edit("max-players","75");
            check(state.maxPlayers==75 && state.motd.equals("新欢迎语 #1 = 你好\\world") && Files.readString(state.config).contains("# keep"),"properties");
            check(ServerData.parseAddress("mc.example.org",25568).equals("mc.example.org:25568"),"domain");
            check(ServerData.parseAddress("::1",25568).equals("[::1]:25568"),"IPv6");
            check(!ServerData.validName("test*bad")&&!ServerData.validMotd("x\nop"),"validation");
            check(ServerConsole.suggestions("/ga",Set.of()).contains("/gamemode"),"suggest");
            check(ServerConsole.suggestions("/time s",Set.of()).contains("/time set"),"argument");
            check(ServerConsole.suggestions("/tp A",Set.of("Alex")).contains("/tp Alex"),"player");
            state.save(Map.of("name","我的生存服","address","mc.example.org:25568"));
            check(page.list().getFirst().name().equals("我的生存服"),"panel name");
            Files.createFile(root.resolve("probe-only"));
            fx(()->{
                btn("toggle").fire();
                check(btn("toggle").getText().equals("开启中") && btn("toggle").getGraphic() instanceof ServerStartGraphic
                        && btn("toggle").isDisabled() && btn("restart").isDisabled(),"starting");
                check(!btn("toggleMenu").isDisabled() && !btn("restartMenu").isDisabled(),"force menus");
                return null;
            });
            check(page.list().getFirst().state().equals("启动中"),"panel starting");
            capture(865,466,false);
            until(()->state.metrics.latest!=null && state.metrics.latest.heap()>0 && state.metrics.latest.players()==2
                    && state.metrics.latest.tps()>0 && state.metrics.latency==42);
            check(fx(()->!btn("toggle").isDisabled() && label("status").equals("开启")),"probe ready");
            Files.delete(root.resolve("probe-only"));
            fx(()->{((TextField)frame.lookup("#command")).setText("/say hello");btn("send").fire();return null;});
            until(()->Files.exists(root.resolve("command")));
            check(Files.readString(root.resolve("command")).equals("say hello"),"command");
            Platform.runLater(()->{
                ((TextField)frame.lookup("#command")).setText("/op Alex");
                btn("send").fire();
            });
            until(()->{
                check(frame.lookup("#pcl-dialog-overlay .password-field")==null,"local management requested a password");
                try{return Files.readString(root.resolve("command")).equals("op Alex");}
                catch(IOException ex){return false;}
            });
            var commands=Map.of("tp","tp Alex Alex","ban","ban Alex test","unban","pardon Alex","kick","kick Alex test",
                    "gamemode","gamemode creative Alex","op","op Alex","deop","deop Alex");
            for(var entry:commands.entrySet()){
                state.admin.execute(Map.of("op","player","target","Alex","kind",entry.getKey(),"reason","test",
                        "value",entry.getKey().equals("tp")?"Alex":"creative","minutes","60"),true);
                until(()->{try{return Files.readString(root.resolve("command")).equals(entry.getValue());}catch(IOException ex){return false;}});
            }
            try{
                state.admin.execute(Map.of("op","player","target","Alex","kind","mute"),false);
                throw new AssertionError("mute without BanHammer");
            }catch(IOException expected){check(expected.getMessage().contains("BanHammer"),"missing mod");}
            state.admin.execute(Map.of("op","player","target","Alex","kind","ban","minutes","5"),false);
            until(()->{try{return Files.readString(root.resolve("command")).equals("ban Alex");}catch(IOException ex){return false;}});
            var db=state.root.resolve("players.properties");
            var stored=new Properties();try(var input=Files.newInputStream(db)){stored.load(input);}
            check(Long.parseLong(stored.getProperty("until.ban.Alex"))>System.currentTimeMillis(),"timed ban persisted");
            stored.setProperty("until.ban.Alex","1");
            try(var output=Files.newOutputStream(db)){stored.store(output,null);}
            new ServerPlayers(state.admin).tick();
            until(()->{try{return Files.readString(root.resolve("command")).equals("pardon Alex");}catch(IOException ex){return false;}});
            var mods=Files.createDirectories(root.resolve("mods"));
            try(var zip=new JarOutputStream(Files.newOutputStream(mods.resolve("renamed.jar")))){
                zip.putNextEntry(new ZipEntry("fabric.mod.json"));zip.write("{\"id\":\"banhammer\"}".getBytes());
            }
            state.admin.players.detectMods();
            state.admin.execute(Map.of("op","player","target","Alex","kind","mute","minutes","10","reason","test"),true);
            until(()->{try{return Files.readString(root.resolve("command")).equals("tempmute Alex 10m test");}catch(IOException ex){return false;}});
            state.admin.execute(Map.of("op","player","target","Alex","kind","unmute"),false);
            until(()->{try{return Files.readString(root.resolve("command")).equals("unmute Alex");}catch(IOException ex){return false;}});
            state.admin.execute(Map.of("op","backup"),false);
            until(()->{try{return Files.readString(root.resolve("command")).equals("save-on");}catch(IOException ex){return false;}});
            check(!state.admin.backups.list().isEmpty(),"online backup");
            Thread.sleep(Long.getLong("test.duration",1600L));
            capture(864,466,false);
            capture(1120,760,false);
            capture(700,820,true);
            check(!state.metrics.read(0,System.currentTimeMillis()).isEmpty(),"history");
            check(state.metrics.mask()==3 && state.metrics.seconds()==60 && state.metrics.interval()==1,"graph defaults");
            Platform.runLater(()->btn("chartSettings").fire());
            until(()->dialog("往期记录")!=null);
            fx(()->{
                for(var node:frame.lookup("#pcl-dialog-overlay").lookupAll(".check-box")) {
                    var box=(CheckBox)node;
                    if(!box.isSelected())box.fire();
                }
                return null;
            });
            click("确定");
            until(()->state.metrics.mask()==31);
            Platform.runLater(()->btn("chartSettings").fire());
            click("往期记录");
            until(()->frame.lookup("#pcl-dialog-overlay .table-view")!=null);
            click("确定");
            Platform.runLater(()->btn("editMax").fire());
            until(()->frame.lookup("#pcl-dialog-overlay .text-field")!=null);
            fx(()->{((TextField)frame.lookup("#pcl-dialog-overlay .text-field")).setText("500");return null;});
            click("确定");click("取消");
            check(state.maxPlayers==75,"cancel RAM warning");
            fx(()->{btn("restart").fire();return null;});
            until(()->{try{return Files.size(root.resolve("started"))>=2;}catch(Exception e){return false;}});
            check(Files.exists(root.resolve("stopped")),"restart order");
            until(()->label("status").equals("开启"));
            fx(()->{
                var stage=(javafx.stage.Stage)frame.getScene().getWindow();
                stage.setOpacity(0);stage.setWidth(900);stage.setHeight(800);
                stage.show();
                frame.applyCss();frame.layout();
                var field=(TextField)frame.lookup("#command");
                field.setText("/");
                for(var key: List.of(javafx.scene.input.KeyCode.DOWN,javafx.scene.input.KeyCode.TAB))
                    field.fireEvent(new javafx.scene.input.KeyEvent(javafx.scene.input.KeyEvent.KEY_PRESSED,"","",key,false,false,false,false));
                check(field.getText().equals("/list "),"keyboard completion: "+field.getText());
                field.clear();
                return null;
            });
            forced("toggleMenu",false);
            check(fx(()->page.active()),"cancel force stop");
            Files.createFile(root.resolve("hold"));
            forced("restartMenu",true);
            until(()->{try{return Files.size(root.resolve("started"))>=3;}catch(Exception e){return false;}});
            until(()->label("status").equals("正在启动"));
            forced("restartMenu",true);
            until(()->{try{return Files.size(root.resolve("started"))>=4;}catch(Exception e){return false;}});
            forced("toggleMenu",true);
            until(()->!page.active() && label("uptime").equals("未启动"));
            Files.delete(root.resolve("hold"));
            fx(()->{btn("toggle").fire();return null;});
            until(()->label("status").equals("开启"));
            fx(()->{btn("toggle").fire();return null;});
            until(()->!page.active() && label("uptime").equals("未启动"));
            System.out.println("Server detail, metrics, commands, configuration, history and restart OK");
        }finally{
            fx(()->{if(page!=null)page.dispose();return null;});Platform.exit();
        }
    }
}
