import com.kang.transcript.*;
import java.io.*;
import java.util.*;
public class CacheTest {
  static void check(boolean c, String m){ if(!c) throw new RuntimeException(m); }

  static AnalysisCache sample(String hash){
    AnalysisCache c=new AnalysisCache();
    c.hash=hash; c.langIdx=0; c.spkIdx=0;
    c.sourceDurationMs=3600000; c.totalSamples=57600000L;
    c.segStarts.add(0L); c.segLens.add(160000);
    c.segStarts.add(200000L); c.segLens.add(160000);
    c.diarTimes.add(new double[]{0,10}); c.diarTimes.add(new double[]{12.5,22.5});
    c.units.add(new double[]{0,6}); c.units.add(new double[]{6,10});
    c.units.add(new double[]{12.5,18.5}); c.units.add(new double[]{18.5,22.5});
    // two well-separated voiceprints, 8-dim toy embeddings
    c.embeddings=new float[][]{
      {1,0,0,0,0,0,0,0},{0.99f,0.1f,0,0,0,0,0,0},
      {0,1,0,0,0,0,0,0},null};
    c.unitSpeaker=new int[]{0,0,1,1};
    c.pieces.add(new AnalysisCache.Piece(0,10,"raw one","大家好，今天開會。"));
    c.pieces.add(new AnalysisCache.Piece(12.5,22.5,"raw two","How are you?"));
    c.unitDiag="\n單位 4 個";
    return c;
  }

  public static void main(String[] a) throws Exception {
    // streaming hash: same content same key, different content different
    byte[] data=new byte[200000]; new Random(42).nextBytes(data);
    String h1=AnalysisCache.hashStream(new ByteArrayInputStream(data), data.length, null);
    String h2=AnalysisCache.hashStream(new ByteArrayInputStream(data), -1, null);
    check(h1.equals(h2) && h1.length()==64, "hash stable");
    data[0]^=1;
    String h3=AnalysisCache.hashStream(new ByteArrayInputStream(data), -1, null);
    check(!h1.equals(h3), "hash differs");

    File dir=new File("/tmp/cache-test-"+System.currentTimeMillis());
    AnalysisCache.Store store=new AnalysisCache.Store(dir);

    // roundtrip
    AnalysisCache c=sample(h1);
    store.save(c);
    AnalysisCache back=store.load(h1);
    check(back!=null, "load hit");
    check(back.units.size()==4 && back.pieces.size()==2, "roundtrip counts");
    check(back.pieces.get(0).clean.contains("大家好"), "clean text roundtrip");
    check(back.pieces.get(1).raw.equals("raw two"), "raw text roundtrip");
    check(back.embeddings[3]==null && back.embeddings[0][0]==1f, "embeddings roundtrip");
    check(back.sourceDurationMs==3600000, "duration roundtrip");
    File f=new File(dir,h1+".cache");
    System.out.println("sample cache bytes="+f.length());

    // decide(): instant / recluster / asr-only / full
    check(AnalysisCache.decide(back,0,0)==AnalysisCache.Plan.INSTANT,"instant");
    check(AnalysisCache.decide(back,0,2)==AnalysisCache.Plan.RECLUSTER,"recluster on spk change");
    check(AnalysisCache.decide(back,1,0)==AnalysisCache.Plan.ASR_ONLY,"asr-only on lang change");
    check(AnalysisCache.decide(back,2,3)==AnalysisCache.Plan.ASR_ONLY,"lang change wins");
    check(AnalysisCache.decide(null,0,0)==AnalysisCache.Plan.FULL,"null full");
    AnalysisCache noText=sample(h1); noText.pieces.clear(); noText.langIdx=-1;
    check(AnalysisCache.decide(noText,0,0)==AnalysisCache.Plan.ASR_ONLY,"analysis-only cache");
    AnalysisCache oldPipe=sample(h1); oldPipe.pipeline=AnalysisCache.PIPELINE_VERSION-1;
    check(AnalysisCache.decide(oldPipe,0,0)==AnalysisCache.Plan.FULL,"old pipeline full");

    // recluster from cached embeddings: 2 speakers, no ASR needed
    double[] dur={6,4,6,4};
    int[] spk=SpeakerFix.clusterEmbeddings(back.embeddings,2,0.45,dur);
    check(spk[0]==spk[1] && spk[2]!=spk[0], "recluster separates "+Arrays.toString(spk));
    int[] spk1=SpeakerFix.clusterEmbeddings(back.embeddings,1,0.45,dur);
    check(spk1[0]==spk1[1] && spk1[2]==spk1[0], "recluster to 1");

    // corrupt cache -> null, file removed, no crash
    try(FileOutputStream o=new FileOutputStream(f)){ o.write(new byte[]{1,2,3}); }
    check(store.load(h1)==null, "corrupt fallback");
    check(!f.exists(), "corrupt removed");

    // pipeline-version mismatch on disk -> null
    store.save(oldPipe);
    check(store.load(h1)==null, "version mismatch fallback");

    // LRU: keep newest MAX_ENTRIES
    for(int i=0;i<AnalysisCache.MAX_ENTRIES+3;i++){
      String hh=String.format("%064d",i);
      store.save(sample(hh));
      new File(dir,hh+".cache").setLastModified(1000000L+i*1000L);
    }
    store.save(sample(String.format("%064d",999))); // triggers prune
    File[] left=dir.listFiles((d,n)->n.endsWith(".cache"));
    check(left.length<=AnalysisCache.MAX_ENTRIES,"lru cap "+left.length);
    check(new File(dir,String.format("%064d",999)+".cache").exists(),"newest kept");

    // delete
    store.delete(String.format("%064d",999));
    check(store.load(String.format("%064d",999))==null,"deleted");

    // history record carries cache hash
    File hdir=new File("/tmp/cache-hist-"+System.currentTimeMillis());
    HistoryStore hs=new HistoryStore(hdir);
    HistoryStore.Record r=new HistoryStore.Record();
    r.createdAt=1700000000000L; r.id=String.valueOf(r.createdAt);
    r.sourceName="會議.m4a"; r.cacheHash=h1;
    hs.save(r);
    check(h1.equals(hs.list().get(0).cacheHash),"history hash roundtrip");

    System.out.println("CacheTest ALL OK");
  }
}
