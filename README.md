# PCL-NT

Plain Craft Launcher - New Technology。项目根目录是独立的 JavaFX 制作的Minecraft启动器工程，GUI和功能参考原版Plain Craft Launcher 2启动器以及PCL Community Edition启动器

界面沿用原版 PCL2 的主题和 PCL-CE 的深色及天空蓝配色。联机页已接入 EasyTier，独立开服页仍在开发中。

## 关于 Claude 的使用

PCL-NT 抵制使用 Anthropic 的 Claude。我们不接受使用 Claude 生成、修改或审查的贡献。请勿将本项目的代码、文档或其他材料提交给 Claude，也请勿将其用于 Claude 的训练、微调或评测。

详见[贡献指南](CONTRIBUTING.md)。上述投稿规则仅适用于本仓库的贡献接收流程。对其他使用者的请求为自愿倡议，不改变 [GNU GPLv3](LICENSE) 授予的权利。

## 用 Scene Builder 设计开服页

在 Windows 版 IDEA 的运行配置中选择 **Scene Builder - 开服** 并运行，或双击 `tools/open-server-designer.cmd`。这会打开源码目录里的 `src/main/resources/io/pclnt/ui/server.fxml`。脚本会查找项目所在盘的 `PCL-NT-Tools\SceneBuilder\SceneBuilder.exe` 和常见安装位置，也可以用环境变量 `SCENE_BUILDER_EXE` 指定可执行文件。其他平台可直接用 [Gluon Scene Builder](https://gluonhq.com/products/scene-builder/) 打开这个 FXML。

项目脚本默认给 Scene Builder 21.0.0 加载[简体中文菜单和操作提示](tools/scene-builder-zh/README.md)。切换语言前请保存并退出已打开的 Scene Builder。运行 `tools\open-server-designer.cmd en` 可使用原版界面，其他版本自动使用原版。

- 左上 **控件库** 可拖入控件，左下 **层级结构** 可调整层级和顺序。右侧 **检查器** 的 **Properties** 和 **Layout** 用于修改文字、宽高和边距。
- 在 **预览 → 在窗口中预览** 查看效果，用 **Ctrl+S** 保存。请编辑源码目录里的文件，避免 Maven 构建覆盖 `target` 下的副本。
- 颜色和样式在同目录的 `server.css` 中。需要接入逻辑的控件可在 **Code → fx:id** 填写唯一的英文标识，暂时留空 **On Action** 和 **Controller**。

开服页已经接入本地服务器列表。点击「导入服务器」选择服务端根目录，启动器只登记绝对路径到数据目录的 `local-servers.json`，不会复制文件或运行服务端。点击列表项进入服务器详情，使用顶栏返回。

在 IDEA 中运行 **Scene Builder - 服务器详情** 或 **Scene Builder - 开服设置** 可分别设计这两个页面。主模板的示例行来自 `server-row.fxml`，实际运行时按已导入目录填充。编辑时请保留现有 `fx:id`。「新建服务器」暂未接入。

## 服务器详情

打开「开服 → 服务器列表」，点击本地实例名称进入详情。实时负载图默认每秒刷新，展示最近 60 秒的主机 CPU 和服务端 JVM 堆内存。图表右上角的齿轮可选其他曲线、调整刷新间隔和时间范围，或按本地日期、小时查看采样表。记录默认保留 7 天，保存在启动器数据目录的 `server-details/<实例标识>/metrics` 下。

- CPU 和物理内存反映整台主机的使用率。图中 JVM 内存按已用堆除以最大堆计算，在线人数按上限换算，TPS 按 20 满格显示。悬停可查看采样值。服务器运行期间，即使离开详情页仍会记录负载。
- Maven 在 `compile` 阶段将只读采集器 `ServerProbe` 单独编译为 Java 8 字节码。启动器为自己启动的 Java 服务端加载此采集器，读取堆内存、可用的游戏刻计数和在线玩家延迟，不改写服务端类文件。不同核心和版本可用的指标不同，缺少数据时显示横线。延迟为所有在线玩家的平均值，可在「开服 → 设置 → 基本」修改刷新间隔。
- 名称和连接地址是当前实例的显示设置，修改后同步到列表和网页，不会移动目录或改变监听地址。MOTD 和玩家上限写入实例的 `server.properties`。使用其他配置格式的代理端需按其实际配置修改。
- 在控制台输入 `/` 查看常用命令，使用上下键选择，Tab 补全，Enter 发送。补全使用内置命令和从日志识别的玩家名，不包含所有模组和插件指令。命令输入仅用于本机启动的实例。
- 正常重启会先请求服务器保存并关闭，等进程退出后再启动。强制操作会跳过正常保存，可能损坏世界或玩家数据。

## 开服设置与远程控制台

「新手模式」在鼠标停留时解释管理按钮和设置项。通知默认选「中」，手动更改勾选会切换到「自定义」，切换预设会保留上一份自定义组合。

| 通知级别 | 开启的项目 |
| --- | --- |
| 高 | 全部事件和系统级通知 |
| 中 | 低档的三项、物理 CPU 警告、服务器报错、玩家加入或退出 |
| 低 | 崩溃关闭、意外关闭、物理内存警告 |
| 关闭 | 不发送服务器事件提醒 |
| 自定义 | 使用自己勾选的项目 |

勾选「系统级通知」会将已选事件同时发送到桌面。Windows 使用系统托盘通知，macOS 使用系统通知中心，Linux 优先使用 `notify-send`。系统通知权限和勿扰模式会影响实际显示。

1. 在主机「开服 → 设置」勾选「开启远程访问」，填写端口和独立的管理员密码，再确认开启。默认端口为 `8080`。开启前其余远程选项锁定，每次重启启动器都要重新确认。
2. 在可信网络内通过 `https://主机IP:端口/` 登录。直接输入 `主机IP:端口` 时，如果浏览器先使用 HTTP，控制台会自动跳转到同一端口的 HTTPS 页面。登录和管理操作仅接受 HTTPS。控制台监听所有网卡，管理员可以查看本机实例、启停和读取最近 80 行控制台输出。点击设置页的地址可查看所有地址和证书 SHA-256 指纹。首次连接或证书变化时先核对指纹，再信任该证书。旧版 IE 使用基础表单页面，系统必须支持 TLS 1.2 并信任主机证书。
3. 在另一台 PCL-NT 中进入「开服 → 远程服务器 → 导入远程服务器」，分别输入主机 IP、控制台端口和管理员密码，核对指纹后选择实例或全部添加。右键可重新连接或移除记录。重启后需重新登录，列表文件不保存密码。关闭远程访问会终止会话。

首次启用需要含 `keytool` 的 JDK 和 PHP CLI 8.2+。可通过环境变量 `PCLNT_PHP` 指定 PHP 可执行文件。缺少 PHP 时，Windows x64 下载官方便携包并校验，macOS 使用 Homebrew，Debian/Ubuntu 和 Arch 系通过 `pkexec` 请求系统授权安装。缺少包管理器、授权失败或运行环境不可用时保持关闭。

网页模板 [panel.php](src/main/resources/io/pclnt/server/panel.php) 随 JAR 分发，开启时自动加载。调整服务器列表、状态或操作时同步更新该模板和 `PanelHost`，并运行 `tools/tests/PanelRegression.java` 与 `tools/tests/ServerSettingsRegression.java` 验证网页与桌面流程。

## 联机

1. 房主在 Minecraft Java 版的暂停菜单选择「对局域网开放」，在启动器的「联机 → 创建房间」输入游戏显示的端口。把生成的邀请码私发给朋友。
2. 朋友在「联机 → 加入房间」粘贴邀请码或整段邀请消息，在游戏的多人游戏列表中选择「PCL 联机房间」。双方需保持启动器和房主的世界运行。
3. 「设置 → 联机」可切换优先直连或优先低延迟。高级设置可填写自建 EasyTier 节点，例如 `tcp://node.example:11010`，多个地址用逗号分隔。自定义节点不会写入邀请码，双方务必填写相同的节点。使用自建节点会跳过公共目录查询。

首次确认后，启动器从 [EasyTier 官方发布页](https://github.com/EasyTier/EasyTier/releases/tag/v2.6.4) 下载适用平台的 ZIP，校验 SHA-256，再调用独立的 core 和 CLI 进程。下载失败时可把同版本、同架构的原始 ZIP 放入数据目录的 `EasyTier` 子目录，默认在用户主目录的 `.pcl-nt/EasyTier`。不要解压或改名。

自动模式会查询公共节点目录，双方还会连接共同的 TCP 和 HTTPS/WSS 共享节点。HTTPS 入口沿用 PCL-CE 的 `https://etnode.zkitefly.eu.org/node2`，由 EasyTier 解析当前地址。邀请码末尾的节点编号为 `000` 时，表示使用备用节点或手动配置。公共节点可能暂时不可用。邀请码含房间密钥，连接可能让节点及其他玩家看到你的公网地址。请只向可信玩家开放游戏端口。退出联机后，启动器会关闭本次启动的 EasyTier 进程。

本页参考 [PCL 2](https://github.com/Meloong-Git/PCL) 的 PageLinkMain 和 PageSetupLink，使用其联机图标及邀请码格式。PCL-NT 是独立的第三方项目。EasyTier 按 [LGPL-3.0](https://github.com/EasyTier/EasyTier/blob/v2.6.4/LICENSE) 发布，其二进制文件不随启动器 JAR 分发。另见 [EasyTier 隐私政策](https://easytier.cn/guide/privacy.html)。

该启动器已经做完了原版PCL-2的启动逻辑，游戏也可以正常下载安装启动，支持PCL-CE同款的多账户切换，也支持正版微软登录、离线登录、常见第三方登录等方式启动游戏。默认目录下游戏文件保存在启动器数据目录下的 `.minecraft`，启动日志位于各版本目录的 `logs/pcl-nt-launch.log`。启动器按 Mojang 元数据查找所需的 Java 主版本。如未找到，可以在“版本设置”或者“设置”——“启动”页面中扫描并选择您的Java，然后重启新启动游戏。

「设置 → 启动设置 → 高级选项 → Java 列表」和「版本设置 → 启动选项 → Java」可以直接指定 Java 可执行文件。显式指定的 Java 会被直接用于启动（即使其主版本高于游戏元数据要求，例如用 Java 21 运行 1.20.1），留空时才按版本要求自动匹配；如果指定的路径无效或主版本低于要求，启动时会给出明确的提示。

项目未内置微软登录的 Client ID。要使用微软登录，请在启动前将环境变量 `PCLNT_MICROSOFT_CLIENT_ID` 设为自己的 Azure 应用客户端 ID，并在该应用中允许公共客户端设备代码流。注意：新建的 Azure 应用还需要通过 Mojang 的 [Minecraft Java App ID 审核](https://aka.ms/mce-reviewappid) 才能调用 Minecraft 登录接口；未获批准时 `login_with_xbox` 会返回 HTTP 403 `Invalid app registration`，此时启动器会显示审核提示和链接。如果 403 响应为 `The request is blocked`，则是当前 IP/代理被拦截，请关闭或更换 VPN、加速器节点后重试。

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

## 打包桌面发布版

在 IntelliJ IDEA 中将 Maven Runner 的 JRE 设为 JDK 21 或更新版本，运行 **Package EXE, DMG and JAR (all platforms)**。各平台的发布文件位于 `dist/<版本>/`。

| 平台 | 发布文件 | 运行方式 |
| --- | --- | --- |
| Windows x64 | `*-windows-x64.exe` | 双击启动。程序从 JAVA_HOME、PATH 和常见安装目录查找 64 位 Java 21 或更新版本。 |
| macOS Intel / Apple 芯片 | `*-macos-x64.dmg` / `*-macos-arm64.dmg` | 打开对应架构的镜像，把带图标的 PCL-NT.app 拖到“应用程序”。需要对应架构的 Java 21 或更新版本。当前构建未签名、未公证。 |
| Ubuntu / Debian、Arch、Linux ARM64 | 对应架构的 `.jar` | 安装 Java 21 或更新版本及 GTK 3，执行 `java -jar 文件名.jar`。 |

Linux 用户可以将 `PCL-NT.png`、`install-linux.sh` 和所选 JAR 放在同一目录，运行 `sh install-linux.sh 文件名.jar` 将启动器和图标安装到当前用户的应用菜单。安装后更新版本时再次运行即可。文件管理器中 JAR 的图标仍由桌面环境决定。

Windows 和 macOS 的发布目录也保留同名 JAR，供整合包导出功能使用。发布到 GitHub Releases 时请一并上传这些 JAR。各平台均使用本机 Java，发布包不含 JRE。

跨平台构建需要 PowerShell、Maven 和 JDK 21 或更新版本。Windows 可用系统自带的 PowerShell，macOS 和 Linux 请使用 PowerShell 7。制作 EXE 和 DMG 需要 Go 1.26 或更新版本，Windows x64 缺少 Go 时脚本会下载指定版本并校验 SHA-256，工具缓存在 `target/native-pack-tools`。首次构建需联网获取依赖。仅制作 Linux JAR 时无需 Go。

也可以在 PowerShell 中选择目标平台。以下命令只制作 Windows x64 和 macOS Apple 芯片发布包，跳过源码归档。

```powershell
& ./tools/package-multi-platform.ps1 -Platform windows-x64,macos-arm64 -NoSources
```

IDEA 的 **Package JAR (host)** 或 `mvn package` 仍可单独构建当前平台的 JAR，输出到 `target/`。

## 更多&个性化

「设置 → 个性化 → 基础」里的「在游戏启动时显示“你知道吗”」默认开启。点击「启动游戏」后，左侧启动面板会在进度信息下方随机显示一条提示，直到启动流程结束。在 JAR 所在目录新建 `PCL/hints.txt` 即可自定义提示，使用 UTF-8 编码，每行一条。从 IDEA 运行时，文件放在运行配置的工作目录下的 `PCL/hints.txt`。启动器优先选取少于 50 个字符的提示。文件缺失、为空或读取失败时使用内置的 `launch-trivia.txt`。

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
2.独立开服功能暂未完成。跨公网联机质量取决于节点可用性和双方的网络环境。
3.主页预设有部分预设无法在本启动器使用。（因为部分主页预设会拒绝PCL-NT的连接请求）  
4.无法使用“主题”功能，因为我还没想好怎么实现。  
5.无法实现联网功能。（等我把服务器和网站调试完再整这些吧）

## 联系与赞助
QQ交流群/反馈群/内测群：1041410415  
_预计开发个官网，目前还属于新建文件夹阶段_

### 赞助（爱发电）：https://ifdian.net/a/shittimchest
_(喜欢的话就支持一下吧喵）_
