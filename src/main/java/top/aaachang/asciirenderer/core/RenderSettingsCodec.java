package top.aaachang.asciirenderer.core;

import java.util.ArrayList;
import java.util.List;

/**
 * Encodes {@link RenderSettings} to and from flat {@code key=value} command-line tokens so that
 * generated terminal-player scripts and the player itself agree on the format.
 */
public final class RenderSettingsCodec {

    private RenderSettingsCodec() {
    }

    public static List<String> encode(RenderSettings settings) {
        List<String> tokens = new ArrayList<>(12);
        tokens.add("columns=" + settings.columns());
        tokens.add("charset=" + settings.charset().name());
        tokens.add("palette=" + settings.palette().name());
        tokens.add("brightness=" + settings.brightness());
        tokens.add("contrast=" + settings.contrast());
        tokens.add("invert=" + settings.invert());
        tokens.add("hue=" + settings.hue());
        tokens.add("saturation=" + settings.saturation());
        tokens.add("dither=" + settings.dither());
        tokens.add("edge=" + settings.edgeEnhance());
        tokens.add("aspect=" + settings.charAspect());
        tokens.add("orientation=" + settings.orientation().name());
        return tokens;
    }

    public static RenderSettings decode(List<String> tokens) {
        RenderSettings settings = RenderSettings.defaults();
        for (String token : tokens) {
            if (token == null || token.isBlank()) {
                continue;
            }
            int eq = token.indexOf('=');
            if (eq <= 0) {
                throw new IllegalArgumentException("无法解析设置参数: " + token);
            }
            String key = token.substring(0, eq).trim();
            String value = token.substring(eq + 1).trim();
            settings = apply(settings, key, value);
        }
        return settings;
    }

    private static RenderSettings apply(RenderSettings settings, String key, String value) {
        return switch (key) {
            case "columns" -> settings.withColumns(Integer.parseInt(value));
            case "charset" -> settings.withCharset(CharsetPreset.valueOf(value));
            case "palette" -> settings.withPalette(Palette.valueOf(value));
            case "brightness" -> settings.withBrightness(Float.parseFloat(value));
            case "contrast" -> settings.withContrast(Float.parseFloat(value));
            case "invert" -> settings.withInvert(Boolean.parseBoolean(value));
            case "hue" -> settings.withHue(Float.parseFloat(value));
            case "saturation" -> settings.withSaturation(Float.parseFloat(value));
            case "dither" -> settings.withDither(Boolean.parseBoolean(value));
            case "edge" -> settings.withEdgeEnhance(Float.parseFloat(value));
            case "aspect" -> settings.withCharAspect(Float.parseFloat(value));
            case "orientation" -> settings.withOrientation(Orientation.valueOf(value));
            default -> throw new IllegalArgumentException("未知的设置项: " + key);
        };
    }
}
