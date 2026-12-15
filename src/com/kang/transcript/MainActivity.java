package com.kang.transcript;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.*;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.OpenableColumns;
import android.text.Spannable;
import android.text.SpannableStringBuilder;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.graphics.Typeface;
import android.view.*;
import android.widget.*;

import com.k2fsa.sherpa.onnx.*;

import java.io.*;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream;

public class MainActivity extends Activity {
private static final int REQ_PICK = 1, REQ_SAVE = 2, REQ_MIC = 3;
private final Handler ui = new Handler(Looper.getMainLooper());
private TextView status, result;
private ScrollView resultScroll;
private ProgressBar progress;
private Button btnModel, btnPick, btnRecord, btnStart, btnSummary, btnCopy, btnShare, btnSave;
private Spinner spLang, spSpeakers;
private LinearLayout controls;
private Button btnToggleControls;
private boolean controlsCollapsed = false;
private String diagText = "";
private Uri pickedUri;
private String pickedName = "";
private final AtomicBoolean busy = new AtomicBoolean(false);
private volatile boolean recording = false;
private Thread recordThread;
private File recordFile;
private final List<Summarizer.Line> lines = new ArrayList<>();
private String summaryText = "";
private HistoryStore history;
private AnalysisCache.Store cacheStore;
private volatile String pickedHash = "";
private volatile Uri pickedHashUri;
private HistoryStore.Record currentRecord;
private String currentSourceName = "";
private S2TConverter s2t;
private volatile String stageName = "";
private volatile long pickedDurationMs = -1; // metadata estimate, corrected after decode
private volatile boolean transcribing = false;
private volatile long transcribeStartMs = 0; // SystemClock.elapsedRealtime
private volatile String statusBase = "";
private final Runnable elapsedTicker = new Runnable() {
public void run() {
if (!transcribing) return;
renderStatus();
ui.postDelayed(this, 1000);
}
};
private long elapsedNowMs() {
return transcribing ? Math.max(0, SystemClock.elapsedRealtime() - transcribeStartMs) : -1;
}

private static class ModelFile {
String name, url; long size;
ModelFile(String n, String u, long s) { name=n; url=u; size=s;}
}
private static final ModelFile[] MODELS = {
new ModelFile("sense-voice-int8.onnx",
"https://huggingface.co/csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17/resolve/main/model.int8.onnx", 239233841L),
new ModelFile("tokens.txt",
"https://huggingface.co/csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17/resolve/main/tokens.txt", 315894L),
new ModelFile("silero_vad.onnx",
"https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/silero_vad.onnx", 643854L),
new ModelFile("pyannote-segmentation.onnx",
"https://huggingface.co/csukuangfj/sherpa-onnx-pyannote-segmentation-3-0/resolve/main/model.onnx", 5992913L),
new ModelFile("punct-ct-transformer-int8.onnx",
"https://github.com/k2-fsa/sherpa-onnx/releases/download/punctuation-models/sherpa-onnx-punct-ct-transformer-zh-en-vocab272727-2024-04-12-int8.tar.bz2", 64717756L),
new ModelFile("campplus-zh-en.onnx",
"https://github.com/k2-fsa/sherpa-onnx/releases/download/speaker-recongition-models/3dspeaker_speech_campplus_sv_zh_en_16k-common_advanced.onnx", 28281165L),
};

private File modelDir() { File d = new File(getFilesDir(), "models"); d.mkdirs(); return d;}
private boolean modelReady(ModelFile m) {
File f = new File(modelDir(), m.name);
if (m.name.startsWith("punct-")) return f.exists() && f.length() > 60000000L;
return f.exists() && f.length() >= m.size * 0.98;
}
private boolean modelsReady() {
for (ModelFile m: MODELS) if (!modelReady(m)) return false;
return true;
}
private long modelsMissingBytes() {
long t = 0;
for (ModelFile m: MODELS) if (!modelReady(m)) t += m.size;
return t;
}
private long modelsTotal() { long t=0; for (ModelFile m: MODELS) t+=m.size; return t;}

@Override protected void onCreate(Bundle b) {
super.onCreate(b);
getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
try {
s2t = S2TConverter.parse(new InputStreamReader(getAssets().open("s2t.txt"), "UTF-8"));
} catch (Exception ignored) {}
history = new HistoryStore(new File(getFilesDir(), "history"));
cacheStore = new AnalysisCache.Store(new File(getFilesDir(), "cache"));
installCrashLogger();
buildUi();
refreshModelStatus();
loadLatestHistory();
}

private TextView tv(String s, float sp, boolean bold) {
TextView t = new TextView(this);
t.setText(s); t.setTextSize(sp);
if (bold) t.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
t.setTextColor(Color.rgb(30, 50, 80));
return t;
}
private Button btn(String s) {
Button b = new Button(this);
b.setText(s); b.setAllCaps(false);
return b;
}

private void buildUi() {
LinearLayout root = new LinearLayout(this);
root.setOrientation(LinearLayout.VERTICAL);
root.setPadding(dp(14), dp(8), dp(14), dp(8));
root.setBackgroundColor(Color.rgb(232, 243, 252));

// Title and subtitle stacked vertically: side-by-side squeezed
// 「聽說成文」into two lines on Kang's phone.
LinearLayout titleRow = new LinearLayout(this);
titleRow.setGravity(Gravity.CENTER_VERTICAL);
TextView title = tv("聽說成文", 22, true);
title.setSingleLine(true);
titleRow.addView(title);
TextView sub = tv("  Transcript v1.0 (Changelog) (授權)", 11, false);
sub.setSingleLine(true);
sub.setTextColor(Color.GRAY);
sub.setOnClickListener(v -> showChangelogLicense());
titleRow.addView(sub, new LinearLayout.LayoutParams(0, -2, 1));
root.addView(titleRow);

// One-line status: completion/diagnostic detail must not eat the
// transcript area (Kang's vc13 screenshot left ~3 lines visible).
// Full speaker diagnostic lives in the summary dialog instead.
status = tv("", 13, false);
status.setSingleLine(true);
status.setEllipsize(android.text.TextUtils.TruncateAt.END);
status.setPadding(0, dp(4), 0, dp(2));
root.addView(status);
progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
progress.setMax(100); progress.setVisibility(View.GONE);
root.addView(progress);

btnToggleControls = btn("收合設定 ▴");
btnToggleControls.setTextSize(13);
btnToggleControls.setOnClickListener(v -> setControlsCollapsed(!controlsCollapsed));
root.addView(btnToggleControls, new LinearLayout.LayoutParams(-1, dp(40)));
controls = new LinearLayout(this);
controls.setOrientation(LinearLayout.VERTICAL);
root.addView(controls);
btnModel = btn("下載辨識模型（只需一次）");
btnModel.setOnClickListener(v -> downloadModels());
controls.addView(btnModel);

LinearLayout row1 = new LinearLayout(this);
btnPick = btn("選錄音檔");
btnPick.setOnClickListener(v -> pickFile());
btnRecord = btn("開始錄音");
btnRecord.setOnClickListener(v -> toggleRecord());
row1.addView(btnPick, new LinearLayout.LayoutParams(0, -2, 1));
row1.addView(btnRecord, new LinearLayout.LayoutParams(0, -2, 1));
controls.addView(row1);

LinearLayout row2 = new LinearLayout(this);
row2.setGravity(Gravity.CENTER_VERTICAL);
row2.addView(tv("語言 ", 14, false));
spLang = new Spinner(this);
spLang.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item,
new String[]{"自動（中英混講）", "中文", "English"}));
row2.addView(spLang, new LinearLayout.LayoutParams(0, -2, 1));
row2.addView(tv(" 說話者 ", 14, false));
spSpeakers = new Spinner(this);
spSpeakers.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item,
new String[]{"自動判斷", "1 人", "2 人", "3 人", "4 人", "5 人", "6 人"}));
row2.addView(spSpeakers, new LinearLayout.LayoutParams(0, -2, 1));
controls.addView(row2);

