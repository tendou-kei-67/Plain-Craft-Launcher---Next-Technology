# 安装与数据包回归检查

这些检查在项目 `target/` 下创建隔离的游戏目录和存档。运行前先完成 `mvn package`，不要与重新打包同时执行。以下示例用于 Windows PowerShell，需要 Java 21。

```powershell
$testJar = 'target/pcl-nt-0.0.1-Alpha-windows-x64.jar'
$testSources = Get-ChildItem tools/tests -Filter '*.java' | ForEach-Object FullName
javac -encoding UTF-8 -cp $testJar -d target/regression-classes $testSources
$testClasspath = "target/regression-classes;$testJar"
```

离线检查下载超时、取消，以及数据包更新的版本筛选、校验、存档锁、同名冲突、备份和禁用状态。

```powershell
java -cp $testClasspath io.pclnt.minecraft.DownloadTimeoutRegression
java -Djava.awt.headless=true -cp $testClasspath io.pclnt.minecraft.DatapackUpdateRegression
java -cp $testClasspath io.pclnt.minecraft.VersionInheritanceRegression
```

`VersionInheritanceRegression` 会编译小型探针 JAR 并启动实际 JVM，检查多层继承、启动参数合并、子版本类路径优先级、显式客户端 JAR、补全文件、游戏版本号、资源目标、整合包导出、循环继承及旧式启动参数。它还覆盖早期 Forge、Forge 分支版本和早期 NeoForge 的识别与导出，以及 HMCL `patches` 的优先级、游戏版本、实例自带 JAR、启动、补全、导出、原始配置保留和普通 JSON 格式判别。

JavaFX 检查会创建透明的测试窗口，验证浅色和深色卡片颜色、被打断的按钮变色动画、任务卡片行宽、分步进度及记录删除。

```powershell
java -cp $testClasspath io.pclnt.ui.InstallUiRegression
```

`LegacyForgeRegression` 需要将下列官方样本放入同一目录，分别命名为 `1.6.2-installer.jar`、`1.7.10-installer.jar`、`1.8.8-installer.jar` 和 `maven-metadata.xml`。

