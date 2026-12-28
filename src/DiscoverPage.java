package net.lumadsd.tv;

import android.graphics.*;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.util.*;
import net.lumadsd.tv.Discovery.Tile;

/** Library discovery shares the regular song list, history, queue and playback controls. */
final class DiscoverPage extends LinearLayout {
    final CollectionPage page;
    final Main m;
    final TextView[] tabs=new TextView[Discovery.TABS.length];
    final TextView summary,scopeButton,hint,empty,action;
    final LinearLayout cards,placeholder;
    final ScrollView scroll;
    final int columns=Main.PHONE?3:6;
    final List<Poster> posters=new ArrayList<>();
    private Bitmap art;
    Discovery model;
    int scope,section,selected;
    private int generation;
    private boolean indexing,busy,wantsGrid;
    private CollectionPage.State waiting;
    private static final String[] HELP={
        "按收藏、常听歌手和播放习惯推荐",
        "按流派和心情标签搭配",
        "按流派和场景标签搭配",
        "优先用流派标签，缺失时参考专辑和目录",
        "按语种标签和目录分类",
        "按原始音频分类，与当前输出设置无关"
    };
    DiscoverPage(CollectionPage page){
        super(page.m);this.page=page;m=page.m;
        setOrientation(VERTICAL);
        LinearLayout row=m.line(false);m.add(this,row,-1,40,0);
        m.add(row,m.button("‹ 返回",page::back),60,36,0);m.gap(row,10);
        summary=m.text("",14,Main.MUTED);m.add(row,summary,0,36,1);
        m.add(row,m.button("偏好",this::settings),54,36,0);m.gap(row,7);
        scopeButton=m.button("",this::chooseSource);m.add(row,scopeButton,96,36,0);
        LinearLayout bar=m.line(false);m.add(this,bar,-1,47,0);
        for(int i=0;i<tabs.length;i++){
            int tab=i;
            TextView label=tabs[i]=m.button(Discovery.TABS[i],()->change(tab,scope));
            label.setId(View.generateViewId());
            label.setTextSize(0,m.px(15));label.setOnFocusChangeListener((v,focus)->style());
            label.setOnKeyListener((v,k,e)->{
                if(k!=KeyEvent.KEYCODE_DPAD_DOWN||e.getAction()!=KeyEvent.ACTION_DOWN)return false;
                focusGrid();return true;
            });
            m.add(bar,label,0,39,1);
        }
        hint=m.text("",13,Main.MUTED);m.add(this,hint,-1,26,0);
        scroll=new ScrollView(m);
        scroll.setOverScrollMode(OVER_SCROLL_NEVER);scroll.setVerticalScrollBarEnabled(false);
        scroll.setFocusable(false);
        cards=m.line(true);scroll.addView(cards,-1,-2);m.add(this,scroll,-1,0,1);
        placeholder=m.line(true);placeholder.setGravity(Gravity.CENTER);
        empty=m.text("",15,Main.MUTED);empty.setSingleLine(false);empty.setGravity(Gravity.CENTER);
        m.add(placeholder,empty,-1,-2,0);m.gap(placeholder,16);
        action=m.button("扫描曲库",()->{
            if(allExcluded())page.manageExclusions();
            else if(scope!=Discovery.ALL)change(section,Discovery.ALL);
            else page.shelf.scanMenu();
        });
        m.add(placeholder,action,128,40,0);
        m.add(this,placeholder,-1,0,1);
    }
    private boolean personal(){return m.prefs.getBoolean("personalMix",true);}
    private void settings(){
        boolean enabled=personal();
        page.shelf.select("推荐偏好",new String[]{
            "排除歌手 · "+page.excluded.size()+" 位\n发现页隐藏这些歌手的独唱和合唱",
            (enabled?"关闭":"开启")+"个性推荐\n仅在本机使用收藏、最近播放、听完和跳过记录",
            "清除听完和跳过记录\n保留收藏与最近播放",
            "扫描曲库\n从文件标签补充流派和音频信息"},i->{
            if(i==0)page.manageExclusions();
            else if(i==1){
                m.prefs.edit().putBoolean("personalMix",!enabled).apply();
                change(section,scope);
            }else if(i==2){
                new LumaDialog(m).setTitle("清除推荐记录？").setMessage("会删除本机的听完和跳过记录，保留收藏与最近播放。")
                    .setNegativeButton("取消",null).setPositiveButton("清除",(d,n)->{
                        page.shelf.serial.execute(()->{
                            page.shelf.db.clearFeedback();
                            page.shelf.info("已清除听完和跳过记录");
                        });
                    }).show();
            }else page.shelf.scanMenu();
        });
    }
    private void chooseSource(){
        String[] options=Discovery.SOURCES.clone();
        for(int i=0;i<options.length;i++)options[i]=(scope==i?"✓  ":"")+options[i]+(model==null?"":"  ·  "+model.size(i)+" 首");
        page.shelf.select("发现范围",options,i->change(section,i));
    }
    void change(int tab,int source){
        section=tab;scope=source;selected=0;
        show(false);
        if(!Main.PHONE)focusGrid();
    }
    void invalidateLibrary(){
        generation++;indexing=busy=false;model=null;waiting=null;
    }
    void trim(){
        if(!isShown()){
            art=null;
            if(page.state.tile==null)invalidateLibrary();
        }
    }
    private Bitmap readArt(){
        try(InputStream input=m.getAssets().open("discovery.webp")){
            BitmapFactory.Options opts=new BitmapFactory.Options();
            opts.inSampleSize=m.lowRam?2:1;
            return BitmapFactory.decodeStream(input,null,opts);
        }catch(IOException ignored){return null;}
    }
    private void index(){
        if(indexing||page.loading)return;
        indexing=true;
        int request=generation;
        Map<String,Integer> bySource=new HashMap<>();
        bySource.put(Index.OFF,Discovery.LOCAL);
        for(Catalog.Entry e:m.catalog.entries)if(!e.groupOnly())bySource.put(e.id,e.local()?Discovery.LOCAL:Discovery.SMB);
        for(String id:page.labels.keySet())if(Online.is(id)&&m.online.enabled(id))bySource.put(id,Discovery.ONLINE);
        List<Song> tracks=page.all;
        Map<String,String[]> credits=page.artists.identities;
        Set<String> blocked=new HashSet<>(page.excluded.keySet());
        CollectionPage.State detail=page.state;
        Bitmap cached=art;
        page.shelf.serial.execute(()->{
            Discovery built=new Discovery(tracks,bySource,credits,blocked,page.shelf.db.genreChoices());
            ArrayList<Song> updated=detail.tile!=null&&detail.tile.genre()?built.group(detail.scope,detail.tile):null;
            Bitmap decoded=cached==null?readArt():cached;
            page.shelf.post(()->{
                if(request!=generation)return;
                indexing=false;model=built;art=decoded;
                CollectionPage.State retry=waiting;
                waiting=null;
                if(page.discovering())show(true);
                else if(retry!=null&&page.state==retry&&page.isShown())open(retry.tile,true);
                else if(page.state==detail&&updated!=null){
                    page.remember();detail.tracks=updated;page.render(true);
                    if(!Main.PHONE&&page.isShown()&&page.rows.isEmpty())page.back.requestFocus();
                }
            });
        });
    }
    private void style(){
        for(int i=0;i<tabs.length;i++){
            TextView t=tabs[i];boolean on=section==i,focus=t.hasFocus()&&!Main.PHONE;
            t.setBackground(m.bg(focus?Main.PEACH:on?0xff23443f:0,0));
            t.setTextColor(focus?Main.INK:on?Main.MINT:Main.PAPER);
            t.setTypeface(null,on||focus?Typeface.BOLD:Typeface.NORMAL);
            t.setSelected(on);
        }
    }
    private boolean allExcluded(){return model!=null&&model.size(scope)==0&&model.excludedCount[scope]>0;}
    private void placeholder(String text,boolean canAct){
        scroll.setVisibility(GONE);placeholder.setVisibility(VISIBLE);
        empty.setText(text);action.setVisibility(canAct?VISIBLE:GONE);
        action.setText(allExcluded()?"管理排除歌手":scope==Discovery.ALL?"扫描曲库":"查看全部来源");
    }
    void show(boolean restore){
        style();
        scopeButton.setText(Discovery.SOURCES[scope]+" ▾");
        hint.setText(section==0&&!personal()?"个性推荐已关闭":HELP[section]);
        if(page.loading||model==null){
            summary.setText("整理中…");placeholder("正在整理曲库…",false);
            index();return;
        }
        boolean focus=wantsGrid&&tabs[section].hasFocus()||cards.hasFocus()||action.hasFocus();
        wantsGrid=false;
        summary.setText(model.size(scope)+" 首");
        List<Tile> items=model.tiles(scope,section,personal());
        if(items.isEmpty()){
            String text=allExcluded()?"当前范围的歌手都已排除\n\n可以恢复推荐或切换来源":
                model.size(scope)>0?"暂时没有匹配的标签\n\n可扫描曲库补充信息":
                scope==Discovery.ONLINE?"暂无在线曲目\n\n收藏或播放后就能在这里找到":
                "这个范围还没有歌曲\n\n先将音乐文件夹加入曲库并扫描";
            placeholder(text,true);
            if(focus)focusGrid();
            return;
        }
        placeholder.setVisibility(GONE);scroll.setVisibility(VISIBLE);
        selected=restore?Math.min(selected,items.size()-1):0;
        int oldY=restore?scroll.getScrollY():0;
        posters.clear();cards.removeAllViews();
        LinearLayout row=null;
        for(int i=0;i<items.size();i++){
            if(i%columns==0){
                row=m.line(false);
                m.add(cards,row,-1,Main.PHONE?146:148,0);
            }
            Tile t=items.get(i);
            Poster poster=new Poster(t,i,model.counts[scope][t.ordinal()]);
            posters.add(poster);m.add(row,poster,0,-1,1);
        }
        for(int i=items.size();i%columns!=0;i++)m.add(row,new Space(m),0,-1,1);
        for(int i=0;i<posters.size();i++){
            Poster p=posters.get(i);
            p.setNextFocusUpId(i<columns?tabs[section].getId():posters.get(i-columns).getId());
            int down=i+columns<posters.size()?i+columns:(i/columns+1)*columns<posters.size()?posters.size()-1:i;
            p.setNextFocusDownId(posters.get(down).getId());
            if(i%columns==columns-1||i==posters.size()-1)p.setNextFocusRightId(p.getId());
        }
        if(!restore||Main.PHONE)scroll.post(()->scroll.scrollTo(0,oldY));
        if(focus)focusGrid();
    }

