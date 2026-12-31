package net.lumadsd.tv;

import android.app.*;
import android.content.*;
import android.content.res.*;
import android.graphics.*;
import android.graphics.drawable.*;
import android.media.*;
import android.os.*;
import android.text.*;
import android.view.*;
import android.widget.*;
import java.util.*;
import java.util.concurrent.*;
import java.io.*;

public class Main extends Activity {
    static final AudioAttributes ATTR=new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build();
    static final int PAPER=0xfff8f6ee,MUTED=0xffacb9c3,PEACH=0xffffb589,INK=0xff111a23,MINT=0xff94d7c6;
    static final boolean PHONE=Variant.PHONE;
    boolean resumed,lowRam,television;
    private boolean stopped;
    int playbackEpoch;
    Updates updates;
    SettingsPage settingsPage;
    TvNavigation tv;
    LinearLayout libraryPanel,filesPanel,playerPanel,mini,background;
    ImageView miniCover;
    TextView lyricMode;
    boolean immersive;
    TextView miniTitle,miniPlay,miniDetail;
    TextView discoverButton;
    TextView standardButton;
    private LinearLayout progress;
    private WebAudio.NoLossless standardOption;
    float scale;
    SharedPreferences prefs;
    Library lib,queueLib;
    Catalog catalog;
    LibraryMenu libraries;
    SourceStrip sources;
    SmbFolders servers;
    Online online;
    String queueId;
    int route;
    long resumeMs,lastSaved;
    Shelf shelf;
    Lyrics lyrics;
    final Karaoke karaoke=new Karaoke(this);
    Engine warm;
    final ExecutorService extras=Executors.newFixedThreadPool(2);
    String dir="",playingDir="",playingFile="";
    File local;
    int epoch,index,repeat;
    long lastBack;
    ArrayList<String> entries=new ArrayList<>();
    final ArrayList<Song> queue=new ArrayList<>();
    final ExecutorService browser=Executors.newFixedThreadPool(2),player=Executors.newFixedThreadPool(2);
    final ExecutorService localBrowser=Executors.newSingleThreadExecutor();
    final Handler timer=new Handler(Looper.getMainLooper());
    final Route.HdmiSlot hdmiSlot=new Route.HdmiSlot();
    Library.Folder current;
    volatile Engine song;
    ListView list;
    TextView title,folder,amount,source,format,play,setting,mode,status,clock,hint,stamp;
    Sleeve sleeve;
    SeekBar bar;
    AudioManager audio;
    AudioFocusRequest focus;
    boolean loading;
    int px(int d){return Math.round(d*scale);}
    LinearLayout line(boolean vertical){
        LinearLayout l=new LinearLayout(this);l.setOrientation(vertical?1:0);l.setGravity(Gravity.CENTER_VERTICAL);return l;
    }
    void add(LinearLayout l,View v,int w,int h,float weight){
        l.addView(v,new LinearLayout.LayoutParams(w<0?w:px(w),h<0?h:px(h),weight));
    }
    void gap(LinearLayout l,int n){add(l,new Space(this),n,n,0);}
    TextView text(String s,int size,int color){
        TextView t=new TextView(this);t.setText(s);t.setTextColor(color);t.setGravity(Gravity.CENTER_VERTICAL);
        t.setTextSize(0,size*scale);t.setSingleLine();t.setEllipsize(TextUtils.TruncateAt.END);return t;
    }
    GradientDrawable bg(int fill,int outline){
        GradientDrawable g=new GradientDrawable();g.setColor(fill);g.setCornerRadius(px(8));if(outline!=0)g.setStroke(px(2),outline);return g;
    }
    TextView button(String s,Runnable action){
        TextView b=text(s,14,PAPER);b.setGravity(Gravity.CENTER);b.setFocusable(true);b.setClickable(true);
        b.setBackground(bg(0xff243441,0));b.setOnClickListener(v->action.run());
        b.setOnFocusChangeListener((v,f)->{b.setBackground(bg(f?PEACH:0xff243441,0));b.setTextColor(f?INK:PAPER);});return b;
    }
    protected void onCreate(Bundle b){
        super.onCreate(b);
        lowRam=getSystemService(ActivityManager.class).isLowRamDevice()||Runtime.getRuntime().maxMemory()<=96L*ReadAhead.MIB;
        television=Route.television(this,PHONE);
        updates=new Updates(this);
        scale=PHONE?Math.min(getResources().getDisplayMetrics().widthPixels/382f,getResources().getDisplayMetrics().heightPixels/615f):Math.min(getResources().getDisplayMetrics().widthPixels/960f,getResources().getDisplayMetrics().heightPixels/540f);
        prefs=getSharedPreferences("library",MODE_PRIVATE);local=new File(getExternalFilesDir(null),"Music");
        hdmiSlot.surround=prefs.getInt("stereoSurround",Route.DEFAULT_MIX);
        route=Route.preferredRoute(this);shelf=new Shelf(this);lyrics=new Lyrics(this);online=new Online(this);
        audio=getSystemService(AudioManager.class);
        focus=new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN).setAudioAttributes(ATTR)
            .setOnAudioFocusChangeListener(this::focusChanged).build();
        if(!PHONE)getWindow().getDecorView().setSystemUiVisibility(5894);
        LinearLayout root=background=line(true);if(PHONE){
            root.setOnApplyWindowInsetsListener((v,insets)->{
                v.setPadding(px(18),insets.getSystemWindowInsetTop()+px(10),px(18),insets.getSystemWindowInsetBottom()+px(10));
                return insets;
            });
        }else root.setPadding(px(36),px(19),px(36),px(18));
        root.setBackground(new GradientDrawable(GradientDrawable.Orientation.TL_BR,new int[]{0xff223540,0xff121e29,0xff0d151e}));
        LinearLayout header=line(false);add(root,header,-1,40,0);
        ImageView mark=new ImageView(this);mark.setImageDrawable(getApplicationInfo().loadIcon(getPackageManager()));
        add(header,mark,PHONE?32:38,PHONE?32:38,0);gap(header,PHONE?5:8);
        TextView brand=text(PHONE?"LUMA":"L U M A",PHONE?16:20,PAPER);brand.setTypeface(Typeface.DEFAULT_BOLD);add(header,brand,PHONE?54:94,-1,0);
        stamp=text("音乐库",14,MUTED);if(!PHONE)add(header,stamp,0,-1,1);else add(header,new Space(this),0,1,1);
        int gap=PHONE?5:7;
        discoverButton=button("发现",shelf::discover);
        discoverButton.setOnFocusChangeListener((v,f)->styleDiscovery());
        add(header,discoverButton,PHONE?43:68,PHONE?40:34,0);gap(header,gap);
        TextView libraryButton=button("曲库",shelf::menu);
        add(header,libraryButton,PHONE?43:68,PHONE?40:34,0);gap(header,gap);
        setting=button("音乐源",this::connect);add(header,setting,PHONE?59:82,PHONE?40:34,0);gap(header,gap);
        TextView queueButton=button(PHONE?"队列":"播放队列",this::showQueue);
        add(header,queueButton,PHONE?43:92,PHONE?40:34,0);gap(header,gap);
        add(header,button("设置",()->settings(false)),PHONE?43:68,PHONE?40:34,0);
        gap(root,16);
        LinearLayout body=line(PHONE);add(root,body,-1,0,1);
        LinearLayout left=playerPanel=line(true);
        if(PHONE){
            left.setGravity(Gravity.CENTER_HORIZONTAL);
            add(body,left,-1,0,1);left.setVisibility(View.GONE);
            LinearLayout back=line(false);add(left,back,-1,42,0);
            add(back,button("‹ 曲目列表",()->expand(false)),86,41,0);
            add(back,new Space(this),0,1,1);
            add(back,karaoke.button(),64,40,0);gap(back,6);
            lyricMode=button("全屏歌词",()->{
                if(lyrics.lrc.lines.isEmpty()){lyrics.settings();return;}
                immersive=!immersive;lyricSpace(true);
            });
            add(back,lyricMode,78,40,0);gap(back,6);
            add(back,button("歌曲选项",shelf::current),78,40,0);
            gap(left,6);
        }else{
            left.setGravity(Gravity.TOP);add(body,left,338,-1,0);gap(body,40);
        }
        sleeve=new Sleeve(this);add(left,sleeve,PHONE?258:320,PHONE?169:183,0);gap(left,PHONE?5:8);
        sleeve.setOnClickListener(v->{if(PHONE)lyricSpace(lyrics.panel.getVisibility()!=View.VISIBLE);else expand(true);});
        status=text("等待选曲",13,MINT);add(left,status,-1,21,0);
        title=text("选择一首音乐",21,PAPER);title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setEllipsize(TextUtils.TruncateAt.MARQUEE);title.setSelected(true);title.setMarqueeRepeatLimit(-1);
        add(left,title,-1,35,0);
        source=text("支持 DSF、DFF、TAK 和无损 PCM",13,MUTED);add(left,source,-1,21,0);
        format=text("原始声道  ·  自动选择输出采样率",13,MUTED);add(left,format,-1,21,0);
        standardButton=button("仅这首用普通音质",this::playStandard);
        standardButton.setVisibility(View.GONE);
        standardButton.setOnFocusChangeListener((v,f)->styleStandard(f));
        styleStandard(false);
        add(left,standardButton,-1,PHONE?46:32,0);
        if(PHONE){
            ((LinearLayout.LayoutParams)standardButton.getLayoutParams()).setMargins(0,px(5),0,px(8));
            add(left,lyrics.panel,-1,0,1);
        }
        format.setOnClickListener(v->Route.menu(this));title.setOnClickListener(v->shelf.current());
        gap(left,6);
        progress=line(false);add(left,progress,-1,31,0);
        bar=new SeekBar(this);bar.setMax(1000);bar.setProgressTintList(ColorStateList.valueOf(PEACH));
        bar.setSecondaryProgressTintList(ColorStateList.valueOf(MINT));
        bar.setThumbTintList(ColorStateList.valueOf(PEACH));bar.setKeyProgressIncrement(30);
        bar.setPadding(px(9),0,px(9),0);
        bar.setOnFocusChangeListener((v,f)->bar.setBackground(bg(f?0xff344355:0,f&&!PHONE?PEACH:0)));
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            public void onStartTrackingTouch(SeekBar s){}
            public void onStopTrackingTouch(SeekBar s){}
            public void onProgressChanged(SeekBar s,int p,boolean user){if(user&&song!=null)song.seek(song.duration*p/1000);}
        });
        add(progress,bar,0,-1,1);gap(progress,8);clock=text("00:00 / 00:00",12,MUTED);clock.setGravity(Gravity.END|Gravity.CENTER_VERTICAL);add(progress,clock,112,-1,0);
        gap(left,9);
        LinearLayout controls=line(false);add(left,controls,-1,PHONE?50:39,0);
        add(controls,button("上一首",()->step(-1)),72,-1,0);gap(controls,7);
        play=button("播放",this::toggle);add(controls,play,82,-1,0);gap(controls,7);
        add(controls,button("下一首",()->step(1)),72,-1,0);gap(controls,7);
        mode=button("顺序",()->{repeat=(repeat+1)%4;mode.setText(new String[]{"顺序","循环","单曲","随机"}[repeat]);});add(controls,mode,0,-1,1);
        if(PHONE)gap(left,4);
        else{
            gap(left,8);
            LinearLayout options=line(false);add(left,options,-1,35,0);
            add(options,button("歌词",()->expand(lyrics.panel.getVisibility()!=View.VISIBLE)),0,-1,1);
            gap(options,7);add(options,karaoke.button(),0,-1,1);
            gap(options,7);add(options,button("歌曲选项",shelf::current),0,-1,1);
            gap(options,7);add(options,button("音频链路",()->Route.menu(this)),0,-1,1);
        }
        libraryPanel=line(true);
        filesPanel=line(true);
        if(PHONE)add(body,libraryPanel,-1,0,1);
        else {add(body,libraryPanel,0,-1,1);add(body,lyrics.panel,0,-1,1);lyrics.panel.setVisibility(View.GONE);}
        add(libraryPanel,filesPanel,-1,0,1);
        LinearLayout right=line(true);right.setGravity(Gravity.TOP);
        LinearLayout fileBody=line(true);
        servers=new SmbFolders(this,fileBody,right);
        sources=new SourceStrip(this,filesPanel,fileBody);
        LinearLayout nav=line(false);add(right,nav,-1,PHONE?42:36,0);
        add(nav,button("上一级",this::up),72,PHONE?40:34,0);gap(nav,7);
        add(nav,button("根目录",()->{if(!servers.up())load("",null);}),72,PHONE?40:34,0);gap(nav,10);
        folder=text("音乐库",PHONE?16:17,PAPER);folder.setTypeface(Typeface.DEFAULT_BOLD);
        folder.setEllipsize(TextUtils.TruncateAt.START);add(nav,folder,0,-1,1);
        gap(right,4);
        amount=text("添加网络共享开始播放",13,MUTED);add(right,amount,-1,27,0);gap(right,7);
        list=new ListView(this);list.setAdapter(rows);list.setDivider(new ColorDrawable(0x00000000));list.setDividerHeight(px(3));
        list.setSelector(new ColorDrawable(Color.TRANSPARENT));list.setVerticalScrollBarEnabled(false);
        list.setOnItemClickListener((v,item,pos,id)->choose(pos));
        list.setOnItemLongClickListener((v,item,pos,id)->{
            String s=entries.get(pos);
            if(Library.ext(s).equals("cue")){new CueMenu(this,s).open(true);return true;}
            if(!Library.audio(s))return false;
            shelf.actions(current.song(catalog.active.id,dir,s),null);return true;
        });list.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener(){
            public void onItemSelected(AdapterView<?> v,View row,int pos,long id){repaint();}
            public void onNothingSelected(AdapterView<?> v){repaint();}
        });
        list.setOnFocusChangeListener((v,f)->repaint());add(right,list,-1,0,1);
        if(PHONE){
            mini=line(false);mini.setPadding(px(13),px(8),px(8),px(8));mini.setBackground(bg(0xff273b48,0));
            miniCover=new ImageView(this);miniCover.setScaleType(ImageView.ScaleType.CENTER_CROP);
            miniCover.setBackground(bg(INK,0));miniCover.setClipToOutline(true);
            miniCover.setImageDrawable(new Thumbnails.Record("Luma"));add(mini,miniCover,44,44,0);gap(mini,9);
            LinearLayout detail=line(true);
            miniTitle=text("选择一首音乐",16,PAPER);miniDetail=text("点此查看播放页",12,MINT);
            add(detail,miniTitle,-1,26,0);add(detail,miniDetail,-1,21,0);
            add(mini,detail,0,-1,1);gap(mini,6);
            miniPlay=button("播放",this::toggle);miniPlay.setBackground(bg(PEACH,0));miniPlay.setTextColor(INK);
            add(mini,miniPlay,60,46,0);gap(mini,6);add(mini,button("下一首",()->step(1)),66,46,0);
            mini.setOnClickListener(v->expand(true));gap(libraryPanel,9);add(libraryPanel,mini,-1,68,0);
        }else{
            hint=text("",13,MUTED);add(root,hint,-1,25,0);
            tv=new TvNavigation(this,header,libraryButton,queueButton);
        }
        setContentView(root);timer.post(tick);
        try{catalog=new Catalog(prefs);}
        catch(org.json.JSONException e){message("无法读取音乐库配置，原记录已保留");finish();return;}
        libraries=new LibraryMenu(this,catalog);
        stamp.setOnClickListener(v->connect());
        shelf.restore();
        String home=prefs.getString("onlineHome","");
        boolean restoreHome=online.isLx(home);
        if(!servers.restore()){
            if(catalog.active!=null)activate(catalog.active);
            else {sources.refresh();setting.requestFocus();if(!restoreHome)connect();}
        }
        if(restoreHome)sources.open(home);
    }
    void lyricSpace(boolean visible){
        if(!PHONE)return;
        if(!visible)immersive=false;
        lyricMode.setText(immersive?"显示封面":visible?"全屏歌词":"歌词设置");
        sleeve.setVisibility(immersive?View.GONE:View.VISIBLE);
        source.setVisibility(immersive?View.GONE:View.VISIBLE);
        format.setVisibility(immersive?View.GONE:View.VISIBLE);
        lyrics.hold=1;
        lyrics.panel.setVisibility(visible?View.VISIBLE:View.GONE);
        LinearLayout.LayoutParams p=(LinearLayout.LayoutParams)sleeve.getLayoutParams();
        p.height=visible?px(169):0;p.width=visible?px(258):px(320);p.weight=visible?0:1;sleeve.setLayoutParams(p);
    }
    void styleDiscovery(){
        boolean focus=discoverButton.hasFocus()&&!PHONE;
        boolean selected=shelf.browsing()&&shelf.page.hasDiscovery()&&!shelf.page.inQueue();
        discoverButton.setSelected(selected);
        discoverButton.setTextColor(focus?INK:selected?MINT:PAPER);
        discoverButton.setBackground(bg(focus?PEACH:selected?0xff23443f:0xff243441,selected&&!focus?MINT:0));
    }
    void expand(boolean open){
        if(!PHONE){
            libraryPanel.setVisibility(open?View.GONE:View.VISIBLE);
            lyrics.panel.setVisibility(open?View.VISIBLE:View.GONE);
            if(open){lyrics.hold=1;if(!lyrics.list.requestFocus())lyrics.panel.requestFocus();}
            else if(shelf.browsing())shelf.page.focusList();
            else sources.list().requestFocus();
            tv.update();lyrics.wake();
            return;
        }
        libraryPanel.setVisibility(open?View.GONE:View.VISIBLE);
        playerPanel.setVisibility(open?View.VISIBLE:View.GONE);lyrics.wake();
    }
    void syncPlayer(){
        karaoke.refresh();
        if(shelf.browsing())shelf.page.highlight();
        if(!PHONE)return;
        miniTitle.setText(title.getText());miniPlay.setText(play.getText());
        miniDetail.setText(standardOption==null?status.getText():"点此可尝试普通音质");
        if(sleeve.bitmap!=null)miniCover.setImageBitmap(sleeve.bitmap);
        else if(!queue.isEmpty())shelf.thumbs.bind(miniCover,queue.get(index),queue.get(index).title);
        else miniCover.setImageDrawable(new Thumbnails.Record("Luma"));
        MusicService.refresh(this);
    }
    protected void onStart(){super.onStart();stopped=false;}
    protected void onResume(){
        super.onResume();resumed=true;lyrics.wake();updates.resume();online.foreground(true);
    }
    public void onWindowFocusChanged(boolean focused){
        super.onWindowFocusChanged(focused);
        if(focused&&updates!=null)updates.prompt();
    }
    protected void onPause(){shelf.remember();resumed=false;lyrics.stopFrame();updates.pause();online.foreground(false);super.onPause();}
    final Runnable tick=new Runnable(){public void run(){
        if(resumed&&song!=null){
            long at=song.position(),len=song.duration;lyrics.tick(at);
            clock.setText(song.reconnecting()?"重连中 · "+time(at):song.seeking&&!song.paused?
                "定位中 · "+time(at):song.buffering&&!song.paused?"缓冲中 · "+time(at):time(at)+" / "+(len==0?"--:--":time(len)));
            if(len>0&&!bar.isPressed())bar.setProgress((int)Math.min(1000,at*1000/len));
            long ahead=song.bufferedMs();
            if(len>0)bar.setSecondaryProgress((int)Math.min(1000,(at+ahead)*1000/len));
            boolean showAhead=song.library.online!=null&&len>0;
            if((showAhead||song.stereo51)&&!song.output.isEmpty()){
                String value="输出   "+song.outputLabel()+(showAhead?"   ·   预读约 "+ahead/1000+" 秒":"");
                if(!value.contentEquals(format.getText()))format.setText(value);
            }
        }
        if(song!=null){
            if(SystemClock.uptimeMillis()-lastSaved>5000){shelf.remember();lastSaved=SystemClock.uptimeMillis();}
        }
        timer.postDelayed(this,resumed&&song!=null?120:750);
    }};
    String time(long ms){return String.format(Locale.ROOT,"%02d:%02d",ms/60000,ms/1000%60);}
    void message(String s){Toast.makeText(this,s,Toast.LENGTH_LONG).show();}
    EditText input(LinearLayout box,String hint,String value,boolean secret){
        EditText t=new EditText(this);t.setSingleLine();t.setHint(hint);t.setText(value);t.setTextSize(0,px(16));
        t.setTextColor(PAPER);t.setHintTextColor(MUTED);t.setBackgroundTintList(ColorStateList.valueOf(MINT));
        t.setInputType(InputType.TYPE_CLASS_TEXT|(secret?InputType.TYPE_TEXT_VARIATION_PASSWORD:InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS));
        add(box,t,-1,46,0);return t;
    }
    void settings(boolean lyricsFirst){
        if(settingsPage!=null&&settingsPage.isShowing())return;
        settingsPage=new SettingsPage(this);
        settingsPage.setOnDismissListener(d->{if(settingsPage==d)settingsPage=null;});
        settingsPage.open(lyricsFirst);
    }
    void connect(){libraries.open();}
    void openLocal(){
        if(!PHONE){
            new LumaDialog(this).setTitle("本地音乐")
                .setItems(new String[]{"选择设备文件夹","应用 Music 目录"},(d,i)->{
                    if(i==0)pickFolder();else addLocal("local","本地音乐");
                }).show();
        }else pickFolder();
    }
    void pickFolder(){
        try{
            startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION),71);
        }catch(ActivityNotFoundException ignored){
            message("系统没有文件夹选择器，将使用应用的 Music 目录");
            addLocal("local","本地音乐");
        }
    }
    void addLocal(String address,String label){
        libraries.newNamed(new Catalog.Entry(null,label,address,"","","",""));
    }
    protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);
        if(request==72&&result==RESULT_OK&&data!=null&&data.getData()!=null)online.importFile(data.getData());
        if(request==71&&result==RESULT_OK&&data!=null&&data.getData()!=null){
            try{
                android.net.Uri uri=data.getData();
                String id=android.provider.DocumentsContract.getTreeDocumentId(uri);
                String label=id.substring(Math.max(id.lastIndexOf('/'),id.lastIndexOf(':'))+1);
                addLocal(uri.toString(),label.isEmpty()?"本地音乐":label);
            }catch(SecurityException|IllegalArgumentException ex){message("无法读取此文件夹，请重新选择");}
        }
    }
    boolean queued(Catalog.Entry item){return item!=null&&item.id.equals(queueId);}
    void showLibraryName(){
        if(servers.open())return;
        Catalog.Entry selected=catalog.active;
        if(selected==null)return;
        stamp.setText(selected.shortcut()?catalog.owner(selected).name+" / "+selected.name:selected.name);
        if(lib!=null&&atRoot()&&!lib.shares(dir))folder.setText(selected.name);
    }
    boolean atRoot(){return catalog==null||catalog.active==null||dir.equals(catalog.active.root);}
    void clearQueue(){
        clearStandardRetry(null);
        hdmiSlot.clear();
        cancelWarm();if(song!=null)song.cancel();
        lyrics.reset();shelf.serial.execute(()->shelf.db.queue(Collections.emptyList()));
        song=null;queue.clear();queueLib=null;queueId=null;playingFile="";playingDir="";resumeMs=0;index=0;
        audio.abandonAudioFocusRequest(focus);getWindow().clearFlags(128);
        status.setText("等待选曲");title.setText("选择一首音乐");play.setText("播放");
        source.setText("");format.setText("");clock.setText("00:00 / 00:00");bar.setProgress(0);bar.setSecondaryProgress(0);
        sleeve.cover(null);syncPlayer();repaint();
    }
    void resetFiles(){
        epoch++;loading=false;lib=null;dir="";current=null;entries.clear();rows.notifyDataSetChanged();
    }
    void clearBrowser(){
        servers.leave();resetFiles();sources.files();
        expand(false);stamp.setText("音乐库");folder.setText("我的音乐库");amount.setText("选择或添加一个音乐库");
        setting.requestFocus();
    }
    void activate(Catalog.Entry item){activate(item,item.dir);}
    void activate(Catalog.Entry item,String path){
        shelf.dismissMenu();
        servers.leave();
        catalog.select(item);
        sources.files();
        try{
            lib=queued(item)?queueLib:new Library(item.address,item.user,Library.crypt(item.cipher,false),local);
        }catch(Exception e){
            clearBrowser();message("密码无法解密，请在管理中重新输入");return;
        }
        load(path,null);
    }
    void load(String requested,String select){
        if(lib==null||catalog.active==null){connect();return;}
        Catalog.Entry selected=catalog.active;
        String path=requested.isEmpty()?selected.root:requested;
        if(!path.startsWith(selected.root))return;
        if(tv!=null)tv.reset();
        int seq=++epoch;Library origin=lib;origin.resolver=getContentResolver();loading=true;current=null;expand(false);
        dir=path;
        if(tv!=null)tv.update();
        boolean shares=origin.shares(path),root=path.equals(selected.root);
        folder.setText(shares?"共享目录":root?selected.name:path.substring(selected.root.length(),path.length()-1));
        amount.setText(shares?"正在获取共享列表…":"正在读取文件夹…");
        showLibraryName();
        entries.clear();rows.notifyDataSetChanged();
        Runnable task=()->{
            try{
                Library.Folder files=origin.list(path);
                runOnUiThread(()->{
                    if(seq!=epoch||isDestroyed())return;
                    loading=false;current=files;entries.addAll(files.items);
                    long tracks=entries.stream().filter(Library::audio).count();
                    if(shares)amount.setText(entries.isEmpty()?"没有可见的共享，请直接填 主机/共享名":entries.size()+" 个共享    /    请选择一个目录");
                    else amount.setText(entries.size()==0?(origin.local()&&!origin.tree()?"请放入 Android/data/"+getPackageName()+"/files/Music":"此目录没有可播放的音乐"):
                        (entries.size()-tracks-files.cues.size())+" 个文件夹    /    "+tracks+" 首音乐"+(files.cues.isEmpty()?"":"  ·  "+files.cues.size()+" CUE"));
                    if(!root)entries.add(0,"../");
                    rows.notifyDataSetChanged();
                    boolean focus=!sources.online()&&(tv==null||tv.canFocusFiles());
                    if(!entries.isEmpty()){
                        if(focus)list.requestFocus();
                        list.setSelection(select==null&&!root&&entries.size()>1?1:Math.max(0,entries.indexOf(select)));list.post(this::repaint);
                    }else if(focus)setting.requestFocus();
                    catalog.remember(path);
                });
            }catch(Exception|LinkageError e){
                runOnUiThread(()->{
                    if(seq!=epoch||isDestroyed())return;
                    loading=false;
                    String why=origin.local()?"本地目录不可用，请检查授权":SmbIssue.of(e).browse(shares);
                    amount.setText("连接失败 · "+why);
                    if(!sources.online()&&(tv==null||tv.canFocusFiles()))setting.requestFocus();
                    if(!root){entries.add("../");rows.notifyDataSetChanged();}
                });
            }
        };
        (origin.local()?localBrowser:browser).execute(task);
    }
    void up(){
        if(atRoot()||lib==null){if(!servers.up())sources.focusTab();return;}
        String path=dir.substring(0,dir.length()-1);int slash=path.lastIndexOf('/')+1;
        load(path.substring(0,slash),path.substring(slash)+"/");
    }
    @Override public boolean dispatchKeyEvent(KeyEvent event){
        if(tv!=null&&tv.key(event))return true;
        return super.dispatchKeyEvent(event);
    }
    public void onBackPressed(){
        if(tv!=null&&tv.back())return;
        if((PHONE?playerPanel:lyrics.panel).getVisibility()==View.VISIBLE){expand(false);return;}
        if(shelf.browsing()){shelf.page.back();return;}
        if(sources.showingHome()&&sources.home.back())return;
        if(sources.up())return;
        if(sources.online()){sources.files();if(tv!=null)sources.focusTab();return;}
        if(!atRoot()&&lib!=null){up();return;}
        if(servers.up())return;
        if(SystemClock.elapsedRealtime()-lastBack<2200){finish();return;}
        lastBack=SystemClock.elapsedRealtime();message("再按一次返回退出");
    }
    void choose(int pos){
        if(pos<0||pos>=entries.size())return;
        String item=entries.get(pos);
        if(item.equals("../"))up();
        else if(current==null)return;
        else if(item.endsWith("/"))load(dir+item,null);
        else if(Library.ext(item).equals("cue")){
            new CueMenu(this,item).open(false);
        }else{
            if(item.equals(playingFile)&&lib==queueLib&&dir.equals(playingDir)&&song!=null&&!song.item.cue){toggle();return;}
            ArrayList<Song> songs=new ArrayList<>();int at=0;
            for(String s:entries)if(Library.audio(s)){
                if(s.equals(item))at=songs.size();
                songs.add(current.song(catalog.active.id,dir,s));
            }
            play(songs,at);
        }
    }
    private boolean requestPlayback(){
        // An online lookup may complete after Home. Don't reacquire the TV output.
        if((!PHONE&&stopped)||isFinishing()||isDestroyed())return false;
        if(audio.requestAudioFocus(focus)==AudioManager.AUDIOFOCUS_REQUEST_GRANTED)return true;
        message("暂时无法获取音频焦点");return false;
    }
    void focusChanged(int change){
        if(change>=0)return;
        if(!PHONE)releaseTvOutput();
        else if(song!=null&&!song.paused)pause(true);
    }
    private void releaseTvOutput(){
        // Pausing alone keeps the decoder and its HDMI AudioTrack alive. Invalidate
        // parked tracks too, so a finishing decoder cannot put its track back.
        playbackEpoch++;
        hdmiSlot.clear();
        cancelWarm();
        Engine current=song;
        if(current!=null){
            current.paused=true;
            resumeMs=shelf.remember();
            song=null;
            current.cancel();
            play.setText("播放");status.setText("已暂停  ·  "+time(resumeMs));
            format.setText("");bar.setSecondaryProgress(0);
            clock.setText(time(resumeMs)+" / "+(current.duration>0?time(current.duration):"--:--"));
            syncPlayer();
        }
        getWindow().clearFlags(128);
        audio.abandonAudioFocusRequest(focus);
    }
    void play(ArrayList<Song> songs,int at){
        if(songs.isEmpty())return;
        if(Online.is(songs.get(at).id)&&!online.enabled(songs.get(at).id)){message("请先启用此音源");return;}
        if(!requestPlayback())return;
        queue.clear();queue.addAll(songs);resumeMs=0;
        ArrayList<Song> copy=new ArrayList<>(queue);
        shelf.serial.execute(()->shelf.db.queue(copy));
        begin(at,0,null);if(!shelf.browsing())expand(true);
    }
    void showQueue(){
        if(queue.isEmpty()){message("选择曲目后可查看播放队列");return;}
        shelf.queuePage();
    }
    void step(int direction){
        if(queue.size()==0){message("请先选择曲目");return;}
        Engine current=song;
        boolean skipped=direction==1&&current!=null&&queue.size()>1&&current.listenSignal(false);
        start((index+direction+queue.size())%queue.size());
        if(skipped&&current!=song&&song!=null&&!current.item.key().equals(song.item.key()))feedback(current.item,false);
    }
    private void feedback(Song item,boolean completed){
        if(!prefs.getBoolean("personalMix",true))return;
        String key=item.key();
        shelf.serial.execute(()->shelf.db.feedback(key,completed));
    }
    void toggle(){
        if(song!=null)pause(!song.paused);
        else if(queue.size()>0){
            if(!requestPlayback())return;
            begin(index,resumeMs,null);
        }
        else for(int i=0;i<entries.size();i++)if(Library.audio(entries.get(i))){choose(i);return;}
    }
    void pause(boolean p){
        if(song==null)return;
        if(!p&&!requestPlayback())return;
        if(p&&!PHONE)audio.abandonAudioFocusRequest(focus);
        song.paused=p;lyrics.wake();if(p)shelf.remember();play.setText(p?"播放":"暂停");status.setText(p?"已暂停":"正在播放");
        if(!PHONE)getWindow().setFlags(p?0:128,128);syncPlayer();
    }
    void cancelWarm(){if(warm!=null)warm.cancel();warm=null;}
    void start(int at){
        if(!requestPlayback())return;
        begin(at,0,null);
    }
    void advance(Engine prior){
        if(prior.paused||warm==null||repeat>1||route!=prior.route||index+1>=queue.size()||warm.item!=queue.get(index+1))return;
        boolean heard=prior.listenSignal(true);
        begin(index+1,0,prior);
        if(heard&&song!=prior)feedback(prior.item,true);
    }
    void advanceCue(Engine current){
        Song previous=current.item;
        boolean heard=current.listenSignal(true);
        if(repeat>1||route!=current.route||index+1>=queue.size()||!current.continueCue(queue.get(index+1)))return;
        if(heard)feedback(previous,true);
        index++;
        cancelWarm();
        lyrics.reset();lyricSpace(true);
        bar.setProgress(0);bar.setSecondaryProgress(0);
        trackInfo(current.input,current.outputLabel(),null,true);
    }
    private void styleStandard(boolean focus){
        standardButton.setBackground(bg(focus?PEACH:0xff1e3d40,focus?0:0xff407067));
        standardButton.setTextColor(focus?INK:MINT);
    }
    void clearStandardRetry(String id){
        if(standardOption==null||id!=null&&!id.equals(standardOption.id))return;
        standardOption=null;
        if(standardButton.hasFocus())play.requestFocus();
        standardButton.setVisibility(View.GONE);
        progress.setVisibility(View.VISIBLE);
        if(id!=null){
            format.setText("点重试，按当前设置播放");
            syncPlayer();
        }
        if(tv!=null)tv.update();
    }
    private void playStandard(){
        WebAudio.NoLossless option=standardOption;
        if(option==null||song!=null)return;
        if(index<0||index>=queue.size()||!online.current(option,queue.get(index))){
            clearStandardRetry(option.id);message("曲目或音源已变化，请重新选择");return;
        }
        if(requestPlayback())begin(index,resumeMs,null,option);
    }
    void begin(int at,long resume,Engine prior){begin(at,resume,prior,null);}
    private void begin(int at,long resume,Engine prior,WebAudio.NoLossless once){
        Song selected=queue.get(at);
        if(Online.is(selected.id)&&!online.enabled(selected.id)){
            message("请先启用此音源");if(song==null)audio.abandonAudioFocusRequest(focus);return;
        }
        Library origin=prior!=null?warm.library:selected.id.equals(queueId)&&queueLib!=null?queueLib:shelf.source(selected.id);
        if(origin==null){
            message("音乐库已不可用，请检查连接");
            if(song==null)audio.abandonAudioFocusRequest(focus);
            return;
        }
        clearStandardRetry(null);
        resumeMs=0;
        if(prior==null){
            cancelWarm();
            if(song!=null)song.cancelForSwitch();
            // The queue always keeps the normal library, even when two songs use the same source.
            song=new Engine(this,once==null?origin:online.library(selected.id,once),selected);song.begin(null,resume);
        }else{
            song=warm;warm=null;prior.handoff(song);
        }
        index=at;queueLib=origin;queueId=selected.id;playingFile=selected.file();playingDir=selected.dir();
        title.setText(selected.title);lyrics.reset();lyricSpace(true);
        status.setText("读取音轨…");
        source.setText(once==null?"正在解析 "+selected.format():"仅本曲尝试普通音质 · "+once.bitrate());
        format.setText("");
        bar.setProgress(0);bar.setSecondaryProgress(0);clock.setText(time(resume)+" / --:--");
        play.setText("暂停");sleeve.cover(null);
        repaint();if(!PHONE)getWindow().addFlags(128);syncPlayer();if(prior==null)player.execute(song);
    }
    void post(Engine job,Runnable action){runOnUiThread(()->{if(song==job&&!isDestroyed())action.run();});}
    void playingStatus(){
        Song s=song.item;
        status.setText((s.artist.isEmpty()?(song.paused?"已暂停":"正在播放"):s.artist)+"    /    "+(index+1)+"  ·  "+queue.size());
    }
    void playing(String src,String out,byte[] image){
        if(song.backing!=null||song.returning){
            source.setText("音源   "+src+(song.backing!=null?"  ·  AI 伴奏":""));
            format.setText("输出   "+out);
            playingStatus();syncPlayer();
            return;
        }
        trackInfo(src,out,image,false);
    }
    void trackInfo(String src,String out,byte[] image,boolean continued){
        Engine job=song;Song s=job.item;
        title.setText(s.title);playingStatus();
        karaoke.refresh();
        source.setText((job.origin.isEmpty()?"音源":job.origin)+"   "+src);format.setText("输出   "+out);
        if(!continued)sleeve.cover(image);
        syncPlayer();
        shelf.serial.execute(()->shelf.db.add(Index.REC,s));
        if(image!=null)extras.execute(()->shelf.thumbs.save(s,false,image));
        lyrics.load(job);shelf.remember();
        if(sleeve.bitmap==null)Covers.load(this,job);
        if(index+1<queue.size()&&repeat<2&&route<3){
            Song next=queue.get(index+1);
            if(Online.is(next.id)||Online.is(s.id))return;
            if(s.followedBy(next))return;
            Library origin=queueId.equals(next.id)?queueLib:shelf.source(next.id);
            if(origin!=null){warm=new Engine(this,origin,next);player.execute(warm);}
        }
    }
    void finished(String error,long retryAt,String report){
        lyrics.stopAi();
        cancelWarm();
        if(error==null&&song.listenSignal(true))feedback(song.item,true);
        long length=song.duration;
        WebAudio.NoLossless option=song.standardRetry;
        resumeMs=retryAt;
        SharedPreferences.Editor save=prefs.edit().putLong("resume",retryAt);
        if(report!=null)save.putString("last",song.item.key()).putString("lastFailure",report)
            .putLong("failureTime",System.currentTimeMillis());
        save.apply();song=null;
        bar.setSecondaryProgress(0);
        if(error==null){
            if(repeat==2){start(index);return;}
            if(repeat==3&&queue.size()>1){start((index+1+new Random().nextInt(queue.size()-1))%queue.size());return;}
            if(index+1<queue.size()||repeat!=0){step(1);return;}
        }
        hdmiSlot.clear();
        audio.abandonAudioFocusRequest(focus);getWindow().clearFlags(128);
        // The UI timer is suspended while locked. Commit the last position here as
        // there is no longer a playing Engine for the next onResume() to query.
        long end=error==null?length:retryAt;
        if(length>0){
            clock.setText(time(end)+" / "+time(length));
            bar.setProgress((int)Math.min(bar.getMax(),end*bar.getMax()/length));
        }else clock.setText(time(end)+" / --:--");
        status.setText(error==null?"播放结束":"播放失败  ·  "+time(retryAt));
        play.setText(error==null?"播放":"重试");
        if(error!=null){
            source.setText(error);
            if(lyrics.lrc.lines.isEmpty())lyrics.label.setText("播放后显示歌词");
            if(option!=null&&index>=0&&index<queue.size()&&online.current(option,queue.get(index))){
                standardOption=option;
                format.setText("可尝试 "+option.bitrate()+" · 不更改音源设置");
                if(PHONE){immersive=false;lyricSpace(true);}
                else progress.setVisibility(View.GONE);
                standardButton.setVisibility(View.VISIBLE);
            }else{
                format.setText(retryAt>0?"点重试，从断点继续播放":"点重试或选择其他曲目");
                message(error);
            }
            if(!PHONE&&resumed&&!shelf.browsing()){play.requestFocus();tv.update();}
        }
        syncPlayer();
    }
    void repaint(){
        for(int i=0;i<list.getChildCount();i++)paintRow((LinearLayout)list.getChildAt(i),list.getFirstVisiblePosition()+i);
    }
    void paintRow(LinearLayout row,int pos){
        if(pos<0||pos>=entries.size())return;
        boolean selected=list.hasFocus()&&pos==list.getSelectedItemPosition();
        String s=entries.get(pos);
        boolean active=playingFile.equals(s)&&dir.equals(playingDir)&&lib==queueLib;
        row.setBackground(bg(selected?PEACH:active?0xff23443f:0x50283846,0));
        for(int i=0;i<3;i++)((TextView)row.getChildAt(i)).setTextColor(selected?INK:active?MINT:i==1?PAPER:MUTED);
    }
    final BaseAdapter rows=new BaseAdapter(){
        public int getCount(){return entries.size();}
        public String getItem(int i){return entries.get(i);}
        public long getItemId(int i){return i;}
        public View getView(int i,View old,ViewGroup parent){
            LinearLayout row=(LinearLayout)old;
            if(row==null){
                row=line(false);row.setLayoutParams(new AbsListView.LayoutParams(-1,px(PHONE?55:43)));
                TextView no=text("",13,MUTED);no.setGravity(Gravity.CENTER);add(row,no,PHONE?31:46,-1,0);
                add(row,text("",15,PAPER),0,-1,1);
                TextView tag=text("",12,MUTED);tag.setGravity(Gravity.CENTER);add(row,tag,62,-1,0);
            }
            String s=getItem(i);boolean folder=s.endsWith("/");
            ((TextView)row.getChildAt(0)).setText(folder?(s.equals("../")?"↑":"▸"):"♪");
            ((TextView)row.getChildAt(1)).setText(s.equals("../")?"上一级":s.substring(0,folder?s.length()-1:s.lastIndexOf('.')));
            ((TextView)row.getChildAt(2)).setText(folder?"":Library.ext(s).toUpperCase(Locale.ROOT));
            paintRow(row,i);return row;
        }
    };
    public boolean onKeyDown(int key,KeyEvent e){
        switch(key){
            case KeyEvent.KEYCODE_MENU:connect();return true;
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:case KeyEvent.KEYCODE_SPACE:toggle();return true;
            case KeyEvent.KEYCODE_MEDIA_PLAY:if(song==null||song.paused)toggle();return true;
            case KeyEvent.KEYCODE_MEDIA_PAUSE:pause(true);return true;
            case KeyEvent.KEYCODE_MEDIA_NEXT:step(1);return true;
            case KeyEvent.KEYCODE_MEDIA_PREVIOUS:step(-1);return true;
            case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:case KeyEvent.KEYCODE_MEDIA_REWIND:
                if(song!=null)song.seek(song.position()+(key==KeyEvent.KEYCODE_MEDIA_FAST_FORWARD?15000:-15000));return true;
        }
        return super.onKeyDown(key,e);
    }
    public void onTrimMemory(int level){
        super.onTrimMemory(level);
        if(level>=TRIM_MEMORY_RUNNING_LOW&&level!=TRIM_MEMORY_UI_HIDDEN)reduceMemory();
    }
    public void onLowMemory(){super.onLowMemory();reduceMemory();}
    private void reduceMemory(){
        if(song!=null)song.trim();
        if(shelf!=null)shelf.thumbs.trim();
        if(shelf!=null&&shelf.page!=null)shelf.page.discovery.trim();
    }
    protected void onStop(){
        stopped=true;
        if(!PHONE)releaseTvOutput();else hdmiSlot.clear();
        super.onStop();
    }
    protected void onDestroy(){
        if(lyrics!=null){lyrics.stopFrame();lyrics.stopAi();lyrics.sync.close();}
        karaoke.close();
        hdmiSlot.clear();
        if(sources!=null)sources.clearHome();
        if(online!=null)online.close();
        if(lyrics!=null)lyrics.providers.close();
        if(settingsPage!=null)settingsPage.dismiss();
        epoch++;cancelWarm();shelf.remember();shelf.close();extras.shutdownNow();if(song!=null)song.cancel();song=null;MusicService.refresh(this);timer.removeCallbacksAndMessages(null);browser.shutdownNow();localBrowser.shutdownNow();player.shutdown();
        audio.abandonAudioFocusRequest(focus);super.onDestroy();
    }
}
