package io.pclnt.ui;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import io.pclnt.minecraft.DownloadPreferences;
import io.pclnt.minecraft.LaunchOptions;
import javafx.animation.PauseTransition;
import javafx.beans.binding.BooleanBinding;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.IntegerProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.beans.property.SimpleIntegerProperty;
import javafx.beans.property.SimpleStringProperty;
import javafx.beans.property.StringProperty;
import javafx.util.Duration;

/** The persisted personalization settings, using original PCL setting IDs where applicable. */
final class AppearanceOptions {
    static final String DOWNLOAD = "UiHiddenPageDownload", LINK = "UiHiddenPageLink",
            SETTINGS = "UiHiddenPageSetup", MORE = "UiHiddenPageOther", SERVER = "UiHiddenPageServer", TOOLS = "UiHiddenPageTools",
            SETUP_LAUNCH = "UiHiddenSetupLaunch", SETUP_LINK = "UiHiddenSetupLink",
            SETUP_UI = "UiHiddenSetupUi", SETUP_OTHER = "UiHiddenSetupSystem", SETUP_MANAGE = "UiHiddenSetupGameManage",
            SETUP_THEME = "UiHiddenSetupTheme",
            HELP = "UiHiddenOtherHelp", ABOUT = "UiHiddenOtherAbout", TOOLBOX = "UiHiddenOtherTest",
            FEEDBACK = "UiHiddenOtherFeedback", VOTE = "UiHiddenOtherVote",
            TOOLS_BOX = "UiHiddenToolsTest", TOOLS_TASKS = "UiHiddenToolsTaskManager",
            INSTANCE_SETTINGS = "UiHiddenVersionSetup", MODIFY = "UiHiddenVersionEdit", EXPORT = "UiHiddenVersionExport",
            SAVES = "UiHiddenVersionSave", SCREENSHOTS = "UiHiddenVersionScreenshot", MODS = "UiHiddenVersionMod",
            RESOURCE_PACKS = "UiHiddenVersionResourcePack", SHADERS = "UiHiddenVersionShader",
            SCHEMATICS = "UiHiddenVersionSchematic", INSTANCE_SERVERS = "UiHiddenVersionServer",
            DOWNLOAD_JAVA = "UiHiddenDownloadJava", DOWNLOAD_BEDROCK = "UiHiddenDownloadBedrock",
            DOWNLOAD_FAVORITES = "UiHiddenDownloadFavorites",
            VERSION = "UiHiddenFunctionSelect", MOD_UPDATE = "UiHiddenFunctionModUpdate", HIDE = "UiHiddenFunctionHidden",
            MUSIC_FLOAT = "UiHiddenFunctionMusicFloat", NOTIFICATION_CENTER = "UiHiddenFunctionNotificationCenter";
    static final List<String> SETTINGS_ROWS = List.of(SETUP_LAUNCH, SETUP_MANAGE, SETUP_LINK, SETUP_UI, SETUP_OTHER, SETUP_THEME);
    static final List<String> MORE_ROWS = List.of(HELP, ABOUT, TOOLBOX, FEEDBACK, VOTE);
    static final List<String> TOOLS_ROWS = List.of(TOOLS_BOX, TOOLS_TASKS);
    static final List<String> INSTANCE_ROWS = List.of(INSTANCE_SETTINGS, MODIFY, EXPORT, SAVES, SCREENSHOTS,
            MODS, RESOURCE_PACKS, SHADERS, SCHEMATICS, INSTANCE_SERVERS);
    static final List<String> RESOURCE_ROWS = java.util.Arrays.stream(io.pclnt.minecraft.CommunityResources.Kind.values())
            .map(AppearanceOptions::downloadKey).toList();
    static final List<String> DOWNLOAD_ROWS = java.util.stream.Stream.concat(
            java.util.stream.Stream.of(DOWNLOAD_JAVA, DOWNLOAD_BEDROCK, DOWNLOAD_FAVORITES), RESOURCE_ROWS.stream()).toList();
    private static final List<String> OTHER_CONTENT = List.of(HELP, ABOUT, TOOLBOX);
    private static final Map<String, List<String>> CHILDREN = Map.of(
            SETTINGS, SETTINGS_ROWS, DOWNLOAD, DOWNLOAD_ROWS, TOOLS, TOOLS_ROWS);
    private static final List<String> HIDDEN_KEYS = java.util.stream.Stream.of(
            List.of(DOWNLOAD, LINK, SERVER, TOOLS, SETTINGS, MORE, VERSION, MOD_UPDATE, HIDE, MUSIC_FLOAT, NOTIFICATION_CENTER),
            SETTINGS_ROWS, DOWNLOAD_ROWS, TOOLS_ROWS, MORE_ROWS, INSTANCE_ROWS).flatMap(List::stream).toList();
    static String downloadKey(io.pclnt.minecraft.CommunityResources.Kind kind) {
        return "UiHiddenDownloadResource." + kind.name();
    }
    private static final System.Logger LOG = System.getLogger(AppearanceOptions.class.getName());

