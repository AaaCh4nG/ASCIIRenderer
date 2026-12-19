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
        boolean invert,
        float hue,
        float saturation,
        boolean dither,
        float edgeEnhance,
        float charAspect,
        Orientation orientation) {

    public static final int MIN_COLUMNS = 40;
    public static final int MAX_COLUMNS = 220;
    public static final int DEFAULT_COLUMNS = 100;

    public static final float MIN_BRIGHTNESS = -0.5f;
    public static final float MAX_BRIGHTNESS = 0.5f;
    public static final float MIN_CONTRAST = 0.5f;
    public static final float MAX_CONTRAST = 2.0f;
    public static final float MIN_HUE = 0.0f;
    public static final float MAX_HUE = 360.0f;
    public static final float MIN_SATURATION = 0.0f;
    public static final float MAX_SATURATION = 2.0f;
    public static final float MIN_EDGE_ENHANCE = 0.0f;
    public static final float MAX_EDGE_ENHANCE = 1.0f;
    public static final float MIN_CHAR_ASPECT = 0.3f;
    public static final float MAX_CHAR_ASPECT = 0.8f;
    public static final float DEFAULT_CHAR_ASPECT = 0.5f;

    public RenderSettings {
        columns = clampInt(columns, MIN_COLUMNS, MAX_COLUMNS);
        charset = Objects.requireNonNull(charset, "charset");
        palette = Objects.requireNonNull(palette, "palette");
        brightness = clampFloat(brightness, MIN_BRIGHTNESS, MAX_BRIGHTNESS);
        contrast = clampFloat(contrast, MIN_CONTRAST, MAX_CONTRAST);
        hue = clampFloat(hue, MIN_HUE, MAX_HUE);
        saturation = clampFloat(saturation, MIN_SATURATION, MAX_SATURATION);
        edgeEnhance = clampFloat(edgeEnhance, MIN_EDGE_ENHANCE, MAX_EDGE_ENHANCE);
        charAspect = clampFloat(charAspect, MIN_CHAR_ASPECT, MAX_CHAR_ASPECT);
        orientation = Objects.requireNonNull(orientation, "orientation");
    }

    public static RenderSettings defaults() {
        return new RenderSettings(DEFAULT_COLUMNS, CharsetPreset.CLASSIC, Palette.TRUE_COLOR,
                0f, 1f, false, 0f, 1f, false, 0f, DEFAULT_CHAR_ASPECT, Orientation.NORMAL);
    }

    public RenderSettings withColumns(int value) {
        return new RenderSettings(value, charset, palette, brightness, contrast, invert,
                hue, saturation, dither, edgeEnhance, charAspect, orientation);
    }

    public RenderSettings withCharset(CharsetPreset value) {
        return new RenderSettings(columns, value, palette, brightness, contrast, invert,
                hue, saturation, dither, edgeEnhance, charAspect, orientation);
    }

    public RenderSettings withPalette(Palette value) {
        return new RenderSettings(columns, charset, value, brightness, contrast, invert,
                hue, saturation, dither, edgeEnhance, charAspect, orientation);
    }

    public RenderSettings withBrightness(float value) {
        return new RenderSettings(columns, charset, palette, value, contrast, invert,
                hue, saturation, dither, edgeEnhance, charAspect, orientation);
    }

    public RenderSettings withContrast(float value) {
        return new RenderSettings(columns, charset, palette, brightness, value, invert,
                hue, saturation, dither, edgeEnhance, charAspect, orientation);
    }

    public RenderSettings withInvert(boolean value) {
        return new RenderSettings(columns, charset, palette, brightness, contrast, value,
                hue, saturation, dither, edgeEnhance, charAspect, orientation);
    }

    public RenderSettings withHue(float value) {
        return new RenderSettings(columns, charset, palette, brightness, contrast, invert,
                value, saturation, dither, edgeEnhance, charAspect, orientation);
    }

    public RenderSettings withSaturation(float value) {
        return new RenderSettings(columns, charset, palette, brightness, contrast, invert,
                hue, value, dither, edgeEnhance, charAspect, orientation);
    }

    public RenderSettings withDither(boolean value) {
        return new RenderSettings(columns, charset, palette, brightness, contrast, invert,
                hue, saturation, value, edgeEnhance, charAspect, orientation);
    }

    public RenderSettings withEdgeEnhance(float value) {
        return new RenderSettings(columns, charset, palette, brightness, contrast, invert,
                hue, saturation, dither, value, charAspect, orientation);
    }

    public RenderSettings withCharAspect(float value) {
        return new RenderSettings(columns, charset, palette, brightness, contrast, invert,
                hue, saturation, dither, edgeEnhance, value, orientation);
    }

    public RenderSettings withOrientation(Orientation value) {
        return new RenderSettings(columns, charset, palette, brightness, contrast, invert,
                hue, saturation, dither, edgeEnhance, charAspect, value);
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
