package io.pclnt.minecraft;

import com.sun.jna.Library;
import com.sun.jna.Native;
import com.sun.jna.NativeLibrary;
import com.sun.jna.NativeLong;
import com.sun.jna.Pointer;
import com.sun.jna.ptr.IntByReference;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/** Checks for a window owned by the game JVM, excluding helper and loader windows. */
public final class GameWindowDetection {
    private static final Pattern X_WINDOW = Pattern.compile("0x[0-9a-fA-F]+");
    private static final Pattern X_PID = Pattern.compile("(?m)^_NET_WM_PID\\s*=\\s*(\\d+)\\s*$");
    private static final Pattern X_TITLE = Pattern.compile("(?m)^(?:_NET_WM_NAME|WM_NAME)\\s*=\\s*\"(.*)\"\\s*$");

    private GameWindowDetection() {}

    static boolean isGameTitle(String title) {
        return !title.isBlank() && !title.equals("SDL_app") && !title.equals("PopupMessageWindow") && !title.startsWith("GLFW")
                && !title.startsWith("FML") && !title.startsWith("Quilt Loader") && !title.endsWith("Hidden Utility Window");
    }

    public static boolean available() {
        return !VanillaInstaller.platform().equals("linux") || System.getenv("DISPLAY") != null && Files.isExecutable(Path.of("/usr/bin/xprop"));
    }

    public static boolean visible(Process process) throws InterruptedException {
        if (!process.isAlive()) return false;
        return switch (VanillaInstaller.platform()) {
            case "windows" -> GameWindowTitle.visible(process);
            case "osx" -> MacWindows.visible(process.pid());
            default -> available() && x11Visible(process.pid());
        };
    }

    private static boolean x11Visible(long pid) throws InterruptedException {
        var windows = X_WINDOW.matcher(xprop("-root", "_NET_CLIENT_LIST"));
        while (windows.find()) {
            String info = xprop("-id", windows.group(), "_NET_WM_PID", "WM_STATE", "_NET_WM_NAME", "WM_NAME");
            var owner = X_PID.matcher(info);
            if (!owner.find() || !owner.group(1).equals(Long.toString(pid)) || !info.contains("window state: Normal")) continue;
            var title = X_TITLE.matcher(info);
            if (title.find() && isGameTitle(title.group(1))) return true;
        }
        return false;
    }

    private static String xprop(String... arguments) throws InterruptedException {
        var command = new java.util.ArrayList<>(java.util.List.of("/usr/bin/xprop", "-notype"));
        command.addAll(java.util.List.of(arguments));
        Process lookup = null;
        try {
            var builder = new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.DISCARD);
            builder.environment().put("LC_ALL", "C");
            lookup = builder.start();
            if (lookup.waitFor(2, TimeUnit.SECONDS) && lookup.exitValue() == 0) {
                return new String(lookup.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            }
        } catch (IOException ignored) {
            // The compositor or the window can disappear between checks.
        } finally {
            if (lookup != null && lookup.isAlive()) lookup.destroyForcibly();
        }
        return "";
    }

    public interface Quartz extends Library {
        Pointer CGWindowListCopyWindowInfo(int options, int relativeToWindow);
    }

    public interface CoreFoundation extends Library {
        NativeLong CFArrayGetCount(Pointer array);
        Pointer CFArrayGetValueAtIndex(Pointer array, NativeLong index);
        Pointer CFDictionaryGetValue(Pointer dictionary, Pointer key);
        byte CFNumberGetValue(Pointer number, NativeLong type, IntByReference value);
        byte CFStringGetCString(Pointer string, byte[] buffer, NativeLong capacity, int encoding);
        void CFRelease(Pointer object);
    }

    private static final class MacWindows {
        private static final Quartz QUARTZ = Native.load("CoreGraphics", Quartz.class);
        private static final CoreFoundation CF = Native.load("CoreFoundation", CoreFoundation.class);
        private static final Pointer OWNER = key("kCGWindowOwnerPID");
        private static final Pointer LEVEL = key("kCGWindowLayer");
        private static final Pointer NAME = key("kCGWindowName");

        private static Pointer key(String name) {
            return NativeLibrary.getInstance("CoreGraphics").getGlobalVariableAddress(name).getPointer(0);
        }

        private static boolean visible(long pid) {
            // On-screen windows, excluding desktop elements.
            var windows = QUARTZ.CGWindowListCopyWindowInfo(1 | 16, 0);
            if (windows == null) return false;
            try {
                long length = CF.CFArrayGetCount(windows).longValue();
                for (long i = 0; i < length; i++) {
                    var window = CF.CFArrayGetValueAtIndex(windows, new NativeLong(i));
                    if (number(window, OWNER) != pid || number(window, LEVEL) != 0) continue;
                    var title = CF.CFDictionaryGetValue(window, NAME);
                    var bytes = new byte[1024];
                    if (title != null && CF.CFStringGetCString(title, bytes, new NativeLong(bytes.length), 0x08000100) != 0
                            && isGameTitle(Native.toString(bytes, StandardCharsets.UTF_8))) return true;
                }
                return false;
            } finally {
                CF.CFRelease(windows);
            }
        }

        private static int number(Pointer dictionary, Pointer key) {
            var number = CF.CFDictionaryGetValue(dictionary, key);
            var value = new IntByReference();
            return number == null || CF.CFNumberGetValue(number, new NativeLong(3), value) == 0 ? -1 : value.getValue();
        }
    }
}