    final Path directory = Path.of(System.getProperty("pclnt.dataDir",
            Path.of(System.getProperty("user.home"), ".pcl-nt").toString())).toAbsolutePath().normalize();
    private final Path file = directory.resolve("appearance.properties");
    private final Properties values = new Properties();
    private final PauseTransition saveDelay = new PauseTransition(Duration.millis(250));
    private final Map<String, BooleanProperty> hidden = new LinkedHashMap<>();
    final BooleanProperty forceShow = new SimpleBooleanProperty(false);
    final BooleanProperty showHiddenInstances = new SimpleBooleanProperty(false);
    final IntegerProperty windowOpacity, imageOpacity, imageBlur, imageFit, logoType, homeType, homePreset;
    final IntegerProperty colorMode, lightColor, darkColor;
    final BooleanProperty startupLogo, lockWindowSize, showLaunchingHint, colorfulBackground, logoLeft;
    final BooleanProperty profileHintDismissed;
    final BooleanProperty autoPauseVideo;
    final IntegerProperty musicVolume;
    final BooleanProperty musicShuffle, musicAuto, musicStartInGame, musicStopInGame, musicSystemControls;
    final BooleanProperty materialEnabled;
    final IntegerProperty materialRadius, materialSampling, materialMethod;
    final IntegerProperty launchMemoryMode, launchMemory, launchCollector, launchWindow, launchWidth, launchHeight;
    final IntegerProperty defaultIsolation;
    final IntegerProperty launchInitialMemory;
    final BooleanProperty launchLockMemory;
    final BooleanProperty launchUseJavaExe;
    final BooleanProperty optimizeMemoryBeforeLaunch;
    final StringProperty launchJava, launchJvmArgs, launchGameArgs;
    final StringProperty preLaunchCommand;
    final BooleanProperty preLaunchWait;
    final StringProperty launchTitle, launchInfo;
    final IntegerProperty launchVisibility, launchPriority, launchIpStack, microsoftAuthType;
    final StringProperty logoText, homeUrl, offlineNames;
    final GameFolders gameFolders;
    final StringProperty toolDownloadFolder;
    final BooleanProperty autoInstallModDependencies;
    final IntegerProperty downloadSpeedUnit, diskSpeedUnit, taskFloatMode, quickDownloadBehavior;
    final IntegerProperty linkLatency;
    final StringProperty linkPeers;
    final BooleanProperty linkConsent;
    final IntegerProperty localResourceNameStyle;
    final IntegerProperty downloadFileSource, downloadVersionSource, communityDownloadSource, downloadProtocol, downloadConcurrency;
    final IntegerProperty downloadSpeedLimit;
    final IntegerProperty translatedFilenameStyle;
    final BooleanProperty selectNewInstance, hideQuilt, autoGameLanguage, releaseNotice, snapshotNotice, isolationHintDismissed;
    final BooleanProperty resourceClipboard, upgradeAuthlib;
    private volatile DownloadPreferences downloadPreferences;
    final IntegerProperty launchCount;
    private boolean synchronizing, dirty;

