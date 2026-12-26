package net.lumadsd.tv;

import java.nio.*;
import java.util.*;
import java.util.concurrent.*;

/** Per-song observer. Only copies already submitted PCM, never waits for the model. */
final class AiSinger implements Engine.PcmObserver {
    private final Lyrics lyrics;
    private final Engine job;
    private final Song song;
    private final Lrc shown;
    private final Lrc.Line[] estimates;
    // Only the UI thread publishes new snapshots. PCM and analysis threads never mutate them.
    private volatile BitSet pending;
    final TimingSync.Analysis cache;
    private final ThreadPoolExecutor worker=new ThreadPoolExecutor(1,1,0,TimeUnit.MILLISECONDS,
        new ArrayBlockingQueue<>(20),r->new Thread(r,"Luma voice"));
    private final ArrayBlockingQueue<byte[]> pool=new ArrayBlockingQueue<>(22);
    private final long origin;
    private VoiceAlign align;
    private VoiceNet model;
    private long expected=-1;
    private int previousRate;
    private volatile boolean closed;
    private float lastEdge;
    private int lastLine=-1;
    private long lastTime;
    private boolean failed;

    AiSinger(Lyrics lyrics,Engine job,Lrc shown,String text,BitSet pending){
        this.lyrics=lyrics;this.job=job;this.shown=shown;
        this.song=job.item;origin=lyrics.origin;
        estimates=new Lrc.Line[shown.lines.size()];
        this.pending=pending;
        cache=lyrics.sync.new Analysis(this,song,job.duration,origin,text);
        worker.execute(()->{
            try{
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
                Lrc copy=Lrc.parse(text);
                align=new VoiceAlign(copy,job.duration,origin,new VoiceAlign.Result(){
                    public void row(int i,TreeMap<Long,Integer> row,boolean done){deliver(i,row,done);}
                    public void discard(int i){deliver(i,null,false);}
                });
                model=new VoiceNet(align);
            }catch(RuntimeException|LinkageError e){fail();}
        });
        job.observer=this;
    }
    private boolean valid(){return !closed&&job.item==song&&lyrics.lrc==shown&&lyrics.ai==this;}
    private void deliver(int i,TreeMap<Long,Integer> row,boolean done){
        if(!closed)job.ui.post(job,()->{
            if(!valid()||!pending.get(i)||shown.lines.get(i).words)return;
            if(done){
                BitSet next=(BitSet)pending.clone();
                next.clear(i);publish(next);
                cache.remember(i,row);
            }
            put(i,row);
        });
    }
    private void fail(){
        job.ui.post(job,()->{
            if(valid()){job.observer=null;failed=true;lyrics.refreshLabel();}
        });
    }
    void restore(Map<Integer,TreeMap<Long,Integer>> rows){
        job.ui.post(job,()->{
            if(!valid())return;
            BitSet next=(BitSet)pending.clone();
            for(Map.Entry<Integer,TreeMap<Long,Integer>> entry:rows.entrySet()){
                int i=entry.getKey();
                if(!next.get(i))continue;
                next.clear(i);
                if(!shown.lines.get(i).words)put(i,entry.getValue());
            }
            publish(next);lyrics.refreshLabel();
        });
    }
    void originalsChanged(){
        BitSet next=(BitSet)pending.clone();
        for(int i=next.nextSetBit(0);i>=0;i=next.nextSetBit(i+1)){
            if(shown.lines.get(i).words)next.clear(i);
        }
        publish(next);
    }
    private void publish(BitSet next){
        pending=next;
        if(next.isEmpty()&&job.observer==this)job.observer=null;
    }
    private void put(int i,TreeMap<Long,Integer> spans){
        boolean first=estimates[i]==null;
        Lrc.Line source=shown.lines.get(i),line=null;
        if(spans!=null){
            line=new Lrc.Line(source.at);
            line.text=source.text;line.words=true;line.spans.putAll(spans);
        }
        estimates[i]=line;
        if(i==lyrics.current){
            if(first||line==null||!pending.get(i))lyrics.refreshLabel();
            android.view.View v=lyrics.list.getChildAt(i-lyrics.list.getFirstVisiblePosition());
            if(v!=null)v.invalidate();
        }
    }
    String status(int i){
        if(i>=0&&estimates[i]!=null&&!pending.get(i))return "AI 逐字";
        if(failed||job.backing!=null||job.vocalCut||job.rawOutput())return "AI 不可用 · 模拟";
        if(i>=0&&estimates[i]!=null)return "AI 实时";
        return i>=0&&!pending.get(i)?"模拟逐字":"AI 分析中 · 模拟";
    }
    float progress(int i,long ms,long next){
        Lrc.Line estimated=estimates[i],original=shown.lines.get(i);
        float edge=(estimated==null?original:estimated).progress(ms,next);
        // Keep a revised partial alignment from rewinding the current highlight.
        if(lastLine==i&&ms>=lastTime&&ms-lastTime<500){
            float cap=lastEdge+(ms-lastTime)/75f;
            edge=Math.max(lastEdge,Math.min(edge,cap));
        }
        lastTime=ms;lastLine=i;lastEdge=edge;
        return edge;
    }
    public void accept(Song current,ByteBuffer pcm,int bytes,long ms,int rate,int stride,int bits){
        if(closed||current!=song||bytes<=0||rate<8000||stride<=0)return;
        // Preserve the model's context across the edges of an uncached line.
        long begin=ms+origin;
        int line=pending.nextSetBit(Math.max(0,shown.index(begin-250)));
        if(line<0||shown.lines.get(line).at>begin+shown.offset+bytes*1000L/stride/rate+250)return;
        ByteBuffer view=pcm.duplicate();
        int start=pcm.position()-bytes;
        for(int p=0;p<bytes&&!closed;){
            if(worker.getQueue().remainingCapacity()==0)return;
            int n=Math.min(bytes-p,65536/stride*stride);
            if(n<=0)return;
            byte[] spare=pool.poll();
            byte[] copy=spare==null?new byte[65536]:spare;
            view.position(start+p);view.get(copy,0,n);
            long time=ms+p*1000L/stride/rate;
            try{
                worker.execute(()->{
                    try{
                        if(closed||model==null||pending.isEmpty())return;
                        if(previousRate!=rate||Math.abs(expected-time)>2){
                            align.reset();model.reset(time+origin+shown.offset);
                        }
                        expected=time+n*1000L/stride/rate;previousRate=rate;
                        model.accept(ByteBuffer.wrap(copy,0,n).order(ByteOrder.LITTLE_ENDIAN),rate,stride,bits);
                    }catch(RuntimeException e){model=null;fail();}
                    finally{pool.offer(copy);}
                });
            }catch(RejectedExecutionException e){return;}
            p+=n;
        }
    }
    void close(){
        closed=true;
        if(job.observer==this)job.observer=null;
        worker.shutdownNow();cache.finish();
    }
}