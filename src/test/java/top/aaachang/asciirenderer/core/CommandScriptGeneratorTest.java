package top.aaachang.asciirenderer.core;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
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

    @Test
    void distributionScriptUsesBundledPathsRelativeToScript() throws Exception {
        Path root = Files.createTempDirectory("ascii-dist-test");
        try {
            RenderSettings settings = RenderSettings.defaults().withColumns(88);
            Path script = root.resolve("play.bat");
            CommandScriptGenerator.write(Path.of("D:/videos/demo.mp4"), settings, script, root);
            String content = Files.readString(script);
            assertTrue(content.startsWith("@echo off\r\n"));
            assertTrue(content.contains("\"%~dp0runtime\\bin\\java.exe\""));
            assertTrue(content.contains("\"-cp\" \"%~dp0app\\*\""));
            assertTrue(content.contains("TerminalPlayer"));
            assertTrue(content.contains("\"columns=88\""));
            assertFalse(content.contains("jdk-"));
            assertFalse(content.contains(".m2"));
            assertFalse(content.contains(System.getProperty("java.home")));

            Path nested = root.resolve("scripts").resolve("nested.bat");
            CommandScriptGenerator.write(Path.of("D:/videos/demo.mp4"), settings, nested, root);
            String nestedContent = Files.readString(nested);
            assertTrue(nestedContent.contains("\"%~dp0..\\runtime\\bin\\java.exe\""));
            assertTrue(nestedContent.contains("\"-cp\" \"%~dp0..\\app\\*\""));
        } finally {
            deleteRecursively(root);
        }
    }

    @Test
    void distributionScriptRejectsTargetsOutsidePackage() throws Exception {
        Path root = Files.createTempDirectory("ascii-dist-test");
        Path outside = Files.createTempDirectory("ascii-outside-test");
        try {
            Path script = outside.resolve("play.bat");
            assertThrows(IllegalArgumentException.class, () ->
                    CommandScriptGenerator.write(Path.of("D:/videos/demo.mp4"),
                            RenderSettings.defaults(), script, root));
            assertFalse(Files.exists(script));
        } finally {
            deleteRecursively(root);
            deleteRecursively(outside);
        }
    }

    @Test
    void posixDistributionScriptUsesScriptDirRelativePaths() throws Exception {
        Path root = Files.createTempDirectory("ascii-dist-test");
        try {
            Path script = root.resolve("scripts").resolve("play.sh");
            CommandScriptGenerator.write(Path.of("/videos/demo.mp4"),
                    RenderSettings.defaults(), script, root);
            String content = Files.readString(script);
            assertTrue(content.startsWith("#!/bin/sh\n"));
            assertTrue(content.contains("SCRIPT_DIR="));
            assertTrue(content.contains("\"$SCRIPT_DIR/../runtime/bin/java\""));
            assertTrue(content.contains("\"$SCRIPT_DIR/../app/*\""));
            assertTrue(content.contains("TerminalPlayer"));
            assertFalse(content.contains(System.getProperty("java.home")));
        } finally {
            deleteRecursively(root);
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
