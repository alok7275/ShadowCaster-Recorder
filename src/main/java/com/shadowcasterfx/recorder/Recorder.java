package com.shadowcasterfx.recorder;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gl.Framebuffer;
import net.minecraft.client.toast.SystemToast;
import net.minecraft.text.Text;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL21;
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
 * Records the game picture (title screen, menus and the game itself) into an MP4 file. Video only (no sound).
 *
 * To keep the game smooth the picture is read back asynchronously (two pixel buffers, so the graphics card is never
 * waited for), copied quickly, and everything heavy (resizing and JPEG compression with the STB library that
 * Minecraft already ships) runs in low-priority background threads.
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
    private static final int MAX_REPEAT = 30;

    private volatile State state = State.IDLE;
    private volatile boolean writeFailed = false;
    private volatile boolean resized = false;

    private ExecutorService encoders;
    private LinkedBlockingQueue<Job> jobs;
    private BlockingQueue<ByteBuffer> rawPool;
    private Thread writer;
    private Mp4Writer mp4;
    private Path outFile;

    private final int[] pbos = new int[2];
    private boolean pbosCreated = false;
    private int nextPbo = 0, pendingPbo = -1, pendingRepeat = 0;
    private int owed = 0;

    private int srcW, srcH, outW, outH, fps, quality;
    private int[] xMap;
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
        fps = cfg.fps;
        quality = cfg.jpegQuality;

        outH = (cfg.height <= 0 || cfg.height >= srcH) ? srcH : cfg.height;
        outH = Math.max(2, outH & ~1);
        outW = Math.max(2, ((int) Math.round(srcW * (double) outH / srcH)) & ~1);
        xMap = new int[outW];
        for (int ox = 0; ox < outW; ox++) {
            xMap[ox] = Math.min(srcW - 1, (int) ((ox + 0.5) * srcW / outW));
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
        int rawBytes = srcW * srcH * 4;
        rawPool = new ArrayBlockingQueue<>(cfg.bufferFrames);
        for (int i = 0; i < cfg.bufferFrames; i++) {
            rawPool.add(ByteBuffer.allocateDirect(rawBytes).order(ByteOrder.nativeOrder()));
        }
        createPbos(rawBytes);

        jobs = new LinkedBlockingQueue<>();
        encoders = Executors.newFixedThreadPool(threads, r -> {
            Thread t = new Thread(r, "ShadowCast-Encoder");
            t.setDaemon(true);
            t.setPriority(Thread.MIN_PRIORITY);
            return t;
        });
        writeFailed = false;
        resized = false;
        queuedFrames = 0;
        dropped = 0;
        pausedNanos = 0;
        nextPbo = 0;
        pendingPbo = -1;
        pendingRepeat = 0;
        owed = 0;
        writer = new Thread(this::writerLoop, "ShadowCast-Writer");
        writer.setDaemon(true);
        writer.setPriority(Thread.MIN_PRIORITY);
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
        deletePbos();
        String message;
        try {
            mp4.finish();
            message = outFile.getFileName().toString() + (dropped > 0 ? " (" + dropped + " frames skipped)" : "");
        } catch (IOException e) {
            message = "Save failed: " + e.getMessage();
        }
        mp4 = null;
        rawPool = null;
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

    // ------------------------------------------------------------------ pixel buffers (render thread)

    private void createPbos(int bytes) {
        int prev = GL11.glGetInteger(GL21.GL_PIXEL_PACK_BUFFER_BINDING);
        for (int i = 0; i < pbos.length; i++) {
            pbos[i] = GL15.glGenBuffers();
            GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, pbos[i]);
            GL15.glBufferData(GL21.GL_PIXEL_PACK_BUFFER, (long) bytes, GL15.GL_STREAM_READ);
        }
        GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, prev);
        pbosCreated = true;
    }

    private void deletePbos() {
        if (!pbosCreated) return;
        try {
            for (int id : pbos) GL15.glDeleteBuffers(id);
        } catch (Throwable ignored) {
        }
        pbosCreated = false;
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

        int prevPack = GL11.glGetInteger(GL21.GL_PIXEL_PACK_BUFFER_BINDING);
        int prevRead = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);

        // 1) take the picture that was requested last time (the graphics card has had a whole frame to finish it)
        if (pendingPbo >= 0) collectPending();

        // 2) ask the graphics card for this frame, without waiting for it
        int issue = nextPbo;
        GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, fb.fbo);
        GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, pbos[issue]);
        GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, 1);
        GL11.glReadPixels(0, 0, srcW, srcH, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, 0L);
        GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, 4);
        pendingPbo = issue;
        pendingRepeat = (int) Math.min(missing, MAX_REPEAT);
        queuedFrames += pendingRepeat;
        nextPbo = 1 - issue;

        GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, prevPack);
        GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, prevRead);
    }

    /** Copies the pending pixel buffer into a raw frame buffer and hands it to the encoder threads. */
    private void collectPending() {
        int idx = pendingPbo;
        int repeat = pendingRepeat;
        pendingPbo = -1;

        ByteBuffer raw = rawPool.poll();
        GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, pbos[idx]);
        ByteBuffer mapped = GL30.glMapBufferRange(GL21.GL_PIXEL_PACK_BUFFER, 0L, (long) (srcW * srcH * 4), GL30.GL_MAP_READ_BIT);
        if (mapped == null || raw == null) {
            // could not take this frame: remember it so the video keeps the right length
            if (mapped != null) GL15.glUnmapBuffer(GL21.GL_PIXEL_PACK_BUFFER);
            if (raw != null) rawPool.offer(raw);
            dropped++;
            owed = Math.min(MAX_REPEAT, owed + repeat);
            return;
        }
        raw.clear();
        raw.put(mapped);
        raw.flip();
        GL15.glUnmapBuffer(GL21.GL_PIXEL_PACK_BUFFER);

        final int totalRepeat = Math.min(MAX_REPEAT, repeat + owed);
        owed = 0;
        final ByteBuffer frame = raw;
        final BlockingQueue<ByteBuffer> returnTo = rawPool;
        final int sw = srcW, sh = srcH, ow = outW, oh = outH, q = quality;
        final int[] map = xMap;
        Future<byte[]> future = encoders.submit(() -> {
            try {
                return encodeFrame(frame, sw, sh, ow, oh, map, q);
            } finally {
                frame.clear();
                returnTo.offer(frame);
            }
        });
        jobs.add(new Job(future, totalRepeat));
    }

    // ------------------------------------------------------------------ work done in background threads

    private static final ThreadLocal<ByteBuffer> OUT_BUFFER = new ThreadLocal<>();

    private static byte[] encodeFrame(ByteBuffer raw, int sw, int sh, int ow, int oh, int[] xMap, int quality) throws IOException {
        ByteBuffer out = OUT_BUFFER.get();
        if (out == null || out.capacity() != ow * oh * 4) {
            out = ByteBuffer.allocateDirect(ow * oh * 4).order(ByteOrder.nativeOrder());
            OUT_BUFFER.set(out);
        }
        out.clear();
        if (ow == sw && oh == sh) {
            int rowBytes = sw * 4;
            for (int oy = 0; oy < oh; oy++) {
                int srcRow = sh - 1 - oy;                     // OpenGL pictures are upside down
                ByteBuffer row = raw.duplicate();
                row.limit((srcRow + 1) * rowBytes).position(srcRow * rowBytes);
                out.position(oy * rowBytes);
                out.put(row);
            }
            out.clear();
        } else {
            IntBuffer s = raw.asIntBuffer();
            IntBuffer d = out.asIntBuffer();
            for (int oy = 0; oy < oh; oy++) {
                int sy = Math.min(sh - 1, (int) ((oy + 0.5) * sh / oh));
                int rowStart = (sh - 1 - sy) * sw;
                int outRow = oy * ow;
                for (int ox = 0; ox < ow; ox++) {
                    d.put(outRow + ox, s.get(rowStart + xMap[ox]));
                }
            }
        }
        return encodeJpeg(out, ow, oh, quality);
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
