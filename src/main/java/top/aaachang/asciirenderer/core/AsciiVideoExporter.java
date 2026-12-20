package top.aaachang.asciirenderer.core;

import org.bytedeco.ffmpeg.global.avcodec;
import org.bytedeco.ffmpeg.global.avutil;
import org.bytedeco.ffmpeg.global.swscale;
import org.bytedeco.ffmpeg.swscale.SwsContext;
import org.bytedeco.javacpp.BytePointer;
import org.bytedeco.javacpp.DoublePointer;
import org.bytedeco.javacpp.IntPointer;
import org.bytedeco.javacpp.PointerPointer;
import org.bytedeco.javacv.FFmpegFrameGrabber;
import org.bytedeco.javacv.FFmpegFrameRecorder;
import org.bytedeco.javacv.Frame;
import org.bytedeco.javacv.FrameGrabber;
import org.bytedeco.javacv.Java2DFrameConverter;

import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.GraphicsEnvironment;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.ByteBuffer;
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
    // 4:2:0 subsampling averages chroma over 2x2 pixels, which dilutes the thin antialiased
    // glyph strokes of the ASCII canvas. Boosting chroma (and slightly lifting luma to offset
    // limited-range rounding) in the YUV planes restores the on-screen saturation without
    // clipping bright colours the way an RGB-side boost did.
    private static final float CHROMA_GAIN = 1.40f;
    private static final float LUMA_GAIN = 1.03f;
    private static volatile String cachedMonoFamily;

    private AsciiVideoExporter() {
    }

    private record VideoSpec(String ffmpegFormat, int codec, boolean gif,
            int audioCodec, int audioSampleRate) {
    }

    private static VideoSpec specFor(Path target) {
        String name = target.getFileName() == null ? "" : target.getFileName().toString();
        int dot = name.lastIndexOf('.');
        String ext = dot < 0 ? "" : name.substring(dot + 1).toLowerCase(Locale.ROOT);
        return switch (ext) {
            case "mp4", "m4v" -> new VideoSpec("mp4", avcodec.AV_CODEC_ID_H264, false,
                    avcodec.AV_CODEC_ID_AAC, 0);
            case "mov" -> new VideoSpec("mov", avcodec.AV_CODEC_ID_H264, false,
                    avcodec.AV_CODEC_ID_AAC, 0);
            case "mkv" -> new VideoSpec("matroska", avcodec.AV_CODEC_ID_H264, false,
                    avcodec.AV_CODEC_ID_AAC, 0);
            case "avi" -> new VideoSpec("avi", avcodec.AV_CODEC_ID_MPEG4, false,
                    avcodec.AV_CODEC_ID_PCM_S16LE, 0);
            case "webm" -> new VideoSpec("webm", avcodec.AV_CODEC_ID_VP8, false,
                    avcodec.AV_CODEC_ID_OPUS, 48000);
            case "gif" -> new VideoSpec("gif", avcodec.AV_CODEC_ID_GIF, true, 0, 0);
            default -> throw new IllegalArgumentException(
                    "不支持的导出格式: " + (ext.isEmpty() ? "(无扩展名)" : ext));
        };
    }

    private static int chooseAudioSampleRate(VideoSpec spec, int sourceRate) {
        if (spec.audioSampleRate() > 0) {
            return spec.audioSampleRate();
        }
        if (spec.audioCodec() == avcodec.AV_CODEC_ID_PCM_S16LE) {
            return sourceRate >= 8000 && sourceRate <= 192000 ? sourceRate : 44100;
        }
        if (spec.audioCodec() == avcodec.AV_CODEC_ID_MP3) {
            int[] supported = {8000, 11025, 12000, 16000, 22050, 24000, 32000, 44100, 48000};
            for (int rate : supported) {
                if (rate == sourceRate) {
                    return sourceRate;
                }
            }
            return 44100;
        }
        if (sourceRate < 8000 || sourceRate > 96000) {
            return 44100;
        }
        return sourceRate;
    }

    private static void applyQualityOptions(FFmpegFrameRecorder recorder, int codec,
            ExportOptions.Quality quality) {
        if (quality == ExportOptions.Quality.STANDARD) {
            return;
        }
        boolean h264 = codec == avcodec.AV_CODEC_ID_H264;
        boolean mpeg4 = codec == avcodec.AV_CODEC_ID_MPEG4;
        boolean vp8 = codec == avcodec.AV_CODEC_ID_VP8;
        if (quality == ExportOptions.Quality.LOW) {
            if (h264) {
                recorder.setVideoOption("qmin", "24");
                recorder.setVideoOption("qmax", "31");
            } else if (mpeg4) {
                recorder.setVideoOption("qmin", "16");
            } else if (vp8) {
                recorder.setVideoOption("qmin", "24");
            }
        } else {
            if (h264) {
                recorder.setVideoOption("qmin", "2");
                recorder.setVideoOption("qmax", "18");
            } else if (mpeg4) {
                recorder.setVideoOption("qmax", "10");
            } else if (vp8) {
                recorder.setVideoOption("qmax", "10");
            }
        }
    }

    private static final int[] LUMA_LUT = new int[256];
    private static final int[] CHROMA_LUT = new int[256];

    static {
        for (int v = 0; v < 256; v++) {
            LUMA_LUT[v] = clampToByte(Math.round(16 + (v - 16) * LUMA_GAIN));
            CHROMA_LUT[v] = clampToByte(Math.round(128 + (v - 128) * CHROMA_GAIN));
        }
    }

    private static int clampToByte(int value) {
        return value < 0 ? 0 : Math.min(255, value);
    }

    /**
     * Exports {@code source} to {@code target} with default encoding options.
     */
    public static boolean export(Path source, Path target, RenderSettings settings,
            DoubleConsumer progress, BooleanSupplier cancelled) throws Exception {
        return export(source, target, settings, ExportOptions.defaults(), progress, cancelled);
    }

    /**
     * Exports {@code source} to {@code target}, choosing the container/codec from the target
     * extension. When the source has an audio track it is re-encoded into the output for every
     * container that supports audio.
     *
     * @return true when the export completed, false when it was cancelled
     */
    public static boolean export(Path source, Path target, RenderSettings settings,
            ExportOptions options, DoubleConsumer progress, BooleanSupplier cancelled) throws Exception {
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(settings, "settings");
        Objects.requireNonNull(options, "options");

        VideoSpec spec = specFor(target);
        boolean completed = false;
        long outputDurationUs = 0L;
        FFmpegFrameGrabber grabber = null;
        FFmpegFrameRecorder recorder = null;
        Yuv420Converter yuvConverter = null;
        try {
            grabber = new FFmpegFrameGrabber(source.toFile());
            grabber.setSampleMode(FrameGrabber.SampleMode.SHORT);
            grabber.start();
            int srcWidth = grabber.getImageWidth();
            int srcHeight = grabber.getImageHeight();
            if (srcWidth <= 0 || srcHeight <= 0) {
                throw new IOException("无效的视频尺寸");
            }

            int columns = settings.columns();
            int rows = AsciiConverter.rowsFor(columns, srcWidth, srcHeight, settings.charAspect());
            FramePainter painter = new FramePainter(columns, rows, settings.charAspect(), spec.gif());

            double fps = grabber.getFrameRate();
            if (!(fps > 0.01) || fps > 1000.0) {
                fps = 25.0;
            }

            boolean withAudio = !spec.gif() && spec.audioCodec() != 0 && grabber.hasAudio()
                    && grabber.getAudioChannels() > 0 && grabber.getSampleRate() > 0;
            int audioChannels = withAudio ? Math.min(2, grabber.getAudioChannels()) : 0;
            int audioSampleRate = withAudio
                    ? chooseAudioSampleRate(spec, grabber.getSampleRate()) : 0;

            recorder = new FFmpegFrameRecorder(target.toFile(), painter.width, painter.height, audioChannels);
            recorder.setFormat(spec.ffmpegFormat());
            recorder.setVideoCodec(spec.codec());
            recorder.setFrameRate(fps);
            if (!spec.gif()) {
                recorder.setPixelFormat(avutil.AV_PIX_FMT_YUV420P);
                recorder.setVideoBitrate(options.videoBitrate());
                recorder.setGopSize(Math.max(1, (int) Math.round(fps * 2.0)));
                // swscale converts BGR24 to YUV420P with the BT.601 limited-range matrix; tag the
                // stream accordingly so players do not apply an HD BT.709 matrix and shift colour.
                recorder.setVideoOption("colorspace", "smpte170m");
                recorder.setVideoOption("color_primaries", "bt709");
                recorder.setVideoOption("color_trc", "bt709");
                recorder.setVideoOption("color_range", "tv");
                applyQualityOptions(recorder, spec.codec(), options.quality());
            } else {
                recorder.setPixelFormat(avutil.AV_PIX_FMT_BGR8);
            }
            if (withAudio) {
                recorder.setAudioCodec(spec.audioCodec());
                recorder.setAudioChannels(audioChannels);
                recorder.setSampleRate(audioSampleRate);
                if (spec.audioCodec() != avcodec.AV_CODEC_ID_PCM_S16LE) {
                    recorder.setAudioBitrate(128_000);
                }
            }
            recorder.start();
            if (!spec.gif()) {
                yuvConverter = new Yuv420Converter(painter.width, painter.height);
            }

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
                Frame frame = grabber.grab();
                if (frame == null) {
                    break;
                }
                if (frame.samples != null && withAudio) {
                    int frameChannels = frame.audioChannels > 0 ? frame.audioChannels : grabber.getAudioChannels();
                    int frameRate = frame.sampleRate > 0 ? frame.sampleRate : grabber.getSampleRate();
                    recorder.recordSamples(frameRate, frameChannels, frame.samples);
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
                if (ascii.columns() != painter.columns || ascii.rows() != painter.rows) {
                    continue;
                }
                painter.render(ascii);
                if (spec.gif()) {
                    recorder.record(encoder.convert(painter.image));
                } else {
                    yuvConverter.convert(painter.image);
                    recorder.recordImage(painter.width, painter.height, 8, 1, painter.width,
                            avutil.AV_PIX_FMT_YUV420P, yuvConverter.buffer());
                }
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
            outputDurationUs = frameIndex > 0L
                    ? Math.round(frameIndex * 1_000_000.0 / fps) : 0L;
            if (progress != null) {
                progress.accept(1.0);
            }
            return true;
        } finally {
            if (yuvConverter != null) {
                yuvConverter.close();
            }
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
            if (completed && outputDurationUs > 0L) {
                String format = spec.ffmpegFormat();
                if ("matroska".equals(format) || "webm".equals(format)) {
                    try {
                        patchMatroskaDuration(target, outputDurationUs);
                    } catch (Throwable ignored) {
                        // Duration metadata repair is best effort; the media streams are intact.
                    }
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

    private record EbmlElement(long id, long size, long dataStart) {
    }

    /**
     * JavaCV's audio path does not rescale AVPacket.duration to the container timebase, which
     * leaves an inflated Duration in Matroska/WebM headers. Rewrite that single float in place
     * once the recorder has finished writing the file.
     */
    private static void patchMatroskaDuration(Path target, long durationUs) throws IOException {
        try (java.io.RandomAccessFile raf = new java.io.RandomAccessFile(target.toFile(), "rw")) {
            EbmlElement header = readEbmlElement(raf);
            if (header == null || header.id() != 0x1A45DFA3L || header.size() < 0) {
                return;
            }
            raf.seek(header.dataStart() + header.size());
            EbmlElement segment = readEbmlElement(raf);
            if (segment == null || segment.id() != 0x18538067L) {
                return;
            }
            long segmentEnd = segment.size() >= 0
                    ? segment.dataStart() + segment.size() : raf.length();
            while (raf.getFilePointer() < segmentEnd) {
                long elementStart = raf.getFilePointer();
                EbmlElement child = readEbmlElement(raf);
                if (child == null || child.size() < 0) {
                    return;
                }
                if (child.id() == 0x1549A966L) { // Info
                    patchMatroskaInfo(raf, child, durationUs);
                    return;
                }
                long next = child.dataStart() + child.size();
                if (next <= elementStart || next > segmentEnd) {
                    return;
                }
                raf.seek(next);
            }
        }
    }

    private static void patchMatroskaInfo(java.io.RandomAccessFile raf, EbmlElement info,
            long durationUs) throws IOException {
        long end = info.dataStart() + info.size();
        raf.seek(info.dataStart());
        long timecodeScaleNs = 1_000_000L;
        long durationOffset = -1L;
        int durationSize = 0;
        while (raf.getFilePointer() < end) {
            EbmlElement child = readEbmlElement(raf);
            if (child == null || child.size() < 0 || child.dataStart() + child.size() > end) {
                break;
            }
            if (child.id() == 0x2AD7B1L && child.size() > 0 && child.size() <= 8) { // TimestampScale
                long value = 0L;
                for (int i = 0; i < child.size(); i++) {
                    int b = raf.read();
                    if (b < 0) {
                        return;
                    }
                    value = (value << 8) | b;
                }
                if (value > 0L) {
                    timecodeScaleNs = value;
                }
            } else if (child.id() == 0x4489L && (child.size() == 4 || child.size() == 8)) { // Duration
                durationOffset = child.dataStart();
                durationSize = (int) child.size();
            }
            raf.seek(child.dataStart() + child.size());
        }
        if (durationOffset < 0L) {
            return;
        }
        double ticks = durationUs * 1000.0 / timecodeScaleNs;
        raf.seek(durationOffset);
        if (durationSize == 8) {
            raf.writeDouble(ticks);
        } else {
            raf.writeFloat((float) ticks);
        }
    }

    private static EbmlElement readEbmlElement(java.io.RandomAccessFile raf) throws IOException {
        int firstId = raf.read();
        if (firstId < 0) {
            return null;
        }
        int idLength = ebmlVintLength(firstId);
        if (idLength < 1 || idLength > 4) {
            return null;
        }
        long id = firstId;
        for (int i = 1; i < idLength; i++) {
            int b = raf.read();
            if (b < 0) {
                return null;
            }
            id = (id << 8) | b;
        }
        int firstSize = raf.read();
        if (firstSize < 0) {
            return null;
        }
        int sizeLength = ebmlVintLength(firstSize);
        if (sizeLength < 1 || sizeLength > 8) {
            return null;
        }
        long size = firstSize & ((1L << (8 - sizeLength)) - 1L);
        for (int i = 1; i < sizeLength; i++) {
            int b = raf.read();
            if (b < 0) {
                return null;
            }
            size = (size << 8) | b;
        }
        if (size == (1L << (7 * sizeLength)) - 1L) {
            size = -1L;
        }
        return new EbmlElement(id, size, raf.getFilePointer());
    }

    private static int ebmlVintLength(int firstByte) {
        if ((firstByte & 0x80) != 0) {
            return 1;
        }
        if ((firstByte & 0x40) != 0) {
            return 2;
        }
        if ((firstByte & 0x20) != 0) {
            return 3;
        }
        if ((firstByte & 0x10) != 0) {
            return 4;
        }
        if ((firstByte & 0x08) != 0) {
            return 5;
        }
        if ((firstByte & 0x04) != 0) {
            return 6;
        }
        if ((firstByte & 0x02) != 0) {
            return 7;
        }
        if ((firstByte & 0x01) != 0) {
            return 8;
        }
        return 0;
    }

    /**
     * Converts the BGR canvas into the planar YUV420P layout FFmpegFrameRecorder accepts through
     * recordImage(), applying chroma/luma compensation without leaving RGB gamut clipping.
     */
    private static final class Yuv420Converter implements AutoCloseable {

        final int width;
        final int height;
        final int ySize;
        final int uvSize;
        final ByteBuffer bgrBuffer;
        final ByteBuffer yuvBuffer;
        final byte[] work;
        final BytePointer srcBase;
        final BytePointer dstBase;
        final PointerPointer<BytePointer> srcData;
        final IntPointer srcLines;
        final PointerPointer<BytePointer> dstData;
        final IntPointer dstLines;
        final SwsContext sws;

        Yuv420Converter(int width, int height) {
            this.width = width;
            this.height = height;
            this.ySize = width * height;
            this.uvSize = (width / 2) * (height / 2);
            this.bgrBuffer = ByteBuffer.allocateDirect(width * height * 3);
            this.yuvBuffer = ByteBuffer.allocateDirect(ySize + 2 * uvSize);
            this.work = new byte[ySize + 2 * uvSize];
            this.srcBase = new BytePointer(bgrBuffer).position(0);
            this.dstBase = new BytePointer(yuvBuffer).position(0);
            this.srcData = new PointerPointer<>(4);
            this.srcData.put(0, srcBase);
            this.srcLines = new IntPointer(width * 3, 0, 0, 0);
            this.dstData = new PointerPointer<>(4);
            this.dstLines = new IntPointer(4);
            int filled = avutil.av_image_fill_arrays(dstData, dstLines, dstBase,
                    avutil.AV_PIX_FMT_YUV420P, width, height, 1);
            if (filled < 0) {
                throw new IllegalStateException("无法初始化 YUV 缓冲: " + filled);
            }
            this.sws = swscale.sws_getContext(width, height, avutil.AV_PIX_FMT_BGR24,
                    width, height, avutil.AV_PIX_FMT_YUV420P, swscale.SWS_BICUBIC,
                    null, null, (DoublePointer) null);
            if (this.sws == null) {
                throw new IllegalStateException("无法初始化 BGR 到 YUV 的转换上下文");
            }
        }

        void convert(BufferedImage image) {
            byte[] bgr = ((java.awt.image.DataBufferByte) image.getRaster().getDataBuffer()).getData();
            bgrBuffer.position(0);
            bgrBuffer.put(bgr, 0, ySize * 3);
            bgrBuffer.position(0);
            swscale.sws_scale(sws, srcData, srcLines, 0, height, dstData, dstLines);
            yuvBuffer.position(0);
            yuvBuffer.get(work);
            for (int i = 0; i < ySize; i++) {
                work[i] = (byte) LUMA_LUT[work[i] & 0xFF];
            }
            for (int i = ySize; i < work.length; i++) {
                work[i] = (byte) CHROMA_LUT[work[i] & 0xFF];
            }
            yuvBuffer.position(0);
            yuvBuffer.put(work, 0, work.length);
            yuvBuffer.position(0);
        }

        ByteBuffer buffer() {
            return yuvBuffer;
        }

        @Override
        public void close() {
            swscale.sws_freeContext(sws);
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

        FramePainter(int columns, int rows, float charAspect, boolean keepExactSize) {
            this.columns = columns;
            this.rows = rows;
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
                        g2.setColor(new Color(color, true));
                        lastColor = color;
                    }
                    int x = (int) Math.round(originX + col * cellWidth + xInset);
                    g2.drawChars(chars, index, 1, x, y);
                }
            }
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