    AppearanceOptions() {
        if (Files.isRegularFile(file)) {
            try (var in = Files.newInputStream(file)) {
                values.load(in);
            } catch (IOException | IllegalArgumentException exception) {
                LOG.log(System.Logger.Level.WARNING, "Cannot read appearance settings", exception);
            }
        }
        saveDelay.setOnFinished(event -> flush());
        windowOpacity = integer("UiLauncherTransparent", 600, 0, 600);
        colorMode = integer("UiDarkMode", 2, 0, 3);
        lightColor = integer("UiLightColor", 1, 0, 2);
        darkColor = integer("UiDarkColor", 1, 0, 2);
        startupLogo = flag("UiLauncherLogo", true);
        lockWindowSize = flag("UiLockWindowSize", false);
        showLaunchingHint = flag("UiShowLaunchingHint", true);
        profileHintDismissed = flag("HintProfileSelect", false);
        autoPauseVideo = flag("UiAutoPauseVideo", true);
        materialEnabled = flag("UiBlur", false);
        materialRadius = integer("UiBlurValue", 16, 0, 40);
        materialSampling = integer("UiBlurSamplingRate", 70, 0, 100);
        materialMethod = integer("UiBlurType", 0, 0, 1);
        launchMemoryMode = integer("LaunchRamType", 0, 0, 1);
        launchMemory = integer("LaunchRamCustom", 15, 0, 49);
        launchInitialMemory = integer("LaunchRamCustomInitial", 0, 0, 49);
        launchLockMemory = flag("LaunchAdvanceLockMemory", false);
        launchUseJavaExe = flag("LaunchAdvanceNoJavaw", false);
        optimizeMemoryBeforeLaunch = flag("LaunchArgumentRam", false);
        launchCollector = integer("LaunchAdvanceGC", 4, 0, 4);
        launchWindow = integer("LaunchArgumentWindowType", 1, 0, 4);
        defaultIsolation = integer("LaunchArgumentIndieV2", 4, 0, 4);
        launchVisibility = integer("LaunchArgumentVisible", 5, 0, 5);
        launchPriority = integer("LaunchArgumentPriority", 1, 0, 4);
        microsoftAuthType = integer("LoginMsAuthType", 1, 1, 1);
        launchIpStack = integer("LaunchPreferredIpStack", 1, 0, 2);
        launchWidth = integer("LaunchArgumentWindowWidth", 854, 1, 99999);
        launchHeight = integer("LaunchArgumentWindowHeight", 480, 1, 99999);
        launchJava = string("LaunchArgumentJavaSelect");
        launchJvmArgs = string("LaunchAdvanceJvm");
        launchGameArgs = string("LaunchAdvanceGame");
        preLaunchCommand = string("LaunchAdvanceRun");
        preLaunchWait = flag("LaunchAdvanceRunWait", true);
        launchTitle = string("LaunchArgumentTitle");
        launchInfo = string("LaunchArgumentInfo", "PCL-NT");
        imageOpacity = integer("UiBackgroundOpacity", 1000, 0, 1000);
        imageBlur = integer("UiBackgroundBlur", 0, 0, 40);
        imageFit = integer("UiBackgroundSuit", 0, 0, 12);
        colorfulBackground = flag("UiBackgroundColorful", true);
        logoType = integer("UiLogoType", 1, 0, 3);
        logoLeft = flag("UiLogoLeft", false);
        logoText = string("UiLogoText");
        homeType = integer("UiCustomType", 0, 0, 3);
        homePreset = integer("UiCustomPreset", 0, 0, 24);
        homeUrl = string("UiCustomNet");
        gameFolders = new GameFolders(directory, key -> values.getProperty(key, ""), this::update);
        offlineNames = string("LoginLegacyName");
        toolDownloadFolder = string("ToolDownloadFolder");
        autoInstallModDependencies = flag("ToolDownloadAutoInstallDependencies", true);
        quickDownloadBehavior = integer("ToolDownloadQuickBehavior", 0, 0, 3);
        localResourceNameStyle = integer("ToolModLocalNameStyle", 0, 0, 1);
        downloadFileSource = integer("ToolDownloadSource", 0, 0, 2);
        downloadVersionSource = integer("ToolDownloadVersion", 1, 0, 2);
        communityDownloadSource = integer("ToolDownloadMod", 1, 0, 2);
        downloadProtocol = integer("ToolDownloadHttpMode", 0, 0, 2);
        downloadConcurrency = integer("ToolDownloadThread", 63, 0, 255);
        downloadSpeedLimit = integer("ToolDownloadSpeed", 42, 0, 42);
        translatedFilenameStyle = integer("ToolDownloadTranslateV2", 1, 0, 4);
        selectNewInstance = flag("ToolDownloadAutoSelectVersion", true);
        upgradeAuthlib = flag("ToolFixAuthlib", true);
        hideQuilt = flag("ToolDownloadIgnoreQuilt", true);
        autoGameLanguage = flag("ToolHelpChinese", true);
        releaseNotice = flag("ToolUpdateRelease", false);
        snapshotNotice = flag("ToolUpdateSnapshot", false);
        resourceClipboard = flag("ToolDownloadClipboard", false);
        isolationHintDismissed = flag("HintIndieSetup", false);
        readDownloadPreferences();
        for (var property : List.of(downloadFileSource, downloadVersionSource, communityDownloadSource, downloadProtocol,
                downloadConcurrency, upgradeAuthlib)) property.addListener((obs, old, next) -> readDownloadPreferences());
        downloadSpeedUnit = integer("TaskDownloadRateUnit", 0, 0, 1);
        diskSpeedUnit = integer("TaskDiskRateUnit", 0, 0, 1);
        taskFloatMode = integer("UiTaskFloatMode", 0, 0, 2);
        linkLatency = integer("LinkLatencyMode", 0, 0, 1);
        linkPeers = string("LinkCustomPeer");
        linkConsent = flag("LinkEasyTierConsent", false);
        launchCount = integer("SystemLaunchCount", 0, 0, Integer.MAX_VALUE);
        musicVolume = integer("UiMusicVolume", 500, 0, 1000);
        musicShuffle = flag("UiMusicRandom", true);
        musicAuto = flag("UiMusicAuto", true);
        musicStartInGame = flag("UiMusicStart", false);
        musicStopInGame = flag("UiMusicStop", false);
        musicSystemControls = flag("UiMusicSMTC", true);
        if (musicStartInGame.get() && musicStopInGame.get()) musicStartInGame.set(false);
        musicStartInGame.addListener((obs, old, enabled) -> { if (enabled) musicStopInGame.set(false); });
        musicStopInGame.addListener((obs, old, enabled) -> { if (enabled) musicStartInGame.set(false); });
        for (String key : HIDDEN_KEYS) {
            boolean legacy = key.equals(MODIFY) && Boolean.parseBoolean(values.getProperty("UiHiddenFunctionInstanceModify"));
            hidden.put(key, flag(key, legacy));
        }
        hidden.forEach((key, property) -> property.addListener((obs, old, value) -> synchronize(key, value)));
    }

