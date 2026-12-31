package net.lumadsd.tv;
import android.app.*;
import android.content.*;
import android.hardware.display.*;
import android.graphics.*;
import android.media.ImageReader;
import android.media.Image;
import android.os.*;
import android.view.*;
import android.widget.*;
import java.util.concurrent.*;
import java.util.function.*;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Random;
import org.json.*;

/** Exercises the TV view hierarchy on a private display without injecting device input. */
public class TvKeys extends Instrumentation {
    static final int COUNT=6400;
    Main m;
    boolean discoverTest,listenTest;
    CollectionPage p;
    VirtualDisplay display;
    Presentation presenter;
    ImageReader images;
    Context host;
    private boolean qualityTest,mixTest,focusTest,feedTest,routeTest,smbTest,singTest,detailTest,lockedTest,batchTest,noticeTest;
    @Override public void onCreate(Bundle b){
        super.onCreate(b);
        discoverTest=b!=null&&"1".equals(b.getString("discover"));
        listenTest=b!=null&&"1".equals(b.getString("listen"));
        qualityTest=b!=null&&"1".equals(b.getString("quality"));
        batchTest=b!=null&&"1".equals(b.getString("batch"));
        lockedTest=b!=null&&"1".equals(b.getString("locked"));
        noticeTest=b!=null&&"1".equals(b.getString("notices"));
        detailTest=b!=null&&"1".equals(b.getString("detail"));
        singTest=b!=null&&"1".equals(b.getString("sing"));
        smbTest=b!=null&&"1".equals(b.getString("smb"));
        if(b!=null){routeTest="1".equals(b.getString("routes"));feedTest="1".equals(b.getString("feed"));retryFlag=b.getString("retry");mixTest="1".equals(b.getString("mix"));focusTest="1".equals(b.getString("focus"));}
        start();
    }
    void log(String s){Bundle b=new Bundle();b.putString("stream",s+"\n");sendStatus(0,b);}
    void check(boolean ok,String msg){if(!ok)throw new AssertionError(msg);}
    void ui(Runnable r)throws Exception{
        FutureTask<Void> job=new FutureTask<>(r,null);
        runOnMainSync(job);job.get(4,TimeUnit.SECONDS);
    }
    void until(BooleanSupplier c,String label)throws Exception{
        long end=SystemClock.elapsedRealtime()+10000;
        boolean[] value={false};
        do{ui(()->value[0]=c.getAsBoolean());if(value[0])return;Thread.sleep(100);}
        while(SystemClock.elapsedRealtime()<end);
        throw new AssertionError(label);
    }
    void seed()throws Exception{
        host=getTargetContext();
        check(host.getPackageName().equals("net.lumadsd.keys"),"isolated test package");
        SharedPreferences prefs=host.getSharedPreferences("library",0);
        prefs.edit().clear().putBoolean("autoCheck",false).commit();
        Catalog c=new Catalog(prefs);
        c.save(null,new Catalog.Entry("qa","本地测试","local","","","",""),true);
        c.save(null,new Catalog.Entry("sub","专辑","local","","","Subfolder/","Subfolder/"),false);
        host.getSharedPreferences("sources",0).edit().clear()
            .putString("web-demo","测试服务").putString("kind.web-demo",MediaServer.JF)
            .putString("web-hidden","停用").putBoolean("off.web-hidden",true).commit();
        File dir=new File(host.getExternalFilesDir(null),"Music");dir.mkdirs();
        for(int i=0;i<35;i++)new File(dir,"Track "+i+".flac").createNewFile();
        File album=new File(dir,"Subfolder");album.mkdirs();
        for(int i=0;i<26;i++)new File(album,"Test "+i+".flac").createNewFile();
        // Other isolated scenarios leave synthetic online queue entries under different IDs.
        host.deleteDatabase("tracks.db");
        try(Index ix=new Index(host)){
            ix.db().beginTransaction();
            try{
                ix.remove("qa");
                Song old=new Song("qa","disc.flac");
                old.cue=true;old.artist="羅華/樂迷收藏";old.title="風與雲";old.from=6000;old.to=128000;
                ix.put(old,1);
                Song loaded=ix.query("WHERE m.k=?",old.key()).get(0);
                check(loaded.artist.equals("羅華")&&loaded.key().equals(old.key()),"existing CUE index");
                LyricMatch folded=LyricSources.match(loaded.title,loaded.artist,loaded.to-loaded.from);
                check(folded.artist.equals("罗华")&&folded.title.equals("风与云")&&
                    folded.score("风与云","罗华",122,true)==LyricMatch.EXACT+LyricMatch.SYNC,"indexed CUE match");
                Song web=new Song("web-check","id.online");web.artist="罗华 / AC/DC";web.title="合唱";
                ix.add(Index.FAV,web);ix.add(Index.FAV,loaded);
                ix.artist("罗华","羅華",true);
                {
                    Artists grouped=new Artists(ix.list(Index.FAV),ix.artists());
                    check(grouped.saved.size()==1&&grouped.groups.size()==2&&
                        grouped.groups.get("罗华").size()==2&&grouped.groups.get("ac/dc").size()==1,"cross-source artists");
                    check(Artists.credits("羅華/罗华、歌手乙").size()==2,"duplicate credits");
                    ix.unlink(Index.FAV,loaded);ix.remove("web-check");
                    check(ix.artists().size()==1&&!ix.has(Index.FAV,web),"source removed");
                    ix.artist("罗华","羅華",false);
                }
                ix.remove("qa");
                for(int i=0;i<COUNT;i++){
                    Song s=new Song("qa","Song"+i+".flac");s.artist="演奏者 "+i%19;
                    s.title="音乐选段 "+i;s.album="合辑 "+i%20;ix.put(s,1);
                }
                ix.db().setTransactionSuccessful();
            }finally{ix.db().endTransaction();}
        }
    }
    void launch()throws Exception{
        ui(()->{
            images=ImageReader.newInstance(1280,720,PixelFormat.RGBA_8888,3);
            images.setOnImageAvailableListener(r->{try(Image image=r.acquireLatestImage()){}},new Handler(Looper.getMainLooper()));
            display=host.getSystemService(DisplayManager.class).createVirtualDisplay("Luma QA",1280,720,213,
                images.getSurface(),DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY|DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION);
        });
        int d=display.getDisplay().getDisplayId();
        check(d>0,"virtual display");
        Intent intent=new Intent(host,Main.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK|Intent.FLAG_ACTIVITY_MULTIPLE_TASK);
        ui(()->{
            try{
                presenter=new Presentation(host,display.getDisplay(),android.R.style.Theme_Material_NoActionBar_Fullscreen);
                Context c=presenter.getContext();
                android.content.pm.ActivityInfo info=host.getPackageManager().getActivityInfo(intent.getComponent(),0);
                m=(Main)newActivity(Main.class,c,new Binder(),(Application)host.getApplicationContext(),intent,info,"QA",null,null,null);
                m.setTheme(android.R.style.Theme_Material_NoActionBar_Fullscreen);
                callActivityOnCreate(m,(Bundle)null);
                presenter.setContentView(m.getWindow().getDecorView());
                presenter.show();
            }catch(Exception e){throw new RuntimeException(e);}
        });
        until(()->m.list.getChildCount()>1,"files");
    }
    void key(int code)throws Exception{
        ui(()->{
            // The test window isn't a foreground Activity. Exercise the app's Back handler
            // and do the framework's default directional search for unhandled keys.
            if(code==KeyEvent.KEYCODE_BACK){m.onBackPressed();return;}
            boolean used=m.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN,code));
            if(!used&&code>=19&&code<=22){
                int dir=new int[]{View.FOCUS_UP,View.FOCUS_DOWN,View.FOCUS_LEFT,View.FOCUS_RIGHT}[code-19];
                View next=m.getCurrentFocus().focusSearch(dir);
                if(next!=null)next.requestFocus(dir);
            }
            m.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP,code));
        });
        Thread.sleep(190);
    }
    String focus(){
        View v=m.getCurrentFocus();
        return v==null?"null":v instanceof TextView?((TextView)v).getText().toString():v instanceof ListView?"list "+((ListView)v).getSelectedItemPosition():v.getClass().getName();
    }
    void expect(View v,String why)throws Exception{
        ui(()->{log("expect="+why+" got="+focus()+" hint="+m.hint.getText());check(v.hasFocus(),why);});
    }
    void screenshot(String name)throws Exception{
        ui(()->{
            try(FileOutputStream file=discoverTest||name.equals("song-options-focus")?new FileOutputStream(new File(host.getExternalFilesDir(null),name+".png")):
                    host.openFileOutput(name+".png",0)){
                View v=m.background;
                Bitmap b=Bitmap.createBitmap(v.getWidth(),v.getHeight(),Bitmap.Config.ARGB_8888);
                v.draw(new Canvas(b));b.compress(Bitmap.CompressFormat.PNG,100,file);b.recycle();
            }catch(Exception e){throw new RuntimeException(e);}
        });
    }
    void row(ListView list,int pos)throws Exception{
        ui(()->{list.requestFocusFromTouch();list.setSelectionFromTop(pos,m.px(75));});
        until(()->list.hasFocus()&&list.getSelectedItemPosition()==pos&&list.getSelectedView()!=null,"row "+pos);
        Thread.sleep(160);
    }
    void same(ListView list,int pos,int y)throws Exception{
        expect(list,"list");
        ui(()->{
            check(list.getSelectedItemPosition()==pos,"row "+pos);
            View view=list.getSelectedView();
            check(view!=null&&Math.abs(view.getTop()-y)<=2,"lost scroll offset "+y+" -> "+(view==null?-1:view.getTop()));
        });
    }
    int y(ListView list)throws Exception{
        int[] v={0};ui(()->v[0]=list.getSelectedView().getTop());return v[0];
    }
    int sungPixels(Lyrics lyrics,long position){
        lyrics.update(position);
        View row=lyrics.list.getChildAt(0);
        Bitmap frame=Bitmap.createBitmap(row.getWidth(),row.getHeight(),Bitmap.Config.ARGB_8888);
        row.draw(new Canvas(frame));
        int[] pixels=new int[frame.getWidth()*frame.getHeight()];
        frame.getPixels(pixels,0,frame.getWidth(),0,0,frame.getWidth(),frame.getHeight());
        int count=0;
        for(int p:pixels)if(p==Main.PEACH)count++;
        frame.recycle();return count;
    }
    void lyricScroll()throws Exception{
        Lyrics lyrics=m.lyrics;
        ListView list=lyrics.list;
        StringBuilder text=new StringBuilder();
        for(int i=0;i<180;i++)text.append("[").append(i/60).append(":")
                .append(i%60<10?"0":"").append(i%60).append("]line ").append(i).append("\n");
        ui(()->{
            lyrics.reset();lyrics.lrc=Lrc.parse(text.toString());lyrics.rows.notifyDataSetChanged();
            m.expand(true);
        });
        until(()->list.getChildCount()>1,"lyrics ready");
        ui(()->{list.requestFocusFromTouch();lyrics.update(96000);});
        until(()->list.getFirstVisiblePosition()>75&&list.getSelectedItemPosition()==96,"late lyrics");
        ui(()->{
            m.play.requestFocus();
            list.setOnScrollListener(new AbsListView.OnScrollListener(){
                public void onScrollStateChanged(AbsListView view,int state){}
                public void onScroll(AbsListView view,int start,int count,int total){
                    if(count>0)lowest=Math.min(lowest,start);
                }
            });
        });
        for(int i=97;i<103;i++){
            final int at=i;
            ui(()->lyrics.update(at*1000L));
            Thread.sleep(260);
        }
        ui(()->{
            check(lowest>75&&list.getFirstVisiblePosition()<=102&&list.getLastVisiblePosition()>=102,"lyric jump "+lowest);
            list.setOnScrollListener(null);
            lyrics.hold=SystemClock.uptimeMillis()+3500;
            lyrics.update(147000);
        });
        Thread.sleep(160);
        ui(()->{check(list.getLastVisiblePosition()<147,"manual lyric hold");lyrics.hold=1;lyrics.update(147000);});
        until(()->list.getFirstVisiblePosition()>125&&list.getLastVisiblePosition()>=147,"resume lyrics");
        ui(()->lyrics.update(2000));
        until(()->list.getFirstVisiblePosition()<=2,"backward seek");
        ui(()->{
            lyrics.reset();
            lyrics.lrc=Lrc.parse("[00:01]<00:01>AAAA<00:02>BBBB<00:03>\n[00:04]next");
            lyrics.rows.notifyDataSetChanged();lyrics.update(1000);
        });
        until(()->list.getChildCount()==2,"karaoke layout");
        ui(()->{
            int start=sungPixels(lyrics,1000),half=sungPixels(lyrics,1500),full=sungPixels(lyrics,2000);
            check(start==0&&half>start&&full>half&&sungPixels(lyrics,1500)==half,"karaoke fill and rewind "+start+"/"+half+"/"+full);
            m.prefs.edit().putInt("lyricStyle",2).apply();
            check(!((Lyrics.LyricRow)lyrics.rows.getView(0,null,list)).sweep,"line mode ignores word times");
            m.prefs.edit().putInt("lyricStyle",0).apply();
            check(((Lyrics.LyricRow)lyrics.rows.getView(0,null,list)).sweep,"precise word times");
            m.prefs.edit().remove("lyricStyle").apply();
            lyrics.reset();
            lyrics.lrc=Lrc.parse("[00:08]AAAABBBB\n[00:10]next\n[00:24]after");
            lyrics.rows.notifyDataSetChanged();lyrics.update(4900);
        });
        until(()->list.getChildCount()==3,"countdown layout");
        ui(()->{
            int before=sungPixels(lyrics,4900),one=sungPixels(lyrics,5000),two=sungPixels(lyrics,6000),three=sungPixels(lyrics,7000);
            check(before==0&&one>0&&two>one&&three>two&&sungPixels(lyrics,6000)==two,"three dots and seek");
            lyrics.toggleCountdown();
            check(sungPixels(lyrics,6000)==0,"hide countdown");
            lyrics.toggleCountdown();
            check(sungPixels(lyrics,8000)==0&&sungPixels(lyrics,8500)>0,"smart simulated fill replaces dots");
            m.prefs.edit().putInt("lyricStyle",0).apply();
            check(!((Lyrics.LyricRow)lyrics.rows.getView(0,null,list)).sweep,"precise line fallback");
            m.prefs.edit().remove("lyricStyle").apply();
            lyrics.update(22000);
            check(lyrics.dots==2,"long break");
            lyrics.reset();lyrics.lrc=Lrc.parse("untimed");
            check(!((Lyrics.LyricRow)lyrics.rows.getView(0,null,list)).sweep&&lyrics.dots==0,"plain text");
            m.expand(false);lyrics.reset();
        });
        log("Lyrics follow, manual hold and seek OK");
    }
    int lowest=Integer.MAX_VALUE;
    void test()throws Exception{
        final int left=KeyEvent.KEYCODE_DPAD_LEFT,right=KeyEvent.KEYCODE_DPAD_RIGHT,
            down=KeyEvent.KEYCODE_DPAD_DOWN,up=KeyEvent.KEYCODE_DPAD_UP,back=KeyEvent.KEYCODE_BACK,
            ok=KeyEvent.KEYCODE_DPAD_CENTER;
        row(m.list,21);int initial=y(m.list);
        key(right);until(()->m.sources.hasFocus(),"source strip");
        key(back);same(m.list,21,initial);
        key(right);key(right);key(ok);
        until(()->!m.loading&&m.atRoot()&&m.list.getCount()==26&&"sub".equals(m.catalog.active.id),"saved folder");
        ui(()->m.sources.focusTab());key(right);key(right);key(ok);
        until(()->m.sources.online()&&m.sources.actions.getCount()==3,"inline server");
        key(down);expect(m.sources.actions,"server actions");
        int[] picked={-1};
        ui(()->{
            SourceStrip.Page charts=m.sources.results("目录");
            String[] labels=new String[60];java.util.Arrays.fill(labels,"分类\n标题");
            charts.show(labels,n->charts.child("歌曲").show(new String[]{"标题\n艺人"},i->picked[0]=-2,1,i->picked[0]=i));
        });
        row(m.sources.actions,32);int chartY=y(m.sources.actions);key(ok);
        until(()->m.sources.nested()&&m.sources.actions.getCount()==1,"inline tracks");
        row(m.sources.actions,0);key(right);expect(m.sources.actions,"options without opening");
        check(picked[0]==-1,"right triggered an action");
        key(ok);check(picked[0]==0,"confirm must open options instead of playing");
        key(right);key(right);until(()->m.sources.hasFocus(),"options to source strip");
        key(up);expect(m.setting,"online top menu");
        key(down);until(()->m.sources.hasFocus(),"online strip restore");
        key(down);expect(m.sources.actions,"online song restore");
        key(back);same(m.sources.actions,32,chartY);
        ui(()->m.sources.open("web-demo"));
        until(()->m.sources.actions.getCount()==3,"return server");
        key(down);expect(m.sources.actions,"server after inline tracks");
        key(right);until(()->m.sources.hasFocus(),"back to source strip");
        key(left);key(left);key(left);key(ok);
        until(()->!m.loading&&!m.sources.online()&&"qa".equals(m.catalog.active.id),"restore files");
        row(m.list,21);initial=y(m.list);
        key(left);expect(m.play,"playback");screenshot("file-left");
        key(back);same(m.list,21,initial);
        key(back);expect(m.setting,"source");key(down);same(m.list,21,initial);
        ui(()->{
            m.load("",null);
            // The folder is still loading when the user changes panes.
            if(m.list.hasFocus()){
                m.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN,left));
                m.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP,left));
            }else m.play.requestFocus();
            check(m.play.hasFocus(),"enter player during a folder read");
        });
        until(()->!m.loading&&m.list.getChildCount()>1,"reloaded files");
        expect(m.play,"keep controls after a folder read");key(back);expect(m.list,"file list after reload");
        int folder=m.entries.indexOf("Subfolder/");
        check(folder>=0,"missing folder");row(m.list,folder);key(ok);
        until(()->!m.loading&&!m.atRoot()&&m.list.getCount()==27,"open folder");
        row(m.list,19);initial=y(m.list);
        key(left);key(up);key(up);expect(m.setting,"source inside folder");key(down);same(m.list,19,initial);
        key(back);until(()->!m.loading&&m.atRoot()&&m.list.getSelectedItemPosition()==folder,"folder parent");
        ui(()->m.shelf.menu());p=m.shelf.page;
        until(()->!p.loading&&p.rows.size()==COUNT&&p.list.getChildCount()>0,"library");
        expect(p.list,"loaded into library");
        row(p.list,4218);int top=y(p.list);screenshot("songs");
        key(right);same(p.list,4218,top);
        ui(()->check(p.list.getSelectedView().findViewWithTag(TvNavigation.MORE).getBackground()!=null,"highlight dots"));
        screenshot("song-options-focus");
        key(left);same(p.list,4218,top);
        ui(()->{
            m.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN,right));
            check(m.dispatchKeyEvent(new KeyEvent(0,0,KeyEvent.ACTION_DOWN,right,1)),"ignore held right");
            m.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP,right));
        });
        same(p.list,4218,top);key(left);
        key(right);key(back);same(p.list,4218,top);
        key(right);key(right);expect(p.tabs[0],"dots to category");
        key(up);ui(()->check(focus().equals("曲库"),"dots to top menu"));
        key(down);same(p.list,4218,top);
        key(left);expect(m.play,"play");screenshot("controls");
        key(back);same(p.list,4218,top);
        key(back);expect(p.tabs[0],"songs tab");screenshot("categories");
        key(down);same(p.list,4218,top);
        key(back);key(back);
        ui(()->check(focus().equals("曲库"),"top menu "+focus()));
        screenshot("main-menu");
        key(right);expect(m.setting,"music source in header");
        key(down);same(p.list,4218,top);
        key(back);key(right);expect(p.tabs[1],"folders tab");
        key(down);same(p.list,4218,top);
        key(back);key(back);
        ui(()->p.refresh(true));
        until(()->!p.loading,"refresh");
        ui(()->check(focus().equals("曲库"),"refresh stole focus "+focus()));
        key(down);same(p.list,4218,top);
        ui(()->{m.queue.addAll(p.shown.subList(0,200));m.index=12;m.showQueue();});
        until(()->!p.loading&&p.inQueue()&&p.rows.size()==200,"queue");
        row(p.list,149);int qy=y(p.list);
        key(right);key(right);expect(p.back,"queue toolbar");
        key(up);ui(()->check(focus().equals("播放队列"),"queue top via dots"));key(down);same(p.list,149,qy);
        key(left);key(up);key(up);ui(()->check(focus().equals("播放队列"),"queue menu"));key(down);same(p.list,149,qy);
        key(back);same(p.list,4218,top);
        ui(()->{
            m.lyrics.lrc=Lrc.parse("[00:01]一\n[00:02]二\n[00:03]三\n[00:04]四");
            m.lyrics.rows.notifyDataSetChanged();m.expand(true);
        });
        expect(m.lyrics.list,"lyrics");
        key(left);expect(m.play,"lyrics to play");key(back);expect(m.lyrics.list,"play to lyrics");
        key(back);same(p.list,4218,top);
        key(left);key(up);expect(m.bar,"progress");screenshot("progress");
        key(up);ui(()->check(focus().equals("曲库"),"top via left"));
        key(down);same(p.list,4218,top);
        key(left);key(right);key(right);expect(m.mode,"mode");key(right);same(p.list,4218,top);
        key(back);key(right);key(right);expect(p.tabs[2],"choose albums");key(ok);
        ui(()->check(p.state.type==2,"switched to albums"));
        row(p.list,12);top=y(p.list);int albumTop=top;
        key(back);expect(p.tabs[2],"albums");key(down);same(p.list,12,top);
        key(ok);until(()->!p.history.isEmpty()&&p.rows.size()>101,"album");
        row(p.list,101);top=y(p.list);
        key(left);key(up);key(up);key(down);same(p.list,101,top);
        key(back);same(p.list,12,albumTop);
        ui(()->check(p.history.isEmpty()&&p.state.type==2&&p.list.getSelectedItemPosition()==12,"album state"));
        ui(()->{p.search.setText("yyxd");p.focusList();});
        row(p.list,303);top=y(p.list);
        key(left);key(up);key(up);key(down);same(p.list,303,top);
        key(back);ui(()->check(p.state.query.isEmpty(),"query cleared"));
        ui(()->p.tab(0));row(p.list,COUNT-1);top=y(p.list);key(left);key(back);same(p.list,COUNT-1,top);
        row(p.list,0);top=y(p.list);key(back);key(back);key(down);same(p.list,0,top);
        ui(()->{p.refresh(true);m.play.requestFocus();});
        until(()->!p.loading,"refresh on controls");expect(m.play,"keep controls during refresh");
        ui(()->{p.tab(CollectionPage.ARTISTS);p.focusList();});
        row(p.list,4);key(right);
        until(()->!p.loading&&p.artists.saved.size()==1,"favorite by remote");
        ui(()->p.shuffle.performClick());
        until(()->p.rows.size()==1&&p.state.savedOnly,"saved artists filter");
        row(p.list,0);key(ok);
        until(()->p.shown.size()>300&&p.findArtist.isShown(),"artist tracks");
        ui(()->p.findArtist.performClick());
        until(()->m.sources.actions.getCount()==1,"artist source picker");
        key(back);until(()->!p.loading&&p.findArtist.isShown(),"return to artist");
        key(back);row(p.list,0);key(right);
        until(()->!p.loading&&p.artists.saved.isEmpty()&&p.rows.isEmpty(),"unfavorite artist");
        log("Favorites OK");
        check(m.song==null,"no playback");
    }
    void lyricResults()throws Exception{
        check(LyricSources.match("風の歌","華",100000).title.equals("風の歌"),"preserve kana titles");
        if(Build.VERSION.SDK_INT>=29)
            check(LyricSources.match("遠處的燈","歌手",100000).score("远处的灯","歌手",100,true)>0,"ICU Chinese");
        check(LyricSources.match("风与云","罗华",100000).score("風與雲","羅華",100,true)>0,"traditional provider");
        LyricMatch m=new LyricMatch("Moon","Singer/Studio",196000);
        String text="[00:01]a\n[00:02]b";
        LyricSources.Hit plain=new LyricSources.Hit("Moon","Singer/Studio",196,"a\nb",0,m);
        LyricSources.Hit timed=new LyricSources.Hit("Moon","Singer",195,text,1,m);
        LyricSources.Hit duplicate=new LyricSources.Hit("Moon","Singer",195,text+"\n",2,m);
        LyricSources.Hit exact=new LyricSources.Hit("Moon","Singer/Studio",196,text,2,m);
        LyricSources.Results r=new LyricSources.Results();
        r.merge(java.util.Arrays.asList(plain,timed,duplicate,exact));
        check(r.hits.size()==3&&r.hits.get(0)==exact&&r.hits.get(1).timed&&r.hits.get(2)==plain,"lyrics order + duplicates");
        check(LyricSources.names(1).equals("LRCLIB")&&!LyricSources.names(6).contains("LRCLIB"),"source opt-in");
        JSONObject song=SourceFormat.lx("wy",new JSONObject().put("songmid",3000000001L));
        LyricSources.Target wy=LyricSources.Target.from(song);
        check(wy.id==3000000001L&&wy.enabled(4)&&!wy.enabled(3),"original platform opt-in");
        JSONObject q=new JSONObject().put("songmid","abc").put("songId",21);
        LyricSources.Target qq=LyricSources.Target.from(SourceFormat.lx("tx",q));
        check(qq.id==21&&qq.enabled(2)&&!qq.enabled(4),"QQ numeric ID");
        check(LyricSources.Target.from(SourceFormat.lx("kw",q))==null,"no cross-platform ID");
        check(LyricSources.Target.from(SourceFormat.lx("wy",q.put("songmid","4&query=1")))==null,"no URL parameters");
        LyricSources.Hit idText=new LyricSources.Hit("Moon","Singer",195,"a\nb",2,m,true);
        LyricSources.Hit idTimed=new LyricSources.Hit("Moon","Singer",195,text,2,m,true);
        LyricSources.Results ranked=new LyricSources.Results();
        ranked.merge(java.util.Arrays.asList(exact,idTimed,idText));
        check(ranked.hits.get(0)==idTimed&&ranked.hits.get(1)==exact,"ID synced > matching synced > ID plain");
        String karaoke="[00:01]<00:01>ab<00:02>cd\n[00:03]<00:03>ef<00:04>gh";
        LyricSources.Hit word=new LyricSources.Hit("Moon","Singer/Studio",195,karaoke,2,m);
        LyricSources.Hit drift=new LyricSources.Hit("Moon","Singer/Studio",192,karaoke,2,m);
        LyricSources.Hit other=new LyricSources.Hit("Moon (Live)","Singer/Studio",196,karaoke,2,m);
        LyricSources.Results preferred=new LyricSources.Results();
        preferred.merge(java.util.Arrays.asList(idTimed,exact,word,drift,other));
        check(preferred.hits.get(0)==word&&preferred.hits.get(1)==idTimed,"matched words beat direct lines");
        check(!drift.preferredWords&&!other.preferredWords,"do not upgrade to an unsuitable take");
        check(Lyrics.quality(karaoke)==3&&Lyrics.quality(text)==2&&Lyrics.quality("abc")==1&&
            Lyrics.quality("")==0&&Lyrics.quality("[00:01]<00:01>ab\n[00:02]cd")==2,"lyric upgrade quality");
        log("Word timing priority and cache quality OK");
        check(!LyricMatch.usable("[00:00]暂无歌词\n[00:02]纯音乐，请欣赏",196000),"placeholder");
        check(!LyricMatch.usable("[00:05]a\n[08:00]b",196000),"wrong timeline");
        log("Lyrics OK");
    }
    void servers()throws Exception{
        for(boolean jf:new boolean[]{true,false}){
            String kind=jf?MediaServer.JF:MediaServer.ND;
            JSONObject cfg=MediaServer.config(kind,"https://music.example.org:8443/lib","demo");
            String pass=java.util.UUID.randomUUID().toString();
            okhttp3.OkHttpClient mock=MediaServer.client.newBuilder().addInterceptor(chain->{
                okhttp3.Request r=chain.request();
                String path=r.url().encodedPath();
                boolean auth=path.endsWith("AuthenticateByName");
                check(path.startsWith("/lib/")&&r.url().port()==8443&&!r.url().toString().contains(pass),"origin");
                if(jf){
                    String header=r.header("Authorization");
                    check(header!=null&&(auth||header.contains("Token=\"testsession\"")),"Jellyfin token");
                }else{
                    String salt=r.url().queryParameter("s"),t=r.url().queryParameter("t");
                    check(salt!=null&&t!=null&&t.length()==32&&!r.url().queryParameterNames().contains("p"),"Subsonic auth");
                }
                String body;
                boolean audio=path.endsWith("/stream");
                if(audio){
                    check(jf?"true".equals(r.url().queryParameter("static")):"raw".equals(r.url().queryParameter("format")),"original stream");
                    body="abcdef";
                }else if(jf){
                    if(auth)body="{\"AccessToken\":\"testsession\",\"User\":{\"Id\":\"demo\"}}";
                    else if("Playlist".equals(r.url().queryParameter("includeItemTypes")))
                        body="{\"Items\":[{\"Id\":\"pl1\",\"Name\":\"Morning\"}]}";
                    else body="{\"Items\":[{\"Id\":\"t1\",\"Name\":\"Light\",\"Artists\":[\"Voices\"]}],\"TotalRecordCount\":55}";
                }else{
                    String track="[{\"id\":\"t1\",\"title\":\"Light\",\"artist\":\"Voices\"}]";
                    String content=path.endsWith("getPlaylists")?",\"playlists\":{\"playlist\":[{\"id\":\"pl1\",\"name\":\"Morning\"}]}":
                        path.endsWith("getPlaylist")?",\"playlist\":{\"entry\":"+track+"}":
                        path.endsWith("search3")?",\"searchResult3\":{\"song\":"+track+"}":"";
                    body="{\"subsonic-response\":{\"status\":\"ok\""+content+"}}";
                }
                return new okhttp3.Response.Builder().request(r).protocol(okhttp3.Protocol.HTTP_1_1)
                    .message("test").code(200).header("Accept-Ranges","bytes")
                    .body(okhttp3.ResponseBody.create(okhttp3.MediaType.parse("application/octet-stream"),body)).build();
            }).build();
            MediaServer s=new MediaServer(mock,cfg);
            s.login(pass);
            check(!jf||!cfg.toString().contains(pass),"Jellyfin password discarded");
            JSONObject stored=s.save();
            check(!stored.toString().contains(pass)&&!stored.toString().contains("testsession"),"no plaintext credentials");
            okhttp3.Request restored=MediaServer.load(stored).audio("t1");
            check(restored.url().host().equals("music.example.org")&&restored.url().port()==8443,"encrypted account round-trip");
            try{s.audio("../other");throw new AssertionError("invalid media ID");}catch(IOException ok){}
            okhttp3.OkHttpClient redirect=mock.newBuilder()
                .followRedirects(true).build();
            try{new WebAudio(redirect,s.audio("t1"),h->{});throw new AssertionError("redirect configuration");}
            catch(IOException ok){}
            check(s.browse("test",null,1).getJSONArray("tracks").getJSONObject(0).getString("artist").equals("Voices"),"search");
            String list=s.browse("","",1).getJSONArray("tracks").getJSONObject(0).getString("id");
            String song=s.browse("",list,1).getJSONArray("tracks").getJSONObject(0).getString("id");
            check("pl1".equals(list)&&"t1".equals(song),"playlists");
            try(WebAudio stream=new WebAudio(mock,s.audio(song),h->check("music.example.org".equals(h),"host"))){
                byte[] b=new byte[6];
                check(stream.size==6&&stream.read(b,0,6)==6&&b[0]==97,"stream");
            }
        }
        WebAudio.Session net=new WebAudio.Session();
        java.util.concurrent.CompletableFuture<Boolean> prompt=new java.util.concurrent.CompletableFuture<>();
        net.waiting(prompt);net.cancel();
        check(Boolean.FALSE.equals(prompt.getNow(null)),"cancel domain dialog");
        try{net.check();throw new AssertionError("cancel opening stream");}
        catch(java.io.InterruptedIOException expected){}
        okhttp3.Request.Builder rb=new okhttp3.Request.Builder().url("https://example.org/song.mp3");
        WebAudio.requestHeaders(rb,new JSONObject().put("Cookie","test").put("Authorization","test")
            .put("Host","other").put("Content-Type","text\r\nbad").put("X-Request-Key","demo"));
        okhttp3.Request req=rb.build();
        check(req.headers().size()==1&&"demo".equals(req.header("x-request-key")),"header limits");
        for(String mode:new String[]{"range","fallback","changed","invalid"}){
            okhttp3.OkHttpClient mock=WebAudio.client.newBuilder().addInterceptor(chain->{
                okhttp3.Request r=chain.request();
                String range=r.header("Range");
                boolean first="bytes=0-".equals(range),fallback=mode.equals("fallback");
                if(!fallback)check(first||"bytes=3-".equals(range)&&"\"a\"".equals(r.header("If-Match")),"range request");
                String body=first||fallback?"abcdef":"def";
                return new okhttp3.Response.Builder().request(r).protocol(okhttp3.Protocol.HTTP_1_1)
                    .message("test").code(fallback?(first?416:200):206)
                    .header("Content-Range",first?"bytes 0-5/6":mode.equals("invalid")?"bytes 2-5/6":"bytes 3-5/6")
                    .header("ETag",!first&&mode.equals("changed")?"\"b\"":"\"a\"")
                    .body(okhttp3.ResponseBody.create(okhttp3.MediaType.parse("audio/mpeg"),body)).build();
            }).build();
            try(WebAudio stream=new WebAudio(mock,req,h->{})){
                byte[] b=new byte[3];
                if(mode.equals("fallback")){check(stream.size==-1&&stream.read(b,0,3)==3,"range fallback");continue;}
                check(stream.size==6,"range size");
                try{check(stream.read(b,3,3)==3&&b[0]=='d'&&mode.equals("range"),"seek validation");}
                catch(ReadAhead.Permanent ex){check(mode.equals("changed")||mode.equals("invalid"),"range rejected");}
            }
        }
        log("Servers OK");
    }
    void catalog()throws Exception{
        check(PlatformCatalog.clean("A\\\\u0026B").equals("A&B"),"escaped separator");
        JSONObject wy=new JSONObject("{result:{tracks:[{id:12,name:'Song',artists:[{name:'One'},{name:'Two'}],album:{name:'LP'}},{id:12,name:'duplicate'},{name:'missing'}]}}");
        PlatformCatalog chart=new PlatformCatalog("wy",false,1,wy);
        JSONObject row=chart.tracks.getJSONObject(0);
        check(chart.tracks.length()==1&&row.getString("artist").equals("One / Two")&&row.getString("album").equals("LP"),"chart metadata");
        check(row.getJSONObject("musicInfo").getString("source").equals("wy")&&!chart.more,"platform mapping");
        JSONObject kw=new JSONObject("{'abslist':[{'SONGNAME':'A&nbsp;B','ARTIST':'One','MUSICRID':'MUSIC_456',DURATION:'201',song_duration:10}]}");
        JSONObject k=new PlatformCatalog("kw",true,1,kw).tracks.getJSONObject(0);
        check(k.getJSONObject("musicInfo").getInt("duration")==201,"search duration");
        JSONObject board=new JSONObject("{musiclist:[{name:'Song',musicrid:'MUSIC_123',duration:'42',song_duration:'189'}]}");
        check(new PlatformCatalog("kw",false,1,board).tracks.getJSONObject(0).getJSONObject("musicInfo").getInt("duration")==189,"chart duration");
        board.getJSONArray("musiclist").getJSONObject(0).remove("song_duration");
        PlatformCatalog albumRows=new PlatformCatalog();
        albumRows.append("kw",false,board.getJSONArray("musiclist"),0,1);
        check(albumRows.tracks.getJSONObject(0).getJSONObject("musicInfo").getInt("duration")==42,"album duration");
        check(!new PlatformCatalog("kw",false,1,board).tracks.getJSONObject(0).getJSONObject("musicInfo").has("duration"),"chart age ignored");
        check(k.getString("title").equals("A B")&&k.getString("id").equals("kw:456"),"artist search mapping");
        JSONObject tx=new JSONObject("{songlist:[{data:{songmid:'abc',songid:9,songname:'Song',singer:[{name:'Singer'}]}}]}");
        check(new PlatformCatalog("tx",false,1,tx).tracks.getJSONObject(0).getJSONObject("musicInfo").getInt("songId")==9,"QQ IDs");
        JSONObject kg=new JSONObject("{data:{info:[{hash:'abc',audio_id:11,songname:'Song',filename:'Singer - Song'}]}}");
        check(new PlatformCatalog("kg",false,1,kg).tracks.getJSONObject(0).getString("artist").equals("Singer"),"artist from filename");
        check(PlatformCatalog.url("wy",false,"A B&x=1",2).endsWith("offset=30&s=A%20B%26x%3D1"),"safe paged search");
        JSONArray songs=new JSONArray();
        for(int i=1;i<=30;i++)songs.put(new JSONObject().put("id",i).put("name","Test"));
        JSONObject results=new JSONObject().put("result",new JSONObject().put("songCount",60).put("songs",songs));
        check(new PlatformCatalog("wy",true,1,results).more&&!new PlatformCatalog("wy",true,2,results).more,"last page");
        try{PlatformCatalog.url("unknown",false,"",1);throw new AssertionError("unknown platform");}catch(IOException ok){}
        String query="云 + Moon & Sun";
        String qq=PlatformCatalog.url("tx",false,query,3);
        JSONObject request=new JSONObject(java.net.URLDecoder.decode(qq.substring(qq.indexOf("?data=")+6),"UTF-8"));
        JSONObject params=request.getJSONObject("req").getJSONObject("param");
        check(qq.startsWith("https://u.y.qq.com/")&&query.equals(params.getString("query"))&&params.getInt("page_num")==3,"QQ escaped query");
        JSONObject song=new JSONObject("{id:7,mid:'m7',name:'Duet',singer:[{name:'One',mid:'p1'},{name:'Two',mid:'p2'}],album:{mid:'a1',name:'LP'},interval:210}");
        JSONObject reply=new JSONObject("{code:0,req:{code:0,data:{code:0,meta:{curpage:1,sum:0},body:{song:{list:[]}}}}}");
        check(new PlatformCatalog("tx",true,1,reply).tracks.length()==0,"legitimate empty response");
        JSONObject req=reply.getJSONObject("req");
        req.put("code",2001);
        try{new PlatformCatalog("tx",true,1,reply);throw new AssertionError("QQ error hidden");}catch(WebAudio.Problem expected){}
        req.put("code",0).getJSONObject("data").getJSONObject("body").getJSONObject("song").getJSONArray("list").put(song);
        JSONObject duet=new PlatformCatalog("tx",true,1,reply).tracks.getJSONObject(0);
        check(duet.getString("id").equals("tx:m7")&&duet.getJSONObject("musicInfo").getLong("songId")==7&&
            duet.getString("artist").equals("One / Two")&&RelatedCatalog.id(duet,"two").equals("p2")&&
            RelatedCatalog.id(duet,null).equals("a1")&&RelatedCatalog.id(duet,"other").isEmpty(),"modern QQ metadata");
        JSONObject suggestion=new JSONObject("{id:7,mid:'m7',name:'Duet',singer:'Fallback'}");
        JSONObject batch=new JSONObject("{d0:{code:0,data:{}}}");
        batch.getJSONObject("d0").getJSONObject("data").put("track_info",song);
        PlatformCatalog suggested=QqCatalog.suggestions(java.util.Collections.singletonList(suggestion),batch);
        check(!suggested.more&&!suggested.note.isEmpty()&&suggested.tracks.getJSONObject(0).getString("artist").equals("One / Two"),"suggested track details");
        suggestion.put("mid","other");
        check(QqCatalog.suggestions(java.util.Collections.singletonList(suggestion),batch).tracks.getJSONObject(0).getString("artist").equals("Fallback"),"wrong suggestion ID");
        JSONObject album=new JSONObject("{code:0,req:{code:0,data:{albumMid:'a1',totalNum:1,songList:[]}}}");
        album.getJSONObject("req").getJSONObject("data").getJSONArray("songList").put(new JSONObject().put("songInfo",song));
        check(RelatedCatalog.parse("tx",true,"a1","LP",1,album).tracks.getJSONObject(0).getString("id").equals("tx:m7"),"album song");
        try{RelatedCatalog.parse("tx",true,"other","LP",1,album);throw new AssertionError("wrong album");}catch(IOException expected){}
        JSONObject kgAlbum=new JSONObject("{data:{total:1,info:[{filename:'One - Song',album_id:21,audio_id:44,hash:'abc'}]}}");
        JSONObject track=RelatedCatalog.parse("kg",true,"21","LP",1,kgAlbum).tracks.getJSONObject(0);
        check(track.getString("album").equals("LP")&&track.getString("title").equals("Song")&&track.getJSONObject("musicInfo").getString("hash").equals("abc"),"Kugou album");
        JSONObject kwSinger=new JSONObject("{total:1,musiclist:[{name:'Duet',artist:'One&Two',allartistid:'31&32',musicrid:12,albumid:'21'}]}");
        track=RelatedCatalog.parse("kw",false,"31","One",1,kwSinger).tracks.getJSONObject(0);
        check(RelatedCatalog.id(track,"two").equals("32")&&RelatedCatalog.id(track,null).equals("21"),"Kuwo credits");
        songs.put(new JSONObject().put("id",31).put("name","Test"));
        JSONObject wySinger=new JSONObject("{code:200,artist:{id:123}}").put("hotSongs",songs);
        check(RelatedCatalog.parse("wy",false,"123","One",2,wySinger).tracks.getJSONObject(0).getString("id").equals("wy:31"),"artist second page");
        try{RelatedCatalog.url("kg",true,"1&page=2",1);throw new AssertionError("unsafe ID");}catch(IOException expected){}
        log("Catalog OK");
    }
    void plugins()throws Exception{
        Context c=getTargetContext();
        String mf="const axios=require('axios');module.exports={platform:'Demo',async search(q,p,t){"+
            "return {isEnd:true,data:(await axios.get('https://example.org/',{params:{q}})).data}},"+
            "getMediaSource(s,q){return {url:s.url+'?quality='+q}}}";
        String lx="const {EVENT_NAMES,on,send,request}=lx;on(EVENT_NAMES.request,({source,info})=>"+
            "new Promise((resolve,reject)=>request('https://example.org/'+info.musicInfo.songmid,{},"+
            "(e,r)=>e?reject(e):resolve(r.body.url+'?q='+info.type))));"+
            "send(EVENT_NAMES.inited,{sources:{tx:{actions:['musicUrl'],qualitys:['128k','flac']}}})";
        JSONObject init=new JSONObject().put("op","init");
        check("MusicFree".equals(PluginService.run(c,mf,init,x->null).getString("kind")),"MF import");
        check(PluginService.run(c,lx,init,x->null).getJSONObject("sources").has("tx"),"LX import");
        JSONObject search=new JSONObject().put("op","search").put("query","hello world").put("page",1);
        JSONObject row=PluginService.run(c,mf,search,x->x.contains("hello%20world")?
            "[{\"id\":1,\"title\":\"Demo\",\"url\":\"https://example.org/a\"}]":null).getJSONArray("tracks").getJSONObject(0);
        JSONObject resolve=new JSONObject().put("op","resolve").put("item",row).put("quality","high");
        check(PluginService.run(c,mf,resolve,x->null).getString("url").endsWith("=high"),"MF resolution");
        resolve.put("item",SourceFormat.lx("tx",new JSONObject().put("songmid","test"))).remove("quality");
        check(PluginService.run(c,lx,resolve,x->x.contains("test")?"{\"url\":\"https://example.org/a\"}":null)
            .getString("url").endsWith("=flac"),"LX resolution");
        java.util.concurrent.atomic.AtomicInteger hits=new java.util.concurrent.atomic.AtomicInteger();
        String idle=lx+";request('https://example.org/idle',{},()=>{})";
        PluginService.run(c,idle,resolve,x->{hits.incrementAndGet();return "{\"url\":\"https://example.org/a\"}";});
        check(hits.get()==1,"skip idle LX requests");
        String deferred="lx.on('request',e=>'https://example.org/'+e.info.musicInfo.source);"+
            "clearTimeout(setTimeout(()=>lx.send('inited',{}),10));"+
            "setTimeout(()=>lx.send('inited',{sources:{tx:{actions:['musicUrl'],qualitys:['128k']}}}),100)";
        check(PluginService.run(c,deferred,init,x->null).getJSONObject("sources").has("tx"),"deferred init");
        check(PluginService.run(c,deferred,resolve,x->null).getString("url").endsWith("/tx"),"manual platform");
        check(SourceFormat.parse("#EXTM3U\n#EXTINF:-1,Demo\nhttps://example.org/music")
            .getJSONArray("tracks").getJSONObject(0).getString("title").equals("Demo"),"M3U");
        check(SourceFormat.parse("{\"name\":\"List\",\"tracks\":[{\"title\":\"A\",\"url\":\"https://example.org/a\"}]}")
            .getString("kind").equals("歌单"),"JSON playlist");
        for(String bad:new String[]{"http://example.org","https://user@example.org/music","file:///tmp/test","https://localhost/a"}){
            try{WebAudio.url(bad);throw new AssertionError("URL invalid");}catch(IOException ok){}
        }
        check(!WebAudio.external(java.net.InetAddress.getLoopbackAddress()),"public addresses only");
        try{PluginService.run(c,"for (;;) {}",init,x->null);throw new AssertionError("timeout");}
        catch(IOException expected){}
        check(PluginService.run(c,mf,init,x->null).has("kind"),"interpreter recovery");
        String charts="module.exports={platform:'Charts',getTopLists(){return [{title:'A',data:[{id:'p',title:'List'}]}]},"+
            "async getTopListDetail(list){let r=await fetch('https://example.org/');if(!r.ok||list.id!=='p')throw Error();"+
            "return {musicList:Array.from({length:(await r.json()).total},(_,id)=>({title:'Entry',id}))}}}";
        JSONObject meta=PluginService.run(c,charts,init,x->null);
        check(meta.getBoolean("lists")&&!meta.getBoolean("search"),"lists-only plugin");
        JSONObject chart=PluginService.run(c,charts,new JSONObject().put("op","lists"),x->null).getJSONArray("lists").getJSONObject(0);
        JSONObject args=new JSONObject().put("op","detail").put("item",chart).put("page",1);
        int next=0,count=0;
        do{
            JSONObject reply=PluginService.run(c,charts,args.put("offset",next),x->"{\"total\":201}");
            JSONArray rows=reply.getJSONArray("tracks");
            check(rows.length()>0&&rows.length()<=100&&count<201,"bounded page");
            for(int i=0;i<rows.length();i++)check(rows.getJSONObject(i).getInt("id")==count++,"sequence");
            next=reply.getInt("offset");
        }while(next>0);
        check(count==201,"long playlist");
        String shared="module.exports={platform:'Links',importPlaylist(url){return [{title:'Item',url}]}}";
        JSONObject share=new JSONObject().put("op","playlist").put("query","https://example.org/one");
        check(PluginService.run(c,shared,share,x->null).getJSONArray("tracks").length()==1,"shared playlist");
        JSONObject badQuality=resolve.put("quality","flac24bit");
        check("quality".equals(PluginService.run(c,lx,badQuality,x->null).getString("error")),"LX unavailable format");
        check(!WebAudio.unsupported("https://example.org/live.m3u8?channel=1").isEmpty(),"HLS notice");
        check(WebAudio.status(404).contains("失效")&&WebAudio.status(403).contains("授权"),"different HTTP failures");
        check(WebAudio.failure(new java.net.SocketTimeoutException(),true).contains("超时"),"stream timeout");
        check(!WebAudio.failure(new IOException("sensitive"),false).contains("sensitive"),"redacted diagnostic");
        log("Sources OK");
    }
    void tap(String text)throws Exception{
        long end=SystemClock.elapsedRealtime()+6000;
        android.graphics.Rect previous=new android.graphics.Rect();
        while(SystemClock.elapsedRealtime()<end){
            android.view.accessibility.AccessibilityNodeInfo root=getUiAutomation().getRootInActiveWindow();
            if(root!=null&&host.getPackageName().equals(String.valueOf(root.getPackageName()))){
                for(android.view.accessibility.AccessibilityNodeInfo node:root.findAccessibilityNodeInfosByText(text)){
                    if(!text.equals(String.valueOf(node.getText()))&&!text.equals(String.valueOf(node.getContentDescription())))continue;
                    android.graphics.Rect r=new android.graphics.Rect();node.getBoundsInScreen(r);
                    // The alert resizes after onShow, especially when the password IME is closing.
                    if(r.isEmpty()||!node.isVisibleToUser()||!node.isEnabled())continue;
                    if(!previous.equals(r)){previous.set(r);break;}
                    long t=SystemClock.uptimeMillis();
                    for(int type:new int[]{MotionEvent.ACTION_DOWN,MotionEvent.ACTION_UP}){
                        MotionEvent e=MotionEvent.obtain(t,SystemClock.uptimeMillis(),type,r.centerX(),r.centerY(),0);
                        e.setSource(InputDevice.SOURCE_TOUCHSCREEN);sendPointerSync(e);e.recycle();
                    }
                    waitForIdleSync();Thread.sleep(350);return;
                }
            }
            Thread.sleep(100);
        }
        throw new AssertionError("tap "+text);
    }
    void playbackProfiles()throws Exception{
        check(Route.television(0x24,false,true,true),"TV UI even with touch and night bits");
        check(Route.television(0x11,true,false,true),"Leanback overrides APK");
        check(!Route.television(0x21,false,true,false),"touch phone with TV build");
        check(Route.television(0,false,false,false)&&!Route.television(0,false,false,true),"unknown hardware");
        ui(()->{
            SharedPreferences p=m.prefs;
            boolean detected=m.television;
            check(detected==Route.television(m,Main.PHONE),"runtime classification");
            check(m.route==(detected?1:0)&&Route.prefetch(m)==(detected?2:1),"startup values");
            check(!p.contains("route")&&!p.contains("prefetch")&&!p.contains("tvPcmMode"),"defaults are not overrides");
            check(m.updates.testing()&&!p.contains("lyricStyle")&&m.lyrics.styleName().equals("智能跟唱")&&
                !p.getBoolean("online",false),"RC defaults and privacy");
            String[] oldModes={"精准同步","智能跟唱","整句高亮"};
            for(int i=0;i<oldModes.length;i++){
                p.edit().putInt("lyricStyle",i).apply();
                check(m.lyrics.styleName().equals(oldModes[i]),"saved lyric mode "+i);
            }
            p.edit().remove("lyricStyle").apply();
            for(boolean television:new boolean[]{true,false}){
                m.television=television;
                check(m.lyrics.aiLead()==(television?0:60)&&!p.contains("aiLeadMs"),"AI display by device");
                p.edit().putInt("aiLeadMs",0).apply();
                check(m.lyrics.aiLead()==0,"saved zero overrides the phone default");
                p.edit().remove("aiLeadMs").apply();
                check(Route.preferredRoute(m)==(television?1:0),"device output");
                check(Route.prefetch(m)==(television?2:1),"device prefetch");
                check(Route.pcmMode(m)==(television?Route.FIXED_RATE:Route.AUTO),"PCM default");
                check(!Route.fixedPcm(m,2)&&!Route.fixedPcm(m,4),"USB bypass");
                p.edit().putBoolean("tvPcm48",!television).apply();
                check(Route.pcmMode(m)==(television?Route.AUTO:Route.FIXED_RATE),"legacy PCM false/true");
                p.edit().putInt("route",0).putInt("tvPcmMode",Route.FIXED_51)
                    .putInt("prefetch",0).putBoolean("testUpdates",false).putInt("lyricStyle",1).apply();
                check(Route.preferredRoute(m)==0&&Route.prefetch(m)==0&&Route.pcmMode(m)==Route.FIXED_51,
                    "manual audio settings preserved");
                check(!new Updates(m).testing(),"saved stable channel wins");
                m.hdmiSlot.surround=Route.ENHANCE|Route.DEFAULT_MIX;
                Route.resetPlayback(m);
                check(m.route==(television?1:0)&&Route.prefetch(m)==(television?2:1)&&
                    Route.pcmMode(m)==(television?Route.FIXED_RATE:Route.AUTO)&&
                    m.hdmiSlot.surround==Route.DEFAULT_MIX,"scoped restore");
                check(!m.updates.testing()&&m.lyrics.style()==1&&p.contains("catalog"),"non-audio preferences retained");
                p.edit().remove("testUpdates").remove("lyricStyle").apply();
            }
            m.television=detected;m.route=Route.preferredRoute(m);
        });
        log("Runtime TV/mobile defaults, legacy migration and audio reset OK");
    }
    void mixPanel()throws Exception{
        host=getTargetContext();
        check(host.getPackageName().equals("net.lumadsd.keys"),"isolated TV");
        SharedPreferences prefs=host.getSharedPreferences("library",0);
        prefs.edit().clear().putBoolean("autoCheck",false).commit();
        new Catalog(prefs).save(null,new Catalog.Entry("qa","本地测试","local","","","",""),true);
        m=(Main)startActivitySync(new Intent(host,Main.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        until(()->m.hasWindowFocus()&&!m.loading,"launch TV");
        tap("设置");tap("环绕增强");tap("立体声扩展到 5.1");
        check(m.hdmiSlot.surround==(Route.ENHANCE|Route.DEFAULT_MIX),"preview");
        sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
        until(()->m.hdmiSlot.surround==Route.DEFAULT_MIX,"preview rollback");
        check(Route.pcmMode(m)==(m.television?Route.FIXED_RATE:Route.AUTO),"cancel preserved output mode");
        tap("环绕增强");tap("立体声扩展到 5.1");
        tap("调节中置强度");tap("调节环绕音量");tap("调节空间感");
        check(m.hdmiSlot.surround!=(Route.ENHANCE|Route.DEFAULT_MIX),"slider input");
        tap("恢复默认");tap("应用");
        check(prefs.getInt("stereoSurround",0)==(Route.ENHANCE|Route.DEFAULT_MIX)
                &&Route.pcmMode(m)==Route.FIXED_51,"save mix");
        tap("环绕增强");tap("立体声扩展到 5.1");tap("应用");
        check(prefs.getInt("stereoSurround",0)==Route.DEFAULT_MIX&&Route.pcmMode(m)==Route.FIXED_51,"disable mix");
        log("Surround preview, rollback, levels, reset and bypass OK");
    }
    void touch()throws Exception{
        host=getTargetContext();
        check(host.getPackageName().equals("net.lumadsd.touch"),"isolated phone");
        SharedPreferences prefs=host.getSharedPreferences("library",0);
        prefs.edit().clear().putBoolean("autoCheck",false).commit();
        new Catalog(prefs).save(null,new Catalog.Entry("qa","本地测试","local","","","",""),true);
        host.getSharedPreferences("sources",0).edit().clear().putString("web-test","测试歌单").putString("kind.web-test","歌单").commit();
        host.deleteDatabase("tracks.db");host.deleteDatabase("sources.db");
        Song local=new Song("qa","demo.flac");local.artist="羅華";local.title="本地单曲";
        try(Index ix=new Index(host)){ix.put(local,1);}
        m=(Main)startActivitySync(new Intent(host,Main.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        until(()->m.hasWindowFocus()&&!m.loading,"launch phone");
        playbackProfiles();
        JSONObject data=SourceFormat.parse("[{\"url\":\"https://example.org/song.flac\",\"title\":\"在线单曲\",\"artist\":\"罗华 / 歌手乙\"}]");
        java.lang.reflect.Method save=Online.class.getDeclaredMethod("save",String.class,String.class,JSONObject.class);
        save.setAccessible(true);save.invoke(m.online,"web-test","",data);
        ui(()->m.sources.open("web-test"));
        tap("在线单曲 的歌曲选项");tap("收藏歌曲");
        until(()->m.shelf.db.list(Index.FAV).size()==1,"saved web song");
        tap("在线单曲 的歌曲选项");tap("收藏艺术家 · 选择歌手");tap("收藏 · 罗华");
        until(()->m.shelf.db.artists().size()==1,"saved artist");
        Song song=m.shelf.db.list(Index.FAV).get(0);
        java.lang.reflect.Method read=Online.class.getDeclaredMethod("read",String.class,String.class);
        read.setAccessible(true);
        check(SourceFormat.path((JSONObject)read.invoke(m.online,song.id,song.path)).equals(song.path),"playback descriptor");
        tap("曲库");until(()->m.shelf.browsing()&&!m.shelf.page.loading,"phone library");
        tap("更多");tap("收藏的艺术家");tap("罗华");
        until(()->m.shelf.page.shown.size()==2,"combined artist");
        tap("本地单曲 的歌曲选项");tap("收藏歌曲");
        until(()->m.shelf.db.list(Index.FAV).size()==2,"saved local song");
        tap("更多");tap("收藏的歌曲");tap("在线单曲 的歌曲选项");tap("取消收藏歌曲");
        until(()->!m.shelf.page.loading&&m.shelf.page.shown.size()==1,"remove one");
        check(m.shelf.db.has(Index.FAV,local)&&m.shelf.db.artists().size()==1&&m.queue.isEmpty()&&m.song==null,"independent saves without playback");
        tap("设置");
        check(m.updates.testing(),"pre-release follows test channel");
        prefs.edit().putBoolean("testUpdates",false).apply();
        ui(()->{
            ScrollView scroll=(ScrollView)m.settingsPage.right.getParent();
            scroll.scrollTo(0,scroll.getChildAt(0).getHeight());
            prefs.edit().putLong("lastCheck",123).apply();
        });
        tap("更新渠道");tap("测试版 · 包含预发布，可能不稳定");
        check(new Updates(m).testing()&&!prefs.contains("lastCheck")&&!prefs.getBoolean("autoCheck",true),"test channel saved independently");
        tap("更新渠道");tap("正式版 · 仅接收正式发布");
        check(!new Updates(m).testing(),"switch back to stable");
        log("Update channels OK");
        sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
        log("Touch favorites OK");
        until(()->m.settingsPage==null,"dismiss settings");
        if("1".equals(retryFlag))retry(song);
    }
    String retryFlag;
    void retry(Song web)throws Exception{
        m.local.mkdirs();
        File test=new File(m.local,"retry.wav");
        java.nio.file.Files.deleteIfExists(test.toPath());
        Song missing=new Song("qa","retry.wav");
        missing.lrc="retry.lrc";
        ui(()->{
            m.shelf.dismissMenu();
            m.queue.add(web);m.index=0;m.resumeMs=4100;
            host.getSharedPreferences("sources",0).edit().putBoolean("off."+web.id,true).apply();
            m.toggle();
            check(m.song==null&&m.resumeMs==4100,"disabled source retained resume");
            m.queue.set(0,missing);m.toggle();
        });
        until(()->m.song==null&&m.prefs.contains("lastFailure"),"read failure");
        check(m.resumeMs==4100&&!m.prefs.getString("lastFailure","").contains(missing.path),"redacted failure with resume");
        try(InputStream in=host.getAssets().open("retry.wav")){java.nio.file.Files.copy(in,test.toPath());}
        java.nio.file.Files.write(new File(m.local,missing.lrc).toPath(),"[00:00]一\n[00:03]二\n[00:08]三".getBytes("UTF-8"));
        tap("重试");
        until(()->m.song!=null&&m.song.position()>=4100&&m.lyrics.lrc.timed,"resumed track with lyrics");
        ui(()->{check(m.song.position()<8000,"retry position");m.pause(true);m.expand(true);});
        tap("歌词设置");tap("歌词提前 0.2 秒");
        until(()->m.lyrics.delta==200,"lyrics adjustment");
        Engine original=m.song;
        long start=original.position();
        tap("伴奏");tap("本机实时 · 减弱居中人声");
        check(m.song==original&&original.vocalCut&&original.paused,"local mode keeps paused track");
        tap("实时伴奏");tap("原唱");
        check(m.song==original&&!original.vocalCut&&original.paused,"original restored in place");
        tap("伴奏");tap("NAS AI · 使用或生成伴奏");
        check(m.song==original&&!original.vocalCut&&original.paused,"no NAS writes from local tracks");
        File backing=new File(m.local,"backing.flac");
        try(InputStream in=host.getAssets().open("backing.flac")){
            java.nio.file.Files.copy(in,backing.toPath(),java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        }
        ui(()->m.karaoke.switchFile(original,original.library,"backing.flac",false));
        until(()->m.song!=null&&m.song.backing!=null&&m.song.output.length()>0&&m.song.paused,"AI backing");
        check(m.song.item==original.item&&Math.abs(m.song.position()-start)<120&&m.lyrics.delta==200,"AI timeline");
        tap("AI 伴奏");tap("原唱");
        until(()->m.song!=null&&m.song.backing==null&&m.song.output.length()>0,"original file");
        check(m.song.item==original.item&&m.song.paused&&Math.abs(m.song.position()-start)<120&&m.lyrics.delta==200,
            "restored paused original, position and lyrics");
        log("Real-time cut, NAS guard and backing file round trip OK");
        ui(()->{m.clearQueue();m.expand(false);});
        tap("设置");tap("最近播放故障");tap("清除记录");
        until(()->!m.prefs.contains("lastFailure"),"clear report");
        log("Retry, resume, lyrics adjustment and failure history OK");
    }
    void audioFocus()throws Exception{
        host=getTargetContext();
        check(!Main.PHONE&&host.getPackageName().equals("net.lumadsd.keys"),"isolated TV test");
        SharedPreferences prefs=host.getSharedPreferences("library",0);
        prefs.edit().clear().putBoolean("autoCheck",false).putBoolean("online",false).commit();
        new Catalog(prefs).save(null,new Catalog.Entry("qa","本地测试","local","","","",""),true);
        host.deleteDatabase("tracks.db");
        Intent launch=new Intent(host,Main.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK|Intent.FLAG_ACTIVITY_SINGLE_TOP);
        m=(Main)startActivitySync(launch);
        until(()->m.resumed&&!m.loading,"launch");
        java.util.ArrayList<Song> tracks=new java.util.ArrayList<>();
        for(String file:new String[]{"silent.wav","next.wav"}){
            try(InputStream in=host.getAssets().open("retry.wav")){
                java.nio.file.Files.copy(in,new File(m.local,file).toPath(),java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
            tracks.add(new Song("qa",file));
        }
        ui(()->m.play(tracks,0));
        for(int pass=0;pass<2;pass++){
            until(()->m.song!=null&&m.song.position()>650&&m.warm!=null,"play and preload");
            Engine active=m.song,next=m.warm;
            android.media.AudioTrack track=active.track;
            int epoch=m.playbackEpoch;
            boolean pauseFirst=pass==1;
            ui(()->{if(pauseFirst)m.pause(true);check(m.moveTaskToBack(true),"Home");});
            until(()->m.playbackEpoch>epoch&&m.song==null&&m.warm==null&&active.cancelled&&next.cancelled&&
                track.getState()==android.media.AudioTrack.STATE_UNINITIALIZED,"release output");
            long saved=m.resumeMs;
            check(saved>=600&&prefs.getLong("resume",-1)==saved&&m.index==0,"saved position");
            ui(()->{m.start(1);check(m.song==null&&m.index==0,"blocked background start");});
            log("Home paused="+pauseFirst+" released, saved="+saved);
            ui(()->host.startActivity(launch));
            until(()->m.resumed&&m.hasWindowFocus(),"return");
            ui(()->{check(m.song==null,"no autoplay");m.toggle();});
            until(()->m.song!=null&&!m.song.buffering&&m.song.position()>=saved,"manual resume");
        }
        Engine current=m.song;
        ui(()->m.focusChanged(android.media.AudioManager.AUDIOFOCUS_LOSS_TRANSIENT));
        until(()->current.cancelled&&current.track==null&&m.song==null,"focus loss");
        ui(()->{m.focusChanged(android.media.AudioManager.AUDIOFOCUS_GAIN);check(m.song==null,"no focus autoplay");});
        log("Manual resume and focus loss OK");
    }
    void autoQuality(SharedPreferences sources)throws Exception{
        String id="web-auto";
        sources.edit().putString(id,"QA").putString("kind."+id,"LX").putString("rev."+id,"auto1").commit();
        String script="lx.on('request',({source,info})=>{const r=info.lumaRoute,t=info.type,n=info.musicInfo.songmid;"+
            "if(t==='flac'&&['miss','offline','denied','limited'].includes(n)){r.report('wy',n);throw Error(n)}"+
            "if(r.skip.includes('wy'))throw Error('skip');r.report('wy','ok');return 'https://example.org/'+n+'/'+t});"+
            "lx.send('inited',{lumaRoutes:true,defaultQuality:'flac',sources:{"+
            "tx:{actions:['musicUrl'],qualitys:['128k','flac','320k']},wy:{actions:['musicUrl'],qualitys:['flac','128k']}}})";
        JSONObject data=PluginService.run(host,script,new JSONObject().put("op","init"),q->null).put("script",script);
        java.util.Map<String,String> paths=new java.util.HashMap<>();
        try(android.database.sqlite.SQLiteDatabase db=host.openOrCreateDatabase("sources.db",0,null)){
            String sql="INSERT INTO payload VALUES(?,?,?)";
            db.execSQL(sql,new Object[]{id,"",data.toString()});
            for(String n:new String[]{"miss","offline","fail","ok","denied","limited","cancel","forbidden","low"}){
                JSONObject item=SourceFormat.lx(n.equals("low")?"wy":"tx",new JSONObject().put("songmid",n));
                paths.put(n,SourceFormat.path(item));db.execSQL(sql,new Object[]{id,paths.get(n),item.toString()});
            }
        }
        java.util.List<String> opened=new java.util.ArrayList<>();
        okhttp3.OkHttpClient mock=new okhttp3.OkHttpClient.Builder().followRedirects(false).addInterceptor(chain->
            new okhttp3.Response.Builder().request(chain.request()).protocol(okhttp3.Protocol.HTTP_1_1)
                .message("test").code(200).body(okhttp3.ResponseBody.create(okhttp3.MediaType.parse("audio/mpeg"),"sample")).build()).build();
        Online test=new Online(m,url->{throw new IOException();},(url,access,session)->{
            String level=url.substring(url.lastIndexOf('/')+1);opened.add(level);
            if(url.contains("/cancel/")){session.cancel();throw new IOException();}
            if(url.contains("/forbidden/"))throw new ReadAhead.Permanent("403");
            if((url.contains("/fail/")||url.contains("/low/"))&&!level.equals("128k"))throw new IOException();
            return new WebAudio(mock,new okhttp3.Request.Builder().url(url).build(),h->{},session);
        });
        try{
            WebAudio.Provider provider=test.library(id).online;
            for(String name:new String[]{"ok","miss","fail","low","cancel","forbidden","denied","offline","offline","limited"}){
                opened.clear();
                boolean stop=java.util.Arrays.asList("cancel","forbidden","denied","limited").contains(name);
                try(WebAudio w=provider.open(paths.get(name),new WebAudio.Session())){
                    check(!stop&&w.origin.startsWith("网易云"),"actual platform "+name);
                    String expected=name.equals("ok")?"[flac]":name.equals("fail")?"[flac, 320k, 128k]":name.equals("low")?"[flac, 128k]":"[320k]";
                    check(opened.toString().equals(expected),"order "+name+opened);
                    check(name.equals("ok")?!w.origin.contains("320k")&&!w.origin.contains("128k"):w.origin.contains("自动降级")&&w.reason.contains(opened.get(opened.size()-1)),"status "+name);
                }catch(IOException e){check(stop&&opened.size()<=1,"unexpected failure "+name+opened);}
            }
            check(!sources.contains("quality."+id),"no persisted downgrade");
        }finally{test.close();}
        log("Automatic quality, route isolation and open failures OK");
    }
    void standardQuality()throws Exception{
        host=getTargetContext();
        check(host.getPackageName().equals(Main.PHONE?"net.lumadsd.touch":"net.lumadsd.keys"),"isolated test package");
        SharedPreferences library=host.getSharedPreferences("library",0),sources=host.getSharedPreferences("sources",0);
        library.edit().clear().putBoolean("autoCheck",false).putBoolean("online",false).commit();
        new Catalog(library).save(null,new Catalog.Entry("qa","本地测试","local","","","",""),true);
        host.deleteDatabase("tracks.db");host.deleteDatabase("sources.db");
        String id="web-quality",setting="quality."+id;
        sources.edit().clear().putString(id,"QA").putString("kind."+id,"LX").putString("rev."+id,"r1").commit();
        String script="lx.on('request',({source,info})=>{"+
            "const offline=info.musicInfo.songmid==='offline';info.lumaRoute.report(source,offline?'offline':'miss');"+
            "if(offline)info.lumaRoute.report('wy','miss');throw Error('missing')});"+
            "lx.send('inited',{lumaRoutes:true,defaultQuality:'flac',sources:{"+
            "tx:{actions:['musicUrl'],qualitys:['flac','flac24bit','128k']},wy:{actions:['musicUrl'],qualitys:['flac']}}})";
        JSONObject data=PluginService.run(host,script,new JSONObject().put("op","init"),q->null).put("script",script);
        java.util.ArrayList<Song> queue=new java.util.ArrayList<>();
        try(android.database.sqlite.SQLiteDatabase db=host.openOrCreateDatabase("sources.db",0,null)){
            db.execSQL("CREATE TABLE payload(source TEXT, path TEXT, data TEXT, PRIMARY KEY(source,path))");
            String sql="INSERT INTO payload VALUES(?,?,?)";
            db.execSQL(sql,new Object[]{id,"",data.toString()});
            for(String name:new String[]{"夜空中的歌","第二首","仅支持无损","offline"}){
                JSONObject item=SourceFormat.lx(queue.size()==2?"wy":"tx",new JSONObject().put("songmid",name));
                Song song=new Song(id,SourceFormat.path(item));song.title=name;queue.add(song);
                db.execSQL(sql,new Object[]{id,song.path,item.toString()});
            }
            db.setVersion(1);
        }
        m=(Main)startActivitySync(new Intent(host,Main.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        until(()->m.resumed&&!m.loading,"launch");
        autoQuality(sources);
        ui(()->m.play(queue,0));
        until(()->m.song==null&&!m.standardButton.isShown()&&m.source.getText().toString().contains("128k"),"automatic standard attempt");
        sources.edit().putString(setting,"flac").commit();
        ui(()->m.play(queue,0));
        until(()->m.song==null&&m.standardButton.isShown()&&m.standardButton.getWidth()>0,"standard option");
        check(m.source.getText().toString().contains("普通无损")&&m.play.getText().equals("重试"),"wait for explicit selection");
        check(m.format.getText().toString().contains("128 kbps")&&"flac".equals(sources.getString(setting,"")),"preview bitrate");
        Library original=m.queueLib;
        if(!Main.PHONE){
            ui(()->m.play.requestFocusFromTouch());
            key(KeyEvent.KEYCODE_DPAD_UP);expect(m.standardButton,"standard quality");
            key(KeyEvent.KEYCODE_DPAD_DOWN);expect(m.play,"retry original");
            key(KeyEvent.KEYCODE_DPAD_UP);key(KeyEvent.KEYCODE_DPAD_CENTER);
        }else ui(()->m.standardButton.performClick());
        until(()->m.song==null&&!m.standardButton.isShown()&&m.source.getText().toString().contains("普通音质"),"manual standard attempt");
        check(!m.source.getText().toString().contains("无损")&&"flac".equals(sources.getString(setting,""))&&m.queueLib==original,"no quality leak");
        ui(()->m.play.performClick());
        until(()->m.standardButton.isShown()&&m.source.getText().toString().contains("普通无损"),"original retry");
        sources.edit().putString(setting,"flac").commit();
        ui(()->m.step(1));
        until(()->m.index==1&&m.standardButton.isShown()&&m.source.getText().toString().contains("普通无损"),"next song");
        ui(()->m.standardButton.performClick());
        until(()->m.song==null&&m.source.getText().toString().contains("普通音质"),"explicit FLAC retry");
        check("flac".equals(sources.getString(setting,"")),"manual quality retained");
        ui(()->m.step(1));
        until(()->m.index==2&&m.song==null,"no standard format");
        check(!m.standardButton.isShown(),"undeclared quality hidden");
        ui(()->m.step(1));
        until(()->m.index==3&&m.song==null,"offline");
        check(!m.standardButton.isShown(),"lossless-only fallback cannot mask an outage");
        sources.edit().putString(setting,"flac24bit").commit();
        ui(()->m.start(0));
        until(()->m.standardButton.isShown()&&m.source.getText().toString().contains("母带"),"high resolution");
        sources.edit().putString("rev."+id,"r2").commit();
        ui(()->{m.standardButton.performClick();check(m.song==null&&!m.standardButton.isShown(),"stale offer");m.clearQueue();});
        log("Standard quality OK");
    }
    void routes()throws Exception{
        host=getTargetContext();
        check(host.getPackageName().equals("net.lumadsd.keys"),"isolated test package");
        SharedPreferences p=host.getSharedPreferences("library",0);
        p.edit().clear().putBoolean("online",false).putBoolean("autoCheck",false).commit();
        new Catalog(p).save(null,new Catalog.Entry("qa","本地测试","local","","","",""),true);
        host.deleteDatabase("tracks.db");host.deleteDatabase("sources.db");
        String id="web-routing";
        SharedPreferences online=host.getSharedPreferences("sources",0);
        online.edit().clear().putString(id,"QA").putString("kind."+id,"LX").commit();
        m=(Main)startActivitySync(new Intent(host,Main.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        until(()->m.resumed&&!m.loading,"launch");
        String filename="album.wav";
        java.nio.ByteBuffer wav=java.nio.ByteBuffer.allocate(44).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        int size=60*44100*4;
        wav.putInt(0x46464952).putInt(size+36).putInt(0x45564157).putInt(0x20746d66).putInt(16)
            .putShort((short)1).putShort((short)2).putInt(44100).putInt(44100*4)
            .putShort((short)4).putShort((short)16).putInt(0x61746164).putInt(size);
        try(RandomAccessFile f=new RandomAccessFile(new File(m.local,filename),"rw")){
            f.setLength(0);f.write(wav.array());f.setLength(size+44);
        }
        Song s=new Song("qa",filename);s.title="Test";s.album="Album";s.artist="Singer";
        s.cue=true;s.from=10000;s.to=51000;
        m.shelf.db.put(s,1);
        JSONObject row=SourceFormat.lx("tx",new JSONObject().put("songmid","11111111111111").put("duration",41)
            .put("name",s.title).put("singer",s.artist).put("albumName",s.album));
        Song web=new Song(id,SourceFormat.path(row));web.title=s.title;web.artist=s.artist;web.album=s.album;
        try(android.database.sqlite.SQLiteDatabase db=host.openOrCreateDatabase("sources.db",0,null)){
            db.execSQL("CREATE TABLE payload(source TEXT, path TEXT, data TEXT, PRIMARY KEY(source,path))");
            db.execSQL("INSERT INTO payload VALUES(?,?,?)",new Object[]{id,web.path,row.toString()});
            db.setVersion(1);
        }
        Library origin=m.online.library(id);
        WebAudio.Session net=new WebAudio.Session();
        p.edit().putBoolean("preferLibrary",false).commit();
        check(origin.preferred.find(web.path,net)==null,"opt out");
        p.edit().putBoolean("preferLibrary",true).commit();
        check(origin.preferred.find(web.path,net)!=null,"indexed match");
        ui(()->m.play(new java.util.ArrayList<>(java.util.Collections.singletonList(web)),0));
        until(()->m.song!=null&&m.song.position()>300,"play indexed CUE");
        Engine job=m.song;
        check("本机".equals(job.origin)&&job.duration==41000&&job.item==web&&job.position()<9000,"CUE offset/queue");
        ui(()->job.seek(24000));
        until(()->job.position()>=24000&&job.position()<29000,"relative seek");
        ui(()->m.clearQueue());
        s.title="Test (Live)";m.shelf.db.put(s,2);
        check(origin.preferred.find(web.path,net)==null,"live version");
        s.title="Test";s.to=0;m.shelf.db.put(s,3);
        java.util.concurrent.atomic.AtomicBoolean attempted=new java.util.concurrent.atomic.AtomicBoolean();
        origin.online=(path,session)->{attempted.set(true);throw new IOException();};
        Engine wrong=new Engine(m,origin,web);
        wrong.begin(null,0);wrong.run();
        check(attempted.get()&&wrong.track==null,"duration mismatch falls back");
        log("Routes OK: indexed CUE, original queue, seek, opt out, live rejection, fallback");
    }
    void timingCache()throws Exception{
        String words="[00:01.00]<00:01.00>测试<00:01.30>行<00:02.30>\n[00:03.00]<00:03.00>第二<00:03.50>行<00:04.20>";
        String plain="[00:01.00]测试行\n[00:03.00]第二行";
        Song song=new Song("test","demo.flac");song.title="demo"+System.nanoTime();song.artist="fixture";
        String file=new TimingMap(song.title,song.artist,8000,0,Lrc.parse(words)).name;
        File saved=new File(new File(m.getNoBackupFilesDir(),"timing"),file);
        ui(()->{
            check("仅本机".equals(m.lyrics.sync.status()),"cloud off by default");
            m.lyrics.sync.open();
        });
        tap("取消");
        ui(()->{
            Engine e=m.song=new Engine(m,new Library("","","",m.local),song);
            e.duration=8000;
            m.lyrics.display(e,++m.lyrics.version,words,"fixture",0);
        });
        until(()->saved.length()==112,"saved on device");
        ui(()->{
            m.lyrics.display(m.song,++m.lyrics.version,plain,"fixture",0);
            m.lyrics.current=0;
        });
        until(()->m.lyrics.lrc.words&&m.lyrics.lrc.lines.get(1).words,"reused locally");
        ui(()->{
            check(m.lyrics.lrc.lines.get(1).spans.get(3500L)==2,"word boundary");
            m.song.cancel();m.song=null;m.lyrics.reset();
        });
        log("Timing OK: opt-in, dialog, local cache and matching");
    }
    static byte[] signal(int rate){
        ByteBuffer data=ByteBuffer.allocate(rate*4*2).order(ByteOrder.LITTLE_ENDIAN);
        Random random=new Random(14);
        double[] starts={.4,.74,1.42,1.69,2.38,2.83};
        int[] pitch={255,190,302,215,258,198};
        for(int i=0;i<rate*4;i++){
            double t=i/(double)rate;
            double v=.015*Math.sin(t*2*Math.PI*145)+.005*random.nextGaussian();
            for(int j=0;j<starts.length;j++){
                double dt=t-starts[j],len=j+1<starts.length?starts[j+1]-starts[j]-.07:.3;
                if(dt<0||dt>len)continue;
                double x=2*Math.PI*pitch[j]*dt;
                v+=.2*Math.min(1,Math.min(dt/.04,(len-dt)/.04))*(Math.sin(x)+.7*Math.sin(2*x)+.3*Math.sin(5*x));
            }
            data.putShort((short)(v*30000));
        }
        return data.array();
    }
    void songTiming()throws Exception{
        host=getTargetContext();
        check(host.getPackageName().equals(Main.PHONE?"net.lumadsd.touch":"net.lumadsd.keys"),"isolated test package");
        SharedPreferences prefs=host.getSharedPreferences("library",0);
        prefs.edit().clear().putBoolean("autoCheck",false).commit();
        host.getSharedPreferences("sources",0).edit().clear().commit();
        new Catalog(prefs).save(null,new Catalog.Entry("qa","本地音乐","local","","","",""),true);
        m=(Main)startActivitySync(new Intent(host,Main.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        until(()->m.hasWindowFocus()&&m.resumed&&!m.loading,"launch");
        // The landscape package also runs on touch-enabled emulators.
        ui(()->m.television=!Main.PHONE);
        timingCache();aiTiming();
    }
    void checkAiDisplay(Engine job,File saved)throws Exception{
        byte[] before=java.nio.file.Files.readAllBytes(saved.toPath());
        Lyrics v=m.lyrics;
        int lead=Main.PHONE?60:0,expected=510+lead;
        // Hold the normal 120 ms progress tick. A silent clock crosses the intro
        // and then advances within a syllable using only display frame callbacks.
        ui(()->{
            m.timer.removeCallbacks(m.tick);
            v.key="offset.qa";job.buffering=false;job.offset=399-lead;
            m.expand(true);v.wake();
            check(v.current==-1&&v.aiLead()==lead,"default AI lead");
            job.offset=400-lead;
        });
        until(()->v.current==0&&v.point==400&&v.list.getChildCount()>=2,"intro without player tick");
        ui(()->job.offset=510);
        until(()->v.point==expected,"sweep without player tick");
        ui(()->{job.paused=true;v.wake();job.offset=630;});
        Thread.sleep(250);
        ui(()->{
            check(v.point==expected,"paused frame stayed put");
            job.offset=510;job.paused=false;v.wake();
        });
        tap("歌词设置");tap("AI 跟唱微调 · "+(Main.PHONE?"提前 60 ms":"不补偿"));tap("提前 20 ms");
        until(()->v.point==expected+20&&v.aiLead()==lead+20&&job.position()==510,"live lead");
        tap("延后 20 ms");
        until(()->v.point==expected&&v.aiLead()==lead,"live delay");
        if(Main.PHONE){
            tap("不补偿");
            until(()->v.point==510&&v.aiLead()==0,"no compensation");
            ui(v::tuneAi);
        }
        tap("延后 20 ms");
        until(()->v.point==490&&v.aiLead()==-20,"delay after zero");
        tap("恢复默认");
        until(()->v.point==expected&&v.aiLead()==lead&&!m.prefs.contains("aiLeadMs"),"restore device default");
        ui(v::settings);tap("歌词提前 0.2 秒");
        until(()->v.point==710&&v.aiLead()==0&&v.delta==200,"manual offset wins");
        ui(v::settings);tap("重置偏移");
        until(()->v.point==expected&&v.aiLead()==lead&&v.delta==0,"reset manual offset");
        check(java.util.Arrays.equals(before,java.nio.file.Files.readAllBytes(saved.toPath())),"unchanged timing cache");
        ui(()->{m.expand(false);job.offset=780;});
        Thread.sleep(250);
        ui(()->{
            check(v.point==expected,"hidden frame stayed put");
            job.offset=0;job.buffering=true;m.expand(true);
            m.timer.post(m.tick);
        });
        log("Display OK: intro, sweep, pause, live settings, manual priority, media clock, cache and hide");
    }
    void aiTiming()throws Exception{
        String raw="[00:00.40]甲乙丙丁戊己\n[00:03.40]下一句";
        Song item=new Song("test","sample.flac");item.title="synthetic"+System.nanoTime();item.artist="test";
        TimingMap map=new TimingMap(item.title,item.artist,4000,0,Lrc.parse(raw),true);
        File saved=new File(new File(m.getNoBackupFilesDir(),"timing"),map.name);
        ui(()->{
            Engine e=m.song=new Engine(m,new Library("","","",m.local),item);
            e.duration=4000;
            m.lyrics.display(e,++m.lyrics.version,raw,"fixture",0);
            check(e.observer==null,"AI must be opt-in");
            m.lyrics.chooseStyle();
        });
        tap("AI 智能跟唱（实验）");
        until(()->m.lyrics.style()==Lyrics.AI&&m.song.observer!=null,"AI enabled");
        Engine job=m.song;
        byte[] source=signal(44100);
        for(int p=0;p<source.length;p+=32768){
            int n=Math.min(32768,source.length-p);
            java.nio.ByteBuffer buf=java.nio.ByteBuffer.wrap(source);
            buf.position(p+n);
            job.observer.accept(item,buf,n,p*1000L/88200,44100,2,16);
            check(buf.position()==p+n,"unchanged PCM cursor");
        }
        until(()->saved.length()>80,"inferred row saved");
        check(map.decode(java.nio.file.Files.readAllBytes(saved.toPath())).get(0).lastEntry().getValue()==6,"complete row");
        ui(()->m.lyrics.display(job,++m.lyrics.version,raw,"fixture",0));
        until(()->m.lyrics.ai.status(0).equals("AI 逐字"),"AI cache reused");
        if(singTest)checkAiDisplay(job,saved);
        ui(()->{
            check(!m.lyrics.lrc.words,"estimate kept separate");
            // Same row starts and text, but the remaining row now has an original timeline.
            String mixed=raw.replace("下一句","<00:03.400>下<00:03.590>一<00:03.800>句<00:04.000>");
            m.lyrics.display(job,++m.lyrics.version,mixed,"fixture",0);
        });
        until(()->m.lyrics.ai!=null&&m.lyrics.ai.status(0).equals("AI 逐字")&&
            m.lyrics.lrc.lines.get(1).words&&job.observer==null,"no PCM work for a fully covered song");
        ui(()->{
            check(!m.lyrics.lrc.lines.get(0).words,"original and AI rows remain distinct");
            if(singTest){
                m.lyrics.update(3390);
                check(m.lyrics.current==0,"real words do not start early");
                m.lyrics.update(3400);
                check(m.lyrics.current==1&&m.lyrics.point==3400,"real words use exact timestamps");
            }
            m.lyrics.chooseStyle();
        });
        tap("精准同步");
        until(()->job.observer==null&&m.lyrics.ai==null,"AI detached");
        ui(()->{
            m.prefs.edit().remove("lyricStyle").apply();
            m.song.cancel();m.song=null;m.lyrics.reset();
        });
        log("AI timing OK: opt-in, PCM, cache, original priority, idle on reuse, disable");
    }
    String sealDemo(String data,byte[] salt,byte[] key)throws Exception{
        byte[] iv=new byte[12];new java.security.SecureRandom().nextBytes(iv);
        javax.crypto.Cipher c=javax.crypto.Cipher.getInstance("AES/GCM/NoPadding");
        c.init(javax.crypto.Cipher.ENCRYPT_MODE,new javax.crypto.spec.SecretKeySpec(key,"AES"),
            new javax.crypto.spec.GCMParameterSpec(128,iv));
        c.updateAAD("LUMA-ENC/1:".getBytes("US-ASCII"));c.updateAAD(salt);
        ByteArrayOutputStream out=new ByteArrayOutputStream();out.write(salt);out.write(iv);out.write(c.doFinal(data.getBytes("UTF-8")));
        return "LUMA-ENC/1:"+java.util.Base64.getEncoder().encodeToString(out.toByteArray());
    }
    void checkCapture(){
        for(View root:android.view.inspector.WindowInspector.getGlobalWindowViews()){
            WindowManager.LayoutParams params=(WindowManager.LayoutParams)root.getLayoutParams();
            check((params.flags&WindowManager.LayoutParams.FLAG_SECURE)==0,"screen capture blocked");
        }
    }
    EditText passwordInput() {
        for(View root:android.view.inspector.WindowInspector.getGlobalWindowViews()){
            View focus=root.findFocus();
            if(focus instanceof EditText&&"音源密码".equals(String.valueOf(((EditText)focus).getHint())))return (EditText)focus;
        }
        return null;
    }
    String passwordError(EditText field){
        LinearLayout form=(LinearLayout)field.getParent();
        return ((TextView)form.getChildAt(form.indexOfChild(field)+1)).getText().toString();
    }
    void typePassword(String value,boolean previousError)throws Exception{
        long end=SystemClock.elapsedRealtime()+18000;
        while(SystemClock.elapsedRealtime()<end){
            boolean[] done={false};
            ui(()->{
                EditText field=passwordInput();
                if(field==null||!field.isEnabled()||previousError&&passwordError(field).isEmpty())return;
                if(previousError)check(passwordError(field).contains("密码不正确"),"unexpected first error: "+passwordError(field));
                checkCapture();
                check(field.getTransformationMethod() instanceof android.text.method.PasswordTransformationMethod,"masked password");
                check(!field.isSaveEnabled()&&field.length()==0,"no restored secret");
                field.setText(value);done[0]=true;
            });
            if(done[0]){
                tap("解锁");
                if(previousError){
                    boolean[] pending={true};
                    while(SystemClock.elapsedRealtime()<end&&pending[0]){
                        ui(()->{
                            EditText field=passwordInput();
                            if(field==null){pending[0]=false;return;}
                            check(field.length()==0,"submit did not consume password");
                            check(!field.isEnabled()||passwordError(field).isEmpty(),"unlock rejected after retry: "+passwordError(field));
                        });
                        if(pending[0])Thread.sleep(150);
                    }
                }
                return;
            }
            Thread.sleep(100);
        }
        throw new AssertionError("waiting for password dialog");
    }
    String rootPayload(String id)throws Exception{
        try(android.database.sqlite.SQLiteDatabase db=android.database.sqlite.SQLiteDatabase.openDatabase(
                host.getDatabasePath("sources.db").getPath(),null,android.database.sqlite.SQLiteDatabase.OPEN_READONLY);
            android.database.Cursor cur=db.rawQuery("SELECT data FROM payload WHERE source=? AND path=''",new String[]{id})){
            check(cur.moveToNext(),"saved source");
            return cur.getString(0);
        }
    }
    void protectedScript(String id,String expected)throws Exception{
        String stored=rootPayload(id),prefix="LUMA-PRIVATE:";
        check(stored.startsWith(prefix)&&!stored.contains("module.exports"),"no readable script in database");
        JSONObject data=new JSONObject(Library.crypt(stored.substring(prefix.length()),false));
        check(data.getString("script").equals(expected),"read encrypted script");
    }
    String protectedDemo(String body,String password)throws Exception{
        byte[] salt=new byte[16];new java.security.SecureRandom().nextBytes(salt);
        byte[] key=javax.crypto.SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            .generateSecret(new javax.crypto.spec.PBEKeySpec(password.toCharArray(),salt,600000,256)).getEncoded();
        return sealDemo(body,salt,key);
    }
    void inputMessage(String value,boolean paste)throws Exception{
        ui(()->m.online.sourceInput(null,paste));
        waitForIdleSync();
        ui(()->{
            for(View root:android.view.inspector.WindowInspector.getGlobalWindowViews()){
                View focus=root.findFocus();
                if(!(focus instanceof EditText))continue;
                EditText text=(EditText)focus;
                if(!String.valueOf(text.getHint()).contains(paste?"粘贴脚本":"坚果云"))continue;
                checkCapture();
                check(!text.isSaveEnabled()&&text.getMaxLines()>1,"multiline, no saved links");
                text.setText(value);
                return;
            }
            throw new AssertionError("waiting for share text box");
        });
        tap("获取预览");
    }
    void batchSources()throws Exception{
        host=getTargetContext();
        check(host.getPackageName().equals(Main.PHONE?"net.lumadsd.touch":"net.lumadsd.keys"),"isolated test package");
        SharedPreferences sources=host.getSharedPreferences("sources",0);
        sources.edit().clear().commit();host.deleteDatabase("sources.db");
        host.getSharedPreferences("library",0).edit().clear().putBoolean("autoCheck",false).commit();
        m=(Main)startActivitySync(new Intent(host,Main.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        until(()->m.resumed&&!m.loading,"launch");
        String a="https://www.jianguoyun.com/p/play-demo",b="https://1drv.ms/u/c/example/file";
        String c="https://example.org/c.js",mirror="https://example.org/mirror.js",bad="https://example.org/bad.json";
        String pass=java.util.UUID.randomUUID().toString(),pass2="独立 "+pass;
        String script="// @name Demo\nmodule.exports={platform:'Demo',search:async()=>({data:[],isEnd:true})}";
        String list="{\"name\":\"Album\",\"tracks\":[{\"title\":\"A\",\"url\":\"https://example.org/sample.mp3\"}]}";
        java.util.Map<String,String> responses=new java.util.HashMap<>();
        responses.put(a,protectedDemo(script,pass));responses.put(b,protectedDemo(list,pass));
        responses.put(c,protectedDemo(script.replace("Demo","Other"),pass2));
        responses.put(mirror,script);
        java.util.concurrent.atomic.AtomicInteger reads=new java.util.concurrent.atomic.AtomicInteger();
        ui(()->{
            m.online.close();
            m.online=new Online(m,url->{
                reads.incrementAndGet();
                if(!responses.containsKey(url))throw new IOException();
                return responses.get(url);
            });
        });
        String message="首个："+a+"，第二："+b+"\n第三："+c+"，"+"故障："+bad+"\n"+a+"?tracking=1 "+mirror;
        inputMessage(message,false);
        typePassword(pass,false);typePassword(pass2,false);
        check(reads.get()==5,"each unique link fetched once");
        check(sources.getAll().keySet().stream().noneMatch(Online::is),"nothing installed before batch approval");
        tap("导入并订阅");
        until(()->sources.getAll().keySet().stream().filter(Online::is).count()==3,"partial batch");
        for(String name:new String[]{"Demo","Album","Other"})check(sources.getAll().containsValue(name),"source "+name);
        String stored=sources.getAll().toString();
        check(!stored.contains(pass)&&!stored.contains(a)&&!stored.contains(b)&&!stored.contains(c),"batch privacy");
        for(String id:sources.getAll().keySet())if(Online.is(id)){
            check(sources.contains("unlock."+id)&&rootPayload(id).startsWith("LUMA-PRIVATE:"),"protected batch");
        }
        responses.put(bad,list.replace("Album","Retry"));
        tap("重试未完成项");tap("仅导入");
        until(()->sources.getAll().containsValue("Retry"),"retry failed only");
        tap("完成");
        check(reads.get()==6,"only failed item retried");
        check(sources.getAll().keySet().stream().filter(k->k.startsWith("feed.")).count()==3,"import-only not subscribed");
        inputMessage(a+"\n"+b,true);
        tap("完成");
        check(reads.get()==6,"already subscribed links not fetched twice");
        inputMessage(mirror+"\n"+bad,true);
        tap("取消");
        check(sources.getAll().keySet().stream().filter(Online::is).count()==4,"cancel kept old sources");
        log("Batch subscriptions OK: share messages, passwords, duplicate and failed links, retry, consent, cancellation");
    }
    void foregroundPlayer()throws Exception{
        // Dismiss management and any first-run source picker in the empty test profile.
        waitForIdleSync();Thread.sleep(500);
        for(int i=0;i<4;i++){
            boolean[] focused={false};
            ui(()->focused[0]=m.hasWindowFocus());
            if(focused[0])break;
            sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);waitForIdleSync();Thread.sleep(450);
        }
        until(()->m.hasWindowFocus(),"app foreground");
    }
    void noticeText(String text)throws Exception{
        for(int i=0;i<60;i++){
            android.view.accessibility.AccessibilityNodeInfo root=getUiAutomation().getRootInActiveWindow();
            if(root!=null&&host.getPackageName().equals(String.valueOf(root.getPackageName()))&&
                    !root.findAccessibilityNodeInfosByText(text).isEmpty())return;
            Thread.sleep(100);
        }
        throw new AssertionError("notice "+text);
    }
    void updateNotices()throws Exception{
        host=getTargetContext();
        check(host.getPackageName().equals(Main.PHONE?"net.lumadsd.touch":"net.lumadsd.keys"),"isolated test package");
        SharedPreferences sources=host.getSharedPreferences("sources",0);
        sources.edit().clear().commit();host.deleteDatabase("sources.db");
        SharedPreferences prefs=host.getSharedPreferences("library",0);
        prefs.edit().clear().putBoolean("autoCheck",false).putBoolean("testUpdates",false).commit();
        m=(Main)startActivitySync(new Intent(host,Main.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        until(()->m.resumed&&!m.loading,"launch");
        foregroundPlayer();
        String version="2.0.0",file=Updates.asset(version);
        JSONObject asset=new JSONObject().put("name",file).put("size",12345678)
            .put("digest","sha256:"+new String(new char[64]).replace('\0','d'))
            .put("browser_download_url",Updates.PAGE+"/download/v"+version+"/"+file);
        String release=new JSONObject().put("tag_name","v"+version).put("draft",false)
            .put("prerelease",false).put("assets",new JSONArray().put(asset)).toString();
        java.util.concurrent.atomic.AtomicInteger reads=new java.util.concurrent.atomic.AtomicInteger();
        String base="https://example.org/";
        java.util.concurrent.atomic.AtomicReference<String> v=new java.util.concurrent.atomic.AtomicReference<>("1.0.0");
        ui(()->{
            m.updates.pause();
            m.updates=new Updates(m,url->{reads.incrementAndGet();return release;});
            m.online.close();
            m.online=new Online(m,url->{
                String name=url.substring(base.length(),url.length()-3);
                return "// @name "+name+"\n// @version "+v.get()+"\nmodule.exports={platform:'"+name+"',search:async()=>({data:[],isEnd:true})}";
            });
        });
        String[] names={"Amber","Indigo","Violet"},ids=new String[3];
        for(int i=0;i<names.length;i++){
            String name=names[i];
            ui(()->m.online.importLink(null,base+name+".js"));tap("导入并订阅");
            until(()->sources.getAll().containsValue(name),"install "+name);
            ids[i]=sources.getAll().keySet().stream().filter(k->Online.is(k)&&name.equals(sources.getString(k,""))).findFirst().get();
            foregroundPlayer();
        }
        String a=ids[0],b=ids[1],c=ids[2];
        v.set("1.2.0");
        AlertDialog[] blocker=new AlertDialog[1];
        ui(()->{
            Song playing=new Song(a,"demo.flac");playing.title="fixture";
            m.queue.clear();m.queue.add(playing);m.index=0;
            m.song=new Engine(m,new Library("","","",m.local),playing);
            m.song.paused=false;
            blocker[0]=new LumaDialog(m).setTitle("已打开的菜单").setNegativeButton("收起",null).show();
        });
        until(()->!m.hasWindowFocus(),"menu focus");
        ui(()->{
            m.online.foreground(true);
            prefs.edit().putBoolean("autoCheck",true).apply();
            m.updates.check(false);
            sources.edit().putBoolean("off."+c,true).remove("checked."+a).remove("checked."+b).remove("checked."+c).apply();
            for(String id:ids)m.online.checkFeed(id,false);
            m.resumed=false;
        });
        until(()->reads.get()>0&&"1.2.0".equals(sources.getString("version."+b,"")),"silent install");
        check(!prefs.contains("lastCheck"),"app notice still due");
        ui(()->{m.resumed=true;m.updates.resume();});
        Thread.sleep(650);
        noticeText("已打开的菜单");
        check(!prefs.contains("lastCheck"),"modal not covered");
        tap("收起");
        noticeText("发现正式版 2.0.0");
        tap("稍后");
        check("1.0.0".equals(sources.getString("version."+a,""))&&"1.0.0".equals(sources.getString("version."+c,"")),"playing and disabled skipped");
        ui(()->{
            check(m.song!=null&&!m.song.cancelled&&!m.song.paused,"uninterrupted playback");
            m.song=null;
            m.online.checkFeed(a,false);
            m.updates.check(false);m.updates.prompt();
        });
        until(()->"1.2.0".equals(sources.getString("version."+a,"")),"applied after playback");
        Thread.sleep(600);
        ui(()->check(m.hasWindowFocus()&&reads.get()==1,"no feed dialog"));
        ui(()->{prefs.edit().remove("lastCheck").apply();m.updates.check(false);});
        until(()->reads.get()==2,"second check");
        ui(()->{prefs.edit().putBoolean("autoCheck",false).apply();m.updates.autoChanged(false);});
        Thread.sleep(650);
        ui(()->check(m.hasWindowFocus()&&!prefs.contains("lastCheck"),"disable cancels automatic notice"));
        ui(()->m.updates.check(true));noticeText("发现正式版 2.0.0");tap("稍后");
        log("Update notices OK: foreground, modal, playback, grouping, opt-out, stale binding, manual check");
    }
    void lockedSources()throws Exception{
        host=getTargetContext();
        check(host.getPackageName().equals(Main.PHONE?"net.lumadsd.touch":"net.lumadsd.keys"),"isolated test package");
        SharedPreferences sources=host.getSharedPreferences("sources",0);
        sources.edit().clear().commit();host.deleteDatabase("sources.db");
        host.getSharedPreferences("library",0).edit().clear().putBoolean("autoCheck",false).commit();
        m=(Main)startActivitySync(new Intent(host,Main.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        until(()->m.resumed&&!m.loading,"launch");
        String demo="// @name Demo\n// @version 1.0.0\n/*"+new String(new char[82*1024]).replace('\0','x')+
            "*/\nmodule.exports={platform:'Demo',search:async()=>({data:[],isEnd:true})}";
        String changed=demo.replace("1.0.0","1.1.0");
        String address="https://example.org/demo.js";
        String pass="模拟器 "+java.util.UUID.randomUUID().toString().substring(0,12);
        byte[] salt=new byte[16];new java.security.SecureRandom().nextBytes(salt);
        byte[] key=javax.crypto.SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            .generateSecret(new javax.crypto.spec.PBEKeySpec(pass.toCharArray(),salt,600000,256)).getEncoded();
        String first=sealDemo(demo,salt,key),next=sealDemo(changed,salt,key);
        java.util.concurrent.atomic.AtomicReference<String> body=new java.util.concurrent.atomic.AtomicReference<>(first);
        ui(()->{
            m.online.close();
            m.online=new Online(m,url->{check(address.equals(url),"stable URL");return body.get();});
            m.online.importLink(null,address);
        });
        typePassword("incorrect",false);
        typePassword(pass,true);
        check(sources.getAll().keySet().stream().noneMatch(Online::is),"no import without consent");
        tap("导入并订阅");
        until(()->sources.getAll().containsValue("Demo"),"first source");
        android.app.job.JobScheduler scheduler=host.getSystemService(android.app.job.JobScheduler.class);
        until(()->scheduler.getAllPendingJobs().stream().anyMatch(j->j.isPeriodic()&&j.isPersisted()&&
            j.getService().getClassName().equals(FeedJob.class.getName())&&j.getRequiredNetwork()!=null),"network job scheduled");
        String id=sources.getAll().keySet().stream().filter(Online::is).findFirst().get();
        String sealedKey=sources.getString("unlock."+id,"");
        String stored=sources.getAll().toString();
        check(!stored.contains(pass)&&!stored.contains(address)&&!stored.contains(java.util.Base64.getEncoder().encodeToString(key)),
            "no plaintext credentials");
        check(new SourceEnvelope(first).reopen(Library.crypt(sealedKey,false)).equals(demo),"wrapped key");
        protectedScript(id,demo);
        String rev=sources.getString("rev."+id,"");
        body.set(next);
        sources.edit().remove("checked."+id).commit();
        try(SourceStore background=new SourceStore(host)){
            background.update(id,false,url->body.get(),null);
        }
        until(()->!rev.equals(sources.getString("rev."+id,"")),"updated using key without activity");
        check("1.1.0".equals(sources.getString("version."+id,"")),"verified version");
        String now=sources.getString("rev."+id,"");
        body.set(changed.replace("1.1.0","1.2.0"));
        sources.edit().remove("checked."+id).commit();
        ui(()->m.online.checkFeed(id,true));
        until(()->sources.contains("checked."+id),"plaintext downgrade rejected");
        check(now.equals(sources.getString("rev."+id,""))&&!sources.getBoolean("pending."+id,false),"no downgrade");
        foregroundPlayer();
        body.set(next.substring(0,50)+(next.charAt(50)=='a'?"b":"a")+next.substring(51));
        sources.edit().remove("checked."+id).commit();
        ui(()->{m.online.foreground(true);m.online.checkFeed(id,false);});
        until(()->sources.getBoolean("locked."+id,false),"corrupt update requires action");
        ui(()->check(m.hasWindowFocus(),"no automatic password prompt"));
        check(now.equals(sources.getString("rev."+id,""))&&sealedKey.equals(sources.getString("unlock."+id,"")),"old source retained");
        protectedScript(id,changed);
        body.set(next);
        ui(()->m.online.checkFeed(id,true));
        until(()->!sources.contains("locked."+id),"valid file available again");
        ui(()->m.online.feedMenu(id));tap("取消订阅并保留音源");
        until(()->!sources.contains("feed."+id),"cancel");
        until(()->scheduler.getAllPendingJobs().stream().noneMatch(j->
            j.getService().getClassName().equals(FeedJob.class.getName())),"no job after last unsubscribe");
        check(!sources.contains("unlock."+id)&&sources.contains(id),"unsubscribe drops key but keeps source");
        protectedScript(id,changed);
        // A pre-existing plaintext subscription must be upgraded in place with no reinstallation.
        body.set(changed);
        ui(()->m.online.importLink(null,address));tap("导入并订阅");
        until(()->sources.getAll().keySet().stream().anyMatch(k->k.startsWith("feed.")),"plain subscription");
        String legacy=sources.getAll().keySet().stream().filter(k->k.startsWith("feed.")).findFirst().get().substring(5);
        check(!id.equals(legacy)&&rootPayload(legacy).contains("module.exports"),"legacy plaintext");
        String revision=sources.getString("rev."+legacy,"");
        foregroundPlayer();
        body.set(next);
        sources.edit().remove("checked."+legacy).commit();
        ui(()->m.online.checkFeed(legacy,false));
        until(()->sources.getBoolean("locked."+legacy,false),"automatic check requests manual unlock");
        check(!sources.contains("unlock."+legacy),"no key reuse across subscriptions");
        ui(()->m.online.checkFeed(legacy,true));typePassword(pass,false);
        until(()->sources.contains("unlock."+legacy)&&!sources.contains("locked."+legacy),"migration");
        check(revision.equals(sources.getString("rev."+legacy,"")),"same script not restarted");
        protectedScript(legacy,changed);
        sources.edit().remove("unlock."+legacy).putBoolean("locked."+legacy,true).commit();
        String requesting=changed.replace("1.1.0","1.2.0")+"\nfetch('https://new.example.org/a').catch(()=>{});";
        try(SourceStore background=new SourceStore(host)){
            background.new Binding(legacy).apply(requesting,sealedKey);
        }
        noticeText("new.example.org");
        check(sealedKey.equals(sources.getString("unlock."+legacy,""))&&!sources.contains("locked."+legacy),
            "new key retained while waiting for permission");
        protectedScript(legacy,changed);
        body.set(sealDemo(changed.replace("1.1.0","1.2.0"),salt,key));
        tap("允许此域名");
        until(()->"1.2.0".equals(sources.getString("version."+legacy,"")),"no second unlock after approval");
        log("Locked subscriptions OK: consent, authentication, protected storage, update, tamper, migration, unsubscribe");
    }
    void subscriptions()throws Exception{
        host=getTargetContext();
        check(host.getPackageName().equals("net.lumadsd.keys"),"isolated test package");
        SharedPreferences sources=host.getSharedPreferences("sources",0);
        sources.edit().clear().commit();
        host.getSharedPreferences("library",0).edit().clear().putBoolean("autoCheck",false).commit();
        host.deleteDatabase("sources.db");
        m=(Main)startActivitySync(new Intent(host,Main.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        until(()->m.resumed&&!m.loading,"launch");
        timingCache();aiTiming();
        String address="https://example.org/source.js?demo=1";
        String original="// @name Demo\n// @version 1.0.0\nmodule.exports={platform:'Demo',search:async()=>({data:[],isEnd:true})}";
        String revised=original.replace("1.0.0","1.1.0");
        java.util.concurrent.atomic.AtomicReference<String> body=new java.util.concurrent.atomic.AtomicReference<>(original);
        java.util.concurrent.atomic.AtomicInteger reads=new java.util.concurrent.atomic.AtomicInteger();
        ui(()->{
            m.online.close();
            m.online=new Online(m,url->{check(address.equals(url),"address");reads.incrementAndGet();return body.get();});
            m.online.importLink(null,address);
        });
        tap("导入并订阅");
        until(()->sources.getAll().containsValue("Demo"),"first source");
        String id=sources.getAll().keySet().stream().filter(Online::is).findFirst().get();
        String cipher=sources.getString("feed."+id,"");
        check(!cipher.contains("example.org")&&Library.crypt(cipher,false).equals(address),"encrypted address");
        check(!sources.getAll().toString().contains(address),"no plaintext");
        String rev=sources.getString("rev."+id,"");
        ui(()->m.online.importLink(id,address));tap("导入并订阅");
        until(()->!cipher.equals(sources.getString("feed."+id,"")),"same script binding");
        check(rev.equals(sources.getString("rev."+id,"")),"rebound without reinstall");
        foregroundPlayer();
        body.set(revised);
        sources.edit().putString(id,"Alias").putString("quality."+id,"high").remove("checked."+id)
            .putStringSet("hosts."+id,java.util.Collections.singleton("old.example.org")).commit();
        ui(()->m.online.foreground(true));
        until(()->!rev.equals(sources.getString("rev."+id,"")),"updated without consent dialog");
        check("1.1.0".equals(sources.getString("version."+id,""))&&!sources.getBoolean("pending."+id,false),"version");
        check("Alias".equals(sources.getString(id,""))&&"high".equals(sources.getString("quality."+id,"")),"alias and quality");
        check(sources.getStringSet("hosts."+id,null).contains("old.example.org"),"existing permission retained");
        String updated=sources.getString("rev."+id,"");
        body.set(original);sources.edit().remove("checked."+id).commit();
        ui(()->m.online.checkFeed(id,true));
        until(()->sources.contains("checked."+id),"rollback checked");
        check(!sources.getBoolean("pending."+id,false),"rollback ignored");
        body.set(revised+"\nthrow Error('invalid')");ui(()->m.online.checkFeed(id,true));
        Thread.sleep(1200);
        check(updated.equals(sources.getString("rev."+id,"")),"failed script retains last copy");
        String request="\nfetch('https://new.example.org/a').catch(()=>{});";
        body.set(revised.replace("1.1.0","1.2.0")+request);
        sources.edit().remove("checked."+id).commit();
        host.getSharedPreferences("library",0).edit().putBoolean("publicSourceAccess",true).commit();
        ui(()->m.online.checkFeed(id,false));
        noticeText("new.example.org");tap("拒绝");
        until(()->!sources.contains("request."+id),"dismissed");
        check(updated.equals(sources.getString("rev."+id,""))&&!sources.getStringSet("hosts."+id,null).contains("new.example.org"),"no grant on refusal");
        ui(()->m.online.checkFeed(id,true));noticeText("new.example.org");
        body.set(revised.replace("1.1.0","1.2.0"));
        tap("允许此域名");
        until(()->"1.2.0".equals(sources.getString("version."+id,"")),"resume after approval");
        check(sources.getStringSet("hosts."+id,null).containsAll(java.util.Arrays.asList("new.example.org","old.example.org")),"both grants retained");
        sources.edit().putBoolean("off."+id,true).commit();
        int n=reads.get();ui(()->m.online.checkFeed(id,true));Thread.sleep(200);
        check(n==reads.get(),"disabled source ignored");
        sources.edit().remove("off."+id).commit();
        ui(()->m.online.feedMenu(id));tap("取消订阅并保留音源");
        until(()->!sources.contains("feed."+id),"unsubscribe");
        ui(()->m.online.checkFeed(id,true));Thread.sleep(200);
        check(reads.get()==n&&sources.contains(id)&&!sources.contains("digest."+id),"unsubscribed");
        log("Subscriptions OK: consent, encrypted link, bind, automatic check, defer, update, rollback, failure, disable, unsubscribe");
    }

    TextView sourceTab(String label){
        LinearLayout tabs=(LinearLayout)m.sources.getChildAt(0);
        TextView match=null;
        for(int i=0;i<tabs.getChildCount();i++){
            View v=tabs.getChildAt(i);
            if(v instanceof TextView&&label.contentEquals(((TextView)v).getText())){
                check(match==null,"duplicate source tab "+label);match=(TextView)v;
            }
        }
        check(match!=null,"missing source tab "+label);
        return match;
    }
    void smbFolders()throws Exception{
        host=getTargetContext();
        check(host.getPackageName().equals(Main.PHONE?"net.lumadsd.touch":"net.lumadsd.keys"),"isolated test package");
        SharedPreferences prefs=host.getSharedPreferences("library",0);
        prefs.edit().clear().putBoolean("autoCheck",false).commit();
        host.getSharedPreferences("sources",0).edit().clear().commit();
        Catalog c=new Catalog(prefs);
        String ip="192.0.2.6",tab="SMB · "+ip;
        Catalog.Entry local=new Catalog.Entry("qa","本地音乐","local","","","","");
        Catalog.Entry root=new Catalog.Entry("root","浏览共享",ip,"guest","","","");
        Catalog.Entry album=new Catalog.Entry("album","无损专辑",ip+"/Music/Albums","reader","","","Disc/");
        Catalog.Entry other=new Catalog.Entry("other","其他设备","192.0.2.60/Music","","","","");
        Catalog.Entry pinned=new Catalog.Entry("live","演唱会",ip+":1445/Video/Live","archive","","","");
        c.save(null,root,false);c.save(null,album,false);c.save(null,local,true);c.save(null,other,false);
        c.addFolder(new Catalog.Entry("set","精选","","","","",""),pinned);
        check(c.smbFolders().size()==2&&c.smbFolders().get(ip).size()==3,"group by exact host only");
        check(new Catalog.Entry("test","","SMB://Music.EXAMPLE:445/Share","","","","").smbHost.equals("music.example")
            &&new Catalog.Entry("tree","","content://example/path","","","","").smbHost.isEmpty(),"normalize and exclude trees");
        String before=prefs.getString("catalog","");
        File test=new File(host.getFilesDir(),"SmbTest");
        File disc=new File(test,"Disc");disc.mkdirs();
        new File(disc,"Demo.flac").createNewFile();
        Library cached=new Library("local","","",test);
        Song queued=new Song(album.id,"Disc/Demo.flac");
        m=(Main)startActivitySync(new Intent(host,Main.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        until(()->m.hasWindowFocus()&&!m.loading,"launch");
        ui(()->{
            sourceTab("本地音乐");sourceTab("SMB · 其他设备");
            LinearLayout strip=(LinearLayout)m.sources.getChildAt(0);
            int smb=0;
            for(int i=0;i<strip.getChildCount();i++){
                View v=strip.getChildAt(i);
                if(v instanceof TextView&&((TextView)v).getText().toString().startsWith("SMB · "))smb++;
            }
            check(smb==2,"one tab per SMB host, including pins");
            // Reuse a queued library backed by an isolated directory. No NAS or playback required.
            m.queueId=album.id;m.queueLib=cached;m.queue.add(queued);
            sourceTab(tab).performClick();
        });
        until(()->m.servers.list.getChildCount()==3,"server folders");
        ui(()->{
            check(m.sources.list()==m.servers.list&&m.lib==null&&m.current==null&&!m.loading,"server is offline");
            check(sourceTab(tab).isSelected()&&!sourceTab("本地音乐").isSelected(),"one active tab");
            check(m.shelf.source(pinned.id).address.equals(pinned.address)&&m.shelf.source(pinned.id).login.equals("archive"),
                "independent address and credentials");
            check(before.equals(prefs.getString("catalog","")),"grouping must not migrate entries");
            check(((Catalog.Entry)m.servers.list.getItemAtPosition(1)).id.equals(album.id),"stable order");
        });
        if(!Main.PHONE){
            row(m.servers.list,1);
            key(KeyEvent.KEYCODE_DPAD_RIGHT);expect(m.sources,"source shortcut");
            key(KeyEvent.KEYCODE_DPAD_DOWN);expect(m.servers.list,"folder shortcut");
            sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER);
        }else tap("无损专辑");
        until(()->m.lib==cached&&!m.loading&&m.current!=null&&m.list.getChildCount()>0,"open child");
        ui(()->{
            check(m.catalog.active.id.equals(album.id)&&m.dir.isEmpty()&&m.entries.contains("Disc/"),"saved root");
            check(sourceTab(tab).isSelected(),"child keeps server selected");
            m.choose(m.entries.indexOf("Disc/"));
        });
        until(()->!m.loading&&m.dir.equals("Disc/")&&m.entries.contains("Demo.flac"),"physical subfolder");
        key(KeyEvent.KEYCODE_BACK);
        until(()->!m.loading&&!m.servers.open()&&m.dir.isEmpty(),"physical level first");
        key(KeyEvent.KEYCODE_BACK);
        until(()->m.servers.open()&&m.servers.list.getChildCount()==3,"return to server");
        if(!Main.PHONE){
            expect(m.servers.list,"folder list");
            ui(()->check(m.servers.list.getSelectedItemPosition()==1,"focused child"));
            key(KeyEvent.KEYCODE_BACK);expect(m.setting,"server menu shortcut");
            key(KeyEvent.KEYCODE_DPAD_DOWN);expect(m.servers.list,"return from menu");
        }
        if(Main.PHONE)tap("管理 无损专辑");
        else{
            ui(()->m.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN,KeyEvent.KEYCODE_DPAD_CENTER)));
            Thread.sleep(ViewConfiguration.getLongPressTimeout()+350);
            ui(()->m.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP,KeyEvent.KEYCODE_DPAD_CENTER)));
        }
        tap("返回");
        until(()->m.hasWindowFocus()&&m.servers.open(),"return from management");
        ui(()->{
            check(m.queue.size()==1&&m.queue.get(0)==queued&&m.queueLib==cached,"kept playing queue");
            m.connect();
        });
        // The management dialog keeps independent entries, even while the strip is grouped.
        tap("SMB  /  "+album.address);
        until(()->m.hasWindowFocus()&&m.lib==cached&&!m.loading&&!m.servers.open(),"individual source in manager");
        tap("根目录");
        until(()->m.servers.list.isShown()&&m.servers.list.getChildCount()==3,"return via root button");
        ui(()->{
            ListView list=m.servers.list;
            list.performItemClick(list.getChildAt(1),1,1);
            check(m.loading&&m.lib==cached,"loading child");
            m.up();
        });
        m.localBrowser.submit(()->{}).get(5,TimeUnit.SECONDS);
        ui(()->{
            check(m.servers.open()&&m.lib==null&&m.current==null&&!m.loading,"late result ignored");
            m.sources.results("在线结果");
        });
        key(KeyEvent.KEYCODE_BACK);
        until(()->m.servers.list.isShown()&&!m.sources.online(),"back from online");
        ui(()->m.finish());
        until(()->m.isDestroyed(),"close at server level");
        m=(Main)startActivitySync(new Intent(host,Main.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        until(()->m.hasWindowFocus()&&m.servers.open()&&m.servers.list.getChildCount()==3,"restore server");
        ui(()->{
            check(m.lib==null&&!m.loading&&!m.sources.online(),"restore without a connection");
            m.queueId=album.id;m.queueLib=cached;m.queue.clear();m.queue.add(queued);
            m.catalog.remove(m.catalog.entries.stream().filter(e->e.id.equals("live")).findFirst().get());
            m.sources.refresh();
            check(m.servers.list.getCount()==2,"regroup after removing shortcut");
            m.catalog.remove(m.catalog.entries.stream().filter(e->e.id.equals("root")).findFirst().get());
            m.sources.refresh();
            check(!m.servers.open()&&!m.servers.restore(),"collapse last row");
            sourceTab("SMB · 无损专辑").performClick();
        });
        until(()->m.lib==cached&&!m.loading&&m.current!=null,"single source shortcut");
        ui(()->check(!m.servers.hasParent()&&m.catalog.entries.size()==4&&m.queue.get(0)==queued,"independent records"));
        log("SMB folders OK: grouped tabs, separate manager, port, pin, saved roots, queue, Back, restore, collapse");
    }

    void chooseRow(String text)throws Exception{
        // LumaDialog resizes on show. Wait for the final hit target before injecting touch.
        waitForIdleSync();
        getUiAutomation().waitForIdle(320,5000);
        tap(text);
    }
    void checkLyricInput(Song song)throws Exception{
        ui(()->{
            m.song=new Engine(m,new Library("","","",m.local),song);
            m.song.paused=true;m.song.buffering=false;
            m.lyrics.settings();
        });
        chooseRow("手动搜索歌词");
        String title=song.title;
        boolean found=false;
        for(int i=0;i<30&&!found;i++){
            android.view.accessibility.AccessibilityNodeInfo root=getUiAutomation().getRootInActiveWindow();
            if(root!=null&&host.getPackageName().contentEquals(root.getPackageName())){
                for(android.view.accessibility.AccessibilityNodeInfo node:root.findAccessibilityNodeInfosByText(title)){
                    if(!node.isEditable()||!title.contentEquals(node.getText()))continue;
                    check(node.getTextSelectionStart()==title.length()&&node.getTextSelectionEnd()==title.length(),"cursor after song title");
                    Bundle b=new Bundle();
                    b.putCharSequence(android.view.accessibility.AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,title+" Singer");
                    check(node.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_SET_TEXT,b),"editable lyric query");
                    found=true;break;
                }
            }
            if(!found)Thread.sleep(150);
        }
        check(found,"prefilled lyric title");chooseRow("取消");
        until(()->m.hasWindowFocus(),"close lyric input");
        ui(()->m.song=null);
    }
    void details()throws Exception{
        host=getTargetContext();
        check(host.getPackageName().equals(Main.PHONE?"net.lumadsd.touch":"net.lumadsd.keys"),"isolated test package");
        SharedPreferences prefs=host.getSharedPreferences("library",0);
        prefs.edit().clear().putBoolean("autoCheck",false).commit();
        new Catalog(prefs).save(null,new Catalog.Entry("qa","本地测试","local","","","",""),true);
        String id="web-detail";
        host.getSharedPreferences("sources",0).edit().clear().putString(id,"示例歌单").putString("kind."+id,"歌单").commit();
        host.deleteDatabase("tracks.db");host.deleteDatabase("sources.db");
        Song local=new Song("qa","album/one.flac");local.artist="甲 / 乙";local.title="月下合唱";local.album="试音";
        Song other=new Song("qa","album/two.flac");other.artist="丙";other.title="第二首";other.album="试音";
        Song cue=new Song("qa","disc.flac");cue.cue=true;cue.from=30000;cue.to=98000;
        cue.title="星光 (Live)";cue.artist="乙";cue.album="现场";
        try(Index ix=new Index(host)){ix.put(local,1);ix.put(other,1);ix.put(cue,1);}
        m=(Main)startActivitySync(new Intent(host,Main.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        until(()->m.hasWindowFocus()&&m.resumed&&!m.loading,"launch detail test");
        checkLyricInput(local);checkLyricInput(cue);
        log("Manual lyrics OK: current title, cursor, edit and cancel, next CUE track");
        ui(()->{m.queue.clear();m.queue.add(local);m.index=0;m.shelf.menu();});
        p=m.shelf.page;
        until(()->!p.loading&&p.shown.size()==3,"indexed songs");
        ui(()->p.search.setText("月下"));
        until(()->p.shown.size()==1,"library filter");
        if(Main.PHONE)ui(()->p.options(0));
        else{
            row(p.list,0);
            sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT);
            waitForIdleSync();
            ui(()->check(m.hasWindowFocus()&&p.list.hasFocus()&&p.list.getSelectedView().findViewWithTag(TvNavigation.MORE).getBackground()!=null,"right must only select dots"));
            sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER);
        }
        chooseRow("查看专辑");
        until(()->p.shown.size()==2&&p.shown.stream().allMatch(s->s.album.equals("试音")),"album view");
        key(KeyEvent.KEYCODE_BACK);
        until(()->p.shown.size()==1&&p.state.query.equals("月下"),"restore library search");
        ui(()->p.options(0));chooseRow("查看歌手");chooseRow("乙");
        until(()->p.shown.size()==2&&p.shown.stream().anyMatch(s->s.cue),"selected singer");
        key(KeyEvent.KEYCODE_BACK);
        ui(()->m.shelf.queuePage());
        until(()->p.inQueue()&&!p.loading&&p.shown.size()==1,"queue");
        ui(()->p.options(0));chooseRow("查看专辑");
        until(()->!p.inQueue()&&p.shown.size()==2,"album from queue");
        key(KeyEvent.KEYCODE_BACK);until(()->p.inQueue()&&p.shown.size()==1,"back to queue");
        ui(()->m.shelf.dismissMenu());
        JSONObject data=SourceFormat.parse("[{url:'https://example.org/a.flac',title:'合唱曲',artist:'甲 / 乙',album:'合辑'},"+
            "{url:'https://example.org/b.flac',title:'单曲',artist:'甲',album:'合辑'},"+
            "{url:'https://example.org/c.flac',title:'独唱',artist:'乙',album:'其他'}]");
        java.lang.reflect.Method save=Online.class.getDeclaredMethod("save",String.class,String.class,JSONObject.class);
        save.setAccessible(true);save.invoke(m.online,id,"",data);
        ui(()->m.sources.open(id));
        until(()->m.sources.actions.getCount()==3,"online list");
        chooseRow("合唱曲 的歌曲选项");chooseRow("查看专辑");
        until(()->m.sources.nested()&&m.sources.actions.getCount()==2&&m.sources.actions.getItemAtPosition(1).toString().startsWith("单曲"),"online album");
        chooseRow("合唱曲 的歌曲选项");chooseRow("查看歌手");chooseRow("乙");
        until(()->m.sources.actions.getCount()==2&&m.sources.actions.getItemAtPosition(1).toString().startsWith("独唱"),"online singer");
        key(KeyEvent.KEYCODE_BACK);until(()->m.sources.actions.getCount()==2,"back to album");
        key(KeyEvent.KEYCODE_BACK);until(()->!m.sources.nested()&&m.sources.actions.getCount()==3,"back to online");
        ui(()->check(m.queue.size()==1&&m.queue.get(0)==local&&m.index==0&&m.song==null,"queue unchanged"));
        android.database.sqlite.SQLiteDatabase db=host.openOrCreateDatabase("sources.db",0,null);
        try{check(android.database.DatabaseUtils.longForQuery(db,"SELECT count(*) FROM payload WHERE path!=''",null)==0,"browsing did not save tracks");}
        finally{db.close();}
        log("Detail navigation OK: indexed, queue, playlists, duet, two levels, no playback or writes");
        JSONObject saved=data.getJSONArray("tracks").getJSONObject(0);
        Song online=new Song(id,SourceFormat.path(saved));
        online.title=saved.getString("title");online.artist=saved.getString("artist");online.album=saved.getString("album");
        save.invoke(m.online,id,online.path,saved);
        ui(()->{m.sources.files();m.queue.set(0,online);m.shelf.queuePage();});
        until(()->p.inQueue()&&!p.loading&&p.shown.size()==1,"saved web queue");
        ui(()->p.options(0));chooseRow("查看专辑");
        until(()->!m.shelf.browsing()&&m.sources.actions.getCount()==2,"album from saved row");
        key(KeyEvent.KEYCODE_BACK);
        until(()->m.shelf.browsing()&&p.inQueue()&&p.shown.get(0)==online&&!m.sources.online(),"back to web queue");
        ui(()->{m.shelf.dismissMenu();m.expand(true);m.shelf.current();});
        chooseRow("查看歌手");chooseRow("乙");
        until(()->m.libraryPanel.isShown()&&m.sources.actions.getCount()==2,"singer from player");
        key(KeyEvent.KEYCODE_BACK);
        until(()->!m.libraryPanel.isShown()&&m.queue.get(0)==online&&!m.sources.online(),"back to player");
        log("Saved web queue and player restored");
    }

    void listening()throws Exception{
        host=getTargetContext();
        check(host.getPackageName().equals(Main.PHONE?"net.lumadsd.touch":"net.lumadsd.keys"),"isolated test package");
        SharedPreferences prefs=host.getSharedPreferences("library",0);
        prefs.edit().clear().putBoolean("autoCheck",false).putBoolean("online",false).commit();
        new Catalog(prefs).save(null,new Catalog.Entry("qa","本地测试","local","","","",""),true);
        host.deleteDatabase("tracks.db");
        m=(Main)startActivitySync(new Intent(host,Main.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        until(()->m.resumed&&!m.loading,"launch");foregroundPlayer();
        java.util.ArrayList<Song> tracks=new java.util.ArrayList<>();
        for(int i=0;i<5;i++){
            String name="silent"+i+".flac";
            try(InputStream in=host.getAssets().open("listen.flac")){
                java.nio.file.Files.copy(in,new File(m.local,name).toPath(),java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
            tracks.add(new Song("qa",name));
        }
        Index db=m.shelf.db;
        ui(()->m.play(tracks,0));
        until(()->m.song!=null&&m.song.position()>3300,"first track");
        ui(()->m.step(1));
        until(()->m.index==1&&m.song!=null&&m.song.position()>1000,"next track");
        check(Integer.valueOf(-1).equals(db.feedback().get(tracks.get(0).key())),"early manual skip");
        ui(()->m.song.seek(4500));
        until(()->!m.song.seeking&&m.song.position()>=4900,"seek after play");
        ui(()->m.step(1));
        until(()->m.index==2&&m.song!=null&&m.song.position()>3200,"third track");
        ui(()->{m.pause(true);m.step(1);});
        until(()->m.index==3&&m.song!=null&&m.song.position()>700,"fourth track");
        check(db.feedback().size()==1,"seek and pause must not be skips");
        log("PASS explicit next, seek and pause");
        long end=SystemClock.elapsedRealtime()+42000;
        while(m.index==3&&SystemClock.elapsedRealtime()<end)Thread.sleep(150);
        until(()->m.index==4&&m.song!=null&&m.song.position()>3300,"natural handoff");
        check(Integer.valueOf(1).equals(db.feedback().get(tracks.get(3).key())),"natural completion");
        ui(()->{prefs.edit().putBoolean("personalMix",false).apply();m.step(1);});
        until(()->m.index==0&&m.song!=null&&m.song.position()>500,"opt out");
        ui(()->m.pause(true));
        check(db.feedback().size()==2,"opt out retained no additional feedback");
        log("PASS normal completion and opt-out");
    }
    void discovery()throws Exception{
        host=getTargetContext();
        check(host.getPackageName().equals(Main.PHONE?"net.lumadsd.touch":"net.lumadsd.keys"),"isolated test package");
        SharedPreferences prefs=host.getSharedPreferences("library",0);
        prefs.edit().clear().putBoolean("autoCheck",false).commit();
        Catalog catalog=new Catalog(prefs);
        catalog.save(null,new Catalog.Entry("qa","本地音乐","local","","","",""),true);
        catalog.save(null,new Catalog.Entry("share","音乐收藏","music.example.org/shared","","","",""),false);
        host.getSharedPreferences("sources",0).edit().clear().putString("web-demo","在线音乐")
            .putString("web-off","已停用").putBoolean("off.web-off",true).commit();
        host.deleteDatabase("tracks.db");host.deleteDatabase("sources.db");
        File dir=new File(host.getExternalFilesDir(null),"Music");dir.mkdirs();
        String[] genres={"Rock","摇滚","Classical","Jazz","Pop","Cantopop","J-Pop","民谣","轻音乐","原声带","动漫","钢琴","KTV","Electronic","New Age",""};
        String[] titles={"远方来信","星河","雨后","晚风吹过","在水边","北方的海","夜航","初夏","街灯","不眠的城","半岛","海岸线","回家路上","远山","漫步云端","岛屿"};
        String[] artists={"飞鸟乐队","时光列车","岛屿回声","夏田","林夕雨","青川","雾岛","西岸","长风","纸飞机","空山乐团"};
        int count=Main.PHONE?320:COUNT;
        try(Index ix=new Index(host)){
            ix.db().beginTransaction();
            try{
                for(int i=0;i<count;i++){
                    String lib=i%5==1?"share":i%5==2?"web-demo":"qa";
                    Song s=new Song(lib,"Music/"+i+(i%13==0?".dsf":i%11==0?".tak":".flac"));
                    s.genre=genres[i%genres.length];s.artist=artists[i%artists.length];
                    s.title=titles[i%titles.length]+(i<176?"":" "+(i/176+1));
                    s.album="专辑 "+(i%29+1);
                    if(i==25)s.artist="飛鳥樂隊 & 島嶼回聲";
                    s.channels=i%19==0?6:2;s.sampleRate=i%7==0?96000:44100;s.bitDepth=i%7==0?24:16;
                    ix.put(s,1);
                    if(i==1||i==11)ix.link(Index.FAV,s);
                    if(i==9)ix.link(Index.REC,s);
                }
                ix.artist(artists[0],artists[0],true);
                ix.put(new Song("web-off","hidden.flac"),1);
                ix.db().setTransactionSuccessful();
            }finally{ix.db().endTransaction();}
            Song liked=ix.list(Index.FAV).get(0);
            ix.feedback(liked.key(),true);ix.feedback(liked.key(),true);
            check(ix.feedback().get(liked.key())==2,"completion");
            ix.feedback(liked.key(),false);check(ix.feedback().get(liked.key())==-1,"skip");
            ix.clearFeedback();check(ix.feedback().isEmpty()&&ix.recent().length==1&&ix.favoriteKeys().size()==2,"clear without data loss");
        }
        m=(Main)startActivitySync(new Intent(host,Main.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        until(()->m.resumed&&!m.loading,"launch");foregroundPlayer();
        try(InputStream in=host.getAssets().open("surround.flac");FileOutputStream out=new FileOutputStream(new File(dir,"probe.flac"))){
            byte[] buf=new byte[4096];int n;while((n=in.read(buf))>0)out.write(buf,0,n);
        }
        Song probe=new Song("qa","probe.flac");
        check(Engine.probe(m,m.lib,probe),"probe");
        check(probe.channels==6&&probe.sampleRate==96000&&probe.bitDepth==24,"source "+probe.channels+"/"+probe.sampleRate+"/"+probe.bitDepth);
        log("PASS header 6ch 96/24 and feedback SQLite");
        long started=SystemClock.elapsedRealtime();
        if(Main.PHONE)tap("发现");
        else ui(()->{m.discoverButton.requestFocusFromTouch();m.discoverButton.performClick();});
        p=m.shelf.page;DiscoverPage d=p.discovery;
        until(()->p.discovering()&&d.model!=null&&d.posters.size()==12&&d.posters.get(0).getWidth()>0,"tiles");
        log("PASS grid "+count+" tracks "+(SystemClock.elapsedRealtime()-started)+" ms");
        check(d.model.size(0)==count&&d.model.size(2)==count/5&&d.model.size(3)==count/5,"scope/hidden");
        if(!Main.PHONE)expect(d.posters.get(0),"first tile");
        screenshot("discover");
        int back=KeyEvent.KEYCODE_BACK,down=KeyEvent.KEYCODE_DPAD_DOWN,ok=KeyEvent.KEYCODE_DPAD_CENTER;
        if(Main.PHONE)tap("猜你喜欢，为你挑选");
        else{
            key(KeyEvent.KEYCODE_DPAD_RIGHT);expect(d.posters.get(1),"next tile");
            key(KeyEvent.KEYCODE_DPAD_LEFT);key(KeyEvent.KEYCODE_DPAD_LEFT);expect(m.play,"play controls");
            key(back);expect(d.posters.get(0),"player to grid");key(ok);
        }
        until(()->p.state.mix!=null&&p.shown.size()==30&&p.list.getChildCount()>0,"first mix");
        screenshot("recommendations");
        java.util.List<Song> before=new java.util.ArrayList<>(p.shown);
        if(Main.PHONE)tap("换一批");else ui(()->p.sort.performClick());
        until(()->p.shown.size()==30&&java.util.Collections.disjoint(before,p.shown),"batch rotation");
        check(p.state.mix.reason.size()==30&&m.queue.isEmpty(),"reasons and no autoplay");
        check(Artists.credits("飛鳥樂隊 & 島嶼回聲").containsKey("飞鸟乐队")&&Artists.credits("AC/DC").size()==1,"artist keys");
        Song picked=p.shown.get(0);
        if(Artists.credits(picked.artist).size()>1)picked=p.shown.get(1);
        Song single=picked;
        ui(()->p.options(p.shown.indexOf(single)));chooseRow("排除歌手");
        until(()->!p.excluded.isEmpty()&&!p.shown.contains(single),"exclude inside live mix");
        ui(()->p.sort.performClick());
        until(()->p.shown.size()==30&&!p.shown.contains(single)&&d.model!=null,"reroll after exclusion");
        for(Song s:p.shown)check(!s.artist.equals(single.artist),"excluded in reroll");
        ui(()->m.shelf.pickExclusion(Artists.credits(single.artist)));
        check(p.excluded.isEmpty(),"restore from menu");
        key(back);until(()->p.discovering()&&d.posters.get(0).isShown(),"mix to discovery");
        if(Main.PHONE)tap("流派");
        else{
            expect(d.posters.get(0),"remember tile");key(back);expect(d.tabs[0],"to tabs");
            for(int i=0;i<3;i++)key(KeyEvent.KEYCODE_DPAD_RIGHT);
            expect(d.tabs[3],"genres");key(ok);
        }
        until(()->d.section==Discovery.GENRES&&d.posters.size()>=8,"genre tab");screenshot("genres");
        DiscoverPage.Poster rock=d.posters.get(1);
        check(rock.tile==Discovery.Tile.ROCK,"merged rock");
        if(Main.PHONE)tap(rock.getContentDescription().toString());
        else {key(KeyEvent.KEYCODE_DPAD_RIGHT);expect(rock,"rock");key(ok);}
        until(()->p.state.tile==Discovery.Tile.ROCK&&p.shown.size()==count/8,"bilingual genres");
        Song original=p.shown.get(0);
        String oldGenre=original.genre;
        java.util.List<Song> one=java.util.Collections.singletonList(original);
        m.shelf.db.chooseGenre(one,"JAZZ");m.shelf.db.put(original,2);
        check("JAZZ".equals(m.shelf.db.genreChoices().get(original.key()))&&
            oldGenre.equals(m.shelf.db.query("WHERE m.k=?",original.key()).get(0).genre),"choice survives rescan, original preserved");
        m.shelf.db.chooseGenre(one,"");
        ui(()->p.search.setText("远方来信"));
        until(()->p.shown.size()==count/16,"search in genre");
        key(back);key(back);
        until(()->p.discovering()&&d.selected==1,"back to rock");
        if(!Main.PHONE)expect(d.posters.get(1),"back to selected genre");
        ui(()->d.change(Discovery.GENRES,Discovery.SMB));
        until(()->d.scope==2&&d.model!=null&&d.posters.size()>=8,"SMB");
        ui(()->d.posters.get(1).performClick());
        until(()->p.state.tile==Discovery.Tile.ROCK&&!p.shown.isEmpty(),"SMB rock");
        for(Song s:p.shown)check(s.id.equals("share"),"scope leakage");
        Song edit=p.shown.get(0);
        ui(()->p.options(0));chooseRow("调整流派");chooseRow("仅这首");chooseRow("爵士");
        until(()->d.model!=null&&!p.shown.contains(edit)&&d.model.group(2,Discovery.Tile.JAZZ).contains(edit),"classify one track");
        check("JAZZ".equals(m.shelf.db.genreChoices().get(edit.key())),"manual genre persisted");
        m.shelf.db.chooseGenre(java.util.Collections.singletonList(edit),"");
        key(back);ui(()->d.change(5,Discovery.ALL));
        until(()->d.posters.size()>=5,"audio formats");
        ui(()->d.open(Discovery.Tile.SURROUND,false));
        until(()->!p.shown.isEmpty(),"surround");
        for(Song s:p.shown)check(s.channels==6,"upmix leakage");
        key(back);
        ui(()->d.change(0,0));
        tap("偏好");chooseRow("排除歌手 · 0 位");
        until(()->p.state.exclusions&&p.rows.size()>5,"exclusion manager");
        ui(()->p.search.setText("fn"));
        until(()->p.rows.size()==1&&p.rows.get(0).label.equals(artists[0]),"artist initials");
        ui(()->p.options(0));until(()->p.excluded.containsKey(artists[0]),"exclude artist");
        key(back);
        screenshot("excluded");
        key(back);
        until(()->p.discovering()&&d.model!=null&&d.model.excludedCount[0]>0,"reindex after exclusion");
        int total=0;
        for(int i=1;i<=3;i++){
            check(d.model.excludedCount[i]>0,"blocked across sources");
            total+=d.model.excludedCount[i];
            for(Song s:d.model.group(i,Discovery.Tile.RANDOM))check(!s.artist.equals(artists[0])&&!s.artist.contains("飛鳥"),"duet filtered");
        }
        check(d.model.size(0)+total==count&&m.shelf.db.artists().containsKey(artists[0])&&m.shelf.db.favoriteKeys().size()==2,"no destructive edits");
        try(Index persisted=new Index(host)){check(persisted.excludedArtists().containsKey(artists[0]),"persist excluded");}
        tap("偏好");chooseRow("排除歌手 · 1 位");until(()->p.state.exclusions&&p.rows.size()==1,"excluded only");
        ui(()->p.options(0));key(back);until(()->p.discovering()&&d.model!=null&&d.model.size(0)==count,"restore excluded");
        log("PASS excluded artists, multi-credit, initials, independent favorites and live refresh");
        if(!Main.PHONE){
            ui(()->d.posters.get(0).requestFocusFromTouch());
            key(back);key(back);expect(m.discoverButton,"grid shortcut");
            key(down);until(()->d.cards.hasFocus(),"shortcut restore");
        }
        ui(()->m.shelf.menu());until(()->!p.loading&&p.state.type==CollectionPage.SONGS&&p.shown.size()==count+1,"library restored");
        log("PASS discovery navigation, personalized mixes, grouping, filters and original library");
    }
    @Override public void onStart(){
        try{
            if(discoverTest){discovery();log("PASS");return;}
            if(listenTest){listening();log("PASS");return;}
            if(detailTest){catalog();details();log("PASS");return;}
            if(singTest){songTiming();log("PASS");return;}
            if(smbTest){smbFolders();log("PASS");return;}
            if(qualityTest){standardQuality();log("PASS");return;}
            if(routeTest){routes();log("PASS");return;}
            if(batchTest){batchSources();log("PASS");return;}
            if(noticeTest){updateNotices();log("PASS");return;}
            if(lockedTest){lockedSources();log("PASS");return;}
            if(feedTest){subscriptions();log("PASS");return;}
            if(focusTest){audioFocus();log("PASS");return;}
            if(mixTest){mixPanel();log("PASS");return;}
            if(Main.PHONE){touch();log("PASS");return;}
            servers();catalog();plugins();lyricResults();seed();launch();playbackProfiles();lyricScroll();test();log("PASS");
        }catch(Throwable e){
            while(e.getCause()!=null){log("caused "+e);e=e.getCause();}log("FAIL "+e);
            for(StackTraceElement line:e.getStackTrace())if(line.getClassName().startsWith("net.lumadsd."))log(line.toString());
        }finally{
            try{ui(()->{if(presenter!=null)presenter.dismiss();if(display!=null)display.release();if(images!=null)images.close();});}catch(Exception ignored){}
            finish(Activity.RESULT_OK,new Bundle());
        }
    }
}
