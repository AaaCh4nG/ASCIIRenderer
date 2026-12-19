package top.aaachang.asciirenderer.core;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertTrue;

class CommandScriptGeneratorTest {

    @Test
    void windowsScriptLaunchesTerminalPlayerWithSettings() throws Exception {
        Path dir = Files.createTempDirectory("ascii-script-test");
        try {
            Path script = dir.resolve("play.bat");
            RenderSettings settings = RenderSettings.defaults()
                    .withColumns(72)
                    .withCharset(CharsetPreset.MINIMAL)
                    .withPalette(Palette.PHOSPHOR);
            CommandScriptGenerator.write(Path.of("C:/videos/demo.mp4"), settings, script);
            String content = Files.readString(script);
            assertTrue(content.startsWith("@echo off\r\n"));
            assertTrue(content.contains("TerminalPlayer"));
            assertTrue(content.contains("\"columns=72\""));
            assertTrue(content.contains("\"charset=MINIMAL\""));
            assertTrue(content.contains("\"palette=PHOSPHOR\""));
            assertTrue(content.contains("--enable-native-access=ALL-UNNAMED"));
        } finally {
            deleteRecursively(dir);
        }
    }

    @Test
    void posixScriptUsesShebangAndSingleQuotes() throws Exception {
        Path dir = Files.createTempDirectory("ascii-script-test");
        try {
            Path script = dir.resolve("play.sh");
            CommandScriptGenerator.write(Path.of("/videos/demo.mp4"),
                    RenderSettings.defaults().withOrientation(Orientation.FLIP_VERTICAL), script);
            String content = Files.readString(script);
            assertTrue(content.startsWith("#!/bin/sh\nexec "));
            assertTrue(content.contains("TerminalPlayer"));
            assertTrue(content.contains("'orientation=FLIP_VERTICAL'"));
            assertTrue(content.contains("demo.mp4"));
        } finally {
            deleteRecursively(dir);
        }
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
