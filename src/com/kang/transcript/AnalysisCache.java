package com.kang.transcript;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

/** Analysis cache for one recording, keyed by content SHA-256.
 *
 *  Why: re-running the same hour-long file (trying a different speaker
 *  count, or after an app update that only changed summary/layout)
 *  used to redo decode + VAD + diarization + embeddings + ASR from
 *  scratch. This cache keeps the expensive intermediate results --
 *  VAD ranges, speaker units, per-unit voiceprint embeddings, and the
 *  per-piece ASR text (raw and punctuated) -- but NOT the decoded PCM
 *  (1 h of 16 kHz mono PCM16 is ~115 MB; embeddings are ~1-2 MB).
 *
 *  Reuse rules (see decide()):
 *   - same language + same speaker setting -> rebuild from cache
 *   - speaker count changed -> re-cluster cached embeddings only
 *     (ASR piece boundaries come from units, which do not change,
 *     so cached text is reused verbatim; only speaker labels move)
 *   - language changed / ASR not finished last time -> reuse
 *     VAD/units/embeddings, re-decode and re-run ASR only
 *   - pipeline version mismatch or corrupt file -> full rerun
 *  Summary is always recomputed from the rebuilt lines, so summary
 *  improvements apply on a cache hit without invalidating anything.
 *
 *  PIPELINE_VERSION must be bumped when VAD parameters, diarization,
 *  unit chopping, the embedding model, ASR piece cutting, or
 *  punctuation behaviour change. Pure Java (desktop-testable). */
public class AnalysisCache {
    public static final int PIPELINE_VERSION = 1;
    public static final int MAX_ENTRIES = 5;
    public static final long MAX_TOTAL_BYTES = 64L * 1024 * 1024;
    private static final int MAGIC = 0x48414331; // "HAC1"
    private static final int MAX_COUNT = 200000;
    private static final int MAX_DIM = 4096;
    private static final int MAX_TEXT = 100000;

    public enum Plan { FULL, ASR_ONLY, RECLUSTER, INSTANT }

    public static class Piece {
        public double start, end;
        public String raw = "";   // ASR raw text
        public String clean = ""; // punctuated + Traditional
        public Piece() {}
        public Piece(double s, double e, String r, String c) {
            start = s; end = e; raw = r == null ? "" : r; clean = c == null ? "" : c;
        }
    }

    public String hash = "";
    public int pipeline = PIPELINE_VERSION;
    public int langIdx = -1;  // language the cached ASR text was made with
    public int spkIdx = -1;   // speaker setting unitSpeaker was made with
    public long sourceDurationMs = -1;
    public long totalSamples = 0;
    public List<Long> segStarts = new ArrayList<>();   // VAD ranges (samples)
    public List<Integer> segLens = new ArrayList<>();
    public List<double[]> diarTimes = new ArrayList<>(); // seconds
    public List<double[]> units = new ArrayList<>();     // seconds
    public float[][] embeddings = new float[0][];        // per unit, may hold nulls
    public int[] unitSpeaker = new int[0];
    public List<Piece> pieces = new ArrayList<>();       // empty until ASR done
    public String unitDiag = "";

    public boolean hasAnalysis() {
        return !units.isEmpty() && embeddings.length == units.size()
                && segStarts.size() == segLens.size() && !segStarts.isEmpty();
    }
    public boolean hasText() { return hasAnalysis() && !pieces.isEmpty(); }

    /** What a rerun with these settings still has to do. */
    public static Plan decide(AnalysisCache c, int langIdx, int spkIdx) {
        if (c == null || c.pipeline != PIPELINE_VERSION || !c.hasAnalysis())
            return Plan.FULL;
        if (!c.hasText() || c.langIdx != langIdx) return Plan.ASR_ONLY;
        if (c.spkIdx != spkIdx) return Plan.RECLUSTER;
        return Plan.INSTANT;
    }

    // ---------- hashing ----------
    public interface HashProgress { void onProgress(int pct); }

