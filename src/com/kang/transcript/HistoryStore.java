package com.kang.transcript;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Persistent transcript history in app-private storage.
 *  One file per transcript; written incrementally while transcribing so
 *  closing the app mid-job keeps the finished part. Pure Java (testable). */
public class HistoryStore {
    public static class Record {
        public String id = "";
        public long createdAt = 0;
        public String sourceName = "";
        public boolean finished = false;
        public String summary = "";
        /** Source audio duration / transcription elapsed, ms; -1 = unknown
         *  (records written before these fields existed). */
        public long sourceDurationMs = -1;
        public long elapsedMs = -1;
        /** Pipeline stage last reached (e.g. 分辨說話者); "" when done. */
        public String stage = "";
        /** running / done / failed / interrupted; "" for old records. */
        public String state = "";
        public long updatedAt = 0;
        /** Content hash of the source audio (analysis-cache key); "" if none. */
        public String cacheHash = "";
        public List<Summarizer.Line> lines = new ArrayList<>();
    }

    private final File dir;
    public HistoryStore(File dir) { this.dir = dir; dir.mkdirs(); }

    private File fileFor(String id) { return new File(dir, id + ".hist"); }

    public synchronized void save(Record r) throws IOException {
        if (r.id == null || r.id.isEmpty()) r.id = String.valueOf(r.createdAt);
        r.updatedAt = System.currentTimeMillis();
        File tmp = new File(dir, r.id + ".tmp");
        FileOutputStream fos = new FileOutputStream(tmp);
        try (BufferedWriter w = new BufferedWriter(new OutputStreamWriter(
                fos, StandardCharsets.UTF_8))) {
            w.write("v1\n");
            w.write("created=" + r.createdAt + "\n");
            w.write("finished=" + (r.finished ? 1 : 0) + "\n");
            w.write("source=" + b64(r.sourceName) + "\n");
            w.write("summary=" + b64(r.summary) + "\n");
            w.write("srcdur=" + r.sourceDurationMs + "\n");
            w.write("elapsed=" + r.elapsedMs + "\n");
            w.write("stage=" + b64(r.stage) + "\n");
            w.write("state=" + b64(r.state) + "\n");
            w.write("updated=" + r.updatedAt + "\n");
            w.write("hash=" + (r.cacheHash == null ? "" : r.cacheHash) + "\n");
            synchronized (r.lines) {
                for (Summarizer.Line l : r.lines) {
                    w.write(l.speaker + "\t" + l.start + "\t" + l.end + "\t" + b64(l.text) + "\n");
                }
            }
            w.flush();
            fos.getFD().sync(); // survive process kill / power loss
        }
        File dst = fileFor(r.id);
        // rename-over is atomic on Android/Linux: never delete dst first,
        // a kill in that window used to lose the whole record.
        if (!tmp.renameTo(dst)) { // fallback: copy
            try (InputStream in = new FileInputStream(tmp);
                 OutputStream out = new FileOutputStream(dst)) {
                byte[] buf = new byte[8192]; int n;
                while ((n = in.read(buf)) >= 0) out.write(buf, 0, n);
            }
            tmp.delete();
        }
        prune(50);
    }

    public synchronized List<Record> list() {
        List<Record> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        File[] fs = dir.listFiles((d, n) -> n.endsWith(".hist"));
        if (fs != null) for (File f : fs) {
            try {
                Record r = load(f);
                // Every record stays visible, even a job killed before
                // its first transcript line existed.
                if (r != null) { out.add(r); seen.add(r.id); }
            } catch (Exception ignored) {}
        }
        // Recover a record whose write was interrupted before rename:
        // a lone .tmp with no .hist is still that job's only trace.
        File[] tmps = dir.listFiles((d, n) -> n.endsWith(".tmp"));
        if (tmps != null) for (File f : tmps) {
            String id = f.getName().replace(".tmp", "");
            if (seen.contains(id)) continue;
            try {
                Record r = load(f);
                if (r != null && r.createdAt > 0) { r.id = id; out.add(r); }
            } catch (Exception ignored) {}
        }
        out.sort((a, b) -> Long.compare(b.createdAt, a.createdAt));
        return out;
    }

