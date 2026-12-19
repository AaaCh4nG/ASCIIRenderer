package top.aaachang.asciirenderer.core;

import org.junit.jupiter.api.Test;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AsciiConverterTest {

    private static BufferedImage solid(int width, int height, Color color) {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        try {
            g.setColor(color);
            g.fillRect(0, 0, width, height);
        } finally {
            g.dispose();
        }
        return image;
    }

    @Test
    void rowsForCompensatesForCharacterAspect() {
        assertEquals(34, AsciiConverter.rowsFor(120, 1920, 1080));
        assertEquals(107, AsciiConverter.rowsFor(120, 1080, 1920));
        assertEquals(23, AsciiConverter.rowsFor(80, 320, 180));
        assertEquals(1, AsciiConverter.rowsFor(40, 10_000, 1));
    }

    @Test
    void blackFrameBecomesSpaces() {
        AsciiFrame frame = AsciiConverter.convert(solid(320, 180, Color.BLACK),
                RenderSettings.defaults().withColumns(120));
        assertEquals(120, frame.columns());
        assertEquals(34, frame.rows());
        for (char c : frame.chars()) {
            assertEquals(' ', c);
        }
    }

    @Test
    void whiteFrameUsesDensestGlyphAndStaysWhite() {
        AsciiFrame frame = AsciiConverter.convert(solid(320, 180, Color.WHITE), RenderSettings.defaults());
        for (int i = 0; i < frame.chars().length; i++) {
            assertEquals('@', frame.chars()[i]);
            assertEquals(0xFFFFFFFF, frame.colors()[i]);
        }
    }

    @Test
    void midGrayMapsToMiddleGlyph() {
        AsciiFrame frame = AsciiConverter.convert(
                solid(160, 90, new Color(128, 128, 128)), RenderSettings.defaults());
        // 128/255 -> luminance 0.502 -> level 5 of " .:-=+*#%@".
        assertEquals('+', frame.charAt(0, 0));
    }

    @Test
    void brightnessLiftsBlackToMidTone() {
        RenderSettings settings = RenderSettings.defaults().withBrightness(0.5f);
        AsciiFrame frame = AsciiConverter.convert(solid(160, 90, Color.BLACK), settings);
        assertEquals('+', frame.charAt(0, 0));
    }

    @Test
    void invertSwapsDensity() {
        BufferedImage gray = solid(160, 90, new Color(128, 128, 128));
        AsciiFrame normal = AsciiConverter.convert(gray, RenderSettings.defaults());
        AsciiFrame inverted = AsciiConverter.convert(gray, RenderSettings.defaults().withInvert(true));
        assertNotEquals(normal.charAt(0, 0), inverted.charAt(0, 0));
        assertEquals('=', inverted.charAt(0, 0));
    }

    @Test
    void columnsControlGridSize() {
        BufferedImage image = solid(320, 180, Color.GRAY);
        AsciiFrame small = AsciiConverter.convert(image, RenderSettings.defaults().withColumns(40));
        AsciiFrame large = AsciiConverter.convert(image, RenderSettings.defaults().withColumns(80));
        assertEquals(40, small.columns());
        assertEquals(11, small.rows());
        assertEquals(80, large.columns());
        assertEquals(23, large.rows());
    }

    @Test
    void paletteUsesHighColourForWhitePixels() {
        BufferedImage white = solid(64, 36, Color.WHITE);
        for (Palette palette : Palette.values()) {
            RenderSettings settings = RenderSettings.defaults().withPalette(palette);
            AsciiFrame frame = AsciiConverter.convert(white, settings);
            int color = frame.colorAt(0, 0);
            assertEquals(0xFF, (color >>> 24) & 0xFF, palette + " must be opaque");
            if (!palette.isTrueColor()) {
                assertEquals(0xFF000000 | palette.highRgb(), color, palette + " high colour");
            }
        }
    }

    @Test
    void extendedRampUsesAllSeventyLevels() {
        int width = RenderSettings.MAX_COLUMNS;
        BufferedImage image = new BufferedImage(width, 10, BufferedImage.TYPE_INT_RGB);
        for (int x = 0; x < width; x++) {
            int value = Math.round(x * 255.0f / (width - 1));
            int rgb = (value << 16) | (value << 8) | value;
            for (int y = 0; y < image.getHeight(); y++) {
                image.setRGB(x, y, rgb);
            }
        }
        RenderSettings settings = RenderSettings.defaults()
                .withColumns(width)
                .withCharset(CharsetPreset.EXTENDED);
        AsciiFrame frame = AsciiConverter.convert(image, settings);
        String line = frame.line(0);
        assertTrue(line.startsWith(" "));
        assertTrue(line.endsWith("$"));
        // Every extended-ramp level should show up at least once across a 0..255 sweep.
        String ramp = new String(CharsetPreset.EXTENDED.ramp());
        for (int i = 0; i < ramp.length(); i++) {
            assertTrue(line.indexOf(ramp.charAt(i)) >= 0, "missing ramp glyph at level " + i);
        }
    }

    @Test
    void asciiFrameExposesTextAndValidatesShape() {
        AsciiFrame frame = new AsciiFrame(3, 2,
                new char[]{'a', 'b', 'c', 'd', 'e', 'f'},
                new int[]{1, 2, 3, 4, 5, 6});
        assertEquals("abc", frame.line(0));
        assertEquals("def", frame.line(1));
        assertEquals("abc\ndef", frame.toPlainText());
        assertEquals('e', frame.charAt(1, 1));
        assertEquals(6, frame.colorAt(1, 2));
        assertThrows(IllegalArgumentException.class,
                () -> new AsciiFrame(2, 2, new char[3], new int[4]));
    }
}