    private void readDownloadPreferences() {
        downloadPreferences = new DownloadPreferences(downloadFileSource.get(), downloadVersionSource.get(),
                communityDownloadSource.get(), downloadProtocol.get(), downloadConcurrency.get() + 1, upgradeAuthlib.get());
    }

    DownloadPreferences downloadPreferences() { return downloadPreferences; }

    void resetManagement() {
        downloadFileSource.set(0);
        downloadVersionSource.set(1);
        communityDownloadSource.set(1);
        downloadProtocol.set(0);
        downloadConcurrency.set(63);
        downloadSpeedLimit.set(42);
        translatedFilenameStyle.set(1);
        localResourceNameStyle.set(0);
        quickDownloadBehavior.set(0);
        selectNewInstance.set(true);
        upgradeAuthlib.set(true);
        hideQuilt.set(true);
        autoInstallModDependencies.set(true);
        autoGameLanguage.set(true);
        releaseNotice.set(false);
        snapshotNotice.set(false);
        resourceClipboard.set(false);
    }

    static double downloadLimitMib(int setting) {
        if (setting <= 14) return (setting + 1) * .1;
        if (setting <= 31) return (setting - 11) * .5;
        return setting <= 41 ? setting - 21 : 0;
    }

    String seenCatalogVersion(boolean snapshot) {
        return values.getProperty(snapshot ? "ToolSeenSnapshot" : "ToolSeenRelease", "");
    }

