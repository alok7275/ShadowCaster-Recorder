package com.shadowcasterfx.recorder;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Arrays;

/**
 * Minimal MP4 (QuickTime style) muxer for a single Motion-JPEG video track.
 * Frames are written straight into the file while recording; the index (moov) is written when finish() is called.
 * Written in plain Java so the mod needs no outside programs.
 */
final class Mp4Writer {
    private static final long MAC_EPOCH_OFFSET = 2082844800L;

    private final RandomAccessFile file;
    private final int width, height, fps;
    private final long mdatStart;
    private long[] offsets = new long[8192];
    private int[] sizes = new int[8192];
    private int count = 0;
    private boolean finished = false;

    Mp4Writer(Path path, int width, int height, int fps) throws IOException {
        this.width = width;
        this.height = height;
        this.fps = fps;
        this.file = new RandomAccessFile(path.toFile(), "rw");
        file.setLength(0);
        // ftyp
        file.write(box("ftyp", cat(fourCC("qt  "), i32(0), fourCC("qt  "), fourCC("isom"))));
        // mdat header with 64-bit size, patched in finish()
        mdatStart = file.getFilePointer();
        file.writeInt(1);
        file.write(fourCC("mdat"));
        file.writeLong(0L);
    }

    synchronized void addFrame(byte[] jpeg) throws IOException {
        if (finished) return;
        if (count == offsets.length) {
            offsets = Arrays.copyOf(offsets, count * 2);
            sizes = Arrays.copyOf(sizes, count * 2);
        }
        offsets[count] = file.getFilePointer();
        sizes[count] = jpeg.length;
        count++;
        file.write(jpeg);
    }

    int frameCount() {
        return count;
    }

    synchronized void finish() throws IOException {
        if (finished) return;
        finished = true;
        long end = file.getFilePointer();
        file.seek(mdatStart + 8);
        file.writeLong(end - mdatStart);
        file.seek(end);
        file.write(buildMoov());
        file.close();
    }

    // ---------------------------------------------------------------- moov

    private byte[] buildMoov() {
        int mediaTimescale = fps * 100;      // every frame lasts exactly 100 units
        long mediaDuration = (long) count * 100L;
        long movieDuration = (long) count * 1000L / fps;   // movie timescale = 1000
        int now = (int) (System.currentTimeMillis() / 1000L + MAC_EPOCH_OFFSET);

        byte[] mvhd = fullBox("mvhd", 0, 0, cat(
                i32(now), i32(now), i32(1000), i32((int) movieDuration),
                i32(0x00010000), i16(0x0100), new byte[10],
                matrix(), new byte[24], i32(2)));

        byte[] tkhd = fullBox("tkhd", 0, 3, cat(
                i32(now), i32(now), i32(1), i32(0), i32((int) movieDuration),
                new byte[8], i16(0), i16(0), i16(0), i16(0),
                matrix(), i32(width << 16), i32(height << 16)));

        byte[] mdhd = fullBox("mdhd", 0, 0, cat(
                i32(now), i32(now), i32(mediaTimescale), i32((int) mediaDuration),
                i16(0x55C4), i16(0)));

        byte[] hdlr = fullBox("hdlr", 0, 0, cat(
                i32(0), fourCC("vide"), new byte[12],
                "VideoHandler".getBytes(StandardCharsets.US_ASCII), new byte[]{0}));

        byte[] vmhd = fullBox("vmhd", 0, 1, new byte[8]);
        byte[] url = fullBox("url ", 0, 1, new byte[0]);
        byte[] dref = fullBox("dref", 0, 0, cat(i32(1), url));
        byte[] dinf = box("dinf", dref);

        byte[] compressor = new byte[32];
        byte[] name = "Motion JPEG".getBytes(StandardCharsets.US_ASCII);
        compressor[0] = (byte) name.length;
        System.arraycopy(name, 0, compressor, 1, name.length);
        byte[] jpegEntry = box("jpeg", cat(
                new byte[6], i16(1),
                i16(0), i16(0), i32(0), i32(0), i32(512),
                i16(width), i16(height), i32(0x00480000), i32(0x00480000), i32(0),
                i16(1), compressor, i16(24), i16(0xFFFF)));
        byte[] stsd = fullBox("stsd", 0, 0, cat(i32(1), jpegEntry));

        byte[] stts = fullBox("stts", 0, 0, cat(i32(1), i32(count), i32(100)));
        byte[] stsc = fullBox("stsc", 0, 0, cat(i32(1), i32(1), i32(1), i32(1)));

        ByteBuffer szBuf = ByteBuffer.allocate(8 + 4 * count);
        szBuf.putInt(0).putInt(count);
        for (int i = 0; i < count; i++) szBuf.putInt(sizes[i]);
        byte[] stsz = fullBox("stsz", 0, 0, szBuf.array());

        ByteBuffer coBuf = ByteBuffer.allocate(4 + 8 * count);
        coBuf.putInt(count);
        for (int i = 0; i < count; i++) coBuf.putLong(offsets[i]);
        byte[] co64 = fullBox("co64", 0, 0, coBuf.array());

        byte[] stbl = box("stbl", stsd, stts, stsc, stsz, co64);
        byte[] minf = box("minf", vmhd, dinf, stbl);
        byte[] mdia = box("mdia", mdhd, hdlr, minf);
        byte[] trak = box("trak", tkhd, mdia);
        return box("moov", mvhd, trak);
    }

    // ---------------------------------------------------------------- helpers

    private static byte[] matrix() {
        return cat(i32(0x00010000), i32(0), i32(0), i32(0), i32(0x00010000), i32(0), i32(0), i32(0), i32(0x40000000));
    }

    private static byte[] fourCC(String s) {
        return s.getBytes(StandardCharsets.US_ASCII);
    }

    private static byte[] i32(int v) {
        return ByteBuffer.allocate(4).putInt(v).array();
    }

    private static byte[] i16(int v) {
        return ByteBuffer.allocate(2).putShort((short) v).array();
    }

    private static byte[] cat(byte[]... parts) {
        int n = 0;
        for (byte[] p : parts) n += p.length;
        byte[] out = new byte[n];
        int pos = 0;
        for (byte[] p : parts) {
            System.arraycopy(p, 0, out, pos, p.length);
            pos += p.length;
        }
        return out;
    }

    private static byte[] box(String type, byte[]... children) {
        byte[] body = cat(children);
        return cat(i32(8 + body.length), fourCC(type), body);
    }

    private static byte[] fullBox(String type, int version, int flags, byte[]... children) {
        return box(type, cat(new byte[]{(byte) version, (byte) (flags >> 16), (byte) (flags >> 8), (byte) flags}, cat(children)));
    }
}
