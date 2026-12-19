package top.aaachang.asciirenderer.ui;

import java.awt.Color;
import java.awt.Font;
import java.awt.GraphicsEnvironment;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/**
 * Palette and fonts shared by the ASCII Renderer UI.
 */
public final class Theme {

    public static final Color BG = new Color(0x070A0D);
    public static final Color HEADER = new Color(0x0B1015);
    public static final Color SIDEBAR = new Color(0x0C1217);
    public static final Color CANVAS = new Color(0x090D12);
    public static final Color PANEL_ALT = new Color(0x141C24);
    public static final Color TIP_BG = new Color(0x10171E);
    public static final Color BORDER = new Color(0x1C252E);
    public static final Color BORDER_STRONG = new Color(0x2A3744);

    public static final Color TEXT = new Color(0xEAF0F5);
    public static final Color TEXT_SOFT = new Color(0xB8C3CF);
    public static final Color MUTED = new Color(0x7E8B9A);
    public static final Color DIM = new Color(0x53606E);

    public static final Color ACCENT = new Color(0xC9F56A);
    public static final Color ACCENT_HOVER = new Color(0xD9FF82);
    public static final Color ACCENT_PRESSED = new Color(0xB2E24F);
    public static final Color ACCENT_INK = new Color(0x0A1008);
    public static final Color DANGER = new Color(0xFF6B6B);

    private static final String UI_FAMILY;
    private static final String MONO_FAMILY;

    static {
        Set<String> installed = new HashSet<>();
        try {
            installed.addAll(Arrays.asList(
                    GraphicsEnvironment.getLocalGraphicsEnvironment().getAvailableFontFamilyNames()));
        } catch (Throwable ignored) {
            // Headless or restricted environment: fall back to logical fonts.
        }
        UI_FAMILY = pick(installed,
                "Microsoft YaHei UI", "Microsoft YaHei", "PingFang SC", "Hiragino Sans GB",
                "Noto Sans CJK SC", "Source Han Sans SC", "Segoe UI", Font.SANS_SERIF);
        MONO_FAMILY = pick(installed,
                "JetBrains Mono", "Cascadia Mono", "Consolas", "SF Mono", "Menlo",
                "DejaVu Sans Mono", "Liberation Mono", Font.MONOSPACED);
    }

    private Theme() {
    }

    public static String uiFamily() {
        return UI_FAMILY;
    }

    public static String monoFamily() {
        return MONO_FAMILY;
    }

    public static Font ui(int size, int style) {
        return new Font(UI_FAMILY, style, Math.max(1, size));
    }

    public static Font mono(int size, int style) {
        return new Font(MONO_FAMILY, style, Math.max(1, size));
    }

    private static String pick(Set<String> installed, String... candidates) {
        for (String candidate : candidates) {
            if (installed.contains(candidate)) {
                return candidate;
            }
        }
        // Fall back to the logical family listed last (Font.SANS_SERIF / Font.MONOSPACED).
        return candidates[candidates.length - 1];
    }
}
