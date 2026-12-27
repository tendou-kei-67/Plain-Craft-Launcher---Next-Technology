package io.pclnt.server;

import com.sun.net.httpserver.HttpExchange;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import javax.imageio.ImageIO;

/** The login page can only request these public, bundled resources. */
final class PanelAssets {
    private record Asset(String type, byte[] bytes, String tag) {
        Asset(String type, byte[] bytes) {
            this(type, bytes, "\"" + Integer.toHexString(java.util.Arrays.hashCode(bytes)) + "\"");
        }
    }
    private static final Set<String> WALLPAPERS = Set.of("/snow-cabin.png", "/pineapple.png", "/snow-tree.png");
    private final Map<String, Asset> wallpapers = new HashMap<>();
    private final Map<String, Asset> paths;
    final String symbols;

    PanelAssets() throws IOException {
        var duke = asset("image/png", "/io/pclnt/ui/reference-icons/Duke-A.png");
        paths = Map.of(
                "/detail.js",asset("text/javascript; charset=utf-8","detail.js"),
                "/library.js",asset("text/javascript; charset=utf-8","library.js"),
                "/detail.css",asset("text/css; charset=utf-8","detail.css"),
                "/Duke-A.png", duke,
                "/Duke-A.ico", new Asset("image/x-icon", legacyIcon(duke.bytes())),
                "/favicon.ico", asset("image/x-icon", "/io/pclnt/ui/pcl-shortcut.ico"),
                "/pcl-icon-48.png", asset("image/png", "/io/pclnt/ui/pcl-icon-48.png"),
                "/panel.css", asset("text/css; charset=utf-8", "panel.css"),
                "/panel.js", asset("text/javascript; charset=utf-8", "panel.js"));
        var sprite=new StringBuilder();
        for(String key:("refresh-cw settings power folder-open file-input image server copy trash-2 info pencil play "
                +"circle-minus circle-check upload heart-filled share-2 x arrow-up-down download puzzle layers package "
                +"boxes archive globe layout-dashboard user file-archive external-link").split(" ")){
            try(var in=PanelAssets.class.getResourceAsStream("/io/pclnt/ui/reference-icons/lucide/"+key+".svg")){
                if(in==null)continue;
                String svg=new String(in.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);
                sprite.append("<symbol id=\"i-").append(key).append("\" viewBox=\"0 0 24 24\">")
                    .append(svg,svg.indexOf('>',svg.indexOf("<svg"))+1,svg.lastIndexOf("</svg>")).append("</symbol>");
            }
        }
        symbols=sprite.toString();
    }

    private static Asset asset(String type, String name) throws IOException {
        try (var input = PanelAssets.class.getResourceAsStream(name)) {
            if (input == null) throw new IOException("缺少控制台资源 " + name);
            return new Asset(type, input.readAllBytes());
        }
    }

    // Only load the full-resolution PNGs that a browser actually selects.
    private synchronized Asset wallpaper(String path) throws IOException {
        var image = wallpapers.get(path);
        if (image == null) {
            image = asset("image/png", path.substring(1));
            wallpapers.put(path, image);
        }
        return image;
    }

    boolean serve(HttpExchange x) throws IOException {
        if (!("GET".equals(x.getRequestMethod()) || "HEAD".equals(x.getRequestMethod()))) return false;
        String path = x.getRequestURI().getRawPath();
        var item = WALLPAPERS.contains(path) ? wallpaper(path) : paths.get(path);
        if (item == null) return false;
        var headers = x.getResponseHeaders();
        headers.set("Content-Type", item.type());
        String tag = item.tag();
        headers.set("ETag", tag);
        headers.set("Cache-Control", "private, no-cache");
        if (tag.equals(x.getRequestHeaders().getFirst("If-None-Match"))) {
            x.sendResponseHeaders(304, -1);
        } else if ("HEAD".equals(x.getRequestMethod())) {
            x.sendResponseHeaders(200, -1);
        } else {
            x.sendResponseHeaders(200, item.bytes().length);
            x.getResponseBody().write(item.bytes());
        }
        return true;
    }

    // Older IE needs the bitmap form of ICO, including a bottom-up transparency mask.
    private static byte[] legacyIcon(byte[] png) throws IOException {
        int size = 32, length = 40 + size * size * 4 + size * 4;
        var image = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        var g = image.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            g.drawImage(ImageIO.read(new java.io.ByteArrayInputStream(png)), 0, 0, size, size, null);
        } finally { g.dispose(); }
        var data = ByteBuffer.allocate(22 + length).order(ByteOrder.LITTLE_ENDIAN);
        data.putShort((short)0).putShort((short)1).putShort((short)1);
        data.put((byte)size).put((byte)size).putShort((short)0).putShort((short)1).putShort((short)32);
        data.putInt(length).putInt(22);
        data.putInt(40).putInt(size).putInt(size * 2).putShort((short)1).putShort((short)32);
        data.position(22 + 40);
        for (int y = size-1; y >= 0; y--) {
            int mask = 0;
            for (int x = 0; x < size; x++) {
                int pixel = image.getRGB(x, y);
                data.putInt(pixel);
                if ((pixel >>> 24) < 128) mask |= 1 << (31 - x);
            }
            data.putInt(62 + size*size*4 + (size-1-y)*4, Integer.reverseBytes(mask));
        }
        return data.array();
    }
}
