package top.aaachang.asciirenderer.core;

import org.bytedeco.javacv.FFmpegFrameGrabber;
import org.bytedeco.javacv.Frame;
import org.bytedeco.javacv.Java2DFrameConverter;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.DoubleConsumer;

/**
 * Renders every video frame with {@link AsciiConverter} and stores the result in an
 * {@link AsciiRecording} file for offline terminal playback.
 */
public final class AsciiRecordingExporter {

    private AsciiRecordingExporter() {
    }

    /**
     * @return true when the recording completed, false when it was cancelled
     */
    public static boolean record(Path source, Path target, RenderSettings settings,
            DoubleConsumer progress, BooleanSupplier cancelled) throws Exception {
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(settings, "settings");

        boolean completed = false;
        FFmpegFrameGrabber grabber = null;
        AsciiRecording.Writer writer = null;
        try {
            grabber = new FFmpegFrameGrabber(source.toFile());
            grabber.start();
            int srcWidth = grabber.getImageWidth();
            int srcHeight = grabber.getImageHeight();
            if (srcWidth <= 0 || srcHeight <= 0) {
                throw new IOException("无效的视频尺寸");
            }
            double fps = grabber.getFrameRate();
            if (!(fps > 0.01) || fps > 1000.0) {
                fps = 25.0;
            }
            int columns = settings.columns();
            int rows = AsciiConverter.rowsFor(columns, srcWidth, srcHeight, settings.charAspect());
            writer = new AsciiRecording.Writer(target, columns, rows, settings.charAspect(), fps);
            Java2DFrameConverter decoder = new Java2DFrameConverter();

            long totalFrames = grabber.getLengthInFrames();
            long durationUs = grabber.getLengthInTime();
            if (totalFrames <= 0 && durationUs > 0) {
                totalFrames = Math.round(durationUs / 1_000_000.0 * fps);
            }
            if (progress != null && totalFrames <= 0 && durationUs <= 0) {
                progress.accept(-1.0);
            }
            long startOffsetUs = Long.MIN_VALUE;
            long frameIndex = 0;
            while (true) {
                if (cancelled != null && cancelled.getAsBoolean()) {
                    return false;
                }
                Frame frame = grabber.grab();
                if (frame == null) {
                    break;
                }
                if (frame.image == null) {
                    continue;
                }
                long timestamp = grabber.getTimestamp();
                if (startOffsetUs == Long.MIN_VALUE && timestamp != Long.MIN_VALUE) {
                    startOffsetUs = timestamp;
                }
                BufferedImage image = decoder.getBufferedImage(frame);
                if (image == null) {
                    continue;
                }
                AsciiFrame ascii = AsciiConverter.convert(image, settings);
                long relativeTimestampUs;
                if (timestamp != Long.MIN_VALUE && startOffsetUs != Long.MIN_VALUE) {
                    relativeTimestampUs = Math.max(0L, timestamp - startOffsetUs);
                } else {
                    relativeTimestampUs = Math.round(frameIndex * 1_000_000.0 / fps);
                }
                writer.writeFrame(ascii, relativeTimestampUs);
                frameIndex++;
                if (progress != null) {
                    double fraction = -1.0;
                    if (totalFrames > 0) {
                        fraction = frameIndex / (double) totalFrames;
                    } else if (durationUs > 0 && timestamp != Long.MIN_VALUE) {
                        fraction = (timestamp - startOffsetUs) / (double) durationUs;
                    }
                    if (fraction >= 0.0) {
                        progress.accept(Math.min(0.99, fraction));
                    }
                }
            }
            if (frameIndex == 0) {
                throw new IOException("没有可录制的视频帧");
            }
            writer.close();
            writer = null;
            completed = true;
            if (progress != null) {
                progress.accept(1.0);
            }
            return true;
        } finally {
            if (writer != null) {
                try {
                    writer.close();
                } catch (IOException ignored) {
                    // Best effort cleanup.
                }
            }
            if (grabber != null) {
                try {
                    grabber.stop();
                } catch (Throwable ignored) {
                    // Best effort cleanup.
                }
                try {
                    grabber.close();
                } catch (Throwable ignored) {
                    // Best effort cleanup.
                }
            }
            if (!completed) {
                try {
                    Files.deleteIfExists(target);
                } catch (IOException ignored) {
                    // Leave the partial file rather than masking the original failure.
                }
            }
        }
    }
}