btnStart = btn("開始轉逐字稿");
btnStart.setTextSize(17);
btnStart.setOnClickListener(v -> startTranscribe());
controls.addView(btnStart, new LinearLayout.LayoutParams(-1, dp(48)));

LinearLayout row3 = new LinearLayout(this);
btnSummary = btn("看摘要");
btnSummary.setOnClickListener(v -> showSummary());
btnCopy = btn("複製");
btnCopy.setOnClickListener(v -> copyAll());
btnShare = btn("分享");
btnShare.setOnClickListener(v -> shareAll());
btnSave = btn("存文字檔");
btnSave.setOnClickListener(v -> saveFile());
for (Button b : new Button[]{btnSummary, btnCopy, btnShare, btnSave}) {
b.setSingleLine(true);
b.setPadding(dp(4), 0, dp(4), 0);
b.setAutoSizeTextTypeUniformWithConfiguration(10, 16, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
}
row3.addView(btnSummary, new LinearLayout.LayoutParams(0, dp(44), 1));
row3.addView(btnCopy, new LinearLayout.LayoutParams(0, dp(44), 1));
row3.addView(btnShare, new LinearLayout.LayoutParams(0, dp(44), 1));
row3.addView(btnSave, new LinearLayout.LayoutParams(0, dp(44), 1.25f));
root.addView(row3);
LinearLayout row4 = new LinearLayout(this);
Button btnHistory = btn("歷史逐字稿");
btnHistory.setOnClickListener(v -> showHistory());
row4.addView(btnHistory, new LinearLayout.LayoutParams(0, dp(44), 1.4f));
Button close = btn("關閉軟體");
close.setOnClickListener(v -> finish());
row4.addView(close, new LinearLayout.LayoutParams(0, dp(44), 1));
root.addView(row4);

result = tv("轉好的逐字稿會顯示在這裡。", 15, false);
result.setTextColor(Color.BLACK);
result.setBackgroundColor(Color.WHITE);
result.setPadding(dp(10), dp(10), dp(10), dp(10));
// Conservative layout (vc12 crash fix): no nested scrolling, no
// movement method, no touch interception. The transcript lives in
// its own plain ScrollView taking the remaining screen height.
resultScroll = new ScrollView(this);
resultScroll.setBackgroundColor(Color.WHITE);
resultScroll.setVerticalScrollBarEnabled(true);
resultScroll.setScrollbarFadingEnabled(false);
resultScroll.addView(result, new ScrollView.LayoutParams(-1, -2));
LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(-1, 0, 1);
rp.topMargin = dp(6);
root.addView(resultScroll, rp);

setContentView(root);
}
private int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density);}
private void setControlsCollapsed(boolean collapsed) {
controlsCollapsed = collapsed;
ui.post(() -> {
if (controls != null) controls.setVisibility(collapsed ? View.GONE : View.VISIBLE);
if (btnToggleControls != null)
btnToggleControls.setText(collapsed ? "選錄音檔／設定 ▾" : "收合設定 ▴");
});
}
// setText resets scroll to top; preserve reading position during
// live updates, and follow the bottom only if already there.
private void setResultText(CharSequence cs) {
try {
final int y = resultScroll == null ? 0 : resultScroll.getScrollY();
final boolean atBottom = y > 0 && resultScroll != null
&& !resultScroll.canScrollVertically(1);
result.setText(cs);
if (resultScroll != null) resultScroll.post(() -> {
try {
int max = Math.max(0, result.getHeight() - resultScroll.getHeight());
resultScroll.scrollTo(0, atBottom ? max : Math.min(y, max));
} catch (Throwable ignored) {}
});
} catch (Throwable ignored) {}
}

private void setStatus(String s) { statusBase = s; renderStatus(); }
private void renderStatus() {
final String base = statusBase;
final long el = elapsedNowMs();
ui.post(() -> status.setText(el >= 0
? base + "｜已花費 " + Durations.formatMs(el) : base));
}
private void showProgress(int p) {
ui.post(() -> {
if (p < 0) progress.setVisibility(View.GONE);
else { progress.setVisibility(View.VISIBLE); progress.setProgress(p);}
});
}
private void refreshModelStatus() {
if (modelsReady()) {
setStatus("模型已就緒，選錄音檔或直接錄音就可以開始。");
btnModel.setVisibility(View.GONE);
} else {
long missMb = Math.max(1, modelsMissingBytes() / 1048576);
setStatus("還需要下載模型約 " + missMb + " MB（建議用 Wi-Fi），之後完全離線。");
btnModel.setText("下載模型（約 " + missMb + " MB，只需一次）");
btnModel.setVisibility(View.VISIBLE);
setControlsCollapsed(false);
}
}

// ---------- model download ----------
private void downloadModels() {
if (!busy.compareAndSet(false, true)) return;
new Thread(() -> {
try {
long total = modelsTotal(), doneBase = 0;
for (ModelFile m: MODELS) {
File dst = new File(modelDir(), m.name);
if (modelReady(m)) { doneBase += m.size; continue;}
File part = new File(modelDir(), m.name + ".part");
long have = part.exists()? part.length(): 0;
HttpURLConnection c = (HttpURLConnection) new URL(m.url).openConnection();
c.setConnectTimeout(20000); c.setReadTimeout(60000);
if (have > 0) c.setRequestProperty("Range", "bytes=" + have + "-");
c.connect();
int code = c.getResponseCode();
if (code!= 200 && code!= 206) throw new IOException("下載失敗 HTTP " + code + "：" + m.name);
boolean append = code == 206 && have > 0;
if (!append) have = 0;
InputStream in = new BufferedInputStream(c.getInputStream(), 1 << 16);
OutputStream out = new BufferedOutputStream(new FileOutputStream(part, append), 1 << 16);
byte[] buf = new byte[1 << 16]; int r; long got = have;
final long base = doneBase;
while ((r = in.read(buf)) >= 0) {
out.write(buf, 0, r); got += r;
int pct = (int) ((base + got) * 100 / total);
showProgress(pct);
setStatus("下載模型中… " + pct + "%（" + ((base + got) / 1048576) + " / " + (total / 1048576) + " MB）");
}
out.close(); in.close(); c.disconnect();
if (part.length() < m.size * 0.98) throw new IOException("下載不完整：" + m.name + "，再按一次會接續下載");
if (m.name.startsWith("punct-")) {
setStatus("解壓標點模型中…");
extractPunctModel(part, dst);
part.delete();
} else {
if (dst.exists()) dst.delete();
if (!part.renameTo(dst)) throw new IOException("存檔失敗：" + m.name);
}
doneBase += m.size;
}
showProgress(-1);
ui.post(this::refreshModelStatus);
} catch (Exception e) {
showProgress(-1);
setStatus("下載失敗：" + e.getMessage() + "（再按一次會接續下載）");
} finally { busy.set(false);}
}).start();
}

private void extractPunctModel(File tarBz2, File dst) throws IOException {
File tmp = new File(modelDir(), dst.getName() + ".tmp");
boolean found = false;
try (InputStream fin = new BufferedInputStream(new FileInputStream(tarBz2), 1 << 16);
TarArchiveInputStream tar = new TarArchiveInputStream(new BZip2CompressorInputStream(fin))) {
TarArchiveEntry e;
while ((e = tar.getNextTarEntry()) != null) {
if (e.getName().endsWith("model.int8.onnx")) {
try (OutputStream out = new BufferedOutputStream(new FileOutputStream(tmp), 1 << 16)) {
byte[] buf = new byte[1 << 16]; int r;
while ((r = tar.read(buf)) >= 0) out.write(buf, 0, r);
}
found = true; break;
}
}
}
if (!found || tmp.length() < 60000000L) { tmp.delete(); throw new IOException("標點模型解壓失敗，再按一次下載"); }
if (dst.exists()) dst.delete();
if (!tmp.renameTo(dst)) throw new IOException("標點模型存檔失敗");
}

