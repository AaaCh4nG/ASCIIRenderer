package top.aaachang.asciirenderer.core;

import org.bytedeco.javacv.FFmpegFrameGrabber;
import top.aaachang.asciirenderer.cli.TerminalPlayer;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.attribute.PosixFilePermission;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;

/**
 * Writes an executable script that launches {@link TerminalPlayer} with a fixed video file and
 * render-settings snapshot. Windows targets get a {@code .bat} file, other targets a {@code .sh}.
 */
public final class CommandScriptGenerator {

    private CommandScriptGenerator() {
    }

    public static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }

    public static String defaultExtension() {
        return isWindows() ? ".bat" : ".sh";
    }

    public static boolean isWindowsTarget(Path target) {
        String name = target.getFileName() == null ? "" : target.getFileName().toString().toLowerCase(Locale.ROOT);
        if (name.endsWith(".bat") || name.endsWith(".cmd")) {
            return true;
        }
        if (name.endsWith(".sh")) {
            return false;
        }
        return isWindows();
    }

    public static void write(Path video, RenderSettings settings, Path target) throws IOException {
        boolean windows = isWindowsTarget(target);
        String javaExecutable = Paths.get(System.getProperty("java.home"), "bin",
                windows ? "java.exe" : "java").toString();
        String classpath = buildClasspath();

        List<String> args = new ArrayList<>();
        args.add(javaExecutable);
        args.add("--enable-native-access=ALL-UNNAMED");
        args.add("-cp");
        args.add(classpath);
        args.add(TerminalPlayer.class.getName());
        args.add(video.toAbsolutePath().normalize().toString());
        args.addAll(RenderSettingsCodec.encode(settings));

        String content;
        if (windows) {
            StringBuilder sb = new StringBuilder();
            sb.append("@echo off\r\n");
            sb.append("setlocal\r\n");
            sb.append("chcp 65001 >nul\r\n");
            for (int i = 0; i < args.size(); i++) {
                if (i > 0) {
                    sb.append(' ');
                }
                sb.append(quoteWindows(args.get(i)));
            }
            sb.append("\r\nendlocal\r\n");
            content = sb.toString();
        } else {
            StringBuilder sb = new StringBuilder();
            sb.append("#!/bin/sh\nexec");
            for (String arg : args) {
                sb.append(' ').append(quotePosix(arg));
            }
            sb.append('\n');
            content = sb.toString();
        }

        if (target.getParent() != null) {
            Files.createDirectories(target.getParent());
        }
        Files.writeString(target, content, StandardCharsets.UTF_8);
        if (!windows) {
            try {
                Files.setPosixFilePermissions(target, EnumSet.of(
                        PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE,
                        PosixFilePermission.OWNER_EXECUTE, PosixFilePermission.GROUP_READ,
                        PosixFilePermission.GROUP_EXECUTE, PosixFilePermission.OTHERS_READ,
                        PosixFilePermission.OTHERS_EXECUTE));
            } catch (UnsupportedOperationException | IOException ignored) {
                // Non-POSIX filesystem: not fatal.
            }
        }
    }

    private static String quoteWindows(String value) {
        return "\"" + value.replace("%", "%%") + "\"";
    }

    private static String quotePosix(String value) {
        return "'" + value.replace("'", "'\\''") + "'";
    }

    private static String buildClasspath() {
        LinkedHashSet<String> entries = new LinkedHashSet<>();
        String property = System.getProperty("java.class.path");
        if (property != null) {
            for (String entry : property.split(File.pathSeparator)) {
                if (!entry.isBlank()) {
                    entries.add(entry);
                }
            }
        }
        addCodeSource(entries, TerminalPlayer.class);
        addCodeSource(entries, PlayerEngine.class);
        addCodeSource(entries, FFmpegFrameGrabber.class);
        addCodeSource(entries, org.bytedeco.javacpp.Loader.class);
        addCodeSource(entries, org.bytedeco.ffmpeg.global.avcodec.class);
        return String.join(File.pathSeparator, entries);
    }

    private static void addCodeSource(LinkedHashSet<String> entries, Class<?> type) {
        try {
            var source = type.getProtectionDomain().getCodeSource();
            if (source != null && source.getLocation() != null) {
                Path path = Paths.get(source.getLocation().toURI());
                if (Files.exists(path)) {
                    entries.add(path.toString());
                    addSiblingJars(entries, path);
                }
            }
        } catch (Throwable ignored) {
            // Ignore classes whose code source cannot be resolved.
        }
    }

    /**
     * Adds sibling jars that share the same artifact prefix, e.g. the platform native jar
     * {@code ffmpeg-7.1-1.5.11-windows-x86_64.jar} next to {@code ffmpeg-7.1-1.5.11.jar}.
     */
    private static void addSiblingJars(LinkedHashSet<String> entries, Path jar) {
        String fileName = jar.getFileName() == null ? "" : jar.getFileName().toString();
        if (!fileName.endsWith(".jar")) {
            return;
        }
        String prefix = fileName.substring(0, fileName.length() - 4) + "-";
        Path parent = jar.getParent();
        if (parent == null) {
            return;
        }
        try (var stream = Files.list(parent)) {
            stream.filter(Files::isRegularFile)
                    .filter(p -> {
                        String name = p.getFileName().toString();
                        return name.startsWith(prefix) && name.endsWith(".jar")
                                && !name.contains("-sources") && !name.contains("-javadoc");
                    })
                    .sorted()
                    .forEach(p -> entries.add(p.toString()));
        } catch (IOException ignored) {
            // Directory not listable: keep the resolved code source only.
        }
    }
}
