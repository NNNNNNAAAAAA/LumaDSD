package net.lumadsd.tv;

import android.app.AlertDialog;
import android.widget.*;
import android.util.AtomicFile;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import org.json.JSONObject;

final class TimingSync {
    private static final String ACCOUNT="timingDav", AUTO="timingAuto";
    private static final String DEFAULT="https://dav.jianguoyun.com/dav/";
    private final Main m;
    private final Lyrics lyrics;
    private final ExecutorService serial=Executors.newSingleThreadExecutor();
    private volatile int generation;
    private volatile TimingDav active;
    private String last="";
    String input="";
    private int version;
    private Song item;
    private Lrc displayed;
    private volatile TimingDav transfer;

    TimingSync(Lyrics lyrics){this.lyrics=lyrics;m=lyrics.m;}
    String status(){
        if(!m.prefs.contains(ACCOUNT))return "仅本机";
        if(!auto())return "已暂停";
        return last.isEmpty()?"已开启":last;
    }
    private boolean auto(){return m.prefs.getBoolean(AUTO,false)&&m.prefs.contains(ACCOUNT);}
    void open(){
        if(!m.prefs.contains(ACCOUNT)){configure();return;}
        new LumaDialog(m).setTitle("逐字时间轴 · WebDAV")
            .setItems(new String[]{"同步当前歌曲",auto()?"暂停自动同步":"开启自动同步","重新配置","断开连接（保留缓存）"},(d,i)->{
                if(i==0){start(true);return;}
                if(i==2){configure();return;}
                cancel();
                if(i==3){
                    m.prefs.edit().remove(ACCOUNT).remove(AUTO).apply();
                    m.message("已移除本机授权，云端文件保留");return;
                }
                boolean on=!auto();
                m.prefs.edit().putBoolean(AUTO,on).apply();
                if(on)start(false);
                m.message(on?"已开启自动同步":"已暂停自动同步");
            }).setNegativeButton("返回",null).show();
    }
    private void configure(){
        LinearLayout form=m.line(true);int p=m.px(16);form.setPadding(p,0,p,0);
        ScrollView scroll=new ScrollView(m);scroll.addView(form);
        TextView hint=m.text("坚果云请使用第三方应用密码。连接后按播放自动同步到 LumaTiming 文件夹，仅含时间点、字的位置和匹配摘要。不会上传音乐或歌词正文。",13,Main.MUTED);
        hint.setSingleLine(false);m.add(form,hint,-1,-2,0);
        EditText url=m.input(form,"WebDAV HTTPS 地址",DEFAULT,false);
        EditText login=m.input(form,"账号 / 邮箱","",false);
        EditText pass=m.input(form,"应用密码","",true);
        for(EditText t:new EditText[]{url,login,pass})t.setSaveEnabled(false);
        AlertDialog dlg=new LumaDialog(m).setTitle("跟唱同步 · WebDAV").setView(scroll)
            .setNegativeButton("取消",null).setPositiveButton("验证并开启",null).create();
        dlg.show();
        dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            String address=url.getText().toString().trim(),user=login.getText().toString().trim();
            String secret=pass.getText().toString();
            try{MediaServer.endpoint(address);}catch(IOException e){url.setError("请填写 HTTPS 地址，不带账号和参数");return;}
            if(user.isEmpty()||user.contains(":")){login.setError("请检查账号");return;}
            if(secret.isEmpty()){pass.setError("请填写应用密码");return;}
            pass.setText("");dlg.dismiss();cancel();
            int g=generation;
            m.message("正在验证 WebDAV…");
            serial.execute(()->{
                try{
                    JSONObject account=new JSONObject().put("url",address).put("user",user).put("pass",secret);
                    connect(account,g).check();
                    String cipher=Library.crypt(account.toString(),true);
                    m.runOnUiThread(()->{
                        if(g!=generation||m.isDestroyed())return;
                        m.prefs.edit().putString(ACCOUNT,cipher).putBoolean(AUTO,true).apply();
                        m.message("WebDAV 已连接，按播放自动同步");start(false);
                    });
                }catch(Exception e){report(g,"验证失败，请检查地址、应用密码及目录权限",true);}
                finally{active=null;}
            });
        });
    }
    private TimingDav connect(JSONObject account,int g)throws Exception{
        TimingDav dav=new TimingDav(MediaServer.client,MediaServer.endpoint(account.getString("url")),
                account.getString("user"),account.getString("pass"));
        active=dav;
        if(g!=generation){dav.close();throw new IOException();}
        return dav;
    }
    private void cancel(){
        generation++;last="";
        TimingDav dav=active;if(dav!=null)dav.close();
    }
    void close(){cancel();files.shutdown();serial.shutdownNow();}
    private void report(int g,String text,boolean manual){
        m.runOnUiThread(()->{
            if(generation!=g||m.isDestroyed())return;
            last=text;if(manual)m.message(text);
        });
    }
    void displayed(Engine job,Song song,int v,Lrc parsed,String text){
        TimingDav prior=transfer;if(prior!=null)prior.close();
        item=song;version=v;displayed=parsed;input=text;
        if(parsed.timed&&parsed.lines.size()>1){
            int g=generation;
            m.timer.postDelayed(()->{
                if(g==generation&&m.song==job&&lyrics.lrc==parsed)start(false);
            },700);
        }
    }
    private void start(boolean manual){
        Engine job=m.song;Song song=item;Lrc target=displayed;
        int v=version,g=generation;
        if(job==null||target==null||target!=lyrics.lrc||!lyrics.valid(job,song,v)||
                !target.timed||target.lines.size()<2){
            if(manual)m.message("请先播放带时间轴歌词的歌曲");return;
        }
        String cipher=(manual||auto())?m.prefs.getString(ACCOUNT,""):"";
        boolean withAi=lyrics.ai!=null;
        String raw=input,title=song.title,artist=song.artist;
        long duration=job.duration,origin=lyrics.origin;
        serial.execute(()->{
            if(g!=generation||!lyrics.valid(job,song,v))return;
            try{
                TimingMap map=new TimingMap(title,artist,duration,origin,Lrc.parse(raw));
                File file=new File(new File(m.getNoBackupFilesDir(),"timing"),map.name);
                AtomicFile local=new AtomicFile(file);
                byte[] data=map.encode();
                if(data!=null)save(local,data);
                else if(file.exists()&&file.length()<=TimingMap.LIMIT){
                    try{
                        byte[] cached=local.readFully();
                        apply(job,song,v,target,map.decode(cached),"本机");data=cached;
                    }catch(IOException ignored){}
                }
                if(cipher.isEmpty()||g!=generation||!lyrics.valid(job,song,v))return;
                TimingDav dav=connect(new JSONObject(Library.crypt(cipher,false)),g);
                transfer=dav;
                if(!lyrics.valid(job,song,v))return;
                byte[] remote=dav.get(map.name);
                if(remote==null&&data!=null){
                    if(g!=generation||!lyrics.valid(job,song,v))return;
                    if(dav.create(map.name,data)){
                        report(g,"已上传 "+data.length+" B",manual);return;
                    }
                    remote=dav.get(map.name);
                }
                if(remote==null){if(!withAi)report(g,"暂无逐字时间轴",manual);return;}
                Map<Integer,TreeMap<Long,Integer>> rows=map.decode(remote);
                if(g!=generation||!lyrics.valid(job,song,v))return;
                if(data==null)save(local,remote);
                if(!Arrays.equals(data,remote))apply(job,song,v,target,rows,"WebDAV");
                report(g,"已同步 "+remote.length+" B",manual);
            }catch(Exception e){
                if(!cipher.isEmpty()&&lyrics.valid(job,song,v))report(g,"同步失败，下次播放重试",manual);
            }finally{transfer=null;active=null;}
        });
        if(withAi)lyrics.ai.cache.exchange(manual);
    }
    private void apply(Engine job,Song song,int v,Lrc target,Map<Integer,TreeMap<Long,Integer>> rows,String label){
        m.post(job,()->{
            if(lyrics.lrc!=target||!lyrics.valid(job,song,v))return;
            if(TimingMap.apply(target,rows,lyrics.current)){
                if(lyrics.ai!=null)lyrics.ai.originalsChanged();
                lyrics.source+=" · "+label;lyrics.refreshLabel();
            }
        });
    }
    // AI estimates use a distinct filename and digest domain. Older players will
    // never mistake them for original enhanced lyrics. File I/O is off the PCM thread.
    private final ExecutorService files=Executors.newSingleThreadExecutor();
    final class Analysis {
        private final AiSinger owner;
        private final Map<Integer,TreeMap<Long,Integer>> rows=new TreeMap<>();
        private TimingMap map;
        private AtomicFile file;
        private boolean dirty;
        private final Runnable flush=()->{if(dirty)exchange(false);};
        Analysis(AiSinger owner,Song song,long duration,long origin,String text){
            this.owner=owner;
            String title=song.title,artist=song.artist;
            files.execute(()->{
                try{
                    map=new TimingMap(title,artist,duration,origin,Lrc.parse(text),true);
                    File path=new File(new File(m.getNoBackupFilesDir(),"timing"),map.name);
                    file=new AtomicFile(path);
                    if(path.exists()&&path.length()<=TimingMap.LIMIT){
                        rows.putAll(map.decode(file.readFully()));
                        owner.restore(new TreeMap<>(rows));
                    }
                }catch(IOException ignored){}
            });
        }
        void remember(int i,TreeMap<Long,Integer> spans){
            files.execute(()->{
                if(map==null)return;
                rows.put(i,spans);
                persist();
            });
            if(!dirty)m.timer.postDelayed(flush,45000);
            dirty=true;
        }
        private void persist(){
            try{
                byte[] data=map.encode(rows);
                if(data!=null)save(file,data);
            }catch(IOException ignored){}
        }
        void finish(){
            m.timer.removeCallbacks(flush);
            if(dirty)exchange(false);
        }
        void exchange(boolean manual){
            if(!manual&&!auto())return;
            String cipher=m.prefs.getString(ACCOUNT,"");
            if(cipher.isEmpty())return;
            int g=generation;
            dirty=false;m.timer.removeCallbacks(flush);
            files.execute(()->{
                if(map==null||g!=generation||serial.isShutdown())return;
                Map<Integer,TreeMap<Long,Integer>> snapshot=new TreeMap<>(rows);
                try{serial.execute(()->{
                    if(g!=generation)return;
                    try{
                        TimingDav dav=connect(new JSONObject(Library.crypt(cipher,false)),g);
                        int before=snapshot.size();
                        dav.merge(map,snapshot);
                        if(g!=generation)return;
                        if(snapshot.size()>before){
                            files.execute(()->{
                                if(g!=generation)return;
                                for(Map.Entry<Integer,TreeMap<Long,Integer>> row:snapshot.entrySet())
                                    rows.putIfAbsent(row.getKey(),row.getValue());
                                persist();
                                owner.restore(new TreeMap<>(rows));
                            });
                        }
                        if(!snapshot.isEmpty())report(g,"AI 已同步 "+snapshot.size()+" 句",manual);
                        else if(manual)report(g,"暂无 AI 时间轴",true);
                    }catch(Exception e){report(g,"AI 同步失败，下次播放重试",manual);}
                    finally{active=null;}
                });}catch(RejectedExecutionException ignored){}
            });
        }
    }
    private static void save(AtomicFile file,byte[] data)throws IOException{
        FileOutputStream out=file.startWrite();
        try{out.write(data);file.finishWrite(out);}
        catch(IOException e){file.failWrite(out);throw e;}
    }
}
