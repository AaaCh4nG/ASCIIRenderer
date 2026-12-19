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

    public static final Color BG = new Color(0x0A0A0A);
    public static final Color HEADER = new Color(0x0F0F0F);
    public static final Color SIDEBAR = new Color(0x101010);
    public static final Color CANVAS = new Color(0x0C0C0C);
    public static final Color PANEL_ALT = new Color(0x1A1A1A);
    public static final Color TIP_BG = new Color(0x141414);
    public static final Color BORDER = new Color(0x262626);
    public static final Color BORDER_STRONG = new Color(0x3A3A3A);

    public static final Color TEXT = new Color(0xF5F5F5);
    public static final Color TEXT_SOFT = new Color(0xC8C8C8);
    public static final Color MUTED = new Color(0x8F8F8F);
    public static final Color DIM = new Color(0x5C5C5C);

    public static final Color ACCENT = new Color(0xFFFFFF);
    public static final Color ACCENT_HOVER = new Color(0xE6E6E6);
    public static final Color ACCENT_PRESSED = new Color(0xCFCFCF);
    public static final Color ACCENT_INK = new Color(0x0A0A0A);
    public static final Color DANGER = new Color(0xE0E0E0);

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
