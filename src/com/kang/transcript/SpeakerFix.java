package com.kang.transcript;

import java.util.*;

/** Post-clustering speaker ID cleanup (auxiliary insurance only).
 *
 *  Threshold history: sherpa's internal FastClustering threshold and
 *  this app's own average-linkage cosine-distance threshold are NOT
 *  the same scale. Transplanting 0.9 into clusterEmbeddings merged
 *  everyone into 1 speaker (Kang's 2-3 person recording, 2026-12-15).
 *  Desktop quantification with the app's exact models on
 *  0-four-speakers-zh.wav (per-segment CAM++ embeddings): same-speaker
 *  distances ~0.17-0.36, different-speaker ~0.49-0.96; average linkage
 *  at 0.9 merges even that file to 1, while 0.4-0.6 gives exactly 4
 *  (merge gap 0.34 -> 0.61). Hence threshold 0.45 in MainActivity (0.5 already\n *  over-merges under far-field degradation; see clusterEmbeddings).
 *
 *  This class only (a) remaps sparse cluster IDs to contiguous
 *  0..n-1 by first appearance, so the UI never shows "說話者 30" for
 *  the 7th distinct voice, and (b) folds truly tiny clusters
 *  (<1.5% of speech and <3s total, typically coughs/noise/short
 *  fragments with unstable embeddings) into the temporally nearest
 *  larger cluster. The old (c) auto cap at 6 is no longer used by
 *  the caller: forcing merges down to 6 absorbed everyone into one
 *  giant cluster on Kang's meeting (see clusterEmbeddings). */
public class SpeakerFix {
    /** Concise clustering diagnostic for the completion status line,
     *  so a screenshot shows segment/embedding/cluster counts and the
     *  distance scale actually seen. */
    public static volatile String lastDiag = "";

    /** speakers/starts/ends are parallel arrays (diarization segments).
     *  maxSpeakers <=0 means no cap (user-specified count already strict).
     *  Returns new contiguous speaker ids. */
    public static int[] clean(int[] speakers, double[] starts, double[] ends, int maxSpeakers) {
        int n = speakers.length;
        int[] spk = speakers.clone();
        if (n == 0) return spk;

        // total duration per cluster
        Map<Integer, Double> dur = new HashMap<>();
        double total = 0;
        for (int i = 0; i < n; i++) {
            double d = Math.max(0, ends[i] - starts[i]);
            dur.put(spk[i], dur.getOrDefault(spk[i], 0.0) + d);
            total += d;
        }

        // fold tiny clusters into temporally nearest non-tiny cluster
        Set<Integer> tiny = new HashSet<>();
        for (Map.Entry<Integer, Double> e : dur.entrySet()) {
            if (e.getValue() < 3.0 && total > 0 && e.getValue() / total < 0.015) tiny.add(e.getKey());
        }
        if (tiny.size() < dur.size()) { // never fold everything
            for (int i = 0; i < n; i++) {
                if (!tiny.contains(spk[i])) continue;
                int repl = nearestSpeaker(spk, starts, ends, i, tiny);
                if (repl >= 0) spk[i] = repl;
            }
        }

        // auto-mode cap: fold smallest clusters into nearest larger one
        if (maxSpeakers > 0) {
            while (true) {
                Map<Integer, Double> d2 = new HashMap<>();
                for (int i = 0; i < n; i++) {
                    double d = Math.max(0, ends[i] - starts[i]);
                    d2.put(spk[i], d2.getOrDefault(spk[i], 0.0) + d);
                }
                if (d2.size() <= maxSpeakers) break;
                int smallest = -1; double sd = Double.MAX_VALUE;
                for (Map.Entry<Integer, Double> e : d2.entrySet()) {
                    if (e.getValue() < sd) { sd = e.getValue(); smallest = e.getKey(); }
                }
                Set<Integer> exclude = new HashSet<>(Arrays.asList(smallest));
                for (int i = 0; i < n; i++) {
                    if (spk[i] != smallest) continue;
                    int repl = nearestSpeaker(spk, starts, ends, i, exclude);
                    if (repl >= 0) spk[i] = repl;
                }
            }
        }

        // remap to contiguous ids by first appearance (time order)
        Integer[] order = new Integer[n];
        for (int i = 0; i < n; i++) order[i] = i;
        Arrays.sort(order, (a, b) -> Double.compare(starts[a], starts[b]));
        Map<Integer, Integer> map = new HashMap<>();
        int next = 0;
        for (int idx : order) {
            if (!map.containsKey(spk[idx])) map.put(spk[idx], next++);
        }
        int[] out = new int[n];
        for (int i = 0; i < n; i++) out[i] = map.get(spk[i]);
        return out;
    }