- [Forge 1.6.2 / 9.10.1.871](https://maven.minecraftforge.net/net/minecraftforge/forge/1.6.2-9.10.1.871/forge-1.6.2-9.10.1.871-installer.jar)
- [Forge 1.7.10 / 10.13.4.1614](https://maven.minecraftforge.net/net/minecraftforge/forge/1.7.10-10.13.4.1614-1.7.10/forge-1.7.10-10.13.4.1614-1.7.10-installer.jar)
- [Forge 1.8.8 / 11.15.0.1655](https://maven.minecraftforge.net/net/minecraftforge/forge/1.8.8-11.15.0.1655/forge-1.8.8-11.15.0.1655-installer.jar)
- [Forge Maven 版本索引](https://maven.minecraftforge.net/net/minecraftforge/forge/maven-metadata.xml)

```powershell
java -cp $testClasspath io.pclnt.minecraft.LegacyForgeRegression target/legacy-forge-fixtures
```

此检查覆盖旧式 `versionInfo`、继承关系、Universal JAR 提取、其他内嵌 JSON 布局、现代安装器识别、ZIP 路径、Forge 分支后缀、数字排序及 NeoForge 排序。

联网检查可使用 [Terralith 2.5.14 / Minecraft 1.21.11](https://cdn.modrinth.com/data/8oi3bsk5/versions/5HiwkSjM/Terralith_v2.5.14_1.21.11.zip)。将文件保存为 `target/Terralith-1.21.11-old.zip` 后运行。

```powershell
java -Djava.awt.headless=true -cp $testClasspath io.pclnt.minecraft.DatapackLiveUpdate target/Terralith-1.21.11-old.zip 1.21.11
java -cp $testClasspath io.pclnt.ui.DatapackUpdateUiLive target/Terralith-1.21.11-old.zip 1.21.11
```

第一项验证真实 Modrinth 识别、兼容版本查询、下载校验、文件替换及备份。第二项验证页面的更新入口、筛选项、取消和确认弹窗、禁用状态及任务管理记录。它们需要资源网站提供可用的兼容更新。

LiteLoader 检查需要将以下样本保存到 `target/liteloader-fixtures/`，保留文件名。

- [versions.json](https://bmclapi2.bangbang93.com/maven/com/mumfrey/liteloader/versions.json)
- [liteloader-1.12.2-SNAPSHOT.jar](https://bmclapi2.bangbang93.com/maven/com/mumfrey/liteloader/1.12.2-SNAPSHOT/liteloader-1.12.2-SNAPSHOT.jar)

```powershell
java -cp $testClasspath io.pclnt.minecraft.LiteLoaderRegression target/liteloader-fixtures
java -cp $testClasspath io.pclnt.ui.LiteLoaderUiRegression target/liteloader-fixtures
```

第一项检查版本索引、旧版地址、镜像路由、MD5、SHA-1 补全、缓存及失败时保留已有文件。第二项检查原版鸡蛋图标、卡片展开与收起、Forge/OptiFine 组合选择、清除按钮，以及新版 Minecraft 隐藏 LiteLoader 后不占布局空间。这两项使用本地样本和离线 HTTP 响应。

`OptiFineCompatibilityRegression` 另需把 [OptiFine 下载页](https://optifine.net/downloads) 保存为同目录的 `optifine-downloads.html`，并把 [镜像版本索引](https://bmclapi2.bangbang93.com/optifine/versionList) 保存为 `optifine-versions.json`。

```powershell
java -cp $testClasspath io.pclnt.minecraft.OptiFineCompatibilityRegression target/liteloader-fixtures
```

此检查使用保存的真实页面核对 Forge `#` 构建号、完整版本号、空白兼容要求、`N/A`、Minecraft 版本与原版组合限制。`VersionInheritanceRegression` 也会检查旧式与新版参数共同生效，以及 OptiFine 组合启动所需的 tweaker 类型和末尾顺序。

基岩版的检查不会卸载、安装或修改本机游戏。后端检查已安装短路、延迟注册、官方 Store CLI 不可用时交给商店、商店启动失败和中断；JavaFX 检查交接提示、自动检测完成、驱动器与卷标、启动以及失败重试。

```powershell
java -cp $testClasspath io.pclnt.minecraft.BedrockInstallRegression
java -cp $testClasspath io.pclnt.ui.BedrockUiRegression
```

基岩版实际安装使用 [Microsoft Store CLI](https://blogs.windows.com/windowsdeveloper/2026/02/11/enhanced-developer-tools-on-the-microsoft-store/)；旧系统没有此命令或需要登录、确认许可时打开官方商店。WinGet 的 `msstore` 查询无法定位本次验证的付费产品 `9NBLGGH2JHXJ`，不能作为此产品的安装入口。未检测到已注册游戏时，页面不会报告安装完成。

账户会话检查全部使用虚构凭据和离线响应，不会访问真实账户或打开登录网页。

```powershell
java -cp $testClasspath io.pclnt.minecraft.YggdrasilSessionRegression
java -cp $testClasspath io.pclnt.ui.AccountSessionUiRegression
```

后端检查真实 DPAPI 文件保存与恢复（Unix 使用 0600 权限）、服务器/角色/档案绑定、令牌轮换、角色选择、验证失败后刷新、取消、失效与临时故障区分、损坏文件保留及微软缓存读写。可为第一项传入旧版本生成的微软会话样本目录，额外核对旧格式兼容。界面检查重建账户面板后的会话恢复、微软/第三方/离线档案切换及过渡动画、玩家改名后的显示、失效清理，以及旧请求不能清除新登录。

实例管理检查使用隔离目录，覆盖重命名、继承引用迁移、修补核心与备份、更换核心及保留存档。JavaFX 检查概览按钮、修改页入口、图标与分类、收藏同步和隐藏实例。

```powershell
java -cp $testClasspath io.pclnt.minecraft.InstanceMaintenanceRegression
java -cp $testClasspath io.pclnt.ui.InstanceManagementUiRegression
```
