package top.aaachang.asciirenderer.cli;

import org.bytedeco.ffmpeg.global.avutil;
import top.aaachang.asciirenderer.core.AsciiFrame;
import top.aaachang.asciirenderer.core.AsciiRecording;
import top.aaachang.asciirenderer.core.PlayerEngine;
import top.aaachang.asciirenderer.core.RenderSettings;
import top.aaachang.asciirenderer.core.RenderSettingsCodec;
import top.aaachang.asciirenderer.core.VideoInfo;

import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Headless terminal player used by the scripts generated from the desktop app.
 *
 * <p>Usage: {@code TerminalPlayer <video-file|recording.ascr> [key=value ...]}. A recording file
 * stores the already-rendered frames and plays without the source video; key/value tokens are
 * only used for the legacy video-file mode.</p>
 */
public final class TerminalPlayer {

    private static final boolean IS_WINDOWS =
            System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");

    private static final String ALT_SCREEN_ON = "\u001b[?1049h";
    private static final String ALT_SCREEN_OFF = "\u001b[?1049l";
    private static final String CURSOR_HIDE = "\u001b[?25l";
    private static final String CURSOR_SHOW = "\u001b[?25h";
    private static final String RESET = "\u001b[0m";
    private static final String HOME = "\u001b[H";
    private static final String CLEAR_SCREEN = "\u001b[2J";
    // Without this, terminals with alternate scroll mode (e.g. Windows Terminal) turn Ctrl+wheel
    // into arrow keys instead of font zoom while the alternate screen buffer is active.
    private static final String ALT_SCROLL_OFF = "\u001b[?1007l";

    private static final double ZOOM_STEP = 1.12;
    private static final int MIN_FONT_HEIGHT = 8;
    private static final int MAX_FONT_HEIGHT = 48;
    private static final int CONSOLE_FONT_INFOEX_SIZE = 84;
    private static final Object FONT_LOCK = new Object();

    private static final int ENABLE_MOUSE_INPUT = 0x0010;
    private static final int ENABLE_QUICK_EDIT_MODE = 0x0040;
    private static final int ENABLE_EXTENDED_FLAGS = 0x0080;
    private static final int ENABLE_VIRTUAL_TERMINAL_INPUT = 0x0200;
    private static final int MOUSE_WHEELED = 0x0004;
    private static final int LEFT_CTRL_PRESSED = 0x0008;
    private static final int RIGHT_CTRL_PRESSED = 0x0004;
    private static final int VK_CONTROL = 0x11;

    private static final int[] ENV_SIZE = parseEnvSize();

    private static MethodHandle winGetConsoleMode;
    private static MethodHandle winSetConsoleMode;
    private static MethodHandle winGetScreenBufferInfo;
    private static MethodHandle winGetNumberOfConsoleInputEvents;
    private static MethodHandle winReadConsoleInput;
    private static MethodHandle winGetAsyncKeyState;
    private static MethodHandle winGetConsoleWindow;
    private static MethodHandle winGetClassName;
    private static MethodHandle winGetCurrentConsoleFontEx;
    private static MethodHandle winSetCurrentConsoleFontEx;
    private static MemorySegment winHandle;
    private static MemorySegment winHandleIn;
    private static MemorySegment winScratch;
    private static MemorySegment winFontBase;
    private static MemorySegment winFontWork;
    private static int winFontBaseWidth;
    private static int winFontBaseHeight;
    private static int[] winFontZoomWidths = new int[0];
    private static int[] winFontZoomHeights = new int[0];
    private static int winFontZoomBaseIndex;
    private static volatile boolean fontZoomModified;
    private static int savedInputMode = -1;
    private static volatile boolean inputRunning;

    private TerminalPlayer() {
    }