    private static int nearestSpeaker(int[] spk, double[] starts, double[] ends,
                                      int i, Set<Integer> exclude) {
        double mid = (starts[i] + ends[i]) / 2.0;
        int best = -1; double bestDist = Double.MAX_VALUE;
        for (int j = 0; j < spk.length; j++) {
            if (j == i || exclude.contains(spk[j])) continue;
            double m2 = (starts[j] + ends[j]) / 2.0;
            double d = Math.abs(m2 - mid);
            if (d < bestDist) { bestDist = d; best = spk[j]; }
        }
        return best;
    }

    public static int distinctCount(int[] spk) {
        Set<Integer> s = new HashSet<>();
        for (int v : spk) s.add(v);
        return s.size();
    }

    /** Global speaker clustering of unit embeddings.
     *
     *  Why spherical k-means instead of agglomerative + cap: Kang's
     *  71-min meeting (1036 units, median pairwise distance 0.60)
     *  came out as one 4365 s cluster plus five 1-3 s outliers.
     *  Average-linkage merges only below 0.45 would leave dozens of
     *  clusters on far-field units; the old auto mode then FORCED
     *  merging closest pairs down to 6 regardless of distance
     *  (last merge 0.86), and the giant cluster absorbed almost
     *  everyone. Desktop synthetic quantification (common room
     *  component + speaker component + noise, median distance
     *  0.53-0.67, 2/3/4/6 speakers, dominant-speaker and clean
     *  cases) reproduced the giant-cluster failure for
     *  agglomerative-to-6 (ARI ~0.0-0.3 in the very-noisy case)
     *  while spherical k-means with silhouette-chosen k kept
     *  ARI ~0.7-1.0 and chose k within 1 of truth. Mean-centering
     *  embeddings was tested and hurt the dominant-speaker case,
     *  so it is not used.
     *
     *  Auto mode: k in 2..6 by sampled silhouette; best silhouette
     *  below 0.06 means no separable voices -> 1 speaker; otherwise
     *  the largest k within 0.02 of the best silhouette (silhouette
     *  slightly under-counts when a third voice is close to the
     *  other two). Specified mode: exactly targetClusters.
     *  Deterministic k-means++ restarts (fixed seeds), duration-
     *  weighted centroids, empty clusters re-seeded at the farthest
     *  unit. Auto-mode outlier clusters (<1% of speech and <15 s)
     *  fold into the nearest other centroid instead of becoming a
     *  fake speaker. The threshold parameter is kept for signature
     *  compatibility and no longer used. Null/zero embeddings get
     *  -1 (caller assigns temporally). Ids contiguous by first use. */
    public static int[] clusterEmbeddings(float[][] emb, int targetClusters, double threshold) {
        return clusterEmbeddings(emb, targetClusters, threshold, null);
    }

    public static int[] clusterEmbeddings(float[][] emb, int targetClusters,
                                          double threshold, double[] durations) {
        int n = emb.length;
        int[] out = new int[n];
        Arrays.fill(out, -1);
        List<Integer> pos2seg = new ArrayList<>();
        List<float[]> norm = new ArrayList<>();
        List<Double> wts = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            float[] e = emb[i];
            if (e == null) continue;
            double m = 0; for (float v : e) m += (double) v * v;
            m = Math.sqrt(m);
            if (m == 0) continue;
            float[] u = new float[e.length];
            for (int j = 0; j < e.length; j++) u[j] = (float) (e[j] / m);
            norm.add(u);
            pos2seg.add(i);
            double d = durations != null ? durations[i] : 1.0;
            wts.add(Math.max(0.2, Math.min(6.0, d)));
        }
        int m = norm.size();
        if (m == 0) { lastDiag = ""; return out; }
        float[][] x = norm.toArray(new float[0][]);
        double[] w = new double[m];
        for (int i = 0; i < m; i++) w[i] = wts.get(i);

        // sampled pairwise distances, reused for median + silhouette
        int sampleN = Math.min(m, 160);
        int[] sample = new int[sampleN];
        for (int i = 0; i < sampleN; i++) sample[i] = (int) ((long) i * m / sampleN);
        float[][] sdist = new float[sampleN][m];
        List<Float> pairD = new ArrayList<>();
        for (int i = 0; i < sampleN; i++)
            for (int j = 0; j < m; j++) {
                sdist[i][j] = (float) (1.0 - dot(x[sample[i]], x[j]));
                if (j > sample[i]) pairD.add(sdist[i][j]);
            }
        Collections.sort(pairD);
        double med = pairD.isEmpty() ? -1 : pairD.get(pairD.size() / 2);