    void focusGrid(){
        if(Main.PHONE)return;
        wantsGrid=false;
        if(scroll.getVisibility()==VISIBLE&&!posters.isEmpty()){
            Poster poster=posters.get(Math.min(selected,posters.size()-1));
            if(!poster.requestFocus())poster.requestFocusFromTouch();
            poster.post(()->{if(poster.hasFocus())poster.requestRectangleOnScreen(new Rect(0,0,poster.getWidth(),poster.getHeight()),true);});
        }else if(action.getVisibility()==VISIBLE){
            if(!action.requestFocus())action.requestFocusFromTouch();
        }else{
            if(!tabs[section].requestFocus())tabs[section].requestFocusFromTouch();
            wantsGrid=true;
        }
    }
    void open(Tile tile,boolean again){
        if(busy)return;
        if(model==null||page.loading){
            if(again){waiting=page.state;page.sort.setText("挑选中…");}
            index();return;
        }
        CollectionPage.State before=page.state;
        int source=again?before.scope:scope;
        int tab=section,request=generation;
        Discovery snapshot=model;
        String playing=m.song==null?"":m.song.item.key();
        boolean learn=personal()&&tile.mix()&&tile!=Tile.RANDOM;
        long seed=System.currentTimeMillis()/86400000L*131+tile.ordinal()*17L+source;
        long shuffle=tile==Tile.PERSONAL&&!again?seed:System.nanoTime();
        busy=true;
        if(again)page.sort.setText("挑选中…");
        else hint.setText(tile.mix()?"正在挑选歌曲…":"正在打开"+tile.label+"…");
        page.shelf.serial.execute(()->{
            Index db=page.shelf.db;
            Discovery.Profile p=learn?new Discovery.Profile(db.favoriteKeys(),db.artists().keySet(),db.recent(),db.feedback()):Discovery.Profile.empty();
            Discovery.Mix mix=tile.mix()?snapshot.mix(source,tile,p,shuffle,before.mix,playing):null;
            ArrayList<Song> tracks=mix==null?snapshot.group(source,tile):mix.tracks;
            page.shelf.post(()->{
                if(request!=generation)return;
                busy=false;
                if(page.state!=before||!page.isShown()||source!=scope||section!=tab)return;
                if(tracks.isEmpty()){m.message("这个分类暂时没有歌曲");return;}
                CollectionPage.State detail=again?before:new CollectionPage.State(CollectionPage.TRACKS,tile.label);
                detail.tracks=tracks;detail.tile=tile;detail.mix=mix;detail.scope=source;
                if(again){
                    page.hideSearch();page.search.setText("");page.render(false);
                    if(!Main.PHONE)page.focusList();
                }else page.push(detail);
            });
        });
    }

