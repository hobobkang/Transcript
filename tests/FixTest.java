import com.kang.transcript.*;
import java.io.*;
import java.util.*;
public class FixTest {
  static void check(boolean c, String m){ if(!c) throw new RuntimeException(m); }
  public static void main(String[] a) throws Exception {
    // Punctuator fallback / normalize
    check(Punctuator.fallback("今天天氣很好我們去公園").endsWith("。"), "zh final");
    check(Punctuator.fallback("你吃飯了嗎").endsWith("？"), "zh question");
    check(Punctuator.fallback("how are you").endsWith("?"), "en question");
    check(Punctuator.fallback("this is a test").endsWith("."), "en final");
    check(Punctuator.normalize("今天很好,我們去公園.").equals("今天很好，我們去公園。"), "normalize zh: "+Punctuator.normalize("今天很好,我們去公園."));
    check(Punctuator.normalize("價格是3.5元").contains("3.5"), "decimal kept");
    check(Punctuator.ensureFinal("今天很好，").endsWith("。"), "ensureFinal");

    // SpeakerFix: sparse ids remapped contiguous
    int[] spk={0,7,2,7,8,0};
    double[] st={0,5,10,15,20,25}, en={4,9,14,19,24,29};
    int[] out=SpeakerFix.clean(spk,st,en,6);
    check(SpeakerFix.distinctCount(out)==4, "distinct 4 got "+SpeakerFix.distinctCount(out));
    check(out[0]==0 && out[1]==1 && out[2]==2 && out[4]==3, "contiguous "+Arrays.toString(out));
    // tiny cluster folded
    int[] spk2={0,0,9,1,1};
    double[] st2={0,10,20,21,31}, en2={9,19,20.5,30,40};
    int[] out2=SpeakerFix.clean(spk2,st2,en2,6);
    check(SpeakerFix.distinctCount(out2)==2, "tiny folded "+Arrays.toString(out2));
    // cap 6
    int n=40; int[] spk3=new int[n]; double[] st3=new double[n], en3=new double[n];
    for(int i=0;i<n;i++){ spk3[i]=i%10; st3[i]=i*10; en3[i]=i*10+8; }
    int[] out3=SpeakerFix.clean(spk3,st3,en3,6);
    check(SpeakerFix.distinctCount(out3)<=6, "cap6 "+SpeakerFix.distinctCount(out3));
    // no cap when specified
    int[] out4=SpeakerFix.clean(spk3,st3,en3,0);
    check(SpeakerFix.distinctCount(out4)==10, "no cap "+SpeakerFix.distinctCount(out4));

    // HistoryStore roundtrip
    File dir=new File("/tmp/hist-test-"+System.currentTimeMillis());
    HistoryStore hs=new HistoryStore(dir);
    HistoryStore.Record r=new HistoryStore.Record();
    r.createdAt=1700000000000L; r.id=String.valueOf(r.createdAt);
    r.sourceName="會議.m4a"; r.finished=true; r.summary="摘要內容。";
    r.lines.add(new Summarizer.Line(0,0,5,"大家好，今天開會。"));
    r.lines.add(new Summarizer.Line(1,5,9,"How are you?"));
    hs.save(r);
    HistoryStore.Record r2=new HistoryStore.Record();
    r2.createdAt=1700001000000L; r2.id=String.valueOf(r2.createdAt);
    r2.sourceName="b.m4a"; r2.finished=false;
    r2.lines.add(new Summarizer.Line(0,0,3,"未完成部分。"));
    hs.save(r2);
    check(hs.list().size()==2, "history 2");
    check(hs.latest().sourceName.equals("b.m4a"), "latest");
    HistoryStore.Record loaded=hs.list().get(1);
    check(loaded.lines.size()==2 && loaded.lines.get(0).text.contains("大家好"), "roundtrip");
    check(loaded.summary.contains("摘要"), "summary roundtrip");
    hs.delete(r2.id);
    check(hs.list().size()==1, "delete");

    // Summarizer with punctuation
    List<Summarizer.Line> lines=Arrays.asList(
      new Summarizer.Line(0,0,10,"今天討論新產品上市時間，決定下個月十五號上市。"),
      new Summarizer.Line(1,10,20,"行銷預算需要再確認，我負責整理預算表。"));
    check(Summarizer.summarize(lines).contains("。"), "summary punct");
    
    // PcmFile: 18-min synthetic stream, windowed reads bounded
    File pcmF=new File("/tmp/pcm-test-"+System.currentTimeMillis()+".raw");
    long total=18L*60*16000;
    try(PcmFile.Writer w=new PcmFile.Writer(pcmF)){
      for(long i=0;i<total;i++) w.add((float)Math.sin(i*0.01)*0.5f);
      check(w.count==total,"pcm count");
    }
    check(pcmF.length()==total*2,"pcm file size "+pcmF.length());
    int maxWin=0;
    for(long core=0;core<total;core+=180L*16000){
      long rs=Math.max(0,core-10L*16000), re=Math.min(total,core+180L*16000+10L*16000);
      float[] win=PcmFile.readRange(pcmF,rs,(int)(re-rs));
      maxWin=Math.max(maxWin,win.length);
      check(Math.abs(win[0]-(float)Math.sin(rs*0.01)*0.5f)<0.001,"pcm value at "+rs);
    }
    check(maxWin<=200*16000,"window bounded "+maxWin);
    System.out.println("18min pcm ok, max window floats="+maxWin+" ("+(maxWin*4/1048576)+" MB)");
    pcmF.delete();

    // clusterEmbeddings: 2 speakers alternating, auto + specified
    float[][] emb=new float[20][];
    java.util.Random rnd=new java.util.Random(42);
    for(int i=0;i<20;i++){
      emb[i]=new float[16];
      int sp=i%2;
      for(int j=0;j<16;j++) emb[i][j]=(j%2==sp?1f:0f)+ (rnd.nextFloat()-0.5f)*0.2f;
    }
    int[] cl=SpeakerFix.clusterEmbeddings(emb,0,0.5);
    check(SpeakerFix.distinctCount(cl)==2,"cluster auto 2 got "+SpeakerFix.distinctCount(cl));
    check(cl[0]==cl[2] && cl[1]==cl[3] && cl[0]!=cl[1],"cluster identity");
    int[] cl1=SpeakerFix.clusterEmbeddings(emb,1,0.5);
    check(SpeakerFix.distinctCount(cl1)==1,"cluster specified 1");
    float[][] embNull={emb[0],null,emb[1]};
    int[] cln=SpeakerFix.clusterEmbeddings(embNull,0,0.5);
    check(cln[1]==-1,"null emb -1");
    check(SpeakerFix.lastDiag.contains("說話者診斷"),"diag recorded: "+SpeakerFix.lastDiag);
    // Durations formatting + header
    check(Durations.formatMs(0).equals("0秒"), "dur 0");
    check(Durations.formatMs(45000).equals("45秒"), "dur 45s "+Durations.formatMs(45000));
    check(Durations.formatMs(18*60000+32000).equals("18分32秒"), "dur 18m32 "+Durations.formatMs(18*60000+32000));
    check(Durations.formatMs(3600000+5*60000).equals("1小時05分"), "dur 1h05 "+Durations.formatMs(3600000+5*60000));
    check(Durations.formatMs(3600000+5*60000+9000).equals("1小時05分09秒"), "dur 1h05m09");
    check(Durations.formatMs(-1).equals(""), "dur unknown empty");
    check(Durations.header(18*60000+32000,3*60000+45000).equals("來源時長 18分32秒｜轉譯花費 3分45秒"), "header both");
    check(Durations.header(-1,-1).equals(""), "header both unknown");
    check(Durations.header(60000,-1).equals("來源時長 1分00秒"), "header source only");

    // History durations roundtrip + old-format compat (no srcdur/elapsed)
    File dir2=new File("/tmp/hist-dur-"+System.currentTimeMillis());
    HistoryStore hs2=new HistoryStore(dir2);
    HistoryStore.Record rd=new HistoryStore.Record();
    rd.createdAt=1700002000000L; rd.id=String.valueOf(rd.createdAt);
    rd.sourceName="長會議.m4a"; rd.finished=true;
    rd.sourceDurationMs=18*60000+32000; rd.elapsedMs=3*60000+45000;
    rd.lines.add(new Summarizer.Line(0,0,5,"內容。"));
    hs2.save(rd);
    HistoryStore.Record rd2=hs2.list().get(0);
    check(rd2.sourceDurationMs==18*60000+32000 && rd2.elapsedMs==3*60000+45000, "dur roundtrip");
    // failed job with no lines but durations stays in history
    HistoryStore.Record rf=new HistoryStore.Record();
    rf.createdAt=1700003000000L; rf.id=String.valueOf(rf.createdAt);
    rf.sourceName="失敗.m4a"; rf.finished=false;
    rf.sourceDurationMs=600000; rf.elapsedMs=90000;
    hs2.save(rf);
    check(hs2.list().size()==2, "failed kept in history "+hs2.list().size());
    check(hs2.latest().sourceName.equals("長會議.m4a"), "latest prefers content");
    // old format file written by hand
    File dir3=new File("/tmp/hist-old-"+System.currentTimeMillis()); dir3.mkdirs();
    try(FileWriter fw=new FileWriter(new File(dir3,"1700000000000.hist"))){
      fw.write("v1\ncreated=1700000000000\nfinished=1\n");
      fw.write("source="+java.util.Base64.getEncoder().encodeToString("舊.m4a".getBytes("UTF-8"))+"\n");
      fw.write("summary="+java.util.Base64.getEncoder().encodeToString("舊摘要".getBytes("UTF-8"))+"\n");
      fw.write("0\t0.0\t5.0\t"+java.util.Base64.getEncoder().encodeToString("舊內容。".getBytes("UTF-8"))+"\n");
    }
    HistoryStore.Record ro=new HistoryStore(dir3).list().get(0);
    check(ro.sourceDurationMs==-1 && ro.elapsedMs==-1, "old unknown durations");
    check(Durations.header(ro.sourceDurationMs,ro.elapsedMs).equals(""), "old header omitted");
    // Interrupted-job hardening: record exists from job start (no lines
    // yet), stage/state roundtrip, atomic overwrite, .tmp recovery,
    // empty newest does not hide older content.
    File dir4=new File("/tmp/hist-hard-"+System.currentTimeMillis());
    HistoryStore hs4=new HistoryStore(dir4);
    HistoryStore.Record old=new HistoryStore.Record();
    old.createdAt=1700010000000L; old.id=String.valueOf(old.createdAt);
    old.sourceName="舊會議.m4a"; old.finished=true; old.state="done";
    old.lines.add(new Summarizer.Line(0,0,5,"舊內容還在。"));
    hs4.save(old);
    HistoryStore.Record job=new HistoryStore.Record();
    job.createdAt=1700011000000L; job.id=String.valueOf(job.createdAt);
    job.sourceName="新會議.m4a"; job.finished=false;
    job.state="running"; job.stage="準備中"; job.elapsedMs=0;
    hs4.save(job); // saved at job start, before any line exists
    check(hs4.list().size()==2, "empty running record visible "+hs4.list().size());
    check(hs4.newest().sourceName.equals("新會議.m4a"), "newest is running job");
    check("running".equals(hs4.newest().state) && "準備中".equals(hs4.newest().stage), "stage/state roundtrip");
    check(hs4.latestWithContent().sourceName.equals("舊會議.m4a"), "empty newest does not hide content");
    check(hs4.latest().sourceName.equals("舊會議.m4a"), "latest prefers content");
    // stage updates overwrite atomically, record never disappears
    job.stage="分辨說話者"; job.elapsedMs=120000; hs4.save(job);
    check(hs4.list().size()==2 && "分辨說話者".equals(hs4.newest().stage), "stage update overwrite");
    check(!new File(dir4, job.id+".tmp").exists(), "no tmp left after save");
    // kill during write: only .tmp remains -> still recovered
    HistoryStore.Record job2=new HistoryStore.Record();
    job2.createdAt=1700012000000L; job2.id=String.valueOf(job2.createdAt);
    job2.sourceName="寫一半.m4a"; job2.state="running"; job2.stage="讀取音訊";
    hs4.save(job2);
    check(new File(dir4, job2.id+".hist").renameTo(new File(dir4, job2.id+".tmp")), "simulate tmp-only");
    check(hs4.list().size()==3, "tmp-only record recovered "+hs4.list().size());
    check("讀取音訊".equals(hs4.newest().stage), "tmp stage recovered");
    hs4.delete(job2.id);
    check(hs4.list().size()==2, "delete tmp record");

    // clearAllExcept: one-tap clear keeps the running job, removes
    // .hist + orphan .tmp + corrupt files, counts distinct records
    File dir5=new File("/tmp/hist-clear-"+System.currentTimeMillis());
    HistoryStore hs5=new HistoryStore(dir5);
    for(int i=0;i<3;i++){
      HistoryStore.Record rr=new HistoryStore.Record();
      rr.createdAt=1700020000000L+i*1000; rr.id=String.valueOf(rr.createdAt);
      rr.sourceName="檔"+i+".m4a"; rr.finished=i<2;
      rr.state=i==2?"running":"done";
      rr.lines.add(new Summarizer.Line(0,0,5,"內容"+i+"。"));
      hs5.save(rr);
    }
    String runningId=String.valueOf(1700020002000L);
    // orphan tmp (killed mid-write) + corrupt hist + running tmp trace
    try(FileWriter fw=new FileWriter(new File(dir5,"1700020099000.tmp"))){
      fw.write("v1\ncreated=1700020099000\nstate="
        +java.util.Base64.getEncoder().encodeToString("running".getBytes("UTF-8"))+"\n");
    }
    try(FileWriter fw=new FileWriter(new File(dir5,"broken.hist"))){ fw.write("garbage"); }
    try(FileWriter fw=new FileWriter(new File(dir5,runningId+".tmp"))){ fw.write("partial"); }
    int cleared=hs5.clearAllExcept(new java.util.HashSet<>(Arrays.asList(runningId)));
    check(cleared==4,"clear count 4 got "+cleared); // 2 done + orphan tmp + corrupt
    check(hs5.list().size()==1 && hs5.list().get(0).id.equals(runningId),"only running kept");
    check(new File(dir5,runningId+".hist").exists(),"running hist kept");
    check(new File(dir5,runningId+".tmp").exists(),"running tmp kept");
    check(dir5.listFiles().length==2,"no leftovers "+Arrays.toString(dir5.list()));
    check(hs5.clearAllExcept(null)==1 && hs5.list().isEmpty(),"clear all no keep");
    check(hs5.clearAllExcept(null)==0,"clear empty is 0");

    // SpeakerUnits: long diar segment chopped to <=6s, tail folded
    List<double[]> units=SpeakerUnits.chop(Arrays.asList(
      new double[]{0,25}, new double[]{30,33}, new double[]{40,46.8}),6.0);
    for(double[] u:units) check(u[1]-u[0]<=7.6,"unit len "+(u[1]-u[0]));
    check(units.get(0)[0]==0 && units.get(3)[1]==25,"chop cover 25s: "+units.size());
    // ASR pieces: speaker change inside one VAD segment is kept
    List<double[]> us=Arrays.asList(new double[]{0,6},new double[]{6,12},new double[]{12,18});
    int[] usp={0,1,0};
    List<double[]> pieces=SpeakerUnits.asrPieces(0,18,us,usp);
    check(pieces.size()==3,"pieces 3 got "+pieces.size());
    check((int)pieces.get(0)[2]==0 && (int)pieces.get(1)[2]==1 && (int)pieces.get(2)[2]==0,"piece speakers");
    check(pieces.get(1)[0]==6 && pieces.get(1)[1]==12,"piece bounds");
    // tiny piece folded into previous
    List<double[]> us2=Arrays.asList(new double[]{0,6},new double[]{6,6.2},new double[]{6.2,12});
    List<double[]> p2=SpeakerUnits.asrPieces(0,12,us2,new int[]{0,1,1});
    check(p2.size()==2 && p2.get(1)[0]==6.0 && (int)p2.get(1)[2]==1,"tiny folded "+p2.size());
    // no units -> whole segment speaker 0
    List<double[]> p3=SpeakerUnits.asrPieces(5,9,new ArrayList<>(),new int[0]);
    check(p3.size()==1 && p3.get(0)[2]==0,"fallback piece");

    // TranscriptText layout: header own line, blank line between turns,
    // consecutive same speaker merged, long wall split by sentences
    StringBuilder wall=new StringBuilder();
    for(int i=0;i<40;i++) wall.append("這是第").append(i).append("句話，內容繼續說明。");
    List<Summarizer.Line> tl=Arrays.asList(
      new Summarizer.Line(0,0,600,wall.toString()),
      new Summarizer.Line(1,600,610,"我補充一點。"),
      new Summarizer.Line(1,611,620,"還有第二點。"),
      new Summarizer.Line(0,620,630,"好，就這樣決定。"));
    String plain=TranscriptText.plain(tl);
    check(plain.startsWith("說話者 1  00:00\n"),"plain header: "+plain.substring(0,20));
    check(plain.contains("\n\n說話者 2  10:00\n我補充一點。還有第二點。"),"plain turn2 merged");
    check(plain.contains("\n\n說話者 1  10:20\n好，就這樣決定。"),"plain turn3");
    int paras=plain.split("\n\n")[0].split("\n").length;
    check(paras>3,"wall split into paras: "+paras);
    for(String ln: plain.split("\n")) check(ln.length()<=300,"para len "+ln.length());

    // clusterEmbeddings scale: 800 units, 3 speakers, must stay fast
    float[][] big=new float[800][];
    java.util.Random rnd2=new java.util.Random(7);
    for(int i=0;i<800;i++){
      big[i]=new float[24]; int sp=i%3;
      for(int j=0;j<24;j++) big[i][j]=(j%3==sp?1f:0f)+(rnd2.nextFloat()-0.5f)*0.3f;
    }
    long ct0=System.currentTimeMillis();
    int[] bc=SpeakerFix.clusterEmbeddings(big,0,0.45);
    long cms=System.currentTimeMillis()-ct0;
    check(SpeakerFix.distinctCount(bc)==3,"big cluster 3 got "+SpeakerFix.distinctCount(bc));
    check(cms<10000,"big cluster fast "+cms+"ms");
    System.out.println("800-unit clustering "+cms+"ms diag="+SpeakerFix.lastDiag);
    // Noisy far-field speakers (Kang-like): common component +
    // speaker component + large noise, median distance ~0.6.
    // Old agglomerative-to-6 absorbed ~all into one giant cluster;
    // spherical k-means + silhouette must keep voices apart.
    for (int trial = 0; trial < 3; trial++) {
      float[][] noisy = synthSpeakers(new double[]{.5,.35,.15}, 600, 64,
          0.55, 0.32, 0.77, 1000 + trial);
      int[] truth = synthTruth;
      double[] durs = new double[600]; Arrays.fill(durs, 5.0);
      int[] nc = SpeakerFix.clusterEmbeddings(noisy, 0, 0.45, durs);
      int k = SpeakerFix.distinctCount(nc);
      check(k >= 2 && k <= 3, "noisy auto k 2-3 got " + k + " " + SpeakerFix.lastDiag);
      check(purity(truth, nc) > 0.75, "noisy purity " + purity(truth, nc));
      int[] ncs = SpeakerFix.clusterEmbeddings(noisy, 3, 0.45, durs);
      check(SpeakerFix.distinctCount(ncs) == 3, "noisy specified exactly 3");
      check(purity(truth, ncs) > 0.8, "noisy specified purity " + purity(truth, ncs));
      System.out.println("noisy trial " + trial + " k=" + k
          + " purity=" + String.format("%.2f", purity(truth, nc)) + " " + SpeakerFix.lastDiag);
    }
    // One speaker only: silhouette too low -> stays 1
    float[][] one = synthSpeakers(new double[]{1.0}, 400, 64, 0.632, 0.387, 0.671, 77);
    int[] oc = SpeakerFix.clusterEmbeddings(one, 0, 0.45);
    check(SpeakerFix.distinctCount(oc) == 1, "one speaker stays 1: " + SpeakerFix.lastDiag);
    // Clean 4 speakers
    float[][] clean4 = synthSpeakers(new double[]{.25,.25,.25,.25}, 600, 64,
        0.30, 0.80, 0.50, 55);
    int[] truth4 = synthTruth;
    int[] c4 = SpeakerFix.clusterEmbeddings(clean4, 0, 0.45);
    check(SpeakerFix.distinctCount(c4) == 4, "clean4 k=4: " + SpeakerFix.lastDiag);
    check(purity(truth4, c4) > 0.95, "clean4 purity " + purity(truth4, c4));
    System.out.println("ALL OK");
  }

