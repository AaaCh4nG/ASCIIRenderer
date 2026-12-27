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
import java.util.Objects;

/**
 * Writes an executable script that launches {@link TerminalPlayer} to replay a pre-rendered
 * {@code .ascr} recording, or (legacy) a fixed video file with a render-settings snapshot.
 * Windows targets get a {@code .bat} file, other targets a {@code .sh}.
 *
 * <p>When the application runs from a packaged distribution (the app jar lives in
 * {@code <root>/app} next to {@code <root>/runtime}), the script references the bundled runtime
 * and jars through paths relative to the script and may only be written inside that distribution
 * root. During development it falls back to the current Java installation and classpath.</p>
 */
public final class CommandScriptGenerator {

    private static final String APP_DIR = "app";
    private static final String RUNTIME_DIR = "runtime";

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

    /**
     * Returns the root directory of the packaged distribution currently running, or {@code null}
     * when running from a development build (target/classes, IDE, etc.).
     */
    public static Path distributionRoot() {
        try {
            var source = TerminalPlayer.class.getProtectionDomain().getCodeSource();
            if (source == null || source.getLocation() == null) {
                return null;
            }
            Path location = Paths.get(source.getLocation().toURI()).toAbsolutePath().normalize();
            Path appDir = Files.isDirectory(location) ? location : location.getParent();
            if (appDir == null || appDir.getFileName() == null
                    || !APP_DIR.equals(appDir.getFileName().toString())) {
                return null;
            }
            Path root = appDir.getParent();
            if (root == null) {
                return null;
            }
            Path runtimeJava = root.resolve(RUNTIME_DIR).resolve("bin")
                    .resolve(isWindows() ? "java.exe" : "java");
            if (Files.isRegularFile(runtimeJava)) {
                return root;
            }
        } catch (Throwable ignored) {
            // Not running from a packaged distribution.
        }
        return null;
    }

    public static Path recordingPathFor(Path scriptTarget) {
        Objects.requireNonNull(scriptTarget, "scriptTarget");
        Path normalized = scriptTarget.toAbsolutePath().normalize();
        String name = normalized.getFileName() == null ? "" : normalized.getFileName().toString();
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name;
        Path parent = normalized.getParent();
        return parent == null
                ? Path.of(base + AsciiRecording.EXTENSION)
                : parent.resolve(base + AsciiRecording.EXTENSION);
    }

    public static void write(Path video, RenderSettings settings, Path target) throws IOException {
        write(video, settings, target, distributionRoot());
    }

    static void write(Path video, RenderSettings settings, Path target, Path distributionRoot)
            throws IOException {
        Objects.requireNonNull(video, "video");
        Objects.requireNonNull(settings, "settings");
        Objects.requireNonNull(target, "target");

        boolean windows = isWindowsTarget(target);
        Path normalizedTarget = target.toAbsolutePath().normalize();
        String content;
        if (distributionRoot != null) {
            Path root = distributionRoot.toAbsolutePath().normalize();
            Path scriptDir = normalizedTarget.getParent();
            if (scriptDir == null || !scriptDir.startsWith(root)) {
                throw new IllegalArgumentException("命令行脚本只能保存在分发包目录内：" + root);
            }
            content = buildDistributionScript(video, settings, scriptDir, root, windows);
        } else {
            content = buildDevelopmentScript(video, settings, windows);
        }
        writeScriptFile(normalizedTarget, content, windows);
    }

    /**
     * Writes a script that plays a pre-rendered recording file instead of decoding the source
     * video. The recording must live next to the script (or elsewhere inside the distribution
     * root) so the pair can be moved together.
     */
    public static void writeRecording(Path recording, Path target) throws IOException {
        writeRecording(recording, target, distributionRoot());
    }