// ---------- history ----------
private void installCrashLogger() {
final Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
Thread.setDefaultUncaughtExceptionHandler((t, e) -> {
try {
File f = new File(getFilesDir(), "crash.log");
try (FileOutputStream out = new FileOutputStream(f)) {
String head = "time=" + System.currentTimeMillis() + "\nstage=" + stageName + "\n";
out.write(head.getBytes("UTF-8"));
PrintWriter pw = new PrintWriter(out);
e.printStackTrace(pw); pw.flush();
out.getFD().sync();
}
} catch (Throwable ignored) {}
if (prev != null) prev.uncaughtException(t, e);
});
}
private String consumeCrashStage() {
try {
File f = new File(getFilesDir(), "crash.log");
if (!f.exists()) return null;
String stage = "";
try (BufferedReader br = new BufferedReader(new InputStreamReader(
new FileInputStream(f), "UTF-8"))) {
String line;
while ((line = br.readLine()) != null)
if (line.startsWith("stage=")) stage = line.substring(6);
}
f.delete();
return stage;
} catch (Exception e) { return null; }
}
private void loadLatestHistory() {
try {
HistoryStore.Record newest = history.newest();
HistoryStore.Record content = history.latestWithContent();
String crashStage = consumeCrashStage();
boolean interrupted = newest != null && "running".equals(newest.state);
if (interrupted) {
// Previous job never reached done/failed: process was killed or
// crashed mid-job. Mark it so the message shows once, keep stage.
newest.state = "interrupted";
newest.finished = false;
try { history.save(newest); } catch (Exception ignored) {}
}
if (content != null) applyRecord(content, true);
else if (newest != null) applyRecord(newest, true);
if (interrupted) {
String st = newest.stage == null || newest.stage.isEmpty()
? (crashStage == null || crashStage.isEmpty() ? "處理" : crashStage)
: newest.stage;
setStatus("上次處理中斷在「" + st + "」，已完成部分在歷史逐字稿"
+ (newest.lines.isEmpty() ? "（那次還沒轉出內容）" : "") + "。");
if (content == null)
setResultText("上次處理中斷在「" + st + "」，還沒轉出內容。\n\n來源："
+ newest.sourceName + "\n可以重新開始轉一次。");
} else if (crashStage != null) {
setStatus("上次軟體異常結束（階段：" + (crashStage.isEmpty() ? "未知" : crashStage)
+ "），已完成部分在歷史逐字稿。");
}
} catch (Throwable ignored) {}
}
private void applyRecord(HistoryStore.Record r, boolean fromStartup) {
currentRecord = r;
synchronized (lines) {
lines.clear(); lines.addAll(r.lines);
summaryText = r.summary == null ? "" : r.summary;
if (summaryText.isEmpty() && !lines.isEmpty()) summaryText = Summarizer.summarize(lines);
}
currentSourceName = r.sourceName == null ? "" : r.sourceName;
pickedName = currentSourceName;
setResultText(transcriptStyled());
if (!r.lines.isEmpty()) setControlsCollapsed(true);
String when = new java.text.SimpleDateFormat("MM/dd HH:mm", Locale.US).format(new java.util.Date(r.createdAt));
String dur = Durations.header(r.sourceDurationMs, r.elapsedMs);
setStatus((fromStartup ? "已載入上次逐字稿 " : "已開啟歷史逐字稿 ") + when
+ (r.finished ? "" : "（未完成）")
+ (dur.isEmpty() ? "" : "｜" + dur));
}
private void saveCurrentRecord(boolean finished) {
try {
if (currentRecord == null) return;
synchronized (lines) {
currentRecord.lines = new ArrayList<>(lines);
}
currentRecord.summary = summaryText;
currentRecord.finished = finished;
long el = elapsedNowMs();
if (el >= 0) currentRecord.elapsedMs = el;
history.save(currentRecord);
} catch (Exception ignored) {}
}
private void showHistory() {
List<HistoryStore.Record> tmpRecs;
try { tmpRecs = history.list(); } catch (Exception e) { tmpRecs = new ArrayList<>(); }
final List<HistoryStore.Record> recs = tmpRecs;
if (recs.isEmpty()) { setStatus("還沒有歷史逐字稿。"); return; }
String[] items = new String[recs.size()];
java.text.SimpleDateFormat fmt = new java.text.SimpleDateFormat("yyyy/MM/dd HH:mm", Locale.US);
for (int i = 0; i < recs.size(); i++) {
HistoryStore.Record r = recs.get(i);
Set<Integer> spk = new HashSet<>();
for (Summarizer.Line l : r.lines) spk.add(l.speaker);
String dur = Durations.header(r.sourceDurationMs, r.elapsedMs);
items[i] = fmt.format(new java.util.Date(r.createdAt)) + "  "
+ (r.sourceName == null || r.sourceName.isEmpty() ? "（錄音）" : r.sourceName)
+ "\n" + r.lines.size() + " 段、" + spk.size() + " 位說話者"
+ (r.finished ? "" : "（未完成"
+ (r.stage == null || r.stage.isEmpty() ? "" : "，中斷在「" + r.stage + "」") + "）")
+ (dur.isEmpty() ? "" : "\n" + dur);
}
ListView lv = new ListView(this);
lv.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_list_item_1, items));
AlertDialog dlg = new AlertDialog.Builder(this)
.setTitle("歷史逐字稿（點開開啟，長按刪除）")
.setView(lv)
.setNeutralButton("全部清除", null)
.setNegativeButton("關閉", null)
.create();
dlg.setOnShowListener(d -> dlg.getButton(AlertDialog.BUTTON_NEUTRAL)
.setOnClickListener(v -> confirmClearHistory(recs, dlg)));
lv.setOnItemClickListener((parent, view, pos, id) -> { applyRecord(recs.get(pos), false); dlg.dismiss(); });
lv.setOnItemLongClickListener((parent, view, pos, id) -> {
HistoryStore.Record r = recs.get(pos);
new AlertDialog.Builder(this)
.setTitle("刪除這筆逐字稿？")
.setMessage(items[pos])
.setPositiveButton("刪除", (d, w) -> {
if (isRunningRecord(r.id)) { setStatus("正在轉譯的這筆不能刪除，等轉完再刪。"); return; }
history.delete(r.id); deleteCacheIfOrphan(r.cacheHash); dlg.dismiss();
if (currentRecord != null && r.id.equals(currentRecord.id)) clearDisplayedRecord();
setStatus("已刪除一筆歷史逐字稿。"); })
.setNegativeButton("取消", null)
.show();
return true;
});
dlg.show();
}

private long querySize(Uri uri) {
try (android.database.Cursor c = getContentResolver().query(uri, null, null, null, null)) {
if (c != null && c.moveToFirst()) {
int i = c.getColumnIndex(OpenableColumns.SIZE);
if (i >= 0 && !c.isNull(i)) return c.getLong(i);
}
} catch (Exception ignored) {}
return -1;
}
private String computeHash(Uri uri, AnalysisCache.HashProgress progress) throws Exception {
InputStream in = getContentResolver().openInputStream(uri);
if (in == null) throw new IOException("無法開啟檔案");
return AnalysisCache.hashStream(in, querySize(uri), progress);
}
/** Delete a cache entry once no remaining history record uses it. */
private void deleteCacheIfOrphan(String hash) {
if (hash == null || hash.isEmpty() || cacheStore == null) return;
try {
for (HistoryStore.Record r : history.list())
if (hash.equals(r.cacheHash)) return;
} catch (Exception ignored) {}
cacheStore.delete(hash);
}
private boolean isRunningRecord(String id) {
return transcribing && currentRecord != null && id != null
&& id.equals(currentRecord.id);
}
private void clearDisplayedRecord() {
currentRecord = null;
synchronized (lines) { lines.clear(); summaryText = ""; }
diagText = "";
currentSourceName = "";
setResultText("轉好的逐字稿會顯示在這裡。");
}
private void confirmClearHistory(List<HistoryStore.Record> recs, AlertDialog listDlg) {
// Re-list at click time; the job running right now is excluded so
// clearing can never destroy an in-progress transcription.
List<HistoryStore.Record> now;
try { now = history.list(); } catch (Exception e) { now = recs; }
Set<String> keep = new HashSet<>();
for (HistoryStore.Record r : now) if (isRunningRecord(r.id)) keep.add(r.id);
int deletable = 0;
for (HistoryStore.Record r : now) if (!keep.contains(r.id)) deletable++;
if (deletable == 0) {
setStatus(keep.isEmpty() ? "還沒有歷史逐字稿。"
: "只有正在轉譯的這筆，轉完才能清除。");
return;
}
final int count = deletable;
final List<HistoryStore.Record> nowF = now;
new AlertDialog.Builder(this)
.setTitle("清除全部歷史逐字稿？")
.setMessage("將清除 " + count + " 筆歷史逐字稿，清除後無法復原。"
+ (keep.isEmpty() ? "" : "\n正在轉譯的這筆會保留。"))
.setPositiveButton("全部清除", (d, w) -> {
boolean shownDeleted = currentRecord != null && !keep.contains(currentRecord.id);
Set<String> goneHashes = new HashSet<>();
for (HistoryStore.Record r : nowF) if (!keep.contains(r.id)
&& r.cacheHash != null && !r.cacheHash.isEmpty()) goneHashes.add(r.cacheHash);
int deleted = history.clearAllExcept(keep);
for (String h : goneHashes) deleteCacheIfOrphan(h);
listDlg.dismiss();
if (shownDeleted) clearDisplayedRecord();
setStatus("已清除 " + deleted + " 筆歷史逐字稿。"
+ (keep.isEmpty() ? "" : "正在轉譯的這筆已保留。"));
})
.setNegativeButton("取消", null)
.show();
}

