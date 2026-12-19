package top.aaachang.asciirenderer.core;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CharsetPresetTest {

    @Test
    void everyRampContainsOnlyPrintableAsciiAndStartsBlank() {
        for (CharsetPreset preset : CharsetPreset.values()) {
            char[] ramp = preset.ramp();
            assertTrue(ramp.length >= 2, preset + " ramp too short");
            assertEquals(' ', ramp[0], preset + " must start with a space");
            assertTrue(ramp[ramp.length - 1] != ' ', preset + " must end with a visible glyph");
            for (char c : ramp) {
                assertTrue(c >= 0x20 && c <= 0x7E, preset + " contains non-ASCII character: " + (int) c);
            }
        }
    }

    @Test
    void rampSizesAndFreshCopies() {
        assertEquals(10, CharsetPreset.CLASSIC.levels());
        assertEquals(70, CharsetPreset.EXTENDED.levels());
        assertEquals(5, CharsetPreset.MINIMAL.levels());
        assertEquals(3, CharsetPreset.BINARY.levels());

        char[] first = CharsetPreset.CLASSIC.ramp();
        first[1] = 'X';
        assertEquals('.', CharsetPreset.CLASSIC.ramp()[1], "ramp() must return a defensive copy");
    }
}
