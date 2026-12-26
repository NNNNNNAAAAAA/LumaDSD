package net.lumadsd.tv;

import android.app.*;
import android.content.*;
import android.view.*;
import android.graphics.*;
import android.os.*;
import android.text.*;
import android.animation.ValueAnimator;
import android.widget.*;
import java.util.*;
import java.io.*;
import java.nio.charset.StandardCharsets;

final class Lyrics {
    final Main m;
    final TimingSync sync;
    final SharedPreferences prefs;
    final LinearLayout panel;
    final ListView list;
    final TextView label;
    final BaseAdapter rows;
    Lrc lrc=new Lrc();
    long delta,origin,hold,point;
    int current=-1;
    private int movement;
    private ValueAnimator slide;
    // Keep the stored IDs independent of the order in the picker.
    static final int PRECISE=0,SMART=1,LINE=2,AI=3;
    private static final String[] STYLES={"精准同步","智能跟唱","整句高亮","AI 智能跟唱（实验）"};
    private static final int[] ORDER={AI,SMART,PRECISE,LINE};
    private final Paint dot=new Paint(Paint.ANTI_ALIAS_FLAG);
    int dots;
    AiSinger ai;
    private boolean frameQueued;
    private final Runnable frame=this::onFrame;
    private boolean running(){
        Engine job=m.song;
        return m.resumed&&job!=null&&!job.cancelled&&!job.paused&&!job.buffering&&!job.seeking
            &&lrc.timed&&panel.isShown();
    }
    void stopFrame(){
        if(frameQueued){list.removeCallbacks(frame);frameQueued=false;}
    }
    private void requestFrame(){
        if(!frameQueued&&running()){
            frameQueued=true;list.postOnAnimation(frame);
        }
    }
    private void onFrame(){
        frameQueued=false;
        if(running())update(m.song.position());
    }
    void tick(long pos){
        if(!frameQueued)update(pos);
    }
    void wake(){
        if(!running())stopFrame();
        if(m.resumed&&m.song!=null&&lrc.timed&&panel.isShown())update(m.song.position());
    }
    int aiLead(){return delta==0?configuredLead():0;}
    private int configuredLead(){return AiDisplay.limit(prefs.getInt("aiLeadMs",AiDisplay.defaultLead(m.television)));}
    String leadLabel(){
        int ms=configuredLead();
        return ms==0?"不补偿":(ms>0?"提前 ":"延后 ")+Math.abs(ms)+" ms";
    }
    private void retime(){
        if(ai!=null)ai.display.setLead(aiLead());
        wake();
    }
    private void setLead(int ms){
        prefs.edit().putInt("aiLeadMs",AiDisplay.limit(ms)).apply();
        retime();
    }
    void tuneAi(){tuneAi(false);}
    private void tuneAi(boolean fromPlayer){
        LinearLayout box=m.line(true);
        box.setPadding(m.px(18),m.px(6),m.px(18),m.px(6));
        TextView value=m.text(leadLabel(),22,Main.PEACH);value.setGravity(Gravity.CENTER);
        m.add(box,value,-1,46,0);
        LinearLayout buttons=m.line(false);m.add(box,buttons,-1,48,0);
        m.add(buttons,m.button("延后 20 ms",()->{
            setLead(configuredLead()-20);value.setText(leadLabel());
        }),0,-1,1);
        m.gap(buttons,9);
        m.add(buttons,m.button("提前 20 ms",()->{
            setLead(configuredLead()+20);value.setText(leadLabel());
        }),0,-1,1);
        m.gap(box,12);
        String hint="人声先响就选提前，歌词先亮就选延后。只调本机 AI 估算，真实逐字和单曲偏移优先。";
        if(delta!=0)hint+="\n本首已设偏移，重置偏移后才使用此项。";
        TextView note=m.text(hint,14,Main.MUTED);note.setSingleLine(false);
        m.add(box,note,-1,-2,0);
        AlertDialog.Builder builder=new LumaDialog(m).setTitle("AI 跟唱微调").setView(box)
            .setNeutralButton("恢复默认",(d,i)->{prefs.edit().remove("aiLeadMs").apply();retime();})
            .setPositiveButton("完成",null);
        if(!m.television)builder.setNegativeButton("不补偿",(d,i)->setLead(0));
        AlertDialog dialog=builder.create();
        // Keep the words visible while listening. The settings page uses a centered dialog.
        dialog.show();
        if(fromPlayer&&panel.isShown()&&lrc.timed){
            Window w=dialog.getWindow();
            WindowManager.LayoutParams p=w.getAttributes();
            p.dimAmount=.12f;
            if(Main.PHONE){
                p.gravity=Gravity.CENTER_HORIZONTAL|(m.immersive?Gravity.BOTTOM:Gravity.TOP);
                p.y=m.px(10);
            }else{
                p.gravity=Gravity.START|Gravity.CENTER_VERTICAL;
                p.x=m.px(26);p.width=m.px(350);
            }
            w.setAttributes(p);
        }
    }
    int style(){return Math.max(0,Math.min(AI,prefs.getInt("lyricStyle",SMART)));}
    String styleName(){return STYLES[style()];}
    void chooseStyle(){
        String[] choices=new String[ORDER.length];
        int selected=0,mode=style();
        for(int i=0;i<ORDER.length;i++){
            choices[i]=STYLES[ORDER[i]];
            if(mode==ORDER[i])selected=i;
        }
        new LumaDialog(m).setTitle("歌词跟唱").setSingleChoiceItems(choices,selected,(d,i)->{
            int choice=ORDER[i];
            prefs.edit().putInt("lyricStyle",choice).apply();
            if(choice!=mode){
                stopAi();
                if(choice==AI&&m.song!=null){
                    attachAi(m.song);
                    if(ai!=null)ai.cache.exchange(false);
                }
            }
            d.dismiss();rows.notifyDataSetChanged();hold=1;wake();
            if(!lrc.lines.isEmpty())refreshLabel();
            m.message(choice==AI?"优先真实逐字，逐行歌词按播放分析。估算可能有偏差，已开启 WebDAV 时自动同步":
                choice==SMART?"优先真实逐字，只有整句时间时模拟逐字":
                choice==PRECISE?"仅使用歌词自带的逐字或整句时间":"按整句高亮，不逐字着色");
        }).setNegativeButton("取消",null).show();
    }
    void stopAi(){
        if(ai!=null){ai.close();ai=null;}
    }
    private void attachAi(Engine job){
        if(style()!=AI||!lrc.timed||lrc.lines.size()<2||job.cancelled)return;
        BitSet pending=new BitSet();
        for(int i=0;i<lrc.lines.size();i++){
            Lrc.Line line=lrc.lines.get(i);
            if(!line.words&&VoiceAlign.units(line.text)!=null)pending.set(i);
        }
        if(!pending.isEmpty())ai=new AiSinger(this,job,lrc,sync.input,pending);
    }
    void toggleCountdown(){
        prefs.edit().putBoolean("lyricCountdown",!prefs.getBoolean("lyricCountdown",true)).apply();
        if(m.song!=null)update(m.song.position());
    }

