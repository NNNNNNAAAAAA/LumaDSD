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
        if(!Main.PHONE){m.gap(top,8);m.add(top,m.button("文件列表",()->m.expand(false)),82,36,0);}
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
            source=parsed.lines.isEmpty()?"暂无歌词":labelText+(parsed.timed?"":" · 纯文本");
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
                search(job,v,null);return;
            }
            display(job,v,"",s.artist.isEmpty()?"缺少歌手":"暂无歌词",0);
        });
    }
    static String enc(String s)throws Exception{return URLEncoder.encode(s,"UTF-8");}
    static String lyric(JSONObject obj){
        for(String k:new String[]{"syncedLyrics","plainLyrics"})if(!obj.isNull(k)&&!obj.optString(k).isEmpty())return obj.optString(k);
        return "";
    }
    static JSONArray find(String q)throws Exception{
        HttpURLConnection c=(HttpURLConnection)new URL("https://lrclib.net/api/search?"+q).openConnection();
        c.setRequestProperty("User-Agent","LumaDSD/0.7 (https://github.com/NNNNNNAAAAAA/LumaDSD)");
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
    void save(Engine job,int v,String text,boolean manual){
        if(job.cancelled||v!=version)return;
        File f=cache(job.item);
        try{
            java.nio.file.Files.write(f.toPath(),text.getBytes(StandardCharsets.UTF_8));
            prefs.edit().putBoolean("manual."+f.getName(),manual).apply();
        }catch(IOException ignored){}
        display(job,v,text,manual?"手动匹配":"在线歌词",0);
    }
    void search(Engine job,int v,String q){
        Song s=job.item;
        try{
            JSONArray results=find(q==null?"track_name="+enc(s.title)+"&artist_name="+enc(s.artist):"q="+enc(q));
            ArrayList<String> names=new ArrayList<>(),texts=new ArrayList<>();
            for(int i=0;i<results.length();i++){
                JSONObject obj=results.getJSONObject(i);
                String text=lyric(obj);if(text.isEmpty())continue;
                String artist=obj.optString("artistName"),title=obj.optString("trackName");
                int sec=obj.optInt("duration");
                if(q==null){
                    if(!s.title.equalsIgnoreCase(title)||!s.artist.equalsIgnoreCase(artist))continue;
                    if(job.duration>0&&Math.abs(job.duration/1000-sec)>4)continue;
                    if(!obj.isNull("syncedLyrics")){save(job,v,text,false);return;}
                }
                names.add(title+" · "+artist+"  "+m.time(sec*1000L)+(obj.isNull("syncedLyrics")?" 纯文本":" 同步"));
                texts.add(text);
            }
            if(q==null){
                if(!texts.isEmpty()){save(job,v,texts.get(0),false);return;}
            }else{
                m.post(job,()->{
                    if(v!=version)return;
                    m.shelf.select("选择歌词版本",names.toArray(new String[0]),i->
                        m.extras.execute(()->save(job,v,texts.get(i),true)));
                });
                return;
            }
        }catch(Exception ex){
            if(q!=null){m.post(job,()->m.message("在线搜索失败，请检查网络"));return;}
        }
        display(job,v,"","暂无歌词",0);
    }
    void settings(){
        Engine job=m.song;
        boolean online=prefs.getBoolean("online",false);
        m.shelf.select("歌词",new String[]{"在线自动匹配  ·  "+(online?"开":"关"),"手动搜索歌词","歌词提前 0.2 秒","歌词延后 0.2 秒",
            "重置偏移","字体大小","高亮颜色","繁简转换","清除这首的缓存并重新匹配"},i->{
            if(i==0){
                if(online){prefs.edit().putBoolean("online",false).apply();m.message("已关闭自动匹配");}
                else new AlertDialog.Builder(m).setTitle("允许在线匹配？")
                    .setMessage("缺少本地和内嵌歌词时，将歌名和歌手发送至 LRCLIB。服务会看到网络地址。歌词缓存在本机，可随时关闭。")
                    .setNegativeButton("取消",null).setPositiveButton("允许",(d,k)->{
                        prefs.edit().putBoolean("online",true).apply();if(m.song!=null)load(m.song);
                    }).show();
                return;
            }
            if(i==5){m.shelf.select("字体大小",new String[]{"小","标准","大","特大"},k->{
                prefs.edit().putInt("lyricSize",(Main.PHONE?14:19)+3*k).apply();rows.notifyDataSetChanged();
            });return;}
            if(i==6){m.shelf.select("高亮颜色",new String[]{"暖橙","薄荷","象牙白"},k->{
                prefs.edit().putInt("lyricColor",new int[]{Main.PEACH,Main.MINT,Main.PAPER}[k]).apply();rows.notifyDataSetChanged();
            });return;}
            if(i==7){
                if(Build.VERSION.SDK_INT<29){m.message("繁简转换需要 Android 10 以上");return;}
                m.shelf.select("繁简转换",new String[]{"原文","简体","繁體"},k->{
                    prefs.edit().putInt("script",k).apply();if(m.song!=null)load(m.song);
                });return;
            }
            if(job==null){m.message("请先播放一首歌曲");return;}
            if(i==1){
                m.shelf.input("将搜索词发送至 LRCLIB","歌名和歌手",q->{
                    int v=++version;m.message("正在搜索歌词…");m.extras.execute(()->search(job,v,q));
                });return;
            }
            if(i==8){cache(job.item).delete();load(job);return;}
            delta=i==4?0:delta+(i==2?200:-200);prefs.edit().putLong(key,delta).apply();refreshLabel();
            m.message("歌词偏移 "+delta+" ms");
        });
    }
}