    void correctGenre(Song s){
        List<Song> one=Collections.singletonList(s);
        if(Online.is(s.id)||s.album.trim().isEmpty()&&!s.cue){chooseGenre(one);return;}
        ArrayList<Song> album=new ArrayList<>();
        String dir=s.dir();
        for(Song other:page.all){
            if(!other.id.equals(s.id))continue;
            boolean same=s.album.trim().isEmpty()?other.cue&&s.path.equals(other.path):
                s.album.equalsIgnoreCase(other.album)&&dir.equals(other.dir());
            if(same)album.add(other);
        }
        if(album.size()<2){chooseGenre(one);return;}
        page.shelf.select("调整流派",new String[]{"仅这首\n"+s.title,
            (s.album.trim().isEmpty()?"同一 CUE":"同目录同专辑")+" · "+album.size()+" 首\n"+s.album},
            i->chooseGenre(i==0?one:album));
    }
    private void chooseGenre(List<Song> target){
        Tile[] genres=Discovery.genres();
        String[] names=new String[genres.length+1];
        names[0]="恢复自动分类";
        for(int i=0;i<genres.length;i++)names[i+1]=genres[i].label;
        page.shelf.select("本机流派 · "+target.size()+" 首",names,i->{
            page.shelf.serial.execute(()->{
                page.shelf.db.chooseGenre(target,i==0?"":genres[i-1].name());
                page.shelf.post(()->{
                    invalidateLibrary();
                    if(page.discovering())show(true);
                    else if(page.state.tile!=null)index();
                    m.message((i==0?"已恢复自动分类":"已标为"+names[i])+" · "+target.size()+" 首");
                });
            });
        });
    }