    void seenCatalogVersion(boolean snapshot, String id) {
        update(snapshot ? "ToolSeenSnapshot" : "ToolSeenRelease", id);
    }

    Path pictures() { return directory.resolve("Pictures"); }
    Path music() { return directory.resolve("Musics"); }
    Path logo() { return directory.resolve("Logo.png"); }
    Path customHome() { return directory.resolve("Custom.xaml"); }
    private String instanceKey(String id) {
        return gameFolders.instancePrefix(gameFolders.active()) + id + ".";
    }

    void clearFolderSettings(Path folder) {
        var prefix = gameFolders.instancePrefix(folder);
        values.stringPropertyNames().stream().filter(key -> key.startsWith(prefix)).forEach(values::remove);
        instanceLaunchCounts.keySet().removeIf(key -> key.startsWith(prefix));
        gameFolders.selectedVersion(folder, "");
    }

    void removeInstanceLaunchCount(Path folder, String id) {
        String key = gameFolders.instancePrefix(folder) + id + ".LaunchCount";
        dirty |= values.remove(key) != null;
        instanceLaunchCounts.remove(key);
        flush();
    }

    boolean favorite(String id) {
        return Boolean.parseBoolean(values.getProperty(instanceKey(id) + "Favorite", "false"));
    }

    void favorite(String id, boolean selected) {
        update(instanceKey(id) + "Favorite", Boolean.toString(selected));
    }

    String description(String id) {
        return values.getProperty(instanceKey(id) + "Description", "");
    }

    void description(String id, String description) {
        update(instanceKey(id) + "Description", description);
    }

    int instanceCategory(String id) {
        try { return Math.clamp(Integer.parseInt(values.getProperty(instanceKey(id) + "CardType", "0")), 0, 5); }
        catch (NumberFormatException ignored) { return 0; }
    }

    void instanceCategory(String id, int category) { update(instanceKey(id) + "CardType", Integer.toString(category)); }
    String instanceIcon(String id) { return values.getProperty(instanceKey(id) + "Logo", ""); }
    void instanceIcon(String id, String icon) { update(instanceKey(id) + "Logo", icon); }

    void renameInstance(Path folder, String oldId, String newId) {
        String prefix = gameFolders.instancePrefix(folder);
        String oldKey = prefix + oldId + ".";
        String newKey = prefix + newId + ".";
        // Enumerate the known suffixes so renaming 1.20 cannot move 1.20.1's settings.
        for (String suffix : INSTANCE_KEYS) {
            var value = values.remove(oldKey + suffix);
            values.remove(newKey + suffix);
            if (value != null) values.put(newKey + suffix, value);
        }
        if (oldId.equals(gameFolders.selectedVersion(folder))) gameFolders.selectedVersion(folder, newId);
        instanceLaunchCounts.remove(oldKey + "LaunchCount");
        instanceLaunchCounts.remove(newKey + "LaunchCount");
        flush();
    }

