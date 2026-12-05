package com.shadowcasterfx.recorder;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gl.Framebuffer;
import net.minecraft.client.toast.SystemToast;
import net.minecraft.text.Text;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL30;
import org.lwjgl.stb.STBIWriteCallback;
import org.lwjgl.stb.STBImageWrite;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;

/**
 * Records the game picture (title screen, menus and the game itself) into an MP4 file.
 * Each frame is read from the main framebuffer, compressed to JPEG with the STB library that Minecraft already
 * ships, and written into the file by a background thread. No extra programs are needed.
 * Video only (no sound).
 */
public final class Recorder {
    public static final Recorder I = new Recorder();

    public enum State { IDLE, RECORDING, PAUSED }

    private static final class Job {
        final Future<byte[]> frame;
        final int repeat;

        Job(Future<byte[]> frame, int repeat) {
            this.frame = frame;
            this.repeat = repeat;
        }
    }

    private static final Job POISON = new Job(null, 0);
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss");

    private volatile State state = State.IDLE;
    private volatile boolean writeFailed = false;
    private volatile boolean resized = false;

    private ExecutorService encoders;
    private LinkedBlockingQueue<Job> jobs;
    private BlockingQueue<ByteBuffer> pool;
    private Thread writer;
    private Mp4Writer mp4;
    private ByteBuffer readBuf;
    private Path outFile;

    private int srcW, srcH, outW, outH, scale, fps, quality;
    private long startNanos, pausedNanos, pauseStart, queuedFrames, dropped;

    private Recorder() {
    }

    public State state() {
        return state;
    }

    // ------------------------------------------------------------------ controls

    public synchronized void start(MinecraftClient client) {
        if (state != State.IDLE) return;
        RecorderConfig cfg = RecorderConfig.get();
        Framebuffer fb = client.getFramebuffer();
        srcW = fb.textureWidth;
        srcH = fb.textureHeight;
        scale = cfg.scaleDown;
        fps = cfg.fps;
        quality = cfg.jpegQuality;
        outW = (srcW / scale) & ~1;
        outH = (srcH / scale) & ~1;
        if (outW < 2 || outH < 2) {
            toast(client, "Recorder", "Window is too small to record.");
            return;
        }
        try {
            Path dir = cfg.resolvedFolder();
            Files.createDirectories(dir);
            outFile = dir.resolve("rec_" + STAMP.format(LocalDateTime.now()) + ".mp4");
            mp4 = new Mp4Writer(outFile, outW, outH, fps);
        } catch (IOException e) {
            toast(client, "Recorder", "Could not create the video file: " + e.getMessage());
            return;
        }
        int threads = cfg.threads > 0 ? cfg.threads : Math.max(1, Math.min(3, Runtime.getRuntime().availableProcessors() - 1));
        readBuf = ByteBuffer.allocateDirect(srcW * srcH * 4).order(ByteOrder.nativeOrder());
        pool = new ArrayBlockingQueue<>(cfg.bufferFrames);
        for (int i = 0; i < cfg.bufferFrames; i++) {
            pool.add(ByteBuffer.allocateDirect(outW * outH * 4).order(ByteOrder.nativeOrder()));
        }
        jobs = new LinkedBlockingQueue<>();
        encoders = Executors.newFixedThreadPool(threads, r -> {
            Thread t = new Thread(r, "ShadowCast-Encoder");
            t.setDaemon(true);
            return t;
        });
        writeFailed = false;
        resized = false;
        queuedFrames = 0;
        dropped = 0;
        pausedNanos = 0;
        writer = new Thread(this::writerLoop, "ShadowCast-Writer");
        writer.setDaemon(true);
        writer.start();
        startNanos = System.nanoTime();
        state = State.RECORDING;
    }

    public synchronized void togglePause() {
        if (state == State.RECORDING) {
            pauseStart = System.nanoTime();
            state = State.PAUSED;
        } else if (state == State.PAUSED) {
            pausedNanos += System.nanoTime() - pauseStart;
            state = State.RECORDING;
        }
    }

    public synchronized void stop(MinecraftClient client, boolean notify) {
        if (state == State.IDLE) return;
        state = State.IDLE;
        try {
            jobs.add(POISON);
            writer.join();
        } catch (InterruptedException ignored) {
        }
        encoders.shutdown();
        String message;
        try {
            mp4.finish();
            message = outFile.getFileName().toString() + (dropped > 0 ? " (" + dropped + " frames skipped)" : "");
        } catch (IOException e) {
            message = "Save failed: " + e.getMessage();
        }
        mp4 = null;
        readBuf = null;
        pool = null;
        if (notify && client != null) toast(client, "Recording saved", message);
    }

