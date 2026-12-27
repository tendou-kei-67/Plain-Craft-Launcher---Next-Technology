package io.pclnt.minecraft;

import com.google.gson.Gson;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.jar.Manifest;
import java.util.regex.Pattern;
import java.util.zip.ZipFile;

/** An index of external server directories. Never launch, extract or modify a server on import. */
public final class LocalServers {
    public record Server(Path directory, String type, String version, String description, int port, String address) {
        public String name() { return directory.getFileName().toString(); }
        public String defaultIcon() {
            return "reference-icons/Duke-" + ((directory.hashCode() & 1) == 0 ? "A" : "B") + ".png";
        }

        /** Resolve the icon on the host. Never send the server directory to the browser. */
        public byte[] iconPng() throws IOException {
            var png = readIcon(directory.resolve("server-icon.png"));
            return png == null ? duke(defaultIcon()) : png;
        }

        public static byte[] duke(String resource) throws IOException {
            if (!resource.matches("reference-icons/Duke-[AB][.]png")) throw new IOException("无效的默认图标");
            try (var in = LocalServers.class.getResourceAsStream("/io/pclnt/ui/" + resource)) {
                if (in == null) throw new IOException("缺少默认服务器图标");
                return in.readAllBytes();
            }
        }

        public static boolean validIcon(byte[] bytes) {
            if (bytes.length > 1048576 || bytes.length < 24) return false;
            var header = java.nio.ByteBuffer.wrap(bytes);
            int w = header.getInt(16), h = header.getInt(20);
            return header.getLong(0) == 0x89504e470d0a1a0aL && header.getInt(12) == 0x49484452
                    && w > 0 && h > 0 && w <= 1024 && h <= 1024;
        }

        public static byte[] readIcon(Path file) {
            if (Files.isRegularFile(file, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                try (var in = Files.newInputStream(file, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                    var bytes = in.readNBytes(1048577);
                    if (validIcon(bytes)) {
                        var image = javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(bytes));
                        var png = new java.io.ByteArrayOutputStream();
                        if (image != null && javax.imageio.ImageIO.write(image,"png",png)) return png.toByteArray();
                    }
                } catch (IOException | IllegalArgumentException ignored) { /* Invalid or updating icon. */ }
            }
            return null;
        }
    }

    private static final Gson JSON = new Gson();
    private final Path index;

    public LocalServers(Path dataDirectory) {
        index = dataDirectory.resolve("local-servers.json");
    }

    private List<Path> paths() throws IOException {
        if (Files.notExists(index)) return List.of();
        try (var reader = Files.newBufferedReader(index)) {
            var entries = JSON.fromJson(reader, String[].class);
            if (entries == null) throw new IOException("服务器列表为空文件");
            var paths = new ArrayList<Path>();
            for (var entry : entries) {
                if (entry == null || !Path.of(entry).isAbsolute() || Path.of(entry).getFileName() == null)
                    throw new IOException("服务器列表中的路径无效");
                paths.add(Path.of(entry));
            }
            return paths;
        } catch (JsonParseException | IllegalArgumentException e) {
            throw new IOException("无法读取服务器列表，已保留原文件", e);
        }
    }

    public List<Server> list() throws IOException {
        var result = new ArrayList<Server>();
        for (var path : paths()) {
            try {
                result.add(inspect(path));
            } catch (IOException e) {
                result.add(new Server(path, "不可用", "", e.getMessage(), 0, ""));
            }
        }
        return result;
    }