  static int[] synthTruth;
  static float[][] synthSpeakers(double[] props, int n, int dim,
      double common, double spk, double noise, long seed) {
    java.util.Random r = new java.util.Random(seed);
    double[] commonV = unitVec(r, dim);
    double[][] cents = new double[props.length][];
    for (int i = 0; i < props.length; i++) cents[i] = unitVec(r, dim);
    synthTruth = new int[n];
    float[][] x = new float[n][dim];
    for (int i = 0; i < n; i++) {
      double u = r.nextDouble(), acc = 0; int y = props.length - 1;
      for (int j = 0; j < props.length; j++) { acc += props[j]; if (u < acc) { y = j; break; } }
      synthTruth[i] = y;
      for (int d = 0; d < dim; d++)
        x[i][d] = (float) (common * commonV[d] + spk * cents[y][d]
            + noise * r.nextGaussian() / Math.sqrt(dim));
    }
    return x;
  }
  static double[] unitVec(java.util.Random r, int dim) {
    double[] v = new double[dim]; double m = 0;
    for (int i = 0; i < dim; i++) { v[i] = r.nextGaussian(); m += v[i] * v[i]; }
    m = Math.sqrt(m);
    for (int i = 0; i < dim; i++) v[i] /= m;
    return v;
  }
  static double purity(int[] truth, int[] pred) {
    java.util.Map<Integer, java.util.Map<Integer,Integer>> by = new java.util.HashMap<>();
    for (int i = 0; i < truth.length; i++)
      by.computeIfAbsent(pred[i], k -> new java.util.HashMap<>())
        .merge(truth[i], 1, Integer::sum);
    int ok = 0;
    for (java.util.Map<Integer,Integer> m : by.values())
      ok += java.util.Collections.max(m.values());
    return (double) ok / truth.length;
  }
}
