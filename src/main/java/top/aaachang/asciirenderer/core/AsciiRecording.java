package top.aaachang.asciirenderer.core;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Locale;
import java.util.Objects;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * Stores a sequence of already-rendered {@link AsciiFrame}s so terminal playback no longer needs
 * the source video or FFmpeg. Frames are delta-encoded and compressed with GZIP.
 */
public final class AsciiRecording {

    public static final String EXTENSION = ".ascr";
    private static final int MAGIC = 0x41534352; // "ASCR"
    private static final int VERSION = 1;
    private static final int MAX_CELLS = 50_000_000;
    private static final double DEFAULT_FRAME_RATE = 25.0;

    private AsciiRecording() {
    }

    public record Header(int columns, int rows, float charAspect, float frameRate) {
        public long frameDurationUs() {
            float fps = frameRate;
            if (!(fps > 0.01f) || Float.isInfinite(fps)) {
                fps = (float) DEFAULT_FRAME_RATE;
            }
            return Math.max(1L, Math.round(1_000_000.0 / fps));
        }
    }

    public static boolean isRecordingFile(Path path) {
        if (path == null || path.getFileName() == null) {
            return false;
        }
        return path.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(EXTENSION);
    }

    /**
     * Writes recording header and delta-encoded frames. The first frame is compared against an
     * all-space canvas, so blank cells never need to be stored.
     */
    public static final class Writer implements AutoCloseable {

        private final int columns;
        private final int rows;
        private final int cells;
        private final byte[] mask;
        private final char[] previousChars;
        private final int[] previousColors;
        private final DataOutputStream out;
        private final GZIPOutputStream gzip;
        private final OutputStream fileOut;
        private long lastTimestampUs = Long.MIN_VALUE;
        private boolean closed;

        public Writer(Path target, int columns, int rows, float charAspect, double frameRate)
                throws IOException {
            Objects.requireNonNull(target, "target");
            if (columns <= 0 || rows <= 0) {
                throw new IllegalArgumentException("columns and rows must be positive");
            }
            long totalCells = (long) columns * rows;
            if (totalCells > MAX_CELLS) {
                throw new IllegalArgumentException("录制画面尺寸过大: " + columns + "x" + rows);
            }
            this.columns = columns;
            this.rows = rows;
            this.cells = (int) totalCells;
            this.mask = new byte[(cells + 7) / 8];
            this.previousChars = new char[cells];
            Arrays.fill(previousChars, ' ');
            this.previousColors = new int[cells];
            float aspect = Float.isFinite(charAspect) && charAspect > 0.0f
                    ? charAspect : AsciiConverter.CHAR_ASPECT;
            float fps = (float) ((Double.isFinite(frameRate) && frameRate > 0.01 && frameRate <= 1000.0)
                    ? frameRate : DEFAULT_FRAME_RATE);
            Path parent = target.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            this.fileOut = Files.newOutputStream(target);
            this.gzip = new GZIPOutputStream(new BufferedOutputStream(fileOut, 1 << 16), 1 << 15);
            this.out = new DataOutputStream(gzip);
            try {
                out.writeInt(MAGIC);
                out.writeInt(VERSION);
                out.writeInt(columns);
                out.writeInt(rows);
                out.writeFloat(aspect);
                out.writeFloat(fps);
            } catch (IOException ex) {
                closeQuietly();
                throw ex;
            }
        }

        public void writeFrame(AsciiFrame frame, long timestampUs) throws IOException {
            Objects.requireNonNull(frame, "frame");
            if (closed) {
                throw new IOException("录制文件已关闭");
            }
            if (frame.columns() != columns || frame.rows() != rows) {
                throw new IOException("帧尺寸与录制文件不一致");
            }
            if (timestampUs < 0L) {
                timestampUs = 0L;
            }
            if (lastTimestampUs != Long.MIN_VALUE && timestampUs < lastTimestampUs) {
                timestampUs = lastTimestampUs;
            }
            char[] chars = frame.chars();
            int[] colors = frame.colors();
            Arrays.fill(mask, (byte) 0);
            for (int i = 0; i < cells; i++) {
                char ch = chars[i];
                if (ch > 0x7F) {
                    throw new IOException("录制仅支持 ASCII 字符: " + (int) ch);
                }
                int rgb = ch == ' ' ? 0 : (colors[i] & 0xFFFFFF);
                int previousRgb = previousChars[i] == ' ' ? 0 : previousColors[i];
                if (ch != previousChars[i] || rgb != previousRgb) {
                    mask[i >>> 3] |= (byte) (1 << (i & 7));
                }
            }
            out.writeLong(timestampUs);
            out.write(mask);
            for (int i = 0; i < cells; i++) {
                if ((mask[i >>> 3] & (1 << (i & 7))) == 0) {
                    continue;
                }
                char ch = chars[i];
                int rgb = ch == ' ' ? 0 : (colors[i] & 0xFFFFFF);
                out.writeByte(ch);
                out.writeByte((rgb >> 16) & 0xFF);
                out.writeByte((rgb >> 8) & 0xFF);
                out.writeByte(rgb & 0xFF);
                previousChars[i] = ch;
                previousColors[i] = rgb;
            }
            lastTimestampUs = timestampUs;
        }