// ---------- pick / record ----------
private void pickFile() {
Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
i.setType("audio/*");
i.addCategory(Intent.CATEGORY_OPENABLE);
startActivityForResult(i, REQ_PICK);
}
@Override protected void onActivityResult(int req, int res, Intent data) {
super.onActivityResult(req, res, data);
if (res!= RESULT_OK || data == null) return;
if (req == REQ_PICK && data.getData()!= null) {
pickedUri = data.getData();
pickedName = queryName(pickedUri);
try { getContentResolver().takePersistableUriPermission(pickedUri, Intent.FLAG_GRANT_READ_URI_PERMISSION);}
catch (Exception ignored) {}
pickedDurationMs = -1;
pickedHash = ""; pickedHashUri = null;
final Uri picked = pickedUri;
final String name = pickedName;
setStatus("已選：" + name + "，解析來源時長中…");
new Thread(() -> {
long dur = probeDurationMs(picked);
// Hash now (streaming, background) so starting transcription can
// check the analysis cache without re-reading the file first.
String hash = "";
try { hash = computeHash(picked, null); } catch (Exception ignored) {}
if (pickedUri != picked) return;
pickedDurationMs = dur;
pickedHash = hash; pickedHashUri = picked;
boolean cached = !hash.isEmpty() && cacheStore.load(hash) != null;
setStatus("已選：" + name
+ (dur >= 0 ? "（來源時長 " + Durations.formatMs(dur) + "）" : "（來源時長未知，轉譯時解析）")
+ (cached ? "，這支之前分析過，會使用快取" : "")
+ "，按「開始轉逐字稿」。");
}).start();
} else if (req == REQ_SAVE && data.getData()!= null) {
new Thread(() -> {
try {
OutputStream out = getContentResolver().openOutputStream(data.getData());
out.write(fullText().getBytes("UTF-8")); out.close();
setStatus("已存成文字檔。");
} catch (Exception e) { setStatus("存檔失敗：" + e.getMessage());}
}).start();
}
}
private String queryName(Uri uri) {
try (android.database.Cursor c = getContentResolver().query(uri, null, null, null, null)) {
if (c!= null && c.moveToFirst()) {
int i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
if (i >= 0) return c.getString(i);
}
} catch (Exception ignored) {}
return uri.getLastPathSegment();
}

private long probeDurationMs(Uri uri) {
android.media.MediaMetadataRetriever mmr = new android.media.MediaMetadataRetriever();
try {
mmr.setDataSource(this, uri);
String d = mmr.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION);
if (d != null) { long v = Long.parseLong(d); if (v > 0) return v; }
} catch (Exception ignored) {
} finally { try { mmr.release(); } catch (Exception ignored) {} }
return -1;
}
private void toggleRecord() {
if (recording) { recording = false; return;}
if (checkSelfPermission(Manifest.permission.RECORD_AUDIO)!= PackageManager.PERMISSION_GRANTED) {
requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_MIC);
return;
}
startRecord();
}
@Override public void onRequestPermissionsResult(int req, String[] p, int[] g) {
if (req == REQ_MIC && g.length > 0 && g[0] == PackageManager.PERMISSION_GRANTED) startRecord();
else if (req == REQ_MIC) setStatus("沒有麥克風權限，無法錄音。");
}
private void startRecord() {
recordFile = new File(getCacheDir(), "record-" + System.currentTimeMillis() + ".wav");
recording = true;
btnRecord.setText("停止錄音");
setStatus("錄音中…講完按「停止錄音」。");
recordThread = new Thread(() -> {
int rate = 16000;
int minBuf = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
AudioRecord ar = new AudioRecord(MediaRecorder.AudioSource.MIC, rate,
AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, Math.max(minBuf, 32768));
long dataBytes = 0;
try {
RandomAccessFile raf = new RandomAccessFile(recordFile, "rw");
raf.write(new byte[44]);
ar.startRecording();
byte[] buf = new byte[8192];
while (recording) {
int r = ar.read(buf, 0, buf.length);
if (r > 0) { raf.write(buf, 0, r); dataBytes += r;}
}
ar.stop(); ar.release();
raf.seek(0);
writeWavHeader(raf, rate, dataBytes);
raf.close();
final long durMs = dataBytes / 32; // 16kHz mono 16-bit = 32 bytes/ms
final File rec = recordFile;
String hash = "";
try { hash = computeHash(Uri.fromFile(rec), null); } catch (Exception ignored) {}
final String recHash = hash;
ui.post(() -> {
btnRecord.setText("開始錄音");
pickedUri = Uri.fromFile(rec);
pickedName = rec.getName();
pickedDurationMs = durMs;
pickedHash = recHash; pickedHashUri = pickedUri;
setStatus("錄音完成（來源時長 " + Durations.formatMs(durMs) + "），按「開始轉逐字稿」。");
});
} catch (Exception e) {
ui.post(() -> { btnRecord.setText("開始錄音"); setStatus("錄音失敗：" + e.getMessage());});
}
});
recordThread.start();
}
private void writeWavHeader(RandomAccessFile raf, int rate, long dataBytes) throws IOException {
raf.writeBytes("RIFF"); writeLe32(raf, 36 + dataBytes); raf.writeBytes("WAVEfmt ");
writeLe32(raf, 16); writeLe16(raf, 1); writeLe16(raf, 1);
writeLe32(raf, rate); writeLe32(raf, rate * 2); writeLe16(raf, 2); writeLe16(raf, 16);
raf.writeBytes("data"); writeLe32(raf, dataBytes);
}
private void writeLe32(RandomAccessFile r, long v) throws IOException {
r.write((int) v & 0xff); r.write((int) (v >> 8) & 0xff); r.write((int) (v >> 16) & 0xff); r.write((int) (v >> 24) & 0xff);
}
private void writeLe16(RandomAccessFile r, int v) throws IOException {
r.write(v & 0xff); r.write((v >> 8) & 0xff);
}

