package com.kang.transcript;

import android.content.Context;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.net.Uri;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Decode any Android-supported audio file to 16 kHz mono float PCM. */
public class AudioDecoder {
    public interface Progress { void onProgress(int percent); }
    public interface Sink { void add(float v); }

    /**
     * Block-based sample buffer. The old version preallocated from the
     * (unreliable) duration metadata and doubled with Arrays.copyOf,
     * so decoding an 18-min file transiently held ~4x the final array
     * (prealloc + doubled copy + finish copy) and could OOM the
     * 512 MB large heap with a single ~526 MiB allocation. Blocks of
     * 4 MB are appended without copying; finish() makes one exact-size
     * array (peak ~2x final, then blocks are freed).
     */
    public static class FloatBuf implements Sink {
        private static final int BLOCK = 1 << 20; // 1M floats = 4 MB
        private final java.util.ArrayList<float[]> blocks = new java.util.ArrayList<>();
        private float[] cur = new float[BLOCK];
        private int curN = 0;
        int n = 0;
        FloatBuf() {}
        FloatBuf(long capHint) { /* duration metadata is unreliable; ignore */ }
        public void add(float v) {
            if (curN == BLOCK) { blocks.add(cur); cur = new float[BLOCK]; curN = 0; }
            cur[curN++] = v; n++;
        }
        float[] finish() {
            float[] out = new float[n];
            int off = 0;
            for (float[] b : blocks) { System.arraycopy(b, 0, out, off, BLOCK); off += BLOCK; }
            System.arraycopy(cur, 0, out, off, curN);
            blocks.clear(); cur = null;
            return out;
        }
    }

    /** Streaming linear resampler to 16k. */
    static class Resampler {
        final double ratio; double pos = 0; float prev = 0; boolean first = true;
        final Sink out;
        Resampler(int srcRate, Sink out) {
            if (srcRate <= 0) throw new IllegalArgumentException("bad sample rate " + srcRate);
            ratio = (double) srcRate / 16000.0; this.out = out;
        }
        void feed(float[] samples, int count) {
            for (int i = 0; i < count; i++) {
                float cur = samples[i];
                if (first) { out.add(cur); prev = cur; first = false; pos = ratio; continue; }
                while (pos <= 1.0) {
                    out.add((float) (prev + (cur - prev) * pos));
                    pos += ratio;
                }
                pos -= 1.0;
                prev = cur;
            }
        }
    }

    public static float[] decode(Context ctx, Uri uri, Progress prog) throws Exception {
        FloatBuf out = new FloatBuf();
        decodeTo(ctx, uri, prog, out);
        return out.finish();
    }

    /** Decode straight to a PCM temp file; returns sample count.
     *  No whole-recording array is ever allocated. */
    public static long decodeToPcmFile(Context ctx, Uri uri, java.io.File dst, Progress prog) throws Exception {
        PcmFile.Writer w = new PcmFile.Writer(dst);
        try { decodeTo(ctx, uri, prog, w); } finally { w.close(); }
        if (w.count == 0) throw new IOException("解碼後沒有聲音資料");
        return w.count;
    }

    private static void decodeTo(Context ctx, Uri uri, Progress prog, Sink sink) throws Exception {
        // Try WAV fast path; it returns false if not WAV, before writing.
        boolean wav = false;
        final long[] written = {0};
        Sink counting = v -> { written[0]++; sink.add(v); };
        try { wav = decodeWav(ctx, uri, prog, counting); }
        catch (Exception e) { if (written[0] > 0) throw e; }
        if (!wav) decodeMediaCodec(ctx, uri, prog, sink);
    }

