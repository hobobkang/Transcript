package com.kang.transcript;

import java.util.*;
import java.util.regex.*;

/** Extractive meeting-style summary (on-device, no LLM).
 *  Sections: 摘要 / 決議 / 待辦事項 / 未決事項 / 討論重點 / 關鍵詞 / 說話者統計.
 *  Sentences are quoted verbatim; owner/deadline are rule-extracted and
 *  shown as 未指定 when not found (never guessed). */
public class Summarizer {
    public static class Line {
        public int speaker; public double start, end; public String text;
        public Line(int s, double a, double b, String t) { speaker=s; start=a; end=b; text=t; }
    }

    private static class Sent {
        int speaker; double start; String text; int index;
        Sent(int sp, double st, String t, int i) { speaker=sp; start=st; text=t; index=i; }
    }

    private static final Set<String> STOP = new HashSet<>(Arrays.asList(
        "的","了","是","我","你","他","她","我們","你們","他們","這","那","就","也","都","有","在","和","跟","把","被","讓","會","要","可以","一個","這個","那個","什麼","怎麼","因為","所以","但是","然後","就是","還有","如果","已經","沒有","不是","對","嗯","啊","喔","呢","吧","嘛",
        "the","a","an","is","are","was","were","be","to","of","and","or","in","on","at","for","with","that","this","it","i","you","he","she","we","they","as","by","from","but","so","if","then","than","have","has","had","do","does","did","will","would","can","could","should","not","no","yes","ok","okay","um","uh","like","just","really","very"));

    // bigrams containing any of these chars are almost never meaningful keywords
    private static final String KW_BAD_CHARS = "的了是我你他她這那就也都有在和跟把被讓會要嗎呢吧啊喔嗯麼什怎為因為所以但然後就還如果已經沒不對個們";
    private static final Set<String> KW_GENERIC = new HashSet<>(Arrays.asList(
        "決定","負責","確認","需要","處理","完成","安排","討論","會議","今天","明天","下次","事情","問題","部分","方式","情況","時候","大家","我們","你們","他們","可以","應該","覺得","認為","知道","希望","比較","目前","之後","以前","現在","開始","進行","相關","內容","資料"));

    static List<String> tokens(String s) {
        List<String> out = new ArrayList<>();
        StringBuilder en = new StringBuilder();
        StringBuilder zh = new StringBuilder();
        for (int i = 0; i <= s.length(); i++) {
            char c = i < s.length() ? s.charAt(i) : ' ';
            if (c >= 0x4E00 && c <= 0x9FFF) { flushEn(en, out); zh.append(c); }
            else if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')) { flushZh(zh, out); en.append(Character.toLowerCase(c)); }
            else { flushEn(en, out); flushZh(zh, out); }
        }
        return out;
    }
    private static void flushEn(StringBuilder b, List<String> out) {
        if (b.length() >= 2 && !STOP.contains(b.toString())) out.add(b.toString());
        b.setLength(0);
    }
    private static void flushZh(StringBuilder b, List<String> out) {
        String s = b.toString();
        for (int i = 0; i + 1 < s.length(); i++) {
            String bg = s.substring(i, i + 2);
            if (!STOP.contains(bg)) out.add(bg);
        }
        if (s.length() == 1 && !STOP.contains(s)) out.add(s);
        b.setLength(0);
    }

    static List<String> sentences(List<Line> lines) {
        List<String> out = new ArrayList<>();
        for (Sent s : sents(lines)) out.add(s.text);
        return out;
    }

    private static final Pattern FILLER = Pattern.compile(
        "^(嗯+|啊+|喔+|哦+|對+|好+|是+|沒錯|了解|知道|okay?|yes|yeah|right|sure|謝謝|辛苦了?)[。！？!?、，,\\s]*$",
        Pattern.CASE_INSENSITIVE);