// ---------- transcribe ----------
private void startTranscribe() {
if (!modelsReady()) { setStatus("先下載模型才能開始。"); return;}
if (pickedUri == null) { setStatus("先選錄音檔，或先錄音。"); return;}
if (!busy.compareAndSet(false, true)) return;
final Uri uri = pickedUri;
final String preHash = (pickedHashUri != null && pickedHashUri.equals(uri))
? pickedHash : "";
final int langIdx = spLang.getSelectedItemPosition();
final int spkIdx = spSpeakers.getSelectedItemPosition();
lines.clear(); summaryText = "";
currentSourceName = pickedName;
currentRecord = new HistoryStore.Record();
currentRecord.createdAt = System.currentTimeMillis();
currentRecord.id = String.valueOf(currentRecord.createdAt);
currentRecord.sourceName = currentSourceName;
currentRecord.finished = false;
currentRecord.sourceDurationMs = pickedDurationMs;
currentRecord.elapsedMs = 0;
currentRecord.state = "running";
currentRecord.stage = "準備中";
transcribeStartMs = SystemClock.elapsedRealtime();
transcribing = true;
// Record exists from the very start: a kill in decode/VAD/diarization
// (before any transcript line) must still leave a visible history entry.
saveCurrentRecord(false);
TranscribeService.stageText = "準備中";
TranscribeService.startElapsedMs = transcribeStartMs;
try {
if (android.os.Build.VERSION.SDK_INT >= 33
&& checkSelfPermission("android.permission.POST_NOTIFICATIONS")
!= PackageManager.PERMISSION_GRANTED)
requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 4);
Intent svc = new Intent(this, TranscribeService.class);
if (android.os.Build.VERSION.SDK_INT >= 26) startForegroundService(svc);
else startService(svc);
} catch (Throwable ignored) {}
ui.removeCallbacks(elapsedTicker);
ui.postDelayed(elapsedTicker, 1000);
setControlsCollapsed(true);
ui.post(() -> setResultText("處理中…"));
new Thread(() -> {
long t0 = transcribeStartMs;
OfflineRecognizer recognizer = null;
OfflinePunctuation punctuation = null;
OfflineSpeakerDiarization diarization = null;
SpeakerEmbeddingExtractor embExtractor = null;
Vad vad = null;
File pcm = new File(getCacheDir(), "pcm-" + System.currentTimeMillis() + ".raw");
try {
// Analysis cache: identify the file by content hash. A hit skips
// decode/VAD/diarization/embeddings (and ASR too, unless the
// language changed). Summary is recomputed either way.
String fileHash = preHash;
if (fileHash == null || fileHash.isEmpty()) {
updateStage("辨識檔案");
setStatus("辨識檔案中…");
try {
fileHash = computeHash(uri, pct -> {
showProgress(pct); setStatus("辨識檔案中… " + pct + "%");
});
} catch (Exception ignored) { fileHash = ""; }
showProgress(-1);
}
currentRecord.cacheHash = fileHash == null ? "" : fileHash;
saveCurrentRecord(false);
AnalysisCache cache = (fileHash == null || fileHash.isEmpty())
? null : cacheStore.load(fileHash);
AnalysisCache.Plan plan = AnalysisCache.decide(cache, langIdx, spkIdx);
if (plan == AnalysisCache.Plan.INSTANT
|| plan == AnalysisCache.Plan.RECLUSTER) {
finishFromCache(cache, spkIdx, plan == AnalysisCache.Plan.RECLUSTER, t0);
return;
}
boolean reuseAnalysis = plan == AnalysisCache.Plan.ASR_ONLY;
List<Long> segStarts; List<Integer> segLens;
List<double[]> diarTimes; List<double[]> units;
int[] unitSpeaker; String unitDiag = "";
float[][] embsCache = null;
long totalSamples;
if (reuseAnalysis) {
// Language changed (or ASR never finished): VAD ranges, units and
// voiceprints come from cache; only decode + ASR rerun.
updateStage("讀取音訊");
setStatus("使用快取的切段與聲紋，讀取音訊中…");
totalSamples = AudioDecoder.decodeToPcmFile(this, uri, pcm, pct -> {
showProgress(pct); setStatus("使用快取，讀取音訊中… " + pct + "%");
});
currentRecord.sourceDurationMs = cache.sourceDurationMs > 0
? cache.sourceDurationMs : totalSamples * 1000 / 16000;
saveCurrentRecord(false);
segStarts = cache.segStarts; segLens = cache.segLens;
diarTimes = cache.diarTimes; units = cache.units;
embsCache = cache.embeddings;
unitDiag = cache.unitDiag == null ? "" : cache.unitDiag;
updateStage("分辨說話者");
setStatus("使用快取的聲紋分辨說話者…");
unitSpeaker = assignSpeakers(units, embsCache, spkIdx);
} else {
// Stage 1: decode to PCM temp file (streaming, bounded heap).
updateStage("讀取音訊");
setStatus("讀取音訊中…");
final int[] lastDecodePct = {-1};
totalSamples = AudioDecoder.decodeToPcmFile(this, uri, pcm, pct -> {
if (pct == lastDecodePct[0]) return;
boolean bucket = pct / 10 != lastDecodePct[0] / 10;
lastDecodePct[0] = pct;
showProgress(pct); setStatus("讀取音訊中… " + pct + "%");
if (bucket) saveCurrentRecord(false);
});
currentRecord.sourceDurationMs = totalSamples * 1000 / 16000;
saveCurrentRecord(false);

// Stage 2: VAD streaming over the PCM file, ranges only.
updateStage("切分語音段落");
setStatus("來源時長 " + Durations.formatMs(currentRecord.sourceDurationMs)
+ "，切分語音段落中…");
VadModelConfig vcfg = new VadModelConfig();
SileroVadModelConfig sil = new SileroVadModelConfig();
sil.setModel(new File(modelDir(), "silero_vad.onnx").getAbsolutePath());
sil.setThreshold(0.5f); sil.setMinSilenceDuration(0.5f);
sil.setMinSpeechDuration(0.25f); sil.setWindowSize(512);
sil.setMaxSpeechDuration(25f);
vcfg.setSileroVadModelConfig(sil);
vcfg.setSampleRate(16000); vcfg.setNumThreads(1);
vad = new Vad(null, vcfg);
segStarts = new ArrayList<>();
segLens = new ArrayList<>();
{
long pos = 0;
while (pos < totalSamples) {
int chunkLen = (int) Math.min(16384, totalSamples - pos);
float[] chunk = PcmFile.readRange(pcm, pos, chunkLen);
for (int off = 0; off < chunkLen; off += 512) {
int len = Math.min(512, chunkLen - off);
vad.acceptWaveform(Arrays.copyOfRange(chunk, off, off + len));
while (!vad.empty()) {
SpeechSegment sg = vad.front();
segStarts.add(sg.getStart()); segLens.add(sg.getSamples().length);
vad.pop();
}
}
pos += chunkLen;
}
vad.flush();
while (!vad.empty()) {
SpeechSegment sg = vad.front();
segStarts.add(sg.getStart()); segLens.add(sg.getSamples().length);
vad.pop();
}
}
vad.release(); vad = null;
if (segStarts.isEmpty()) {
for (long off = 0; off < totalSamples; off += 320000) {
segStarts.add(off);
segLens.add((int) Math.min(totalSamples, off + 320000) - (int) off);
}
}

// Stage 3: diarization in 3-minute windows (10 s overlap).
// Previously the whole recording float[] went into
// diarization.processWithCallback at once; native segmentation
// buffers scale with input length and that was the remaining OOM
// suspect after decode was fixed. Window speaker ids are ignored;
// identity comes from global embedding clustering below.
updateStage("分辨說話者");
setStatus("分辨說話者中…");
OfflineSpeakerDiarizationConfig dcfg = new OfflineSpeakerDiarizationConfig();
OfflineSpeakerSegmentationModelConfig seg = new OfflineSpeakerSegmentationModelConfig();
OfflineSpeakerSegmentationPyannoteModelConfig py = new OfflineSpeakerSegmentationPyannoteModelConfig();
py.setModel(new File(modelDir(), "pyannote-segmentation.onnx").getAbsolutePath());
seg.setPyannote(py); seg.setNumThreads(2);
dcfg.setSegmentation(seg);
SpeakerEmbeddingExtractorConfig embCfg = new SpeakerEmbeddingExtractorConfig(new File(modelDir(), "campplus-zh-en.onnx").getAbsolutePath(), 2, false, "cpu");
dcfg.setEmbedding(embCfg);
FastClusteringConfig cl = new FastClusteringConfig();
cl.setNumClusters(-1);
cl.setThreshold(0.5f); // internal ids are ignored; segments only
dcfg.setClustering(cl);
dcfg.setMinDurationOn(0.5f); dcfg.setMinDurationOff(0.5f);
diarization = new OfflineSpeakerDiarization(null, dcfg);
diarTimes = new ArrayList<>(); // {start,end} seconds
final long CORE = 180L * 16000, OVERLAP = 10L * 16000;
int winTotal = (int) Math.max(1, (totalSamples + CORE - 1) / CORE);
int winIdx = 0;
for (long coreStart = 0; coreStart < totalSamples; coreStart += CORE, winIdx++) {
long coreEnd = Math.min(totalSamples, coreStart + CORE);
long readStart = Math.max(0, coreStart - OVERLAP);
long readEnd = Math.min(totalSamples, coreEnd + OVERLAP);
float[] win = PcmFile.readRange(pcm, readStart, (int) (readEnd - readStart));
OfflineSpeakerDiarizationSegment[] ws = diarization.process(win);
win = null;
double coreStartSec = coreStart / 16000.0, coreEndSec = coreEnd / 16000.0;
double readStartSec = readStart / 16000.0;
if (ws != null) for (OfflineSpeakerDiarizationSegment ds : ws) {
double st = readStartSec + ds.getStart(), en = readStartSec + ds.getEnd();
double mid = (st + en) / 2.0;
boolean lastWin = coreEnd >= totalSamples;
if (mid >= coreStartSec && (mid < coreEndSec || lastWin) && en > st)
diarTimes.add(new double[]{st, en});
}
int pct = (winIdx + 1) * 100 / winTotal;
showProgress(pct);
setStatus("分辨說話者中… " + pct + "%（第 " + (winIdx + 1) + "/" + winTotal + " 段）");
saveCurrentRecord(false);
}
diarization.release(); diarization = null;
Collections.sort(diarTimes, (a, b) -> Double.compare(a[0], b[0]));

// Stage 4: chop diarization segments into <=6 s speaker units,
// one embedding per unit, then global clustering across windows.
// (One embedding per whole segment averaged several people into
// one mixture voiceprint; see SpeakerUnits.)
updateStage("分辨說話者");
units = SpeakerUnits.chop(diarTimes, SpeakerUnits.MAX_UNIT_SEC);
if (units.isEmpty()) { // diarization found nothing: fall back to VAD ranges
List<double[]> vadRanges = new ArrayList<>();
for (int i = 0; i < segStarts.size(); i++)
vadRanges.add(new double[]{segStarts.get(i) / 16000.0,
(segStarts.get(i) + segLens.get(i)) / 16000.0});
units = SpeakerUnits.chop(vadRanges, SpeakerUnits.MAX_UNIT_SEC);
}
unitSpeaker = new int[units.size()];
if (!units.isEmpty()) {
embExtractor = new SpeakerEmbeddingExtractor(null, embCfg);
float[][] embs = new float[units.size()][];
double[] unitDur = new double[units.size()];
for (int i = 0; i < units.size(); i++) {
double uSt = units.get(i)[0], uEn = units.get(i)[1];
unitDur[i] = uEn - uSt;
long sOff = (long) (uSt * 16000);
int sLen = (int) Math.min(totalSamples - sOff, (long) ((uEn - uSt) * 16000));
if (sLen < 8000) continue;
try {
OnlineStream st = embExtractor.createStream();
st.acceptWaveform(PcmFile.readRange(pcm, sOff, sLen), 16000);
st.inputFinished();
if (embExtractor.isReady(st)) embs[i] = embExtractor.compute(st);
st.release();
} catch (Throwable ignored) {}
if (i % 50 == 49) {
setStatus("分辨說話者中…（聲紋 " + (i + 1) + "/" + units.size() + "）");
saveCurrentRecord(false);
}
}
embExtractor.release(); embExtractor = null;
embsCache = embs;
// 0.45, not 0.5: desktop quantification (four-speaker file,
// clean + far-field/noise degraded, 6 s units) -- 0.5 merges
// two speakers under degradation, 0.45 keeps them apart.
unitSpeaker = assignSpeakers(units, embs, spkIdx);
// unit-length diagnostic for the completion screenshot
double[] lens = unitDur.clone(); Arrays.sort(lens);
double diarMax = 0;
for (double[] d : diarTimes) diarMax = Math.max(diarMax, d[1] - d[0]);
unitDiag = String.format(Locale.US,
"\n單位 %d 個（長中位 %.1f 秒、最長 %.1f 秒），原始切段 %d 段（最長 %.1f 秒）",
units.size(), lens[lens.length / 2], lens[lens.length - 1],
diarTimes.size(), diarMax);
}
// Persist analysis before ASR: if the job is killed during ASR,
// a rerun still skips decode/VAD/diarization/embeddings.
if (fileHash != null && !fileHash.isEmpty() && embsCache != null) {
AnalysisCache ac = new AnalysisCache();
ac.hash = fileHash; ac.langIdx = -1; ac.spkIdx = spkIdx;
ac.sourceDurationMs = currentRecord.sourceDurationMs;
ac.totalSamples = totalSamples;
ac.segStarts = segStarts; ac.segLens = segLens;
ac.diarTimes = diarTimes; ac.units = units;
ac.embeddings = embsCache; ac.unitSpeaker = unitSpeaker;
ac.unitDiag = unitDiag;
cacheStore.save(ac);
cache = ac;
}
}
final List<double[]> unitsF = units;
final int[] unitSpeakerF = unitSpeaker;
final String unitDiagF = unitDiag;

// Stage 5: ASR per VAD segment, read from PCM file.
updateStage("轉逐字稿");
setStatus("轉逐字稿中…");
OfflineRecognizerConfig rcfg = new OfflineRecognizerConfig();
OfflineModelConfig mcfg = new OfflineModelConfig();
OfflineSenseVoiceModelConfig sv = new OfflineSenseVoiceModelConfig();
sv.setModel(new File(modelDir(), "sense-voice-int8.onnx").getAbsolutePath());
sv.setLanguage(langIdx == 1? "zh": langIdx == 2? "en": "");
sv.setUseInverseTextNormalization(true);
mcfg.setSenseVoice(sv);
mcfg.setTokens(new File(modelDir(), "tokens.txt").getAbsolutePath());
mcfg.setNumThreads(2);
mcfg.setProvider("cpu");
rcfg.setModelConfig(mcfg);
recognizer = new OfflineRecognizer(null, rcfg);
List<Summarizer.Line> rawSegs = new ArrayList<>();
List<AnalysisCache.Piece> cachePieces = new ArrayList<>();
for (int i = 0; i < segStarts.size(); i++) {
long segOff = Math.min(totalSamples, segStarts.get(i));
int segLen = (int) Math.min(segLens.get(i), totalSamples - segOff);
if (segLen <= 0) continue;
double segStart = segOff / 16000.0;
double segEnd = segStart + segLen / 16000.0;
// Cut at speaker-unit boundaries: a turn change inside this VAD
// segment must not be swallowed by majority-speaker assignment.
List<double[]> pieces = SpeakerUnits.asrPieces(segStart, segEnd, unitsF, unitSpeakerF);
for (double[] piece : pieces) {
long sOff = Math.min(totalSamples, (long) (piece[0] * 16000));
int sLen = (int) Math.min(totalSamples - sOff, (long) ((piece[1] - piece[0]) * 16000));
if (sLen <= 0) continue;
float[] segAudio = PcmFile.readRange(pcm, sOff, sLen);
OfflineStream stream = recognizer.createStream();
stream.acceptWaveform(segAudio, 16000);
recognizer.decode(stream);
String raw = recognizer.getResult(stream).getText();
stream.release();
segAudio = null;
if (raw != null && !raw.replaceAll("<\\|[^|]*\\|>", "").trim().isEmpty()) {
int speaker = (int) piece[2];
rawSegs.add(new Summarizer.Line(speaker, piece[0], piece[1], raw));
cachePieces.add(new AnalysisCache.Piece(piece[0], piece[1], raw, ""));
synchronized (lines) { mergeLine(lines, speaker, piece[0], piece[1], cleanText(raw, null)); }
}
}
int pct = (i + 1) * 100 / segStarts.size();
showProgress(pct);
setStatus("轉逐字稿中… " + pct + "%（" + (i + 1) + "/" + segStarts.size() + " 段）");
final CharSequence partial = transcriptStyled();
ui.post(() -> setResultText(partial));
saveCurrentRecord(false);
}
recognizer.release(); recognizer = null;

// Stage 6: punctuation per segment, recognizer already released.
updateStage("加標點");
setStatus("加標點中…");
try {
File pf = new File(modelDir(), "punct-ct-transformer-int8.onnx");
if (pf.exists() && pf.length() > 60000000L) {
OfflinePunctuationModelConfig pm = new OfflinePunctuationModelConfig();
pm.setCtTransformer(pf.getAbsolutePath());
pm.setNumThreads(2); pm.setProvider("cpu");
OfflinePunctuationConfig pc = new OfflinePunctuationConfig(pm);
punctuation = new OfflinePunctuation(null, pc);
}
} catch (Throwable ignored) { punctuation = null; }
synchronized (lines) {
lines.clear();
for (int i = 0; i < rawSegs.size(); i++) {
Summarizer.Line r = rawSegs.get(i);
String text = cleanText(r.text, punctuation);
cachePieces.get(i).clean = text;
if (!text.isEmpty()) mergeLine(lines, r.speaker, r.start, r.end, text);
}
}
try { if (punctuation != null) punctuation.release(); punctuation = null; } catch (Throwable ignored) {}

synchronized (lines) { summaryText = Summarizer.summarize(lines);}
// Save/refresh the cache with ASR text so the next run of this file
// (any speaker count) needs no analysis and no ASR at all.
if (fileHash != null && !fileHash.isEmpty() && embsCache != null) {
AnalysisCache ac = cache != null ? cache : new AnalysisCache();
ac.hash = fileHash; ac.langIdx = langIdx; ac.spkIdx = spkIdx;
ac.sourceDurationMs = currentRecord.sourceDurationMs;
ac.totalSamples = totalSamples;
ac.segStarts = segStarts; ac.segLens = segLens;
ac.diarTimes = diarTimes; ac.units = units;
ac.embeddings = embsCache; ac.unitSpeaker = unitSpeaker;
ac.pieces = cachePieces; ac.unitDiag = unitDiag;
cacheStore.save(ac);
}
long tookMs = Math.max(0, SystemClock.elapsedRealtime() - t0);
currentRecord.elapsedMs = tookMs;
currentRecord.state = "done";
currentRecord.stage = "";
transcribing = false;
saveCurrentRecord(true);
showProgress(-1);
diagText = SpeakerFix.lastDiag.isEmpty() ? "" : SpeakerFix.lastDiag + unitDiagF;
setStatus("完成" + (reuseAnalysis ? "（使用快取，只重新轉文字）" : "")
+ "：" + Durations.header(currentRecord.sourceDurationMs, tookMs));
final CharSequence done = transcriptStyled();
ui.post(() -> setResultText(done));
} catch (OutOfMemoryError e) {
showProgress(-1);
long el = elapsedNowMs();
transcribing = false;
if (el >= 0) currentRecord.elapsedMs = el;
currentRecord.state = "failed";
currentRecord.stage = stageName;
saveCurrentRecord(false);
final String st = stageName;
final String dur = Durations.header(currentRecord.sourceDurationMs, currentRecord.elapsedMs);
setStatus("在「" + st + "」時記憶體不足，處理中斷（已完成部分已保留在歷史）" + heapDiag()
+ (dur.isEmpty() ? "" : "｜" + dur));
ui.post(() -> setResultText("在「" + st + "」時記憶體不足，處理中斷了。"
+ (dur.isEmpty() ? "" : "\n" + dur)
+ "\n\n已完成的部分保留在歷史逐字稿裡。請把這個畫面截圖回報，方便定位。"));
} catch (Throwable e) {
showProgress(-1);
long el = elapsedNowMs();
transcribing = false;
if (el >= 0) currentRecord.elapsedMs = el;
currentRecord.state = "failed";
currentRecord.stage = stageName;
saveCurrentRecord(false);
String msg = e.getMessage();
final String st = stageName;
final String dur = Durations.header(currentRecord.sourceDurationMs, currentRecord.elapsedMs);
setStatus("處理失敗（已完成部分已保留在歷史）" + (dur.isEmpty() ? "" : "｜" + dur));
ui.post(() -> setResultText("處理失敗（階段：" + st + "）" + (msg == null || msg.isEmpty() ? "。" : "：" + msg)
+ (dur.isEmpty() ? "" : "\n" + dur)
+ "\n\n已完成的部分保留在歷史逐字稿裡。若檔案很大或格式特殊，換 mp3/m4a/wav 再試。"));
} finally {
try { if (recognizer!= null) recognizer.release();} catch (Throwable ignored) {}
try { if (diarization!= null) diarization.release();} catch (Throwable ignored) {}
try { if (embExtractor!= null) embExtractor.release();} catch (Throwable ignored) {}
try { if (vad!= null) vad.release();} catch (Throwable ignored) {}
try { if (punctuation!= null) punctuation.release();} catch (Throwable ignored) {}
pcm.delete();
transcribing = false;
ui.removeCallbacks(elapsedTicker);
try { stopService(new Intent(this, TranscribeService.class)); } catch (Throwable ignored) {}
busy.set(false);
}
}).start();
}