    private static boolean decodeWav(Context ctx, Uri uri, Progress prog, Sink sink) throws Exception {
        InputStream in = ctx.getContentResolver().openInputStream(uri);
        if (in == null) return false;
        BufferedInputStream bin = new BufferedInputStream(in, 1 << 16);
        byte[] head = new byte[12];
        if (readFully(bin, head) < 12 || head[0] != 'R' || head[1] != 'I') { bin.close(); return false; }
        int channels = 1, rate = 16000, bits = 16, fmt = 1;
        byte[] chunkHead = new byte[8];
        while (readFully(bin, chunkHead) == 8) {
            String id = new String(chunkHead, 0, 4, "US-ASCII");
            long size = u32le(chunkHead, 4);
            if (id.equals("fmt ")) {
                byte[] f = new byte[(int) Math.min(size, 40)];
                readFully(bin, f);
                fmt = u16le(f, 0); channels = u16le(f, 2); rate = (int) u32le(f, 4); bits = u16le(f, 14);
                skipFully(bin, size - f.length + (size % 2));
            } else if (id.equals("data")) {
                if (channels < 1 || channels > 8 || rate < 4000 || rate > 192000
                        || (bits != 8 && bits != 16 && bits != 24 && bits != 32)) {
                    bin.close(); return false; // let MediaCodec try
                }
                int frameBytes = channels * bits / 8;
                Resampler rs = new Resampler(rate, sink);
                byte[] buf = new byte[1 << 16];
                long total = size, done = 0;
                float[] mono = new float[buf.length / Math.max(1, frameBytes) + 1];
                int leftover = 0, lastPct = -1;
                while (done < total) {
                    int r = bin.read(buf, leftover, (int) Math.min(buf.length - leftover, total - done));
                    if (r <= 0) break;
                    done += r;
                    int avail = leftover + r;
                    int frames = avail / frameBytes;
                    for (int i = 0; i < frames; i++) {
                        double sum = 0;
                        for (int ch = 0; ch < channels; ch++) {
                            int off = i * frameBytes + ch * bits / 8;
                            if (fmt == 3 && bits == 32) sum += ByteBuffer.wrap(buf, off, 4).order(ByteOrder.LITTLE_ENDIAN).getFloat();
                            else if (bits == 16) sum += ((short) ((buf[off] & 0xff) | (buf[off + 1] << 8))) / 32768.0;
                            else if (bits == 8) sum += ((buf[off] & 0xff) - 128) / 128.0;
                            else if (bits == 24) sum += (((buf[off] & 0xff) | ((buf[off + 1] & 0xff) << 8) | (buf[off + 2] << 16)) << 8 >> 8) / 8388608.0;
                            else if (bits == 32) sum += ((buf[off] & 0xff) | ((buf[off + 1] & 0xff) << 8) | ((buf[off + 2] & 0xff) << 16) | (buf[off + 3] << 24)) / 2147483648.0;
                        }
                        mono[i] = (float) (sum / channels);
                    }
                    rs.feed(mono, frames);
                    leftover = avail - frames * frameBytes;
                    if (leftover > 0) System.arraycopy(buf, frames * frameBytes, buf, 0, leftover);
                    if (prog != null && total > 0) {
                        int pct = (int) (done * 100 / total);
                        if (pct != lastPct) { lastPct = pct; prog.onProgress(pct); }
                    }
                }
                bin.close();
                return true;
            } else {
                skipFully(bin, size + (size % 2));
            }
        }
        bin.close();
        return false;
    }