    public static void main(String[] args) throws Exception {
        // FFmpeg's native diagnostics would otherwise be printed over the rendered picture.
        avutil.av_log_set_level(avutil.AV_LOG_QUIET);
        if (args.length < 1 || args[0] == null || args[0].isBlank()) {
            System.err.println("用法: TerminalPlayer <video-file|recording.ascr> [key=value ...]");
            System.exit(2);
            return;
        }
        Path input = Paths.get(args[0]);
        if (!Files.isRegularFile(input)) {
            System.err.println("找不到视频或录制文件：" + input);
            System.exit(1);
            return;
        }
        boolean recording = AsciiRecording.isRecordingFile(input);
        RenderSettings renderSettings = RenderSettings.defaults();
        if (!recording) {
            try {
                List<String> tokens = new ArrayList<>();
                for (int i = 1; i < args.length; i++) {
                    tokens.add(args[i]);
                }
                renderSettings = RenderSettingsCodec.decode(tokens);
            } catch (RuntimeException e) {
                System.err.println("无效的画面设置参数：" + e.getMessage());
                System.exit(2);
                return;
            }
        }

        initWindowsConsole();
        enableWindowsAnsi();
        // Zoom scales the console font (keeping the configured column count and detail) in the
        // classic console host; Windows Terminal keeps its own native Ctrl+wheel font zoom.
        boolean classicConsole = isClassicConsoleHost();
        boolean fontZoom = classicConsole && initWindowsFontZoom();
        boolean mouseInput = classicConsole && enableWindowsMouseInput();
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            inputRunning = false;
            restoreWindowsConsoleFont();
            restoreWindowsConsoleInput();
            System.out.print(RESET + CURSOR_SHOW + ALT_SCREEN_OFF);
            System.out.flush();
        }));

        System.out.print(ALT_SCREEN_ON + ALT_SCROLL_OFF + CURSOR_HIDE + HOME + CLEAR_SCREEN);
        System.out.flush();

        String error = null;
        try {
            error = recording
                    ? playRecording(input, fontZoom, mouseInput)
                    : playVideo(input, renderSettings, fontZoom, mouseInput);
        } catch (Throwable t) {
            error = t.getMessage() == null ? t.toString() : t.getMessage();
        } finally {
            inputRunning = false;
            restoreWindowsConsoleFont();
            restoreWindowsConsoleInput();
            System.out.print(RESET + CURSOR_SHOW + ALT_SCREEN_OFF);
            System.out.flush();
        }
        if (error != null) {
            System.err.println(error);
        }
        System.exit(error != null ? 1 : 0);
    }

    private static String playVideo(Path video, RenderSettings renderSettings,
            boolean fontZoom, boolean mouseInput) throws Exception {
        Object doneLock = new Object();
        AtomicBoolean done = new AtomicBoolean(false);
        AtomicReference<String> errorMessage = new AtomicReference<>();
        PlayerEngine[] holder = new PlayerEngine[1];
        PlayerEngine engine = new PlayerEngine(new PlayerEngine.Listener() {
            @Override
            public void onVideoLoaded(long generation, VideoInfo info) {
                holder[0].play();
            }

            @Override
            public void onFrame(long generation, AsciiFrame frame, long positionMicros) {
                printFrame(frame);
            }

            @Override
            public void onStateChanged(long generation, PlayerEngine.State state) {
                if (state == PlayerEngine.State.ENDED || state == PlayerEngine.State.ERROR) {
                    if (done.compareAndSet(false, true)) {
                        synchronized (doneLock) {
                            doneLock.notifyAll();
                        }
                    }
                }
            }

            @Override
            public void onError(long generation, String message) {
                errorMessage.set(message);
            }
        });
        holder[0] = engine;
        ZoomController zoom = new ZoomController(renderSettings, engine, fontZoom);
        if (mouseInput) {
            startWindowsInputThread(zoom);
        }
        // Queued before open() so the very first rendered frame already uses these settings.
        engine.setSettings(renderSettings);
        try {
            engine.open(video);
            synchronized (doneLock) {
                while (!done.get()) {
                    doneLock.wait();
                }
            }
        } finally {
            engine.close();
        }
        return errorMessage.get();
    }

    private static String playRecording(Path recording, boolean fontZoom, boolean mouseInput)
            throws Exception {
        try (AsciiRecording.Reader reader = new AsciiRecording.Reader(recording)) {
            AsciiRecording.Header header = reader.header();
            RenderSettings base = RenderSettings.defaults()
                    .withColumns(header.columns())
                    .withCharAspect(header.charAspect());
            ZoomController zoom = new ZoomController(base, null, fontZoom);
            if (mouseInput) {
                startWindowsInputThread(zoom);
            }
            long startNanos = System.nanoTime();
            long frameCount = 0;
            while (reader.next()) {
                long targetNanos = startNanos + reader.timestampUs() * 1000L;
                sleepUntil(targetNanos);
                printFrame(reader.frame());
                frameCount++;
            }
            if (frameCount == 0) {
                return "录制文件为空";
            }
            sleepNanos(Math.min(2_000_000_000L, header.frameDurationUs() * 1000L));
            return null;
        } catch (IOException ex) {
            String message = ex.getMessage();
            return "读取录制文件失败：" + (message == null ? ex.toString() : message);
        }
    }

    private static void sleepUntil(long targetNanos) throws InterruptedException {
        while (true) {
            long remaining = targetNanos - System.nanoTime();
            if (remaining <= 0L) {
                return;
            }
            sleepNanos(remaining);
        }
    }

    private static void sleepNanos(long nanos) throws InterruptedException {
        if (nanos <= 0L) {
            return;
        }
        long millis = nanos / 1_000_000L;
        int remainder = (int) (nanos % 1_000_000L);
        Thread.sleep(millis, remainder);
    }

    private static void printFrame(AsciiFrame frame) {
        int columns = frame.columns();
        int rows = frame.rows();
        int[] term = terminalSize();
        // Keep the configured column count; only clip to what the window can physically show so
        // that redrawing in place never wraps or scrolls.
        int visibleCols = term == null ? columns : Math.min(columns, Math.max(1, term[0]));
        int visibleRows = term == null ? rows : Math.min(rows, Math.max(1, term[1]));
        char[] chars = frame.chars();
        int[] colors = frame.colors();
        StringBuilder out = new StringBuilder(visibleRows * (visibleCols + 16) + 24);
        // Do not clear the whole screen per frame: that causes visible flicker. Repaint in place
        // with HOME, erase each row's tail, and erase rows left below the frame once per frame.
        out.append(HOME);
        int lastColor = -1;
        for (int row = 0; row < visibleRows; row++) {
            int offset = row * columns;
            int lastNonSpace = -1;
            for (int col = visibleCols - 1; col >= 0; col--) {
                if (chars[offset + col] != ' ') {
                    lastNonSpace = col;
                    break;
                }
            }
            // Spaces must be written as real characters so every glyph stays in its column.
            for (int col = 0; col <= lastNonSpace; col++) {
                int index = offset + col;
                char ch = chars[index];
                if (ch != ' ') {
                    int color = colors[index];
                    if (color != lastColor) {
                        out.append("\u001b[38;2;")
                                .append((color >> 16) & 0xFF).append(';')
                                .append((color >> 8) & 0xFF).append(';')
                                .append(color & 0xFF).append('m');
                        lastColor = color;
                    }
                }
                out.append(ch);
            }
            out.append(RESET).append("\u001b[K");
            if (row + 1 < visibleRows) {
                out.append("\r\n");
            }
            lastColor = -1;
        }
        out.append("\u001b[J");
        System.out.print(out);
        System.out.flush();
    }

    private static int[] terminalSize() {
        if (IS_WINDOWS) {
            int[] size = windowsConsoleSize();
            if (size != null) {
                return size;
            }
        }
        return ENV_SIZE;
    }

    private static int[] parseEnvSize() {
        try {
            int cols = Integer.parseInt(System.getenv("COLUMNS"));
            int lines = Integer.parseInt(System.getenv("LINES"));
            if (cols > 0 && lines > 0) {
                return new int[]{cols, lines};
            }
        } catch (RuntimeException ignored) {
            // No size hint on this platform.
        }
        return null;
    }

    /** Resolves the kernel32 entry points once; all handles stay valid for the process. */
    private static void initWindowsConsole() {
        if (!IS_WINDOWS) {
            return;
        }
        try {
            Arena arena = Arena.global();
            SymbolLookup kernel32 = loadKernel32(arena);
            if (kernel32 == null) {
                return;
            }
            Linker linker = Linker.nativeLinker();
            MethodHandle getStdHandle = linker.downcallHandle(
                    kernel32.find("GetStdHandle").orElseThrow(),
                    FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.JAVA_INT));
            winGetConsoleMode = linker.downcallHandle(
                    kernel32.find("GetConsoleMode").orElseThrow(),
                    FunctionDescriptor.of(ValueLayout.JAVA_INT,
                            ValueLayout.ADDRESS, ValueLayout.ADDRESS));
            winSetConsoleMode = linker.downcallHandle(
                    kernel32.find("SetConsoleMode").orElseThrow(),
                    FunctionDescriptor.of(ValueLayout.JAVA_INT,
                            ValueLayout.ADDRESS, ValueLayout.JAVA_INT));
            winGetScreenBufferInfo = linker.downcallHandle(
                    kernel32.find("GetConsoleScreenBufferInfo").orElseThrow(),
                    FunctionDescriptor.of(ValueLayout.JAVA_INT,
                            ValueLayout.ADDRESS, ValueLayout.ADDRESS));
            winGetNumberOfConsoleInputEvents = linker.downcallHandle(
                    kernel32.find("GetNumberOfConsoleInputEvents").orElseThrow(),
                    FunctionDescriptor.of(ValueLayout.JAVA_INT,
                            ValueLayout.ADDRESS, ValueLayout.ADDRESS));
            winReadConsoleInput = linker.downcallHandle(
                    kernel32.find("ReadConsoleInputW").orElseThrow(),
                    FunctionDescriptor.of(ValueLayout.JAVA_INT,
                            ValueLayout.ADDRESS, ValueLayout.ADDRESS,
                            ValueLayout.JAVA_INT, ValueLayout.ADDRESS));
            winGetConsoleWindow = linker.downcallHandle(
                    kernel32.find("GetConsoleWindow").orElseThrow(),
                    FunctionDescriptor.of(ValueLayout.ADDRESS));
            winGetCurrentConsoleFontEx = linker.downcallHandle(
                    kernel32.find("GetCurrentConsoleFontEx").orElseThrow(),
                    FunctionDescriptor.of(ValueLayout.JAVA_INT,
                            ValueLayout.ADDRESS, ValueLayout.JAVA_INT, ValueLayout.ADDRESS));
            winSetCurrentConsoleFontEx = linker.downcallHandle(
                    kernel32.find("SetCurrentConsoleFontEx").orElseThrow(),
                    FunctionDescriptor.of(ValueLayout.JAVA_INT,
                            ValueLayout.ADDRESS, ValueLayout.JAVA_INT, ValueLayout.ADDRESS));
            winHandle = (MemorySegment) getStdHandle.invoke(-11);
            winHandleIn = (MemorySegment) getStdHandle.invoke(-10);
            winScratch = arena.allocate(64);
            try {
                SymbolLookup user32 = loadSystemDll(arena, "user32.dll");
                if (user32 != null) {
                    winGetAsyncKeyState = linker.downcallHandle(
                            user32.find("GetAsyncKeyState").orElseThrow(),
                            FunctionDescriptor.of(ValueLayout.JAVA_SHORT, ValueLayout.JAVA_INT));
                    winGetClassName = linker.downcallHandle(
                            user32.find("GetClassNameW").orElseThrow(),
                            FunctionDescriptor.of(ValueLayout.JAVA_INT,
                                    ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.JAVA_INT));
                }
            } catch (Throwable ignored) {
                // Ctrl state from the mouse event record is still checked.
            }
        } catch (Throwable ignored) {
            // Redirected output or a runtime without FFM support; playback continues without them.
        }
    }

    /** Enables ANSI escape processing on Windows consoles (best effort). */
    private static void enableWindowsAnsi() {
        if (winGetConsoleMode == null) {
            return;
        }
        try {
            if ((int) winGetConsoleMode.invoke(winHandle, winScratch) != 0) {
                int current = winScratch.get(ValueLayout.JAVA_INT, 0);
                winSetConsoleMode.invoke(winHandle, current | 0x0004);
            }
        } catch (Throwable ignored) {
            // Keep going without VT mode.
        }
    }

    private static boolean enableWindowsMouseInput() {
        if (winHandleIn == null || winGetConsoleMode == null || winSetConsoleMode == null
                || winGetNumberOfConsoleInputEvents == null || winReadConsoleInput == null) {
            return false;
        }
        try {
            if ((int) winGetConsoleMode.invoke(winHandleIn, winScratch) == 0) {
                return false;
            }
            int mode = winScratch.get(ValueLayout.JAVA_INT, 0);
            savedInputMode = mode;
            int next = (mode | ENABLE_MOUSE_INPUT | ENABLE_EXTENDED_FLAGS)
                    & ~(ENABLE_QUICK_EDIT_MODE | ENABLE_VIRTUAL_TERMINAL_INPUT);
            return (int) winSetConsoleMode.invoke(winHandleIn, next) != 0;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static void restoreWindowsConsoleInput() {
        if (savedInputMode >= 0 && winHandleIn != null && winSetConsoleMode != null) {
            try {
                winSetConsoleMode.invoke(winHandleIn, savedInputMode);
            } catch (Throwable ignored) {
                // Best effort restore.
            }
            savedInputMode = -1;
        }
    }

    /**
     * True only when attached to the classic conhost window. Windows Terminal (ConPTY) handles
     * Ctrl+wheel font zoom natively, so there the wheel is left untouched.
     */
    private static boolean isClassicConsoleHost() {
        if (!IS_WINDOWS) {
            return false;
        }
        String wtSession = System.getenv("WT_SESSION");
        if (wtSession != null && !wtSession.isBlank()) {
            return false;
        }
        if (winGetConsoleWindow == null || winGetClassName == null) {
            return false;
        }
        try {
            MemorySegment window = (MemorySegment) winGetConsoleWindow.invoke();
            if (window == null || window.address() == 0) {
                return false;
            }
            try (Arena arena = Arena.ofConfined()) {
                MemorySegment buffer = arena.allocate(128);
                int length = (int) winGetClassName.invoke(window, buffer, 64);
                if (length <= 0) {
                    return false;
                }
                StringBuilder name = new StringBuilder(length);
                for (int i = 0; i < length; i++) {
                    name.append((char) buffer.get(ValueLayout.JAVA_SHORT, i * 2L));
                }
                return "ConsoleWindowClass".equals(name.toString());
            }
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean initWindowsFontZoom() {
        if (winGetCurrentConsoleFontEx == null || winSetCurrentConsoleFontEx == null
                || winHandle == null) {
            return false;
        }
        try {
            MemorySegment info = Arena.global().allocate(CONSOLE_FONT_INFOEX_SIZE);
            info.set(ValueLayout.JAVA_INT, 0, CONSOLE_FONT_INFOEX_SIZE);
            if ((int) winGetCurrentConsoleFontEx.invoke(winHandle, 0, info) == 0) {
                return false;
            }
            int width = info.get(ValueLayout.JAVA_SHORT, 8);
            int height = info.get(ValueLayout.JAVA_SHORT, 10);
            if (width <= 0 || height <= 0) {
                return false;
            }
            winFontBase = info;
            winFontBaseWidth = width;
            winFontBaseHeight = height;
            winFontWork = Arena.global().allocate(CONSOLE_FONT_INFOEX_SIZE);
            buildWindowsFontZoomTable();
            return winFontZoomHeights.length > 0;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static void buildWindowsFontZoomTable() {
        List<Integer> smaller = new ArrayList<>();
        int height = winFontBaseHeight;
        while (height > MIN_FONT_HEIGHT) {
            int next = (int) Math.round(height / ZOOM_STEP);
            if (next >= height) {
                next = height - 1;
            }
            if (next < MIN_FONT_HEIGHT) {
                next = MIN_FONT_HEIGHT;
            }
            smaller.add(next);
            height = next;
        }
        List<Integer> larger = new ArrayList<>();
        height = winFontBaseHeight;
        while (height < MAX_FONT_HEIGHT) {
            int next = (int) Math.round(height * ZOOM_STEP);
            if (next <= height) {
                next = height + 1;
            }
            if (next > MAX_FONT_HEIGHT) {
                next = MAX_FONT_HEIGHT;
            }
            larger.add(next);
            height = next;
        }
        int total = smaller.size() + 1 + larger.size();
        int[] heights = new int[total];
        int index = 0;
        for (int i = smaller.size() - 1; i >= 0; i--) {
            heights[index++] = smaller.get(i);
        }
        winFontZoomBaseIndex = index;
        heights[index++] = winFontBaseHeight;
        for (int value : larger) {
            heights[index++] = value;
        }
        int[] widths = new int[total];
        for (int i = 0; i < total; i++) {
            widths[i] = Math.max(2, (int) Math.round(
                    winFontBaseWidth * heights[i] / (double) winFontBaseHeight));
        }
        winFontZoomHeights = heights;
        winFontZoomWidths = widths;
    }

    private static boolean applyWindowsFontZoom(int index) {
        if (winFontBase == null || index < 0 || index >= winFontZoomHeights.length) {
            return false;
        }
        synchronized (FONT_LOCK) {
            try {
                if (index == winFontZoomBaseIndex) {
                    return (int) winSetCurrentConsoleFontEx.invoke(winHandle, 0, winFontBase) != 0;
                }
                MemorySegment.copy(winFontBase, 0, winFontWork, 0, CONSOLE_FONT_INFOEX_SIZE);
                winFontWork.set(ValueLayout.JAVA_SHORT, 8, (short) winFontZoomWidths[index]);
                winFontWork.set(ValueLayout.JAVA_SHORT, 10, (short) winFontZoomHeights[index]);
                return (int) winSetCurrentConsoleFontEx.invoke(winHandle, 0, winFontWork) != 0;
            } catch (Throwable ignored) {
                return false;
            }
        }
    }

    private static void restoreWindowsConsoleFont() {
        if (winFontBase == null || !fontZoomModified) {
            return;
        }
        applyWindowsFontZoom(winFontZoomBaseIndex);
        fontZoomModified = false;
    }

    private static void startWindowsInputThread(ZoomController zoom) {
        inputRunning = true;
        Thread thread = new Thread(() -> {
            try (Arena arena = Arena.ofConfined()) {
                MemorySegment count = arena.allocate(ValueLayout.JAVA_INT);
                MemorySegment records = arena.allocate(20L * 32L);
                while (inputRunning) {
                    count.set(ValueLayout.JAVA_INT, 0, 0);
                    if ((int) winGetNumberOfConsoleInputEvents.invoke(winHandleIn, count) == 0) {
                        break;
                    }
                    int available = count.get(ValueLayout.JAVA_INT, 0);
                    if (available <= 0) {
                        Thread.sleep(15L);
                        continue;
                    }
                    count.set(ValueLayout.JAVA_INT, 0, 0);
                    if ((int) winReadConsoleInput.invoke(winHandleIn, records,
                            Math.min(available, 32), count) == 0) {
                        break;
                    }
                    int read = count.get(ValueLayout.JAVA_INT, 0);
                    for (int i = 0; i < read; i++) {
                        handleInputRecord(records, i * 20L, zoom);
                    }
                }
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            } catch (Throwable ignored) {
                // Input monitoring is best effort.
            }
        }, "terminal-zoom-input");
        thread.setDaemon(true);
        thread.start();
    }

    private static void handleInputRecord(MemorySegment records, long base, ZoomController zoom) {
        short eventType = records.get(ValueLayout.JAVA_SHORT, base);
        if (eventType == 1) {
            // KEY_EVENT_RECORD: BOOL bKeyDown at +4, WCHAR UnicodeChar at +14.
            if (records.get(ValueLayout.JAVA_INT, base + 4) == 0) {
                return;
            }
            char ch = records.get(ValueLayout.JAVA_CHAR, base + 14);
            if (ch == '+' || ch == '=') {
                zoom.zoomSteps(1);
            } else if (ch == '-' || ch == '_') {
                zoom.zoomSteps(-1);
            } else if (ch == '0') {
                zoom.reset();
            }
        } else if (eventType == 2) {
            // MOUSE_EVENT_RECORD: wheel delta in high word of dwButtonState (+8),
            // dwControlKeyState at +12, dwEventFlags at +16.
            int eventFlags = records.get(ValueLayout.JAVA_INT, base + 16);
            if ((eventFlags & MOUSE_WHEELED) == 0) {
                return;
            }
            int controlState = records.get(ValueLayout.JAVA_INT, base + 12);
            boolean ctrl = (controlState & (LEFT_CTRL_PRESSED | RIGHT_CTRL_PRESSED)) != 0
                    || isCtrlPhysicallyDown();
            if (!ctrl) {
                return;
            }
            short delta = records.get(ValueLayout.JAVA_SHORT, base + 10);
            zoom.wheelDelta(delta);
        }
    }

    private static boolean isCtrlPhysicallyDown() {
        if (winGetAsyncKeyState == null) {
            return false;
        }
        try {
            return (short) winGetAsyncKeyState.invoke(VK_CONTROL) < 0;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static int[] windowsConsoleSize() {
        if (winGetScreenBufferInfo == null) {
            return null;
        }
        try {
            if ((int) winGetScreenBufferInfo.invoke(winHandle, winScratch) == 0) {
                return null;
            }
            // CONSOLE_SCREEN_BUFFER_INFO.srWindow: Left(10), Top(12), Right(14), Bottom(16).
            short left = winScratch.get(ValueLayout.JAVA_SHORT, 10);
            short top = winScratch.get(ValueLayout.JAVA_SHORT, 12);
            short right = winScratch.get(ValueLayout.JAVA_SHORT, 14);
            short bottom = winScratch.get(ValueLayout.JAVA_SHORT, 16);
            int cols = right - left + 1;
            int rows = bottom - top + 1;
            return cols > 0 && rows > 0 ? new int[]{cols, rows} : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static SymbolLookup loadKernel32(Arena arena) {
        return loadSystemDll(arena, "kernel32.dll");
    }

    private static SymbolLookup loadSystemDll(Arena arena, String fileName) {
        String systemRoot = System.getenv("SystemRoot");
        if (systemRoot != null && !systemRoot.isBlank()) {
            Path dll = Paths.get(systemRoot, "System32", fileName);
            if (Files.isRegularFile(dll)) {
                try {
                    return SymbolLookup.libraryLookup(dll, arena);
                } catch (Throwable ignored) {
                    // Fall through to the plain library name.
                }
            }
        }
        String baseName = fileName.endsWith(".dll")
                ? fileName.substring(0, fileName.length() - 4) : fileName;
        for (String candidate : new String[]{fileName, baseName}) {
            try {
                return SymbolLookup.libraryLookup(candidate, arena);
            } catch (Throwable ignored) {
                // Try the next spelling.
            }
        }
        return null;
    }

    /**
     * Ctrl+wheel zoom (plus {@code +}/{@code -}/{@code 0} keys). In the classic console host it
     * scales the console font so characters grow/shrink while the configured column count and
     * detail stay the same; if font scaling is unavailable it falls back to changing the column
     * count.
     */
    private static final class ZoomController {

        private final RenderSettings base;
        private final PlayerEngine engine;
        private final boolean fontZoom;
        private final Object lock = new Object();
        private int zoomIndex;
        private double pendingNotches;
        private int currentColumns;

        ZoomController(RenderSettings base, PlayerEngine engine, boolean fontZoom) {
            this.base = base;
            this.engine = engine;
            this.fontZoom = fontZoom;
            this.zoomIndex = fontZoom ? winFontZoomBaseIndex : 0;
            this.currentColumns = base.columns();
        }

        void wheelDelta(int delta) {
            if (delta == 0) {
                return;
            }
            synchronized (lock) {
                pendingNotches += delta / 120.0;
                int steps = (int) Math.floor(Math.abs(pendingNotches)) * (pendingNotches < 0 ? -1 : 1);
                if (steps == 0) {
                    return;
                }
                pendingNotches -= steps;
                zoomStepsLocked(steps);
            }
        }

        void zoomSteps(int steps) {
            synchronized (lock) {
                zoomStepsLocked(steps);
            }
        }

        private void zoomStepsLocked(int steps) {
            if (steps == 0) {
                return;
            }
            if (fontZoom) {
                zoomFontStepsLocked(steps);
                return;
            }
            if (engine == null) {
                return;
            }
            int targetIndex = zoomIndex + steps;
            int columns = columnsFor(targetIndex);
            if (columns == currentColumns && targetIndex != zoomIndex) {
                // Already at the smallest or largest allowed column count.
                return;
            }
            zoomIndex = targetIndex;
            if (columns != currentColumns) {
                currentColumns = columns;
                engine.setSettings(base.withColumns(columns));
            }
        }

        private void zoomFontStepsLocked(int steps) {
            if (winFontZoomHeights.length == 0) {
                return;
            }
            int target = zoomIndex + steps;
            if (target < 0) {
                target = 0;
            } else if (target >= winFontZoomHeights.length) {
                target = winFontZoomHeights.length - 1;
            }
            if (target == zoomIndex) {
                return;
            }
            if (!applyWindowsFontZoom(target)) {
                return;
            }
            zoomIndex = target;
            fontZoomModified = target != winFontZoomBaseIndex;
        }

        void reset() {
            synchronized (lock) {
                pendingNotches = 0.0;
                if (fontZoom) {
                    if (zoomIndex != winFontZoomBaseIndex || fontZoomModified) {
                        applyWindowsFontZoom(winFontZoomBaseIndex);
                        zoomIndex = winFontZoomBaseIndex;
                        fontZoomModified = false;
                    }
                    return;
                }
                if (engine == null) {
                    return;
                }
                zoomIndex = 0;
                if (currentColumns != base.columns()) {
                    currentColumns = base.columns();
                    engine.setSettings(base);
                }
            }
        }

        private int columnsFor(int index) {
            long columns = Math.round(base.columns() * Math.pow(ZOOM_STEP, index));
            return (int) Math.max(RenderSettings.MIN_COLUMNS,
                    Math.min(RenderSettings.MAX_COLUMNS, columns));
        }
    }
}
