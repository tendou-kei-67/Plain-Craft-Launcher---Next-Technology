package io.pclnt.ui;

import io.pclnt.minecraft.LocalServerProcess;
import java.util.*;
import java.util.function.Supplier;
import javafx.application.Platform;
import javafx.scene.control.*;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.KeyCode;
import javafx.scene.paint.Color;
import javafx.stage.Popup;

final class ServerConsole {
    private static final List<String> COMMANDS=List.of(("help list say tell msg me time weather difficulty gamemode " +
            "gamerule give effect enchant experience spawnpoint setworldspawn locate seed tp teleport kill summon " +
            "clear setblock fill execute advancement title playsound particle scoreboard team tag function data " +
            "worldborder bossbar datapack forceload schedule tick debug whitelist op deop kick ban ban-ip " +
            "banlist pardon pardon-ip save-all save-off save-on stop reload tps mspt version plugins").split(" "));
    private static final Map<String,String> ARGUMENTS=Map.ofEntries(
            Map.entry("gamemode","survival creative adventure spectator"),
            Map.entry("difficulty","peaceful easy normal hard"),
            Map.entry("weather","clear rain thunder"),Map.entry("time","set add query"),
            Map.entry("time set","day noon night midnight"),Map.entry("time query","day daytime gametime"),
            Map.entry("whitelist","add remove on off list reload"),Map.entry("save-all","flush"),
            Map.entry("gamerule","keepInventory doDaylightCycle doMobSpawning doWeatherCycle mobGriefing showDeathMessages"),
            Map.entry("tick","query rate freeze unfreeze step sprint"),Map.entry("effect","give clear"));
    private final TextField input;
    private final ListView<String> output;
    private final ListView<String> choices=new ListView<>();
    private final Popup popup=new Popup();
    private final ServerData data;
    private final Supplier<LocalServerProcess> session;
    private final Supplier<List<String>> log;
    private final Notifications notifications;
    private boolean editing;
    private final List<String> recent=new ArrayList<>();
    private int cursor;
    private boolean follow=true;
    private List<String> previous=List.of();

    ServerConsole(TextField input,ListView<String> output,Button send,ServerData data,
                  Supplier<LocalServerProcess> session,Supplier<List<String>> log,Notifications notifications) {
        this.input=input;this.output=output;this.data=data;this.session=session;this.log=log;this.notifications=notifications;
        output.setPlaceholder(new Label("服务器启动后，控制台输出将显示在这里"));
        output.setCellFactory(v->new ListCell<>(){
            @Override protected void updateItem(String line,boolean empty){
                super.updateItem(line,empty);
                setText(empty?null:line);
                setStyle(empty?"":"-fx-text-fill: #"+color(line).toString().substring(2,8)+";");
            }
        });
        output.setOnScroll(e->{if(e.getDeltaY()>0)follow=false;});
        output.addEventFilter(KeyEvent.KEY_PRESSED,e->{
            if (e.getCode()==KeyCode.END) { follow=true;output.scrollTo(output.getItems().size()-1); }
            if (e.isShortcutDown() && e.getCode()==KeyCode.C && output.getSelectionModel().getSelectedItem()!=null){
                var clipboard=new javafx.scene.input.ClipboardContent();
                clipboard.putString(output.getSelectionModel().getSelectedItem());
                javafx.scene.input.Clipboard.getSystemClipboard().setContent(clipboard);
            }
        });
        choices.setFixedCellSize(25);
        choices.setPrefWidth(280);
        choices.setFocusTraversable(false);
        choices.setOnMouseClicked(e->complete());
        popup.getContent().add(choices);
        popup.setAutoHide(true);
        popup.setHideOnEscape(true);
        input.textProperty().addListener((obs,old,value)->{
            if(editing)return;
            cursor=recent.size();
            suggest(value);
        });
        input.addEventFilter(KeyEvent.KEY_PRESSED,this::key);
        input.setOnAction(e->send());
        send.setOnAction(e->send());
        send.disableProperty().bind(input.disabledProperty().or(input.textProperty().isEmpty()));
        input.disabledProperty().addListener((o,old,value)->{if(value)popup.hide();});
    }

    static Color color(String line) {
        String s=line.toLowerCase(Locale.ROOT);
        if(s.matches(".*<[^>]{1,40}>\\s.*")||s.contains("[chat]"))return Color.web("#72df98");
        if(s.matches(".*(\\berror\\b|\\bfatal\\b|exception[: ]|\\berror:).*"))return Color.web("#ff7777");
        if(s.matches(".*\\bwarn(ing)?\\b.*"))return Color.web("#ffda68");
        if(s.contains("joined the game")||s.contains("left the game")||s.contains("player connected:")||s.contains("player disconnected:"))
            return Color.web("#6ab2ff");
        return Color.WHITE;
    }

