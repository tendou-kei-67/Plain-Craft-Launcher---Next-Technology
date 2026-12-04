# PCL-NT

Plain Craft Launcher - New Technology。项目根目录是独立的 JavaFX 制作的Minecraft启动器工程，GUI和功能参考原版Plain Craft Launcher 2启动器以及PCL Community Edition启动器

界面沿用原版 PCL2 的主题和PCL-CE的深色以及对应的天空蓝配色主题（都是偷来的）。联机和开服功能目前任为滚木（Bro还没想好怎么做☠️☠️☠️）。

该启动器已经做完了原版PCL-2的启动逻辑，游戏也可以正常下载安装启动，支持PCL-CE同款的多账户切换，也支持正版微软登录、离线登录、常见第三方登录等方式启动游戏。默认目录下游戏文件保存在启动器数据目录下的 `.minecraft`，启动日志位于各版本目录的 `logs/pcl-nt-launch.log`。启动器按 Mojang 元数据查找所需的 Java 主版本。如未找到，可以在“版本设置”或者“设置”——“启动”页面中扫描并选择您的Java，然后重启新启动游戏。

「设置 → 启动设置 → 高级选项 → Java 列表」和「版本设置 → 启动选项 → Java」可以直接指定 Java 可执行文件。显式指定的 Java 会被直接用于启动（即使其主版本高于游戏元数据要求，例如用 Java 21 运行 1.20.1），留空时才按版本要求自动匹配；如果指定的路径无效或主版本低于要求，启动时会给出明确的提示。

