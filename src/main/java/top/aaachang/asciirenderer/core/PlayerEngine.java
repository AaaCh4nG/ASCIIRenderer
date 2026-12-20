package top.aaachang.asciirenderer.core;

import org.bytedeco.javacv.FFmpegFrameGrabber;
import org.bytedeco.javacv.Frame;
import org.bytedeco.javacv.Java2DFrameConverter;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Single-threaded video decode / pacing engine.
 *
 * <p>All FFmpeg objects are confined to one daemon worker thread. Callers on the Swing event
 * dispatch thread enqueue commands ({@link #open(Path)}, {@link #play()}, {@link #seekToMicros(long)},
 * ...), and the worker reports back through a {@link Listener}. Every callback carries the session
 * generation so the UI can discard events that belong to a video it has already replaced.</p>
 *
 * <p>The engine renders pictures and drives the audio track in parallel through
 * {@link AudioPlayer}.</p>
 */
public final class PlayerEngine implements AutoCloseable {

    public enum State {
        EMPTY,
        OPENING,
        PAUSED,
        PLAYING,
        ENDED,
        ERROR,
        CLOSED
    }

    public interface Listener {
        void onVideoLoaded(long generation, VideoInfo info);

        void onFrame(long generation, AsciiFrame frame, long positionMicros);

        void onStateChanged(long generation, State state);

        void onError(long generation, String message);
    }

    private interface Command {
    }

    private record OpenCmd(long generation, Path path, long startPositionUs) implements Command {
    }

    private record PlayCmd() implements Command {
    }

    private record PauseCmd() implements Command {
    }

    private record ToggleCmd() implements Command {
    }

    private record StopCmd() implements Command {
    }

    private record SeekCmd(long positionMicros) implements Command {
    }

    private record SettingsCmd(RenderSettings settings) implements Command {
    }

    private record CloseCmd() implements Command {
    }

    private static final long MAX_WAIT_SLICE_NANOS = TimeUnit.MILLISECONDS.toNanos(10);
    private static final double FALLBACK_FRAME_RATE = 25.0;

    private final Listener listener;
    private final BlockingQueue<Command> commands = new LinkedBlockingQueue<>();
    private final AtomicBoolean loop = new AtomicBoolean(false);
    private final AtomicLong nextGeneration = new AtomicLong();
    private final Thread thread;
    private final Java2DFrameConverter converter = new Java2DFrameConverter();
    private final AudioPlayer audio = new AudioPlayer();

    private volatile State state = State.EMPTY;
    private volatile boolean closing;

    // ---- Fields below are confined to the worker thread. ----

    private long generation;
    private FFmpegFrameGrabber grabber;
    private RenderSettings settings = RenderSettings.defaults();
    /**
     * Most recently decoded frame. Java2DFrameConverter reuses its internal image, so this is
     * only read while paused (when no decode is in flight) to re-render after a settings change.
     */
    private BufferedImage lastImage;
    private boolean hasFrame;
    private double frameRate = FALLBACK_FRAME_RATE;
    private long durationUs;
    private long positionUs;
    /** Wall-clock origin: anchorNanos + positionMicros * 1000 is when the current frame is due. */
    private long anchorNanos;
    private boolean playing;
    /** Bumped whenever a command changes timeline / playback / render settings. */
    private long controlEpoch;
    /**
     * Timestamp of the first video frame in FFmpeg's raw stream domain. Frame timestamps may
     * include the stream start time, so the UI/seek domain is {@code rawTimestamp - startOffsetUs}.
     */
    private long startOffsetUs;

    public PlayerEngine(Listener listener) {
        this.listener = Objects.requireNonNull(listener, "listener");
        this.thread = new Thread(this::runLoop, "ascii-renderer-engine");
        this.thread.setDaemon(true);
        this.thread.start();
    }

    // ------------------------------------------------------------------ public API

    /**
     * Starts opening {@code file} and returns the generation id that callbacks for it will carry.
     */
    public long open(Path file) {
        return open(file, 0L);
    }

    /**
     * Starts opening {@code file} at {@code startPositionMicros} and returns the generation id
     * that callbacks for it will carry.
     */
    public long open(Path file, long startPositionMicros) {
        Objects.requireNonNull(file, "file");
        long gen = nextGeneration.incrementAndGet();
        commands.add(new OpenCmd(gen, file.toAbsolutePath().normalize(),
                Math.max(0L, startPositionMicros)));
        return gen;
    }

    public void play() {
        commands.add(new PlayCmd());
    }

    public void pause() {
        commands.add(new PauseCmd());
    }

    public void togglePlay() {
        commands.add(new ToggleCmd());
    }

    public void stop() {
        commands.add(new StopCmd());
    }

    public void seekToMicros(long targetMicros) {
        commands.add(new SeekCmd(Math.max(0L, targetMicros)));
    }

    public void setSettings(RenderSettings newSettings) {
        commands.add(new SettingsCmd(Objects.requireNonNull(newSettings, "newSettings")));
    }

    public void setLoop(boolean enabled) {
        loop.set(enabled);
    }

    public void setVolume(float volume) {
        audio.setVolume(volume);
    }

    public boolean isLooping() {
        return loop.get();
    }

    public State state() {
        return state;
    }

    @Override
    public synchronized void close() {
        if (closing) {
            return;
        }
        closing = true;
        commands.add(new CloseCmd());
        thread.interrupt();
        try {
            thread.join(2500L);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        audio.close();
    }

    // ------------------------------------------------------------------ worker loop

    private void runLoop() {
        try {
            while (!closing) {
                Command command = commands.poll();
                if (command != null) {
                    command = coalesceRepeats(command);
                    if (!safeHandle(command)) {
                        break;
                    }
                    continue;
                }

                if (grabber == null || !playing) {
                    // Idle or paused: sleep until something happens.
                    command = commands.take();
                    command = coalesceRepeats(command);
                    if (!safeHandle(command)) {
                        break;
                    }
                    continue;
                }

                playOneFrame();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Throwable t) {
            if (!closing) {
                playing = false;
                lastImage = null;
                hasFrame = false;
                reportError("播放引擎发生异常：" + describe(t));
                setState(State.ERROR);
            }
        } finally {
            playing = false;
            closeGrabber();
        }
    }

    /** Drops queued commands that have already been superseded by a newer one of the same kind. */
    private Command coalesceRepeats(Command command) {
        if (command instanceof SettingsCmd) {
            while (commands.peek() instanceof SettingsCmd) {
                command = commands.poll();
            }
        } else if (command instanceof SeekCmd) {
            while (commands.peek() instanceof SeekCmd) {
                command = commands.poll();
            }
        }
        return command;
    }

    private boolean safeHandle(Command command) {
        try {
            return handle(command);
        } catch (Throwable t) {
            playing = false;
            controlEpoch++;
            lastImage = null;
            hasFrame = false;
            closeGrabber();
            reportError("操作失败：" + describe(t));
            setState(State.ERROR);
            return true;
        }
    }

    private boolean handle(Command command) {
        if (command instanceof OpenCmd open) {
            handleOpen(open.generation(), open.path(), open.startPositionUs());
        } else if (command instanceof SettingsCmd change) {
            handleSettings(change.settings());
        } else if (command instanceof PlayCmd) {
            handlePlay();
        } else if (command instanceof PauseCmd) {
            handlePause();
        } else if (command instanceof ToggleCmd) {
            if (playing) {
                handlePause();
            } else {
                handlePlay();
            }
        } else if (command instanceof StopCmd) {
            handleStop();
        } else if (command instanceof SeekCmd seek) {
            handleSeek(seek.positionMicros());
        } else if (command instanceof CloseCmd) {
            return false;
        }
        return true;
    }

    // ------------------------------------------------------------------ command handlers

    private void handleOpen(long gen, Path path, long startPositionUs) {
        playing = false;
        audio.setSource(path);
        controlEpoch++;
        closeGrabber();
        lastImage = null;
        hasFrame = false;
        durationUs = 0L;
        positionUs = 0L;
        startOffsetUs = 0L;
        generation = gen;
        setState(State.OPENING);

        FFmpegFrameGrabber candidate = null;
        try {
            if (!Files.isRegularFile(path)) {
                throw new IOException("文件不存在或不可读");
            }
            candidate = new FFmpegFrameGrabber(path.toFile());
            candidate.start();

            Frame firstFrame = candidate.grabImage();
            if (firstFrame == null) {
                throw new IOException("未在文件中找到可解码的视频画面");
            }

            int width = candidate.getImageWidth();
            int height = candidate.getImageHeight();
            if (width <= 0 || height <= 0) {
                throw new IOException("无效的视频尺寸");
            }

            BufferedImage image = converter.getBufferedImage(firstFrame);
            if (image == null) {
                throw new IOException("无法读取视频首帧");
            }

            double fps = candidate.getFrameRate();
            if (!(fps > 0.01) || fps > 1000.0) {
                fps = FALLBACK_FRAME_RATE;
            }

            long duration = candidate.getLengthInTime();
            if (duration <= 0L) {
                // getLengthInFrames() is itself derived from getLengthInTime(), so this is only
                // a best-effort fallback for containers that expose frame counts directly.
                long frames = candidate.getLengthInFrames();
                if (frames > 0L) {
                    duration = Math.round(frames * 1_000_000.0 / fps);
                }
            }
            if (duration < 0L) {
                duration = 0L;
            }

            // FFmpegFrameGrabber reports raw stream PTS values, which may start at the stream's
            // start_time (positive) or slightly before zero (B-frames). Normalise positions
            // relative to the first frame for both display and seek requests.
            long firstRawTimestamp = candidate.getTimestamp();
            long offset = firstRawTimestamp == Long.MIN_VALUE ? 0L : firstRawTimestamp;

            grabber = candidate;
            candidate = null;
            frameRate = fps;
            durationUs = duration;
            startOffsetUs = offset;
            positionUs = 0L;
            lastImage = image;
            hasFrame = true;
            anchorNanos = System.nanoTime();

            long start = Math.max(0L, startPositionUs);
            if (durationUs > 0L) {
                start = Math.min(start, Math.max(0L, durationUs - 1L));
            }
            if (start > 0L && !seekAndRender(start, false)) {
                positionUs = 0L;
                lastImage = image;
                hasFrame = true;
            }

            VideoInfo info = new VideoInfo(path, width, height, fps, durationUs);
            publishVideoLoaded(info);
            publishFrame(AsciiConverter.convert(lastImage, settings), positionUs);
            setState(State.PAUSED);
        } catch (Throwable t) {
            if (candidate != null) {
                try {
                    candidate.stop();
                } catch (Throwable ignored) {
                    // Best effort cleanup.
                }
            }
            grabber = null;
            lastImage = null;
            hasFrame = false;
            durationUs = 0L;
            positionUs = 0L;
            audio.setSource(null);
            reportError(friendlyOpenError(path, t));
            setState(State.ERROR);
        }
    }

    private void handleSettings(RenderSettings newSettings) {
        settings = newSettings;
        if (!playing && hasFrame && lastImage != null
                && (state == State.PAUSED || state == State.ENDED)) {
            // While playing, the in-flight frame is converted with the new settings after its
            // deadline, so no frame needs to be dropped here.
            controlEpoch++;
            publishFrame(AsciiConverter.convert(lastImage, settings), positionUs);
        }
    }

    private void handlePlay() {
        if (grabber == null) {
            return;
        }
        if (state == State.ENDED) {
            controlEpoch++;
            if (!seekAndRender(0L)) {
                return;
            }
        }
        if (!playing) {
            playing = true;
            controlEpoch++;
            anchorNanos = System.nanoTime() - positionUs * 1000L;
            setState(State.PLAYING);
            audio.play(positionUs);
        }
    }

    private void handlePause() {
        controlEpoch++;
        audio.pause();
        if (playing) {
            playing = false;
            if (grabber != null) {
                setState(State.PAUSED);
            }
        }
    }

    private void handleStop() {
        controlEpoch++;
        audio.pause();
        if (grabber == null) {
            return;
        }
        playing = false;
        if (seekAndRender(0L)) {
            anchorNanos = System.nanoTime() - positionUs * 1000L;
        }
        if (grabber != null) {
            setState(State.PAUSED);
        }
    }

    private void handleSeek(long targetUs) {
        if (grabber == null) {
            return;
        }
        boolean wasEnded = state == State.ENDED;
        if (wasEnded) {
            playing = false;
        }
        seekAndRender(targetUs);
        controlEpoch++;
        if (grabber == null) {
            return;
        }
        anchorNanos = System.nanoTime() - positionUs * 1000L;
        if (playing) {
            audio.play(positionUs);
        } else {
            audio.pause();
        }
        if (wasEnded) {
            setState(State.PAUSED);
        }
    }

    // ------------------------------------------------------------------ playback step

    private void playOneFrame() throws InterruptedException {
        if (grabber == null || !playing) {
            return;
        }
        long epoch = controlEpoch;

        Frame frame;
        try {
            frame = grabber.grabImage();
        } catch (Throwable t) {
            failPlayback("解码视频帧失败：" + describe(t));
            return;
        }
        if (frame == null) {
            handleEndOfStream();
            return;
        }

        BufferedImage image;
        long rawTimestamp;
        try {
            image = converter.getBufferedImage(frame);
            rawTimestamp = grabber.getTimestamp();
        } catch (Throwable t) {
            failPlayback("转换视频帧失败：" + describe(t));
            return;
        }
        if (image == null) {
            return;
        }

        long framePosition;
        if (rawTimestamp == Long.MIN_VALUE) {
            framePosition = positionUs + Math.max(1L, Math.round(1_000_000.0 / frameRate));
        } else {
            framePosition = Math.max(0L, rawTimestamp - startOffsetUs);
        }
        // Pacing always follows the media timestamps, even if container duration metadata is a
        // little short; the UI simply clamps the timeline fraction for display.
        long deadlineNanos = anchorNanos + framePosition * 1000L;
        if (!waitUntil(deadlineNanos, epoch)) {
            return;
        }
        if (!playing || grabber == null || closing || controlEpoch != epoch) {
            return;
        }

        positionUs = framePosition;
        lastImage = image;
        hasFrame = true;
        publishFrame(AsciiConverter.convert(image, settings), positionUs);
    }

    /**
     * Waits until {@code deadlineNanos}, handling commands that arrive in the meantime.
     *
     * @return true when the pending frame should still be shown, false if it must be dropped
     */
    private boolean waitUntil(long deadlineNanos, long epoch) throws InterruptedException {
        while (true) {
            if (closing || !playing || grabber == null || controlEpoch != epoch) {
                return false;
            }
            long remaining = deadlineNanos - System.nanoTime();
            if (remaining <= 0L) {
                return true;
            }
            long slice = Math.min(remaining, MAX_WAIT_SLICE_NANOS);
            Command command = commands.poll(slice, TimeUnit.NANOSECONDS);
            if (command != null) {
                command = coalesceRepeats(command);
                if (!safeHandle(command)) {
                    return false;
                }
                if (controlEpoch != epoch) {
                    return false;
                }
            }
        }
    }

    private void handleEndOfStream() {
        if (loop.get() && grabber != null) {
            controlEpoch++;
            if (seekAndRender(0L)) {
                anchorNanos = System.nanoTime() - positionUs * 1000L;
                audio.play(0L);
                return;
            }
        }
        finishPlayback();
    }

    private void finishPlayback() {
        playing = false;
        controlEpoch++;
        audio.pause();
        if (durationUs > 0L) {
            positionUs = durationUs;
        }
        setState(State.ENDED);
    }

    private void failPlayback(String message) {
        playing = false;
        controlEpoch++;
        audio.pause();
        lastImage = null;
        hasFrame = false;
        closeGrabber();
        reportError(message);
        setState(State.ERROR);
    }

    /**
     * Seeks to (approximately) {@code requestedUs} using JavaCV's frame-accurate video seek and
     * publishes the frame found there.
     *
     * @return true if a frame was rendered
     */
    private boolean seekAndRender(long requestedUs) {
        return seekAndRender(requestedUs, true);
    }

    private boolean seekAndRender(long requestedUs, boolean publish) {
        if (grabber == null) {
            return false;
        }
        long target = Math.max(0L, requestedUs);
        if (durationUs > 0L) {
            target = Math.min(target, Math.max(0L, durationUs - 1L));
        }
        try {
            // setVideoTimestamp() seeks and decodes forward until reaching the requested time;
            // the following grabImage() simply returns that already-decoded frame.
            grabber.setVideoTimestamp(target);
            Frame frame = grabber.grabImage();
            if (frame == null) {
                return false;
            }
            BufferedImage image = converter.getBufferedImage(frame);
            if (image == null) {
                return false;
            }
            long raw = grabber.getTimestamp();
            long ts = raw == Long.MIN_VALUE ? target : Math.max(0L, raw - startOffsetUs);
            positionUs = ts;
            lastImage = image;
            hasFrame = true;
            if (publish) {
                publishFrame(AsciiConverter.convert(image, settings), positionUs);
            }
            anchorNanos = System.nanoTime() - positionUs * 1000L;
            return true;
        } catch (Throwable t) {
            // Seeking failures are non-fatal: keep the previously displayed frame.
            return false;
        }
    }

    private void closeGrabber() {
        FFmpegFrameGrabber current = grabber;
        grabber = null;
        if (current != null) {
            try {
                current.stop();
            } catch (Throwable ignored) {
                // Best effort cleanup.
            }
        }
    }

    // ------------------------------------------------------------------ callbacks

    private void publishVideoLoaded(VideoInfo info) {
        try {
            listener.onVideoLoaded(generation, info);
        } catch (RuntimeException e) {
            e.printStackTrace();
        }
    }

    private void publishFrame(AsciiFrame frame, long posUs) {
        try {
            listener.onFrame(generation, frame, posUs);
        } catch (RuntimeException e) {
            e.printStackTrace();
        }
    }

    private void setState(State next) {
        state = next;
        try {
            listener.onStateChanged(generation, next);
        } catch (RuntimeException e) {
            e.printStackTrace();
        }
    }

    private void reportError(String message) {
        try {
            listener.onError(generation, message);
        } catch (RuntimeException e) {
            e.printStackTrace();
        }
    }

    // ------------------------------------------------------------------ messages

    private static String friendlyOpenError(Path path, Throwable t) {
        String name = path.getFileName() == null ? path.toString() : path.getFileName().toString();
        if (t instanceof UnsatisfiedLinkError || t instanceof NoClassDefFoundError) {
            return "无法加载 FFmpeg 原生库，请确认 Maven 依赖已完整下载后重试。\n(" + describe(t) + ")";
        }
        if (t instanceof OutOfMemoryError) {
            return "内存不足，无法打开该视频。";
        }
        return "无法打开视频「" + name + "」：" + describe(t);
    }

    private static String describe(Throwable t) {
        String message = t.getMessage();
        String type = t.getClass().getSimpleName();
        if (message == null || message.isBlank()) {
            return type;
        }
        return type + ": " + message;
    }
}