    /** Each poster draws its own crop of a shared 4 by 4 sheet, without per-item bitmap copies. */
    final class Poster extends View {
        final Tile tile;
        final int index;
        final String caption;
        final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG|Paint.FILTER_BITMAP_FLAG);
        final Rect source=new Rect();
        final RectF bounds=new RectF();
        final Path path=new Path();
        Poster(Tile tile,int index,int count){
            super(m);
            this.tile=tile;this.index=index;
            caption=tile.mix()?tile==Tile.PERSONAL?"为你挑选":tile==Tile.FRESH?"探索不同风格":"随机选曲":count+" 首";
            setId(generateViewId());setFocusable(true);setClickable(true);setDefaultFocusHighlightEnabled(false);
            setContentDescription(tile.label+"，"+caption);
            setOnFocusChangeListener((v,f)->{if(f)selected=index;invalidate();});
            setOnClickListener(v->{selected=index;open(tile,false);});
            setOnKeyListener((v,key,e)->{
                if(key==KeyEvent.KEYCODE_DPAD_LEFT&&index%columns==0&&e.getAction()==KeyEvent.ACTION_DOWN){
                    m.play.requestFocus();return true;
                }
                return false;
            });
        }
        protected void onDraw(Canvas c){
            boolean focus=hasFocus()&&!Main.PHONE||isPressed();
            int cx=getWidth()/2,r=Math.min(cx-m.px(Main.PHONE?10:7),(getHeight()-m.px(56))/2);
            int cy=(getHeight()-m.px(42))/2;
            paint.setStyle(Paint.Style.FILL);
            bounds.set(cx-r,cy-r,cx+r,cy+r);
            if(art!=null){
                int size=art.getWidth()/4,x=tile.art%4*size,y=tile.art/4*size;
                source.set(x,y,x+size,y+size);
                path.reset();path.addCircle(cx,cy,r,Path.Direction.CW);
                int restore=c.save();c.clipPath(path);
                paint.setColor(Color.WHITE);
                c.drawBitmap(art,source,bounds,paint);c.restoreToCount(restore);
            }else{
                paint.setColor(0xff284452);c.drawCircle(cx,cy,r,paint);
                paint.setColor(Main.MINT);c.drawCircle(cx,cy,r*.23f,paint);
            }
            paint.setStyle(Paint.Style.STROKE);
            paint.setColor(focus?Main.MINT:0x38ffffff);paint.setStrokeWidth(focus?m.px(3):1);
            c.drawCircle(cx,cy,r+(focus?m.px(4):0),paint);
            paint.setStyle(Paint.Style.FILL);
            if(focus){
                float x=cx+r*.72f,y=cy+r*.72f,h=m.px(11);
                c.drawCircle(x,y,h,paint);
                paint.setColor(Main.INK);path.reset();
                path.moveTo(x-h*.22f,y-h*.42f);path.lineTo(x+h*.45f,y);path.lineTo(x-h*.22f,y+h*.42f);
                path.close();c.drawPath(path,paint);
            }
            paint.setTextAlign(Paint.Align.CENTER);paint.setColor(focus?Main.MINT:Main.PAPER);
            paint.setTypeface(Typeface.DEFAULT_BOLD);paint.setTextSize(m.px(15));
            c.drawText(tile.label,cx,cy+r+m.px(22),paint);
            paint.setColor(Main.MUTED);paint.setTextSize(m.px(12));paint.setTypeface(Typeface.DEFAULT);
            c.drawText(caption,cx,cy+r+m.px(39),paint);
        }
    }
}
