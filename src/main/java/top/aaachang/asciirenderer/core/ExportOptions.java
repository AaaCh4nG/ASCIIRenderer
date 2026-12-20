package top.aaachang.asciirenderer.core;

import java.util.Objects;

/**
 * User-selectable encoding options for video export.
 */
public record ExportOptions(int videoBitrate, Quality quality) {

    public enum Quality {
        LOW,
        STANDARD,
        HIGH
    }

    public static final int DEFAULT_VIDEO_BITRATE = 6_000_000;
    public static final int MIN_VIDEO_BITRATE = 100_000;
    public static final int MAX_VIDEO_BITRATE = 100_000_000;

    public ExportOptions {
        if (videoBitrate < MIN_VIDEO_BITRATE || videoBitrate > MAX_VIDEO_BITRATE) {
            throw new IllegalArgumentException(
                    "视频码率必须在 0.1 - 100 Mbps 之间");
        }
        Objects.requireNonNull(quality, "quality");
    }

    public static ExportOptions defaults() {
        return new ExportOptions(DEFAULT_VIDEO_BITRATE, Quality.STANDARD);
    }
}
