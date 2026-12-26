package net.lumadsd.tv;

import java.util.*;
import java.util.regex.*;

final class Lrc {
    static final Pattern TIME=Pattern.compile("\\[(\\d{1,4}):(\\d{2})(?:[.:](\\d{1,3}))?\\]");
    static final Pattern WORD=Pattern.compile("<(\\d{1,4}):(\\d{2})(?:[.:](\\d{1,3}))?>");
    static final Pattern OFFSET=Pattern.compile("(?i)\\[offset:\\s*([+-]?\\d{1,8})\\]");
    private static final Pattern YROW=Pattern.compile("^\\[(\\d{1,9}),(\\d{1,8})\\]");
    private static final Pattern YWORD=Pattern.compile("\\((\\d{1,9}),(\\d{1,8}),\\d+\\)");
    private static final Pattern CREDIT=Pattern.compile("(?i)^(作词|作曲|词|曲|编曲|演唱|制作人|混音|录音|和声|歌手|专辑|lyricist|composer|arranger|producer)\\s*[:：]|^(前奏|间奏|尾奏|纯音乐|instrumental|intro|outro)$");
    final ArrayList<Line> lines=new ArrayList<>();
    boolean timed,words;
    long offset;
    static long ms(Matcher m){
        String fraction=m.group(3);
        return (Long.parseLong(m.group(1))*60+Integer.parseInt(m.group(2)))*1000+
            (fraction==null?0:Integer.parseInt((fraction+"000").substring(0,3)));
    }
    static final class Line {
        final long at;
        String text="";
        boolean words,leadIn;
        final TreeMap<Long,Integer> spans=new TreeMap<>();
        Line(long time){at=time;}
        void append(String body){
            if(!text.isEmpty())text+="\n";
            Matcher word=WORD.matcher(body);
            StringBuilder sb=new StringBuilder(text);
            int last=0;
            while(word.find()){
                sb.append(body,last,word.start());spans.put(ms(word),sb.length());last=word.end();
            }
            text=sb.append(body.substring(last)).toString();
        }
        int vocalLength(){
            int end=text.indexOf('\n');
            return end<0?text.length():end;
        }
        // Some enhanced LRCs omit the trailing timestamp of the last word.
        long vocalEnd(){
            return spans.lastKey()+(spans.lastEntry().getValue()<vocalLength()?500:0);
        }
        // Fractional UTF-16 boundary. Equal character offsets preserve silent gaps.
        float progress(long pos,long nextLine){
            int end=vocalLength();
            if(!words){
                long duration=Math.min(nextLine-at,Math.min(8000,Math.max(1200,end*360)));
                return end*fraction(pos-at,duration);
            }
            Map.Entry<Long,Integer> start=spans.floorEntry(pos);
            if(start==null)return 0;
            Map.Entry<Long,Integer> next=spans.higherEntry(pos);
            int from=start.getValue(),to=next==null?Math.max(end,from):next.getValue();
            long until=next==null?Math.min(nextLine,vocalEnd()):next.getKey();
            return from+(to-from)*fraction(pos-start.getKey(),until-start.getKey());
        }
        private static float fraction(long elapsed,long duration){
            return Math.min(1f,Math.max(0,elapsed)/(float)Math.max(1,duration));
        }
    }
    // Keep cached and exported lyrics interoperable: use enhanced LRC for YRC.
    private static String stamp(long ms){
        return String.format(Locale.ROOT,"%02d:%02d.%03d",ms/60000,ms/1000%60,ms%1000);
    }
    static String enhanced(String yrc){
        if(yrc.isEmpty()||yrc.length()>512*1024)return "";
        StringBuilder out=new StringBuilder();
        int rows=0;
        for(String row:yrc.split("\\r?\\n")){
            Matcher line=YROW.matcher(row);
            if(!line.find())continue;
            long at=Long.parseLong(line.group(1)),last=-1;
            if(row.length()>4096||at>=600000000L)return "";
            Matcher word=YWORD.matcher(row);
            int p=line.end();
            out.append('[').append(stamp(at)).append(']');
            while(word.find()){
                long time=Long.parseLong(word.group(1));
                if(time<at||time>=600000000L||time<last-100||last<0&&word.start()!=p)return "";
                out.append(row,p,word.start());
                if(last>=0&&last<time)out.append('<').append(stamp(last)).append('>');
                out.append('<').append(stamp(time)).append('>');
                last=time+Long.parseLong(word.group(2));
                p=word.end();
            }
            if(last<0||last>=600000000L||p>=row.length())return "";
            out.append(row.substring(p)).append('<').append(stamp(last)).append(">\n");
            if(++rows>8000||out.length()>512*1024)return "";
        }
        return rows>1?out.toString():"";
    }
    static Lrc parse(String input){
        Lrc out=new Lrc();
        TreeMap<Long,Line> merged=new TreeMap<>();
        Matcher off=OFFSET.matcher(input);
        if(off.find())out.offset=Long.parseLong(off.group(1));
        for(String row:input.split("\\r?\\n")){
            if(merged.size()>8000||out.lines.size()>8000)break;
            String s=row.trim();
            if(s.isEmpty()||s.length()>4096)continue;
            Matcher m=TIME.matcher(s);
            ArrayList<Long> tags=new ArrayList<>();int end=0;
            while(m.find()&&tags.size()<32){tags.add(ms(m));end=m.end();}
            String body=s.substring(end).trim();
            if(tags.isEmpty()){
                if(!s.matches("\\[[a-zA-Z]+:.*\\]")){
                    Line l=new Line(0);l.append(s);out.lines.add(l);
                }
            }else if(!body.isEmpty()){
                for(long time:tags){
                    Line l=merged.computeIfAbsent(time,Line::new);
                    if(l.text.length()<4096)l.append(body);
                }
            }
        }
        if(!merged.isEmpty()){
            out.timed=true;out.lines.clear();
            long ready=out.offset+5000;
            for(Line line:merged.values()){
                line.words=line.spans.size()>1&&line.spans.firstEntry().getValue()<line.spans.lastEntry().getValue();
                out.words|=line.words;
                out.lines.add(line);
                if(CREDIT.matcher(line.text).find())continue;
                line.leadIn=line.at>=ready;
                // Require five seconds of rest after an explicit end. With only
                // line starts, allow extra time for the previous line to finish.
                ready=line.words&&line.spans.lastEntry().getValue()>=line.vocalLength()?
                    line.spans.lastKey()+5000:line.at+10000;
            }
        }
        return out;
    }
    int countdown(int current,long ms){
        if(!timed||current+1>=lines.size())return 0;
        Line next=lines.get(current+1);
        long left=next.at-(ms+offset);
        return next.leadIn&&left>0&&left<=3000?3-(int)((left-1)/1000):0;
    }
    long align(int line,long playback,long origin){
        return lines.get(line).at-offset-origin-playback;
    }
    int index(long ms){
        if(!timed)return -1;
        int lo=0,hi=lines.size();
        while(lo<hi){int mid=(lo+hi)>>>1;if(lines.get(mid).at<=ms+offset)lo=mid+1;else hi=mid;}
        return lo-1;
    }
}
