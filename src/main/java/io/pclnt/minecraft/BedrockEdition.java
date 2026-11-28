package io.pclnt.minecraft;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

/** Access to the Microsoft Store release of Minecraft for Windows. */
public final class BedrockEdition {
    private static final String PRODUCT_ID = "9NBLGGH2JHXJ";
    public static final String PRODUCT_URL = "https://www.xbox.com/games/store/minecraft-for-windows/" + PRODUCT_ID;
    private static final String STORE_URI = "ms-windows-store://pdp/?productid=" + PRODUCT_ID;
    private static final String PACKAGE = "Microsoft.MinecraftUWP";
    private static final String FAMILY = "Microsoft.MinecraftUWP_8wekyb3d8bbwe";

    private BedrockEdition() {}

    public record Installation(String version, String appId, String drive, String volume) {
        public String driveLabel() { return (drive + " " + volume).strip(); }
    }

    public static boolean supported() {
        return System.getProperty("os.name").toLowerCase(Locale.ROOT).startsWith("windows");
    }

    public static Optional<Installation> detect() throws IOException, InterruptedException {
        if (!supported()) {
            return Optional.empty();
        }
        String script = """
                $ErrorActionPreference = 'Stop'
                $package = Get-AppxPackage -Name '%s' | Where-Object {
                    $_.PackageFamilyName -eq '%s' -and -not $_.IsResourcePackage
                } | Sort-Object Version -Descending | Select-Object -First 1
                if ($null -eq $package) { exit 0 }
                $apps = @((Get-AppxPackageManifest -Package $package.PackageFullName).Package.Applications.Application |
                    Where-Object { $_.Id })
                $app = if ($apps.Count -eq 1) { $apps[0] } else {
                    $apps | Where-Object { $_.Id -eq 'Game' } | Select-Object -First 1
                }
                if ($null -eq $app) {
                    $app = $apps | Where-Object {
                        $_.Id -eq 'App' -and $_.Executable -match '(^|[\\\\/])Minecraft\\.Windows\\.exe$'
                    } | Select-Object -First 1
                }
                if ($null -eq $app) { exit 2 }
                $root = [IO.Path]::GetPathRoot($package.InstallLocation)
                $label = ''
                if ($root) {
                    try { $label = [IO.DriveInfo]::new($root).VolumeLabel } catch {}
                }
                [Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
                $drive = if ($root) { $root.TrimEnd([char]92) } else { '' }
                [Console]::WriteLine(('{0}|{1}!{2}|{3}|{4}' -f $package.Version, $package.PackageFamilyName, $app.Id, $drive, $label))
                """.formatted(PACKAGE, FAMILY);
        String line = run(script, "无法查询 Minecraft for Windows 的安装状态");
        if (line.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(parseInstallation(line));
    }

    static Installation parseInstallation(String line) throws IOException {
        var fields = line.strip().split("\\|", 4);
        if (fields.length != 4 || !fields[0].matches("\\d+(?:\\.\\d+){3}") || !officialAppId(fields[1])) {
            throw new IOException("Windows 返回了无效的基岩版安装信息");
        }
        return new Installation(fields[0], fields[1], fields[2], fields[3]);
    }

    public static void openStore() throws IOException, InterruptedException {
        requireWindows();
        run("Start-Process -FilePath '" + STORE_URI + "' -ErrorAction Stop", "无法打开 Microsoft Store");
    }

    /** Empty means installation needs to continue in the official Store, not that it succeeded. */
    public static Optional<Installation> install() throws IOException, InterruptedException {
        requireWindows();
        return install(new StoreAccess() {
            @Override public Optional<Installation> installed() throws IOException, InterruptedException {
                return detect();
            }
            @Override public boolean download() throws IOException, InterruptedException {
                return installFromStore();
            }
            @Override public void open() throws IOException, InterruptedException { openStore(); }
            @Override public void awaitRegistration() throws InterruptedException { Thread.sleep(1_000); }
        });
    }

    interface StoreAccess {
        Optional<Installation> installed() throws IOException, InterruptedException;
        boolean download() throws IOException, InterruptedException;
        void open() throws IOException, InterruptedException;
        void awaitRegistration() throws InterruptedException;
    }

    static Optional<Installation> install(StoreAccess store) throws IOException, InterruptedException {
        var installed = store.installed();
        if (installed.isPresent()) {
            return installed;
        }
        boolean accepted;
        try {
            accepted = store.download();
        } catch (IOException exception) {
            // Store CLI is optional on older Windows versions. Its GUI also handles sign-in/licensing.
            System.getLogger(BedrockEdition.class.getName()).log(System.Logger.Level.WARNING,
                    "Microsoft Store CLI: " + exception.getMessage());
            accepted = false;
        }
        for (int attempt = 0; attempt < 5; attempt++) {
            installed = store.installed();
            if (installed.isPresent()) {
                return installed;
            }
            if (!accepted) break;
            if (attempt < 4) store.awaitRegistration();
        }
        store.open();
        return Optional.empty();
    }

    private static boolean installFromStore() throws IOException, InterruptedException {
        String localAppData = System.getenv("LOCALAPPDATA");
        if (localAppData == null || localAppData.isBlank()) {
            return false;
        }
        // WinGet's msstore catalog excludes this paid product. Use the Store's own CLI instead.
        var store = Path.of(localAppData, "Microsoft", "WindowsApps", "store.exe");
        if (!Files.exists(store)) return false;
        var result = runProcess(List.of(store.toString(), "install", PRODUCT_ID), 7_200,
                "Microsoft Store 安装请求超时，请在商店中查看安装状态");
        if (result.exitCode() != 0) {
            throw new IOException("Microsoft Store（0x%08X）：%s".formatted(result.exitCode(), result.output()));
        }
        return true;
    }

    private record ProcessResult(int exitCode, String output) {}

    private static ProcessResult runProcess(List<String> command, long timeoutSeconds, String timeoutMessage)
            throws IOException, InterruptedException {
        var process = new ProcessBuilder(command).redirectErrorStream(true).start();
        var output = new StringBuilder();
        // Drain while waiting: Store CLI can emit many progress updates and fill a pipe.
        var reader = Thread.startVirtualThread(() -> {
            try (var stream = new java.io.InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8)) {
                var buffer = new char[2048];
                int read;
                while ((read = stream.read(buffer)) != -1) {
                    synchronized (output) {
                        output.append(buffer, 0, read);
                        if (output.length() > 16_384) output.delete(0, output.length() - 16_384);
                    }
                }
            } catch (IOException ignored) { /* Process termination closes the pipe. */ }
        });
        try {
            process.getOutputStream().close();
            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) throw new IOException(timeoutMessage);
            reader.join(1_000);
            synchronized (output) {
                return new ProcessResult(process.exitValue(), output.toString().strip());
            }
        } finally {
            if (process.isAlive()) process.destroyForcibly();
            process.getInputStream().close();
        }
    }

    public static void launch(Installation installation) throws IOException, InterruptedException {
        requireWindows();
        if (!officialAppId(installation.appId())) {
            throw new IOException("无效的基岩版应用标识");
        }
        run("Start-Process -FilePath explorer.exe -ArgumentList 'shell:AppsFolder\\" + installation.appId()
                + "' -ErrorAction Stop", "无法向 Windows 提交基岩版启动请求");
    }

    private static boolean officialAppId(String value) {
        return value.matches(java.util.regex.Pattern.quote(FAMILY) + "![A-Za-z0-9._-]+");
    }

    private static void requireWindows() throws IOException {
        if (!supported()) {
            throw new IOException("Minecraft for Windows 仅在 Windows 上提供");
        }
    }

    private static String run(String command, String errorMessage) throws IOException, InterruptedException {
        var powershell = Path.of(System.getenv().getOrDefault("SystemRoot", "C:\\Windows"),
                "System32", "WindowsPowerShell", "v1.0", "powershell.exe");
        var result = runProcess(List.of(powershell.toString(), "-NoLogo", "-NoProfile", "-NonInteractive",
                "-Command", command), 12, errorMessage);
        if (result.exitCode() != 0) throw new IOException(errorMessage + "：" + result.output());
        return result.output();
    }
}
