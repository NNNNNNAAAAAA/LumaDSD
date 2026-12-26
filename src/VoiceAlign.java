package net.lumadsd.tv;

import java.util.*;

/** One pass over a line. Strong attacks can move the otherwise even syllable grid.
 * Coordinates stay in the original LRC clock, not the device's display offset. */
final class VoiceAlign implements VoiceNet.Listener {
    interface Result {
        void row(int index,TreeMap<Long,Integer> spans,boolean complete);
        default void discard(int index){}
    }
    private TreeMap<Long,Integer> preview;
    private final Lrc lrc;
    private final Result listener;
    private final long end;
    private final float[] attacks=new float[800],voiced=new float[800];
    private int index=-1,count;
    private int[] units;
    private long at,until,first;
    VoiceAlign(Lrc lrc,long duration,long origin,Result result){
        this.lrc=lrc;end=duration<=0?Long.MAX_VALUE:duration+origin+lrc.offset;
        listener=result;
    }
    void reset(){
        discard();index=-1;count=0;units=null;
    }
    private void discard(){
        if(preview!=null)listener.discard(index);
        preview=null;
    }
    private void finish(){
        emit(true);
        // A tentative alignment must not survive a rejected or truncated line.
        discard();units=null;
    }
    // Group Latin words and keep surrogate pairs, punctuation and translation rows intact.
    static int[] units(String text){
        int n=text.indexOf('\n');if(n<0)n=text.length();
        if(n>160)return null;
        int[] starts=new int[34];int size=0;
        boolean latin=false;
        for(int p=0;p<n;){
            int c=text.codePointAt(p);
            if(c==':'||c=='：')return null;
            boolean letter=Character.isLetterOrDigit(c);
            boolean group=letter&&c<0x2e80;
            if(letter&&(!group||!latin)){
                if(size>=32)return null;
                starts[size++]=p;
            }
            latin=group;
            p+=Character.charCount(c);
        }
        if(size<2)return null;
        starts[0]=0;starts[size]=n;
        return Arrays.copyOf(starts,size+1);
    }
    public void frame(long ms,float attack,float voice){
        int i=lrc.index(ms-lrc.offset);
        if(i!=index){
            if(units!=null)finish();
            index=i;units=null;count=0;
            if(i<0)return;
            Lrc.Line line=lrc.lines.get(i);
            at=line.at;
            if(line.words||ms-at>180)return;
            units=units(line.text);
            if(units==null)return;
            long next=i+1<lrc.lines.size()?lrc.lines.get(i+1).at:end;
            until=Math.min(next,at+Math.min(15000,Math.max(3000,(units.length-1)*850L)));
            if(until-at<100L*(units.length-1))units=null;
            first=ms;
        }
        if(units==null)return;
        if(ms>=until-150||count==attacks.length){finish();return;}
        attacks[count]=attack;voiced[count++]=voice;
        // A strong local peak with voice after it needn't wait for the next
        // periodic preview. Final alignment still uses the entire, unchanged line.
        int peak=count-2;
        boolean onset=count>=8&&attacks[peak]>=.77f&&attacks[peak]>=attacks[peak-1]&&
            attacks[peak]>attack&&voice>=.6f;
        if(onset||count>=10&&count%5==0)emit(false);
    }
    private void emit(boolean complete){
        int n=units.length-1;
        if(count<6)return;
        int last=-1;
        // A drum hit or one strong high-frequency bin is not a sustained vowel.
        float rolling=0;
        for(int j=count-1;j>=0;j--){
            rolling+=voiced[j];
            if(j+6<count)rolling-=voiced[j+6];
            if(rolling>=3.55f){last=j+3;break;}
        }
        if(last<0)return;
        // Long inter-line gaps commonly contain an instrumental break. A shorter
        // live horizon avoids stretching that line until the next singer enters.
        long horizon=until-at>n*730L?410L:695L;
        long stop=complete?Math.min(until,first+last*20L+120)
            :Math.min(until,at+Math.max(1550,n*horizon));
        if(stop-at<n*100L)return;
        float presence=0;
        for(int i=0;i<count;i++)presence+=voiced[i];
        if(presence<.26*(last+1))return;
        // Candidate peaks include one weak fallback at each expected position.
        double step=(double)(stop-at)/n;
        ArrayList<Long> times=new ArrayList<>();
        ArrayList<Double> scores=new ArrayList<>();
        for(int i=1;i<count-1;i++){
            long time=first+20L*i-20;
            if(time<at+95||time>stop-95||attacks[i]<.45f||attacks[i]<attacks[i-1]||attacks[i]<=attacks[i+1])continue;
            double sustained=0;
            for(int j=i+1;j<=i+6;j++)sustained+=voiced[Math.min(j,count-1)];
            double score=attacks[i]*(.25+.75*sustained/6);
            if(score<.36)continue;
            if(!times.isEmpty()&&time-times.get(times.size()-1)<90){
                int k=times.size()-1;
                if(scores.get(k)<score){times.set(k,time);scores.set(k,score);}
            }else{times.add(time);scores.add(score);}
        }
        if(times.isEmpty())return;
        // On slower lines revise the live estimate only after two distinct attacks.
        // Penalize noisy peaks embedded in continuous accompaniment.
        if(!complete&&stop-at>n*465L){
            long lastStrong=at;
            int samples=0;
            for(int i=0;i<times.size();i++){
                long time=times.get(i);
                int p=(int)((time-first+20)/20);
                float low=1;
                for(int q=Math.max(0,p-6);q<=p;q++)low=Math.min(low,voiced[q]);
                if(low>.76&&scores.get(i)<.88)continue;
                if(scores.get(i)<.77||time-lastStrong<200)continue;
                samples++;
                lastStrong=time;
            }
            if(samples>=2&&lastStrong-at>=490){
                double observed=(lastStrong-at)/(double)samples;
                double predicted=(stop-at)/(double)n;
                if(observed<predicted*.84){
                    double adjusted=Math.max(335,observed)+Math.min(60,(predicted-observed)/(samples+1));
                    step=Math.min(stop-at,Math.round(n*adjusted))/(double)n;
                }
            }
        }
        // Stop stretching an already populated line across a later instrumental break.
        if(!complete&&count-last>=18&&times.size()+1>=n&&first+last*20L-at>n*150L){
            stop=Math.min(stop,first+last*20L+120);
            step=(double)(stop-at)/n;
        }
        int width=times.size()+1;
        double[][] cost=new double[n+1][width];
        int[][] back=new int[n+1][width];
        for(int j=0;j<=n;j++)Arrays.fill(cost[j],Double.POSITIVE_INFINITY);
        cost[0][0]=0;
        for(int j=1;j<=n;j++){
            long nominal=at+Math.round(j*step);
            for(int k=0;k<(j==n?1:width);k++){
                long t=k==0?nominal:times.get(k-1);
                double drift=(t-nominal)/step;
                if(Math.abs(drift)>2.0)continue;
                double prior=k==0?0:.16*drift*drift-1.85*scores.get(k-1)+.35;
                for(int p=0;p<width;p++){
                    if(!Double.isFinite(cost[j-1][p]))continue;
                    long prev=p==0?at+Math.round((j-1)*step):times.get(p-1);
                    if(t-prev<95)continue;
                    double interval=Math.log((t-prev)/step);
                    double score=cost[j-1][p]+.40*interval*interval+prior;
                    if(score<cost[j][k]){cost[j][k]=score;back[j][k]=p;}
                }
            }
        }
        if(!Double.isFinite(cost[n][0]))return;
        long[] point=new long[n+1];int hits=0;
        for(int j=n,k=0;j>0;j--){
            point[j]=k==0?at+Math.round(j*step):times.get(k-1);
            if(k!=0)hits++;
            k=back[j][k];
        }
        if(hits==0||complete&&hits*3<n-1)return;
        point[0]=at;
        TreeMap<Long,Integer> spans=new TreeMap<>();
        for(int j=0;j<=n;j++){
            spans.put(point[j],units[j]);
            if(j==0||point[j]-point[j-1]<350)continue;
            int k=Math.min(count-1,(int)((point[j]-first-50)/20));
            while(k>0&&voiced[k]<.32f)k--;
            long tail=first+20L*k+55;
            if(tail>=point[j-1]+110&&tail<point[j]-125&&point[j]<=first+20L*count)spans.put(tail,units[j]);
        }
        if(!complete&&spans.equals(preview))return;
        preview=complete?null:spans;
        listener.row(index,spans,complete);
    }
}