    public synchronized Server add(Path folder) throws IOException {
        var directory = folder.toRealPath();
        var entries = new ArrayList<>(paths());
        if (entries.contains(directory)) throw new IOException("该服务器目录已经导入");
        var server = inspect(directory);
        entries.add(directory);
        Files.createDirectories(index.getParent());
        var temp = Files.createTempFile(index.getParent(), "local-servers-", ".tmp");
        try {
            Files.writeString(temp, JSON.toJson(entries.stream().map(Path::toString).toList()));
            try {
                Files.move(temp, index, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp, index, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temp);
        }
        return server;
    }

    private static final Pattern MC = Pattern.compile("(?<!\\d)(?<!\\d\\.)(1\\.\\d{1,2}(?:\\.\\d{1,2})?|2[6-9]\\.\\d{1,2}(?:\\.\\d{1,2})?)(?!\\d|\\.\\d)");
    private static final Map<String, String> NAMES = Map.ofEntries(
            Map.entry("paper", "Paper"), Map.entry("paperclip", "Paper"), Map.entry("purpur", "Purpur"),
            Map.entry("folia", "Folia"), Map.entry("pufferfish", "Pufferfish"), Map.entry("spigot", "Spigot"),
            Map.entry("craftbukkit", "CraftBukkit"), Map.entry("bukkit", "Bukkit"), Map.entry("arclight", "Arclight"),
            Map.entry("mohist", "Mohist"), Map.entry("magma", "Magma"), Map.entry("catserver", "CatServer"),
            Map.entry("forge", "Forge"), Map.entry("neoforge", "NeoForge"), Map.entry("fabric", "Fabric"),
            Map.entry("quilt", "Quilt"), Map.entry("velocity", "Velocity"), Map.entry("bungeecord", "BungeeCord"),
            Map.entry("waterfall", "Waterfall"), Map.entry("nukkit", "Nukkit"), Map.entry("powernukkitx", "PowerNukkitX"));

    private record Core(String type, String version) {}

    public static Server inspect(Path directory) throws IOException {
        if (!Files.isDirectory(directory) || directory.getFileName() == null) throw new IOException("服务器目录不存在或不可访问");
        var props = new Properties();
        var config = directory.resolve("server.properties");
        if (Files.isRegularFile(config)) {
            try (var input = Files.newInputStream(config)) {
                props.load(new StringReader(readText(input)));
            } catch (IllegalArgumentException e) {
                throw new IOException("server.properties 格式错误", e);
            }
        }
        var core = detect(directory, props);
        String motd = props.getProperty("motd", props.getProperty("server-name", ""));
        motd = motd.replaceAll("(?i)§[0-9a-fk-orx]", "").replaceAll("\\s+", " ").strip();
        int port = 0;
        try {
            port = Integer.parseInt(props.getProperty("server-port", "0").strip());
        } catch (NumberFormatException ignored) {}
        String address = props.getProperty("server-ip","").strip();
        if (List.of("0.0.0.0","::","[::]","0:0:0:0:0:0:0:0","*").contains(address)) address = "";
        return new Server(directory, core.type, core.version, motd, port > 0 && port <= 65535 ? port : 0, address);
    }

    private static Core detect(Path dir, Properties props) throws IOException {
        if (present(dir, "bedrock_server", "bedrock_server.exe")) return new Core("基岩版 BDS", "");
        if (present(dir, "PocketMine-MP.phar", "pocketmine.yml")) return new Core("PocketMine-MP", "");
        if (present(dir, "velocity.toml")) return new Core("Velocity", "");
        if (present(dir, "purpur.yml")) return new Core("Purpur", "");
        // A modded server often contains an unmodified Minecraft server.jar alongside its own launcher.
        Core fallback = null;
        for (Path jar : jars(dir)) {
            var core = jarInfo(jar);
            if (core == null) continue;
            if (!core.type.equals("原版") && !core.type.equals("Java 版")) return core;
            if (fallback == null || fallback.version.isEmpty()) fallback = core;
        }
        String version = fallback == null ? "" : fallback.version;
        for (var loader : List.of("net/neoforged/neoforge", "net/neoforged/forge", "net/minecraftforge/forge")) {
            var base = dir.resolve("libraries").resolve(loader);
            if (!Files.isDirectory(base)) continue;
            try (var versions = Files.list(base)) {
                var args = versions.filter(p -> present(p, "win_args.txt", "unix_args.txt")).findFirst();
                if (args.isPresent()) {
                    boolean neo = loader.contains("neoforged");
                    return new Core(neo ? "NeoForge" : "Forge", loader.endsWith("/neoforge") ? version : mcVersion(lower(args.get())));
                }
            }
        }
        if (present(dir, "fabric-server-launcher.properties")) return new Core("Fabric", version);
        if (present(dir, "quilt-server-launcher.properties")) return new Core("Quilt", version);
        if (present(dir, "config/paper-global.yml", "paper.yml")) return new Core("Paper", version);
        if (present(dir, "spigot.yml")) return new Core("Spigot", version);
        if (present(dir, "bukkit.yml")) return new Core("Bukkit", version);
        if (props.containsKey("server-portv6")) return new Core("基岩版", "");
        if (fallback != null) return fallback;
        if (props.containsKey("server-port") || props.containsKey("level-name") || props.containsKey("motd"))
            return new Core("Java 版", "");
        throw new IOException("未识别到服务端，请选择包含服务端核心或 server.properties 的根目录");
    }

    private static List<Path> jars(Path dir) throws IOException {
        try (var files = Files.list(dir)) {
            return files.filter(p -> lower(p).endsWith(".jar") && Files.isRegularFile(p))
                    .filter(p -> !lower(p).contains("installer") && !lower(p).startsWith("fabric-api-"))
                    .sorted(Comparator.comparing(LocalServers::lower)).toList();
        }
    }

    /** Resolve the same distribution as the list, without executing any directory scripts. */
    static Path javaEntry(Server server, boolean windows) throws IOException {
        Path root = server.directory();
        String type = server.type();
        if (type.equals("Forge") || type.equals("NeoForge")) {
            Path base = root.resolve(type.equals("Forge") ? "libraries/net/minecraftforge/forge" : "libraries/net/neoforged/neoforge");
            if (type.equals("NeoForge") && Files.notExists(base)) base = root.resolve("libraries/net/neoforged/forge");
            if (Files.isDirectory(base)) {
                try (var dirs = Files.list(base)) {
                    var args = dirs.map(dir -> dir.resolve(windows ? "win_args.txt" : "unix_args.txt"))
                            .filter(Files::isRegularFile).toList();
                    if (args.size() == 1) return args.getFirst();
                    if (args.size() > 1) throw new IOException("找到多个 " + type + " 启动参数文件，无法确定要使用的版本");
                }
            }
        }
        var matching = new ArrayList<Path>();
        var generic = new ArrayList<Path>();
        for (var jar : jars(root)) {
            Core core = jarInfo(jar);
            if (core == null) continue;
            if (core.type.equals(type)) matching.add(jar);
            else if (core.type.equals("Java 版")) generic.add(jar);
        }
        // Never fall through to a vanilla server.jar if a mod loader is missing.
        if (matching.isEmpty() && !List.of("Fabric", "Quilt", "Forge", "NeoForge").contains(type))
            matching.addAll(generic);
        if (matching.isEmpty()) throw new IOException("未找到可启动的 " + type + " 服务端核心，请检查服务器目录");
        if (matching.size() > 1) throw new IOException("找到多个 " + type + " 核心，请将不用的版本移出服务器根目录");
        return matching.getFirst();
    }

    private static Core jarInfo(Path path) {
        String file = lower(path);
        String named = NAMES.get(file.split("[-_.]", 2)[0]);
        String version = file.startsWith("neoforge") || file.startsWith("velocity") ? "" : mcVersion(file);
        String type = named;
        try (var zip = new ZipFile(path.toFile())) {
            String main = "";
            var manifest = zip.getEntry("META-INF/MANIFEST.MF");
            if (manifest != null) {
                try (var in = zip.getInputStream(manifest)) {
                    var attrs = new Manifest(new java.io.ByteArrayInputStream(in.readNBytes(262144))).getMainAttributes();
                    main = String.valueOf(attrs.getValue("Main-Class")).toLowerCase(Locale.ROOT);
                    String brand = attrs.getValue("Implementation-Title");
                    if (brand != null && named == null) type = NAMES.get(brand.toLowerCase(Locale.ROOT));
                }
            }
            if (main.startsWith("net.fabricmc.") && main.contains("server")) type = "Fabric";
            else if (main.startsWith("org.quiltmc.") && main.contains("server")) type = "Quilt";
            else if (main.startsWith("net.neoforged.")) type = "NeoForge";
            else if (main.startsWith("net.minecraftforge.")) type = "Forge";
            else if (main.startsWith("com.velocitypowered.")) type = "Velocity";
            else if (main.startsWith("net.md_5.bungee.") && type == null) type = "BungeeCord";
            else if (main.startsWith("cn.nukkit.") && type == null) type = "Nukkit";
            else if (type == null) {
                if (main.contains("paperclip") || zip.getEntry("io/papermc/paperclip/Paperclip.class") != null) type = "Paper";
                else if (zip.getEntry("org/spigotmc/SpigotConfig.class") != null) type = "Spigot";
                else if (main.startsWith("org.bukkit.craftbukkit.")) type = "CraftBukkit";
                else if (main.startsWith("net.minecraft.server.") || main.equals("net.minecraft.bundler.main")
                        || zip.getEntry("net/minecraft/server/MinecraftServer.class") != null) type = "原版";
            }
            var info = zip.getEntry("version.json");
            if (info != null) {
                try (var in = zip.getInputStream(info)) {
                    var json = JsonParser.parseString(readText(in));
                    if (json.isJsonObject() && json.getAsJsonObject().get("id") instanceof com.google.gson.JsonPrimitive id)
                        version = id.getAsString();
                }
            } else if (zip.getEntry("META-INF/versions.list") != null) {
                try (var in = zip.getInputStream(zip.getEntry("META-INF/versions.list"))) {
                    var fields = readText(in).split("\\t", 3);
                    if (fields.length == 3) version = fields[1].strip();
                }
            }
        } catch (IOException | JsonParseException | IllegalArgumentException ignored) {
            // A non-standard archive may still have a recognizable distribution name.
        }
        if (type == null && file.matches("minecraft[_-]server([.-].*)?\\.jar")) type = "原版";
        if (type == null && file.equals("server.jar")) type = "Java 版";
        return type == null ? null : new Core(type, version);
    }

    private static String readText(InputStream input) throws IOException {
        byte[] bytes = input.readNBytes(262145);
        if (bytes.length > 262144) throw new IOException("服务器配置文件过大");
        return new String(bytes, StandardCharsets.UTF_8).replaceFirst("^\uFEFF", "");
    }

    private static boolean present(Path dir, String... files) {
        for (String name : files) if (Files.isRegularFile(dir.resolve(name))) return true;
        return false;
    }

    private static String lower(Path path) { return path.getFileName().toString().toLowerCase(Locale.ROOT); }

    private static String mcVersion(String text) {
        var match = MC.matcher(text.replaceFirst("\\.jar$", ""));
        return match.find() ? match.group() : "";
    }
}