    private static void decodeMediaCodec(Context ctx, Uri uri, Progress prog, Sink sink) throws Exception {
        MediaExtractor ex = new MediaExtractor();
        android.os.ParcelFileDescriptor pfd = ctx.getContentResolver().openFileDescriptor(uri, "r");
        if (pfd == null) throw new IOException("無法開啟檔案");
        ex.setDataSource(pfd.getFileDescriptor());
        int track = -1; MediaFormat format = null;
        for (int i = 0; i < ex.getTrackCount(); i++) {
            MediaFormat f = ex.getTrackFormat(i);
            String mime = f.getString(MediaFormat.KEY_MIME);
            if (mime != null && mime.startsWith("audio/")) { track = i; format = f; break; }
        }
        if (track < 0) { ex.release(); pfd.close(); throw new IOException("找不到音訊軌（支援 mp3/m4a/aac/wav/flac/ogg/opus 等）"); }
        ex.selectTrack(track);
        long durationUs = format.containsKey(MediaFormat.KEY_DURATION) ? format.getLong(MediaFormat.KEY_DURATION) : 0;
        String mime = format.getString(MediaFormat.KEY_MIME);
        MediaCodec codec = MediaCodec.createDecoderByType(mime);
        final long[] decodedCount = {0};
        Sink counting = v -> { decodedCount[0]++; sink.add(v); };
        try {
            codec.configure(format, null, null, 0);
            codec.start();
            Resampler rs = null;
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            boolean inputDone = false, outputDone = false, eosPending = false;
            int channels = 1, rate = 16000, bytesPerSample = 2;
            int lastPct = -1, emptySamples = 0;
            long lastActivity = System.currentTimeMillis();
            while (!outputDone) {
                if (!inputDone) {
                    int inIdx = codec.dequeueInputBuffer(10000);
                    if (inIdx >= 0 && eosPending) {
                        codec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                        inputDone = true; eosPending = false;
                        lastActivity = System.currentTimeMillis();
                    } else if (inIdx >= 0) {
                        ByteBuffer ib = codec.getInputBuffer(inIdx);
                        int size = ex.readSampleData(ib, 0);
                        if (size < 0) {
                            codec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inputDone = true;
                            lastActivity = System.currentTimeMillis();
                        } else if (size == 0) {
                            // Never queue empty non-EOS buffers; skip and guard
                            // against an extractor that stops advancing.
                            codec.queueInputBuffer(inIdx, 0, 0, ex.getSampleTime(), 0);
                            if (!ex.advance() || ++emptySamples > 100) eosPending = true;
                        } else {
                            emptySamples = 0;
                            codec.queueInputBuffer(inIdx, 0, size, ex.getSampleTime(), 0);
                            ex.advance();
                            lastActivity = System.currentTimeMillis();
                        }
                    }
                }
                int outIdx = codec.dequeueOutputBuffer(info, 10000);
                if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    MediaFormat of = codec.getOutputFormat();
                    channels = Math.max(1, of.getInteger(MediaFormat.KEY_CHANNEL_COUNT));
                    rate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                    if (rate <= 0) rate = 16000;
                    int enc = of.containsKey(MediaFormat.KEY_PCM_ENCODING)
                            ? of.getInteger(MediaFormat.KEY_PCM_ENCODING)
                            : android.media.AudioFormat.ENCODING_PCM_16BIT;
                    bytesPerSample = enc == android.media.AudioFormat.ENCODING_PCM_FLOAT ? 4 : 2;
                    rs = new Resampler(rate, counting);
                    lastActivity = System.currentTimeMillis();
                } else if (outIdx >= 0) {
                    if (rs == null) rs = new Resampler(rate, counting);
                    ByteBuffer ob = codec.getOutputBuffer(outIdx);
                    ob.position(info.offset); ob.limit(info.offset + info.size);
                    int frames = info.size / (bytesPerSample * channels);
                    float[] mono = new float[Math.max(1, frames)];
                    for (int i = 0; i < frames; i++) {
                        double sum = 0;
                        for (int ch = 0; ch < channels; ch++) {
                            sum += bytesPerSample == 4 ? ob.getFloat() : ob.getShort() / 32768.0;
                        }
                        mono[i] = (float) (sum / channels);
                    }
                    rs.feed(mono, frames);
                    if (prog != null && durationUs > 0) {
                        // Some m4a files carry odd timestamps; decoded-sample
                        // count is the ground truth for how far we really are.
                        long byPts = info.presentationTimeUs * 100 / durationUs;
                        long bySamples = decodedCount[0] * 100L / Math.max(1, durationUs * 16 / 1000);
                        int pct = (int) Math.min(100, Math.max(byPts, bySamples));
                        if (pct != lastPct) { lastPct = pct; prog.onProgress(pct); }
                    }
                    codec.releaseOutputBuffer(outIdx, false);
                    lastActivity = System.currentTimeMillis();
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) outputDone = true;
                }
                // Stall guard: some decoders stop producing output (or never
                // flag EOS, e.g. when header duration overstates the real
                // length) and the old loop waited forever at the last %.
                long idleMs = System.currentTimeMillis() - lastActivity;
                if (inputDone && idleMs > 8000) {
                    if (decodedCount[0] > 0) break; // decoded audio is usable as-is
                    throw new IOException("讀取音訊失敗：解碼器沒有輸出，換 mp3/m4a/wav 再試");
                }
                if (!inputDone && idleMs > 20000) {
                    throw new IOException("讀取音訊卡住了"
                            + (lastPct >= 0 ? "（停在 " + lastPct + "%）" : "")
                            + "，可能是檔案格式不支援，換 mp3/m4a/wav 再試");
                }
            }
        } finally {
            try { codec.stop(); } catch (Exception ignored) {}
            codec.release(); ex.release(); pfd.close();
        }
        if (decodedCount[0] == 0) throw new IOException("解碼後沒有聲音資料");
    }

    private static int readFully(InputStream in, byte[] b) throws IOException {
        int n = 0;
        while (n < b.length) { int r = in.read(b, n, b.length - n); if (r < 0) break; n += r; }
        return n;
    }
    private static void skipFully(InputStream in, long n) throws IOException {
        while (n > 0) { long s = in.skip(n); if (s <= 0) { if (in.read() < 0) break; s = 1; } n -= s; }
    }
    private static int u16le(byte[] b, int o) { return (b[o] & 0xff) | ((b[o + 1] & 0xff) << 8); }
    private static long u32le(byte[] b, int o) {
        return (b[o] & 0xffL) | ((b[o + 1] & 0xffL) << 8) | ((b[o + 2] & 0xffL) << 16) | ((b[o + 3] & 0xffL) << 24);
    }
}
