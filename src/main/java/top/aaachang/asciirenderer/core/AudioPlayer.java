package top.aaachang.asciirenderer.core;

import org.bytedeco.javacv.FFmpegFrameGrabber;
import org.bytedeco.javacv.Frame;
import org.bytedeco.javacv.FrameGrabber;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.DataLine;
import javax.sound.sampled.SourceDataLine;
import java.nio.ShortBuffer;
import java.nio.file.Path;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * Plays a video's audio track through Java Sound in a dedicated daemon thread. Commands are
 * fire-and-forget and processed on the audio thread so decoding or writing to the sound card can
 * never stall the video decode loop or the Swing EDT.
 */
final class AudioPlayer implements AutoCloseable {

    private sealed interface Command {
    }

    private record SetSourceCmd(Path path) implements Command {
    }

    private record PlayCmd(long positionUs) implements Command {
    }

    private record PauseCmd() implements Command {
    }

    private record CloseCmd() implements Command {
    }

    private static final int WRITE_CHUNK_BYTES = 4096;
    private static final long IDLE_WAIT_MS = 5L;
    private static final double BUFFER_SECONDS = 0.2;

    private final BlockingQueue<Command> commands = new LinkedBlockingQueue<>();
    private final Thread thread;
    private volatile boolean closing;
    private volatile float volume = 1.0f;

    // ---- Fields below are confined to the audio thread. ----
    private Path sourcePath;
    private FFmpegFrameGrabber grabber;
    private SourceDataLine line;
    private int sampleRate;
    private int channels;
    private boolean playing;
    private long seekTargetUs = -1L;

    AudioPlayer() {
        this.thread = new Thread(this::runLoop, "ascii-renderer-audio");
        this.thread.setDaemon(true);
        this.thread.start();
    }

    void setSource(Path path) {
        if (closing) {
            return;
        }
        commands.add(new SetSourceCmd(path == null ? null : path.toAbsolutePath().normalize()));
    }

    void play(long positionUs) {
        if (closing) {
            return;
        }
        commands.add(new PlayCmd(Math.max(0L, positionUs)));
    }

    void pause() {
        if (closing) {
            return;
        }
        commands.add(new PauseCmd());
    }

    void setVolume(float volume) {
        if (Float.isNaN(volume)) {
            return;
        }
        this.volume = Math.max(0.0f, Math.min(1.0f, volume));
    }

    @Override
    public void close() {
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
    }

