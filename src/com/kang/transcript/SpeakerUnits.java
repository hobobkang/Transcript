package com.kang.transcript;

import java.util.*;

/** Fine-grained speaker units.
 *
 *  Why: the old pipeline took ONE embedding per diarization segment
 *  (audio capped at the first 20 s) and assigned each whole VAD/ASR
 *  segment (up to 25 s) to its majority-overlap speaker, then merged
 *  consecutive same-speaker lines without limit. In a meeting that
 *  erases everyone except the dominant voice: Kang's 71-minute
 *  recording came out as one 10-minute first paragraph and speaker 2
 *  totalling 1 second. A long diarization segment that actually
 *  contains several people also yields one averaged, mixture
 *  embedding, so all such segments look alike and cluster together.
 *
 *  Fix: chop diarization segments into units of at most MAX_UNIT_SEC
 *  (a short tail is folded into the previous piece so embeddings are
 *  not taken from unstable fragments), embed and cluster per unit,
 *  then cut ASR pieces at unit boundaries so a speaker change inside
 *  a VAD segment becomes a real turn change in the transcript. */
public class SpeakerUnits {
    public static final double MAX_UNIT_SEC = 6.0;
    public static final double MIN_TAIL_SEC = 1.5;
    public static final double MAX_ASR_SEC = 20.0;
    public static final double MIN_ASR_SEC = 0.4;

    /** Chop {start,end} segments into units of at most maxSec. */
    public static List<double[]> chop(List<double[]> segs, double maxSec) {
        List<double[]> out = new ArrayList<>();
        for (double[] s : segs) {
            double st = s[0], en = s[1];
            if (en <= st) continue;
            double t = st;
            int firstOfSeg = out.size();
            while (en - t > maxSec) {
                out.add(new double[]{t, t + maxSec});
                t += maxSec;
            }
            if (en - t >= MIN_TAIL_SEC || out.size() == firstOfSeg) {
                out.add(new double[]{t, en});
            } else {
                // short tail: extend previous piece of this segment
                out.get(out.size() - 1)[1] = en;
            }
        }
        Collections.sort(out, (a, b) -> Double.compare(a[0], b[0]));
        return out;
    }

    /** ASR pieces for one VAD segment [start,end]: cut at unit
     *  boundaries, label each piece with its unit's speaker, merge
     *  adjacent same-speaker pieces, cap piece length, fold pieces
     *  shorter than MIN_ASR_SEC into the previous piece.
     *  Returns list of {start,end,speaker}. If there are no units
     *  overlapping, returns the whole segment as speaker 0. */
    public static List<double[]> asrPieces(double start, double end,
                                           List<double[]> units, int[] unitSpeaker) {
        List<double[]> pieces = new ArrayList<>();
        // collect cut points inside (start,end)
        TreeSet<Double> cuts = new TreeSet<>();
        cuts.add(start); cuts.add(end);
        for (double[] u : units) {
            if (u[1] <= start || u[0] >= end) continue;
            if (u[0] > start && u[0] < end) cuts.add(u[0]);
            if (u[1] > start && u[1] < end) cuts.add(u[1]);
        }
        List<Double> pts = new ArrayList<>(cuts);
        for (int i = 0; i + 1 < pts.size(); i++) {
            double a = pts.get(i), b = pts.get(i + 1);
            if (b - a < 0.05) continue;
            int spk = speakerAt(units, unitSpeaker, (a + b) / 2.0);
            // cap ASR piece length
            double t = a;
            while (b - t > MAX_ASR_SEC) {
                addPiece(pieces, t, t + MAX_ASR_SEC, spk);
                t += MAX_ASR_SEC;
            }
            addPiece(pieces, t, b, spk);
        }
        if (pieces.isEmpty()) pieces.add(new double[]{start, end, 0});
        // fold tiny pieces into previous (keep previous speaker)
        List<double[]> out = new ArrayList<>();
        for (double[] p : pieces) {
            if (!out.isEmpty() && p[1] - p[0] < MIN_ASR_SEC) {
                out.get(out.size() - 1)[1] = p[1];
            } else if (!out.isEmpty()
                    && out.get(out.size() - 1)[2] == p[2]
                    && p[0] - out.get(out.size() - 1)[1] < 0.05) {
                out.get(out.size() - 1)[1] = p[1];
            } else {
                out.add(p);
            }
        }
        return out;
    }

    private static void addPiece(List<double[]> pieces, double a, double b, int spk) {
        if (!pieces.isEmpty()) {
            double[] last = pieces.get(pieces.size() - 1);
            if ((int) last[2] == spk && a - last[1] < 0.05 && b - last[0] <= MAX_ASR_SEC) {
                last[1] = b;
                return;
            }
        }
        pieces.add(new double[]{a, b, spk});
    }

    static int speakerAt(List<double[]> units, int[] unitSpeaker, double t) {
        int best = 0; double bd = Double.MAX_VALUE;
        for (int i = 0; i < units.size(); i++) {
            double[] u = units.get(i);
            if (t >= u[0] && t < u[1]) return unitSpeaker[i];
            double d = t < u[0] ? u[0] - t : t - u[1];
            if (d < bd) { bd = d; best = unitSpeaker[i]; }
        }
        return best;
    }
}
