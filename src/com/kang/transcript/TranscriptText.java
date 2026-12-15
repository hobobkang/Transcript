package com.kang.transcript;

import java.util.*;

/** Plain-text transcript layout: one block per speaker turn.
 *  Header on its own line ("說話者 1  00:00"), body on the next
 *  line(s), blank line between turns. Long turns are broken at
 *  sentence ends into readable paragraphs instead of one wall.
 *  Consecutive lines from the same speaker are merged into one
 *  turn (history records saved by older versions may already be
 *  merged walls; sentence chunking still breaks those up). */
public class TranscriptText {
    static final int MAX_PARA_CHARS = 260;

    public static String fmtTime(double sec) {
        int s = Math.max(0, (int) sec);
        if (s >= 3600) return String.format(Locale.US, "%d:%02d:%02d", s / 3600, s % 3600 / 60, s % 60);
        return String.format(Locale.US, "%02d:%02d", s / 60, s % 60);
    }

    /** One merged turn: speaker, start time, body paragraphs. */
    public static class Turn {
        public int speaker; public double start;
        public List<String> paras = new ArrayList<>();
        Turn(int sp, double st) { speaker = sp; start = st; }
        public String header() { return "說話者 " + (speaker + 1) + "  " + fmtTime(start); }
    }

    public static List<Turn> turns(List<Summarizer.Line> lines) {
        List<Turn> out = new ArrayList<>();
        StringBuilder cur = null;
        Turn turn = null;
        for (Summarizer.Line l : lines) {
            String text = l.text == null ? "" : l.text.trim();
            if (text.isEmpty()) continue;
            if (turn == null || turn.speaker != l.speaker) {
                if (turn != null && cur != null && cur.length() > 0) turn.paras.add(cur.toString());
                turn = new Turn(l.speaker, l.start);
                out.add(turn);
                cur = new StringBuilder();
            }
            for (String sent : splitSentences(text)) {
                if (cur.length() > 0 && cur.length() + sent.length() > MAX_PARA_CHARS) {
                    turn.paras.add(cur.toString());
                    cur = new StringBuilder();
                }
                cur.append(sent);
            }
        }
        if (turn != null && cur != null && cur.length() > 0) turn.paras.add(cur.toString());
        return out;
    }

    static List<String> splitSentences(String text) {
        List<String> out = new ArrayList<>();
        int start = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if ("。！？；!?;".indexOf(c) >= 0) {
                // keep closing quotes/brackets with the sentence
                int j = i + 1;
                while (j < text.length() && "」』）)\"'".indexOf(text.charAt(j)) >= 0) j++;
                out.add(text.substring(start, j));
                start = j; i = j - 1;
            }
        }
        if (start < text.length()) out.add(text.substring(start));
        return out;
    }

    public static String plain(List<Summarizer.Line> lines) {
        StringBuilder sb = new StringBuilder();
        for (Turn t : turns(lines)) {
            if (sb.length() > 0) sb.append("\n\n");
            sb.append(t.header());
            for (String p : t.paras) sb.append("\n").append(p);
        }
        return sb.toString();
    }
}
