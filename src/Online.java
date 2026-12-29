package net.lumadsd.tv;

import android.app.*;
import android.content.*;
import android.database.*;
import android.database.sqlite.*;
import android.net.Uri;
import android.view.*;
import android.widget.*;
import java.util.*;
import java.util.concurrent.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import org.json.*;

/** Source configuration and playback descriptors never become song paths or share credentials. */
final class Online {
    static boolean is(String id){return id.startsWith("web-");}
    private final Main m;
    private final SharedPreferences prefs;
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private volatile boolean closed;
    private final SQLiteOpenHelper store;
    private String replacing;
    interface LinkReader{String get(String url)throws Exception;}
    interface AudioOpener{WebAudio open(String url,WebAudio.Access access,WebAudio.Session session)throws IOException;}
    private final AudioOpener opener;
    private final LinkReader download;
    Online(Main m){this(m,url->SourceDownload.fetch(url,SourceFormat.LIMIT));}
    Online(Main m,LinkReader reader){this(m,reader,WebAudio::new);}
    Online(Main m,LinkReader reader,AudioOpener opener){
        this.opener=opener;
        this.m=m;download=reader;
        prefs=m.getSharedPreferences("sources",0);
        store=new SQLiteOpenHelper(m.getApplicationContext(),"sources.db",null,1){
            public void onCreate(SQLiteDatabase d){
                d.execSQL("CREATE TABLE payload(source TEXT, path TEXT, data TEXT, PRIMARY KEY(source,path))");
            }
            public void onUpgrade(SQLiteDatabase d,int old,int now){}
        };
    }
    void close(){closed=true;foreground(false);notices.clear();feedWorker.shutdownNow();worker.shutdownNow();store.close();}
    private static final String[] FEED_KEYS={"feed.","digest.","version.","checked.","pending.","unlock.","locked."};
    private final ExecutorService feedWorker=Executors.newSingleThreadExecutor();
    private final Set<String> checking=new HashSet<>(); // main thread only
    private final Map<String,FeedNotice> notices=new LinkedHashMap<>();
    private boolean applying;
    boolean applyingUpdate(){return applying;}
    private volatile boolean activeFeeds;
    private final Runnable scanFeeds=new Runnable(){
        public void run(){
            if(closed||!m.resumed)return;
            long now=System.currentTimeMillis();
            for(String key:prefs.getAll().keySet()){
                if(!key.startsWith("feed."))continue;
                String id=key.substring(5);
                if(enabled(id)&&SourceFeed.due(now,prefs.getLong("checked."+id,0)))checkFeed(id,false);
            }
            m.timer.postDelayed(this,3600000L);
        }
    };
    void foreground(boolean active){
        activeFeeds=active;
        m.timer.removeCallbacks(scanFeeds);
        if(active)m.timer.postDelayed(scanFeeds,6500);
    }
    private static void forgetFeed(SharedPreferences.Editor edit,String id){
        for(String key:FEED_KEYS)edit.remove(key+id);
    }
    private boolean subscribed(String id){return id!=null&&prefs.contains("feed."+id);}
    private String feedLabel(String id){
        if(!subscribed(id))return "";
        String version=prefs.getString("version."+id,"");
        String state=prefs.getBoolean("locked."+id,false)?"待解锁":
            prefs.getBoolean("pending."+id,false)?"有更新":prefs.contains("unlock."+id)?"已加密":"已订阅";
        return state+(version.isEmpty()?"":" · "+version);
    }
    void feedMenu(String id){
        if(!subscribed(id)){link(id);return;}
        m.shelf.select("音源订阅 · "+feedLabel(id),new String[]{
                prefs.getBoolean("locked."+id,false)?"输入密码并检查更新":"立即检查更新","更换订阅链接","取消订阅并保留音源"},i->{
            if(i==0){checkFeed(id,true);return;}
            if(i==1){link(id);return;}
            SharedPreferences.Editor edit=prefs.edit();
            forgetFeed(edit,id);edit.apply();m.message("已取消订阅，当前音源仍可使用");open();
        });
    }
    private boolean current(String id,String revision,String feed){
        return !closed&&prefs.contains(id)&&revision.equals(prefs.getString("rev."+id,""))&&
            Objects.equals(feed,prefs.getString("feed."+id,null));
    }
    void checkFeed(String id,boolean manual){
        String feed=prefs.getString("feed."+id,null),revision=prefs.getString("rev."+id,"");
        if(closed||feed==null)return;
        if(!enabled(id)){if(manual)m.message("请先启用音源");return;}
        FeedNotice queued=notices.get(id);
        if(!manual&&queued!=null&&queued.valid())return;
        if(!checking.add(id)){if(manual)m.message("正在检查此音源");return;}
        notices.remove(id);
        if(manual)m.message("正在检查音源更新…");
        feedWorker.execute(()->{
            try{
                if((!manual&&!activeFeeds)||!current(id,revision,feed)||!enabled(id))return;
                String wire=download.get(Library.crypt(feed,false));
                String wrapped=prefs.getString("unlock."+id,null);
                if(!SourceEnvelope.locked(wire)){
                    if(wrapped!=null)throw new SourceEnvelope.Problem("加密订阅返回了明文，已保留当前音源");
                    compareFeed(id,revision,feed,manual,wire,null);
                    return;
                }
                SourceEnvelope box=new SourceEnvelope(wire);
                String plain=null;
                if(wrapped!=null){
                    try{plain=box.reopen(Library.crypt(wrapped,false));}
                    catch(Exception changed){/* A rotated file key requires explicit consent. */}
                }
                if(plain!=null){compareFeed(id,revision,feed,manual,plain,wrapped);return;}
                post(()->{
                    if(!current(id,revision,feed)||!enabled(id))return;
                    prefs.edit().putBoolean("locked."+id,true).remove("pending."+id).remove("checked."+id).apply();
                    FeedNotice notice=new FeedNotice(id,revision,feed,box,null,null,null);
                    if(manual&&m.resumed){
                        acknowledged(Collections.singletonList(notice));
                        unlock(box,notice.name(),(raw,key)->compareFeed(id,revision,feed,true,raw,key));
                    }else notices.put(id,notice);
                });
            }catch(Exception|StackOverflowError failure){
                post(()->{
                    if(!current(id,revision,feed))return;
                    // Retry a transient failure in one hour, not on every activity resume.
                    prefs.edit().putLong("checked."+id,System.currentTimeMillis()-SourceFeed.DAY+3600000L).apply();
                    if(manual)m.message(failure instanceof SourceDownload.ShareProblem||failure instanceof SourceEnvelope.Problem?
                        failure.getMessage():"检查失败，已保留当前音源");
                });
            }finally{post(()->{checking.remove(id);m.updates.prompt();});}
        });
    }
    private void compareFeed(String id,String revision,String feed,boolean manual,String raw,String wrapped)throws Exception{
        if(!current(id,revision,feed)||!enabled(id))return;
        String hash=SourceFeed.digest(raw),version=SourceFeed.version(raw);
        boolean changed=!hash.equals(prefs.getString("digest."+id,""));
        String previous=prefs.getString("version."+id,"");
        boolean older=changed&&SourceFeed.older(previous,version);
        JSONObject update=changed&&!older?SourceFormat.parse(raw):null;
        boolean playlist="歌单".equals(prefs.getString("kind."+id,""));
        if(update!=null&&playlist!=update.has("tracks"))throw new IOException();
        if(!changed&&wrapped!=null&&!prefs.getBoolean("protected."+id,false))
            protectExisting(id,revision,feed);
        post(()->{
            if(!current(id,revision,feed)||!enabled(id))return;
            SharedPreferences.Editor edit=prefs.edit().putBoolean("pending."+id,update!=null);
            // Until the dialog is shown a cold start must be allowed to rediscover the change.
            if(update==null)edit.putLong("checked."+id,System.currentTimeMillis());
            else edit.remove("checked."+id);
            if(!changed&&wrapped!=null)edit.putString("unlock."+id,wrapped).remove("locked."+id);
            edit.apply();
            if(update==null){
                if(manual&&m.resumed)m.message(older?"远端版本较旧，已保留当前版本":
                    wrapped!=null?"已解锁，当前音源已是最新版本":"已是最新内容");
                return;
            }
            String change=previous.isEmpty()||version.isEmpty()||version.equals(previous)?
                "内容已变化":previous+" → "+version;
            FeedNotice notice=new FeedNotice(id,revision,feed,null,raw,wrapped,change);
            if(manual&&m.resumed)showUpdates(Collections.singletonList(notice),true);
            else{notices.put(id,notice);m.updates.prompt();}
        });
    }

