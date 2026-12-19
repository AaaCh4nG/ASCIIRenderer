package top.aaachang.asciirenderer.core;

import org.bytedeco.ffmpeg.global.avcodec;
import org.bytedeco.ffmpeg.global.avutil;
import org.bytedeco.javacv.FFmpegFrameGrabber;
import org.bytedeco.javacv.FFmpegFrameRecorder;
import org.bytedeco.javacv.Frame;
import org.bytedeco.javacv.Java2DFrameConverter;

import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.GraphicsEnvironment;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.DoubleConsumer;

/**
 * Renders a video frame by frame with {@link AsciiConverter} and encodes the result into a new
 * video file using the same look as the on-screen ASCII canvas.
 */
public final class AsciiVideoExporter {

    private static final int BACKGROUND_RGB = 0x0C0C0C;
    private static volatile String cachedMonoFamily;

    private AsciiVideoExporter() {
    }

    private record VideoSpec(String ffmpegFormat, int codec, boolean gif,
            float saturationBoost, float brightnessGain) {
    }

    private static VideoSpec specFor(Path target) {
        String name = target.getFileName() == null ? "" : target.getFileName().toString();
        int dot = name.lastIndexOf('.');
        String ext = dot < 0 ? "" : name.substring(dot + 1).toLowerCase(Locale.ROOT);
        // Thin antialiased glyph strokes lose a lot of chroma in 4:2:0 video encoders, so glyph
        // colours are pre-boosted per codec; the decoded video then matches the on-screen canvas.
        return switch (ext) {
            case "mp4", "m4v" -> new VideoSpec("mp4", avcodec.AV_CODEC_ID_H264, false, 1.45f, 1.18f);
            case "mov" -> new VideoSpec("mov", avcodec.AV_CODEC_ID_H264, false, 1.45f, 1.18f);
            case "mkv" -> new VideoSpec("matroska", avcodec.AV_CODEC_ID_H264, false, 1.45f, 1.18f);
            case "avi" -> new VideoSpec("avi", avcodec.AV_CODEC_ID_MPEG4, false, 1.30f, 1.10f);
            case "webm" -> new VideoSpec("webm", avcodec.AV_CODEC_ID_VP8, false, 1.12f, 1.06f);
            case "gif" -> new VideoSpec("gif", avcodec.AV_CODEC_ID_GIF, true, 1.0f, 1.0f);
            default -> throw new IllegalArgumentException(
                    "不支持的导出格式: " + (ext.isEmpty() ? "(无扩展名)" : ext));
        };
    }

