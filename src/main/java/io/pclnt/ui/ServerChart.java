package io.pclnt.ui;

import io.pclnt.ui.ServerMetrics.Sample;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import javafx.application.Platform;
import javafx.beans.binding.Bindings;
import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.geometry.Pos;
import java.io.IOException;
import javafx.scene.canvas.Canvas;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.scene.paint.Color;
import javafx.scene.shape.Rectangle;
import javafx.scene.text.Font;
import javafx.scene.text.TextAlignment;

final class ServerChart {
    private final ServerData data;
    private final ServerMetrics metrics;
    private final Label[] numbers=new Label[5];
    private final Rectangle[] dots=new Rectangle[5];
    private final Label range;
    private final StackPane plot;
    private final Canvas canvas=new Canvas();
    private final List<Sample> samples=new ArrayList<>();
    private long lastDraw;
    private Sample displayed;
    private ServerData.State displayedState;
    private int revision;
    private int currentMask,currentSeconds,currentInterval;

    ServerChart(ServerData data,StackPane plot,HBox legend,Label range) {
        this.data=data;
        this.metrics=data.metrics;
        this.plot=plot;
        this.range=range;
        legend.getChildren().clear();
        for(int i=0;i<5;i++) {
            var label=new Label(ServerMetrics.LABELS[i]);
            label.getStyleClass().add("sd-note");
            dots[i]=new Rectangle(8,3,Color.web(ServerMetrics.COLORS[i]));
            dots[i].setArcWidth(3); dots[i].setArcHeight(3);
            var heading=new HBox(4,label,dots[i]);
            heading.setAlignment(Pos.CENTER_LEFT);
            numbers[i]=new Label("—");
            numbers[i].getStyleClass().add("sd-accent");
            var box=new VBox(2,heading,numbers[i]);
            box.setPrefWidth(80);
            box.setMinWidth(0);
            HBox.setHgrow(box,Priority.ALWAYS);
            legend.getChildren().add(box);
        }
        var tip=new Tooltip();
        tip.setShowDelay(javafx.util.Duration.millis(120));
        Tooltip.install(plot,tip);
        plot.setOnMouseMoved(e->{
            long target=System.currentTimeMillis()-(long)((1-e.getX()/Math.max(plot.getWidth(),1))*metrics.seconds()*1000);
            int index=lowerBound(target);
            Sample best=index<samples.size()?samples.get(index):null;
            if(index>0 && (best==null || target-samples.get(index-1).time()<best.time()-target))
                best=samples.get(index-1);
            if(best==null || Math.abs(best.time()-target)>metrics.interval()*1500L) {
                tip.setText("此时段暂无采样。JVM 按堆上限显示，TPS 以 20 为满格，在线玩家以人数上限为满格。");
                return;
            }
            var text=new StringBuilder(DateTimeFormatter.ofPattern("MM-dd HH:mm:ss")
                    .withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(best.time())));
            for(int i=0;i<5;i++)text.append("\n").append(ServerMetrics.LABELS[i]).append("  ").append(value(i,best.get(i)));
            tip.setText(text.toString());
        });
        canvas.setManaged(false);
        canvas.widthProperty().bind(plot.widthProperty());
        canvas.heightProperty().bind(plot.heightProperty());
        canvas.widthProperty().addListener(o->draw());
        canvas.heightProperty().addListener(o->draw());
        plot.getChildren().add(canvas);
        range.textFillProperty().addListener(o->draw());
        reload();
    }

    private int lowerBound(long target) {
        int low=0,high=samples.size();
        while(low<high){
            int mid=(low+high)>>>1;
            if(samples.get(mid).time()<target)low=mid+1;
            else high=mid;
        }
        return low;
    }

    private void reload() {
        int current=++revision;
        long end=System.currentTimeMillis();
        int seconds=metrics.seconds();
        currentMask=metrics.mask();currentSeconds=seconds;currentInterval=metrics.interval();
        range.setText("最近 "+(seconds==60?"60 秒":seconds%3600==0?seconds/3600+" 小时":seconds/60+" 分钟"));
        for(int i=0;i<5;i++) dots[i].setOpacity((metrics.mask() & 1<<i)!=0?1:.25);
        Thread.startVirtualThread(()->{
            try {
                var rows=metrics.read(end-1000L*seconds,end);
                Platform.runLater(()->{
                    if (current!=revision) return;
                    samples.clear();
                    samples.addAll(rows);
                    lastDraw=0;
                    update();
                });
            } catch(Exception e){ServerData.log(e);}
        });
    }

    static String value(int index,double n) {
        if(n<0)return "—";
        return switch(index) {
            case 4 -> (int)n+" 人";
            case 3 -> String.format(Locale.ROOT,"%.2f",n);
            default -> String.format(Locale.ROOT,"%.1f%%",n);
        };
    }

    void update() {
        if(currentMask!=metrics.mask()||currentSeconds!=metrics.seconds()||currentInterval!=metrics.interval()){
            reload();return;
        }
        var last=metrics.latest;
        long now=System.currentTimeMillis();
        boolean fresh=last!=null && (samples.isEmpty()||samples.getLast().time()<last.time());
        if (fresh) samples.addLast(last);
        if(!fresh && last==displayed && displayedState==data.state.get() && now-lastDraw<metrics.interval()*1000L-100)return;
        displayedState=data.state.get();
        displayed=last;
        lastDraw=now;
        samples.subList(0,lowerBound(now-metrics.seconds()*1000L)).clear();
        for(int i=0;i<5;i++)numbers[i].setText(last==null?"—":value(i,last.get(i)));
        draw();
    }

    private void draw() {
        double w=canvas.getWidth(),h=canvas.getHeight()-16;
        if(w<50 || h<25)return;
        var g=canvas.getGraphicsContext2D();
        g.clearRect(0,0,w,h+16);
        Color ink=range.getTextFill() instanceof Color c?c:Color.GRAY;
        g.setFill(ink.deriveColor(0,1,1,.035));g.fillRect(0,0,w,h);
        g.setStroke(ink.deriveColor(0,1,1,.19));g.setLineWidth(1);
        for(int i=0;i<=12;i++) {
            double x=Math.floor((w-1)*i/12)+.5;
            g.strokeLine(x,0,x,h);
        }
        for(int i=0;i<=6;i++) {
            double y=Math.floor((h-1)*i/6)+.5;
            g.strokeLine(0,y,w,y);
        }
        long span=metrics.seconds()*1000L;
        long edge=System.currentTimeMillis()-span;
        int mask=metrics.mask();
        for (int i=0;i<5;i++) {
            if((mask & 1<<i)==0)continue;
            double full=i==3?20:i==4?Math.max(1,data.maxPlayers):100;
            Color color=Color.web(ServerMetrics.COLORS[i]);
            g.setStroke(color);
            g.setFill(color.deriveColor(0,1,1,.085));
            g.setLineWidth(1.6);
            long previous=0;
            double px=-1,py=0;
            double[] xs={0,0,0,0},ys={0,0,h,h};
            g.beginPath();
            for(var sample:samples) {
                double n=sample.get(i);
                if(n<0){previous=0;continue;}
                double x=(w-2)*(sample.time()-edge)/span+1;
                double y=1+(h-2)*(1-Math.min(1,n/full));
                long gap=sample.time()-previous;
                previous=sample.time();
                if(gap>metrics.interval()*1500L+500)g.moveTo(x,y);
                else {
                    if(x-px<.6 && sample!=samples.getLast())continue;
                    if(i==Integer.numberOfTrailingZeros(mask) && x>px){
                        xs[0]=xs[3]=px; xs[1]=xs[2]=x;
                        ys[0]=py;ys[1]=y;g.fillPolygon(xs,ys,4);
                    }
                    g.lineTo(x,y);
                }
                px=x;py=y;
            }
            g.stroke();
            if(px>0) {g.setFill(color);g.fillOval(px-2,py-2,4,4);}
        }
        g.setFont(Font.font(10));g.setFill(ink);
        g.setTextAlign(TextAlignment.LEFT);
        g.fillText("0%",0,h+13);
        g.setTextAlign(TextAlignment.RIGHT);
        g.fillText("100%",w-4,12);
        g.fillText("现在",w,h+13);
        if(samples.isEmpty()) {
            g.setTextAlign(TextAlignment.CENTER); g.setFont(Font.font(12));
            g.fillText(data.state.get()==ServerData.State.OFF?"启动服务器后显示实时负载":"正在采集数据…",w/2,h/2+4);
        }
    }

    private static TextField field(int value) {
        var field=new TextField(""+value);
        field.getStyleClass().add("account-input");field.setPrefColumnCount(5);
        return field;
    }
    private static boolean valid(TextField field,int max) {
        String s=field.getText();
        return s.matches("[1-9][0-9]{0,4}") && Integer.parseInt(s)<=max;
    }

    void settings() {
        var checks=new ArrayList<CheckBox>();
        var lines=new FlowPane(14,9);
        for(int i=0;i<5;i++){
            var c=new CheckBox(ServerMetrics.LABELS[i]);
            c.setGraphic(new Rectangle(9,4,Color.web(ServerMetrics.COLORS[i])));
            c.setSelected((metrics.mask() & 1<<i)!=0);
            AppearanceControlMotion.install(c);
            checks.add(c);lines.getChildren().add(c);
        }
        var interval=field(metrics.interval());
        var time=field(metrics.seconds()%3600==0?metrics.seconds()/3600:metrics.seconds()/60);
        var unit=new ComboBox<String>();
        unit.getItems().setAll("分钟","小时");
        unit.setValue(metrics.seconds()%3600==0?"小时":"分钟");
        var days=field(metrics.retention());
        var grid=new GridPane();grid.setHgap(12);grid.setVgap(9);
        grid.addRow(0,new Label("刷新间隔"),interval,new Label("秒（1–60）"));
        grid.addRow(1,new Label("显示最近"),time,unit,new Label("最多 24 小时"));
        grid.addRow(2,new Label("历史保留"),days,new Label("天（1–365）"));
        var history=new ButtonType("往期记录");
        var disabled=Bindings.createBooleanBinding(()->checks.stream().noneMatch(CheckBox::isSelected)
                || !valid(interval,60) || !valid(time,"小时".equals(unit.getValue())?24:1440) || !valid(days,365),
                interval.textProperty(),time.textProperty(),unit.valueProperty(),days.textProperty(),checks.get(0).selectedProperty(),
                checks.get(1).selectedProperty(),checks.get(2).selectedProperty(),checks.get(3).selectedProperty(),checks.get(4).selectedProperty());
        var result=PclDialogs.waitForForm(plot,"实时负载设置",new VBox(14,lines,grid,
                PclDialogs.caption("至少选择一条曲线。缩短保留时间后，过期记录将被清理。")),disabled,null,ButtonType.OK,history,ButtonType.CANCEL);
        if(result==history){history();return;}
        if(result!=ButtonType.OK)return;
        int mask=0;
        for(int i=0;i<5;i++)if(checks.get(i).isSelected())mask|=1<<i;
        try {
            data.save(Map.of("mask",""+mask,"interval",interval.getText(),"days",days.getText(),
                    "seconds",""+Integer.parseInt(time.getText())*("小时".equals(unit.getValue())?3600:60)));
            Thread.startVirtualThread(metrics::purge);
            reload();
        } catch(IOException e){PclDialogs.message(plot,"保存失败",e.getMessage(),true);}
    }

    private void history() {
        var date=new DatePicker(LocalDate.now());
        date.setEditable(false);
        var hour=new ComboBox<Integer>();
        for(int i=0;i<24;i++)hour.getItems().add(i);
        hour.setValue(LocalTime.now().getHour());
        var table=new TableView<Sample>();
        table.setPrefHeight(225);
        table.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        var fmt=DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneId.systemDefault());
        for(int i=-1;i<5;i++) {
            int col=i;
            var column=new TableColumn<Sample,String>(i<0?"时间":ServerMetrics.LABELS[i]);
            column.setSortable(false);
            column.setCellValueFactory(v->new ReadOnlyStringWrapper(col<0?fmt.format(Instant.ofEpochMilli(v.getValue().time())):
                    value(col,v.getValue().get(col))));
            table.getColumns().add(column);
        }
        int[] generation={0};
        Runnable load=()->{
            int n=++generation[0];
            long from=date.getValue().atTime(hour.getValue(),0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
            table.getItems().clear();
            table.setPlaceholder(new Label("正在读取…"));
            Thread.startVirtualThread(()->{
                try{
                    var records=metrics.read(from,from+3599999);
                    Platform.runLater(()->{
                        if(n!=generation[0])return;
                        table.setPlaceholder(new Label("本时段没有记录"));
                        table.getItems().setAll(records);
                        if(!records.isEmpty())table.scrollTo(records.size()-1);
                    });
                }catch(IOException e){Platform.runLater(()->table.setPlaceholder(new Label("读取失败")));}
            });
        };
        date.setOnAction(e->load.run());hour.setOnAction(e->load.run());load.run();
        var toolbar=new HBox(8,date,hour,new Label("时 · 本地时间"));
        toolbar.setAlignment(Pos.CENTER_LEFT);
        PclDialogs.waitForForm(plot,"往期负载记录",new VBox(10,toolbar,table),null,null,ButtonType.OK);
    }
}