    // Keep the text layout stable. Only the current row paints a second, clipped
    // pass over the glyphs, using the audio clock even after a pause or seek.
    final class LyricRow extends TextView {
        int index=-1,ink;
        boolean sweep;
        final Path sung=new Path();
        LyricRow(){
            super(Lyrics.this.m);
            setGravity(Gravity.CENTER);setPadding(m.px(5),m.px(8),m.px(5),m.px(8));
        }
        void bind(int i,boolean fade){
            boolean same=index==i;
            index=i;
            Lrc.Line line=lrc.lines.get(i);
            boolean active=i==current;
            ink=prefs.getInt("lyricColor",Main.PEACH);
            int mode=style();
            sweep=active&&lrc.timed&&mode!=LINE&&(mode==SMART||mode==AI||line.words);
            if(!line.text.contentEquals(getText()))setText(line.text);
            setTextSize(0,m.px(prefs.getInt("lyricSize",Main.PHONE?17:22)));
            int color=active?(sweep?0xffcad5dc:ink):Main.MUTED;
            animate().cancel();
            if(fade&&same){
                setAlpha(0.76f);
                animate().alpha(1f).setDuration(240).start();
            }else setAlpha(1f);
            setTextColor(color);
            invalidate();
        }
        private void drawCountdown(Canvas canvas,Layout layout){
            float step=m.px(Main.PHONE?10:12);
            float x=getTotalPaddingLeft()+layout.getLineLeft(0)-step*3;
            float y=getTotalPaddingTop()+(layout.getLineTop(0)+layout.getLineBottom(0))/2f;
            // Wrapped or full-width lines use the existing padding. Never reflow text.
            if(x<step/2||layout.getParagraphDirection(0)<0){
                x=getWidth()/2f-step;
                y=getTotalPaddingTop()/2f;
            }
            dot.setColor(ink);
            for(int i=0;i<3;i++){
                dot.setAlpha(i<dots?255:76);
                canvas.drawCircle(x+step*i,y,step*.26f,dot);
            }
        }
        @Override protected void onDraw(Canvas canvas){
            super.onDraw(canvas);
            Layout layout=getLayout();
            if(dots>0&&index==current+1&&layout!=null)drawCountdown(canvas,layout);
            if(!sweep||index!=current||index<0||index>=lrc.lines.size()||layout==null)return;
            // Line selection and painting use the same playback sample for this frame.
            long now=point+lrc.offset;
            long next=index+1<lrc.lines.size()?lrc.lines.get(index+1).at:Long.MAX_VALUE;
            Lrc.Line line=lrc.lines.get(index);
            float edge=ai!=null&&!line.words?ai.progress(index,now,next):line.progress(now,next);
            int stopAt=line.vocalLength();
            if(line.words)stopAt=Math.max(stopAt,line.spans.lastEntry().getValue());
            if(edge<stopAt&&now<next)requestFrame();
            if(edge<=0)return;
            sung.rewind();
            for(int n=0;n<layout.getLineCount();n++){
                int start=layout.getLineStart(n),end=layout.getLineVisibleEnd(n);
                if(edge<=start)break;
                float left=layout.getLineLeft(n),right=layout.getLineRight(n);
                if(edge<end){
                    int a=(int)edge,b=a+1;
                    if(a>start&&Character.isLowSurrogate(line.text.charAt(a)))a--;
                    if(b<end&&Character.isLowSurrogate(line.text.charAt(b)))b++;
                    boolean rtl=layout.getParagraphDirection(n)<0;
                    float x=layout.getPrimaryHorizontal(a);
                    float y=b==end?(rtl?left:right):layout.getPrimaryHorizontal(b);
                    float bound=x+(y-x)*(edge-a)/(b-a);
                    if(rtl)left=bound;else right=bound;
                }
                sung.addRect(left,layout.getLineTop(n),right,layout.getLineBottom(n),Path.Direction.CW);
            }
            int save=canvas.save();
            canvas.translate(getTotalPaddingLeft(),getTotalPaddingTop());
            canvas.clipPath(sung);
            int old=getPaint().getColor();
            getPaint().setColor(ink);
            layout.draw(canvas);
            getPaint().setColor(old);
            canvas.restoreToCount(save);
        }
    }
    volatile int version;
    String key="",source="";
    Lyrics(Main m){
        this.m=m;prefs=m.prefs;sync=new TimingSync(this);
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
        list.setOnTouchListener((v,e)->{stopSlide();hold=SystemClock.uptimeMillis()+3500;return false;});
        list.setOnKeyListener((v,k,e)->{if(k==19||k==20){stopSlide();hold=SystemClock.uptimeMillis()+4500;}return false;});
        rows=new BaseAdapter(){
            public int getCount(){return lrc.lines.size();}
            public Object getItem(int i){return lrc.lines.get(i);}
            public long getItemId(int i){return i;}
            public View getView(int i,View old,ViewGroup parent){
                LyricRow v=old==null?new LyricRow():(LyricRow)old;
                v.setTranslationY(0);v.bind(i,false);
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
        stopFrame();stopAi();stopSlide();version++;lrc=new Lrc();current=-1;dots=0;key="";origin=delta=hold=0;
        label.setText("正在查找歌词…");rows.notifyDataSetChanged();
    }
    private void repaint(int line){
        if(line<0||line>=lrc.lines.size())return;
        View v=list.getChildAt(line-list.getFirstVisiblePosition());
        if(v!=null)((LyricRow)v).bind(line,true);
    }
    private void shift(float amount){
        for(int i=0;i<list.getChildCount();i++)list.getChildAt(i).setTranslationY(amount);
    }
    private void stopSlide(){
        movement++;
        if(slide!=null){slide.cancel();slide=null;shift(0);}
    }
    private void center(boolean adjacent){
        View row=list.getChildAt(current-list.getFirstVisiblePosition());
        float before=row==null?0:row.getY();
        int target=Math.max(0,(list.getHeight()-(row==null?m.px(52):row.getHeight()))/2);
        stopSlide();
        // Move the D-pad selection and the viewport together. Animate only the
        // measured displacement after ListView has clamped the first/last rows.
        list.setSelectionFromTop(current,target);
        if(!adjacent||row==null||!ValueAnimator.areAnimatorsEnabled())return;
        int token=movement;
        list.getViewTreeObserver().addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener(){
            public boolean onPreDraw(){
                list.getViewTreeObserver().removeOnPreDrawListener(this);
                if(token!=movement||hold!=0)return true;
                View now=list.getChildAt(current-list.getFirstVisiblePosition());
                if(now==null)return true;
                float distance=before-now.getTop();
                if(Math.abs(distance)<1||Math.abs(distance)>list.getHeight()/2f)return true;
                shift(distance);
                slide=ValueAnimator.ofFloat(distance,0);
                slide.setDuration(380);
                slide.setInterpolator(new android.view.animation.PathInterpolator(.22f,.7f,.25f,1f));
                slide.addUpdateListener(a->shift((Float)a.getAnimatedValue()));
                slide.start();
                return true;
            }
        });
    }
    void update(long pos){
        if(!lrc.timed||!panel.isShown())return;
        long media=pos+delta+origin;
        int line=ai==null?lrc.index(media):ai.display.index(media);
        point=media+(ai==null?0:ai.display.advance(line));
        long upcoming=media+(ai==null?0:ai.display.advance(line+1));
        int previous=current;
        boolean scroll=line!=previous;
        int count=prefs.getBoolean("lyricCountdown",true)?lrc.countdown(line,upcoming):0;
        // The normal player tick is 120 ms. Wake on vsync just before a boundary,
        // even in an intro, a pause between lines, or after the row is fully filled.
        if(line+1<lrc.lines.size()){
            long left=lrc.lines.get(line+1).at-upcoming-lrc.offset;
            if(left<=200||lrc.lines.get(line+1).leadIn&&left<=3200&&left%1000<=200)requestFrame();
        }
        if(scroll||count!=dots){
            int first=list.getFirstVisiblePosition();
            View old=list.getChildAt(previous+1-first),next=list.getChildAt(line+1-first);
            if(dots>0&&old!=null)old.invalidate();
            dots=count;
            if(dots>0&&next!=null)next.invalidate();
        }
        if(scroll){
            current=line;
            refreshLabel();
            repaint(previous);
            repaint(line);
        }else{
            View active=list.getChildAt(line-list.getFirstVisiblePosition());
            if(active!=null&&((LyricRow)active).sweep)active.invalidate();
        }
        boolean follow=hold>0&&SystemClock.uptimeMillis()>=hold;
        if(follow)hold=0;
        if(hold!=0||(!scroll&&!follow))return;
        if(line>=0)center(!follow&&previous>=0&&line==previous+1);
        else if(previous>=0){stopSlide();list.setSelectionFromTop(0,0);}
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
        Song song=job.item;
        String converted=convert(raw);
        Lrc parsed=Lrc.parse(converted);
        m.post(job,()->{
            if(version!=v)return;
            stopFrame();stopAi();stopSlide();lrc=parsed;current=-1;dots=0;origin=base;hold=0;
            source=parsed.lines.isEmpty()?(raw.isEmpty()?labelText:"暂无歌词"):labelText+(parsed.timed?"":" · 纯文本");
            refreshLabel();rows.notifyDataSetChanged();
            if(!Main.PHONE&&parsed.lines.isEmpty()&&panel.getVisibility()==View.VISIBLE)m.expand(false);
            if(Main.PHONE)m.lyricSpace(!parsed.lines.isEmpty());
            sync.displayed(job,song,v,parsed,converted);
            attachAi(job);update(job.position());refreshLabel();
            if(current<0)list.setSelectionFromTop(0,0);
        });
    }
    void refreshLabel(){
        int mode=style();
        boolean words=current<0?lrc.words:lrc.lines.get(current).words;
        String kind=!lrc.timed?"":mode==LINE?" · 逐句":words?" · 逐字":mode==AI?
            " · "+(ai==null?"模拟逐字":ai.status(current)):mode==SMART?" · 模拟逐字":" · 逐句";
        String text=source+kind+(delta==0?"":"  "+(delta>0?"+":"")+delta+" ms");
        if(!text.contentEquals(label.getText()))label.setText(text);
    }
    final LyricSources providers=new LyricSources();
    private static final int MATCH_REVISION=4<<8;
    static int quality(String text){
        if(text.trim().isEmpty())return 0;
        Lrc parsed=Lrc.parse(text);
        return !parsed.timed||parsed.lines.size()<2?1:parsed.words?3:2;
    }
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
            int quality=0;
            if(!s.lrc.isEmpty())try{
                String data=job.library.text(s.dir()+s.lrc);
                if(!data.trim().isEmpty()){
                    fallback=data;labelText="本地歌词";
                    originMs=s.cue&&Song.stem(s.lrc).equalsIgnoreCase(Song.stem(s.file()))?s.from:0;
                    quality=quality(data);
                }
            }catch(Exception ignored){}
            int embedded=quality(job.embedded);
            if(embedded>quality){
                quality=embedded;fallback=job.embedded;labelText="内嵌歌词";originMs=s.from;
            }
            boolean local=!fallback.isEmpty();
            int cached=quality(saved);
            if(cached>quality){
                quality=cached;fallback=saved;labelText="缓存歌词"+suffix;originMs=0;
            }
            if(quality>0)display(job,v,fallback,labelText,originMs);
            if(quality==3)return;
            // Existing users consented to LRCLIB only, and only for missing lyrics.
            if(local&&!prefs.contains("lyricSources"))return;
            if(!prefs.getBoolean("online",false)){
                if(quality==0)display(job,v,"",Main.PHONE?"在线匹配已关闭 · 点此开启":"在线匹配已关闭",0);
                return;
            }
            int sources=mask();
            if(quality==2&&(sources&LyricSources.NETEASE)==0)return;
            if(quality>0&&prefs.getInt("checkedSources."+id,0)==(sources|MATCH_REVISION)&&
                    prefs.getLong("checkAfter."+id,0)>System.currentTimeMillis())return;
            lookup(job,s,v,sources,null,false,quality);
        });
    }
    void save(Engine job,Song s,int v,LyricSources.Hit hit,boolean pinned,boolean manual,boolean alreadyShown){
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
        if(!alreadyShown)display(job,v,hit.text,(manual?"手动匹配 · ":hit.direct?"原曲匹配 · ":"自动匹配 · ")+hit.source,0);
    }
    void lookup(Engine job,Song s,int v,int sources,String query,boolean once,int existing){
        if(!valid(job,s,v))return;
        boolean manual=query!=null;
        int searchMask=existing==2?sources&LyricSources.NETEASE:sources;
        LyricSources.Target target=manual?null:m.online.lyricTarget(s);
        if(!manual&&(s.artist.trim().isEmpty()||s.title.trim().isEmpty())&&
                (target==null||!target.enabled(searchMask))){
            if(once)m.post(job,()->{if(v==version)m.message("缺少曲目信息，请用手动搜索");});
            else if(existing==0)display(job,v,"","缺少歌名或歌手",0);
            return;
        }
        LyricSources.Results results;
        try{
            results=providers.search(searchMask,LyricSources.match(s.title,s.artist,job.duration),query,target,
                ()->valid(job,s,v)&&(manual||once||prefs.getBoolean("online",false)),
                hit->{if(!once&&existing<2&&valid(job,s,v))display(job,v,hit.text,"原曲匹配 · "+hit.source,0);});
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
                    names[i]=(h.words?"逐字":h.timed?"同步":"纯文本")+" · "+h.source+"  "+m.time(h.seconds*1000L)+"\n"+h.name+" · "+h.artist;
                }
                m.shelf.select(error.isEmpty()?"选择歌词版本":error,names,i->
                    m.extras.execute(()->save(job,s,v,hits.get(i),true,true,false)));
            });
            return;
        }
        LyricSources.Hit best=hits.isEmpty()?null:hits.get(0);
        if(!once&&(best==null?existing>0:!best.preferredWords)){
            String id=cache(s).getName();
            long wait=results.failed==0?86400000L:300000L;
            prefs.edit().putInt("checkedSources."+id,sources|MATCH_REVISION).putLong("checkAfter."+id,System.currentTimeMillis()+wait).apply();
        }
        if(existing==2&&(best==null||!best.preferredWords))return;
        if(best!=null&&best.timed){
            save(job,s,v,best,once,false,!once&&existing<2&&results.previewed==best);
            return;
        }
        if(once){
            m.post(job,()->{
                if(v!=version)return;
                String reason=error.isEmpty()?"未找到同步歌词":error;
                m.message(reason+(lrc.lines.isEmpty()?"，可尝试手动搜索":"，已保留原歌词"));
            });
            return;
        }
        if(!prefs.getBoolean("online",false))return;
        if(existing>0)return;
        if(best!=null)save(job,s,v,best,false,false,false);
        else display(job,v,"",error.isEmpty()?"未匹配到歌词":error,0);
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
            "优先匹配逐字歌词。已有整句歌词时也会向勾选的网易云音乐查询逐字版本。保留手动选定的版本。";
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
                m.extras.execute(()->lookup(job,selected,v,chosen,null,true,0));
                return;
            }
            SharedPreferences.Editor change=prefs.edit().putInt("lyricSources",bits);
            if(enable)change.putBoolean("online",true);
            change.apply();
            if(m.song!=null)load(m.song);
        });
    }
    // Freeze the reference instant while the listener picks the line they just heard.
    void align(Engine job,Song selected){
        Lrc shown=lrc;
        if(!shown.timed||shown.lines.isEmpty()||key.isEmpty()){m.message("需要带时间轴的歌词");return;}
        long pos=job.position();
        String[] choices=new String[shown.lines.size()];
        for(int i=0;i<choices.length;i++){
            Lrc.Line line=shown.lines.get(i);
            choices[i]=String.format(Locale.ROOT,"%02d:%02d  %s",line.at/60000,line.at/1000%60,line.text);
        }
        m.shelf.select(String.format(Locale.ROOT,"选择 %02d:%02d 时唱到的那一句",pos/60000,pos/1000%60),choices,i->{
            if(m.song!=job||job.item!=selected||shown!=lrc){m.message("曲目或歌词已切换");return;}
            delta=shown.align(i,pos,origin);
            prefs.edit().putLong(key,delta).apply();
            hold=0;retime();refreshLabel();
            m.message("已校准本首歌词，可在歌词设置中重置偏移");
        });
    }
    void settings(){
        Engine job=m.song;
        if(job==null){m.settings(true);return;}
        Song selected=job.item;
        boolean enabled=prefs.getBoolean("online",false);
        boolean tune=style()==AI;
        ArrayList<String> options=new ArrayList<>(Arrays.asList(enabled?"自动匹配 · "+sourceSummary():"开启自动匹配歌词",
            "查找同步歌词","手动搜索歌词","歌词提前 0.2 秒","歌词延后 0.2 秒",
            "重置偏移","清除这首的缓存并重新匹配","歌词显示与在线设置","按当前播放位置校准歌词","歌词跟唱 · "+styleName()));
        if(tune)options.add(1,"AI 跟唱微调 · "+(delta==0?leadLabel():"本首偏移优先"));
        m.shelf.select("本首歌词",options.toArray(new String[0]),pick->{
            if(tune&&pick==1){tuneAi(true);return;}
            int n=tune&&pick>1?pick-1:pick;
            if(n==9){chooseStyle();return;}
            if(n==0){chooseSources(!enabled,false);return;}
            int i=n-1;
            if(i==6){m.settings(true);return;}
            if(m.song!=job||job.item!=selected){m.message("曲目已切换，请重新打开");return;}
            if(i==7){align(job,selected);return;}
            if(i==0){chooseSources(false,true);return;}
            if(i==1){
                int sources=mask();
                m.shelf.input("将搜索词发送至 "+LyricSources.names(sources),"歌名和歌手",selected.title.trim(),q->{
                    if(m.song!=job||job.item!=selected){m.message("曲目已切换，请重新打开");return;}
                    int v=++version;m.message("正在搜索歌词…");
                    m.extras.execute(()->lookup(job,selected,v,sources,q,false,0));
                });return;
            }
            if(i==5){
                File file=cache(selected);
                if(file.exists()&&!file.delete()){m.message("无法清除缓存");return;}
                String id=file.getName();
                forget(prefs.edit(),id).apply();
                load(job);return;
            }
            delta=i==4?0:delta+(i==2?200:-200);prefs.edit().putLong(key,delta).apply();retime();refreshLabel();
            m.message("歌词偏移 "+delta+" ms");
        });
    }
}