    public synchronized Record newest() {
        List<Record> l = list();
        return l.isEmpty() ? null : l.get(0);
    }
    public synchronized Record latestWithContent() {
        for (Record r : list()) if (!r.lines.isEmpty()) return r;
        return null;
    }

    public synchronized Record latest() {
        List<Record> l = list();
        for (Record r : l) if (!r.lines.isEmpty()) return r;
        return l.isEmpty() ? null : l.get(0);
    }

    public synchronized void delete(String id) {
        File f = fileFor(id);
        if (f.exists()) f.delete();
        File t = new File(dir, id + ".tmp");
        if (t.exists()) t.delete();
    }

    /** Delete every record except keepIds (e.g. the job currently
     *  transcribing). Also removes orphan .tmp traces and corrupt
     *  files list() cannot show. Returns distinct records deleted. */
    public synchronized int clearAllExcept(Set<String> keepIds) {
        Set<String> keep = keepIds == null ? Collections.emptySet() : keepIds;
        Set<String> deleted = new HashSet<>();
        File[] fs = dir.listFiles((d, n) -> n.endsWith(".hist") || n.endsWith(".tmp"));
        if (fs != null) for (File f : fs) {
            String name = f.getName();
            String id = name.substring(0, name.length() - (name.endsWith(".hist") ? 5 : 4));
            if (keep.contains(id)) continue;
            if (f.delete()) deleted.add(id);
        }
        return deleted.size();
    }

    private void prune(int keep) {
        File[] fs = dir.listFiles((d, n) -> n.endsWith(".hist"));
        if (fs == null || fs.length <= keep) return;
        Arrays.sort(fs, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
        for (int i = keep; i < fs.length; i++) fs[i].delete();
    }

    private Record load(File f) throws IOException {
        Record r = new Record();
        r.id = f.getName().replace(".hist", "");
        try (BufferedReader br = new BufferedReader(new InputStreamReader(
                new FileInputStream(f), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                if (line.startsWith("created=")) r.createdAt = parseLong(line.substring(8));
                else if (line.startsWith("finished=")) r.finished = line.endsWith("1");
                else if (line.startsWith("source=")) r.sourceName = unb64(line.substring(7));
                else if (line.startsWith("summary=")) r.summary = unb64(line.substring(8));
                else if (line.startsWith("srcdur=")) r.sourceDurationMs = parseDur(line.substring(7));
                else if (line.startsWith("elapsed=")) r.elapsedMs = parseDur(line.substring(8));
                else if (line.startsWith("stage=")) r.stage = unb64(line.substring(6));
                else if (line.startsWith("state=")) r.state = unb64(line.substring(6));
                else if (line.startsWith("updated=")) r.updatedAt = parseLong(line.substring(8));
                else if (line.startsWith("hash=")) r.cacheHash = line.substring(5).trim();
                else if (line.contains("\t")) {
                    String[] p = line.split("\t", 4);
                    if (p.length == 4) {
                        try {
                            r.lines.add(new Summarizer.Line(
                                Integer.parseInt(p[0]),
                                Double.parseDouble(p[1]),
                                Double.parseDouble(p[2]),
                                unb64(p[3])));
                        } catch (NumberFormatException ignored) {}
                    }
                }
            }
        }
        if (r.createdAt == 0) r.createdAt = f.lastModified();
        return r;
    }

    private static long parseDur(String s) {
        try { long v = Long.parseLong(s.trim()); return v >= 0 ? v : -1; }
        catch (Exception e) { return -1; }
    }
    private static long parseLong(String s) {
        try { return Long.parseLong(s.trim()); } catch (Exception e) { return 0; }
    }
    static String b64(String s) {
        if (s == null) s = "";
        return Base64.getEncoder().encodeToString(s.getBytes(StandardCharsets.UTF_8));
    }
    static String unb64(String s) {
        try { return new String(Base64.getDecoder().decode(s.trim()), StandardCharsets.UTF_8); }
        catch (Exception e) { return ""; }
    }
}