    /** Called every client tick: handles errors and window resizes. */
    public void tick(MinecraftClient client) {
        if (state != State.IDLE && (writeFailed || resized)) {
            String why = writeFailed ? "Recording stopped: could not write the file (disk full?)."
                    : "Recording stopped: the window size changed.";
            stop(client, false);
            toast(client, "Recorder", why);
        }
    }

    // ------------------------------------------------------------------ frame capture (render thread)

    public void onFrame(MinecraftClient client) {
        if (state != State.RECORDING) return;
        long elapsed = System.nanoTime() - startNanos - pausedNanos;
        long should = elapsed * fps / 1_000_000_000L + 1;
        long missing = should - queuedFrames;
        if (missing <= 0) return;

        Framebuffer fb = client.getFramebuffer();
        if (fb.textureWidth != srcW || fb.textureHeight != srcH) {
            resized = true;
            return;
        }
        ByteBuffer dst = pool.poll();
        if (dst == null) {   // encoder is behind: skip this frame, the next one will be repeated to keep real time
            dropped++;
            return;
        }

        int prev = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
        GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, fb.fbo);
        GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, 1);
        readBuf.clear();
        GL11.glReadPixels(0, 0, srcW, srcH, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, readBuf);
        GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, 4);
        GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, prev);

        copyFlipped(dst);

        final int w = outW, h = outH, q = quality;
        final ByteBuffer buffer = dst;
        final BlockingQueue<ByteBuffer> returnTo = pool;
        Future<byte[]> future = encoders.submit(() -> {
            try {
                return encodeJpeg(buffer, w, h, q);
            } finally {
                buffer.clear();
                returnTo.offer(buffer);
            }
        });
        int repeat = (int) Math.min(missing, 8);
        jobs.add(new Job(future, repeat));
        queuedFrames += repeat;
    }

    /** OpenGL gives the picture upside down; copy it into dst the right way up (and smaller if scaleDown > 1). */
    private void copyFlipped(ByteBuffer dst) {
        if (scale == 1 && outW == srcW && outH == srcH) {
            int rowBytes = srcW * 4;
            for (int oy = 0; oy < outH; oy++) {
                int srcRow = srcH - 1 - oy;
                ByteBuffer row = readBuf.duplicate();
                row.limit((srcRow + 1) * rowBytes).position(srcRow * rowBytes);
                dst.position(oy * rowBytes);
                dst.put(row);
            }
            dst.clear();
        } else {
            IntBuffer s = readBuf.asIntBuffer();
            IntBuffer d = dst.asIntBuffer();
            for (int oy = 0; oy < outH; oy++) {
                int rowStart = (srcH - 1 - oy * scale) * srcW;
                int outRow = oy * outW;
                for (int ox = 0; ox < outW; ox++) {
                    d.put(outRow + ox, s.get(rowStart + ox * scale));
                }
            }
        }
    }

    private static byte[] encodeJpeg(ByteBuffer rgba, int w, int h, int quality) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(w * h / 4);
        STBIWriteCallback callback = STBIWriteCallback.create((context, data, size) -> {
            ByteBuffer chunk = STBIWriteCallback.getData(data, size);
            byte[] tmp = new byte[size];
            chunk.get(tmp);
            out.write(tmp, 0, size);
        });
        try {
            STBImageWrite.stbi_write_jpg_to_func(callback, 0L, w, h, 4, rgba, quality);
        } finally {
            callback.free();
        }
        if (out.size() == 0) {
            throw new IOException("JPEG encoding failed");
        }
        return out.toByteArray();
    }

    // ------------------------------------------------------------------ writer thread

    private void writerLoop() {
        while (true) {
            Job job;
            try {
                job = jobs.take();
            } catch (InterruptedException e) {
                return;
            }
            if (job == POISON) return;
            try {
                byte[] bytes = job.frame.get();
                for (int i = 0; i < job.repeat; i++) mp4.addFrame(bytes);
            } catch (Exception e) {
                writeFailed = true;
            }
        }
    }

    // ------------------------------------------------------------------ messages

    static void toast(MinecraftClient client, String title, String message) {
        client.execute(() -> SystemToast.add(client.getToastManager(), SystemToast.Type.PERIODIC_NOTIFICATION,
                Text.literal(title), Text.literal(message)));
    }
}