    // Keep only the verified download in memory. Revalidate the binding before showing or applying it.
    private final class FeedNotice {
        final String id,revision,feed,raw,wrapped,change;
        final SourceEnvelope box;
        FeedNotice(String id,String revision,String feed,SourceEnvelope box,String raw,String wrapped,String change){
            this.id=id;this.revision=revision;this.feed=feed;this.box=box;
            this.raw=raw;this.wrapped=wrapped;this.change=change;
        }
        String name(){return prefs.getString(id,"");}
        boolean valid(){return enabled(id)&&current(id,revision,feed);}
        boolean playing(){return m.song!=null&&id.equals(m.song.item.id);}
    }
    private void acknowledged(List<FeedNotice> items){
        SharedPreferences.Editor edit=prefs.edit();
        long now=System.currentTimeMillis();
        for(FeedNotice f:items){notices.remove(f.id);edit.putLong("checked."+f.id,now);}
        edit.apply();
    }
    void showPending(){
        if(closed||!checking.isEmpty()||notices.isEmpty())return;
        List<FeedNotice> ready=new ArrayList<>(),locked=new ArrayList<>();
        notices.values().removeIf(f->!f.valid());
        for(FeedNotice f:notices.values())(f.box==null?ready:locked).add(f);
        if(!ready.isEmpty())showUpdates(ready,false);
        else if(!locked.isEmpty()){
            List<String> names=new ArrayList<>();
            for(FeedNotice f:locked)names.add(f.name());
            new LumaDialog(m).setTitle("音源订阅需要密码")
                .setMessage(String.join("、",names)+"\n解锁后才能检查更新。选择稍后可继续使用当前版本。")
                .setNegativeButton("稍后",null).setPositiveButton("输入密码",(d,i)->unlockNotices(locked)).show();
            acknowledged(locked);
        }
    }
    private void unlockNotices(List<FeedNotice> items){
        passwordDialog("解锁音源 · "+items.get(0).name(),"密码仅在此设备上使用。同一密码可解锁本批多个音源。",
            chars->{
                List<Job> jobs=new ArrayList<>();
                for(FeedNotice f:items){
                    if(!f.valid())continue;
                    try{
                        SourceEnvelope.Opened opened=f.box.unlock(chars);
                        String raw=opened.text,wrapped=Library.crypt(opened.key,true);
                        jobs.add(()->compareFeed(f.id,f.revision,f.feed,false,raw,wrapped));
                    }catch(SourceEnvelope.Problem e){if(jobs.isEmpty())throw e;}
                }
                return ()->{
                    if(jobs.size()<items.size())m.message("部分音源未解锁，可在音源管理中单独输入密码");
                    applying=true;
                    worker.execute(()->{
                        try{
                            for(Job job:jobs)try{job.run();}
                            catch(Exception|StackOverflowError e){post(()->m.message("音源格式异常，已保留原音源"));}
                        }finally{post(this::finishedUpdates);}
                    });
                };
            },null,null);
    }
    private void showUpdates(List<FeedNotice> items,boolean manual){
        FeedNotice first=items.get(0);
        if(items.size()==1){
            String info=first.change+"\n"+("歌单".equals(prefs.getString("kind."+first.id,""))?
                "确认后将替换当前歌单。":"确认后将检测新脚本并重新授权。")+
                (first.playing()?"\n更新会停止该音源的当前播放。":"");
            new LumaDialog(m).setTitle("音源有更新 · "+first.name()).setMessage(info)
                .setNegativeButton("稍后",null).setPositiveButton(manual?"确认更新":"立即更新",
                    (d,i)->applyUpdates(items)).show();
        }else{
            String[] labels=new String[items.size()];
            boolean[] selected=new boolean[items.size()];
            for(int i=0;i<items.size();i++){
                FeedNotice f=items.get(i);
                labels[i]=f.name()+" · "+f.change+(f.playing()?"\n更新会停止当前播放":"");
                selected[i]=!f.playing();
            }
            AlertDialog dialog=new LumaDialog(m).setTitle(items.size()+" 个音源有更新")
                .setMultiChoiceItems(labels,selected,(d,i,on)->selected[i]=on)
                .setNegativeButton("稍后",null).setPositiveButton("立即更新",null).show();
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
                List<FeedNotice> chosen=new ArrayList<>();
                for(int i=0;i<selected.length;i++)if(selected[i])chosen.add(items.get(i));
                if(chosen.isEmpty()){m.message("请至少选择一个音源");return;}
                dialog.dismiss();applyUpdates(chosen);
            });
        }
        acknowledged(items);
    }
    private void finishedUpdates(){applying=false;m.updates.prompt();}
    private void applyUpdates(List<FeedNotice> items){
        if(applying){m.message("正在更新音源");return;}
        applying=true;
        worker.execute(()->{
            List<FeedNotice> done=new ArrayList<>();
            for(FeedNotice f:items){
                if(!f.valid())continue;
                try{
                    install(f.id,SourceFormat.parse(f.raw),f.raw,f.feed,f.revision,f.feed,f.wrapped,true);
                    if(!f.revision.equals(prefs.getString("rev."+f.id,"")))done.add(f);
                }catch(Exception|StackOverflowError e){/* Keep this source and continue with the rest. */}
            }
            post(()->{
                for(FeedNotice f:done)stop(f.id,false);
                if(!done.isEmpty())m.sources.refresh();
                if(done.isEmpty())m.message("更新未完成，已保留原音源");
                else if(items.size()==1)m.message(items.get(0).name()+" 已更新");
                else m.message("已更新 "+done.size()+" / "+items.size()+" 个音源"+
                    (done.size()<items.size()?"，其余保留原版本":""));
                finishedUpdates();
            });
        });
    }

    private void post(Runnable action){m.runOnUiThread(()->{if(!closed&&!m.isFinishing())action.run();});}
    private interface Job{void run()throws Exception;}
    private void run(String error,Job job){
        run(error,null,job);
    }
    private void run(String error,SourceStrip.Page page,Job job){
        worker.execute(()->{
            try{job.run();}
            catch(Exception|StackOverflowError e){post(()->{
                if(page==null)m.message(e instanceof SourceEnvelope.Problem?e.getMessage():error);
                else page.show(new String[]{error+" · 点此重试"},n->{
                    page.loading();run(error,page,job);
                });
            });}
        });
    }
    void labels(Map<String,String> labels){
        for(String id:prefs.getAll().keySet())if(is(id))labels.put(id,prefs.getString(id,""));
    }
    private static final String PRIVATE_ROOT="LUMA-PRIVATE:";
    private void protectExisting(String id,String revision,String feed)throws Exception{
        if(!current(id,revision,feed)||prefs.getBoolean("protected."+id,false))return;
        JSONObject data=read(id,"");
        if(!current(id,revision,feed))return;
        save(id,"",data,true);
        prefs.edit().putBoolean("protected."+id,true).apply();
    }
    private void save(String id,String path,JSONObject value)throws Exception{
        save(id,path,value,path.isEmpty()&&prefs.getBoolean("protected."+id,false));
    }
    private void save(String id,String path,JSONObject value,boolean protect)throws Exception{
        String raw=value.toString();
        if(raw==null||raw.length()>600000)throw new IOException();
        if(protect)raw=PRIVATE_ROOT+Library.crypt(raw,true);
        store.getWritableDatabase().execSQL("INSERT OR REPLACE INTO payload VALUES(?,?,?)",
                new Object[]{id,path,raw});
    }
    private JSONObject read(String id,String path)throws Exception{
        try(Cursor c=store.getReadableDatabase().rawQuery("SELECT data FROM payload WHERE source=? AND path=?",new String[]{id,path})){
            if(!c.moveToFirst())throw new IOException();
            String raw=c.getString(0);
            if(raw.startsWith(PRIVATE_ROOT))raw=Library.crypt(raw.substring(PRIVATE_ROOT.length()),false);
            return new JSONObject(raw);
        }
    }
    boolean enabled(String id){return prefs.contains(id)&&!prefs.getBoolean("off."+id,false);}
    LyricSources.Target lyricTarget(Song song){
        if(!is(song.id)||!isLx(song.id))return null;
        try{
            JSONObject row=read(song.id,song.path);
            if(!song.path.equals(SourceFormat.path(row)))return null;
            return LyricSources.Target.from(row);
        }catch(Exception ignored){return null;}
    }
    boolean allowAll(){return m.prefs.getBoolean("publicSourceAccess",false);}
    private class Grant implements WebAudio.Access{
        final String id,revision,name;
        final Set<String> added=new HashSet<>();
        final Set<String> denied=new HashSet<>();
        final Set<String> refused=ConcurrentHashMap.newKeySet();
        final WebAudio.Session network;
        volatile String problem;
        volatile boolean restricted;
        Grant(String id,String label){
            this(id,label,new WebAudio.Session());
        }
        Grant(String id,String label,WebAudio.Session network){
            this.network=network;
            this.id=id;name=label;revision=id==null?"":prefs.getString("rev."+id,"");
        }
        void check()throws IOException{
            network.check();
            if(closed||Thread.currentThread().isInterrupted()||id!=null&&
                    (!enabled(id)||!revision.equals(prefs.getString("rev."+id,""))))throw new IOException();
        }
        public synchronized void allow(String host)throws IOException{
            check();
            if(refused.contains(host))throw new WebAudio.Problem("当前接口已拒绝请求或限流");
            if(allowAll())return;
            if(added.contains(host)||(id!=null&&prefs.getStringSet("hosts."+id,Collections.emptySet()).contains(host)))return;
            if(denied.contains(host)||added.size()+denied.size()>=4){restricted=true;throw new IOException();}
            CompletableFuture<Boolean> answer=new CompletableFuture<>();
            network.waiting(answer);
            post(()->{
                if(!m.resumed||answer.isDone()){answer.complete(false);return;}
                if(allowAll()){answer.complete(true);return;}
                AlertDialog dialog=new LumaDialog(m).setTitle("允许音源访问此域名？")
                    .setMessage(host+"\n\n「"+name+"」可发送搜索词和选曲信息。选「以后全部允许」后，所有音源可访问公网 HTTPS，不再逐个询问。可在设置中关闭。")
                    .setPositiveButton("允许此域名",(d,i)->answer.complete(true))
                    .setNeutralButton("以后全部允许",(d,i)->{
                        if(answer.isDone())return;
                        m.prefs.edit().putBoolean("publicSourceAccess",true).apply();
                        answer.complete(true);
                    })
                    .setNegativeButton("拒绝",null).setOnDismissListener(d->answer.complete(false)).show();
                answer.thenRun(()->post(()->dialog.dismiss()));
            });
            boolean ok=false;
            try{ok=answer.get(30,TimeUnit.SECONDS);}catch(Exception ignored){}
            finally{answer.complete(false);}
            check();
            if(!ok){denied.add(host);throw new WebAudio.Problem("未授权域名，请在前台重试");}
            if(allowAll())return;
            added.add(host);
            if(id!=null){
                Set<String> hosts=new HashSet<>(prefs.getStringSet("hosts."+id,Collections.emptySet()));
                hosts.add(host);prefs.edit().putStringSet("hosts."+id,hosts).apply();
            }
        }
        JSONObject call(JSONObject data,JSONObject args)throws Exception{
            check();
            problem=null;
            try{
                JSONObject result=PluginService.run(m,data.getString("script"),args.put("name",name),raw->{
                    JSONObject request=null;
                    try{request=new JSONObject(raw);return WebAudio.request(request,this,320*1024,network);}
                    catch(Exception ex){
                        if(ex instanceof WebAudio.Problem){
                            int status=((WebAudio.Problem)ex).httpStatus;
                            if(status==401||status==403||status==429){
                                try{refused.add(WebAudio.url(request.getString("url")).host());}
                                catch(Exception invalid){restricted=true;}
                            }
                        }
                        problem=WebAudio.failure(ex,false);return null;
                    }
                    catch(StackOverflowError ex){return null;}
                });
                check();return result;
            }catch(IOException ex){
                check();
                if(problem!=null)throw new WebAudio.Problem(problem);
                throw ex;
            }
        }
    }
    private final SourceHealth health=new SourceHealth();
    // Work on a snapshot. No library paths, credentials or file metadata go to the plugin.
    private Library.Pick preferred(String id,String path,WebAudio.Session session)throws Exception{
        if(!isLx(id)||!m.prefs.getBoolean("preferLibrary",true))return null;
        session.check();
        JSONObject meta=read(id,path).optJSONObject("musicInfo");
        if(meta==null)return null;
        long ms=meta.optLong("duration")*1000;
        String title=meta.optString("name"),artist=meta.optString("singer"),album=meta.optString("albumName");
        if(ms<=30000||ms>86400000||title.isEmpty()||artist.isEmpty()||album.isEmpty())return null;
        JSONArray entries=new JSONArray(m.prefs.getString("catalog","[]"));
        Map<String,Catalog.Entry> roots=new HashMap<>();
        for(int i=0;i<entries.length();i++){
            Catalog.Entry e=new Catalog.Entry(entries.getJSONObject(i));
            if(!e.groupOnly())roots.put(e.id,e);
        }
        List<Song> rows=m.shelf.db.query("WHERE (m.scan>0 OR m.lib=?) AND m.title=? COLLATE NOCASE LIMIT 100",
                Index.OFF,title.trim());
        Song best=null;
        int score=0;
        for(Song s:rows){
            if(!Recording.matches(s,title,artist,album,ms))continue;
            Catalog.Entry e=roots.get(s.id);
            boolean offline=Index.OFF.equals(s.id);
            if(!offline&&(e==null||!s.path.startsWith(e.root)||!e.local()&&!e.address.contains("/")))continue;
            int rank=(offline||e.local()?10:1)+(s.cue?0:1);
            if(rank>score){best=s;score=rank;}
        }
        session.check();
        if(best==null||!isLx(id))return null;
        Library lib=Index.OFF.equals(best.id)?new Library("local","","",m.shelf.downloads):m.shelf.source(roots.get(best.id));
        return new Library.Pick(lib,best,ms);
    }
    boolean current(WebAudio.NoLossless option,Song item){
        return option.id.equals(item.id)&&option.path.equals(item.path)&&enabled(item.id)&&
            option.revision.equals(prefs.getString("rev."+item.id,""));
    }
    private final class Resolution {
        final Grant grant;
        final JSONObject data,item;
        final String quality,original,path;
        final boolean losslessFirst;
        final Set<String> blocked=new HashSet<>();
        String current;
        boolean routed;
        final WebAudio.NoLossless once;
        final LinkedHashSet<String> skip=new LinkedHashSet<>();
        String used="",reason="";
        boolean retried;
        Resolution(Grant grant,JSONObject data,JSONObject item,String path,WebAudio.NoLossless once){
            this.grant=grant;this.data=data;this.item=item;this.path=path;this.once=once;
            quality=once!=null?once.level:prefs.getString("quality."+grant.id,"");original=item.optString("source");
            losslessFirst="LX".equals(data.optString("kind"))&&data.optBoolean("losslessFirst");
            startLevel(quality);
        }
        String service(){
            return losslessFirst?grant.revision+"."+(current.isEmpty()?"flac":current):grant.revision;
        }
        void startLevel(String level){
            current=level;retried=false;used="";reason="";
            long now=android.os.SystemClock.elapsedRealtime();
            skip.clear();skip.addAll(blocked);
            skip.addAll(health.paused(grant.revision,now));
            if(losslessFirst)skip.addAll(health.paused(service(),now));
            if(skip.contains(original))reason="首选平台暂缓请求";
        }
        boolean automatic(){return routed&&quality.isEmpty()&&losslessFirst;}
        String nextLevel(){
            if(!automatic()||grant.restricted||!grant.denied.isEmpty())return "";
            JSONObject sources=data.optJSONObject("sources");
            JSONArray levels=sources==null?null:sources.optJSONArray(original);
            if(levels==null||"128k".equals(current))return "";
            boolean low=false;
            for(int i=0;i<levels.length();i++){
                String q=levels.optString(i);
                if(current.isEmpty()&&"320k".equals(q))return q;
                if("128k".equals(q))low=true;
            }
            return low?"128k":"";
        }
        String standardLevel(String platform){
            if(!"LX".equals(data.optString("kind"))||!Arrays.asList("","flac","flac24bit").contains(quality))return "";
            JSONObject sources=data.optJSONObject("sources");
            JSONArray levels=sources==null?null:sources.optJSONArray(platform);
            if(levels==null)return "";
            boolean lossless=false;
            String level="";
            for(int i=0;i<levels.length();i++){
                String q=levels.optString(i);
                if("flac".equals(q)||"flac24bit".equals(q))lossless=true;
                if("320k".equals(q)||"128k".equals(q)&&level.isEmpty())level=q;
            }
            return lossless?level:"";
        }
        String resolve(String only)throws Exception{
            grant.check();
            JSONObject route=new JSONObject().put("only",only).put("skip",new JSONArray(skip));
            JSONObject args=new JSONObject().put("op","resolve").put("item",item)
                .put("quality",current).put("route",route);
            JSONObject reply=grant.call(data,args);
            JSONArray events=reply.optJSONArray("events");
            routed=events!=null;
            String selected="";
            String level="";
            if(events!=null)for(int i=0;i<Math.min(4,events.length());i++){
                JSONArray event=events.optJSONArray(i);
                if(event==null)continue;
                String platform=event.optString(0),state=event.optString(1);
                if(!SourceHealth.PLATFORMS.contains(platform))continue;
                if("ok".equals(state)){selected=platform;continue;}
                if(!Arrays.asList("denied","limited","miss","offline").contains(state))continue;
                // A miss from a lossless-only fallback must not mask a network outage.
                if("miss".equals(state)&&level.isEmpty()){
                    String candidate=standardLevel(platform);
                    if(!candidate.isEmpty()&&candidate.equals(standardLevel(original)))level=candidate;
                }
                skip.add(platform);
                if("limited".equals(state)||"denied".equals(state))blocked.add(platform);
                health.result("limited".equals(state)?grant.revision:service(),platform,state,android.os.SystemClock.elapsedRealtime());
                if(reason.isEmpty())reason="limited".equals(state)?"首选接口限流":
                    "offline".equals(state)?"首选接口请求失败":"denied".equals(state)?"首选接口拒绝访问":"首选平台无可用版本";
            }
            switch(reply.optString("error")){
                case "quality":throw new WebAudio.Problem("此曲目没有所选音质，请改用自动音质");
                case "headers":throw new WebAudio.Problem("该来源需要额外请求头，暂不支持");
                case "unavailable":
                    if(!automatic()&&only.isEmpty()&&!level.isEmpty()&&grant.denied.isEmpty()){
                        String mode="flac24bit".equals(quality)?"高解析 / 母带":"flac".equals(quality)?"普通无损":"自动";
                        throw new WebAudio.NoLossless(mode+" · 未找到匹配的无损版本",grant.id,path,grant.revision,level);
                    }
                    if(grant.problem!=null)throw new WebAudio.Problem(grant.problem);
                    if("128k".equals(current)||"320k".equals(current))
                        throw new WebAudio.Problem("普通音质 · "+current+" 暂不可用");
                    throw new WebAudio.Problem(reason.isEmpty()?"音源没有返回可播放地址":reason+"，未找到匹配的备用无损");
            }
            if(!only.isEmpty()&&!only.equals(selected))throw new IOException();
            if(events!=null&&(selected.isEmpty()||skip.contains(selected)))throw new IOException();
            if(events!=null&&!original.equals(selected)&&reason.isEmpty())reason="已匹配备用版本";
            Object value=reply.opt("url");
            if(!(value instanceof String))throw new IOException();
            used=selected;
            return (String)value;
        }
        String renew()throws Exception{
            if(retried||used.isEmpty())throw new IOException();
            retried=true;
            return resolve(used);
        }
        WebAudio open(WebAudio.Session network)throws Exception{
            // Only initial open may change recordings. Range renewal stays on the same level and platform.
            while(true){
                try{return openLevel(network);}
                catch(IOException failure){
                    grant.check();
                    String next=nextLevel();
                    if(next.isEmpty()||failure instanceof ReadAhead.Permanent||
                            failure instanceof javax.net.ssl.SSLException||
                            failure instanceof InterruptedIOException&&!(failure instanceof java.net.SocketTimeoutException))throw failure;
                    startLevel(next);
                }
            }
        }
        WebAudio openLevel(WebAudio.Session network)throws Exception{
            String url=resolve("");
            for(int i=0;i<5;i++){
                try{
                    WebAudio web=opener.open(url,grant,network);
                    if(!used.isEmpty()){
                        health.result(service(),used,"ok",android.os.SystemClock.elapsedRealtime());
                        web.origin=SourceHealth.label(used);
                        web.reason=once==null?reason:"仅本曲请求 "+once.bitrate()+(reason.isEmpty()?"":" · "+reason);
                        if(automatic()&&!current.isEmpty()){
                            web.origin+=" · 自动降级 "+current;
                            web.reason="无损不可用，自动降级至 "+current+(reason.isEmpty()?"":" · "+reason);
                        }
                        if(!retried)web.renewal=this::renew;
                    }
                    return web;
                }catch(WebAudio.Expired expired){
                    if(used.isEmpty())throw expired;
                    String failed=used;
                    if(!retried){
                        try{
                            String fresh=renew();
                            if(!url.equals(fresh)){url=fresh;reason="播放前已刷新过期地址";continue;}
                        }catch(Exception ignored){grant.check();}
                    }
                    skip.add(failed);reason="原音频地址已失效";
                    if(skip.size()>=4)throw expired;
                    url=resolve("");
                }
            }
            throw new WebAudio.Problem("未找到可用的音频地址");
        }
    }
    Library library(String id){return library(id,null);}
    Library library(String id,WebAudio.NoLossless once){
        Library l=new Library("online","","",null);
        if(once==null)l.preferred=(path,network)->preferred(id,path,network);
        l.online=(path,network)->{
            Grant g=new Grant(id,prefs.getString(id,""),network);g.check();
            if(once!=null&&(!once.id.equals(id)||!once.path.equals(path)||!once.revision.equals(g.revision)))
                throw new WebAudio.Problem("音源已变化，请重新选择曲目");
            JSONObject data=read(id,""),item=read(id,path);
            if(MediaServer.supports(data.optString("kind"))){
                MediaServer server=MediaServer.load(data);
                return new WebAudio(MediaServer.client,server.audio(item.getString("id")),h->g.check(),network);
            }
            if(data.has("script"))return new Resolution(g,data,item,path,once).open(network);
            return new WebAudio(item.getString("url"),g,network);
        };
        return l;
    }
    String name(String id){return prefs.getString(id,"");}
    void open(){
        m.sources.refresh();
        LinearLayout box=m.line(true);
        box.setPadding(m.px(16),m.px(8),m.px(16),m.px(8));
        ScrollView scroll=new ScrollView(m);scroll.addView(box);
        AlertDialog d=new LumaDialog(m).setTitle("在线音乐").setView(scroll)
                .setNegativeButton("返回",(v,i)->m.libraries.open()).create();
        LinearLayout actions=m.line(false);m.add(box,actions,-1,44,0);
        m.add(actions,m.button("＋ 导入音源",()->{d.dismiss();importMenu(null);}),0,-1,1);
        m.gap(actions,8);
        m.add(actions,m.button("＋ 直链或电台",()->{d.dismiss();direct();}),0,-1,1);
        m.gap(box,8);m.add(box,m.button("＋ Jellyfin / Navidrome",()->{
            d.dismiss();
            String[] types={MediaServer.JF,MediaServer.ND};
            m.shelf.select("音乐服务器",types,n->serverForm(null,types[n]));
        }),-1,42,0);
        Map<String,String> map=new TreeMap<>();labels(map);
        if(map.isEmpty()){
            TextView tip=m.text("可导入 MusicFree、洛雪 JS 脚本和 JSON、M3U 歌单。也可以直接添加 HTTPS 音频地址。",15,Main.MUTED);
            tip.setSingleLine(false);m.gap(box,16);m.add(box,tip,-1,-2,0);
        }else if(map.keySet().stream().anyMatch(this::searchable)){
            m.gap(box,8);m.add(box,m.button("搜索已启用的音源",()->{
                d.dismiss();m.shelf.input("搜索已启用的服务器、MusicFree 源和歌单","歌曲或歌手",q->searchAll(map,q));
            }),-1,42,0);
        }
        for(String id:map.keySet()){
            m.gap(box,10);
            LinearLayout row=m.line(false);m.add(box,row,-1,58,0);
            TextView b=m.button(map.get(id)+"\n"+prefs.getString("kind."+id,"")+(subscribed(id)?" · "+feedLabel(id):"")+(enabled(id)?"":" · 已停用"),
                ()->{d.dismiss();if(enabled(id))browse(id,null);else manage(id);});
            b.setSingleLine(false);b.setMaxLines(2);m.add(row,b,0,-1,1);m.gap(row,8);
            m.add(row,m.button("管理",()->{d.dismiss();manage(id);}),60,-1,0);
        }
        d.show();
    }
    private void manage(String id){
        boolean on=enabled(id);
        String kind=prefs.getString("kind."+id,""),q=prefs.getString("quality."+id,"");
        String[] names={on?"停用":"启用","重命名","更新音源","域名授权","移除此源", "音质 · "+(q.isEmpty()?"自动":q)};
        boolean server=MediaServer.supports(kind);
        if(server){names[2]="重新登录";names[3]="连接信息";}
        int count="歌单".equals(kind)||server?5:6;
        ArrayList<String> actions=new ArrayList<>(Arrays.asList(names).subList(0,count));
        if(!server)actions.add(subscribed(id)?"订阅更新 · "+feedLabel(id):"绑定订阅链接");
        m.shelf.select(prefs.getString(id,""),actions.toArray(new String[0]),i->{
            if(i==count){feedMenu(id);return;}
            if(i==0){prefs.edit().putBoolean("off."+id,on).apply();if(on)stop(id,false);open();}
            if(i==1)m.shelf.input("重命名","新名称",s->{prefs.edit().putString(id,SourceFormat.label(s)).apply();open();});
            if(i==2){if(server)serverForm(id,kind);else importMenu(id);}
            if(i==3){
                if(server){
                    run("无法读取连接信息",()->{
                        JSONObject config=new JSONObject(Library.crypt(read(id,"").getString("account"),false));
                        post(()->new LumaDialog(m).setTitle(kind).setMessage(config.optString("base")+"\n"+config.optString("user"))
                            .setPositiveButton("返回",null).show());
                    });return;
                }
                String hosts=String.join("\n",prefs.getStringSet("hosts."+id,Collections.emptySet()));
                new LumaDialog(m).setTitle("已授权域名").setMessage(
                    (allowAll()?"已允许全部公网 HTTPS。撤销单独授权前将关闭全局开关。\n\n":"")+(hosts.isEmpty()?"暂无单独授权":hosts))
                    .setPositiveButton("全部撤销",(d,n)->{
                        m.prefs.edit().putBoolean("publicSourceAccess",false).apply();
                        prefs.edit().remove("hosts."+id).putString("rev."+id,UUID.randomUUID().toString()).apply();
                        stop(id,false);open();
                    }).setNegativeButton("返回",null).show();
            }
            if(i==4)new LumaDialog(m).setTitle("移除此源及相关收藏、队列记录？")
                .setPositiveButton("移除",(d,n)->{
                    SharedPreferences.Editor edit=prefs.edit();
                    for(String key:new String[]{"","rev.","off.","hosts.","quality.","kind.","search.","platform.","protected."})edit.remove(key+id);
                    forgetFeed(edit,id);edit.apply();stop(id,true);
                    run("清理失败",()->store.getWritableDatabase().delete("payload","source=?",new String[]{id}));
                    m.shelf.serial.execute(()->{m.shelf.db.remove(id);post(m.shelf::changed);});open();
                }).setNegativeButton("取消",null).show();
            if(i==5)quality(id);
        });
    }
    private void stop(String id,boolean remove){
        m.clearStandardRetry(id);
        if(m.queue.isEmpty())return;
        Song playing=m.queue.get(m.index);
        if(id.equals(playing.id)&&m.song!=null){
            m.song.cancel();m.song=null;m.cancelWarm();m.queueId=null;m.queueLib=null;
            m.audio.abandonAudioFocusRequest(m.focus);m.play.setText("播放");m.status.setText("已停止");
            m.getWindow().clearFlags(128);m.lyrics.reset();m.syncPlayer();
        }
        if(remove){
            m.queue.removeIf(s->id.equals(s.id));
            if(m.queue.isEmpty()){m.clearQueue();return;}
            m.index=Math.max(0,m.queue.indexOf(playing));
            if(id.equals(playing.id)){m.resumeMs=0;m.title.setText(m.queue.get(m.index).title);m.syncPlayer();}
        }
    }
    private void serverForm(String id,String kind){
        if(id==null){serverDialog(null,kind,"","");return;}
        run("无法读取服务器配置，请重新添加",()->{
            JSONObject config=new JSONObject(Library.crypt(read(id,"").getString("account"),false));
            post(()->serverDialog(id,kind,config.optString("base"),config.optString("user")));
        });
    }
    private void serverDialog(String id,String kind,String base,String user){
        LinearLayout form=m.line(true);int p=m.px(16);form.setPadding(p,0,p,0);
        ScrollView scroll=new ScrollView(m);scroll.addView(form);
        EditText url=m.input(form,"https://服务器地址（可含端口和路径）",base,false);
        EditText login=m.input(form,"用户名",user,false);
        EditText password=m.input(form,"密码","",true);
        password.setSaveEnabled(false);
        if(id!=null){url.setEnabled(false);login.setEnabled(false);}
        TextView hint=m.text("仅连接有可信证书的 HTTPS 服务。"+(MediaServer.JF.equals(kind)?"只保留加密后的登录令牌。":"账号和密码会在本机加密保存。")+"不向音源插件提供凭据。",13,Main.MUTED);
        hint.setSingleLine(false);m.add(form,hint,-1,-2,0);
        AlertDialog dlg=new LumaDialog(m).setTitle(kind).setView(scroll).setNegativeButton("取消",null)
            .setPositiveButton("登录",null).create();
        dlg.show();
        dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            String address=url.getText().toString().trim(),name=login.getText().toString().trim();
            String secret=password.getText().toString();
            if(name.isEmpty()){login.setError("请填写用户名");return;}
            try{MediaServer.endpoint(address);}catch(IOException e){url.setError("请填写 HTTPS 地址，不带账号、查询参数或锚点");return;}
            password.setText("");dlg.dismiss();m.message("正在登录 "+kind+"…");
            run("连接失败，请检查服务器 HTTPS 地址、证书与账号",()->{
                MediaServer s=new MediaServer(MediaServer.client,MediaServer.config(kind,address,name));
                s.login(secret);
                JSONObject account=s.save();
                if(id!=null)account.put("name",prefs.getString(id,""));
                install(id,account);
            });
        });
    }
    private void lists(String id,String selected,int page,SourceStrip.Page parent){
        SourceStrip.Page view=parent.child(selected.isEmpty()?"服务器歌单":"歌单曲目");
        run("读取歌单失败，请检查连接和权限",view,()->{
            if(!enabled(id))return;
            JSONObject result=MediaServer.load(read(id,"")).browse("",selected,page);
            JSONArray rows=result.getJSONArray("tracks");
            Runnable next=result.optBoolean("more")?()->lists(id,selected,page+1,view):null;
            if(!selected.isEmpty()){show(items(id,rows,""),next,view);return;}
            ArrayList<String> names=new ArrayList<>(),keys=new ArrayList<>();
            for(int i=0;i<rows.length();i++){
                JSONObject row=rows.getJSONObject(i);
                names.add(SourceFormat.label(row.getString("title")));keys.add(row.getString("id"));
            }
            if(next!=null)names.add("下一页");
            post(()->view.show(names.toArray(new String[0]),n->{
                if(n==keys.size())next.run();else lists(id,keys.get(n),1,view);
            }));
        });
    }
    private void direct(){
        m.shelf.input("音频文件或直播流","https://",url->{
            try{WebAudio.url(url);}catch(Exception e){m.message("请输入公网 HTTPS 直链");return;}
            m.shelf.input("为直链命名","曲名或电台名",name->run("无法添加直链",()->{
                JSONObject data=SourceFormat.parse(url).put("name",SourceFormat.label(name));
                data.getJSONArray("tracks").getJSONObject(0).put("title",SourceFormat.label(name));
                install(null,data);
            }));
        });
    }
    private void importMenu(String id){
        new LumaDialog(m).setTitle(id==null?"导入自定义源":"更新并重新授权")
            .choices(new String[]{"选择文件","从链接导入","粘贴内容"},
                new String[]{"打开 JS、JSON 或 M3U 文件",id==null?"整段粘贴，自动识别多个分享链接":"坚果云、OneDrive 或 HTTPS 直链",
                    "粘贴脚本、歌单或分享文字"},(dialog,i)->{
                if(i==0)chooseFile(id);
                else sourceInput(id,i==2);
            }).setNegativeButton("返回",null).show();
    }
    private void link(String id){sourceInput(id,false);}
    void sourceInput(String id,boolean paste){
        LinearLayout form=m.line(true);int p=m.px(16);form.setPadding(p,0,p,0);
        ScrollView scroll=new ScrollView(m);scroll.addView(form);
        String note=id==null?"可整段粘贴带名称的分享文字。一次最多 "+SourceLinks.MAX_LINKS+" 个链接，每份解密后最大 320 KiB。":
            "更新当前音源时请只填写一个链接或一份文件内容。";
        TextView hint=m.text(note,13,Main.MUTED);
        hint.setSingleLine(false);m.add(form,hint,-1,-2,0);
        EditText text=m.input(form,paste?"粘贴脚本、歌单或音源链接":"坚果云、OneDrive 或 HTTPS 直链","",false);
        text.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS|
            android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        text.setSingleLine(false);text.setMinLines(3);text.setMaxLines(5);
        text.setGravity(Gravity.TOP|Gravity.START);
        text.getLayoutParams().height=ViewGroup.LayoutParams.WRAP_CONTENT;
        text.setSaveEnabled(false);text.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        text.setImeOptions(android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        TextView info=m.text("",13,Main.MINT);
        info.setSingleLine(false);m.add(form,info,-1,-2,0);
        AlertDialog dlg=new LumaDialog(m).setTitle(paste?"粘贴内容":"从链接导入").setView(scroll)
            .setNegativeButton("取消",null).setPositiveButton("获取预览",null).create();
        dlg.show();
        Button next=dlg.getButton(AlertDialog.BUTTON_POSITIVE);
        next.setEnabled(false);
        text.addTextChangedListener(new android.text.TextWatcher(){
            public void beforeTextChanged(CharSequence s,int start,int count,int after){}
            public void onTextChanged(CharSequence s,int start,int before,int count){}
            public void afterTextChanged(android.text.Editable s){
                next.setEnabled(false);
                if(s.length()==0){info.setText("");return;}
                try{
                    if(s.length()>SourceEnvelope.wireLimit(SourceFormat.LIMIT))throw new IOException("粘贴内容过长，请改用文件导入");
                    SourceLinks links=SourceLinks.extract(s.toString(),paste);
                    if(id!=null&&links.items.size()>1)throw new IOException("请从「导入音源」批量添加，更新时只接受一个链接");
                    if(links.items.isEmpty()&&!paste)throw new IOException("请粘贴有效的 HTTPS 单文件链接");
                    info.setTextColor(Main.MINT);
                    info.setText(links.summary());
                    next.setText(links.items.isEmpty()?"预览内容":"获取预览");
                    next.setEnabled(true);
                }catch(IOException e){info.setTextColor(Main.PEACH);info.setText(e.getMessage());}
            }
        });
        next.setOnClickListener(v->{
            String raw=text.getText().toString();
            try{
                SourceLinks links=SourceLinks.extract(raw,paste);
                if(links.items.isEmpty()&&!paste||id!=null&&links.items.size()>1)return;
                dlg.dismiss();
                if(links.items.isEmpty())run("无法识别此音源",()->preview(id,raw));
                else if(links.items.size()==1)importLink(id,links.items.get(0).address);
                else beginBatch(links);
            }catch(IOException e){info.setText(e.getMessage());}
        });
        text.requestFocus();
    }
    private Map<String,String> subscriptions(){
        Map<String,String> urls=new HashMap<>();
        for(String key:prefs.getAll().keySet()){
            if(!key.startsWith("feed."))continue;
            try{
                String url=Library.crypt(prefs.getString(key,""),false);
                urls.put(new SourceLinks.Link(url).address,key.substring(5));
            }catch(Exception ignored){}
        }
        return urls;
    }
    void beginBatch(SourceLinks links){
        SourceBatch batch=new SourceBatch(links);
        AlertDialog progress=new LumaDialog(m).setTitle("正在获取音源").setMessage("正在检查已有订阅…")
            .setNegativeButton("取消",(d,i)->batch.cancelled=true).setOnCancelListener(d->batch.cancelled=true).show();
        feedWorker.execute(()->{
            Map<String,String> installed=subscriptions();
            for(SourceBatch.Item item:batch.items){
                if(batch.cancelled||closed||Thread.currentThread().isInterrupted())return;
                if(installed.containsKey(item.link.address)){item.finish("已订阅，请在管理中更新",false);continue;}
                post(()->progress.setMessage(item.index+" / "+batch.items.size()+" · "+item.link.provider));
                item.fetch(download);
            }
            post(()->{
                progress.dismiss();
                if(!batch.cancelled)reviewBatch(batch);
            });
        });
    }
    private void reviewBatch(SourceBatch batch){
        SourceBatch.Item first=batch.nextLocked();
        if(first!=null){
            passwordDialog("解锁第 "+first.index+" 项 · "+first.link.provider,
                "密码仅在本机用于本批文件。相同密码只需输入一次，不同密码会分开询问。",
                chars->{batch.unlock(first,chars);return ()->reviewBatch(batch);},
                ()->{first.finish("已跳过解锁",true);reviewBatch(batch);},()->batch.cancelled=true);
            return;
        }
        run("无法预览音源",()->{
            Set<String> digests=new HashSet<>();
            for(Map.Entry<String,?> entry:prefs.getAll().entrySet())
                if(entry.getKey().startsWith("digest."))digests.add(String.valueOf(entry.getValue()));
            List<SourceBatch.Item> choices=batch.choices(digests);
            post(()->{
                if(choices.isEmpty()){batchResult(batch);return;}
                String[] labels=new String[choices.size()];
                boolean[] selected=new boolean[labels.length];
                Arrays.fill(selected,true);
                for(int i=0;i<labels.length;i++){
                    SourceBatch.Item item=choices.get(i);
                    labels[i]=item.label()+(item.wrapped==null?"":" · 已解锁");
                }
                int skipped=batch.items.size()-choices.size();
                AlertDialog dialog=new LumaDialog(m).setTitle("选择可信音源 · "+choices.size()+" 个可导入"+
                        (skipped==0?"":"，跳过 "+skipped+" 个"))
                    .setMultiChoiceItems(labels,selected,(d,i,on)->selected[i]=on)
                    .setNegativeButton("取消",null).setNeutralButton("仅导入",null).setPositiveButton("导入并订阅",null).show();
                for(int button:new int[]{AlertDialog.BUTTON_POSITIVE,AlertDialog.BUTTON_NEUTRAL}){
                    dialog.getButton(button).setOnClickListener(v->{
                        boolean any=false;
                        for(boolean on:selected)any|=on;
                        if(!any){m.message("请至少选择一个音源");return;}
                        dialog.dismiss();
                        addBatch(batch,choices,selected,button==AlertDialog.BUTTON_POSITIVE);
                    });
                }
            });
        });
    }
    private void addBatch(SourceBatch batch,List<SourceBatch.Item> choices,boolean[] selected,boolean subscribe){
        AlertDialog progress=new LumaDialog(m).setTitle("正在导入").setMessage("正在检测所选音源…")
            .setCancelable(false).setNegativeButton("停止后续导入",(d,i)->batch.cancelled=true).show();
        worker.execute(()->{
            for(int i=0;i<choices.size();i++){
                if(closed)return;
                SourceBatch.Item item=choices.get(i);
                if(!selected[i]){item.finish("未选择",false);continue;}
                if(batch.cancelled){item.finish("已停止",true);continue;}
                post(()->progress.setMessage(item.label()));
                try{
                    JSONObject data=SourceFormat.parse(item.raw);
                    String address=subscribe?Library.crypt(item.link.address,true):null;
                    install(null,data,item.raw,address,null,null,item.wrapped,true);
                    item.added=true;
                    item.finish(subscribe?"已导入并订阅":"已导入",false);
                }catch(Exception|StackOverflowError e){item.finish("检测或导入失败",true);}
            }
            post(()->{progress.dismiss();m.sources.refresh();batchResult(batch);});
        });
    }
    private void batchResult(SourceBatch batch){
        SourceLinks retry=new SourceLinks();int added=0;
        for(SourceBatch.Item item:batch.items){
            if(item.added)added++;
            if(item.retry)retry.items.add(item.link);
        }
        AlertDialog.Builder summary=new LumaDialog(m).setTitle("已导入 "+added+" 个音源")
            .setMessage(batch.report()).setPositiveButton("完成",null);
        if(!retry.items.isEmpty())summary.setNeutralButton("重试未完成项",(d,i)->beginBatch(retry));
        summary.show();
    }
    void importLink(String id,String url){
        m.message("正在获取音源…");
        run("请检查 HTTPS 链接、文件格式和大小（最大 320 KiB）",()->{
            if(id==null){
                String known=subscriptions().get(new SourceLinks.Link(url).address);
                if(known!=null){post(()->{m.message("此链接已订阅");feedMenu(known);});return;}
            }
            try{preview(id,download.get(url),url);}
            catch(SourceDownload.ShareProblem e){
                Uri original=Uri.parse(WebAudio.url(url).toString());
                post(()->new LumaDialog(m).setTitle("无法从共享链接导入").setMessage(e.getMessage())
                    .setNeutralButton("打开共享页",(d,n)->{
                        try{m.startActivity(new Intent(Intent.ACTION_VIEW,original).addCategory(Intent.CATEGORY_BROWSABLE));}
                        catch(ActivityNotFoundException missing){m.message("设备缺少浏览器，请在其他设备下载后导入");}
                    })
                    .setNegativeButton("取消",null).setPositiveButton("选择文件",(d,n)->chooseFile(id)).show());
            }
        });
    }
    private void chooseFile(String id){
        replacing=id;
        try{m.startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"),72);}
        catch(ActivityNotFoundException e){m.message("设备缺少文件选择器，请用地址或粘贴导入");}
    }
    void importFile(Uri uri){
        String id=replacing;replacing=null;
        if(!"content".equals(uri.getScheme()))return;
        run("无法导入，请检查格式与大小（最大 320 KiB）",()->{
            try(InputStream in=m.getContentResolver().openInputStream(uri)){
                byte[] bytes=WebAudio.read(in,SourceEnvelope.wireLimit(SourceFormat.LIMIT));
                preview(id,SourceEnvelope.decode(bytes,SourceFormat.LIMIT));
            }
        });
    }
    private void preview(String id,String raw)throws Exception{preview(id,raw,null);}
    private interface Unlocked {void accept(String text,String wrapped)throws Exception;}
    private interface PasswordJob {Runnable unlock(char[] chars)throws Exception;}
    private void unlock(SourceEnvelope box,String name,Unlocked action){
        passwordDialog(name.isEmpty()?"解锁加密音源":"解锁音源 · "+name,
            "密码只在此设备用于解锁。订阅后，本机会安全保存此文件的解锁密钥，以便检查更新。",
            chars->{
                SourceEnvelope.Opened opened=box.unlock(chars);
                String wrapped=Library.crypt(opened.key,true);
                return ()->run("音源格式异常，已保留原音源",()->action.accept(opened.text,wrapped));
            },null,null);
    }
    private void passwordDialog(String title,String message,PasswordJob job,Runnable skip,Runnable cancel){
        LinearLayout form=m.line(true);int p=m.px(16);form.setPadding(p,0,p,0);
        ScrollView scroll=new ScrollView(m);scroll.addView(form);
        TextView hint=m.text(message,13,Main.MUTED);
        hint.setSingleLine(false);m.add(form,hint,-1,-2,0);
        EditText password=m.input(form,"音源密码","",true);
        TextView error=m.text("",13,Main.PEACH);
        error.setSingleLine(false);
        error.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        m.add(form,error,-1,-2,0);
        password.setSaveEnabled(false);
        password.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        password.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE|
            android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        AlertDialog.Builder builder=new LumaDialog(m).setTitle(title).setView(scroll)
            .setNegativeButton("取消",(d,i)->{if(cancel!=null)cancel.run();}).setPositiveButton("解锁",null);
        if(skip!=null)builder.setNeutralButton("跳过此项",(d,i)->skip.run());
        if(cancel!=null)builder.setOnCancelListener(d->cancel.run());
        AlertDialog dlg=builder.create();
        dlg.setOnDismissListener(d->password.setText(""));
        dlg.show();
        Button submit=dlg.getButton(AlertDialog.BUTTON_POSITIVE);
        submit.setOnClickListener(v->{
            int length=password.length();
            if(length<1||length>256){error.setText("请输入 1 至 256 个字符的密码");password.requestFocus();return;}
            char[] chars=new char[length];
            password.getText().getChars(0,length,chars,0);
            error.setText("");
            password.setText("");password.setEnabled(false);submit.setEnabled(false);submit.setText("解锁中…");
            if(skip!=null)dlg.getButton(AlertDialog.BUTTON_NEUTRAL).setEnabled(false);
            worker.execute(()->{
                try{
                    Runnable ready=job.unlock(chars);
                    post(()->{
                        if(!dlg.isShowing())return;
                        dlg.dismiss();
                        ready.run();
                    });
                }catch(Exception e){
                    post(()->{
                        if(!dlg.isShowing())return;
                        if(skip!=null)dlg.getButton(AlertDialog.BUTTON_NEUTRAL).setEnabled(true);
                        password.setEnabled(true);submit.setEnabled(true);submit.setText("解锁");
                        password.requestFocus();
                        error.setText(e instanceof SourceEnvelope.Problem?e.getMessage():"无法解锁，请检查文件或设备密钥");
                    });
                }finally{Arrays.fill(chars,'\0');}
            });
        });
        password.setOnEditorActionListener((v,actionId,event)->{
            if(actionId!=android.view.inputmethod.EditorInfo.IME_ACTION_DONE)return false;
            if(submit.isEnabled())submit.performClick();
            return true;
        });
        password.requestFocus();
    }
    private void preview(String id,String raw,String address)throws Exception{
        if(!SourceEnvelope.locked(raw)){preview(id,raw,address,null);return;}
        SourceEnvelope box=new SourceEnvelope(raw);
        String revision=id==null?null:prefs.getString("rev."+id,"");
        String feed=id==null?null:prefs.getString("feed."+id,null);
        post(()->unlock(box,id==null?"":prefs.getString(id,""),(plain,wrapped)->{
            if(id==null||current(id,revision,feed))preview(id,plain,address,wrapped);
        }));
    }
    private void preview(String id,String raw,String address,String wrapped)throws Exception{
        JSONObject data=SourceFormat.parse(raw);
        boolean js=data.has("script");
        String note=js?"仅导入可信脚本。确认后在隔离进程中检测，脚本可向获准域名发送搜索词和歌曲信息。":
            data.getJSONArray("tracks").length()+" 个条目 · 播放时确认域名";
        String revision=id==null?null:prefs.getString("rev."+id,"");
        String prior=id==null?null:prefs.getString("feed."+id,null);
        String version=SourceFeed.version(raw);
        String title=(id==null?"导入":"更新")+" · "+data.optString("name")+(version.isEmpty()?"":" · "+version);
        if(wrapped!=null)note="已解锁加密音源。\n"+note;
        if(address!=null)note+="\n订阅后将加密保存链接，使用应用时每天检查一次，确认后才更新。";
        if(prior!=null)note+="\n仅导入将取消原订阅。";
        String message=note;
        post(()->{
            AlertDialog.Builder dialog=new LumaDialog(m).setTitle(title).setMessage(message).setNegativeButton("取消",null);
            if(address!=null)dialog.setNeutralButton("仅导入",(d,i)->applySource(id,data,raw,null,revision,prior,wrapped));
            dialog.setPositiveButton(address!=null?"导入并订阅":prior!=null?"仅导入":js?"检测并导入":"导入",
                (d,i)->applySource(id,data,raw,address,revision,prior,wrapped)).show();
        });
    }
    private void applySource(String id,JSONObject data,String raw,String address,String revision,String prior,String wrapped){
        run("导入失败，请检查音源格式或重新授权",()->{
            if(id!=null&&!current(id,revision,prior))return;
            String encrypted=address==null?null:Library.crypt(address,true);
            if(id!=null&&encrypted!=null&&data.has("script")&&
                    data.getString("script").equals(read(id,"").optString("script"))){
                // Bind existing local scripts without reloading them or stopping playback.
                if(wrapped!=null)protectExisting(id,revision,prior);
                post(()->{
                    if(!current(id,revision,prior))return;
                    SharedPreferences.Editor edit=prefs.edit();
                    recordFeed(edit,id,raw,encrypted,wrapped);edit.apply();
                    m.message("已订阅，当前音源内容一致");open();
                });
                return;
            }
            install(id,data,raw,encrypted,revision,prior,wrapped);
        });
    }
    private void recordFeed(SharedPreferences.Editor edit,String id,String raw,String encrypted,String wrapped){
        forgetFeed(edit,id);
        if(encrypted!=null&&wrapped!=null)edit.putString("unlock."+id,wrapped);
        if(encrypted!=null)edit.putString("feed."+id,encrypted).putString("digest."+id,SourceFeed.digest(raw))
            .putString("version."+id,SourceFeed.version(raw)).putLong("checked."+id,System.currentTimeMillis());
    }
    private void install(String old,JSONObject data)throws Exception{
        install(old,data,null,null,old==null?null:prefs.getString("rev."+old,""),null,null);
    }
    private void install(String old,JSONObject data,String raw,String encrypted,String revision,String prior,String wrapped)throws Exception{
        install(old,data,raw,encrypted,revision,prior,wrapped,false);
    }
    private void install(String old,JSONObject data,String raw,String encrypted,String revision,String prior,String wrapped,boolean batch)throws Exception{
        String id=old==null?"web-"+UUID.randomUUID():old;
        if(old!=null&&!current(old,revision,prior))throw new IOException();
        Grant g=new Grant(null,data.getString("name"));
        if(data.has("script")){
            JSONObject info=g.call(data,new JSONObject().put("op","init"));
            String kind=info.getString("kind");
            if("LX".equals(kind)&&info.getJSONObject("sources").length()>0){
                data.put("sources",info.getJSONObject("sources"));
                if(info.optBoolean("losslessFirst"))data.put("losslessFirst",true);
            }
            else if("MusicFree".equals(kind))data.put("name",SourceFormat.label(info.optString("name",g.name))).put("caps",info);
            else throw new IOException();
            data.put("kind",kind);
        }
        String name=data.getString("name"),kind=data.getString("kind");
        if(old!=null&&!kind.equals(prefs.getString("kind."+old,"")))throw new IOException();
        if(name.isEmpty()||closed||old!=null&&!current(old,revision,prior))throw new IOException();
        if(old!=null&&encrypted!=null&&encrypted.equals(prior)&&!enabled(id))return;
        String display=old!=null&&!prefs.getString(id,"").equals(read(id,"").optString("name"))?prefs.getString(id,name):name;
        boolean protect=wrapped!=null||prefs.getBoolean("protected."+id,false);
        save(id,"",data,protect);
        SharedPreferences.Editor edit=prefs.edit();
        edit.putBoolean("protected."+id,protect);
        recordFeed(edit,id,raw,encrypted,wrapped);
        edit.putString(id,display).putString("kind."+id,kind).putString("rev."+id,UUID.randomUUID().toString())
            .putBoolean("search."+id,!"MusicFree".equals(kind)||data.getJSONObject("caps").optBoolean("search"))
            .putStringSet("hosts."+id,g.added).apply();
        if(batch)return;
        post(()->{
            if(old!=null)stop(old,false);
            if(encrypted!=null&&encrypted.equals(prior)){
                m.sources.refresh();m.message(display+" 已更新");return;
            }
            m.message(kind+" · "+display+(encrypted==null?" 已就绪":" 已订阅"));
            if(enabled(id))m.sources.open(id);else open();
        });
    }
    private boolean searchable(String id){
        return enabled(id)&&!"LX".equals(prefs.getString("kind."+id,""))&&prefs.getBoolean("search."+id,true);
    }
    private void quality(String id){
        run("无法读取音源支持的音质",()->{
            JSONObject data=read(id,"");
            JSONObject sources=data.optJSONObject("sources");
            ArrayList<String> values=new ArrayList<>(Collections.singletonList(""));
            ArrayList<String> names=new ArrayList<>(Collections.singletonList(data.optBoolean("losslessFirst")?
                "自动 · 优先无损，失败时尝试普通音质":"自动 · 优先已声明的最高音质"));
            if(sources==null){
                Collections.addAll(values,"super","high","standard","low");
                Collections.addAll(names,"超高 · super","高 · high","标准 · standard","低 · low");
            }else{
                for(String level:new String[]{"flac24bit","flac","320k","128k"}){
                    ArrayList<String> platforms=new ArrayList<>();
                    for(Iterator<String> it=sources.keys();it.hasNext();){
                        String platform=it.next();JSONArray declared=sources.optJSONArray(platform);
                        if(declared!=null)for(int j=0;j<declared.length();j++)if(level.equals(declared.optString(j))){
                            platforms.add(platformName(platform));break;
                        }
                    }
                    if(!platforms.isEmpty()){
                        String label="flac".equals(level)?"普通无损": "flac24bit".equals(level)?"高解析 / 母带":level;
                        values.add(level);names.add(label+" · "+String.join("、",platforms));
                    }
                }
            }
            int selected=values.indexOf(prefs.getString("quality."+id,""));
            if(selected>=0)names.set(selected,"● "+names.get(selected));
            post(()->m.shelf.select("请求音质 · 下次播放生效",names.toArray(new String[0]),n->{
                prefs.edit().putString("quality."+id,values.get(n)).apply();
                m.clearStandardRetry(id);
                m.message("已保存，实际格式见播放页");open();
            }));
        });
    }
    static String platformName(String key){
        switch(key){
            case "tx":return "QQ 音乐";
            case "wy":return "网易云音乐";
            case "mg":return "咪咕";
            case "kw":return "酷我";
            case "kg":return "酷狗";
            default:return "自定义";
        }
    }
    private void musicFree(String id,SourceStrip.Page page){
        run("无法读取插件功能，请检查音源",page,()->{
            Grant g=new Grant(id,name(id),page.network);
            JSONObject data=read(id,""),caps=data.optJSONObject("caps");
            if(caps==null){
                // Upgrade existing sources without requiring another file import.
                caps=g.call(data,new JSONObject().put("op","init"));
                save(id,"",data.put("caps",caps));
                prefs.edit().putBoolean("search."+id,caps.optBoolean("search")).apply();
            }
            ArrayList<String> names=new ArrayList<>();
            ArrayList<Runnable> actions=new ArrayList<>();
            if(caps.optBoolean("search")){
                names.add("搜索歌曲");
                actions.add(()->m.shelf.input("搜索 · "+g.name,"歌曲或歌手",q->search(id,q,1,page)));
            }
            if(caps.optBoolean("lists")){
                names.add("榜单与分类");
                actions.add(()->charts(id,page));
            }
            if(caps.optBoolean("playlist")){
                names.add("打开分享歌单");
                actions.add(()->m.shelf.input("将公开歌单链接交给 "+g.name,"仅限公开链接，请勿包含口令或令牌",
                    q->musicPage(id,"playlist",q,null,1,0,page)));
            }
            post(()->page.show(names.toArray(new String[0]),n->actions.get(n).run()));
        });
    }
    private void charts(String id,SourceStrip.Page parent){
        SourceStrip.Page view=parent.child("榜单与分类");
        run("无法读取插件榜单，请检查授权或服务状态",view,()->{
            Grant g=new Grant(id,name(id),view.network);
            JSONArray lists=g.call(read(id,""),new JSONObject().put("op","lists")).getJSONArray("lists");
            String[] names=new String[lists.length()];
            for(int i=0;i<names.length;i++){
                JSONObject row=lists.getJSONObject(i);
                String group=SourceFormat.label(row.optString("group"));
                names[i]=SourceFormat.label(row.optString("title"))+(group.isEmpty()?"":"\n"+group);
            }
            post(()->view.show(names,i->musicPage(id,"detail","",lists.optJSONObject(i),1,0,view)));
        });
    }
    private void musicPage(String id,String op,String query,JSONObject entry,int page,int offset,SourceStrip.Page parent){
        String title=entry!=null?SourceFormat.label(entry.optString("title")):op.equals("search")?"搜索结果":"分享歌单";
        SourceStrip.Page view=parent.child(title);
        run("读取失败，请检查插件、网络或域名授权",view,()->{
            Grant g=new Grant(id,name(id),view.network);
            JSONObject args=new JSONObject().put("op",op).put("query",query).put("item",entry)
                .put("page",page).put("offset",offset);
            JSONObject result=g.call(read(id,""),args);
            int next=Math.max(0,result.optInt("offset"));
            show(items(id,result.getJSONArray("tracks"),""),result.optBoolean("more")?
                ()->musicPage(id,op,query,entry,next==0?page+1:page,next,view):null,view);
        });
    }
    void browse(String id,SourceStrip.Page page){
        if(page==null){m.sources.open(id);return;}
        String kind=prefs.getString("kind."+id,"");
        if(MediaServer.supports(kind)){
            String[] options={"搜索歌曲","浏览歌曲","服务器歌单"};
            java.util.function.IntConsumer action=i->{
                if(i==0)m.shelf.input("搜索 · "+kind,"歌名或歌手",q->search(id,q,1,page));
                else if(i==1)search(id,"",1,page);
                else lists(id,"",1,page);
            };
            page.show(options,action);
            return;
        }
        if("MusicFree".equals(kind)){
            musicFree(id,page);return;
        }
        run("无法读取音源",page,()->{
            JSONObject data=read(id,"");
            if(data.has("tracks")){show(items(id,data.getJSONArray("tracks"),""),null,page);return;}
            JSONObject sources=data.getJSONObject("sources");
            ArrayList<String> keys=new ArrayList<>();sources.keys().forEachRemaining(keys::add);
            if(keys.isEmpty())throw new IOException();
            String initial=prefs.getString("platform."+id,"");
            String fallback=PlatformCatalog.PLATFORMS.stream().filter(keys::contains).findFirst().orElse(keys.get(0));
            post(()->page.home(keys.toArray(new String[0]),keys.contains(initial)?initial:fallback));
        });
    }
    boolean isLx(String id){return enabled(id)&&"LX".equals(prefs.getString("kind."+id,""));}
    void platform(String id,String key){prefs.edit().putString("platform."+id,key).apply();}
    void manual(String id,String key){
        m.shelf.input("输入平台曲目 ID 或 musicInfo 对象","songmid 或 JSON",str->
            run("曲目信息缺少 songmid",()->{
                JSONObject info=str.startsWith("{")?new JSONObject(str):new JSONObject().put("songmid",str);
                ArrayList<Choice> list=items(id,new JSONArray().put(SourceFormat.lx(key,info)),"");
                if(!list.isEmpty())post(()->play(list,0));
            }));
    }
    void loadHome(LxHome home,WebAudio.Session session,String key,boolean fresh,String q,int page){
        String id=home.id;
        worker.execute(()->{
            try{
                Grant g=new Grant(id,name(id),session);
                g.check();
                PlatformCatalog data=PlatformCatalog.fetch(key,fresh,q,page,g,session);
                g.check();
                ArrayList<Choice> choices=items(id,data.tracks,"");
                ArrayList<Song> tracks=new ArrayList<>();
                for(Choice c:choices)tracks.add(c.song);
                post(()->home.result(session,tracks,data.more,data.note,n->play(choices,n),n->options(choices.get(n),choices)));
            }catch(Exception|StackOverflowError e){
                String why=e instanceof WebAudio.Problem?e.getMessage():"无法读取曲目，请检查网络或切换平台";
                post(()->home.failed(session,why));
            }
        });
    }
    private JSONObject searchPage(String id,String q,int page,WebAudio.Session network)throws Exception{
        Grant g=new Grant(id,name(id),network);
        g.check();
        if(MediaServer.supports(prefs.getString("kind."+id,"")))return MediaServer.load(read(id,"")).browse(q,null,page);
        return g.call(read(id,""),new JSONObject().put("op","search").put("query",q).put("page",page));
    }
    private void search(String id,String q,int page,SourceStrip.Page parent){
        if("MusicFree".equals(prefs.getString("kind."+id,""))){musicPage(id,"search",q,null,page,0,parent);return;}
        SourceStrip.Page view=parent.child(q.isEmpty()?"浏览歌曲":"搜索结果");
        run("搜索失败，请检查连接、账号或音源授权",view,()->{
            JSONObject result=searchPage(id,q,page,view.network);
            show(items(id,result.getJSONArray("tracks"),""),result.optBoolean("more")?()->search(id,q,page+1,view):null,view);
        });
    }
    void findArtist(String artist){
        SourceStrip.Page view=m.sources.results("选择搜索来源 · "+artist);
        view.fromLibrary=true;
        Map<String,String> map=new TreeMap<>();labels(map);
        run("无法读取音源",view,()->{
            ArrayList<String> names=new ArrayList<>();
            ArrayList<Runnable> actions=new ArrayList<>();
            for(String id:map.keySet()){
                if(isLx(id)){
                    JSONObject available=read(id,"").optJSONObject("sources");
                    for(String key:PlatformCatalog.PLATFORMS){
                        if(available==null||!available.has(key))continue;
                        names.add(map.get(id)+" · "+platformName(key));
                        actions.add(()->artistPage(id,key,artist,1,view));
                    }
                }else if(searchable(id)){
                    names.add(map.get(id));
                    actions.add(()->{
                        if("歌单".equals(prefs.getString("kind."+id,"")))artistPage(id,null,artist,1,view);
                        else search(id,artist,1,view);
                    });
                }
            }
            post(()->{
                if(names.isEmpty())view.show(new String[]{"暂无可搜索的音源 · 添加音源"},n->open());
                else view.show(names.toArray(new String[0]),n->actions.get(n).run());
            });
        });
    }
    private void artistPage(String id,String key,String artist,int number,SourceStrip.Page parent){
        SourceStrip.Page view=parent.child(artist+" · "+name(id));
        run("搜索失败，请检查音源",view,()->{
            Grant grant=new Grant(id,name(id),view.network);grant.check();
            if(key==null){
                ArrayList<Choice> songs=items(id,read(id,"").getJSONArray("tracks"),"");
                Set<String> target=Artists.credits(artist).keySet();
                songs.removeIf(c->Collections.disjoint(target,Artists.credits(c.song.artist).keySet()));
                show(songs,null,view);return;
            }
            PlatformCatalog result=PlatformCatalog.fetch(key,false,artist,number,grant,view.network);
            grant.check();
            show(items(id,result.tracks,""),result.more?()->artistPage(id,key,artist,number+1,view):null,view);
        });
    }
    private void searchAll(Map<String,String> map,String q){
        SourceStrip.Page view=m.sources.results("跨源搜索");
        run("搜索失败",view,()->{
            ArrayList<Choice> results=new ArrayList<>();
            int failed=0;
            for(String id:map.keySet()){
                if(closed)return;
                String kind=prefs.getString("kind."+id,"");
                if(!searchable(id))continue;
                try{
                    boolean list="歌单".equals(kind);
                    JSONObject page=list?read(id,""):searchPage(id,q,1,view.network);
                    results.addAll(items(id,page.getJSONArray("tracks"),list?q:""));
                }catch(Exception e){failed++;}
            }
            if(failed>0)post(()->m.message("部分音源无法响应"));
            combine(results,view);
        });
    }
    private static class Choice{
        Song song;JSONObject row;String label,blocked="";
        final ArrayList<Choice> alternatives=new ArrayList<>();
    }
    static final class Selection{
        final JSONObject row;
        final List<Choice> visible;
        Selection(JSONObject row,List<Choice> visible){this.row=row;this.visible=visible;}
        boolean hasAlbum(){return !RelatedCatalog.id(row,null).isEmpty();}
    }
    void related(Song song,Selection selection,String artist,String label){
        if(!enabled(song.id)){m.message("音乐源不可用");return;}
        String title=artist==null?label.isEmpty()?"专辑":"专辑 · "+label:"歌手 · "+label;
        SourceStrip.Page view=m.sources.detail(song.id,title);
        run("无法读取歌曲信息",view,()->{
            JSONObject row=selection==null?read(song.id,song.path):selection.row;
            if(!song.path.equals(SourceFormat.path(row)))throw new IOException();
            Selection origin=selection!=null?selection:new Selection(row,Collections.emptyList());
            post(()->{if(view.current())relatedPage(song.id,origin,artist,label,title,1,0,view);});
        });
    }
    private static boolean matches(Song song,String artist,String label){
        return artist==null?!label.isEmpty()&&label.equalsIgnoreCase(song.album.trim()):
            Artists.credits(song.artist).containsKey(artist);
    }
    private void relatedPage(String id,Selection origin,String artist,String label,String title,int page,int offset,SourceStrip.Page view){
        run("无法读取曲目",view,()->{
            Grant grant=new Grant(id,name(id),view.network);grant.check();
            boolean lx=isLx(id),album=artist==null;
            String platform=origin.row.optString("source"),target=lx?RelatedCatalog.id(origin.row,artist):"";
            if(target.isEmpty()&&label.isEmpty()){
                post(()->view.show(new String[]{"这首歌没有专辑信息 · 返回"},i->m.sources.up()));return;
            }
            boolean exact=!target.isEmpty(),more=false,retry=false;
            String note=exact?"":"按"+(album?"专辑名":"署名")+"匹配";
            ArrayList<Choice> found=new ArrayList<>();
            int nextOffset=0;
            try{
                if(lx&&PlatformCatalog.PLATFORMS.contains(platform)){
                    PlatformCatalog data;
                    if(exact){
                        String url=RelatedCatalog.url(platform,album,target,page);
                        data=RelatedCatalog.parse(platform,album,target,label,page,PlatformCatalog.request(url,grant,view.network));
                    }else data=PlatformCatalog.fetch(platform,false,label,page,grant,view.network);
                    if(!data.note.isEmpty())note=data.note;
                    found=items(id,data.tracks,"");more=data.more;
                }else if(!lx&&"歌单".equals(prefs.getString("kind."+id,""))){
                    found=items(id,read(id,"").getJSONArray("tracks"),"");note="当前歌单";
                }else if(searchable(id)){
                    JSONObject data=MediaServer.supports(prefs.getString("kind."+id,""))?
                        MediaServer.load(read(id,"")).browse(label,null,page):
                        grant.call(read(id,""),new JSONObject().put("op","search").put("query",label).put("page",page).put("offset",offset));
                    found=items(id,data.getJSONArray("tracks"),"");
                    more=data.optBoolean("more");nextOffset=Math.max(0,data.optInt("offset"));
                }else note="当前列表";
            }catch(Exception e){
                grant.check();
                if(page!=1)throw e;
                retry=true;note="仅当前列表";
            }
            grant.check();
            if(!exact)found.removeIf(c->!matches(c.song,artist,label));
            if(page==1&&(!exact||found.isEmpty())){
                if(found.isEmpty())note="仅当前列表";
                // Only include already visible rows from this source and platform.
                Set<String> seen=new HashSet<>();
                for(Choice c:found)seen.add(c.song.key());
                for(Choice c:origin.visible)if(c.song.id.equals(id)&&(!lx||platform.equals(c.row.optString("source")))&&
                        (exact?target.equals(RelatedCatalog.id(c.row,artist)):matches(c.song,artist,label))&&seen.add(c.song.key()))found.add(c);
                for(Choice c:items(id,new JSONArray().put(origin.row),""))if(seen.add(c.song.key()))found.add(c);
            }
            int next=nextOffset;
            Runnable advance=more&&page<100&&(next==0||next>offset)?
                ()->relatedPage(id,origin,artist,label,title,next==0?page+1:page,next,view.child(title)):null;
            if(retry)advance=()->{view.loading();relatedPage(id,origin,artist,label,title,page,offset,view);};
            if(page>1||more)note=(note.isEmpty()?"":note+" · ")+"第 "+page+" 页";
            show(found,advance,view,note,retry?"暂时无法读取完整列表 · 点此重试":"下一页",true);
        });
    }
    private void combine(ArrayList<Choice> results,SourceStrip.Page page){
        LinkedHashMap<String,Choice> songs=new LinkedHashMap<>();
        for(Choice c:results){
            String key=c.song.artist.isEmpty()||!c.blocked.isEmpty()?c.song.key():
                (c.song.title+"\n"+c.song.artist).toLowerCase(Locale.ROOT);
            Choice first=songs.get(key);
            if(first==null)songs.put(key,c);
            else first.alternatives.add(c);
        }
        show(new ArrayList<>(songs.values()),null,page);
    }
    private ArrayList<Choice> items(String id,JSONArray rows,String filter)throws Exception{
        ArrayList<Choice> list=new ArrayList<>();
        String name=prefs.getString(id,"");
        HashSet<String> seen=new HashSet<>();
        for(int i=0;i<rows.length();i++){
            JSONObject row=rows.optJSONObject(i);
            if(row==null||row.optString("title").trim().isEmpty())continue;
            Song s=new Song(id,SourceFormat.path(row));
            s.title=SourceFormat.label(row.optString("title"));
            s.artist=SourceFormat.label(row.optString("artist"));
            s.album=SourceFormat.label(row.optString("album"));
            if(!s.label().toLowerCase(Locale.ROOT).contains(filter.toLowerCase(Locale.ROOT))||!seen.add(s.key()))continue;
            Choice c=new Choice();c.song=s;c.row=row;
            String hint=row.optString("_streamUrl",row.optString("streamUrl",""));
            if(!hint.isEmpty())c.blocked=WebAudio.unsupported(hint);
            c.label=(c.blocked.isEmpty()?"":"["+c.blocked+"] ")+s.title+"\n"+(s.artist.isEmpty()?"":s.artist+" · ")+name;
            list.add(c);
        }
        return list;
    }
    private void show(ArrayList<Choice> list,Runnable next,SourceStrip.Page page){
        show(list,next,page,"","下一页",false);
    }
    private void show(ArrayList<Choice> list,Runnable next,SourceStrip.Page page,String note,String tail,boolean related){
        post(()->{
            if(!page.current())return;
            page.title=(page.title==null?name(page.id):page.title);
            page.subtitle=(note.isEmpty()?"":note+" · ")+list.size()+" 首";
            ArrayList<String> names=new ArrayList<>();
            for(Choice c:list){
                String label=c.label;
                if(related){
                    Song s=c.song;
                    String sub=s.artist+(s.artist.isEmpty()||s.album.isEmpty()?"":" · ")+s.album;
                    label=(c.blocked.isEmpty()?"":"["+c.blocked+"] ")+s.title+(sub.isEmpty()?"":"\n"+sub);
                }
                names.add(label+(c.alternatives.isEmpty()?"":" · "+(1+c.alternatives.size())+" 个版本"));
            }
            if(next!=null)names.add(tail);
            page.show(names.toArray(new String[0]),n->{
                if(n==list.size()){next.run();return;}
                Choice selected=list.get(n);
                if(!selected.alternatives.isEmpty()){
                    ArrayList<Choice> options=new ArrayList<>(selected.alternatives);
                    options.add(0,selected);
                    String[] versions=options.stream().map(c->prefs.getString(c.song.id,"")+" · "+
                        prefs.getString("kind."+c.song.id,"")+(c.song.album.isEmpty()?"":"\n"+c.song.album)).toArray(String[]::new);
                    page.child("选择来源 · "+selected.song.title).show(versions,i->{
                        ArrayList<Choice> queue=new ArrayList<>(list);
                        queue.set(n,options.get(i));play(queue,n);
                    },options.size(),i->favorite(options.get(i),list));
                    return;
                }
                play(list,n);
            },list.size(),n->options(list.get(n),list));
        });
    }
    private void options(Choice c,List<Choice> list){
        if(!c.alternatives.isEmpty()){
            ArrayList<Choice> versions=new ArrayList<>(c.alternatives);
            versions.add(0,c);
            String[] labels=versions.stream().map(v->name(v.song.id)+" · "+v.song.album).toArray(String[]::new);
            m.shelf.select("选择歌曲版本",labels,i->favorite(versions.get(i),list));
        }else favorite(c,list);
    }
    private void favorite(Choice c,List<Choice> list){
        Song song=c.song;
        m.shelf.actions(song,null,new Selection(c.row,list),done->run("无法保存在线曲目",()->{
            if(!enabled(song.id)||!song.path.equals(SourceFormat.path(c.row)))throw new IOException();
            save(song.id,song.path,c.row);
            post(done);
        }));
    }
    private void play(ArrayList<Choice> list,int n){
        if(!list.get(n).blocked.isEmpty()){m.message(list.get(n).blocked+"，请选择其他版本");return;}
        int epoch=m.playbackEpoch;
        run("无法载入在线队列",()->{
            ArrayList<Song> queue=new ArrayList<>();
            SQLiteDatabase db=store.getWritableDatabase();
            db.beginTransaction();
            try{
                for(Choice c:list){
                    if(!c.blocked.isEmpty())continue;
                    if(!enabled(c.song.id))throw new IOException();
                    save(c.song.id,c.song.path,c.row);queue.add(c.song);
                }
                db.setTransactionSuccessful();
            }finally{db.endTransaction();}
            int at=queue.indexOf(list.get(n).song);
            post(()->{
                if(epoch!=m.playbackEpoch)return;
                m.shelf.dismissMenu();m.play(queue,at);
            });
        });
    }
}
