package net.lumadsd.tv;
import android.app.*;
import android.os.*;
import java.io.*;
import org.json.*;
import android.content.*;
import java.util.*;

/** Runs with each version's unmodified Java code, using only private, synthetic data. */
public final class UpdateCheck extends Instrumentation {
    Bundle args;
    @Override public void onCreate(Bundle b){super.onCreate(b);args=b;start();}
    void check(boolean ok,String name){if(!ok)throw new AssertionError(name);}
    void migration(String variant,boolean seed)throws Exception{
        Context c=getTargetContext();
        SharedPreferences prefs=c.getSharedPreferences("library",0);
        Catalog catalog=new Catalog(prefs);
        String check="Non-personal fixture "+variant;
        try(Index db=new Index(c)){
            Song first=new Song("q","收藏/序曲.dff");
            Song second=new Song("l","合辑/音乐.flac");
            second.cue=true;second.from=12333;second.to=38000;second.title="合辑单曲";
            Song third=new Song("q","合辑/音乐.flac");
            third.cue=true;third.from=12333;third.to=38000;third.title="另一个库";
            if(seed){
                check(catalog.entries.size()==0,"isolated database");
                Catalog.Entry remote=new Catalog.Entry("q","远程","fixture.invalid/demo","reader",Library.crypt(check,true),"","收藏/");
                catalog.save(null,remote,false);
                Catalog.Entry local=new Catalog.Entry("l","本地","local","","","合辑/","合辑/分组/");
                catalog.addFolder(new Catalog.Entry("g","目录","","","","",""),local);
                catalog.select(local);
                db.put(first,1);db.put(second,1);db.put(third,1);
                db.link(Index.FAV,second);db.link("p:夜曲",first);db.link("p:夜曲",third);
                db.link(Index.REC,first);db.link(Index.REC,second);
                db.queue(Arrays.asList(first,second,third));
                prefs.edit().putString("last",second.key()).putLong("resume",17200).putInt("lyricSize",18).putBoolean("online",false).commit();
            }
            check(catalog.entries.size()==3&&catalog.active.id.equals("l")&&catalog.owner(catalog.active).id.equals("g"),"libraries");
            check(catalog.active.dir.equals("合辑/分组/")&&catalog.entries.get(0).dir.equals("收藏/"),"folder positions");
            check(!prefs.getString("catalog","").contains(check)&&Library.crypt(catalog.entries.get(0).cipher,false).equals(check),"encrypted marker");
            check(db.has(Index.FAV,second)&&!db.has(Index.FAV,third),"favorites isolation");
            if(db.db().getVersion()>=3){
                if(prefs.getBoolean("savedArtist",false))check("Demo".equals(db.artists().get("demo")),"upgrade kept artist");
                db.artist("demo","Demo",true);
                try(Index again=new Index(c)){
                    check("Demo".equals(again.artists().get("demo")),"artist persisted");
                    again.artist("demo","Demo",false);
                }
                check(db.artists().isEmpty()&&db.has(Index.FAV,second),"independent favorites");
                db.artist("demo","Demo",true);
                prefs.edit().putBoolean("savedArtist",true).commit();
            }
            if(db.db().getVersion()>=4){
                Song upgraded=db.list(Index.FAV).get(0);
                check(upgraded.channels==0&&upgraded.sampleRate==0&&upgraded.bitDepth==0,"legacy stream properties unknown");
                db.exclude("demo","Demo",true);
                db.feedback(third.key(),false);
                try(Index again=new Index(c)){
                    check(again.excludedArtists().containsKey("demo")&&again.artists().containsKey("demo"),"exclusions independent");
                    check(Integer.valueOf(-1).equals(again.feedback().get(third.key())),"listening table persisted");
                    again.exclude("demo","Demo",false);again.clearFeedback();
                }
            }
            check(db.list("p:夜曲").size()==2&&db.list("p:夜曲").get(1).key().equals(third.key()),"playlist order");
            check(db.list(Index.REC).size()==2&&db.list(Index.REC).get(0).key().equals(second.key()),"history");
            List<Song> q=db.list(Index.QUEUE);
            check(q.size()==3&&q.get(0).key().equals(first.key())&&q.get(1).key().equals(second.key())&&q.get(2).key().equals(third.key()),"queue order");
            check(q.get(1).cue&&q.get(1).from==12333&&q.get(1).to==38000&&q.get(1).title.equals(second.title),"cue");
            check(prefs.getString("last","").equals(q.get(1).key())&&prefs.getLong("resume",0)==17200,"resume");
            check(!prefs.getBoolean("online",true)&&prefs.getInt("lyricSize",0)==18,"lyrics preferences");
        }
    }
    void reject(JSONObject body,String name)throws Exception{
        try{new Updates.Release(body);throw new AssertionError(name);}catch(IOException ok){}
    }
    JSONObject release(String version)throws Exception{
        String file=Updates.asset(version);
        JSONObject asset=new JSONObject().put("name",file).put("size",42).put("digest","sha256:"+args.getString("digest"))
            .put("browser_download_url",Updates.PAGE+"/download/v"+version+"/"+file);
        return new JSONObject().put("tag_name","v"+version).put("draft",false)
            .put("prerelease",version.contains("-")).put("assets",new JSONArray().put(asset));
    }
    void channels()throws Exception{
        JSONObject broken=release("2.0.0-rc.3");
        broken.getJSONArray("assets").getJSONObject(0).put("digest","bad");
        JSONObject foreign=release("2.0.0-rc.4");
        foreign.getJSONArray("assets").getJSONObject(0).put("browser_download_url","https://example.org/a.apk");
        JSONArray rows=new JSONArray().put(release("1.0.0-rc.10")).put(release("1.0.0-rc.2"))
            .put(release("1.0.0-beta.30")).put(release("0.9.14")).put(broken).put(foreign)
            .put(release("3.0.0-rc.1").put("draft",true)).put(release("4.0.0-rc.2").put("prerelease",false));
        check(Updates.newest(rows,false).version.equals("0.9.14"),"stable only");
        check(Updates.newest(rows,true).version.equals("1.0.0-rc.10"),"numeric candidate, verified variant");
        rows.put(release("1.0.0"));
        check(Updates.newest(rows,true).version.equals("1.0.0"),"promote to stable");
        check(Updates.compare("0.9.14","1.0.0-rc.1")<0,"no downgrade");
        reject(release("1.0.0-rc.1"),"stable rejected preview");
        String repo="example/LumaDSD",base="https://gitee.com/"+repo;
        List<String> calls=new ArrayList<>();
        Updates.Reader down=url->{
            calls.add(url);
            if(url.startsWith("https://api.github.com/"))throw new IOException();
            return release("1.0.0").toString();
        };
        Updates.Release normal=Updates.latest(false,repo,url->{calls.add(url);return release("1.0.0").toString();});
        check(calls.size()==1&&normal.url.startsWith(Updates.PAGE+"/"),"GitHub first");
        check(normal.backup.equals(base+"/releases/download/v1.0.0/"+Updates.asset("1.0.0")),"pinned backup");
        calls.clear();
        Updates.Release backup=Updates.latest(false,repo,down);
        check(calls.size()==2&&calls.get(1).equals(base+"/raw/master/latest.json"),"stable fallback");
        check(backup.url.equals(normal.backup)&&backup.backup==null,"no fallback loop");
        for(String target:new String[]{"","../other","a/b/c"}){
            calls.clear();
            try{Updates.latest(false,target,down);throw new AssertionError("unexpected mirror");}
            catch(IOException expected){check(calls.size()==1,"disabled mirror");}
        }
        Updates.Release promoted=Updates.latest(true,repo,url->rows.toString());
        check(promoted.backup.equals(normal.backup),"stable promotion keeps pinned fallback");
        calls.clear();
        Updates.Release test=Updates.latest(true,repo,url->{
            calls.add(url);
            if(!url.startsWith(base))throw new IOException();
            return release("1.0.1-rc.7").toString();
        });
        check(calls.size()==2&&calls.get(1).equals(base+"/raw/master/testing.json"),"isolated test manifest");
        check(test.url.equals(base+"/releases/download/v1.0.1-rc.7/"+Updates.asset("1.0.1-rc.7")),"test fallback");
        try{
            Updates.latest(false,repo,url->release("1.0.1-rc.1").toString());
            throw new AssertionError("mirror preview");
        }catch(IOException expected){}
        JSONObject corrupt=release("2.0.0");
        corrupt.getJSONArray("assets").getJSONObject(0).put("digest","bad");
        try{
            Updates.latest(false,repo,url->url.startsWith(base)?corrupt.toString():"{}");
            throw new AssertionError("unverified mirror");
        }catch(IOException|JSONException expected){}
    }
    @Override public void onStart(){
        Bundle out=new Bundle();
        try{
            String variant=args.getString("variant"),prev=args.getString("current"),v=args.getString("latest");
            check(getTargetContext().getPackageName().equals("net.lumadsd.upcheck"),"package");
            migration(variant,"1".equals(args.getString("seed")));
            if(prev.equals(args.getString("build")))channels();
            String name="LumaDSD-"+variant+"-"+v+".apk";
            byte[] data;
            try(InputStream s=getTargetContext().getAssets().open("release.json")){data=s.readAllBytes();}
            JSONObject r=new JSONObject(new String(data,"UTF-8"));
            Updates.Release result=new Updates.Release(r);
            check(result.version.equals(v)&&result.url.endsWith("/"+name),"matching asset");
            check(result.digest.equals("sha256:"+args.getString("digest"))&&result.bytes==Long.parseLong(args.getString("bytes")),"metadata");
            check(Integer.signum(Updates.compare(result.version,prev))==(v.equals(prev)?0:1),"compare");
            check(Updates.compare("0.10.0","0.9.99")>0&&Updates.compare("0.9.2","1.0.0")<0,"semver");
            reject(new JSONObject(r.toString()).put("prerelease",true),"prerelease");
            reject(new JSONObject(r.toString()).put("tag_name","v"+v+"-rc.1"),"candidate");
            reject(new JSONObject(r.toString()).put("draft",true),"draft");
            reject(new JSONObject(r.toString()).put("tag_name","bad"),"tag");
            JSONArray list=r.getJSONArray("assets");
            for(int i=0;i<list.length();i++){
                JSONObject a=list.getJSONObject(i);
                if(!a.getString("name").equals(name))continue;
                for(String key:new String[]{"name","size","digest","browser_download_url"}){
                    Object x=a.get(key);
                    a.put(key,key.equals("size")?0:"invalid");reject(r,key);a.put(key,x);
                }
            }
            out.putString("stream","PASS "+prev+" "+variant+" library, queue, resume, "+name+", 8 invalid cases\n");
            finish(Activity.RESULT_OK,out);
        }catch(Throwable problem){
            out.putString("stream","FAIL "+problem.toString()+"\n");finish(Activity.RESULT_CANCELED,out);
        }
    }
}
