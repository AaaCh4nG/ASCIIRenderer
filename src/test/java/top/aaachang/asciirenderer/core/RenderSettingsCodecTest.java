package top.aaachang.asciirenderer.core;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class RenderSettingsCodecTest {

    @Test
    void roundTripsEverySetting() {
        RenderSettings original = new RenderSettings(137, CharsetPreset.EXTENDED, Palette.PHOSPHOR,
                0.17f, 1.35f, true, 215f, 0.4f, true, 0.62f, 0.42f, Orientation.ROTATE_180);
        RenderSettings decoded = RenderSettingsCodec.decode(RenderSettingsCodec.encode(original));
        assertEquals(original, decoded);
    }

    @Test
    void defaultsRoundTrip() {
        RenderSettings decoded = RenderSettingsCodec.decode(RenderSettingsCodec.encode(RenderSettings.defaults()));
        assertEquals(RenderSettings.defaults(), decoded);
    }

    @Test
    void emptyTokensYieldDefaults() {
        assertEquals(RenderSettings.defaults(), RenderSettingsCodec.decode(List.of()));
    }

    @Test
    void rejectsUnknownTokens() {
        assertThrows(IllegalArgumentException.class,
                () -> RenderSettingsCodec.decode(List.of("nonsense=1")));
        assertThrows(IllegalArgumentException.class,
                () -> RenderSettingsCodec.decode(List.of("no-equals-sign")));
    }
}
