package top.aaachang.asciirenderer.cli;

import org.junit.jupiter.api.Test;
import top.aaachang.asciirenderer.core.AsciiFrame;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TerminalPlayerTest {

    @Test
    void framesRepaintInPlaceWithoutClearingWholeScreen() throws Exception {
        AsciiFrame frame = new AsciiFrame(4, 2,
                new char[]{'A', 'B', ' ', ' ', 'C', 'D', 'E', 'F'},
                new int[]{0xFFFFFFFF, 0xFFFF0000, 0, 0, 0xFF00FF00, 0xFF00FF00, 0xFFFFFFFF, 0xFFFFFFFF});
        PrintStream originalOut = System.out;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        try {
            System.setOut(new PrintStream(captured, true, StandardCharsets.UTF_8));
            Method printFrame = TerminalPlayer.class.getDeclaredMethod("printFrame", AsciiFrame.class);
            printFrame.setAccessible(true);
            printFrame.invoke(null, frame);
        } finally {
            System.setOut(originalOut);
        }
        String output = captured.toString(StandardCharsets.UTF_8);
        assertTrue(output.startsWith("\u001b[H"));
        assertFalse(output.contains("\u001b[2J"));
        assertTrue(output.contains("\u001b[K"));
        assertTrue(output.endsWith("\u001b[J"));
    }
}