    /**
     * Exports {@code source} to {@code target}, choosing the container/codec from the target
     * extension. Audio is not copied.
     *
     * @return true when the export completed, false when it was cancelled
     */
    public static boolean export(Path source, Path target, RenderSettings settings,
            DoubleConsumer progress, BooleanSupplier cancelled) throws Exception {
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(settings, "settings");

        VideoSpec spec = specFor(target);
        boolean completed = false;
        FFmpegFrameGrabber grabber = null;
        FFmpegFrameRecorder recorder = null;
        try {
            grabber = new FFmpegFrameGrabber(source.toFile());
            grabber.start();
            int srcWidth = grabber.getImageWidth();
            int srcHeight = grabber.getImageHeight();
            if (srcWidth <= 0 || srcHeight <= 0) {
                throw new IOException("无效的视频尺寸");
            }

            int columns = settings.columns();
            int rows = AsciiConverter.rowsFor(columns, srcWidth, srcHeight, settings.charAspect());
            FramePainter painter = new FramePainter(columns, rows, settings.charAspect(), spec.gif(),
                    spec.saturationBoost(), spec.brightnessGain());

            double fps = grabber.getFrameRate();
            if (!(fps > 0.01) || fps > 1000.0) {
                fps = 25.0;
            }

            recorder = new FFmpegFrameRecorder(target.toFile(), painter.width, painter.height, 0);
            recorder.setFormat(spec.ffmpegFormat());
            recorder.setVideoCodec(spec.codec());
            recorder.setFrameRate(fps);
            if (!spec.gif()) {
                recorder.setPixelFormat(avutil.AV_PIX_FMT_YUV420P);
                recorder.setVideoBitrate(6_000_000);
                recorder.setGopSize(Math.max(1, (int) Math.round(fps * 2.0)));
            } else {
                recorder.setPixelFormat(avutil.AV_PIX_FMT_BGR8);
            }
            recorder.start();

            Java2DFrameConverter decoder = new Java2DFrameConverter();
            Java2DFrameConverter encoder = new Java2DFrameConverter();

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
                Frame frame = grabber.grabImage();
                if (frame == null) {
                    break;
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
                if (ascii.columns() != painter.columns || ascii.rows() != painter.rows) {
                    continue;
                }
                painter.render(ascii);
                recorder.record(encoder.convert(painter.image));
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

            completed = true;
            if (progress != null) {
                progress.accept(1.0);
            }
            return true;
        } finally {
            if (recorder != null) {
                try {
                    recorder.stop();
                } catch (Throwable ignored) {
                    // Best effort cleanup.
                }
                try {
                    recorder.close();
                } catch (Throwable ignored) {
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

    private static final class FramePainter {

        final int width;
        final int height;
        final int columns;
        final int rows;
        final BufferedImage image;
        final Graphics2D g2;
        final Font font;
        final double cellWidth;
        final double cellHeight;
        final double originX;
        final double originY;
        final double xInset;
        final double baselineBase;
        final float saturationBoost;
        final float brightnessGain;

        FramePainter(int columns, int rows, float charAspect, boolean keepExactSize,
                float saturationBoost, float brightnessGain) {
            this.columns = columns;
            this.rows = rows;
            this.saturationBoost = saturationBoost;
            this.brightnessGain = brightnessGain;
            double cellHeight = Math.min(36.0, Math.min(1080.0 / rows, 1920.0 / (columns * charAspect)));
            cellHeight = Math.max(6.0, cellHeight);
            double cellWidth = cellHeight * charAspect;
            double gridWidth = cellWidth * columns;
            double gridHeight = cellHeight * rows;
            int w = (int) Math.round(gridWidth);
            int h = (int) Math.round(gridHeight);
            if (!keepExactSize) {
                if ((w & 1) != 0) {
                    w++;
                }
                if ((h & 1) != 0) {
                    h++;
                }
            }
            this.width = w;
            this.height = h;
            this.cellWidth = cellWidth;
            this.cellHeight = cellHeight;
            this.originX = (w - gridWidth) / 2.0;
            this.originY = (h - gridHeight) / 2.0;

            // TYPE_3BYTE_BGR converts cleanly to JavaCV's BGR24 frame; TYPE_INT_RGB yields a
            // 4-channel frame whose first channel is misread, tinting the export red.
            this.image = new BufferedImage(w, h, BufferedImage.TYPE_3BYTE_BGR);
            this.g2 = image.createGraphics();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g2.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_OFF);

            String family = monoFamily();
            Font probe = new Font(family, Font.PLAIN, 100);
            FontMetrics probeMetrics = g2.getFontMetrics(probe);
            double advanceRatio = Math.max(0.1, probeMetrics.charWidth('M') / 100.0);
            double heightRatio = Math.max(0.1, (probeMetrics.getAscent() + probeMetrics.getDescent()) / 100.0);
            int fontSize = Math.max(4, (int) Math.floor(
                    Math.min(cellHeight / heightRatio, cellWidth / advanceRatio) * 0.97));
            this.font = new Font(family, Font.PLAIN, fontSize);
            FontMetrics metrics = g2.getFontMetrics(font);
            this.xInset = Math.max(0.0, (cellWidth - metrics.charWidth('M')) / 2.0);
            this.baselineBase = originY
                    + Math.max(0.0, (cellHeight - (metrics.getAscent() + metrics.getDescent())) / 2.0)
                    + metrics.getAscent();
        }

        void render(AsciiFrame ascii) {
            g2.setColor(new Color(BACKGROUND_RGB));
            g2.fillRect(0, 0, width, height);
            g2.setFont(font);
            char[] chars = ascii.chars();
            int[] colors = ascii.colors();
            int lastColor = 0;
            for (int row = 0; row < rows; row++) {
                int y = (int) Math.round(baselineBase + row * cellHeight);
                int rowOffset = row * columns;
                for (int col = 0; col < columns; col++) {
                    int index = rowOffset + col;
                    char ch = chars[index];
                    if (ch == ' ') {
                        continue;
                    }
                    int color = colors[index];
                    if (color != lastColor) {
                        g2.setColor(new Color(adjustColor(color), true));
                        lastColor = color;
                    }
                    int x = (int) Math.round(originX + col * cellWidth + xInset);
                    g2.drawChars(chars, index, 1, x, y);
                }
            }
        }

        private int adjustColor(int argb) {
            if (saturationBoost == 1.0f && brightnessGain == 1.0f) {
                return argb;
            }
            int r = (argb >> 16) & 0xFF;
            int g = (argb >> 8) & 0xFF;
            int b = argb & 0xFF;
            float luma = 0.2126f * r + 0.7152f * g + 0.0722f * b;
            r = clamp255((luma + (r - luma) * saturationBoost) * brightnessGain);
            g = clamp255((luma + (g - luma) * saturationBoost) * brightnessGain);
            b = clamp255((luma + (b - luma) * saturationBoost) * brightnessGain);
            return (argb & 0xFF000000) | (r << 16) | (g << 8) | b;
        }

        private static int clamp255(float value) {
            int rounded = Math.round(value);
            return rounded < 0 ? 0 : Math.min(255, rounded);
        }
    }

    private static String monoFamily() {
        String cached = cachedMonoFamily;
        if (cached != null) {
            return cached;
        }
        String family = Font.MONOSPACED;
        try {
            Set<String> installed = new HashSet<>(Arrays.asList(
                    GraphicsEnvironment.getLocalGraphicsEnvironment().getAvailableFontFamilyNames()));
            for (String candidate : new String[]{
                    "JetBrains Mono", "Cascadia Mono", "Consolas", "SF Mono", "Menlo",
                    "DejaVu Sans Mono", "Liberation Mono"}) {
                if (installed.contains(candidate)) {
                    family = candidate;
                    break;
                }
            }
        } catch (Throwable ignored) {
            // Headless or restricted environment: keep the logical monospace font.
        }
        cachedMonoFamily = family;
        return family;
    }
}