    private static final List<String> INSTANCE_KEYS = List.of("Favorite", "Description", "CardType", "Logo",
            "VersionRamType", "VersionRamCustom", "VersionRamCustomInitial", "VersionJavaPath", "VersionAdvanceJvm",
            "VersionAdvanceGame", "VersionArgumentIndieV2", "VersionAdvanceRun", "VersionAdvanceRunWait",
            "VersionArgumentTitle", "VersionArgumentInfo", "VersionArgumentTitleEmpty", "VersionRamOptimize", "LaunchCount",
            "VersionServerLoginRequire", "VersionServerAuthServer", "VersionServerAuthRegister", "VersionServerAuthName",
            "VersionServerAuthLocked", "VersionServerEnter", "VersionAdvanceClasspathHead", "VersionAdvanceDisableModUpdate",
            "VersionAdvanceJava", "VersionUseDebugLog4j2Config");

    private final java.util.Map<String, IntegerProperty> instanceLaunchCounts = new java.util.HashMap<>();

    IntegerProperty instanceLaunchCount(Path root, String id) {
        String key = gameFolders.instancePrefix(root) + id + ".LaunchCount";
        return instanceLaunchCounts.computeIfAbsent(key, name -> integer(name, 0, 0, Integer.MAX_VALUE));
    }

    void recordLaunch(Path root, String id) {
        var count = instanceLaunchCount(root, id);
        if (count.get() < Integer.MAX_VALUE) count.set(count.get() + 1);
        if (launchCount.get() < Integer.MAX_VALUE) launchCount.set(launchCount.get() + 1);
    }

    InstanceLaunchSettings instanceLaunchSettings(String id) {
        String prefix = instanceKey(id);
        return new InstanceLaunchSettings(integer(prefix + "VersionRamType", 2, 0, 2),
                integer(prefix + "VersionRamCustom", 15, 0, 49), integer(prefix + "VersionRamCustomInitial", 0, 0, 49),
                string(prefix + "VersionJavaPath"),
                string(prefix + "VersionAdvanceJvm"), string(prefix + "VersionAdvanceGame"),
                flag(prefix + "VersionArgumentIndieV2", true), string(prefix + "VersionAdvanceRun"),
                flag(prefix + "VersionAdvanceRunWait", true), string(prefix + "VersionArgumentTitle"),
                string(prefix + "VersionArgumentInfo"), flag(prefix + "VersionArgumentTitleEmpty", false),
                integer(prefix + "VersionRamOptimize", 0, 0, 2),
                new InstanceServerSettings(integer(prefix + "VersionServerLoginRequire", 0, 0, 3),
                        string(prefix + "VersionServerAuthServer"), string(prefix + "VersionServerAuthRegister"),
                        string(prefix + "VersionServerAuthName"), flag(prefix + "VersionServerAuthLocked", false),
                        string(prefix + "VersionServerEnter")),
                string(prefix + "VersionAdvanceClasspathHead"), flag(prefix + "VersionAdvanceDisableModUpdate", false),
                flag(prefix + "VersionAdvanceJava", false), flag(prefix + "VersionUseDebugLog4j2Config", false));
    }

    boolean isolated(String id) {
        return isolated(gameFolders.active(), id);
    }

    boolean isolated(Path folder, String id) {
        return Boolean.parseBoolean(values.getProperty(gameFolders.instancePrefix(folder) + id + ".VersionArgumentIndieV2", "true"));
    }

    void initializeIsolation(String id, boolean isolated) {
        update(instanceKey(id) + "VersionArgumentIndieV2", Boolean.toString(isolated));
    }

    void inheritSharedMods(Path folder, List<String> versions) {
        for (var id : versions) {
            var key = gameFolders.instancePrefix(folder) + id + ".VersionArgumentIndieV2";
            if (!values.containsKey(key)) update(key, "false");
        }
    }

    static boolean isolateNewInstance(int policy, boolean modded, boolean nonRelease) {
        return switch (policy) {
            case 0 -> false;
            case 1 -> modded;
            case 2 -> nonRelease;
            case 3 -> modded || nonRelease;
            default -> true;
        };
    }