/** Cluster cached/fresh embeddings into speaker ids (shared by the
 *  full pipeline and cache reuse). Sets SpeakerFix.lastDiag. */
private int[] assignSpeakers(List<double[]> units, float[][] embs, int spkIdx) {
double[] unitDur = new double[units.size()];
for (int i = 0; i < units.size(); i++) unitDur[i] = units.get(i)[1] - units.get(i)[0];
int[] unitSpeaker = SpeakerFix.clusterEmbeddings(
embs, spkIdx == 0 ? 0 : spkIdx, 0.45, unitDur);
for (int i = 0; i < unitSpeaker.length; i++) if (unitSpeaker[i] < 0) {
int best = 0; double bd = Double.MAX_VALUE;
for (int j = 0; j < unitSpeaker.length; j++) if (unitSpeaker[j] >= 0) {
double d = Math.abs(units.get(j)[0] - units.get(i)[0]);
if (d < bd) { bd = d; best = unitSpeaker[j]; }
}
unitSpeaker[i] = best;
}
double[] stArr = new double[units.size()], enArr = new double[units.size()];
for (int i = 0; i < units.size(); i++) { stArr[i] = units.get(i)[0]; enArr[i] = units.get(i)[1]; }
// No cap: clusterEmbeddings already chose k; forcing down to 6
// absorbed everyone into one giant cluster (vc13 screenshot).
return SpeakerFix.clean(unitSpeaker, stArr, enArr, 0);
}

