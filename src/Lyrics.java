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
import java.nio.charset.StandardCharsets;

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
        label.setOnClickListener(v->{
            if(!prefs.getBoolean("online",false))chooseSources(true,false);
            else settings();
        });
        label.setFocusable(false);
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
        list.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->{
            if(b-t!=ob-ot&&b>t&&current>=0&&hold==0)center(false);
        });
        list.setOnItemClickListener((v,row,i,id)->{
            if(m.song!=null&&lrc.timed){m.song.seek(lrc.lines.get(i).at-lrc.offset-delta-origin);hold=0;}
        });
    }
    void reset(){
        version++;lrc=new Lrc();current=highlight=-1;key="";origin=delta=hold=0;
        label.setText("正在查找歌词…");rows.notifyDataSetChanged();
    }
    private void repaint(int line){
        if(line<0||line>=lrc.lines.size())return;
        View v=list.getChildAt(line-list.getFirstVisiblePosition());
        if(v!=null)rows.getView(line,v,list);
    }
    private void center(boolean adjacent){
        int target=Math.max(0,list.getHeight()/2-m.px(26));
        View row=list.getChildAt(current-list.getFirstVisiblePosition());
        // Never animate through the entire song on load, seek or focus changes.
        if(adjacent&&row!=null&&!list.hasFocus())
            list.smoothScrollBy(row.getTop()-target,200);
        else list.setSelectionFromTop(current,target);
    }
    void update(long pos){
        if(!lrc.timed||panel.getVisibility()!=View.VISIBLE)return;
        point=pos+delta+origin;
        int line=lrc.index(point);
        int h=line<0?-1:lrc.lines.get(line).highlight(point+lrc.offset);
        int previous=current;
        boolean scroll=line!=previous;
        if(scroll||highlight!=h){
            current=line;highlight=h;
            // A full adapter refresh lets a TV ListView restore its old selection
            // (often row zero) on every word. Only rebind the affected views.
            if(scroll)repaint(previous);
            repaint(line);
        }
        boolean follow=hold>0&&SystemClock.uptimeMillis()>=hold;
        if(follow)hold=0;
        if(hold!=0||(!scroll&&!follow))return;
        if(line>=0)center(!follow&&previous>=0&&line==previous+1);
        else if(previous>=0)list.setSelectionFromTop(0,0);
    }
    File cache(Song s){
        return new File(m.getFilesDir(),UUID.nameUUIDFromBytes(s.key().getBytes(StandardCharsets.UTF_8))+".lrc");
    }
    static SharedPreferences.Editor forget(SharedPreferences.Editor edit,String id){
        return edit.remove("manual."+id).remove("lyricBy."+id).remove("checkAfter."+id).remove("checkedSources."+id);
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
            refreshLabel();rows.notifyDataSetChanged();
            if(!Main.PHONE&&parsed.lines.isEmpty()&&panel.getVisibility()==View.VISIBLE)m.expand(false);
            if(Main.PHONE)m.lyricSpace(!parsed.lines.isEmpty());
            update(job.position());
            if(current<0)list.setSelectionFromTop(0,0);
        });
    }
    void refreshLabel(){label.setText(source+(delta==0?"":"  "+(delta>0?"+":"")+delta+" ms"));}
    final LyricSources providers=new LyricSources();
    // Recheck plain-text caches once when the matching rules change.
    private static final int MATCH_REVISION=2<<8;
    int mask(){return prefs.getInt("lyricSources",1);}
    String sourceSummary(){
        return mask()==LyricSources.ALL?"全部 3 个":LyricSources.names(mask());
    }
    boolean valid(Engine job,Song s,int v){
        return v==version&&!job.cancelled&&job.item==s&&!Thread.currentThread().isInterrupted();
    }
    void load(Engine job){
        int v=++version;
        Song s=job.item;
        File f=cache(s);
        key="offset."+f.getName();delta=prefs.getLong(key,0);
        m.extras.execute(()->{
            if(!valid(job,s,v))return;
            String id=f.getName(),saved="",fallback="",labelText="";
            long originMs=0;
            if(f.exists())try{saved=Song.decode(java.nio.file.Files.readAllBytes(f.toPath()));}catch(IOException ignored){}
            String by=prefs.getString("lyricBy."+id,"");
            String suffix=by.isEmpty()?"":" · "+by;
            if(!saved.trim().isEmpty()&&prefs.getBoolean("manual."+id,false)){
                display(job,v,saved,"已选歌词"+suffix,0);return;
            }
            if(!s.lrc.isEmpty())try{
                String data=job.library.text(s.dir()+s.lrc);
                if(!data.trim().isEmpty()){
                    fallback=data;labelText="本地歌词";
                    originMs=s.cue&&Song.stem(s.lrc).equalsIgnoreCase(Song.stem(s.file()))?s.from:0;
                    if(LyricMatch.synchronizedText(data)){display(job,v,data,labelText,originMs);return;}
                }
            }catch(Exception ignored){}
            if(!job.embedded.trim().isEmpty()){
                if(LyricMatch.synchronizedText(job.embedded)){display(job,v,job.embedded,"内嵌歌词",s.from);return;}
                if(fallback.isEmpty()){fallback=job.embedded;labelText="内嵌歌词";originMs=s.from;}
            }
            boolean local=!fallback.isEmpty();
            if(!saved.trim().isEmpty()){
                if(LyricMatch.synchronizedText(saved)){display(job,v,saved,"缓存歌词"+suffix,0);return;}
                if(!local){fallback=saved;labelText="缓存歌词"+suffix;}
            }
            boolean plain=!fallback.isEmpty();
            if(plain)display(job,v,fallback,labelText,originMs);
            // Existing users consented to LRCLIB only, and only for missing lyrics.
            if(local&&!prefs.contains("lyricSources"))return;
            if(!prefs.getBoolean("online",false)){
                if(!plain)display(job,v,"",Main.PHONE?"在线匹配已关闭 · 点此开启":"在线匹配已关闭",0);
                return;
            }
            int sources=mask();
            if(plain&&prefs.getInt("checkedSources."+id,0)==(sources|MATCH_REVISION)&&
                    prefs.getLong("checkAfter."+id,0)>System.currentTimeMillis())return;
            lookup(job,s,v,sources,null,false,plain);
        });
    }
    void save(Engine job,Song s,int v,LyricSources.Hit hit,boolean pinned,boolean manual){
        if(!valid(job,s,v)||(!pinned&&!prefs.getBoolean("online",false)))return;
        File f=cache(s);
        File temp=null;
        try{
            temp=File.createTempFile("lyrics-",".tmp",f.getParentFile());
            java.nio.file.Files.write(temp.toPath(),hit.text.getBytes(StandardCharsets.UTF_8));
            if(!valid(job,s,v))return;
            java.nio.file.Files.move(temp.toPath(),f.toPath(),java.nio.file.StandardCopyOption.ATOMIC_MOVE);
            prefs.edit().putBoolean("manual."+f.getName(),pinned).putString("lyricBy."+f.getName(),hit.source).apply();
        }catch(IOException ignored){
            m.post(job,()->{if(v==version)m.message("未能保存歌词，本次仍可显示");});
        }finally{if(temp!=null)temp.delete();}
        display(job,v,hit.text,(manual?"手动匹配 · ":hit.direct?"原曲匹配 · ":"自动匹配 · ")+hit.source,0);
    }
    void lookup(Engine job,Song s,int v,int sources,String query,boolean once,boolean plain){
        if(!valid(job,s,v))return;
        boolean manual=query!=null;
        LyricSources.Target target=manual?null:m.online.lyricTarget(s);
        if(!manual&&(s.artist.trim().isEmpty()||s.title.trim().isEmpty())&&
                (target==null||!target.enabled(sources))){
            if(once)m.post(job,()->{if(v==version)m.message("缺少曲目信息，请用手动搜索");});
            else if(!plain)display(job,v,"","缺少歌名或歌手",0);
            return;
        }
        LyricSources.Results results;
        try{
            results=providers.search(sources,LyricSources.match(s.title,s.artist,job.duration),query,target,
                ()->valid(job,s,v)&&(manual||once||prefs.getBoolean("online",false)));
        }catch(InterruptedException ex){Thread.currentThread().interrupt();return;}
        catch(java.util.concurrent.RejectedExecutionException ex){return;}
        if(!valid(job,s,v))return;
        List<LyricSources.Hit> hits=results.hits;
        String error=results.failed==Integer.bitCount(sources)?"歌词源连接失败":results.failed>0?
            "部分歌词源未响应":"";
        if(manual){
            m.post(job,()->{
                if(!valid(job,s,v))return;
                if(hits.isEmpty()){m.message(error.isEmpty()?"没有找到歌词":error);return;}
                String[] names=new String[hits.size()];
                for(int i=0;i<names.length;i++){
                    LyricSources.Hit h=hits.get(i);
                    names[i]=(h.timed?"同步":"纯文本")+" · "+h.source+"  "+m.time(h.seconds*1000L)+"\n"+h.name+" · "+h.artist;
                }
                m.shelf.select(error.isEmpty()?"选择歌词版本":error,names,i->
                    m.extras.execute(()->save(job,s,v,hits.get(i),true,true)));
            });
            return;
        }
        LyricSources.Hit best=hits.isEmpty()?null:hits.get(0);
        if(best!=null&&best.timed){save(job,s,v,best,once,false);return;}
        if(once){
            m.post(job,()->{
                if(v!=version)return;
                String reason=error.isEmpty()?"未找到同步歌词":error;
                m.message(reason+(lrc.lines.isEmpty()?"，可尝试手动搜索":"，已保留原歌词"));
            });
            return;
        }
        if(!prefs.getBoolean("online",false))return;
        if(plain||best!=null){
            String id=cache(s).getName();
            long wait=results.failed==0?86400000L:300000L;
            prefs.edit().putInt("checkedSources."+id,sources|MATCH_REVISION).putLong("checkAfter."+id,System.currentTimeMillis()+wait).apply();
            if(!plain)save(job,s,v,best,false,false);
        }else display(job,v,"",error.isEmpty()?"未匹配到歌词":error,0);
    }
    void toggleOnline(){
        if(prefs.getBoolean("online",false)){
            prefs.edit().putBoolean("online",false).apply();
            if(m.song!=null)load(m.song);
            m.message("已关闭自动匹配");return;
        }
        chooseSources(true,false);
    }
    void chooseSources(boolean enable,boolean once){
        Engine job=m.song;
        Song selected=job==null?null:job.item;
        int initial=prefs.getInt("lyricSources",once||enable?LyricSources.ALL:1);
        LinearLayout box=m.line(true);
        box.setPadding(m.px(18),0,m.px(18),0);
        CheckBox[] items=new CheckBox[LyricSources.NAMES.length];
        for(int i=0;i<items.length;i++){
            CheckBox item=items[i]=new CheckBox(m);
            item.setText(LyricSources.NAMES[i]);item.setChecked((initial&(1<<i))!=0);
            m.add(box,item,-1,42,0);
        }
        String why=once?"只查当前曲目。找到匹配的同步歌词才会替换已选歌词。":
            "开启后优先按原平台曲目 ID 找同步歌词，未命中再按歌名、歌手和时长匹配。保留手动选定的版本。";
        AlertDialog dlg=new LumaDialog(m).setTitle(once?"查找同步歌词":enable?"开启在线匹配":"歌词来源")
            .setMessage(why+"\n所选服务会收到搜索词和网络地址。歌词只缓存在本机。")
            .setView(box).setNegativeButton("取消",null).setPositiveButton(once?"查找":enable?"开启":"保存",null).create();
        dlg.show();
        dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view->{
            int bits=0;
            for(int i=0;i<items.length;i++)if(items[i].isChecked())bits|=1<<i;
            if(bits==0){m.message("请至少选择一个歌词源");return;}
            dlg.dismiss();
            if(once){
                if(job==null||m.song!=job||job.item!=selected){m.message("曲目已切换");return;}
                int v=++version,chosen=bits;
                m.message("正在查找同步歌词…");
                m.extras.execute(()->lookup(job,selected,v,chosen,null,true,false));
                return;
            }
            SharedPreferences.Editor change=prefs.edit().putInt("lyricSources",bits);
            if(enable)change.putBoolean("online",true);
            change.apply();
            if(m.song!=null)load(m.song);
        });
    }
    void settings(){
        Engine job=m.song;
        if(job==null){m.settings(true);return;}
        Song selected=job.item;
        boolean enabled=prefs.getBoolean("online",false);
        m.shelf.select("本首歌词",new String[]{enabled?"自动匹配 · "+sourceSummary():"开启自动匹配歌词",
            "查找同步歌词","手动搜索歌词","歌词提前 0.2 秒","歌词延后 0.2 秒",
            "重置偏移","清除这首的缓存并重新匹配","歌词显示与在线设置"},n->{
            if(n==0){chooseSources(!enabled,false);return;}
            int i=n-1;
            if(i==6){m.settings(true);return;}
            if(m.song!=job||job.item!=selected){m.message("曲目已切换，请重新打开");return;}
            if(i==0){chooseSources(false,true);return;}
            if(i==1){
                int sources=mask();
                m.shelf.input("将搜索词发送至 "+LyricSources.names(sources),"歌名和歌手",q->{
                    if(m.song!=job||job.item!=selected){m.message("曲目已切换，请重新打开");return;}
                    int v=++version;m.message("正在搜索歌词…");
                    m.extras.execute(()->lookup(job,selected,v,sources,q,false,false));
                });return;
            }
            if(i==5){
                File file=cache(selected);
                if(file.exists()&&!file.delete()){m.message("无法清除缓存");return;}
                String id=file.getName();
                forget(prefs.edit(),id).apply();
                load(job);return;
            }
            delta=i==4?0:delta+(i==2?200:-200);prefs.edit().putLong(key,delta).apply();refreshLabel();
            m.message("歌词偏移 "+delta+" ms");
        });
    }
}