    record InstanceLaunchSettings(IntegerProperty memoryMode, IntegerProperty memory, IntegerProperty initialMemory,
                                  StringProperty javaPath,
                                  StringProperty jvmArguments, StringProperty gameArguments, BooleanProperty isolated,
                                  StringProperty preLaunchCommand, BooleanProperty preLaunchWait,
                                  StringProperty title, StringProperty info, BooleanProperty defaultTitle,
                                  IntegerProperty memoryOptimization, InstanceServerSettings server,
                                  StringProperty classpath, BooleanProperty disableModUpdate, BooleanProperty ignoreJavaCompatibility,
                                  BooleanProperty debugLogging) {
        void reset() {
            memoryMode.set(2);
            memory.set(15);
            initialMemory.set(0);
            javaPath.set("");
            jvmArguments.set("");
            gameArguments.set("");
            preLaunchCommand.set("");
            preLaunchWait.set(true);
            title.set("");
            info.set("");
            defaultTitle.set(false);
            memoryOptimization.set(0);
            classpath.set("");
            disableModUpdate.set(false);
            ignoreJavaCompatibility.set(false);
            debugLogging.set(false);
            server.autoJoin().set("");
            if (!server.locked().get()) {
                server.mode().set(0);
                server.api().set("");
                server.register().set("");
                server.name().set("");
            }
        }

        boolean optimizeBeforeLaunch(AppearanceOptions global) {
            return switch (memoryOptimization.get()) {
                case 1 -> true;
                case 2 -> false;
                default -> global.optimizeMemoryBeforeLaunch.get();
            };
        }

        io.pclnt.minecraft.LaunchOptions resolve(AppearanceOptions global, int windowMode, int width, int height) {
            boolean inherited = memoryMode.get() == 2;
            return new io.pclnt.minecraft.LaunchOptions(inherited ? global.launchMemoryMode.get() : memoryMode.get(),
                    inherited ? global.launchMemory.get() : memory.get(), global.launchCollector.get(),
                    override(javaPath, global.launchJava), override(jvmArguments, global.launchJvmArgs),
                    override(gameArguments, global.launchGameArgs), windowMode, width, height,
                    inherited ? global.launchInitialMemory.get() : initialMemory.get(), global.launchLockMemory.get(),
                    isolated.get(), List.of(
                            new LaunchOptions.PreLaunchCommand(global.preLaunchCommand.get(), global.preLaunchWait.get()),
                            new LaunchOptions.PreLaunchCommand(preLaunchCommand.get(), preLaunchWait.get())),
                    defaultTitle.get() ? "" : override(title, global.launchTitle), override(info, global.launchInfo),
                    global.launchPriority.get(), global.launchIpStack.get(), global.launchUseJavaExe.get(), classpath.get(),
                    global.autoGameLanguage.get(), ignoreJavaCompatibility.get(), debugLogging.get());
        }

        private static String override(StringProperty value, StringProperty global) {
            return value.get().isBlank() ? global.get() : value.get();
        }
    }

    record InstanceServerSettings(IntegerProperty mode, StringProperty api, StringProperty register, StringProperty name,
                                  BooleanProperty locked, StringProperty autoJoin) {
        boolean permits(io.pclnt.minecraft.PlayerProfile profile) {
            if (mode.get() == 0) return true;
            if (profile == null) return false;
            if (profile.microsoft()) return mode.get() != 2;
            if (mode.get() == 1 || !profile.thirdParty()) return false;
            try {
                return io.pclnt.minecraft.Yggdrasil.server(api.get()).equals(io.pclnt.minecraft.Yggdrasil.server(profile.server()));
            } catch (IllegalArgumentException invalid) {
                return false;
            }
        }
    }
    BooleanProperty hiddenFlag(String key) { return hidden.get(key); }
    BooleanBinding visible(String key) { return forceShow.or(hiddenFlag(key).not()); }
    boolean isVisible(String key) { return forceShow.get() || !hiddenFlag(key).get(); }