    private void runLoop() {
        try {
            while (!closing) {
                Command command = commands.poll();
                if (command != null) {
                    if (!safeHandle(command)) {
                        break;
                    }
                    continue;
                }
                if (!playing) {
                    command = commands.take();
                    if (!safeHandle(command)) {
                        break;
                    }
                    continue;
                }
                try {
                    pump();
                } catch (Throwable t) {
                    // Audio problems must never break video playback; stop this track quietly.
                    playing = false;
                    stopLinePlayback();
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            stopAndRelease();
        }
    }

    private boolean safeHandle(Command command) {
        try {
            return handle(command);
        } catch (Throwable t) {
            playing = false;
            stopLinePlayback();
            return true;
        }
    }

    private boolean handle(Command command) throws Exception {
        if (command instanceof CloseCmd) {
            return false;
        }
        if (command instanceof SetSourceCmd source) {
            stopAndRelease();
            sourcePath = source.path();
            if (sourcePath != null && openSource()) {
                // Warm up the decoder and output line while the video is still opening so the
                // first play command starts audio immediately.
                openLine();
            }
            return true;
        }
        if (command instanceof PauseCmd) {
            playing = false;
            stopLinePlayback();
            return true;
        }
        if (command instanceof PlayCmd play) {
            startPlayback(play.positionUs());
            return true;
        }
        return true;
    }

    private void startPlayback(long positionUs) throws Exception {
        if (sourcePath == null) {
            return;
        }
        boolean openedNow = false;
        if (grabber == null) {
            if (!openSource()) {
                playing = false;
                return;
            }
            openedNow = true;
        }
        if (line == null) {
            if (!openLine()) {
                playing = false;
                return;
            }
        }
        boolean needsSeek = !openedNow || positionUs > 0L;
        if (needsSeek) {
            try {
                grabber.setAudioTimestamp(positionUs);
            } catch (Throwable t) {
                releaseSource();
                if (!openSource() || !openLine()) {
                    playing = false;
                    return;
                }
                if (positionUs > 0L) {
                    grabber.setAudioTimestamp(positionUs);
                }
            }
        }
        seekTargetUs = needsSeek ? positionUs : -1L;
        stopLinePlayback();
        line.start();
        playing = true;
    }

    private boolean openSource() {
        FFmpegFrameGrabber candidate = null;
        try {
            candidate = new FFmpegFrameGrabber(sourcePath.toFile());
            candidate.setSampleMode(FrameGrabber.SampleMode.SHORT);
            candidate.start();
            if (!candidate.hasAudio() || candidate.getAudioChannels() <= 0
                    || candidate.getSampleRate() <= 0) {
                stopGrabber(candidate);
                return false;
            }
            grabber = candidate;
            channels = candidate.getAudioChannels();
            sampleRate = candidate.getSampleRate();
            return true;
        } catch (Throwable t) {
            stopGrabber(candidate);
            releaseSource();
            return false;
        }
    }

    private boolean openLine() {
        try {
            AudioFormat format = new AudioFormat(AudioFormat.Encoding.PCM_SIGNED, sampleRate, 16,
                    channels, channels * 2, sampleRate, false);
            DataLine.Info info = new DataLine.Info(SourceDataLine.class, format);
            if (!AudioSystem.isLineSupported(info)) {
                return false;
            }
            SourceDataLine candidate = (SourceDataLine) AudioSystem.getLine(info);
            int bufferBytes = Math.max(4096,
                    (int) Math.round(sampleRate * channels * 2 * BUFFER_SECONDS));
            candidate.open(format, bufferBytes);
            line = candidate;
            return true;
        } catch (Throwable t) {
            line = null;
            return false;
        }
    }

    private void pump() throws Exception {
        if (!playing || grabber == null || line == null) {
            return;
        }
        Frame frame = grabber.grabSamples();
        if (frame == null || frame.samples == null || frame.samples.length == 0) {
            // End of the audio track: let the sound card drain what is already queued.
            playing = false;
            return;
        }
        int frameChannels = frame.audioChannels > 0 ? frame.audioChannels : channels;
        int frameRate = frame.sampleRate > 0 ? frame.sampleRate : sampleRate;
        if (frameChannels != channels || frameRate != sampleRate) {
            // Unusual mid-stream format change; rebuild the output line for the new format.
            channels = frameChannels;
            sampleRate = frameRate;
            stopAndCloseLine();
            if (!openLine()) {
                playing = false;
                return;
            }
            line.start();
        }
        byte[] pcm = toPcm16(frame, frameChannels);
        int offset = 0;
        if (seekTargetUs >= 0L) {
            long target = seekTargetUs;
            seekTargetUs = -1L;
            if (frame.timestamp > 0L && frame.timestamp < target) {
                long deltaUs = target - frame.timestamp;
                int bytesPerFrame = frameChannels * 2;
                int skipFrames = (int) Math.min(pcm.length / bytesPerFrame,
                        Math.round(deltaUs * frameRate / 1_000_000.0));
                offset = skipFrames * bytesPerFrame;
            }
        }
        if (offset < pcm.length) {
            writePcm(pcm, offset, pcm.length - offset);
        }
    }

    private void writePcm(byte[] data, int offset, int length) throws Exception {
        int end = offset + length;
        int frameBytes = Math.max(1, channels * 2);
        while (offset < end && playing && !closing) {
            Command command = commands.poll();
            if (command != null) {
                handle(command);
                return;
            }
            int available = line == null ? 0 : line.available();
            if (available <= 0) {
                Command waited = commands.poll(IDLE_WAIT_MS, TimeUnit.MILLISECONDS);
                if (waited != null) {
                    handle(waited);
                    return;
                }
                continue;
            }
            int chunk = Math.min(Math.min(available, end - offset), WRITE_CHUNK_BYTES);
            chunk -= chunk % frameBytes;
            if (chunk <= 0) {
                Command waited = commands.poll(IDLE_WAIT_MS, TimeUnit.MILLISECONDS);
                if (waited != null) {
                    handle(waited);
                    return;
                }
                continue;
            }
            line.write(data, offset, chunk);
            offset += chunk;
        }
    }

    private byte[] toPcm16(Frame frame, int frameChannels) {
        float gain = volume;
        byte[] out;
        if (frame.samples.length == 1 && frame.samples[0] instanceof ShortBuffer interleaved) {
            ShortBuffer samples = interleaved.duplicate();
            out = new byte[samples.remaining() * 2];
            int i = 0;
            while (samples.hasRemaining()) {
                short value = applyGain(samples.get(), gain);
                out[i++] = (byte) value;
                out[i++] = (byte) (value >> 8);
            }
            return out;
        }
        ShortBuffer[] channelBuffers = new ShortBuffer[frameChannels];
        int perChannel = Integer.MAX_VALUE;
        for (int c = 0; c < frameChannels; c++) {
            channelBuffers[c] = c < frame.samples.length && frame.samples[c] instanceof ShortBuffer sb
                    ? sb.duplicate() : null;
            if (channelBuffers[c] == null) {
                return new byte[0];
            }
            perChannel = Math.min(perChannel, channelBuffers[c].remaining());
        }
        out = new byte[perChannel * frameChannels * 2];
        int i = 0;
        for (int s = 0; s < perChannel; s++) {
            for (int c = 0; c < frameChannels; c++) {
                short value = applyGain(channelBuffers[c].get(s), gain);
                out[i++] = (byte) value;
                out[i++] = (byte) (value >> 8);
            }
        }
        return out;
    }

    private static short applyGain(short value, float gain) {
        if (gain >= 0.9999f) {
            return value;
        }
        int scaled = Math.round(value * gain);
        return (short) Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, scaled));
    }

    private void stopLinePlayback() {
        SourceDataLine current = line;
        if (current != null) {
            try {
                current.stop();
            } catch (Throwable ignored) {
                // Best effort.
            }
            try {
                current.flush();
            } catch (Throwable ignored) {
                // Best effort.
            }
        }
    }

    private void stopAndCloseLine() {
        SourceDataLine current = line;
        line = null;
        if (current != null) {
            try {
                current.stop();
                current.flush();
            } catch (Throwable ignored) {
                // Best effort.
            }
            try {
                current.close();
            } catch (Throwable ignored) {
                // Best effort.
            }
        }
    }

    private void releaseSource() {
        FFmpegFrameGrabber current = grabber;
        grabber = null;
        sampleRate = 0;
        channels = 0;
        stopGrabber(current);
    }

    private void stopAndRelease() {
        playing = false;
        seekTargetUs = -1L;
        stopAndCloseLine();
        releaseSource();
    }

    private static void stopGrabber(FFmpegFrameGrabber target) {
        if (target == null) {
            return;
        }
        try {
            target.stop();
        } catch (Throwable ignored) {
            // Best effort.
        }
        try {
            target.close();
        } catch (Throwable ignored) {
            // Best effort.
        }
    }
}
