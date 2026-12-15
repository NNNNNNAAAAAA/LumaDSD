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
    boolean resumed;
    Updates updates;
    LinearLayout libraryPanel,playerPanel,mini;
    TextView miniTitle,miniPlay,miniDetail;
    float scale;
    SharedPreferences prefs;
    Library lib,queueLib;
    String dir="",playingDir="",playingFile="",art;
    File local;
    int epoch,index,repeat;
    long lastBack;
    ArrayList<String> entries=new ArrayList<>(),queue=new ArrayList<>();
    final ExecutorService browser=Executors.newFixedThreadPool(2),player=Executors.newSingleThreadExecutor();
    final Handler timer=new Handler(Looper.getMainLooper());
    Library.Folder current;
    Engine song;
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
        updates=new Updates(this);
        scale=PHONE?Math.min(getResources().getDisplayMetrics().widthPixels/382f,getResources().getDisplayMetrics().heightPixels/615f):Math.min(getResources().getDisplayMetrics().widthPixels/960f,getResources().getDisplayMetrics().heightPixels/540f);
        prefs=getSharedPreferences("library",MODE_PRIVATE);local=new File(getExternalFilesDir(null),"Music");
        audio=getSystemService(AudioManager.class);
        focus=new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN).setAudioAttributes(ATTR).setOnAudioFocusChangeListener(change->{
            if(change<0&&song!=null&&!song.paused)pause(true);
        }).build();
        if(!PHONE)getWindow().getDecorView().setSystemUiVisibility(5894);
        LinearLayout root=line(true);if(PHONE){
            root.setOnApplyWindowInsetsListener((v,insets)->{
                v.setPadding(px(18),insets.getSystemWindowInsetTop()+px(10),px(18),insets.getSystemWindowInsetBottom()+px(10));
                return insets;
            });
        }else root.setPadding(px(36),px(19),px(36),px(18));
        root.setBackground(new GradientDrawable(GradientDrawable.Orientation.TL_BR,new int[]{0xff223540,0xff121e29,0xff0d151e}));
        LinearLayout header=line(false);add(root,header,-1,40,0);
        ImageView mark=new ImageView(this);mark.setImageDrawable(getApplicationInfo().loadIcon(getPackageManager()));
        add(header,mark,38,38,0);gap(header,8);
        TextView brand=text("L U M A",20,PAPER);brand.setTypeface(Typeface.DEFAULT_BOLD);add(header,brand,PHONE?88:104,-1,0);
        stamp=text("音乐库",14,MUTED);if(!PHONE)add(header,stamp,0,-1,1);else add(header,new Space(this),0,1,1);
        add(header,button("更新",updates::menu),PHONE?56:64,PHONE?40:34,0);gap(header,7);
        if(!PHONE){
        add(header,button("播放队列",this::showQueue),94,34,0);gap(header,9);
        add(header,button("根目录",()->load("",null)),78,34,0);gap(header,9);
        }else{add(header,button("队列",this::showQueue),56,40,0);gap(header,7);}
        setting=button(PHONE?"音乐源":"连接 SMB",this::connect);add(header,setting,PHONE?76:98,PHONE?40:34,0);
        gap(root,16);
        LinearLayout body=line(PHONE);add(root,body,-1,0,1);
        LinearLayout left=playerPanel=line(true);
        if(PHONE){
            left.setGravity(Gravity.CENTER_HORIZONTAL);
            add(body,left,-1,0,1);left.setVisibility(View.GONE);
            LinearLayout back=line(false);add(left,back,-1,42,0);
            add(back,button("‹  曲目列表",()->expand(false)),104,41,0);
            add(back,new Space(this),0,1,1);
            add(back,text("正在播放",15,MINT),76,40,0);
            add(left,new Space(this),1,0,1);
        }else{
            left.setGravity(Gravity.TOP);add(body,left,338,-1,0);gap(body,40);
        }
        sleeve=new Sleeve(this);add(left,sleeve,320,210,0);gap(left,12);
        status=text("等待选曲",13,MINT);add(left,status,-1,21,0);
        title=text("选择一首音乐",21,PAPER);title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setEllipsize(TextUtils.TruncateAt.MARQUEE);title.setSelected(true);title.setMarqueeRepeatLimit(-1);
        add(left,title,-1,35,0);
        source=text("支持 DSF、DFF、TAK 和无损 PCM",13,MUTED);add(left,source,-1,21,0);
        format=text("原始声道  ·  自动选择输出采样率",13,MUTED);add(left,format,-1,21,0);
        gap(left,6);
        LinearLayout progress=line(false);add(left,progress,-1,31,0);
        bar=new SeekBar(this);bar.setMax(1000);bar.setProgressTintList(ColorStateList.valueOf(PEACH));
        bar.setThumbTintList(ColorStateList.valueOf(PEACH));bar.setKeyProgressIncrement(30);
        bar.setPadding(px(9),0,px(9),0);
        bar.setOnFocusChangeListener((v,f)->bar.setBackground(bg(f?0xff344355:0,0)));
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
        if(PHONE)add(left,new Space(this),1,0,1);
        LinearLayout right=libraryPanel=line(true);right.setGravity(Gravity.TOP);
        if(PHONE){
            add(body,right,-1,0,1);
            LinearLayout nav=line(false);add(right,nav,-1,44,0);
            add(nav,button("上一级",()->{if(!dir.isEmpty())up();}),72,40,0);gap(nav,7);
            add(nav,button("根目录",()->load("",null)),72,40,0);gap(nav,10);
            add(nav,stamp,0,40,1);gap(right,10);
        }else add(body,right,0,-1,1);
        folder=text("音乐库",23,PAPER);folder.setTypeface(Typeface.DEFAULT_BOLD);folder.setEllipsize(TextUtils.TruncateAt.START);add(right,folder,-1,32,0);
        amount=text("添加网络共享开始播放",13,MUTED);add(right,amount,-1,27,0);gap(right,7);
        list=new ListView(this);list.setAdapter(rows);list.setDivider(new ColorDrawable(0x00000000));list.setDividerHeight(px(3));
        list.setSelector(new ColorDrawable(Color.TRANSPARENT));list.setVerticalScrollBarEnabled(false);
        list.setOnItemClickListener((v,item,pos,id)->choose(pos));list.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener(){
            public void onItemSelected(AdapterView<?> v,View row,int pos,long id){repaint();}
            public void onNothingSelected(AdapterView<?> v){repaint();}
        });
        list.setOnFocusChangeListener((v,f)->repaint());add(right,list,-1,0,1);
        if(PHONE){
            mini=line(false);mini.setPadding(px(13),px(8),px(8),px(8));mini.setBackground(bg(0xff273b48,0));
            LinearLayout detail=line(true);
            miniTitle=text("选择一首音乐",16,PAPER);miniDetail=text("点此查看播放页",12,MINT);
            add(detail,miniTitle,-1,26,0);add(detail,miniDetail,-1,21,0);
            add(mini,detail,0,-1,1);gap(mini,6);
            miniPlay=button("播放",this::toggle);miniPlay.setBackground(bg(PEACH,0));miniPlay.setTextColor(INK);
            add(mini,miniPlay,60,46,0);gap(mini,6);add(mini,button("下一首",()->step(1)),66,46,0);
            mini.setOnClickListener(v->expand(true));gap(right,9);add(right,mini,-1,68,0);
        }else hint=text("方向键浏览     确认键打开或播放     返回键上一级     菜单键连接共享",12,MUTED);if(!PHONE)add(root,hint,-1,25,0);
        setContentView(root);timer.post(tick);
        String password="";
        try{password=Library.crypt(prefs.getString("secret",""),false);}catch(Exception ignored){}
        lib=new Library(prefs.getString("address",Library.DEFAULT),prefs.getString("user",""),password,local);
        if(prefs.contains("address"))load(prefs.getString("dir",""),null);
        else {setting.requestFocus();connect();}
    }
    void expand(boolean open){
        if(!PHONE)return;
        libraryPanel.setVisibility(open?View.GONE:View.VISIBLE);
        playerPanel.setVisibility(open?View.VISIBLE:View.GONE);
    }
    void syncPlayer(){
        if(!PHONE)return;
        miniTitle.setText(title.getText());miniPlay.setText(play.getText());
        miniDetail.setText(status.getText());
        MusicService.refresh(this);
    }
    protected void onResume(){
        super.onResume();resumed=true;updates.resume();
        timer.postDelayed(()->{if(resumed&&hasWindowFocus())updates.check(false);},2600);
    }
    protected void onPause(){resumed=false;super.onPause();}
    final Runnable tick=new Runnable(){public void run(){
        if(resumed&&song!=null){
            long at=song.position(),len=song.duration;
            clock.setText(time(at)+" / "+time(len));
            if(len>0&&!bar.isPressed())bar.setProgress((int)Math.min(1000,at*1000/len));
        }
        timer.postDelayed(this,450);
    }};
    String time(long ms){return String.format(Locale.ROOT,"%02d:%02d",ms/60000,ms/1000%60);}
    void message(String s){Toast.makeText(this,s,Toast.LENGTH_LONG).show();}
    EditText input(LinearLayout box,String hint,String value,boolean secret){
        EditText t=new EditText(this);t.setSingleLine();t.setHint(hint);t.setText(value);t.setTextSize(0,px(16));
        t.setInputType(InputType.TYPE_CLASS_TEXT|(secret?InputType.TYPE_TEXT_VARIATION_PASSWORD:InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS));
        add(box,t,-1,46,0);return t;
    }
    void connect(){
        LinearLayout form=line(true);form.setPadding(px(19),px(6),px(19),0);
        add(form,text("只填 IP 可浏览共享，也可填写完整路径",13,MINT),-1,21,0);
        EditText host=input(form,"服务器 IP 或 主机/共享名/目录",lib.local()?Library.DEFAULT:lib.address,false);
        EditText user=input(form,"用户名 · 访客留空",lib.login,false);
        EditText pass=input(form,"密码 · 仅在本机加密保存","",true);
        String saved=Library.server(prefs.getString("address",""));
        if(!saved.isEmpty()&&!prefs.getString("secret","").isEmpty())pass.setHint("同一主机与账号可留空以复用密码");
        add(form,text("建议使用只读账号。密码仅在设备上保存。",12,MUTED),-1,26,0);
        AlertDialog dlg=new AlertDialog.Builder(this).setTitle("连接音乐库").setView(form)
            .setPositiveButton("连接",(d,i)->{
                String address=Library.normalize(host.getText().toString()),login=user.getText().toString().trim(),secret=pass.getText().toString();
                if(!Library.validServer(Library.server(address))){message("请填写服务器 IP 或主机名");connect();return;}
                if(secret.isEmpty()&&!login.isEmpty()&&login.equals(prefs.getString("user",""))&&
                    Library.server(address).equalsIgnoreCase(saved)){
                    try{secret=Library.crypt(prefs.getString("secret",""),false);}catch(Exception ignored){}
                }
                lib=new Library(address,login,secret,local);load("",null);
            }).setNegativeButton("取消",null).setNeutralButton("本地目录",(d,i)->openLocal()).create();
        dlg.show();dlg.getWindow().setLayout(px(PHONE?362:564),-2);
        if(lib.address.isEmpty()||lib.local())host.requestFocus();else user.requestFocus();
    }
    void openLocal(){
        if(PHONE){
            try{
                startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION),71);
                return;
            }catch(ActivityNotFoundException ignored){}
        }
        lib=new Library("local","","",local);load("",null);
    }
    protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);
        if(request==71&&result==RESULT_OK&&data!=null&&data.getData()!=null){
            try{
                getContentResolver().takePersistableUriPermission(data.getData(),Intent.FLAG_GRANT_READ_URI_PERMISSION);
                lib=new Library(data.getData().toString(),"","",local);load("",null);
            }catch(SecurityException ex){message("无法读取此文件夹，请重新选择");}
        }
    }
    void load(String path,String select){
        int seq=++epoch;Library origin=lib;origin.resolver=getContentResolver();loading=true;expand(false);
        boolean shares=origin.shares(path);
        folder.setText(shares?"共享目录":path.isEmpty()?(origin.local()?"本地音乐":origin.address):path.substring(0,path.length()-1));
        amount.setText(shares?"正在获取共享列表…":"正在读取文件夹…");
        stamp.setText(origin.local()?"本地音乐":"SMB    /    "+Library.server(origin.address));
        entries.clear();rows.notifyDataSetChanged();
        browser.execute(()->{
            try{
                Library.Folder files=origin.list(path);
                runOnUiThread(()->{
                    if(seq!=epoch||isDestroyed())return;
                    loading=false;dir=path;current=files;entries.addAll(files.items);
                    long tracks=entries.stream().filter(Library::audio).count();
                    if(shares)amount.setText(entries.isEmpty()?"没有可见的共享，请直接填 主机/共享名":entries.size()+" 个共享    /    请选择一个目录");
                    else amount.setText(entries.size()==0?(origin.local()&&!origin.tree()?"请放入 Android/data/"+getPackageName()+"/files/Music":"此目录没有可播放的音乐"):
                        (entries.size()-tracks)+" 个文件夹    /    "+tracks+" 首音乐");
                    if(!dir.isEmpty())entries.add(0,"../");
                    rows.notifyDataSetChanged();
                    if(!entries.isEmpty()){
                        list.requestFocus();list.setSelection(select==null&&!dir.isEmpty()&&entries.size()>1?1:Math.max(0,entries.indexOf(select)));list.post(this::repaint);
                    }else setting.requestFocus();
                    try{origin.save(prefs);prefs.edit().putString("dir",path).apply();}catch(Exception ex){message("无法记住连接信息");}
                    if(resumed&&hasWindowFocus())updates.check(false);
                });
            }catch(Exception|LinkageError e){
                runOnUiThread(()->{
                    if(seq!=epoch||isDestroyed())return;
                    loading=false;dir=path;
                    String why=e.getMessage()==null?"请检查共享路径与账号":e.getMessage();
                    if(e instanceof jcifs.smb.SmbAuthException)why="请检查账号、密码或共享权限";
                    else if(shares)why="无法列出共享，请检查连接或填 主机/共享名";
                    amount.setText("连接失败 · "+why);setting.requestFocus();
                    if(!dir.isEmpty()){entries.add("../");rows.notifyDataSetChanged();}
                });
            }
        });
    }
    void up(){
        String path=dir.substring(0,dir.length()-1);int slash=path.lastIndexOf('/')+1;
        load(path.substring(0,slash),path.substring(slash)+"/");
    }
    public void onBackPressed(){
        if(PHONE&&playerPanel.getVisibility()==View.VISIBLE){expand(false);return;}
        if(!dir.isEmpty()){up();return;}
        if(SystemClock.elapsedRealtime()-lastBack<2200){finish();return;}
        lastBack=SystemClock.elapsedRealtime();message("再按一次返回退出");
    }
    void choose(int pos){
        String item=entries.get(pos);
        if(item.equals("../"))up();
        else if(item.endsWith("/"))load(dir+item,null);
        else{
            if(item.equals(playingFile)&&lib==queueLib&&dir.equals(playingDir)&&song!=null){toggle();return;}
            queue.clear();for(String s:entries)if(Library.audio(s))queue.add(s);
            playingDir=dir;queueLib=lib;art=current.art;start(queue.indexOf(item));expand(true);
        }
    }
    void showQueue(){
        if(queue.isEmpty()){message("选择曲目后，当前文件夹会加入队列");return;}
        new AlertDialog.Builder(this).setTitle("播放队列").setSingleChoiceItems(queue.toArray(new String[0]),index,(d,i)->{d.dismiss();start(i);}).show();
    }
    void step(int direction){
        if(queue.size()==0){message("请先选择曲目");return;}
        start((index+direction+queue.size())%queue.size());
    }
    void toggle(){
        if(song!=null)pause(!song.paused);
        else if(queue.size()>0)start(index);
        else for(int i=0;i<entries.size();i++)if(Library.audio(entries.get(i))){choose(i);return;}
    }
    void pause(boolean p){
        if(song==null)return;
        if(!p&&audio.requestAudioFocus(focus)!=AudioManager.AUDIOFOCUS_REQUEST_GRANTED){message("暂时无法获取音频焦点");return;}
        song.paused=p;play.setText(p?"播放":"暂停");status.setText(p?"已暂停":"正在播放");
        if(!PHONE)getWindow().setFlags(p?0:128,128);syncPlayer();
    }
    void start(int at){
        if(audio.requestAudioFocus(focus)!=AudioManager.AUDIOFOCUS_REQUEST_GRANTED){message("暂时无法获取音频焦点");return;}
        if(song!=null)song.cancel();
        index=at;playingFile=queue.get(index);
        title.setText(playingFile.substring(0,playingFile.lastIndexOf('.')));
        status.setText("读取音轨…");source.setText("正在解析 "+Library.ext(playingFile).toUpperCase(Locale.ROOT));format.setText("");
        bar.setProgress(0);play.setText("暂停");sleeve.cover(null);
        song=new Engine(this,queueLib,playingDir+playingFile);repaint();if(!PHONE)getWindow().addFlags(128);syncPlayer();player.execute(song);
    }
    void post(Engine job,Runnable action){runOnUiThread(()->{if(song==job&&!isDestroyed())action.run();});}
    void playing(String src,String out,byte[] image){
        status.setText((song.paused?"已暂停":"正在播放")+"    /    "+(index+1)+"  ·  "+queue.size());
        source.setText("音源   "+src);format.setText("输出   "+out);sleeve.cover(image);syncPlayer();
        if(sleeve.bitmap==null&&art!=null){
            Engine job=song;String artwork=playingDir+art;
            browser.execute(()->{try{byte[] data=job.library.cover(artwork);post(job,()->sleeve.cover(data));}catch(Exception ignored){}});
        }
    }
    void finished(String error){
        song=null;
        if(error==null){
            if(repeat==2){start(index);return;}
            if(repeat==3&&queue.size()>1){start((index+1+new Random().nextInt(queue.size()-1))%queue.size());return;}
            if(index+1<queue.size()||repeat!=0){step(1);return;}
        }
        audio.abandonAudioFocusRequest(focus);getWindow().clearFlags(128);
        status.setText(error==null?"播放结束":"播放失败");play.setText("播放");syncPlayer();
        if(error!=null){source.setText(error);format.setText("确认键重试或选择下一首");message(error);}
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
    protected void onStop(){super.onStop();if(!PHONE&&song!=null)pause(true);}
    protected void onDestroy(){
        epoch++;if(song!=null)song.cancel();song=null;MusicService.refresh(this);timer.removeCallbacksAndMessages(null);browser.shutdownNow();player.shutdown();
        audio.abandonAudioFocusRequest(focus);super.onDestroy();
    }
}
