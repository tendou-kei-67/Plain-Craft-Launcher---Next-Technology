package io.pclnt.minecraft;

import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.WString;
import com.sun.jna.ptr.IntByReference;
import com.sun.jna.win32.StdCallLibrary;
import java.nio.file.Path;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

final class GameWindowTitle {
    private static final Set<String> GAME_CLASSES = Set.of("GLFW30", "LWJGL", "SDL_app", "SunAwtFrame");
    private static final int WM_SETTEXT = 0x000c;
    private static final int SMTO_ABORTIFHUNG = 0x0002;
    private static final int SW_MAXIMIZE = 3;
    private static final ConcurrentHashMap<Process, Pointer> RENAMED_WINDOWS = new ConcurrentHashMap<>();

    public interface WindowVisitor extends StdCallLibrary.StdCallCallback {
        boolean visit(Pointer window, Pointer data);
    }

    public interface User32 extends StdCallLibrary {
        boolean EnumWindows(WindowVisitor visitor, Pointer data);
        boolean IsWindowVisible(Pointer window);
        int GetWindowThreadProcessId(Pointer window, IntByReference pid);
        int GetClassNameW(Pointer window, char[] buffer, int capacity);
        int GetWindowTextW(Pointer window, char[] buffer, int capacity);
        boolean ShowWindowAsync(Pointer window, int command);
        Pointer SendMessageTimeoutW(Pointer window, int message, Pointer wParam, WString text, int flags,
                                    int timeout, Pointer result);
    }

    private GameWindowTitle() {}

    private record Window(Pointer handle, String title) {}

    private static final class NativeWindows {
        private static final User32 USER = Native.load("user32", User32.class);
    }

    static boolean visible(Process process) {
        return find(process) != null;
    }

    private static boolean ownsWindow(Process process, long pid) {
        if (pid == process.pid()) return true;
        // Oracle javapath can keep the launched process alive as a shim while
        // its direct Java child owns the game window. Never match by title alone.
        return ProcessHandle.of(pid)
                .filter(child -> child.parent().filter(process.toHandle()::equals).isPresent())
                .flatMap(child -> child.info().command())
                .map(command -> Path.of(command).getFileName().toString())
                .filter(name -> name.equalsIgnoreCase("javaw.exe") || name.equalsIgnoreCase("java.exe"))
                .isPresent();
    }

    private static Window find(Process process) {
        var user = NativeWindows.USER;
        var owner = new IntByReference();
        var buffer = new char[512];
        var found = new Window[1];
        user.EnumWindows((handle, data) -> {
            if (!process.isAlive()) return false;
            if (!user.IsWindowVisible(handle)) return true;
            int length = user.GetClassNameW(handle, buffer, buffer.length);
            if (!GAME_CLASSES.contains(new String(buffer, 0, length))) return true;
            if (user.GetWindowThreadProcessId(handle, owner) == 0
                    || !ownsWindow(process, Integer.toUnsignedLong(owner.getValue()))) return true;
            length = user.GetWindowTextW(handle, buffer, buffer.length);
            String title = new String(buffer, 0, length);
            if (!handle.equals(RENAMED_WINDOWS.get(process)) && !GameWindowDetection.isGameTitle(title)) return true;
            found[0] = new Window(handle, title);
            return false;
        }, null);
        return found[0];
    }

    static void watch(Process process, Supplier<String> title, boolean maximize) {
        // The loop calls native code and never touches the JavaFX application thread.
        Thread.ofVirtual().name("Minecraft window title " + process.pid()).start(() -> {
            try {
                boolean pendingMaximize = maximize;
                long maximizeAt = 0;
                Pointer pendingWindow = null;
                while (process.isAlive() && (title != null || pendingMaximize)) {
                    var window = find(process);
                    if (window != null) {
                        if (pendingMaximize) {
                            if (!window.handle().equals(pendingWindow)) {
                                pendingWindow = window.handle();
                                maximizeAt = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(2);
                            } else if (System.nanoTime() >= maximizeAt) {
                                NativeWindows.USER.ShowWindowAsync(window.handle(), SW_MAXIMIZE);
                                pendingMaximize = false;
                            }
                        }
                        if (title != null && !pendingMaximize) {
                            String desired = title.get();
                            if (!window.title().equals(desired)) {
                                // Keep recognizing this verified HWND even if the custom title looks like a splash.
                                RENAMED_WINDOWS.put(process, window.handle());
                                NativeWindows.USER.SendMessageTimeoutW(window.handle(), WM_SETTEXT, null, new WString(desired),
                                        SMTO_ABORTIFHUNG, 100, null);
                            }
                        }
                    } else {
                        pendingWindow = null;
                    }
                    Thread.sleep(200);
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            } catch (LinkageError | RuntimeException error) {
                System.getLogger(GameWindowTitle.class.getName()).log(System.Logger.Level.WARNING, "无法调整 Minecraft 窗口", error);
            } finally {
                if (title != null) RENAMED_WINDOWS.remove(process);
            }
        });
    }
}