    void reset() {
        synchronizing = true;
        try {
            windowOpacity.set(600);
            colorMode.set(2);
            lightColor.set(1);
            darkColor.set(1);
            startupLogo.set(true);
            lockWindowSize.set(false);
            showLaunchingHint.set(true);
            autoPauseVideo.set(true);
            musicVolume.set(500);
            musicShuffle.set(true);
            musicAuto.set(true);
            musicStartInGame.set(false);
            musicStopInGame.set(false);
            musicSystemControls.set(true);
            imageOpacity.set(1000);
            imageBlur.set(0);
            imageFit.set(0);
            colorfulBackground.set(true);
            logoType.set(1);
            logoLeft.set(false);
            logoText.set("");
            homeType.set(0);
            homePreset.set(0);
            homeUrl.set("");
            hidden.values().forEach(property -> property.set(false));
        } finally {
            synchronizing = false;
        }
    }

    private void synchronize(String key, boolean value) {
        if (synchronizing) {
            return;
        }
        synchronizing = true;
        try {
            var children = CHILDREN.get(key);
            if (children != null) {
                if (value || allHidden(children)) setHidden(children, value);
                return;
            }
            for (var group : CHILDREN.entrySet()) {
                if (group.getValue().contains(key)) {
                    hiddenFlag(group.getKey()).set(allHidden(group.getValue()));
                    return;
                }
            }
            if (key.equals(MORE)) {
                if (value || allHidden(MORE_ROWS)) {
                    setHidden(MORE_ROWS, value);
                }
            } else if (OTHER_CONTENT.contains(key)) {
                boolean all = allHidden(OTHER_CONTENT);
                hiddenFlag(MORE).set(all);
                if (all) {
                    setHidden(List.of(FEEDBACK, VOTE), true);
                }
            } else if ((key.equals(FEEDBACK) || key.equals(VOTE)) && !value && allHidden(OTHER_CONTENT)) {
                setHidden(OTHER_CONTENT, false);
                hiddenFlag(MORE).set(false);
            }
        } finally {
            synchronizing = false;
        }
    }

    private boolean allHidden(List<String> keys) {
        return keys.stream().allMatch(key -> hiddenFlag(key).get());
    }

    private void setHidden(List<String> keys, boolean value) {
        keys.forEach(key -> hiddenFlag(key).set(value));
    }

    private IntegerProperty integer(String key, int fallback, int min, int max) {
        int value;
        try {
            value = Math.clamp(Integer.parseInt(values.getProperty(key, String.valueOf(fallback))), min, max);
        } catch (NumberFormatException ignored) {
            value = fallback;
        }
        var property = new SimpleIntegerProperty(value);
        property.addListener((obs, old, next) -> update(key, next.toString()));
        return property;
    }

    private BooleanProperty flag(String key, boolean fallback) {
        var property = new SimpleBooleanProperty(Boolean.parseBoolean(values.getProperty(key, String.valueOf(fallback))));
        property.addListener((obs, old, next) -> update(key, next.toString()));
        return property;
    }

    private StringProperty string(String key) {
        return string(key, "");
    }

    private StringProperty string(String key, String fallback) {
        var property = new SimpleStringProperty(values.getProperty(key, fallback));
        property.addListener((obs, old, next) -> update(key, next));
        return property;
    }

    private void update(String key, String value) {
        values.setProperty(key, value);
        dirty = true;
        saveDelay.playFromStart();
    }

    void flush() {
        if (!dirty) {
            return;
        }
        try {
            Files.createDirectories(directory);
            try (var out = Files.newOutputStream(file)) {
                values.store(out, "PCL-NT appearance");
            }
            dirty = false;
        } catch (IOException exception) {
            LOG.log(System.Logger.Level.WARNING, "Cannot save appearance settings", exception);
        }
    }
}
