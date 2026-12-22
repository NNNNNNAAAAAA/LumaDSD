package net.lumadsd.tv;

import java.text.Normalizer;
import java.util.Locale;
import java.util.function.UnaryOperator;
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
    // A small fallback for common names on Android 8/9 without public ICU transliteration.
    private static final String TRAD="愛風雲夢歸鄉這個們為時過來說後應還對無聽樂聲讓誰見髮發與藝會變長開關間緣雙萬國歲淚歡專輕語輝藍紅綠東兒華寶義傷亂裏裡體頭現場純鄭鄧陳劉黃張楊羅趙鍾馬謝馮吳葉蘇許盧龍孫蕭齊溫賴鳳麗傑倫寧偉榮強蘭軍潔傳學儀韻曉靜凱軒詩賢鋒爾樣著";
    private static final String SIMPLE="爱风云梦归乡这个们为时过来说后应还对无听乐声让谁见发发与艺会变长开关间缘双万国岁泪欢专轻语辉蓝红绿东儿华宝义伤乱里里体头现场纯郑邓陈刘黄张杨罗赵钟马谢冯吴叶苏许卢龙孙萧齐温赖凤丽杰伦宁伟荣强兰军洁传学仪韵晓静凯轩诗贤锋尔样着";
    static String basicFold(String value){
        StringBuilder out=new StringBuilder(value);
        for(int i=0;i<value.length();i++){
            int n=TRAD.indexOf(value.charAt(i));
            if(n>=0)out.setCharAt(i,SIMPLE.charAt(n));
        }
        return out.toString();
    }
    final String title,artist,base,lead,originalTitle,originalArtist;
    private final UnaryOperator<String> fold;
    final long duration;
    LyricMatch(String name,String credits,long ms){
        this(name,credits,ms,LyricMatch::basicFold);
    }
    LyricMatch(String name,String credits,long ms,UnaryOperator<String> fold){
        this.fold=fold;
        originalTitle=normalize(name);originalArtist=normalize(credits);
        title=fold.apply(originalTitle);artist=fold.apply(originalArtist);duration=ms;
        base=base(title);lead=lead(artist);
    }
    boolean folded(){return !title.equals(originalTitle)||!artist.equals(originalArtist);}
    boolean canRetry(){
        return duration>0&&!base.isEmpty()&&!lead.isEmpty()&&(!base.equals(title)||!lead.equals(artist));
    }
    static final int EXACT=14,SYNC=20;
    int score(String name,String credits,int seconds,boolean synced){
        String t=fold.apply(normalize(name)),a=fold.apply(normalize(credits));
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
    // Allow a different intro/outro only as a last resort. Never rescale by total runtime.
    int alternateGap(String name,String credits,int seconds){
        if(duration<=0||seconds<=0||title.isEmpty()||artist.isEmpty())return 0;
        long gap=Math.abs(Math.round(duration/1000.0)-seconds);
        if(gap<=4||gap>25||gap*10000>duration)return 0;
        return title.equalsIgnoreCase(fold.apply(normalize(name)))&&
            artist.equalsIgnoreCase(fold.apply(normalize(credits)))?(int)gap:0;
    }
    boolean fitsAlternate(Lrc parsed){
        if(!parsed.timed||parsed.lines.size()<2)return false;
        Lrc.Line last=parsed.lines.get(parsed.lines.size()-1);
        long end=last.spans.isEmpty()?last.at:Math.max(last.at,last.spans.lastKey());
        return end-parsed.offset<=duration&&parsed.lines.get(0).at-parsed.offset>=-5000;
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
