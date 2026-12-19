package top.aaachang.asciirenderer.core;

import java.util.Objects;

/**
 * Immutable snapshot of every knob that influences how a video frame is turned into ASCII.
 */
public record RenderSettings(
        int columns,
        CharsetPreset charset,
        Palette palette,
        float brightness,
        float contrast,
        boolean invert) {

    public static final int MIN_COLUMNS = 40;
    public static final int MAX_COLUMNS = 220;
    public static final int DEFAULT_COLUMNS = 100;

    public static final float MIN_BRIGHTNESS = -0.5f;
    public static final float MAX_BRIGHTNESS = 0.5f;
    public static final float MIN_CONTRAST = 0.5f;
    public static final float MAX_CONTRAST = 2.0f;

    public RenderSettings {
        columns = clampInt(columns, MIN_COLUMNS, MAX_COLUMNS);
        charset = Objects.requireNonNull(charset, "charset");
        palette = Objects.requireNonNull(palette, "palette");
        brightness = clampFloat(brightness, MIN_BRIGHTNESS, MAX_BRIGHTNESS);
        contrast = clampFloat(contrast, MIN_CONTRAST, MAX_CONTRAST);
    }

    public static RenderSettings defaults() {
        return new RenderSettings(DEFAULT_COLUMNS, CharsetPreset.CLASSIC, Palette.TRUE_COLOR, 0f, 1f, false);
    }

    public RenderSettings withColumns(int value) {
        return new RenderSettings(value, charset, palette, brightness, contrast, invert);
    }

    public RenderSettings withCharset(CharsetPreset value) {
        return new RenderSettings(columns, value, palette, brightness, contrast, invert);
    }

    public RenderSettings withPalette(Palette value) {
        return new RenderSettings(columns, charset, value, brightness, contrast, invert);
    }

    public RenderSettings withBrightness(float value) {
        return new RenderSettings(columns, charset, palette, value, contrast, invert);
    }

    public RenderSettings withContrast(float value) {
        return new RenderSettings(columns, charset, palette, brightness, value, invert);
    }

    public RenderSettings withInvert(boolean value) {
        return new RenderSettings(columns, charset, palette, brightness, contrast, value);
    }

    private static int clampInt(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private static float clampFloat(float value, float min, float max) {
        if (Float.isNaN(value)) {
            return min;
        }
        return Math.max(min, Math.min(max, value));
    }
}
