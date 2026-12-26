package net.lumadsd.tv;

import java.util.BitSet;

/** Local display timing. Model input, cache values and the playback clock stay in media time. */
final class AiDisplay {
    static int defaultLead(boolean television){return television?0:60;}
    private static final int BLEND_MS=60;
    private final Lrc lrc;
    private final BitSet eligible;
    private int lead;
    private int lastLine=-1;
    private Lrc.Line previous;
    private float lastEdge,correction;
    private long lastTime,revised;

    AiDisplay(Lrc lrc,BitSet eligible,int lead){
        this.lrc=lrc;this.eligible=(BitSet)eligible.clone();setLead(lead);
    }
    static int limit(int ms){return Math.max(-200,Math.min(200,ms));}
    void setLead(int ms){
        lead=limit(ms);
        lastLine=-1;previous=null;
    }
    int advance(int i){
        if(lead==0||i<0||i>=lrc.lines.size()||!eligible.get(i)||lrc.lines.get(i).words)return 0;
        long at=lrc.lines.get(i).at;
        // Never skip a short row, or cut off the end of an adjacent original vocal.
        if(lead>0&&i>0){
            Lrc.Line prev=lrc.lines.get(i-1);
            long room=(at-prev.at)/2;
            if(prev.words&&!prev.spans.isEmpty())room=Math.min(room,at-prev.vocalEnd());
            return (int)Math.min(lead,Math.max(0,room));
        }
        if(lead<0&&i+1<lrc.lines.size())return (int)Math.max(lead,-((lrc.lines.get(i+1).at-at)/2));
        return lead;
    }
    int index(long ms){
        int i=lrc.index(ms);
        long now=ms+lrc.offset;
        if(i>=0&&now+advance(i)<lrc.lines.get(i).at)return i-1;
        if(i+1<lrc.lines.size()&&now+advance(i+1)>=lrc.lines.get(i+1).at)return i+1;
        return i;
    }
    float progress(int i,Lrc.Line map,long ms,long next){
        float edge=map.progress(ms,next);
        if(lastLine==i&&ms>=lastTime&&ms-lastTime<500){
            // Smooth only a model revision. A fixed per-character speed limit makes
            // long Latin words and fast phrases lag even with a complete cached map.
            if(previous!=map){
                revised=ms;
                correction=Math.max(0,edge-Math.max(lastEdge,previous.progress(ms,next)));
            }
            if(ms-revised<BLEND_MS)edge-=correction*(1f-(ms-revised)/(float)BLEND_MS);
            edge=Math.max(lastEdge,edge);
        }else correction=0;
        previous=map;lastLine=i;lastTime=ms;lastEdge=edge;
        return edge;
    }
}