    private static List<Sent> sents(List<Line> lines) {
        List<Sent> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        int idx = 0;
        for (Line l : lines) {
            if (l.text == null) continue;
            String t = l.text.trim();
            if (t.isEmpty()) continue;
            for (String p : t.split("(?<=[。！？!?；;])")) {
                p = p.trim();
                if (p.length() < 4) continue;
                if (FILLER.matcher(p).matches()) continue;
                if (p.length() < 6 && !hasAnyCue(p)) continue;
                String norm = p.replaceAll("[\\s，。！？!?；;、,.]", "").toLowerCase(Locale.US);
                if (!seen.add(norm)) continue; // exact duplicate
                out.add(new Sent(l.speaker, l.start, p, idx++));
            }
        }
        return out;
    }

    // ---- classification cues ----
    private static final String[] UNRESOLVED_CUES = {
        "還沒決定","尚未決定","還未決定","沒決定","再討論","待確認","不確定","還不確定","待定","之後再說",
        "再想想","需要再想","還在考慮","尚未定案","未定案","有待確認","等回覆","等他回覆","等她回覆",
        "tbd","to be decided","not sure","pending","open question","still deciding","need to decide"};
    private static final String[] DECISION_CUES = {
        "決定","就這樣","通過","採用","定案","決議","拍板","就定","確定採用","確定用","同意這個","同意採用",
        "decided","decision is","agreed","approved","we will go with","let's go with","lets go with","final decision","go with"};
    private static final String[] ACTION_CUES = {
        "我來","我負責","我會去","我去","你負責","你來","請你","麻煩你","負責","交給","記得","不要忘","務必",
        "待辦","跟進","追蹤一下","安排一下","準備一下","整理一下","確認一下","處理一下",
        "todo","to-do","action item","follow up","follow-up","next step","i will","i'll","please ","deadline"};
    // strong assignment: wins over a decision word in the same sentence
    private static final Pattern STRONG_ASSIGN = Pattern.compile(
        "我來|我負責|你負責|請[^，。；]{1,4}?(負責|處理|確認|準備|整理|提供|跟進|追蹤|聯絡|安排|完成)|由[^，。；]{2,3}?(負責|處理)|交給|i'll|i will|assign(ed)? to",
        Pattern.CASE_INSENSITIVE);

    private static boolean containsAny(String low, String[] cues) {
        for (String c : cues) if (low.contains(c)) return true;
        return false;
    }
    private static boolean hasAnyCue(String s) {
        String low = s.toLowerCase(Locale.US);
        return containsAny(low, UNRESOLVED_CUES) || containsAny(low, DECISION_CUES) || containsAny(low, ACTION_CUES);
    }
    private static boolean isQuestion(String s) {
        String t = s.trim();
        if (t.endsWith("？") || t.endsWith("?")) return t.length() >= 8;
        return t.matches(".*(嗎|呢)[。！？!?]?$") && t.length() >= 10;
    }

    // ---- owner / deadline extraction ----
    private static final Set<String> NOT_NAME = new HashSet<>(Arrays.asList(
        "大家","各位","我們","你們","他們","她們","自己","誰","這件","這個","那個","相關","部門","團隊","公司","客戶","廠商","主管","同事","會議","事項","工作","專案","產品","時間","問題"));

    static String ownerOf(Sent s) {
        String t = s.text;
        Matcher m;
        m = Pattern.compile("由([\\u4e00-\\u9fff]{2,3}?)(負責|處理|跟進|追蹤)").matcher(t);
        if (m.find() && !NOT_NAME.contains(m.group(1))) return m.group(1);
        m = Pattern.compile("請([\\u4e00-\\u9fff]{2,3}?)(負責|處理|確認|準備|整理|提供|跟進|追蹤|聯絡|安排|完成|幫忙|協助)").matcher(t);
        if (m.find() && !NOT_NAME.contains(m.group(1))) return m.group(1);
        m = Pattern.compile("交給([\\u4e00-\\u9fff]{2,3})").matcher(t);
        if (m.find() && !NOT_NAME.contains(m.group(1))) return m.group(1);
        m = Pattern.compile("(?:^|[，。；、\\s])([\\u4e00-\\u9fff]{2,3}?)負責").matcher(t);
        if (m.find() && !NOT_NAME.contains(m.group(1))
                && !m.group(1).equals("我") && !m.group(1).equals("你")) return m.group(1);
        if (t.contains("我來") || t.contains("我負責") || t.contains("我會去") || t.contains("我去")
                || t.toLowerCase(Locale.US).contains("i'll") || t.toLowerCase(Locale.US).contains("i will"))
            return "說話者 " + (s.speaker + 1) + "（我）";
        if (t.contains("你負責") || t.contains("你來") || t.contains("請你") || t.contains("麻煩你"))
            return "你（未指名）";
        m = Pattern.compile("(?i)assign(?:ed)? to ([A-Z][a-z]+)").matcher(t);
        if (m.find()) return m.group(1);
        m = Pattern.compile("\\b([A-Z][a-z]{1,15}) (?:will|to) \\b").matcher(t);
        if (m.find() && !m.group(1).equals("We") && !m.group(1).equals("The")) return m.group(1);
        return "未指定";
    }

