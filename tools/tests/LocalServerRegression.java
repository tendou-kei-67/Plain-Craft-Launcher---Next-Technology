package io.pclnt.ui;

import io.pclnt.minecraft.LocalServers;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.jar.Attributes;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import java.util.zip.ZipEntry;

public class LocalServerRegression {
    static void core(Path file, String main) throws IOException {
        var manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        manifest.getMainAttributes().put(Attributes.Name.MAIN_CLASS, main);
        try (var out = new JarOutputStream(Files.newOutputStream(file), manifest)) {
            out.putNextEntry(new ZipEntry("META-INF/versions.list"));
            out.write("hash\t1.21.4\tserver.jar\n".getBytes());
        }
    }

    public static void main(String[] args) throws Exception {
        var tmp = Files.createTempDirectory(Path.of("target"), "server-test-").toAbsolutePath();
        var registry = new LocalServers(tmp);
        var survival = Files.createDirectory(tmp.resolve("生存 服"));
        core(survival.resolve("server.jar"), "io.papermc.paperclip.Main");
        var config = "motd=§a你好\\u0020世界\nserver-port=25568\n";
        Files.writeString(survival.resolve("server.properties"), config);
        var first = registry.add(survival);
        var originalIcon = first.iconPng();
        var icon = survival.resolve("server-icon.png");
        Files.writeString(icon,"invalid");
        if(!java.util.Arrays.equals(originalIcon,first.iconPng())) throw new AssertionError("fallback icon");
        javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(64,64,2),"png",icon.toFile());
        if(javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(first.iconPng())).getWidth()!=64)
            throw new AssertionError("server icon");
        if (!first.type().equals("Paper") || !first.version().equals("1.21.4") || first.port() != 25568 ||
                !first.description().equals("你好 世界") || !Files.readString(survival.resolve("server.properties")).equals(config))
            throw new AssertionError(first);
        for (var bad : List.of(survival.resolve("."), Files.createDirectory(tmp.resolve("empty")))) {
            try { registry.add(bad); throw new AssertionError(bad); } catch (IOException expected) {}
        }
        if (!new LocalServers(tmp).list().equals(List.of(first))) throw new AssertionError("reload");
        for (String item : List.of("bedrock_server.exe=基岩版 BDS", "velocity.toml=Velocity", "spigot.yml=Spigot",
                "paper-1.21.4-120.jar=Paper", "purpur-1.20.1.jar=Purpur", "quilt-server-launch.jar=Quilt",
                "libraries/net/minecraftforge/forge/1.20.1-47.1/win_args.txt=Forge",
                "libraries/net/neoforged/neoforge/21.4.0/unix_args.txt=NeoForge", "PocketMine-MP.phar=PocketMine-MP")) {
            var pair = item.split("=");
            var folder = Files.createTempDirectory(tmp, "core");
            var file = folder.resolve(pair[0]);
            Files.createDirectories(file.getParent());
            Files.createFile(file);
            var server = registry.add(folder);
            if (!server.type().equals(pair[1])) throw new AssertionError(server);
        }
        var modded = Files.createDirectory(tmp.resolve("modded"));
        Files.createFile(modded.resolve("fabric-api-0.120.0.jar"));
        try { registry.add(modded); throw new AssertionError("client mod accepted"); } catch (IOException expected) {}
        var installer = Files.createDirectory(tmp.resolve("installer"));
        Files.createFile(installer.resolve("fabric-server-mc.1.20.1-loader.0.15.6-launcher.1.0.1.jar"));
        if (!LocalServers.inspect(installer).version().equals("1.20.1")) throw new AssertionError("Fabric version");
        core(modded.resolve("server.jar"), "net.minecraft.bundler.Main");
        if (!LocalServers.inspect(modded).type().equals("原版")) throw new AssertionError();
        core(modded.resolve("start.jar"), "net.fabricmc.loader.impl.launch.server.FabricServerLauncher");
        if (!registry.add(modded).type().equals("Fabric")) throw new AssertionError();
        Files.move(survival, tmp.resolve("moved"));
        if (!registry.list().getFirst().type().equals("不可用")) throw new AssertionError();
        var index = tmp.resolve("local-servers.json");
        Files.writeString(index, "{invalid");
        try { registry.add(tmp.resolve("moved")); throw new AssertionError(); } catch (IOException expected) {}
        if (!Files.readString(index).equals("{invalid")) throw new AssertionError("corrupt index overwritten");
        System.out.println("Local server import and persistence OK");
    }
}