    /** Streaming SHA-256; never loads the file into memory. sizeHint
     *  <= 0 means unknown (progress stays silent). */
    public static String hashStream(InputStream in, long sizeHint,
                                    HashProgress progress) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] buf = new byte[1 << 16];
        long done = 0; int r, lastPct = -1;
        try (BufferedInputStream bin = new BufferedInputStream(in, 1 << 16)) {
            while ((r = bin.read(buf)) >= 0) {
                if (r == 0) continue;
                md.update(buf, 0, r);
                done += r;
                if (progress != null && sizeHint > 0) {
                    int pct = (int) Math.min(100, done * 100 / sizeHint);
                    if (pct != lastPct) { lastPct = pct; progress.onProgress(pct); }
                }
            }
        }
        StringBuilder sb = new StringBuilder(64);
        for (byte b : md.digest()) sb.append(String.format(Locale.US, "%02x", b));
        return sb.toString();
    }

    // ---------- store ----------
    public static class Store {
        private final File dir;
        public Store(File dir) { this.dir = dir; dir.mkdirs(); }
        private File fileFor(String hash) { return new File(dir, hash + ".cache"); }

        /** Null on missing / corrupt / version mismatch: caller reruns. */
        public synchronized AnalysisCache load(String hash) {
            if (hash == null || hash.isEmpty()) return null;
            File f = fileFor(hash);
            if (!f.exists()) return null;
            try {
                AnalysisCache c = read(f);
                if (c == null || !hash.equals(c.hash)
                        || c.pipeline != PIPELINE_VERSION || !c.hasAnalysis()) {
                    f.delete();
                    return null;
                }
                f.setLastModified(System.currentTimeMillis()); // LRU touch
                return c;
            } catch (Exception e) {
                try { f.delete(); } catch (Exception ignored) {}
                return null;
            }
        }

        public synchronized void save(AnalysisCache c) {
            if (c == null || c.hash == null || c.hash.isEmpty()) return;
            try {
                File tmp = new File(dir, c.hash + ".tmp");
                write(c, tmp);
                File dst = fileFor(c.hash);
                if (!tmp.renameTo(dst)) {
                    try (InputStream in = new FileInputStream(tmp);
                         OutputStream out = new FileOutputStream(dst)) {
                        byte[] buf = new byte[8192]; int n;
                        while ((n = in.read(buf)) >= 0) out.write(buf, 0, n);
                    }
                    tmp.delete();
                }
                dst.setLastModified(System.currentTimeMillis());
                prune(c.hash);
            } catch (Exception ignored) {
                // Cache is an optimisation; failing to write it must
                // never fail the transcription itself.
            }
        }

        public synchronized void delete(String hash) {
            if (hash == null || hash.isEmpty()) return;
            try { fileFor(hash).delete(); } catch (Exception ignored) {}
            try { new File(dir, hash + ".tmp").delete(); } catch (Exception ignored) {}
        }

        /** Keep the newest MAX_ENTRIES and at most MAX_TOTAL_BYTES.
         *  keepHash (the entry just written/used) is never pruned. */
        synchronized void prune(String keepHash) {
            File[] fs = dir.listFiles((d, n) -> n.endsWith(".cache"));
            if (fs == null) return;
            Arrays.sort(fs, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
            long total = 0;
            for (int i = 0; i < fs.length; i++) {
                total += fs[i].length();
                boolean isKeep = fs[i].getName().equals(keepHash + ".cache");
                if (!isKeep && (i >= MAX_ENTRIES || total > MAX_TOTAL_BYTES))
                    fs[i].delete();
            }
            // orphan temp files from a killed write
            File[] tmps = dir.listFiles((d, n) -> n.endsWith(".tmp"));
            if (tmps != null) for (File t : tmps)
                if (System.currentTimeMillis() - t.lastModified() > 3600000L) t.delete();
        }
    }

    // ---------- binary format ----------
    private static void write(AnalysisCache c, File f) throws IOException {
        FileOutputStream fos = new FileOutputStream(f);
        try (DataOutputStream out = new DataOutputStream(
                new BufferedOutputStream(fos, 1 << 16))) {
            out.writeInt(MAGIC);
            out.writeInt(c.pipeline);
            writeStr(out, c.hash);
            out.writeInt(c.langIdx);
            out.writeInt(c.spkIdx);
            out.writeLong(c.sourceDurationMs);
            out.writeLong(c.totalSamples);
            out.writeInt(c.segStarts.size());
            for (int i = 0; i < c.segStarts.size(); i++) {
                out.writeLong(c.segStarts.get(i));
                out.writeInt(c.segLens.get(i));
            }
            writeRanges(out, c.diarTimes);
            writeRanges(out, c.units);
            out.writeInt(c.embeddings.length);
            for (float[] e : c.embeddings) {
                if (e == null) { out.writeInt(0); continue; }
                out.writeInt(e.length);
                for (float v : e) out.writeFloat(v);
            }
            out.writeInt(c.unitSpeaker.length);
            for (int s : c.unitSpeaker) out.writeInt(s);
            out.writeInt(c.pieces.size());
            for (Piece p : c.pieces) {
                out.writeDouble(p.start);
                out.writeDouble(p.end);
                writeStr(out, p.raw);
                writeStr(out, p.clean);
            }
            writeStr(out, c.unitDiag);
            out.flush();
            fos.getFD().sync();
        }
    }

    private static AnalysisCache read(File f) throws IOException {
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(
                new FileInputStream(f), 1 << 16))) {
            if (in.readInt() != MAGIC) return null;
            AnalysisCache c = new AnalysisCache();
            c.pipeline = in.readInt();
            c.hash = readStr(in);
            c.langIdx = in.readInt();
            c.spkIdx = in.readInt();
            c.sourceDurationMs = in.readLong();
            c.totalSamples = in.readLong();
            int nSeg = count(in);
            for (int i = 0; i < nSeg; i++) {
                c.segStarts.add(in.readLong());
                c.segLens.add(in.readInt());
            }
            c.diarTimes = readRanges(in);
            c.units = readRanges(in);
            int nEmb = count(in);
            c.embeddings = new float[nEmb][];
            for (int i = 0; i < nEmb; i++) {
                int dim = in.readInt();
                if (dim < 0 || dim > MAX_DIM) throw new IOException("bad dim");
                if (dim == 0) continue;
                float[] e = new float[dim];
                for (int j = 0; j < dim; j++) e[j] = in.readFloat();
                c.embeddings[i] = e;
            }
            int nSpk = count(in);
            c.unitSpeaker = new int[nSpk];
            for (int i = 0; i < nSpk; i++) c.unitSpeaker[i] = in.readInt();
            int nPieces = count(in);
            for (int i = 0; i < nPieces; i++) {
                Piece p = new Piece();
                p.start = in.readDouble();
                p.end = in.readDouble();
                p.raw = readStr(in);
                p.clean = readStr(in);
                c.pieces.add(p);
            }
            c.unitDiag = readStr(in);
            return c;
        }
    }

    private static int count(DataInputStream in) throws IOException {
        int n = in.readInt();
        if (n < 0 || n > MAX_COUNT) throw new IOException("bad count");
        return n;
    }
    private static void writeRanges(DataOutputStream out, List<double[]> rs)
            throws IOException {
        out.writeInt(rs.size());
        for (double[] r : rs) { out.writeDouble(r[0]); out.writeDouble(r[1]); }
    }
    private static List<double[]> readRanges(DataInputStream in) throws IOException {
        int n = count(in);
        List<double[]> out = new ArrayList<>(n);
        for (int i = 0; i < n; i++) out.add(new double[]{in.readDouble(), in.readDouble()});
        return out;
    }
    private static void writeStr(DataOutputStream out, String s) throws IOException {
        byte[] b = (s == null ? "" : s).getBytes(StandardCharsets.UTF_8);
        out.writeInt(b.length);
        out.write(b);
    }
    private static String readStr(DataInputStream in) throws IOException {
        int n = in.readInt();
        if (n < 0 || n > MAX_TEXT * 4) throw new IOException("bad str");
        byte[] b = new byte[n];
        in.readFully(b);
        return new String(b, StandardCharsets.UTF_8);
    }
}
