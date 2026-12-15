package com.kang.transcript;

/** Punctuation helpers.
 *  Primary path is the CT-Transformer zh-en punctuation model
 *  (sherpa-onnx OfflinePunctuation) applied in MainActivity: SenseVoice
 *  via sherpa-onnx outputs no punctuation itself (ITN only normalizes
 *  numbers etc.), so a separate restoration model is required.
 *  This class normalizes model output and provides a conservative
 *  rule-based fallback (sentence-final punctuation only) when the
 *  punctuation model is unavailable. It does not invent commas inside
 *  a sentence in fallback mode. */
public class Punctuator {

    public static boolean hasPunctuation(String t) {
        if (t == null) return false;
        for (int i = 0; i < t.length(); i++) {
            if ("。！？；，、.!?;,".indexOf(t.charAt(i)) >= 0) return true;
        }
        return false;
    }

    /** Normalize punctuation width: full-width around Chinese,
     *  half-width in pure-English text; collapse duplicates/spaces. */
    public static String normalize(String t) {
        if (t == null) return "";
        t = t.trim();
        if (t.isEmpty()) return t;
        boolean hasZh = false;
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (c >= 0x4E00 && c <= 0x9FFF) { hasZh = true; break; }
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (hasZh) {
                // half-width punctuation adjacent to Chinese -> full-width
                if (c == ',' ) c = '，';
                else if (c == ';') c = '；';
                else if (c == '?' ) c = '？';
                else if (c == '!' ) c = '！';
                else if (c == '.' && !isDecimal(t, i)) c = '。';
            } else {
                if (c == '，') c = ',';
                else if (c == '；') c = ';';
                else if (c == '？') c = '?';
                else if (c == '！') c = '!';
                else if (c == '。') c = '.';
            }
            // drop space before punctuation, collapse repeated end marks
            if (c == ' ' && sb.length() > 0) {
                char prev = sb.charAt(sb.length() - 1);
                if ("。！？；，、.!?;,".indexOf(prev) >= 0 && hasZh) continue;
            }
            if ("。！？.!?".indexOf(c) >= 0 && sb.length() > 0) {
                char prev = sb.charAt(sb.length() - 1);
                if ("。！？.!?".indexOf(prev) >= 0) continue;
                if (prev == '，' || prev == ',') sb.setLength(sb.length() - 1);
            }
            sb.append(c);
        }
        return sb.toString().trim();
    }

    private static boolean isDecimal(String t, int i) {
        return i > 0 && i + 1 < t.length()
            && Character.isDigit(t.charAt(i - 1)) && Character.isDigit(t.charAt(i + 1));
    }

    /** Rule fallback: only add a sentence-final mark based on the
     *  ending particle / question words. No internal commas invented. */
    public static String fallback(String t) {
        t = normalize(t);
        if (t.isEmpty()) return t;
        char last = t.charAt(t.length() - 1);
        if ("。！？.!?；;".indexOf(last) >= 0) return t;
        if (last == '，' || last == ',') t = t.substring(0, t.length() - 1);
        boolean hasZh = false;
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (c >= 0x4E00 && c <= 0x9FFF) { hasZh = true; break; }
        }
        if (hasZh) {
            String tail = t.length() > 6 ? t.substring(t.length() - 6) : t;
            boolean question = tail.endsWith("嗎") || tail.endsWith("呢")
                || tail.endsWith("麼") || tail.contains("是不是")
                || tail.contains("有沒有") || tail.contains("可不可以")
                || tail.contains("要不要") || tail.contains("為什麼")
                || tail.contains("怎麼") || tail.contains("什麼時候");
            return t + (question ? "？" : "。");
        }
        String low = t.toLowerCase(java.util.Locale.US);
        boolean question = low.startsWith("how ") || low.startsWith("what ")
            || low.startsWith("why ") || low.startsWith("when ")
            || low.startsWith("where ") || low.startsWith("who ")
            || low.startsWith("can ") || low.startsWith("could ")
            || low.startsWith("do ") || low.startsWith("does ")
            || low.startsWith("is ") || low.startsWith("are ");
        return t + (question ? "?" : ".");
    }

    /** Ensure a punctuated segment ends with a final mark (model
     *  sometimes returns commas only). */
    public static String ensureFinal(String t) {
        t = normalize(t);
        if (t.isEmpty()) return t;
        char last = t.charAt(t.length() - 1);
        if ("。！？.!?".indexOf(last) >= 0) return t;
        return fallback(t);
    }
}