    private static final Pattern DEADLINE = Pattern.compile(
        "(\\d{1,2}月\\d{1,2}[日號](?:前|以前|之前)?"
        + "|[一二三四五六七八九十]{1,3}月[一二三四五六七八九十]{1,3}[日號](?:前|以前|之前)?"
        + "|\\d{1,2}/\\d{1,2}(?:前|以前|之前)?"
        + "|\\d{1,2}[日號](?:前|以前|之前)"
        + "|(?:下下週|下週|本週|這週|下星期|本星期|這星期)[一二三四五六日天]?(?:前|以前|之前)?"
        + "|(?:星期|週)[一二三四五六日天](?:前|以前|之前)?"
        + "|下個月\\d{0,2}[日號]?(?:前|以前|之前)?"
        + "|(?:本)?月底(?:前|以前|之前)?|年底(?:前|以前|之前)?|月初(?:前)?"
        + "|今天|今晚|明天|明晚|後天|大後天"
        + "|(?i:tomorrow|next week|end of (?:the )?(?:week|month)|by (?:monday|tuesday|wednesday|thursday|friday|saturday|sunday)))");

    static String deadlineOf(String t) {
        Matcher m = DEADLINE.matcher(t);
        String best = null;
        while (m.find()) {
            String g = m.group(1);
            if (best == null) best = g;
            // prefer an explicit date / 前 over a bare relative word
            if (g.matches(".*(\\d|前|以前|之前).*") && !best.matches(".*(\\d|前|以前|之前).*")) best = g;
        }
        return best == null ? "未指定" : best;
    }

    private static String stamp(double sec) {
        int s = Math.max(0, (int) Math.round(sec));
        if (s >= 3600) return String.format(Locale.US, "[%d:%02d:%02d]", s / 3600, (s % 3600) / 60, s % 60);
        return String.format(Locale.US, "[%02d:%02d]", s / 60, s % 60);
    }