        int[] labels;
        String silInfo = "";
        if (targetClusters > 0) {
            int k = Math.min(targetClusters, m);
            labels = k == 1 ? new int[m] : sphericalKmeans(x, w, k);
            silInfo = "指定 " + k + " 人";
        } else if (m < 4) {
            labels = new int[m];
            silInfo = "單位太少，1 人";
        } else {
            int maxK = Math.min(6, m);
            int[][] byK = new int[maxK + 1][];
            double[] sil = new double[maxK + 1];
            double best = -2;
            for (int k = 2; k <= maxK; k++) {
                byK[k] = sphericalKmeans(x, w, k);
                sil[k] = silhouette(sample, sdist, byK[k], k);
                if (sil[k] > best) best = sil[k];
            }
            int chosen = 1;
            if (best >= 0.06) {
                for (int k = 2; k <= maxK; k++)
                    if (sil[k] >= best - 0.02) chosen = k; // largest within margin
            }
            labels = chosen == 1 ? new int[m] : byK[chosen];
            StringBuilder sb = new StringBuilder("自動選 ").append(chosen).append(" 人（sil");
            for (int k = 2; k <= maxK; k++)
                sb.append(String.format(Locale.US, " %d:%.2f", k, sil[k]));
            silInfo = sb.append("）").toString();
            labels = foldOutlierClusters(x, labels, durations, pos2seg);
        }