        @Override
        public void close() throws IOException {
            if (closed) {
                return;
            }
            closed = true;
            IOException error = null;
            try {
                out.flush();
            } catch (IOException ex) {
                error = ex;
            }
            try {
                gzip.finish();
            } catch (IOException ex) {
                if (error == null) {
                    error = ex;
                }
            }
            try {
                gzip.close();
            } catch (IOException ex) {
                if (error == null) {
                    error = ex;
                }
            }
            if (error != null) {
                throw error;
            }
        }

        private void closeQuietly() {
            try {
                gzip.close();
            } catch (IOException ignored) {
                // Best effort cleanup for a failed construction.
            }
        }
    }

    /**
     * Streams frames back from a recording. The returned {@link AsciiFrame} reuses the reader's
     * buffers and is only valid until the next call to {@link #next()}.
     */
    public static final class Reader implements AutoCloseable {

        private final Header header;
        private final int columns;
        private final int rows;
        private final int cells;
        private final byte[] mask;
        private final char[] chars;
        private final int[] colors;
        private final AsciiFrame frame;
        private final DataInputStream in;
        private final GZIPInputStream gzip;
        private final InputStream fileIn;
        private long timestampUs;
        private boolean closed;

        public Reader(Path source) throws IOException {
            Objects.requireNonNull(source, "source");
            this.fileIn = Files.newInputStream(source);
            GZIPInputStream openedGzip = null;
            try {
                openedGzip = new GZIPInputStream(new BufferedInputStream(fileIn, 1 << 16), 1 << 16);
                this.in = new DataInputStream(openedGzip);
                int magic;
                try {
                    magic = in.readInt();
                } catch (EOFException ex) {
                    throw new IOException("录制文件不完整或格式错误");
                }
                if (magic != MAGIC) {
                    throw new IOException("不是有效的 ASCII 录制文件");
                }
                int version = in.readInt();
                if (version != VERSION) {
                    throw new IOException("不支持的录制文件版本: " + version);
                }
                int cols = in.readInt();
                int rowCount = in.readInt();
                if (cols <= 0 || rowCount <= 0 || (long) cols * rowCount > MAX_CELLS) {
                    throw new IOException("录制文件中的画面尺寸无效");
                }
                float aspect = in.readFloat();
                if (!Float.isFinite(aspect) || aspect <= 0.0f) {
                    aspect = AsciiConverter.CHAR_ASPECT;
                }
                float fps = in.readFloat();
                if (!Float.isFinite(fps) || fps <= 0.01f || fps > 1000.0f) {
                    fps = (float) DEFAULT_FRAME_RATE;
                }
                this.columns = cols;
                this.rows = rowCount;
                this.cells = cols * rowCount;
                this.mask = new byte[(cells + 7) / 8];
                this.chars = new char[cells];
                Arrays.fill(this.chars, ' ');
                this.colors = new int[cells];
                this.frame = new AsciiFrame(cols, rowCount, chars, colors, aspect);
                this.header = new Header(cols, rowCount, aspect, fps);
                this.gzip = openedGzip;
            } catch (IOException | RuntimeException ex) {
                if (openedGzip != null) {
                    try {
                        openedGzip.close();
                    } catch (IOException ignored) {
                        // Best effort cleanup while propagating the parse error.
                    }
                } else {
                    try {
                        fileIn.close();
                    } catch (IOException ignored) {
                        // Best effort cleanup while propagating the parse error.
                    }
                }
                throw ex;
            }
        }

        public Header header() {
            return header;
        }

        public long timestampUs() {
            return timestampUs;
        }

        /** Reads the next frame; returns false at the end of the recording. */
        public boolean next() throws IOException {
            if (closed) {
                return false;
            }
            try {
                timestampUs = in.readLong();
            } catch (EOFException ex) {
                return false;
            }
            in.readFully(mask);
            for (int i = 0; i < cells; i++) {
                if ((mask[i >>> 3] & (1 << (i & 7))) == 0) {
                    continue;
                }
                int ch = in.readUnsignedByte();
                int r = in.readUnsignedByte();
                int g = in.readUnsignedByte();
                int b = in.readUnsignedByte();
                char c = (char) ch;
                chars[i] = c;
                colors[i] = c == ' ' ? 0 : (0xFF000000 | (r << 16) | (g << 8) | b);
            }
            return true;
        }

        public AsciiFrame frame() {
            return frame;
        }

        @Override
        public void close() throws IOException {
            if (closed) {
                return;
            }
            closed = true;
            gzip.close();
        }
    }
}
