package top.aaachang.asciirenderer.core;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ExportOptionsTest {

    @Test
    void defaultsUseSixMbpsAndStandardQuality() {
        ExportOptions defaults = ExportOptions.defaults();
        assertEquals(6_000_000, defaults.videoBitrate());
        assertEquals(ExportOptions.Quality.STANDARD, defaults.quality());
    }

    @Test
    void rejectsOutOfRangeBitrate() {
        assertThrows(IllegalArgumentException.class,
                () -> new ExportOptions(ExportOptions.MIN_VIDEO_BITRATE - 1,
                        ExportOptions.Quality.STANDARD));
        assertThrows(IllegalArgumentException.class,
                () -> new ExportOptions(ExportOptions.MAX_VIDEO_BITRATE + 1,
                        ExportOptions.Quality.STANDARD));
    }

    @Test
    void acceptsCustomBitrateAndQuality() {
        ExportOptions options = new ExportOptions(12_500_000, ExportOptions.Quality.HIGH);
        assertEquals(12_500_000, options.videoBitrate());
        assertEquals(ExportOptions.Quality.HIGH, options.quality());
    }
}
