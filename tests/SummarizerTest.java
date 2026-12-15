import com.kang.transcript.*;
import java.util.*;
public class SummarizerTest {
  static void check(boolean c, String name) {
    if (!c) throw new RuntimeException("FAIL: " + name);
    System.out.println("pass: " + name);
  }
  static String section(String s, String from, String to) {
    int a = s.indexOf(from); if (a < 0) return "";
    int b = to == null ? s.length() : s.indexOf(to, a + from.length());
    return s.substring(a, b < 0 ? s.length() : b);
  }
  public static void main(String[] a) {
    List<Summarizer.Line> lines = Arrays.asList(
      new Summarizer.Line(0, 0, 8, "大家早安，今天討論新產品上市計畫。"),
      new Summarizer.Line(0, 8, 18, "新產品的上市時間和行銷預算是今天的重點，上市時間會影響行銷預算安排。"),
      new Summarizer.Line(1, 18, 28, "我們決定新產品下個月十五號上市，售價就這樣定案。"),
      new Summarizer.Line(0, 28, 40, "請小明負責整理行銷預算表，下週五前交給我。"),
      new Summarizer.Line(1, 40, 52, "我來聯絡通路廠商，明天回報進度。"),
      new Summarizer.Line(0, 52, 64, "包裝設計還沒決定，要再討論嗎？"),
      new Summarizer.Line(1, 64, 76, "代言人選待確認，目前還不確定。"),
      new Summarizer.Line(0, 76, 88, "行銷預算主要花在社群廣告，社群廣告的成效需要追蹤。"),
      new Summarizer.Line(1, 88, 96, "嗯。"),
      new Summarizer.Line(1, 96, 108, "新產品上市後第一週要辦體驗活動，體驗活動地點還在找。"),
      new Summarizer.Line(0, 108, 118, "記得把會議資料寄給大家。"));
    String s = Summarizer.summarize(lines);
    System.out.println(s);
    System.out.println("----");
    // order
    check(s.indexOf("摘要：") == 0, "summary first");
    check(s.indexOf("決議：") > s.indexOf("摘要："), "decisions after summary");
    check(s.indexOf("待辦事項：") > s.indexOf("決議："), "actions after decisions");
    check(s.indexOf("未決事項：") > s.indexOf("待辦事項："), "unresolved after actions");
    check(s.indexOf("說話者統計：") > s.indexOf("未決事項："), "stats last");
    check(!s.contains("可能待辦"), "no 可能待辦");
    // classification
    String dec = section(s, "決議：", "待辦事項：");
    String act = section(s, "待辦事項：", "未決事項：");
    String un = section(s, "未決事項：", "討論重點：");
    if (un.isEmpty()) un = section(s, "未決事項：", "關鍵詞：");
    if (un.isEmpty()) un = section(s, "未決事項：", "說話者統計：");
    check(dec.contains("下個月十五號上市"), "decision captured");
    check(act.contains("小明") && act.contains("負責人：小明"), "owner 小明");
    check(act.contains("期限：下週五前"), "deadline 下週五前");
    check(act.contains("負責人：說話者 2（我）"), "owner 我 = speaker2");
    check(act.contains("期限：明天"), "deadline 明天");
    check(act.contains("負責人：未指定") && act.contains("期限：未指定"), "unknown owner/deadline marked");
    check(act.contains("[00:28]"), "action timestamp");
    check(un.contains("包裝設計還沒決定"), "unresolved 還沒決定");
    check(un.contains("代言人選待確認"), "unresolved 待確認");
    // mutual exclusion: decision sentence not in actions/unresolved etc.
    check(!act.contains("下個月十五號上市") && !un.contains("下個月十五號上市"), "decision exclusive");
    check(!dec.contains("整理行銷預算表") && !un.contains("整理行銷預算表"), "action exclusive");
    check(!dec.contains("包裝設計") && !act.contains("包裝設計"), "unresolved exclusive");
    // filler filtered, stats
    check(s.contains("說話者統計：2 人"), "stats 2 speakers");
    // empty sections omitted
    String s2 = Summarizer.summarize(Arrays.asList(
      new Summarizer.Line(0, 0, 10, "今天天氣很好，我們去公園散步聊天。"),
      new Summarizer.Line(1, 10, 20, "公園的花開得很漂亮，散步很舒服。")));
    System.out.println(s2);
    check(!s2.contains("決議：") && !s2.contains("待辦事項：") && !s2.contains("未決事項："), "empty sections omitted");
    System.out.println("OK");
  }
}
