package net.lumadsd.tv;

import android.content.*;
import android.database.Cursor;
import android.database.sqlite.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.json.*;

/** Shared by the UI and the system job. No network or plugin code runs under the commit lock. */
final class SourceStore extends SQLiteOpenHelper {
    private static final String PRIVATE_ROOT="LUMA-PRIVATE:";
    private static final Set<String> checking=ConcurrentHashMap.newKeySet();
    private final Context app;
    final SharedPreferences prefs;
    private volatile boolean closed;
    SourceStore(Context context){
        super(context.getApplicationContext(),"sources.db",null,1);
        app=context.getApplicationContext();
        prefs=app.getSharedPreferences("sources",0);
    }
    public void onCreate(SQLiteDatabase d){
        d.execSQL("CREATE TABLE payload(source TEXT, path TEXT, data TEXT, PRIMARY KEY(source,path))");
    }
    public void onUpgrade(SQLiteDatabase d,int old,int now){}
    public void close(){closed=true;super.close();}
    void save(String id,String path,JSONObject value,boolean protect)throws Exception{
        String raw=value.toString();
        if(raw==null||raw.length()>600000)throw new IOException();
        if(protect)raw=PRIVATE_ROOT+Library.crypt(raw,true);
        getWritableDatabase().execSQL("INSERT OR REPLACE INTO payload VALUES(?,?,?)",new Object[]{id,path,raw});
    }
    JSONObject read(String id,String path)throws Exception{
        try(Cursor c=getReadableDatabase().rawQuery("SELECT data FROM payload WHERE source=? AND path=?",new String[]{id,path})){
            if(!c.moveToFirst())throw new IOException();
            String raw=c.getString(0);
            if(raw.startsWith(PRIVATE_ROOT))raw=Library.crypt(raw.substring(PRIVATE_ROOT.length()),false);
            return new JSONObject(raw);
        }
    }
    static boolean enabled(SharedPreferences prefs,String id){
        return prefs.contains(id)&&!prefs.getBoolean("off."+id,false);
    }
    static void capabilities(JSONObject data,JSONObject info)throws Exception{
        String kind=info.getString("kind");
        if("LX".equals(kind)&&info.getJSONObject("sources").length()>0){
            data.put("sources",info.getJSONObject("sources"));
            if(info.optBoolean("losslessFirst"))data.put("losslessFirst",true);
        }else if("MusicFree".equals(kind)){
            data.put("name",SourceFormat.label(info.optString("name",data.getString("name")))).put("caps",info);
        }else throw new IOException();
        data.put("kind",kind);
    }
    List<String> due(){
        ArrayList<String> ids=new ArrayList<>();
        long now=System.currentTimeMillis();
        for(String key:prefs.getAll().keySet()){
            if(!key.startsWith("feed."))continue;
            String id=key.substring(5);
            if(enabled(prefs,id)&&SourceFeed.due(now,prefs.getLong("checked."+id,0)))ids.add(id);
        }
        return ids;
    }
    final class Binding {
        final String id,revision,feed;
        Binding(String id){
            this.id=id;
            revision=prefs.getString("rev."+id,"");
            feed=prefs.getString("feed."+id,null);
        }
        boolean valid(){
            return !closed&&feed!=null&&enabled(prefs,id)&&!Thread.currentThread().isInterrupted()&&
                revision.equals(prefs.getString("rev."+id,""))&&feed.equals(prefs.getString("feed."+id,null));
        }
        void requireCurrent()throws IOException{if(!valid())throw new IOException();}
        // A newly unlocked subscription may still have to wait for consent or playback.
        // Keep the installed version usable and retain the wrapped key for the retry.
        SharedPreferences.Editor retain(String wrapped)throws Exception{
            SharedPreferences.Editor edit=prefs.edit().remove("locked."+id);
            if(wrapped!=null){
                if(!prefs.getBoolean("protected."+id,false))save(id,"",read(id,""),true);
                edit.putBoolean("protected."+id,true).putString("unlock."+id,wrapped);
            }
            return edit;
        }
        void retry(){
            synchronized(SourceStore.class){
                if(valid())prefs.edit().putLong("checked."+id,System.currentTimeMillis()-SourceFeed.DAY+3600000L).apply();
            }
        }
        String apply(String raw,String wrapped)throws Exception{
            requireCurrent();
            String hash=SourceFeed.digest(raw),version=SourceFeed.version(raw);
            boolean changed=!hash.equals(prefs.getString("digest."+id,""));
            boolean older=changed&&SourceFeed.older(prefs.getString("version."+id,""),version);
            if(!changed||older){
                synchronized(SourceStore.class){
                    requireCurrent();
                    SharedPreferences.Editor edit=(older?prefs.edit():retain(wrapped)).remove("pending."+id).remove("request."+id);
                    edit.putLong("checked."+id,System.currentTimeMillis()).apply();
                }
                return older?"远端版本较旧，已保留当前版本":"已是最新内容";
            }
            JSONObject data=SourceFormat.parse(raw);
            String kind=prefs.getString("kind."+id,"");
            if("歌单".equals(kind)!=data.has("tracks"))throw new IOException();
            if(data.has("script")){
                AtomicReference<String> request=new AtomicReference<>();
                AtomicBoolean failed=new AtomicBoolean();
                JSONObject info=null;
                try{
                    info=PluginService.run(app,data.getString("script"),new JSONObject().put("op","init")
                        .put("name",data.getString("name")),input->{
                        if(failed.get()||request.get()!=null)return null;
                        try{
                            return WebAudio.request(new JSONObject(input),host->{
                                requireCurrent();
                                if(!prefs.getStringSet("hosts."+id,Collections.emptySet()).contains(host)){
                                    request.compareAndSet(null,host);
                                    throw new IOException();
                                }
                            },320*1024);
                        }catch(Exception|StackOverflowError e){failed.set(true);return null;}
                    });
                }catch(IOException e){if(request.get()==null)throw e;}
                // A plugin can catch its own network errors. Never activate a partially initialized update.
                if(request.get()!=null){
                    synchronized(SourceStore.class){
                        requireCurrent();
                        retain(wrapped).putString("request."+id,request.get()).putBoolean("pending."+id,true)
                            .putLong("checked."+id,System.currentTimeMillis()).apply();
                    }
                    return "等待域名授权";
                }
                if(failed.get()||info==null)throw new IOException();
                capabilities(data,info);
            }
            if(!kind.equals(data.getString("kind"))||data.getString("name").isEmpty())throw new IOException();
            synchronized(SourceStore.class){
                requireCurrent();
                if(Online.playing(id)){
                    retain(wrapped).putBoolean("pending."+id,true).remove("checked."+id).apply();
                    return "当前音源正在播放，稍后自动更新";
                }
                String name=prefs.getString(id,"");
                if(name.equals(read(id,"").optString("name")))name=data.getString("name");
                boolean protect=wrapped!=null||prefs.getBoolean("protected."+id,false);
                boolean search=!"MusicFree".equals(kind)||data.getJSONObject("caps").optBoolean("search");
                save(id,"",data,protect);
                SharedPreferences.Editor edit=prefs.edit();
                Online.recordFeed(edit,id,raw,feed,wrapped);
                edit.putString(id,name).putBoolean("protected."+id,protect).putBoolean("search."+id,search)
                    .putString("rev."+id,UUID.randomUUID().toString()).apply();
            }
            return "已更新";
        }
    }
    interface Locked {void show(Binding binding,SourceEnvelope box);}
    String update(String id,boolean manual,Online.LinkReader reader,Locked locked){
        if(!checking.add(id))return "正在检查此音源";
        Binding b=new Binding(id);
        try{
            if(!b.valid())return "";
            if(Online.playing(id))return "当前音源正在播放，稍后自动更新";
            if(!manual&&!SourceFeed.due(System.currentTimeMillis(),prefs.getLong("checked."+id,0)))return "";
            String wire=reader.get(Library.crypt(b.feed,false));
            b.requireCurrent();
            String wrapped=prefs.getString("unlock."+id,null);
            if(!SourceEnvelope.locked(wire)){
                if(wrapped!=null)throw new SourceEnvelope.Problem("加密订阅返回了明文，已保留当前音源");
                return b.apply(wire,null);
            }
            SourceEnvelope box=new SourceEnvelope(wire);
            String raw=null;
            if(wrapped!=null){
                try{raw=box.reopen(Library.crypt(wrapped,false));}
                catch(Exception changed){/* The user can unlock from subscription management. */}
            }
            if(raw!=null)return b.apply(raw,wrapped);
            synchronized(SourceStore.class){
                b.requireCurrent();
                prefs.edit().putBoolean("locked."+id,true).remove("pending."+id).remove("request."+id)
                    .putLong("checked."+id,System.currentTimeMillis()).apply();
            }
            if(manual&&locked!=null)locked.show(b,box);
            return "";
        }catch(Exception|StackOverflowError e){
            b.retry();
            return e instanceof SourceDownload.ShareProblem||e instanceof SourceEnvelope.Problem?
                e.getMessage():"检查失败，已保留当前音源";
        }finally{checking.remove(id);}
    }
}
