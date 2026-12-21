# 用 Scene Builder 设计「开服」页

先用 **Ctrl+S** 保存手头的设计，退出所有 Scene Builder 窗口。在 IDEA 里运行 **Scene Builder - 开服**，或双击 [open-server-designer.cmd](../open-server-designer.cmd)。看到左上角的「文件、编辑、视图」就说明中文菜单生效了。

## 先改一个按钮

1. 在左下角 **文档 → 层级结构** 展开标题行的 `HBox`。它下面依次是标题 `Label`、空白 `Region`、导入和新建两个 `Button`。
2. 点 **Button 新建服务器**。看右上角是否写着 **Properties : Button**。如果显示 `Region`，就往下选一行。这个空白会自动伸缩，把按钮推到右边。
3. 在右侧 **Properties → Text** 填「创建服务器」，按回车。想加宽就展开右下角 **Layout**，把 **Pref Width** 从 120 调到 140。
4. 点 **预览 → 在窗口中预览**，拖动预览窗口边缘，观察标题和按钮怎样排列。回到编辑器后 **Ctrl+Z** 撤销，**Ctrl+S** 保存。

## 设计服务器详情和开服设置

| IDEA 运行配置 | 编辑的文件 | 显示位置 |
| --- | --- | --- |
| Scene Builder - 开服 | [server.fxml](../../src/main/resources/io/pclnt/ui/server.fxml) | 开服主页，含左侧导航 |
| Scene Builder - 服务器详情 | [server-detail.fxml](../../src/main/resources/io/pclnt/ui/server-detail.fxml) | 点击服务器后，返回顶栏下方的整个区域 |
| Scene Builder - 开服设置 | [server-settings.fxml](../../src/main/resources/io/pclnt/ui/server-settings.fxml) | 点击设置后，侧边栏右侧的区域 |

空白页已经有一个 BorderPane。先从左上角拖一个 VBox 到它的 CENTER 区，再把标题、按钮等拖进 VBox。启动器会提供顶栏和返回按钮。保留现有的 **fx:id**，新控件的 **On Action** 先留空。

希望按钮之间隔得远一点？选中包着它们的 `HBox`，把 **Spacing** 由 12 改为 16。想再加一行内容，可以从左上角搜索 `HBox`，拖到卡片的 `VBox` 里，放在标题行和 `StackPane` 之间。

## 控件和属性速查

| 想做什么 | 搜索或选择 | 用法 |
| --- | --- | --- |
| 横排、竖排、叠放 | HBox、VBox、StackPane | 多条服务器记录放进 VBox，直接放进 StackPane 会叠在一起 |
| 放文字、按钮、输入框 | Label、Button、TextField | 输入框的占位提示用 Prompt Text |
| 放下拉框、复选框 | ComboBox、CheckBox | 在模板里先摆好位置 |
| 改字号、字色、自动换行 | Font、Text Fill、Wrap Text | 在 Properties 中找，样式表也可能控制这些属性 |
| 改宽高、对齐方式 | Pref Width、Pref Height、Alignment | 在 Layout 中找，CENTER_LEFT 表示垂直居中、靠左 |
| 改留白 | Padding、Margin、Spacing | 分别是内边距、外边距、相邻控件间距 |
| 给新按钮套用蓝色样式 | Properties → JavaFX CSS → Style Class | 添加 `server-action`，不用加点号 |

**预览和运行**　主模板里会显示 [server-row.fxml](../../src/main/resources/io/pclnt/ui/server-row.fxml) 的示例行，运行时只显示你导入的目录。[server.css](../../src/main/resources/io/pclnt/ui/server.css) 提供设计预览配色，启动器使用全局主题。保存后重新运行启动器即可查看。「导入服务器」已接通，「新建服务器」暂不可用。

**语言范围**　项目脚本为 Scene Builder 21.0.0 加载中文资源，保留 JavaFX 控件名及部分英文属性名，方便搜索和对照代码。用 `tools\open-server-designer.cmd en` 或直接启动原版程序可以恢复原界面。切换前请先保存并退出编辑器。
