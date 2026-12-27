package io.pclnt.ui;

import io.pclnt.minecraft.ModRelations;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Callable;
import java.util.function.Function;
import javafx.concurrent.Task;
import javafx.scene.Node;
import javafx.scene.control.TextField;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.VBox;

import static io.pclnt.ui.LauncherController.content;
import static io.pclnt.ui.LauncherController.label;
import static io.pclnt.ui.VanillaDownloadPage.button;

final class ModRelationsPage {
    private final Callable<ModRelations> scan;
    private final Function<io.pclnt.minecraft.LocalMods.Archive, String> displayName;
    private final Runnable goBack;
    private final VBox results = new VBox(15);
    private final TextField query = new TextField();
    private ModRelations relations;
    private Task<ModRelations> running;

    ModRelationsPage(Callable<ModRelations> scan, Function<io.pclnt.minecraft.LocalMods.Archive, String> displayName, Runnable goBack) {
        this.scan = scan;
        this.displayName = displayName;
        this.goBack = goBack;
    }

    Node view() {
        var back = button("返回上一级", () -> {
            if (running != null) running.cancel();
            goBack.run();
        });
        back.getStyleClass().add("accent-button");
        var refresh = button("刷新", this::refresh);
        for (var control : List.of(back, refresh)) control.setMinWidth(110);
        var explanation = wrap("这里概览模组间的依赖关系与内嵌结构。禁用或删除模组时会提示受影响的依赖项。", "help-row-description");
        var controls = new FlowPane(15, 7, back, refresh, explanation);
        controls.setAlignment(javafx.geometry.Pos.CENTER_LEFT);
        query.setPromptText("搜索模组：名称 / ModId / 依赖");
        query.getStyleClass().addAll("account-input", "help-search");
        query.textProperty().addListener(ignored -> render());
        var view = content(PclCard.fixedBody("", controls), PillSearch.wrap(query), results);
        view.setId("modRelationsPage");
        view.sceneProperty().addListener((obs, old, scene) -> {
            if (old != null && scene == null && running != null) running.cancel();
        });
        refresh();
        return view;
    }

    private void refresh() {
        if (running != null) running.cancel();
        relations = null;
        results.getChildren().setAll(PclCard.fixedBody("", new PclLoading("正在获取列表")));
        var task = new Task<ModRelations>() {
            @Override protected ModRelations call() throws Exception { return scan.call(); }
        };
        running = task;
        task.setOnSucceeded(event -> {
            if (running != task) return;
            running = null;
            relations = task.getValue();
            render();
        });
        task.setOnFailed(event -> {
            if (running != task) return;
            running = null;
            results.getChildren().setAll(PclCard.fixed("读取模组关系失败",
                    wrap(VanillaDownloadPage.message(task.getException()), "card-text"), button("重试", this::refresh)));
        });
        Thread.startVirtualThread(task);
    }

