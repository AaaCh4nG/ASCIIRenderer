package top.aaachang.asciirenderer.core;

import java.nio.file.Path;
import java.util.Objects;

/**
 * Metadata for a successfully opened video.
 *
 * @param path           absolute path of the source file
 * @param width          decoded frame width in pixels
 * @param height         decoded frame height in pixels
 * @param frameRate      frames per second reported by FFmpeg
 * @param durationMicros duration in microseconds, or 0 when unknown
 */
public record VideoInfo(Path path, int width, int height, double frameRate, long durationMicros) {

    public VideoInfo {
        Objects.requireNonNull(path, "path");
        durationMicros = Math.max(0L, durationMicros);
    }

    public String fileName() {
        Path name = path.getFileName();
        return name == null ? path.toString() : name.toString();
    }
}