启动器已内置微软登录的 Client ID，无需额外配置。如需更换为自己的 Azure 应用，可在启动前设置环境变量 `PCLNT_MICROSOFT_CLIENT_ID`（Azure 应用需允许公共客户端设备代码流）。注意：新建的 Azure 应用还需要通过 Mojang 的 [Minecraft Java App ID 审核](https://aka.ms/mce-reviewappid) 才能调用 Minecraft 登录接口；未获批准时 `login_with_xbox` 会返回 HTTP 403 `Invalid app registration`，此时启动器会显示审核提示和链接。如果 403 响应为 `The request is blocked`，则是当前 IP/代理被拦截，请关闭或更换 VPN、加速器节点后重试。（Bro还没来得及在开源代码中删Client ID）

## 在 IntelliJ IDEA 中打开

1. 安装或准备 **JDK 21**。在 IDEA 中选择 **File → Open**，打开本目录的 `pom.xml`，选择 **Open as Project**。
2. 在 **File → Project Structure → Project** 将 **SDK** 设为 JDK 21。在 **Settings → Build, Execution, Deployment → Build Tools → Maven** 选择 **Bundled Maven**，在 **Runner → JRE** 选择 **Project JDK**。
3. Maven 导入完成后，在工具栏运行 **PCL-NT** 配置。也可以在 **View → Tool Windows → Maven → PCL-NT → Plugins → javafx** 双击 **javafx:run**。
4. 修改代码、FXML 或 CSS 后，重新运行该配置查看效果。首次导入时 Maven 会下载本机平台的 JavaFX 依赖。

JavaFX 使用运行 Maven 的同一个 Java。命令行运行需要 JDK 21 和 Maven 3.9。将 `JAVA_HOME` 指向 JDK 21 的安装根目录（不含 `bin`），并用 `mvn -v` 确认 Maven 使用 Java 21，再从项目根目录运行：

```sh
mvn javafx:run
```

开发目标包括 Windows、macOS、Ubuntu/Debian 系 Linux 和 Arch 系 Linux。在 Linux 桌面运行 JavaFX 21 需要 GTK 3。JavaFX 的本机库由 Maven 按运行平台解析。

## 打包为多平台 JAR

在 IntelliJ IDEA 中以 Maven 项目打开 `pom.xml`，将 Maven Runner 的 JRE 设为项目的 JDK 21 或更新版本。在右上角的运行配置下拉框选择 **Package JARs (all platforms)** 并点击运行。产物写入 `dist/<版本>/`。Windows 使用系统自带的 PowerShell，macOS 和 Linux 上执行打包需要 PATH 中有 PowerShell 7 的 `pwsh`。

脚本会生成 Windows x64、macOS Intel、macOS Apple 芯片、Ubuntu/Debian x64、Arch Linux x64 和 Linux ARM64 的 JAR。两个 Linux x64 文件使用同一个构建，按发行版分别命名。每个 JAR 都包含启动器图标和对应架构的 JavaFX 本机库，文件管理器按系统的 JAR 文件关联显示图标。

运行时使用对应架构的 Java 21 或更新版本。Linux 桌面还需要 GTK 3。以 Windows x64 为例：

```sh
java -jar dist/0.0.1-Alpha1.5/PCL-NT-0.0.1-Alpha1.5-windows-x64.jar
```

IDEA 的 **Package JAR (host)** 配置或 `mvn package` 可以单独构建当前平台，产物在 `target/`。也可以在 PowerShell 中指定脚本的构建目标：

```powershell
& ./tools/package-multi-platform.ps1 -Platform linux-x64,macos-arm64 -NoSources
```
（这段GPT给我写的，Bro还没学打包多版本🤯🤯🤯）

## 更多&个性化

「更多」默认进入帮助。分类和正文随应用打包，配图直接显示在正文中；来自原版网站的配图需要联网。文档来自 PCL 原版，涉及原版启动器的操作可能与 PCL-NT 不同。保留原版开源版的百宝箱说明。反馈和新功能投票的地址暂时留空，点击只会提示「网址尚未配置」；之后可在 `MorePage.java` 中分别填写 `FEEDBACK_URL` 和 `VOTE_URL`。（Bro还没想好怎么填）

「设置 → 个性化」可以更改窗口不透明度、主题、启动图标、背景、标题栏和自定义主页，也可以隐藏页面入口。按 **F12** 暂时恢复隐藏的入口。设置保存在用户目录的 `.pcl-nt/appearance.properties`。将图片或 H.264 编码的 MP4 / M4V 视频放入 `.pcl-nt/Pictures/`，点击「刷新背景内容」随机加载。视频静音循环，默认在游戏运行时暂停。

本地主页使用数据目录的 `Custom.xaml`，也支持联网来源。JavaFX 目前识别原版 XAML 中的卡片、文字、提示、常见布局、图片和部分交互；WPF 专用控件、绑定与未移植的事件仍有兼容差异。

## 代码入口

| 文件 | 用途 |
| --- | --- |
| `src/main/java/io/pclnt/LauncherApp.java` | 创建窗口、加载 FXML 和样式 |
| `src/main/java/io/pclnt/ui/LauncherController.java` | 页面切换、下载页版本选择和外观开关 |
| `src/main/java/io/pclnt/ui/MorePage.java`、`HelpPage.java` | 更多菜单、反馈与投票地址、帮助搜索和正文 |
| `src/main/java/io/pclnt/ui/PclCard.java`、`SidebarItem.java` | 可复用的卡片和边栏项，含原版路径与动效 |
| `src/main/java/io/pclnt/ui/SpringScrollPane.java` | 弹簧滚动，质量 1、刚度 120、阻尼 18 |
| `src/main/java/io/pclnt/ui/SettingsPage.java`、`AppearanceOptions.java` | 个性化设置、入口隐藏和本地配置 |
| `src/main/resources/io/pclnt/ui/launcher.fxml` | 顶栏和启动页布局 |
| `src/main/resources/io/pclnt/ui/launcher.css` | 配色、排版和控件状态 |
| `src/main/java/io/pclnt/ui/WindowChrome.java` | 窗口开合、拖动和调整大小 |
| `src/main/java/io/pclnt/ui/ViewTransition.java`、`UiMotion.java` | 页面淡入滑动和控件按压动画 |

*以上列表来自GTP总结*

原版启动器由龙腾猫跃开发，界面使用原版里偷到的的 PCL English 字体*（GPT找到的，我甚至不知道他用在哪了☠️☠️☠️）*、窗口图标、XAML 图形和 Minecraft Steve 预览皮肤。参考源码和使用指南见 [Plain Craft Launcher](https://github.com/Meloong-Git/PCL)。

「更多」图标来自原版 `PageOtherLeft.xaml`，离线帮助来自 PCL 帮助库作者和贡献者编写的 `Resources/Help.zip`。如果本地有 `PCL-2/` 参考源码，可用 `powershell -ExecutionPolicy Bypass -File .\tools\import-more-assets.ps1` 更新这些资源。查看参考源码目录的 `LICENCE` 了解原版使用指南。*（回头Bro还得再写一份给PCl-NT换上，暂时先用PCL-2内置的顶一下）*

### 提示
1.该启动器下载社区资源目前只支持Modrinth，CurseForge的API我准备Beta版快出的时候申请。  
2.无法联机和开服功能（预计Beta版前加上，目前还未系统性开发）。  
3.主页预设有部分预设无法在本启动器使用。（因为部分主页预设会拒绝PCL-NT的连接请求）  
4.无法使用“主题”功能，因为我还没想好怎么实现。  
5.无法实现联网功能。（等我把服务器和网站调试完再整这些吧）

## 联系与赞助
QQ交流群/反馈群/内测群：1041410415  
_预计开发个官网，目前还属于新建文件夹阶段_

### 赞助（爱发电）：https://ifdian.net/a/shittimchest
_(喜欢的话就支持一下吧喵）_