    static void writeRecording(Path recording, Path target, Path distributionRoot) throws IOException {
        Objects.requireNonNull(recording, "recording");
        Objects.requireNonNull(target, "target");

        boolean windows = isWindowsTarget(target);
        Path normalizedTarget = target.toAbsolutePath().normalize();
        Path normalizedRecording = recording.toAbsolutePath().normalize();
        String content;
        if (distributionRoot != null) {
            Path root = distributionRoot.toAbsolutePath().normalize();
            Path scriptDir = normalizedTarget.getParent();
            if (scriptDir == null || !scriptDir.startsWith(root)) {
                throw new IllegalArgumentException("命令行脚本只能保存在分发包目录内：" + root);
            }
            if (!normalizedRecording.startsWith(root)) {
                throw new IllegalArgumentException("录制数据文件必须保存在分发包目录内：" + root);
            }
            content = buildRecordingDistributionScript(normalizedRecording, scriptDir, root, windows);
        } else {
            content = buildRecordingDevelopmentScript(normalizedRecording, windows);
        }
        writeScriptFile(normalizedTarget, content, windows);
    }

    private static void writeScriptFile(Path normalizedTarget, String content, boolean windows)
            throws IOException {
        Path parent = normalizedTarget.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Files.writeString(normalizedTarget, content, StandardCharsets.UTF_8);
        if (!windows) {
            try {
                Files.setPosixFilePermissions(normalizedTarget, EnumSet.of(
                        PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE,
                        PosixFilePermission.OWNER_EXECUTE, PosixFilePermission.GROUP_READ,
                        PosixFilePermission.GROUP_EXECUTE, PosixFilePermission.OTHERS_READ,
                        PosixFilePermission.OTHERS_EXECUTE));
            } catch (UnsupportedOperationException | IOException ignored) {
                // Non-POSIX filesystem: not fatal.
            }
        }
    }

    private static String buildRecordingDevelopmentScript(Path recording, boolean windows) {
        List<String> args = new ArrayList<>();
        args.add(Paths.get(System.getProperty("java.home"), "bin",
                windows ? "java.exe" : "java").toString());
        args.add("--enable-native-access=ALL-UNNAMED");
        args.add("-cp");
        args.add(buildClasspath());
        args.add(TerminalPlayer.class.getName());
        args.add(recording.toString());
        return formatCommandScript(args, windows);
    }

    private static String buildRecordingDistributionScript(Path recording, Path scriptDir,
            Path root, boolean windows) {
        Path runtimeJava = root.resolve(RUNTIME_DIR).resolve("bin")
                .resolve(windows ? "java.exe" : "java");
        Path appDir = root.resolve(APP_DIR);
        if (windows) {
            String runtimeRel = toWindowsRelative(scriptDir.relativize(runtimeJava));
            String appRel = toWindowsRelative(scriptDir.relativize(appDir));
            String recordingRel = toWindowsRelative(scriptDir.relativize(recording));
            StringBuilder sb = new StringBuilder();
            sb.append("@echo off\r\n");
            sb.append("setlocal\r\n");
            sb.append("chcp 65001 >nul\r\n");
            sb.append("\"%~dp0").append(runtimeRel).append('"');
            sb.append(" \"--enable-native-access=ALL-UNNAMED\"");
            sb.append(" \"-cp\" \"%~dp0").append(appRel).append("\\*\"");
            sb.append(' ').append(quoteWindows(TerminalPlayer.class.getName()));
            sb.append(' ').append(quoteWindowsDp0Relative(recordingRel));
            sb.append("\r\nendlocal\r\n");
            return sb.toString();
        }
        String runtimeRel = toPosixRelative(scriptDir.relativize(runtimeJava));
        String appRel = toPosixRelative(scriptDir.relativize(appDir));
        String recordingRel = toPosixRelative(scriptDir.relativize(recording));
        StringBuilder sb = new StringBuilder();
        sb.append("#!/bin/sh\n");
        sb.append("SCRIPT_DIR=$(CDPATH= cd -- \"$(dirname -- \"$0\")\" && pwd)\n");
        sb.append("exec \"$SCRIPT_DIR/").append(runtimeRel).append('"');
        sb.append(" '--enable-native-access=ALL-UNNAMED'");
        sb.append(" '-cp' \"$SCRIPT_DIR/").append(appRel).append("/*\"");
        sb.append(' ').append(quotePosix(TerminalPlayer.class.getName()));
        sb.append(' ').append(quotePosixScriptDirRelative(recordingRel));
        sb.append('\n');
        return sb.toString();
    }