    private void render() {
        if (relations == null) return;
        String match = query.getText().strip().toLowerCase(Locale.ROOT);
        var cards = new java.util.ArrayList<Node>();
        if (!relations.warnings().isEmpty()) {
            var warnings = relations.warnings().stream().map(warning -> wrap(warning, "mod-relation-warning")).toArray(Node[]::new);
            cards.add(PclCard.fixed("警告", warnings));
        }
        var conflicts = relations.conflicts().stream().filter(conflict -> matches(conflict.first(), match) || matches(conflict.second(), match))
                .map(conflict -> wrap((conflict.hard() ? "不兼容  " : "冲突  ") + conflict.first().name() + " ↔ "
                        + conflict.second().name(), conflict.hard() ? "mod-relation-error" : "mod-relation-warning")).toArray(Node[]::new);
        if (conflicts.length > 0) cards.add(PclCard.fixed("冲突关系", conflicts));
        var dependencies = new VBox(8);
        var bundled = new VBox(8);
        for (var host : relations.hosts()) {
            String name = displayName.apply(host.archive());
            if (!contains(name, match) && !matches(host.root(), match)) continue;
            String heading = name + (host.archive().state() == io.pclnt.minecraft.LocalMods.State.DISABLED ? "（已禁用）" : "");
            if (!host.dependencies().isEmpty()) {
                var lines = new VBox(5);
                host.dependencies().forEach(dependency -> lines.getChildren().add(dependencyLine(dependency)));
                boolean important = host.dependencies().stream().anyMatch(dependency -> dependency.declaration().relation() == ModRelations.Relation.REQUIRED
                        && (dependency.status() == ModRelations.Status.MISSING || dependency.status() == ModRelations.Status.VERSION_MISMATCH));
                dependencies.getChildren().add(PclCard.foldable(heading, lines, important || !match.isEmpty()));
            }
            if (!host.root().children().isEmpty()) {
                var tree = new VBox(6);
                for (var node : host.root().children()) showNode(tree, node, host, 0);
                bundled.getChildren().add(PclCard.foldable(heading, tree, !match.isEmpty()));
            }
        }
        if (!dependencies.getChildren().isEmpty()) cards.add(new VBox(8, label("模组关系", "mod-relation-heading"), dependencies));
        if (!bundled.getChildren().isEmpty()) cards.add(new VBox(8, label("内嵌模组", "mod-relation-heading"), bundled));
        if (cards.isEmpty()) cards.add(PclCard.fixed(match.isEmpty() ? "没有可分析的模组关系" : "没有匹配的模组关系",
                wrap(match.isEmpty() ? "当前实例的模组均无依赖声明或内嵌模组。" : "可以按模组名称、Mod ID 或依赖名称搜索。", "card-text")));
        results.getChildren().setAll(cards);
    }

    private static Node dependencyLine(ModRelations.Dependency dependency) {
        var declaration = dependency.declaration();
        String status = switch (dependency.status()) {
            case INSTALLED -> "已安装";
            case DISABLED -> "已禁用";
            case BUNDLED -> "已内嵌";
            case VERSION_MISMATCH -> "版本不符";
            case MISSING -> "缺少";
            case CONDITIONAL -> "条件已满足";
        };
        boolean optional = declaration.relation() == ModRelations.Relation.OPTIONAL;
        String details = declaration.id() + (optional ? "（可选）" : "")
                + (declaration.range().isBlank() ? "" : "  " + declaration.range()) + "  ·  " + status;
        var node = wrap(details, switch (dependency.status()) {
            case DISABLED -> "mod-relation-warning";
            case MISSING, VERSION_MISMATCH -> optional ? "help-row-description" : "mod-relation-error";
            default -> "card-text";
        });
        String tooltip = dependency.source().name();
        if (!dependency.providerVersions().isEmpty()) tooltip += "\n已识别版本：" + String.join("、", dependency.providerVersions());
        node.setTooltip(new Tooltip(tooltip));
        return node;
    }

    private static void showNode(VBox rows, ModRelations.Node node, ModRelations.Host host, int depth) {
        boolean selected = host.loadable().contains(node.path());
        String detail = node.name() + (node.version().isBlank() ? "" : "  " + node.version())
                + (node.loader().isBlank() ? "" : "  ·  " + node.loader());
        var row = wrap(detail + (selected ? "" : "  ·  当前实例不加载"), selected ? "card-text" : "help-row-description");
        VBox.setMargin(row, new javafx.geometry.Insets(0, 0, 0, depth * 16));
        row.setTooltip(new Tooltip(node.path()));
        rows.getChildren().add(row);
        for (var child : node.children()) showNode(rows, child, host, depth + 1);
    }

    private static boolean matches(ModRelations.Node node, String match) {
        return contains(node.name(), match) || contains(node.path(), match)
                || node.provides().stream().anyMatch(provided -> contains(provided.id(), match))
                || node.declarations().stream().anyMatch(dependency -> contains(dependency.id(), match))
                || node.children().stream().anyMatch(child -> matches(child, match));
    }

    private static boolean contains(String text, String query) { return text.toLowerCase(Locale.ROOT).contains(query); }

    private static javafx.scene.control.Label wrap(String text, String css) {
        var label = label(text, css);
        label.setWrapText(true);
        return label;
    }
}
