package com.kang.transcript;

/** Human-readable durations. Pure Java (testable).
 *  Unknown durations are represented by a negative value and are
 *  omitted rather than shown as a made-up number. */
public class Durations {
    public static String formatMs(long ms) {
        if (ms < 0) return "";
        long totalSec = Math.round(ms / 1000.0);
        long h = totalSec / 3600;
        long m = totalSec % 3600 / 60;
        long s = totalSec % 60;
        if (h > 0) {
            String out = h + "小時" + String.format(java.util.Locale.US, "%02d分", m);
            if (s > 0) out += String.format(java.util.Locale.US, "%02d秒", s);
            return out;
        }
        if (m > 0) return m + "分" + String.format(java.util.Locale.US, "%02d秒", s);
        return s + "秒";
    }

    /** e.g. 來源時長 18分32秒｜轉譯花費 3分45秒 ; "" when both unknown. */
    public static String header(long sourceMs, long elapsedMs) {
        StringBuilder sb = new StringBuilder();
        if (sourceMs >= 0) sb.append("來源時長 ").append(formatMs(sourceMs));
        if (elapsedMs >= 0) {
            if (sb.length() > 0) sb.append("｜");
            sb.append("轉譯花費 ").append(formatMs(elapsedMs));
        }
        return sb.toString();
    }
}