    private static String formatCommandScript(List<String> args, boolean windows) {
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
            return sb.toString();
        }
        StringBuilder sb = new StringBuilder();
        sb.append("#!/bin/sh\nexec");
        for (String arg : args) {
            sb.append(' ').append(quotePosix(arg));
        }
        sb.append('\n');
        return sb.toString();
    }

    private static String buildDevelopmentScript(Path video, RenderSettings settings, boolean windows) {
        List<String> args = new ArrayList<>();
        args.add(Paths.get(System.getProperty("java.home"), "bin",
                windows ? "java.exe" : "java").toString());
        args.add("--enable-native-access=ALL-UNNAMED");
        args.add("-cp");
        args.add(buildClasspath());
        args.add(TerminalPlayer.class.getName());
        args.add(video.toAbsolutePath().normalize().toString());
        args.addAll(RenderSettingsCodec.encode(settings));
        return formatCommandScript(args, windows);
    }

    private static String buildDistributionScript(Path video, RenderSettings settings,
            Path scriptDir, Path root, boolean windows) {
        Path runtimeJava = root.resolve(RUNTIME_DIR).resolve("bin")
                .resolve(windows ? "java.exe" : "java");
        Path appDir = root.resolve(APP_DIR);

        List<String> trailingArgs = new ArrayList<>();
        trailingArgs.add(TerminalPlayer.class.getName());
        trailingArgs.add(video.toAbsolutePath().normalize().toString());
        trailingArgs.addAll(RenderSettingsCodec.encode(settings));

        if (windows) {
            String runtimeRel = toWindowsRelative(scriptDir.relativize(runtimeJava));
            String appRel = toWindowsRelative(scriptDir.relativize(appDir));
            StringBuilder sb = new StringBuilder();
            sb.append("@echo off\r\n");
            sb.append("setlocal\r\n");
            sb.append("chcp 65001 >nul\r\n");
            sb.append("\"%~dp0").append(runtimeRel).append('"');
            sb.append(" \"--enable-native-access=ALL-UNNAMED\"");
            sb.append(" \"-cp\" \"%~dp0").append(appRel).append("\\*\"");
            for (String arg : trailingArgs) {
                sb.append(' ').append(quoteWindows(arg));
            }
            sb.append("\r\nendlocal\r\n");
            return sb.toString();
        }
        String runtimeRel = toPosixRelative(scriptDir.relativize(runtimeJava));
        String appRel = toPosixRelative(scriptDir.relativize(appDir));
        StringBuilder sb = new StringBuilder();
        sb.append("#!/bin/sh\n");
        sb.append("SCRIPT_DIR=$(CDPATH= cd -- \"$(dirname -- \"$0\")\" && pwd)\n");
        sb.append("exec \"$SCRIPT_DIR/").append(runtimeRel).append('"');
        sb.append(" '--enable-native-access=ALL-UNNAMED'");
        sb.append(" '-cp' \"$SCRIPT_DIR/").append(appRel).append("/*\"");
        for (String arg : trailingArgs) {
            sb.append(' ').append(quotePosix(arg));
        }
        sb.append('\n');
        return sb.toString();
    }

    private static String toWindowsRelative(Path relative) {
        return relative.toString().replace('/', '\\');
    }

    private static String toPosixRelative(Path relative) {
        return relative.toString().replace('\\', '/');
    }

    private static String quoteWindows(String value) {
        return "\"" + value.replace("%", "%%") + "\"";
    }

    private static String quoteWindowsDp0Relative(String relative) {
        return "\"%~dp0" + relative.replace("%", "%%") + "\"";
    }

    private static String quotePosixScriptDirRelative(String relative) {
        String escaped = relative
                .replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("$", "\\$")
                .replace("`", "\\`");
        return "\"$SCRIPT_DIR/" + escaped + "\"";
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