/** Cache hit with usable ASR text: rebuild lines (re-clustering only
 *  if the speaker setting changed), recompute the summary with the
 *  current app version, and finish. No decode, no models. */
private void finishFromCache(AnalysisCache cache, int spkIdx,
boolean recluster, long t0) {
updateStage("使用快取");
setStatus(recluster ? "使用快取重新分辨說話者，跳過分析與轉譯…"
: "使用快取，跳過分析，直接顯示結果…");
int[] unitSpeaker = recluster
? assignSpeakers(cache.units, cache.embeddings, spkIdx)
: cache.unitSpeaker;
if (unitSpeaker == null || unitSpeaker.length != cache.units.size())
unitSpeaker = assignSpeakers(cache.units, cache.embeddings, spkIdx);
synchronized (lines) {
lines.clear();
for (AnalysisCache.Piece p : cache.pieces) {
if (p.clean == null || p.clean.isEmpty()) continue;
int speaker = SpeakerUnits.speakerAt(
cache.units, unitSpeaker, (p.start + p.end) / 2.0);
mergeLine(lines, speaker, p.start, p.end, p.clean);
}
summaryText = Summarizer.summarize(lines);
}
if (cache.sourceDurationMs > 0)
currentRecord.sourceDurationMs = cache.sourceDurationMs;
long tookMs = Math.max(0, SystemClock.elapsedRealtime() - t0);
currentRecord.elapsedMs = tookMs;
currentRecord.state = "done";
currentRecord.stage = "";
transcribing = false;
saveCurrentRecord(true);
showProgress(-1);
diagText = SpeakerFix.lastDiag.isEmpty() ? ""
: SpeakerFix.lastDiag + (cache.unitDiag == null ? "" : cache.unitDiag);
setStatus("完成（使用快取，跳過分析"
+ (recluster ? "，只重新分辨說話者" : "") + "）："
+ Durations.header(currentRecord.sourceDurationMs, tookMs));
final CharSequence done = transcriptStyled();
ui.post(() -> setResultText(done));
// Remember the new speaker setting so the next identical run is instant.
cache.spkIdx = spkIdx;
cache.unitSpeaker = unitSpeaker;
cacheStore.save(cache);
}

