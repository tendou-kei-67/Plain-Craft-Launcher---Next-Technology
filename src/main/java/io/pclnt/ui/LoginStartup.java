package io.pclnt.ui;

import io.pclnt.Main;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import javafx.application.Platform;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.scene.control.CheckBox;

/** One visible per-user login entry, shared by the two settings pages. */
final class LoginStartup {
    static final LoginStartup shared = new LoginStartup(null);
    private final SimpleBooleanProperty enabled = new SimpleBooleanProperty();
    private final SimpleBooleanProperty busy = new SimpleBooleanProperty();
    private Path entry;

    LoginStartup(Path entry) { this.entry=entry; }

    private static Path location() throws IOException {
        var home=Path.of(System.getProperty("user.home"));
        if(com.sun.jna.Platform.isWindows())return WindowsLauncherShortcut.startupFile();
        if(com.sun.jna.Platform.isMac())return home.resolve("Library/LaunchAgents/io.pclnt.login.plist");
        if(com.sun.jna.Platform.isLinux()){
            String config=System.getenv("XDG_CONFIG_HOME");
            var base=config!=null && Path.of(config).isAbsolute()?Path.of(config):home.resolve(".config");
            return base.resolve("autostart/io.pclnt.login.desktop");
        }
        throw new IOException("当前系统不支持开机自启动");
    }

    void bind(CheckBox box,Path data) {
        try { if(entry==null)entry=location(); }
        catch(IOException|RuntimeException error){
            box.setDisable(true);
            ServerData.log(error);
            return;
        }
        refresh();
        box.sceneProperty().addListener((o,b,scene)->{if(scene!=null)refresh();});
        box.selectedProperty().bindBidirectional(enabled);
        box.disableProperty().bind(busy);
        box.setOnAction(event->{
            boolean on=box.isSelected();
            busy.set(true);
            Thread.startVirtualThread(()->{
                try{
                    if(on)install(data);
                    else Files.deleteIfExists(entry);
                } catch(Exception error){
                    Platform.runLater(()->{
                        ServerData.log(error);
                        if(box.getScene()!=null)PclDialogs.message(box,"无法修改开机自启动",VanillaDownloadPage.message(error),true);
                    });
                } finally {
                    Platform.runLater(()->{busy.set(false);refresh();});
                }
            });
        });
    }

    private void refresh(){
        if(!busy.get())enabled.set(Files.isRegularFile(entry,LinkOption.NOFOLLOW_LINKS));
    }

    private void install(Path data)throws Exception{
        Path source=Path.of(Main.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        Path working=Files.isDirectory(source)?Path.of("").toAbsolutePath():source.getParent();
        var args=new ArrayList<String>();
        if(System.getProperty("pclnt.dataDir")!=null)args.add("-Dpclnt.dataDir="+data.toAbsolutePath());
        if(Files.isRegularFile(source)){
            args.addAll(List.of("-jar",source.toString()));
        }else{
            // IDEA / javafx:run. Never copy IDE agents or debugging flags to the login session.
            String modules=System.getProperty("jdk.module.path","");
            if(!modules.isBlank())args.addAll(List.of("--module-path",modules,"--add-modules","ALL-MODULE-PATH"));
            args.addAll(List.of("-cp",System.getProperty("java.class.path"),Main.class.getName()));
        }
        Files.createDirectories(entry.getParent());
        if(com.sun.jna.Platform.isWindows()){
            String command;
            if(Files.isDirectory(source)){
                Files.createDirectories(data);
                var file=data.toAbsolutePath().resolve("login-java.args");
                StringBuilder content=new StringBuilder();
                for(String arg:args)content.append('"').append(arg.replace("\\","\\\\").replace("\"","\\\"")).append("\"\n");
                ServerData.replace(file,content.toString().getBytes(StandardCharsets.UTF_8));
                command="\"@"+file+"\"";
            }else command=String.join(" ",args.stream().map(arg->"\""+arg+"\"").toList());
            WindowsLauncherShortcut.create(entry,data,working,command);
            return;
        }
        args.addFirst(Path.of(System.getProperty("java.home"),"bin","java").toString());
        var text=com.sun.jna.Platform.isMac()?plist(args,working):desktop(args,working);
        ServerData.replace(entry,text.getBytes(StandardCharsets.UTF_8));
    }

    private static String xml(String s){
        return s.replace("&","&amp;").replace("<","&lt;").replace(">","&gt;");
    }

    static String plist(List<String> args,Path working){
        var text=new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<plist version=\"1.0\"><dict>\n")
                .append("<key>Label</key><string>io.pclnt.login</string>\n<key>ProgramArguments</key><array>\n");
        for(String arg:args)text.append("<string>").append(xml(arg)).append("</string>\n");
        return text.append("</array>\n<key>WorkingDirectory</key><string>").append(xml(working.toString()))
                .append("</string>\n<key>RunAtLoad</key><true/>\n</dict></plist>\n").toString();
    }

    static String desktop(List<String> args,Path working){
        var result=new StringBuilder("[Desktop Entry]\nType=Application\nName=PCL-NT\nTerminal=false\nExec=");
        var encoded=new StringJoiner(" ");
        for(String arg:args)encoded.add("\""+arg.replace("\\","\\\\").replace("\"","\\\"")
                .replace("$","\\$").replace("`","\\`").replace("%","%%")
                .replace("\\","\\\\").replace("\n","\\n").replace("\r","\\r")+"\"");
        return result.append(encoded).append("\nPath=").append(working.toString().replace("\\","\\\\")
                .replace("\n","\\n").replace("\r","\\r")).append('\n').toString();
    }
}