        // remap contiguous by first appearance (input is time-sorted)
        Map<Integer, Integer> map = new HashMap<>();
        int next = 0;
        int[] remapped = new int[m];
        for (int i = 0; i < m; i++) {
            Integer id = map.get(labels[i]);
            if (id == null) { id = next++; map.put(labels[i], id); }
            remapped[i] = id;
        }
        StringBuilder sizes = new StringBuilder();
        for (int id = 0; id < next; id++) {
            if (id > 0) sizes.append("/");
            if (durations != null) {
                double d = 0;
                for (int i = 0; i < m; i++) if (remapped[i] == id) d += durations[pos2seg.get(i)];
                sizes.append(String.format(Locale.US, "%.0f秒", d));
            } else {
                int c = 0;
                for (int i = 0; i < m; i++) if (remapped[i] == id) c++;
                sizes.append(c).append("段");
            }
        }
        lastDiag = String.format(Locale.US,
            "說話者診斷：段 %d／聲紋 %d／群 %d（%s），距離中位 %.2f，%s",
            n, m, next, sizes.toString(), med, silInfo);
        for (int i = 0; i < m; i++) out[pos2seg.get(i)] = remapped[i];
        return out;
    }

    private static double dot(float[] a, float[] b) {
        double s = 0;
        int len = Math.min(a.length, b.length);
        for (int i = 0; i < len; i++) s += (double) a[i] * b[i];
        return Math.max(-1, Math.min(1, s));
    }

    /** Spherical k-means, deterministic k-means++ restarts, best
     *  (lowest) weighted cosine inertia wins. */
    private static int[] sphericalKmeans(float[][] x, double[] w, int k) {
        int m = x.length, dim = x[0].length;
        int[] bestLabels = null;
        double bestInertia = Double.MAX_VALUE;
        int restarts = m > 400 ? 3 : 5;
        for (int r = 0; r < restarts; r++) {
            Random rnd = new Random(12345L + r * 7919L + k * 131L);
            float[][] c = new float[k][];
            c[0] = x[rnd.nextInt(m)].clone();
            double[] d2 = new double[m];
            for (int j = 1; j < k; j++) {
                double sum = 0;
                for (int i = 0; i < m; i++) {
                    double best = Double.MAX_VALUE;
                    for (int t = 0; t < j; t++) best = Math.min(best, 1.0 - dot(x[i], c[t]));
                    d2[i] = best * best * w[i];
                    sum += d2[i];
                }
                int pick = m - 1;
                if (sum <= 0) pick = rnd.nextInt(m);
                else {
                    double u = rnd.nextDouble() * sum;
                    for (int i = 0; i < m; i++) { u -= d2[i]; if (u <= 0) { pick = i; break; } }
                }
                c[j] = x[pick].clone();
            }
            int[] labels = new int[m];
            Arrays.fill(labels, -1);
            for (int iter = 0; iter < 60; iter++) {
                int changed = 0;
                for (int i = 0; i < m; i++) {
                    int bj = 0; double bs = -2;
                    for (int j = 0; j < k; j++) {
                        double s = dot(x[i], c[j]);
                        if (s > bs) { bs = s; bj = j; }
                    }
                    if (labels[i] != bj) { labels[i] = bj; changed++; }
                }
                // duration-weighted centroid update; empty -> farthest unit
                float[][] nc = new float[k][dim];
                double[] cw = new double[k];
                for (int i = 0; i < m; i++) {
                    cw[labels[i]] += w[i];
                    for (int d = 0; d < dim; d++) nc[labels[i]][d] += (float) (w[i] * x[i][d]);
                }
                for (int j = 0; j < k; j++) {
                    if (cw[j] == 0) {
                        int far = 0; double fd = -1;
                        for (int i = 0; i < m; i++) {
                            double d = 1.0 - dot(x[i], c[labels[i]]);
                            if (d > fd) { fd = d; far = i; }
                        }
                        nc[j] = x[far].clone();
                    } else {
                        double mm = 0;
                        for (int d = 0; d < dim; d++) mm += (double) nc[j][d] * nc[j][d];
                        mm = Math.sqrt(mm);
                        if (mm > 0) for (int d = 0; d < dim; d++) nc[j][d] /= (float) mm;
                    }
                }
                c = nc;
                if (changed == 0) break;
            }
            double inertia = 0;
            for (int i = 0; i < m; i++) inertia += w[i] * (1.0 - dot(x[i], c[labels[i]]));
            if (inertia < bestInertia) { bestInertia = inertia; bestLabels = labels; }
        }
        return bestLabels;
    }

    private static double silhouette(int[] sample, float[][] sdist, int[] labels, int k) {
        int m = labels.length;
        int[] counts = new int[k];
        for (int l : labels) counts[l]++;
        for (int c : counts) if (c == 0) return -1;
        double total = 0;
        for (int i = 0; i < sample.length; i++) {
            int idx = sample[i], own = labels[idx];
            double[] sums = new double[k];
            for (int j = 0; j < m; j++) if (j != idx) sums[labels[j]] += sdist[i][j];
            double a = counts[own] > 1 ? sums[own] / (counts[own] - 1) : 0;
            double b = Double.MAX_VALUE;
            for (int c = 0; c < k; c++) if (c != own) b = Math.min(b, sums[c] / counts[c]);
            double denom = Math.max(a, b);
            total += denom > 0 ? (b - a) / denom : 0;
        }
        return total / sample.length;
    }

    /** Auto mode only: a cluster with <1% of speech and <15 s is an
     *  outlier/noise pocket, not a speaker; fold its units into the
     *  nearest remaining centroid. Never folds the largest cluster. */
    private static int[] foldOutlierClusters(float[][] x, int[] labels,
                                             double[] durations, List<Integer> pos2seg) {
        int m = labels.length;
        Map<Integer, Double> dur = new HashMap<>();
        double total = 0;
        for (int i = 0; i < m; i++) {
            double d = durations != null ? durations[pos2seg.get(i)] : 1.0;
            dur.put(labels[i], dur.getOrDefault(labels[i], 0.0) + d);
            total += d;
        }
        if (dur.size() <= 1 || total <= 0) return labels;
        int largest = -1; double ld = -1;
        for (Map.Entry<Integer, Double> e : dur.entrySet())
            if (e.getValue() > ld) { ld = e.getValue(); largest = e.getKey(); }
        Set<Integer> outliers = new HashSet<>();
        for (Map.Entry<Integer, Double> e : dur.entrySet())
            if (e.getKey() != largest && e.getValue() < 15.0 && e.getValue() / total < 0.01)
                outliers.add(e.getKey());
        if (outliers.isEmpty() || outliers.size() >= dur.size()) return labels;
        int dim = x[0].length;
        Map<Integer, float[]> cents = new HashMap<>();
        for (int id : dur.keySet()) {
            if (outliers.contains(id)) continue;
            float[] c = new float[dim];
            for (int i = 0; i < m; i++) if (labels[i] == id)
                for (int d = 0; d < dim; d++) c[d] += x[i][d];
            double mm = 0;
            for (int d = 0; d < dim; d++) mm += (double) c[d] * c[d];
            mm = Math.sqrt(mm);
            if (mm > 0) for (int d = 0; d < dim; d++) c[d] /= (float) mm;
            cents.put(id, c);
        }
        int[] out = labels.clone();
        for (int i = 0; i < m; i++) {
            if (!outliers.contains(labels[i])) continue;
            int bj = largest; double bs = -2;
            for (Map.Entry<Integer, float[]> e : cents.entrySet()) {
                double s = dot(x[i], e.getValue());
                if (s > bs) { bs = s; bj = e.getKey(); }
            }
            out[i] = bj;
        }
        return out;
    }
}