private void updateStage(String name) {
stageName = name;
TranscribeService.stageText = name;
if (currentRecord != null) {
currentRecord.stage = name;
saveCurrentRecord(false);
}
}
private String heapDiag() {
Runtime r = Runtime.getRuntime();
long used = (r.totalMemory() - r.freeMemory()) / 1048576;
long max = r.maxMemory() / 1048576;
return "（記憶體 " + used + "/" + max + " MB）";
}

private String cleanText(String t, OfflinePunctuation punctuation) {
if (t == null) return "";
t = t.replaceAll("<\\|[^|]*\\|>", "").trim();
if (t.isEmpty()) return t;
// SenseVoice (sherpa-onnx) outputs no punctuation; ITN only
// normalizes numbers. Restore punctuation with CT-Transformer
// zh-en model on the simplified text, then convert to Traditional.
boolean punctuated = false;
if (punctuation != null && !Punctuator.hasPunctuation(t)) {
try {
String p = punctuation.addPunctuation(t);
if (p != null && !p.trim().isEmpty()) { t = p.trim(); punctuated = true; }
} catch (Throwable ignored) {}
}
if (s2t!= null) {
try { t = s2t.convert(t);} catch (Exception ignored) {}
}
return punctuated ? Punctuator.ensureFinal(t) : Punctuator.fallback(t);
}
private void mergeLine(List<Summarizer.Line> into, int speaker, double start, double end, String text) {
if (!into.isEmpty()) {
Summarizer.Line last = into.get(into.size() - 1);
if (last.speaker == speaker && start - last.end < 2.0
&& end - last.start <= 90.0 && last.text.length() + text.length() <= 700) {
last.text = joinText(last.text, text);
last.end = end;
return;
}
}
into.add(new Summarizer.Line(speaker, start, end, text));
}
private String joinText(String a, String b) {
if (a.isEmpty()) return b;
char last = a.charAt(a.length() - 1);
if ("。！？；，、".indexOf(last) >= 0) return a + b;
if ("!?;,.".indexOf(last) >= 0) return a + " " + b;
boolean aEn = last < 128, bEn =!b.isEmpty() && b.charAt(0) < 128;
if (aEn && bEn) return a + " " + b;
return a + b;
}
static String fmtTime(double sec) {
int s = (int) sec;
if (s >= 3600) return String.format(Locale.US, "%d:%02d:%02d", s / 3600, s % 3600 / 60, s % 60);
return String.format(Locale.US, "%02d:%02d", s / 60, s % 60);
}
private String durationHeader() {
if (currentRecord == null) return "";
long el = elapsedNowMs();
return Durations.header(currentRecord.sourceDurationMs,
el >= 0 ? el : currentRecord.elapsedMs);
}
private String transcriptText() { return transcriptText(true); }
private String transcriptText(boolean includeHeader) {
StringBuilder sb = new StringBuilder();
if (includeHeader) {
String h = durationHeader();
if (!h.isEmpty()) sb.append(h).append("\n\n");
}
synchronized (lines) { sb.append(TranscriptText.plain(lines)); }
String body = sb.toString().trim();
return body.isEmpty() ? "（尚無內容）" : body;
}
// Speaker header colours (no green, per Kang's preference).
private static final int[] SPEAKER_COLORS = {
0xFF1D4ED8, 0xFFC2410C, 0xFF7C3AED, 0xFFBE185D, 0xFF92400E, 0xFF3730A3};
private CharSequence transcriptStyled() {
SpannableStringBuilder sb = new SpannableStringBuilder();
String h = durationHeader();
if (!h.isEmpty()) sb.append(h).append("\n\n");
List<TranscriptText.Turn> turns;
synchronized (lines) { turns = TranscriptText.turns(lines); }
if (turns.isEmpty()) { sb.append("（尚無內容）"); return sb; }
boolean firstTurn = true;
for (TranscriptText.Turn t : turns) {
if (!firstTurn) sb.append("\n");
firstTurn = false;
int hs = sb.length();
sb.append(t.header());
sb.setSpan(new StyleSpan(Typeface.BOLD), hs, sb.length(), Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
sb.setSpan(new ForegroundColorSpan(SPEAKER_COLORS[Math.floorMod(t.speaker, SPEAKER_COLORS.length)]),
hs, sb.length(), Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
for (String p : t.paras) sb.append("\n").append(p);
sb.append("\n");
}
return sb;
}
private String fullText() {
StringBuilder sb = new StringBuilder();
sb.append("逐字稿").append(pickedName.isEmpty()? "": "：" + pickedName).append("\n");
String h = durationHeader();
if (!h.isEmpty()) sb.append(h).append("\n");
if (!summaryText.isEmpty()) sb.append("\n").append(summaryText).append("\n");
sb.append("\n").append(transcriptText(false)).append("\n");
return sb.toString();
}

private void showSummary() {
if (lines.isEmpty()) { setStatus("還沒有逐字稿，先轉一次。"); return;}
if (summaryText.isEmpty()) synchronized (lines) { summaryText = Summarizer.summarize(lines);}
String h = durationHeader();
String shown = h.isEmpty() ? summaryText : h + "\n\n" + summaryText;
if (!diagText.isEmpty()) shown = shown + "\n\n" + diagText;
final String shownFinal = shown;
new AlertDialog.Builder(this)
.setTitle("摘要")
.setMessage(shown)
.setPositiveButton("關閉", null)
.setNeutralButton("複製摘要", (d, w) -> copyText(shownFinal))
.show();
}
private void copyText(String t) {
ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
cm.setPrimaryClip(ClipData.newPlainText("逐字稿", t));
setStatus("已複製。");
}
private void copyAll() { if (!lines.isEmpty()) copyText(fullText()); else setStatus("還沒有內容。");}
private void shareAll() {
if (lines.isEmpty()) { setStatus("還沒有內容。"); return;}
Intent i = new Intent(Intent.ACTION_SEND);
i.setType("text/plain");
i.putExtra(Intent.EXTRA_SUBJECT, "逐字稿");
i.putExtra(Intent.EXTRA_TEXT, fullText());
startActivity(Intent.createChooser(i, "分享逐字稿"));
}
private void saveFile() {
if (lines.isEmpty()) { setStatus("還沒有內容。"); return;}
Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
i.setType("text/plain");
i.addCategory(Intent.CATEGORY_OPENABLE);
i.putExtra(Intent.EXTRA_TITLE, "逐字稿.txt");
startActivityForResult(i, REQ_SAVE);
}

private void showChangelogLicense() {
String text = readAsset("changelog.txt") + "\n\n授權\n\n" + readAsset("license.txt");
new AlertDialog.Builder(this)
.setTitle("Changelog／授權")
.setMessage(text)
.setPositiveButton("關閉", null)
.show();
}
private String readAsset(String name) {
try {
InputStream in = getAssets().open(name);
ByteArrayOutputStream out = new ByteArrayOutputStream();
byte[] buf = new byte[8192]; int r;
while ((r = in.read(buf)) >= 0) out.write(buf, 0, r);
in.close();
return out.toString("UTF-8");
} catch (Exception e) { return "";}
}
}
