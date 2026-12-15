package net.lumadsd.tv;

import java.util.*;
import java.util.regex.*;

final class Lrc {
    static final Pattern TIME=Pattern.compile("\\[(\\d{1,4}):(\\d{2})(?:[.:](\\d{1,3}))?\\]");
    static final Pattern WORD=Pattern.compile("<(\\d{1,4}):(\\d{2})(?:[.:](\\d{1,3}))?>");
    static final Pattern OFFSET=Pattern.compile("(?i)\\[offset:\\s*([+-]?\\d{1,8})\\]");
    final ArrayList<Line> lines=new ArrayList<>();
    boolean timed;
    long offset;
    static long ms(Matcher m){
        String fraction=m.group(3);
        return (Long.parseLong(m.group(1))*60+Integer.parseInt(m.group(2)))*1000+
            (fraction==null?0:Integer.parseInt((fraction+"000").substring(0,3)));
    }
    static final class Line {
        final long at;
        String text="";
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
        int highlight(long pos){
            Map.Entry<Long,Integer> next=spans.higherEntry(pos);
            return next==null?text.length():next.getValue();
        }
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
        if(!merged.isEmpty()){out.timed=true;out.lines.clear();out.lines.addAll(merged.values());}
        return out;
    }
    int index(long ms){
        if(!timed)return -1;
        int lo=0,hi=lines.size();
        while(lo<hi){int mid=(lo+hi)>>>1;if(lines.get(mid).at<=ms+offset)lo=mid+1;else hi=mid;}
        return lo-1;
    }
}
