package top.aaachang.asciirenderer.core;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AsciiRecordingTest {

    @Test
    void roundTripsDeltaEncodedFramesAndTimestamps() throws Exception {
        Path dir = Files.createTempDirectory("ascii-recording-test");
        try {
            Path file = dir.resolve("demo.ascr");
            char[] chars1 = {'A', ' ', 'B', 'C', 'D', ' ', ' ', ' '};
            int[] colors1 = {0xFFFF0000, 0, 0xFF00FF00, 0xFF0000FF,
                    0xFFFFFFFF, 0, 0, 0};
            ExportedFrame first = new ExportedFrame(chars1, colors1);
            try (AsciiRecording.Writer writer = new AsciiRecording.Writer(file, 4, 2, 0.55f, 10.0)) {
                writer.writeFrame(new AsciiFrame(4, 2, first.chars, first.colors, 0.55f), 0L);
                char[] chars2 = chars1.clone();
                chars2[2] = ' ';
                chars2[5] = 'E';
                int[] colors2 = colors1.clone();
                colors2[5] = 0xFF123456;
                writer.writeFrame(new AsciiFrame(4, 2, chars2, colors2, 0.55f), 150_000L);
            }

            try (AsciiRecording.Reader reader = new AsciiRecording.Reader(file)) {
                assertEquals(4, reader.header().columns());
                assertEquals(2, reader.header().rows());
                assertEquals(0.55f, reader.header().charAspect(), 0.0001f);
                assertEquals(10.0f, reader.header().frameRate(), 0.0001f);
                assertEquals(100_000L, reader.header().frameDurationUs());

                assertTrue(reader.next());
                assertEquals(0L, reader.timestampUs());
                assertEquals("A BC", new String(reader.frame().chars(), 0, 4));
                assertEquals(0xFFFF0000, reader.frame().colorAt(0, 0));
                assertEquals(0xFF00FF00, reader.frame().colorAt(0, 2));
                assertEquals(0, reader.frame().colorAt(0, 1));

                assertTrue(reader.next());
                assertEquals(150_000L, reader.timestampUs());
                assertEquals("A  C", new String(reader.frame().chars(), 0, 4));
                assertEquals('E', reader.frame().charAt(1, 1));
                assertEquals(0xFF123456, reader.frame().colorAt(1, 1));
                assertEquals(0, reader.frame().colorAt(0, 2));

                assertFalse(reader.next());
            }
        } finally {
            deleteRecursively(dir);
        }
    }

    @Test
    void rejectsInvalidRecordingFile() throws Exception {
        Path dir = Files.createTempDirectory("ascii-recording-test");
        try {
            Path file = dir.resolve("bad.ascr");
            Files.writeString(file, "not a recording");
            assertThrows(IOException.class, () -> new AsciiRecording.Reader(file));
        } finally {
            deleteRecursively(dir);
        }
    }

    @Test
    void writerRejectsNonAsciiCharacters() throws Exception {
        Path dir = Files.createTempDirectory("ascii-recording-test");
        try {
            Path file = dir.resolve("bad.ascr");
            try (AsciiRecording.Writer writer = new AsciiRecording.Writer(file, 2, 1, 0.5f, 25.0)) {
                char[] chars = {'A', '\u4E2D'};
                int[] colors = {0xFFFFFFFF, 0xFFFFFFFF};
                assertThrows(IOException.class,
                        () -> writer.writeFrame(new AsciiFrame(2, 1, chars, colors), 0L));
            }
        } finally {
            deleteRecursively(dir);
        }
    }

    private record ExportedFrame(char[] chars, int[] colors) {
    }

    private static void deleteRecursively(Path dir) throws Exception {
        if (!Files.exists(dir)) {
            return;
        }
        try (var walk = Files.walk(dir)) {
            walk.sorted(java.util.Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (Exception ignored) {
                    // Best effort cleanup.
                }
            });
        }
    }
}
