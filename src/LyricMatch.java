package net.lumadsd.tv;

import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.*;

/** Match soundtrack credits without treating alternate performances as aliases. */
final class LyricMatch {
    private static final Pattern CREDIT=Pattern.compile(
        "\\s*\\([^()]{0,120}(?:片尾曲|片头曲|主题曲|插曲|推广曲|宣传曲|印象曲)\\)"+
        "(?:\\s*\\([A-Za-z][^()]{0,80}\\))?$");
    private static final Pattern VERSION=Pattern.compile(
        "(?i)\\b(live|remix|cover|demo|acoustic|instrumental|karaoke|edit|version|ver\\.?|remaster(?:ed)?)\\b|现场|伴奏|翻唱|纯音乐|混音|重制|演奏版");
    static String normalize(String s){
        return Normalizer.normalize(s,Normalizer.Form.NFKC).trim().replaceAll("\\s+"," ");
    }
    static String base(String title){
        Matcher m=CREDIT.matcher(title);
        return m.find()&&m.start()>0&&!VERSION.matcher(m.group()).find()?title.substring(0,m.start()):title;
    }
    static String lead(String artist){
        return artist.split("[/;、]",2)[0].trim();
    }
    final String title,artist,base,lead;
    final long duration;
    LyricMatch(String name,String credits,long ms){
        title=normalize(name);artist=normalize(credits);duration=ms;
        base=base(title);lead=lead(artist);
    }
    boolean canRetry(){
        return duration>0&&!base.isEmpty()&&!lead.isEmpty()&&(!base.equals(title)||!lead.equals(artist));
    }
    static final int EXACT=14,SYNC=20;
    int score(String name,String credits,int seconds,boolean synced){
        String t=normalize(name),a=normalize(credits);
        if(t.isEmpty()||a.isEmpty())return -1;
        boolean exactTitle=title.equalsIgnoreCase(t),exactArtist=artist.equalsIgnoreCase(a);
        if(!exactTitle&&!base.equalsIgnoreCase(base(t)))return -1;
        // Only shorten one side. Two different duets can share the same lead.
        if(!exactArtist&&!lead.equalsIgnoreCase(a)&&!artist.equalsIgnoreCase(lead(a)))return -1;
        boolean exact=exactTitle&&exactArtist;
        if(!exact&&(duration<=0||seconds<=0))return -1;
        long gap=duration>0?Math.abs(Math.round(duration/1000.0)-seconds):0;
        if(gap>(exact?4:2))return -1;
        // Only compare timing quality after title, performer and duration pass.
        return (exact?EXACT:4)+(synced?SYNC:0)-(int)gap;
    }
    static boolean synchronizedText(String text){
        Lrc parsed=Lrc.parse(text);
        return parsed.timed&&parsed.lines.size()>1;
    }
    static boolean usable(String text,long duration){
        Lrc parsed=Lrc.parse(text);
        if(parsed.lines.isEmpty())return false;
        if(parsed.lines.size()<=4&&(text.contains("纯音乐，请欣赏")||text.contains("纯音乐，请您欣赏")||
                text.contains("暂无歌词")||text.contains("暂时没有歌词")))return false;
        if(!parsed.timed||duration<=0)return true;
        // Ignore trailing credits, but reject a timeline whose main body runs past the track.
        int index=parsed.lines.size()-1-parsed.lines.size()/10;
        return parsed.lines.get(index).at-parsed.offset<=duration+5000;
    }
    static String identity(String name,String credits,int seconds,String text){
        return normalize(name).toLowerCase(Locale.ROOT)+"\n"+normalize(credits).toLowerCase(Locale.ROOT)+
            "\n"+seconds+"\n"+text.replace("\r\n","\n").trim();
    }
}