    void update(boolean enabled) {
        input.setDisable(!enabled);
        List<String> lines=log.get();
        if(lines.equals(previous))return;
        boolean atBottom=follow || output.lookupAll(".scroll-bar").stream().anyMatch(n->n instanceof ScrollBar bar
                && bar.getOrientation()==javafx.geometry.Orientation.VERTICAL && bar.getValue()>=bar.getMax()-.001);
        int shared=Math.min(lines.size(),previous.size());
        while(shared>0 && !previous.subList(previous.size()-shared,previous.size()).equals(lines.subList(0,shared)))shared--;
        if(shared<previous.size())output.getItems().remove(0,previous.size()-shared);
        output.getItems().addAll(lines.subList(shared,lines.size()));
        previous=lines;
        if(atBottom && !lines.isEmpty()){output.scrollTo(lines.size()-1);follow=true;}
    }

    static List<String> suggestions(String text,Set<String> names) {
        if(text.isEmpty())return List.of();
        String raw=text.startsWith("/")?text.substring(1):text;
        String prefix=raw.substring(0,raw.lastIndexOf(' ')+1);
        String partial=raw.substring(prefix.length()).toLowerCase(Locale.ROOT);
        String head=prefix.trim().toLowerCase(Locale.ROOT);
        List<String> options;
        if(prefix.isEmpty())options=COMMANDS;
        else if(ARGUMENTS.containsKey(head))options=List.of(ARGUMENTS.get(head).split(" "));
        else if(head.startsWith("gamerule "))options=List.of("true","false");
        else if(head.matches("op|deop|msg|tell|kick|ban|whitelist (add|remove)|give|clear|tp|teleport|kill|gamemode \\w+|effect (give|clear)")) {
            options=new ArrayList<>(names);
            if(!head.matches("op|deop|ban|whitelist .*"))options.addAll(List.of("@a","@p","@r","@s"));
        } else return List.of();
        return options.stream().filter(s->s.toLowerCase(Locale.ROOT).startsWith(partial)).map(s->"/"+prefix+s).toList();
    }

    private void suggest(String text) {
        var items=suggestions(text,data.metrics.names);
        if(items.isEmpty() || input.getScene()==null || input.getScene().getWindow()==null || !input.getScene().getWindow().isShowing()) {
            popup.hide();return;
        }
        var pos=input.localToScreen(input.getBoundsInLocal());
        if(pos==null)return;
        choices.getItems().setAll(items);
        choices.getSelectionModel().selectFirst();
        choices.scrollTo(0);
        double height=Math.min(6,items.size())*25+4;
        choices.setPrefHeight(height);
        if(!popup.isShowing())popup.show(input,pos.getMinX(),pos.getMinY()-height-4);
        else popup.setY(pos.getMinY()-height-4);
    }

    private void key(KeyEvent e) {
        var key=e.getCode();
        if(key==KeyCode.ESCAPE && popup.isShowing()){popup.hide();e.consume();return;}
        if(key==KeyCode.TAB && popup.isShowing()){complete();e.consume();return;}
        if(key!=KeyCode.UP && key!=KeyCode.DOWN)return;
        int delta=key==KeyCode.UP?-1:1;
        if(popup.isShowing()){
            int n=Math.floorMod(choices.getSelectionModel().getSelectedIndex()+delta,choices.getItems().size());
            choices.getSelectionModel().select(n);choices.scrollTo(n);
        }else if(!recent.isEmpty()){
            cursor=Math.clamp(cursor+delta,0,recent.size());
            editing=true;input.setText(cursor==recent.size()?"":recent.get(cursor));input.end();editing=false;
        }
        e.consume();
    }

    private void complete() {
        String value=choices.getSelectionModel().getSelectedItem();
        if(value==null)return;
        popup.hide();input.setText(value+" ");input.end();input.requestFocus();
    }

    java.util.function.Consumer<String> sensitive;
    private void send() {
        var child=session.get();
        String value=input.getText().strip().replaceFirst("^/","").strip();
        if(child==null||value.isBlank()||input.isDisabled())return;
        popup.hide();
        recent.add("/"+value);
        if(recent.size()>80)recent.removeFirst();
        input.clear();input.requestFocus();
        follow=true;
        String verb=value.split("\\s+",2)[0].toLowerCase(Locale.ROOT).replaceFirst("^.*:","");
        if(sensitive!=null&&!Set.of("list","help","say","tps","version","seed","time","weather","save-all").contains(verb)){
            sensitive.accept(value);
            return;
        }
        Thread.startVirtualThread(()->{
            try {child.send(value);}
            catch(Exception e){Platform.runLater(()->notifications.post("命令发送失败："+e.getMessage(),Notifications.Kind.ERROR));}
        });
    }

    void hide() { popup.hide(); }
}