    public static String summarize(List<Line> lines) {
        if (lines.isEmpty()) return "（尚無內容）";
        List<Sent> all = sents(lines);
        StringBuilder sb = new StringBuilder();

        // speaker stats (shown last)
        TreeMap<Integer, double[]> stat = new TreeMap<>();
        for (Line l : lines) {
            double[] a = stat.get(l.speaker);
            if (a == null) { a = new double[2]; stat.put(l.speaker, a); }
            a[0] += Math.max(0, l.end - l.start); a[1] += l.text == null ? 0 : l.text.length();
        }

        if (all.isEmpty()) {
            appendStats(sb, stat);
            return sb.toString();
        }

        int n = all.size();
        List<List<String>> sentTokens = new ArrayList<>();
        Map<String, Integer> df = new HashMap<>(), tf = new HashMap<>();
        for (Sent s : all) {
            List<String> tk = tokens(s.text);
            sentTokens.add(tk);
            for (String w : new HashSet<>(tk)) df.put(w, df.getOrDefault(w, 0) + 1);
            for (String w : tk) tf.put(w, tf.getOrDefault(w, 0) + 1);
        }
        double[] score = new double[n];
        for (int i = 0; i < n; i++) {
            List<String> tk = sentTokens.get(i);
            if (tk.isEmpty()) continue;
            double sum = 0;
            for (String w : new HashSet<>(tk)) {
                double idf = Math.log(1.0 + (double) n / (1 + df.get(w)));
                sum += (1 + Math.log(tf.get(w))) * idf;
            }
            score[i] = sum / Math.sqrt(tk.size());
            String low = all.get(i).text.toLowerCase(Locale.US);
            if (all.get(i).text.matches(".*[0-9０-９].*")) score[i] *= 1.15;
            if (containsAny(low, DECISION_CUES) || containsAny(low, ACTION_CUES)) score[i] *= 1.2;
            if (isQuestion(all.get(i).text)) score[i] *= 0.7;
        }

        // ---- classify (mutually exclusive): 未決 > 強指派待辦 > 決議 > 待辦 ----
        List<Sent> decisions = new ArrayList<>(), actions = new ArrayList<>(), unresolved = new ArrayList<>();
        Set<Integer> classified = new HashSet<>();
        for (Sent s : all) {
            String low = s.text.toLowerCase(Locale.US);
            boolean un = containsAny(low, UNRESOLVED_CUES) || isQuestion(s.text);
            boolean dec = containsAny(low, DECISION_CUES);
            boolean act = containsAny(low, ACTION_CUES);
            if (un && !STRONG_ASSIGN.matcher(s.text).find()) {
                if (unresolved.size() < 8) { unresolved.add(s); classified.add(s.index); }
            } else if (act && STRONG_ASSIGN.matcher(s.text).find()) {
                if (actions.size() < 10) { actions.add(s); classified.add(s.index); }
            } else if (dec) {
                if (decisions.size() < 8) { decisions.add(s); classified.add(s.index); }
            } else if (act) {
                if (actions.size() < 10) { actions.add(s); classified.add(s.index); }
            }
        }

        // ---- summary: top 3-5 by score, near-dup filtered, time order ----
        Integer[] idx = new Integer[n];
        for (int i = 0; i < n; i++) idx[i] = i;
        Arrays.sort(idx, (a, b) -> Double.compare(score[b], score[a]));
        int pick = Math.min(5, Math.max(3, n / 8));
        if (n <= pick) pick = n;
        boolean[] inSummary = new boolean[n];
        int got = 0;
        for (int id : idx) {
            if (got >= pick) break;
            if (nearDup(id, inSummary, sentTokens)) continue;
            inSummary[id] = true; got++;
        }
        sb.append("摘要：");
        for (int i = 0; i < n; i++) if (inSummary[i]) sb.append("\n・").append(all.get(i).text);

        if (!decisions.isEmpty()) {
            sb.append("\n\n決議：");
            for (Sent s : decisions)
                sb.append("\n・").append(stamp(s.start)).append(" 說話者 ").append(s.speaker + 1).append("：").append(s.text);
        }
        if (!actions.isEmpty()) {
            sb.append("\n\n待辦事項：");
            for (Sent s : actions)
                sb.append("\n・").append(stamp(s.start)).append(" 說話者 ").append(s.speaker + 1).append("：").append(s.text)
                  .append("｜負責人：").append(ownerOf(s))
                  .append("｜期限：").append(deadlineOf(s.text));
        }
        if (!unresolved.isEmpty()) {
            sb.append("\n\n未決事項：");
            for (Sent s : unresolved)
                sb.append("\n・").append(stamp(s.start)).append(" 說話者 ").append(s.speaker + 1).append("：").append(s.text);
        }

        // ---- discussion: next best sentences not already shown ----
        boolean[] shown = new boolean[n];
        for (int i = 0; i < n; i++) shown[i] = inSummary[i] || classified.contains(all.get(i).index);
        int discPick = Math.min(6, Math.max(0, n / 6));
        boolean[] inDisc = new boolean[n];
        int dgot = 0;
        for (int id : idx) {
            if (dgot >= discPick) break;
            if (shown[id] || nearDup(id, inDisc, sentTokens) || nearDup(id, inSummary, sentTokens)) continue;
            inDisc[id] = true; dgot++;
        }
        if (dgot > 0) {
            sb.append("\n\n討論重點：");
            for (int i = 0; i < n; i++) if (inDisc[i]) sb.append("\n・").append(all.get(i).text);
        }

        // ---- keywords: filtered, fewer but cleaner ----
        List<Map.Entry<String, Integer>> kw = new ArrayList<>();
        for (Map.Entry<String, Integer> e : tf.entrySet()) {
            String w = e.getKey();
            if (e.getValue() < 2) continue;
            if (KW_GENERIC.contains(w) || STOP.contains(w)) continue;
            boolean bad = false;
            for (int i = 0; i < w.length(); i++) if (KW_BAD_CHARS.indexOf(w.charAt(i)) >= 0) { bad = true; break; }
            if (bad) continue;
            if (w.matches("[a-z]+") && w.length() < 3) continue;
            kw.add(e);
        }
        // repeated 4/3-char phrases beat their fragment bigrams （行銷預算 > 銷預）
        Map<String, Integer> tri = new HashMap<>();
        for (int len = 4; len >= 3; len--) {
            for (Sent snt : all) {
                String t = snt.text;
                for (int i = 0; i + len - 1 < t.length(); i++) {
                    String g = t.substring(i, i + len);
                    boolean zh = true, bad = false;
                    for (int j = 0; j < len; j++) {
                        char c = g.charAt(j);
                        if (c < 0x4E00 || c > 0x9FFF) zh = false;
                        if (KW_BAD_CHARS.indexOf(c) >= 0) bad = true;
                    }
                    if (zh && !bad) tri.put(g, tri.getOrDefault(g, 0) + 1);
                }
            }
        }
        List<String> triKw = new ArrayList<>();
        for (Map.Entry<String, Integer> e : tri.entrySet()) if (e.getValue() >= 2) triKw.add(e.getKey());
        triKw.sort((a, b) -> {
            int c = Integer.compare(b.length(), a.length());
            return c != 0 ? c : Integer.compare(tri.get(b), tri.get(a));
        });
        List<String> keptTri = new ArrayList<>();
        for (String g : triKw) {
            boolean frag = false;
            for (String k : keptTri) {
                if (k.contains(g) || g.contains(k)) frag = true;
                // overlapping fragments of one longer run, e.g. 行銷預 / 銷預算
                if (k.substring(k.length() - 2).equals(g.substring(0, 2))
                        || g.substring(g.length() - 2).equals(k.substring(0, 2))) frag = true;
            }
            if (!frag && keptTri.size() < 4) keptTri.add(g);
        }
        kw.removeIf(e -> {
            for (String g : triKw) if (g.contains(e.getKey())) return true;
            return false;
        });
        kw.sort((a, b) -> {
            double sa = a.getValue() * Math.log(1.0 + (double) n / (1 + df.get(a.getKey())));
            double sbv = b.getValue() * Math.log(1.0 + (double) n / (1 + df.get(b.getKey())));
            return Double.compare(sbv, sa);
        });
        List<String> kwOut = new ArrayList<>(keptTri);
        for (Map.Entry<String, Integer> e : kw) {
            if (kwOut.size() >= 8) break;
            kwOut.add(e.getKey());
        }
        if (!kwOut.isEmpty()) {
            sb.append("\n\n關鍵詞：").append(String.join("、", kwOut));
        }

        appendStats(sb, stat);
        return sb.toString();
    }

    private static boolean nearDup(int id, boolean[] chosen, List<List<String>> sentTokens) {
        for (int j = 0; j < chosen.length; j++) if (chosen[j] && j != id) {
            if (sentTokens.get(id).isEmpty() || sentTokens.get(j).isEmpty()) continue;
            Set<String> a = new HashSet<>(sentTokens.get(id));
            a.retainAll(new HashSet<>(sentTokens.get(j)));
            if ((double) a.size() / Math.min(sentTokens.get(id).size(), sentTokens.get(j).size()) > 0.6) return true;
        }
        return false;
    }

    private static void appendStats(StringBuilder sb, TreeMap<Integer, double[]> stat) {
        if (sb.length() > 0) sb.append("\n\n");
        sb.append("說話者統計：").append(stat.size()).append(" 人");
        for (Map.Entry<Integer, double[]> e : stat.entrySet()) {
            sb.append("\n・說話者 ").append(e.getKey() + 1).append("：")
              .append(String.format(Locale.US, "%.0f 秒、%d 字", e.getValue()[0], (int) e.getValue()[1]));
        }
    }
}
