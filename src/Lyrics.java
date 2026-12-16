package net.lumadsd.tv;

import android.app.*;
import android.content.*;
import android.view.*;
import android.graphics.*;
import android.os.*;
import android.text.*;
import android.text.style.*;
import android.widget.*;
import java.util.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import org.json.*;

final class Lyrics {
    final Main m;
    final SharedPreferences prefs;
    final LinearLayout panel;
    final ListView list;
    final TextView label;
    final BaseAdapter rows;
    Lrc lrc=new Lrc();
    long delta,origin,hold,point;
    int current=-1,highlight=-1;
    volatile int version;
    String key="",source="";
    Lyrics(Main m){
        this.m=m;prefs=m.prefs;
        panel=m.line(true);
        LinearLayout top=m.line(false);m.add(panel,top,-1,38,0);
        label=m.text("歌词",13,Main.MINT);m.add(top,label,0,-1,1);
        m.add(top,m.button("歌词设置",this::settings),80,36,0);
        if(!Main.PHONE){m.gap(top,8);m.add(top,m.button("返回列表",()->m.expand(false)),82,36,0);}
        list=new ListView(m);list.setDivider(null);list.setVerticalScrollBarEnabled(false);
        list.setSelector(new android.graphics.drawable.ColorDrawable(0x44385463));
        list.setOnTouchListener((v,e)->{hold=SystemClock.uptimeMillis()+3500;return false;});
        list.setOnKeyListener((v,k,e)->{if(k==19||k==20)hold=SystemClock.uptimeMillis()+4500;return false;});
        rows=new BaseAdapter(){
            public int getCount(){return lrc.lines.size();}
            public Object getItem(int i){return lrc.lines.get(i);}
            public long getItemId(int i){return i;}
            public View getView(int i,View old,ViewGroup parent){
                TextView v=old==null?new TextView(m):(TextView)old;
                int size=prefs.getInt("lyricSize",Main.PHONE?17:22);
                boolean on=i==current;
                int ink=prefs.getInt("lyricColor",Main.PEACH);
                v.setGravity(Gravity.CENTER);v.setPadding(m.px(5),m.px(8),m.px(5),m.px(8));
                v.setTextSize(0,m.px(size));v.setTypeface(null,on?Typeface.BOLD:Typeface.NORMAL);
                v.setTextColor(on?ink:Main.MUTED);
                Lrc.Line line=lrc.lines.get(i);
                if(on&&!line.spans.isEmpty()){
                    SpannableString s=new SpannableString(line.text);
                    if(highlight>=0&&highlight<s.length())s.setSpan(new ForegroundColorSpan(Main.PAPER),highlight,s.length(),Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    v.setText(s);
                }else v.setText(line.text);
                return v;
            }
        };
        list.setAdapter(rows);m.add(panel,list,-1,0,1);
        list.setOnItemClickListener((v,row,i,id)->{
            if(m.song!=null&&lrc.timed){m.song.seek(lrc.lines.get(i).at-lrc.offset-delta-origin);hold=0;}
        });
    }
    void reset(){
        version++;lrc=new Lrc();current=highlight=-1;key="";origin=delta=hold=0;
        label.setText("正在查找歌词…");rows.notifyDataSetChanged();
    }
    void update(long pos){
        if(!lrc.timed||panel.getVisibility()!=View.VISIBLE)return;
        point=pos+delta+origin;
        int line=lrc.index(point);
        int h=line<0?-1:lrc.lines.get(line).highlight(point+lrc.offset);
        boolean scroll=line!=current;
        if(line!=current||highlight!=h){
            current=line;highlight=h;rows.notifyDataSetChanged();
        }
        if(hold>0&&SystemClock.uptimeMillis()>=hold){hold=0;scroll=true;}
        if(scroll&&line>=0&&hold==0){
            int target=Math.max(0,list.getHeight()/2-m.px(26));
            if(!list.hasFocus())list.smoothScrollToPositionFromTop(line,target,240);
            else list.setSelectionFromTop(line,target);
        }
    }
    File cache(Song s){
        return new File(m.getFilesDir(),UUID.nameUUIDFromBytes(s.key().getBytes(StandardCharsets.UTF_8))+".lrc");
    }
    String convert(String text){
        int kind=prefs.getInt("script",0);
        if(kind!=0&&Build.VERSION.SDK_INT>=29)try{
            return android.icu.text.Transliterator.getInstance(kind==1?"Traditional-Simplified":"Simplified-Traditional").transliterate(text);
        }catch(RuntimeException ignored){}
        return text;
    }
    void display(Engine job,int v,String raw,String labelText,long base){
        Lrc parsed=Lrc.parse(convert(raw));
        m.post(job,()->{
            if(version!=v)return;
            lrc=parsed;current=highlight=-1;origin=base;hold=0;
            source=parsed.lines.isEmpty()?(raw.isEmpty()?labelText:"暂无歌词"):labelText+(parsed.timed?"":" · 纯文本");
            refreshLabel();rows.notifyDataSetChanged();list.setSelection(0);
            if(!Main.PHONE&&parsed.lines.isEmpty()&&panel.getVisibility()==View.VISIBLE)m.expand(false);
            if(Main.PHONE)m.lyricSpace(!parsed.lines.isEmpty());
            update(job.position());
        });
    }
    void refreshLabel(){label.setText(source+(delta==0?"":"  "+(delta>0?"+":"")+delta+" ms"));}
    void load(Engine job){
        int v=++version;
        Song s=job.item;
        key="offset."+cache(s).getName();delta=prefs.getLong(key,0);
        m.extras.execute(()->{
            File f=cache(s);
            try{
                if(f.exists()&&prefs.getBoolean("manual."+f.getName(),false)){
                    display(job,v,Song.decode(java.nio.file.Files.readAllBytes(f.toPath())),"手动匹配",0);return;
                }
            }catch(Exception ignored){}
            if(!s.lrc.isEmpty())try{
                String data=job.library.text(s.dir()+s.lrc);
                if(!data.trim().isEmpty()){
                    display(job,v,data,"本地歌词",s.cue&&Song.stem(s.lrc).equalsIgnoreCase(Song.stem(s.file()))?s.from:0);return;
                }
            }catch(Exception ignored){}
            if(!job.embedded.isEmpty()){display(job,v,job.embedded,"内嵌歌词",s.from);return;}
            if(f.exists())try{display(job,v,Song.decode(java.nio.file.Files.readAllBytes(f.toPath())),"缓存歌词",0);return;}catch(Exception ignored){}
            if(prefs.getBoolean("online",false)&&!s.artist.isEmpty()&&!job.cancelled){
                search(job,s,v,null);return;
            }
            display(job,v,"",!prefs.getBoolean("online",false)?"在线匹配已关闭":"缺少歌手",0);
        });
    }
    static String enc(String s)throws Exception{return URLEncoder.encode(s,"UTF-8");}
    static String lyric(JSONObject obj){
        for(String k:new String[]{"syncedLyrics","plainLyrics"})if(!obj.isNull(k)&&!obj.optString(k).trim().isEmpty())return obj.optString(k);
        return "";
    }
    static JSONArray find(String q)throws Exception{
        HttpURLConnection c=(HttpURLConnection)new URL("https://lrclib.net/api/search?"+q).openConnection();
        c.setRequestProperty("User-Agent","LumaDSD (https://github.com/NNNNNNAAAAAA/LumaDSD)");
        c.setConnectTimeout(5000);c.setReadTimeout(7000);c.setInstanceFollowRedirects(false);
        try(InputStream in=c.getInputStream();ByteArrayOutputStream data=new ByteArrayOutputStream()){
            byte[] buf=new byte[8192];int n;
            while((n=in.read(buf))!=-1){
                if(data.size()+n>3*1024*1024)throw new IOException();
                data.write(buf,0,n);
            }
            return new JSONArray(data.toString("UTF-8"));
        }finally{c.disconnect();}
    }
    void save(Engine job,Song source,int v,String text,boolean manual){
        if(job.cancelled||job.item!=source||v!=version)return;
        if(!manual&&!prefs.getBoolean("online",false))return;
        File f=cache(source);
        try{
            java.nio.file.Files.write(f.toPath(),text.getBytes(StandardCharsets.UTF_8));
            prefs.edit().putBoolean("manual."+f.getName(),manual).apply();
        }catch(IOException ignored){}
        display(job,v,text,manual?"手动匹配":"在线歌词",0);
    }
    void automatic(Engine job,Song s,int v)throws Exception{
        LyricMatch match=new LyricMatch(s.title,s.artist,job.duration);
        for(int pass=0;pass<(match.canRetry()?2:1);pass++){
            if(job.cancelled||job.item!=s||v!=version||!prefs.getBoolean("online",false))return;
            JSONArray results=find("track_name="+enc(pass==0?match.title:match.base)+
                "&artist_name="+enc(pass==0?match.artist:match.lead));
            int best=-1;
            String chosen="";
            for(int i=0;i<results.length();i++){
                JSONObject obj=results.getJSONObject(i);
                String text=lyric(obj);
                if(text.isEmpty())continue;
                int score=match.score(obj.optString("trackName"),obj.optString("artistName"),
                    obj.optInt("duration"),text.equals(obj.optString("syncedLyrics")));
                if(score>best){best=score;chosen=text;}
            }
            if(best>=0){save(job,s,v,chosen,false);return;}
        }
        display(job,v,"","未匹配到歌词",0);
    }
    void search(Engine job,Song s,int v,String q){
        if(job.cancelled||job.item!=s||v!=version)return;
        try{
            if(q==null){automatic(job,s,v);return;}
            JSONArray results=find("q="+enc(q));
            ArrayList<String> names=new ArrayList<>(),texts=new ArrayList<>();
            HashSet<String> seen=new HashSet<>();
            for(int i=0;i<results.length();i++){
                JSONObject obj=results.getJSONObject(i);
                String text=lyric(obj);if(text.isEmpty())continue;
                String artist=obj.optString("artistName"),title=obj.optString("trackName");
                int sec=obj.optInt("duration");
                if(!seen.add(LyricMatch.identity(title,artist,sec,text)))continue;
                names.add(title+" · "+artist+"  "+m.time(sec*1000L)+(text.equals(obj.optString("syncedLyrics"))?" 同步":" 纯文本"));
                texts.add(text);
            }
            m.post(job,()->{
                if(v!=version)return;
                m.shelf.select("选择歌词版本",names.toArray(new String[0]),i->
                    m.extras.execute(()->save(job,s,v,texts.get(i),true)));
            });
        }catch(Exception ex){
            if(q!=null)m.post(job,()->{if(v==version)m.message("在线搜索失败，请检查网络");});
            else display(job,v,"","在线搜索失败",0);
        }
    }
    void toggleOnline(){
        if(prefs.getBoolean("online",false)){
            prefs.edit().putBoolean("online",false).apply();m.message("已关闭自动匹配");return;
        }
        new AlertDialog.Builder(m).setTitle("允许在线匹配？")
            .setMessage("缺少本地和内嵌歌词时，将歌名和歌手发送至 LRCLIB。服务会看到网络地址。歌词缓存在本机，可随时关闭。")
            .setNegativeButton("取消",null).setPositiveButton("允许",(d,k)->{
                prefs.edit().putBoolean("online",true).apply();if(m.song!=null)load(m.song);
            }).show();
    }
    void settings(){
        Engine job=m.song;
        if(job==null){m.settings(true);return;}
        Song selected=job.item;
        m.shelf.select("本首歌词",new String[]{"手动搜索歌词","歌词提前 0.2 秒","歌词延后 0.2 秒",
            "重置偏移","清除这首的缓存并重新匹配","歌词显示与在线设置"},i->{
            if(i==5){m.settings(true);return;}
            if(m.song!=job||job.item!=selected){m.message("曲目已切换，请重新打开");return;}
            if(i==0){
                m.shelf.input("将搜索词发送至 LRCLIB","歌名和歌手",q->{
                    if(m.song!=job||job.item!=selected){m.message("曲目已切换，请重新打开");return;}
                    int v=++version;m.message("正在搜索歌词…");m.extras.execute(()->search(job,selected,v,q));
                });return;
            }
            if(i==4){cache(selected).delete();load(job);return;}
            delta=i==3?0:delta+(i==1?200:-200);prefs.edit().putLong(key,delta).apply();refreshLabel();
            m.message("歌词偏移 "+delta+" ms");
        });
    }
}
