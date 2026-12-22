package net.lumadsd.tv;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import org.json.*;

/** Anonymous HTTPS requests only. No account, audio upload, proxy or redirects. */
final class LyricSources {
    static final String[] NAMES={"LRCLIB","QQ 音乐","网易云音乐"};
    static final int ALL=(1<<NAMES.length)-1;
    static final int NETEASE=1<<2;
    static LyricMatch match(String name,String credits,long ms){
        // Keep kana-containing titles and performers in the original script.
        if((name+credits).matches("(?s).*[ぁ-ヿｦ-ﾟ].*"))
            return new LyricMatch(name,credits,ms,s->s);
        return new LyricMatch(name,credits,ms,LyricSources::simplify);
    }
    static synchronized String simplify(String value){
        if(value.codePoints().noneMatch(c->c>=0x3400&&c<=0x9fff))return value;
        if(android.os.Build.VERSION.SDK_INT>=29)try{
            return Chinese.FOLD.transliterate(value);
        }catch(RuntimeException|LinkageError ignored){}
        return LyricMatch.basicFold(value);
    }
    private static final class Chinese {
        static final android.icu.text.Transliterator FOLD=android.icu.text.Transliterator.getInstance("Traditional-Simplified");
    }
    static final class Target {
        final int provider;
        final long id;
        private Target(int provider,long id){this.provider=provider;this.id=id;}
        static Target from(JSONObject row){
            JSONObject info=row.optJSONObject("musicInfo");
            String platform=row.optString("source");
            if(info==null||!platform.equals(info.optString("source",platform)))return null;
            boolean qq="tx".equals(platform);
            if(!qq&&!"wy".equals(platform))return null;
            String number=info.optString(qq?"songId":"songmid");
            if(!number.matches("[1-9][0-9]{0,17}"))return null;
            return new Target(qq?1:2,Long.parseLong(number));
        }
        boolean enabled(int mask){return (mask&(1<<provider))!=0;}
    }
    static String names(int mask){
        List<String> list=new ArrayList<>();
        for(int i=0;i<NAMES.length;i++)if((mask&(1<<i))!=0)list.add(NAMES[i]);
        return String.join("、",list);
    }
    static final class Hit {
        final String name,artist,text,source;
        final boolean timed,direct,words,preferredWords;
        final int seconds,score,gap;
        Hit(String name,String artist,int seconds,String text,int provider,LyricMatch match){
            this(name,artist,seconds,text,provider,match,false);
        }
        Hit(String name,String artist,int seconds,String text,int provider,LyricMatch match,boolean direct){
            this.name=name;this.artist=artist;this.seconds=seconds;this.text=text;
            this.direct=direct;
            gap=direct?0:match.alternateGap(name,artist,seconds);
            source=NAMES[provider]+(gap>0?" · 时长差 "+gap+" 秒":"");
            Lrc parsed=Lrc.parse(text);
            timed=parsed.timed&&parsed.lines.size()>1;
            words=timed&&parsed.words;
            score=direct?LyricMatch.EXACT+1+(timed?LyricMatch.SYNC:0):match.score(name,artist,seconds,timed);
            // Only a close duration and matching credits can displace an exact line track.
            preferredWords=words&&(direct||score>=0&&match.duration>0&&seconds>0&&
                Math.abs(Math.round(match.duration/1000.0)-seconds)<=2);
        }
    }
    static final class Results {
        final ArrayList<Hit> hits=new ArrayList<>();
        Hit previewed;
        int failed;
        void merge(List<Hit> items){
            items.sort(Comparator.comparing((Hit h)->!h.timed)
                    .thenComparing(h->h.gap>0)
                    .thenComparing(h->!h.preferredWords)
                    .thenComparingInt(h->-h.score).thenComparing(h->!h.words).thenComparingInt(h->h.gap).thenComparing(h->h.source));
            Set<String> seen=new HashSet<>();
            for(Hit h:items)if(seen.add(LyricMatch.identity(h.name,h.artist,h.seconds,h.text)))hits.add(h);
        }
    }
    private final ExecutorService workers=Executors.newFixedThreadPool(NAMES.length);
    void close(){workers.shutdownNow();}
    Results search(int mask,LyricMatch match,String manual,Target target,BooleanSupplier active,
                   java.util.function.Consumer<Hit> preview)throws InterruptedException{
        Results result=new Results();
        List<Hit> found=Collections.synchronizedList(new ArrayList<>());
        // Only query the opted-in word provider when the original has line timing.
        if(manual==null&&target!=null&&target.enabled(mask)){
            Query q=new Query(target.provider,match,null,active,found);
            try{
                if(q.direct(target.id)){
                    Hit original=found.get(0);
                    if(original.words||(mask&NETEASE)==0){
                        result.merge(found);return result;
                    }
                    mask=NETEASE;
                    preview.accept(original);
                    result.previewed=original;
                }
            }catch(Exception ignored){/* A failed ID lookup can still use metadata search. */}
        }
        if(!active.getAsBoolean()||manual==null&&(match.title.isEmpty()||match.artist.isEmpty())){
            result.merge(found);return result;
        }
        CompletionService<Boolean> tasks=new ExecutorCompletionService<>(workers);
        boolean waitForWords=(mask&NETEASE)!=0;
        long resolved=target!=null&&target.provider==2&&!found.isEmpty()?target.id:0;
        List<Future<Boolean>> pending=new ArrayList<>();
        long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(10);
        try{
            for(int i=0;i<NAMES.length;i++){
                if((mask&(1<<i))==0)continue;
                Query q=new Query(i,match,manual,active,found);
                q.skipId=resolved;
                pending.add(tasks.submit(()->{q.run();return true;}));
            }
            int remaining=pending.size();
            while(remaining>0&&active.getAsBoolean()&&System.nanoTime()<end){
                Future<Boolean> done=tasks.poll(120,TimeUnit.MILLISECONDS);
                if(done==null)continue;
                remaining--;
                try{done.get();}catch(ExecutionException e){result.failed++;}
                // A faster line-only response must not cancel a pending YRC search.
                if(manual==null){
                    synchronized(found){
                        if(found.stream().anyMatch(h->h.score==LyricMatch.EXACT+LyricMatch.SYNC&&
                                (h.preferredWords||!waitForWords)))break;
                    }
                }
            }
            result.failed+=remaining;
        }finally{
            for(Future<?> f:pending)f.cancel(true);
        }
        result.merge(new ArrayList<>(found));
        return result;
    }
    private static String enc(String s)throws UnsupportedEncodingException{
        return URLEncoder.encode(s,"UTF-8").replace("+","%20");
    }
    private static final class Query {
        final int provider;
        final LyricMatch match;
        final String manual,words;
        final BooleanSupplier active;
        final List<Hit> found;
        Query(int provider,LyricMatch m,String manual,BooleanSupplier active,List<Hit> hits){
            this.provider=provider;match=m;this.manual=manual;this.active=active;found=hits;
            words=manual!=null?manual:m.base+" "+m.lead;
        }
        void check()throws InterruptedIOException{
            if(Thread.currentThread().isInterrupted()||!active.getAsBoolean())throw new InterruptedIOException();
        }
        boolean resolvingId;
        long skipId;
        String get(String url)throws Exception{
            check();
            HttpURLConnection c=(HttpURLConnection)new URL(url).openConnection();
            c.setRequestProperty("User-Agent","LumaDSD/1.0.0-rc.2");
            c.setConnectTimeout(resolvingId?2500:4000);c.setReadTimeout(resolvingId?3000:5000);c.setInstanceFollowRedirects(false);
            try{
                if(c.getResponseCode()!=200)throw new IOException();
                try(InputStream in=c.getInputStream();ByteArrayOutputStream data=new ByteArrayOutputStream()){
                    byte[] buf=new byte[8192];int n;
                    while((n=in.read(buf))!=-1){
                        check();
                        if(data.size()+n>3*1024*1024)throw new IOException();
                        data.write(buf,0,n);
                    }
                    return data.toString("UTF-8");
                }
            }finally{c.disconnect();}
        }
        boolean accept(String title,String artist,int sec,String text)throws Exception{
            return accept(title,artist,sec,text,false);
        }
        boolean accept(String title,String artist,int sec,String text,boolean direct)throws Exception{
            if(text==null||text.trim().isEmpty()||text.length()>256*1024)return false;
            check();
            Hit h=new Hit(title,artist,sec,text,provider,match,direct);
            if(manual==null&&h.score<0&&(h.gap==0||!match.fitsAlternate(Lrc.parse(text))))return false;
            if(!LyricMatch.usable(text,manual==null?match.duration:0))return false;
            found.add(h);
            return h.timed;
        }
        boolean direct(long id)throws Exception{
            resolvingId=true;
            String text;
            if(provider==2)text=neteaseText(id);
            else{
                JSONObject batch=qqBatch().put("l0",qqLyrics(id));
                JSONObject part=qqReply(batch).getJSONObject("l0");
                if(part.optInt("code",-1)!=0)throw new IOException();
                text=qqText(part.getJSONObject("data"),id);
            }
            return accept(match.title,match.artist,(int)Math.round(match.duration/1000.0),text,true);
        }
        void run()throws Exception{
            if(words.length()>500)throw new IOException();
            if(provider==0)lrclib();
            else if(provider==1)qq();
            else netease();
        }
        void lrclib()throws Exception{
            Set<String> queries=new LinkedHashSet<>();
            if(manual!=null)queries.add("q="+enc(manual));
            else{
                queries.add("track_name="+enc(match.title)+"&artist_name="+enc(match.artist));
                if(match.canRetry())queries.add("track_name="+enc(match.base)+"&artist_name="+enc(match.lead));
                if(match.folded()){
                    queries.add("track_name="+enc(match.originalTitle)+"&artist_name="+enc(match.originalArtist));
                    if(match.canRetry())queries.add("track_name="+enc(LyricMatch.base(match.originalTitle))
                            +"&artist_name="+enc(LyricMatch.lead(match.originalArtist)));
                }
            }
            for(String query:queries){
                JSONArray rows=new JSONArray(get("https://lrclib.net/api/search?"+query));
                boolean timed=false;
                for(int i=0;i<Math.min(20,rows.length());i++){
                    JSONObject o=rows.getJSONObject(i);
                    String text=o.optString("syncedLyrics","");
                    if(o.isNull("syncedLyrics")||text.trim().isEmpty())text=o.isNull("plainLyrics")?"":o.optString("plainLyrics");
                    timed|=accept(o.optString("trackName"),o.optString("artistName"),(int)Math.round(o.optDouble("duration",0)),text);
                }
                if(timed)return;
            }
        }
        String credits(JSONArray artists)throws JSONException{
            List<String> list=new ArrayList<>();
            for(int i=0;i<artists.length();i++)list.add(artists.getJSONObject(i).getString("name"));
            return String.join("/",list);
        }
        void netease()throws Exception{
            JSONObject response=new JSONObject(get("https://music.163.com/api/search/get/?s="+enc(words)+"&type=1&limit=15&offset=0"));
            if(response.optInt("code")!=200)throw new IOException();
            JSONArray rows=response.getJSONObject("result").optJSONArray("songs");
            if(rows==null)return;
            int attempts=0;
            // Spend the limited lyric lookups on strict versions first.
            for(int pass=0;pass<(manual==null?2:1);pass++)
            for(int i=0;i<rows.length()&&attempts<(manual==null?3:4);i++){
                JSONObject o=rows.getJSONObject(i);
                if(o.optLong("id")==skipId)continue;
                String title=o.getString("name"),artist=credits(o.getJSONArray("artists"));
                int seconds=(int)Math.round(o.optLong("duration")/1000.0);
                if(manual==null&&(pass==0?match.score(title,artist,seconds,false)<0:
                        match.alternateGap(title,artist,seconds)==0))continue;
                attempts++;
                String text=neteaseText(o.getLong("id"));
                if(accept(title,artist,seconds,text)&&manual==null&&Lrc.parse(text).words&&
                        match.score(title,artist,seconds,false)==LyricMatch.EXACT)return;
            }
        }
        String neteaseText(long id)throws Exception{
            try{
                JSONObject v1=new JSONObject(get("https://music.163.com/api/song/lyric/v1?id="+id+
                    "&lv=-1&kv=-1&tv=-1&yv=-1&rv=-1&ytv=-1&yrv=-1"));
                JSONObject yrc=v1.optJSONObject("yrc"),normal=v1.optJSONObject("lrc");
                if(yrc!=null){
                    String enhanced=Lrc.enhanced(yrc.optString("lyric",""));
                    if(!enhanced.isEmpty()&&LyricMatch.usable(enhanced,match.duration))return enhanced;
                }
                if(normal!=null&&!normal.isNull("lyric")&&LyricMatch.synchronizedText(normal.optString("lyric")))
                    return normal.optString("lyric");
            }catch(IOException|JSONException ignored){/* Fall back to the line-timed endpoint. */}
            JSONObject body=new JSONObject(get("https://music.163.com/api/song/lyric?id="+id+"&lv=1&kv=1&tv=-1"));
            if(body.optInt("code")!=200)throw new IOException();
            JSONObject lrc=body.optJSONObject("lrc");
            return lrc==null||lrc.isNull("lyric")?"":lrc.optString("lyric");
        }
        JSONObject request(String module,String method,JSONObject param)throws JSONException{
            return new JSONObject().put("module",module).put("method",method).put("param",param);
        }
        JSONObject qqBatch()throws JSONException{
            return new JSONObject().put("comm",new JSONObject().put("ct",19).put("cv",0));
        }
        JSONObject qqLyrics(long id)throws JSONException{
            return request("music.musichallSong.PlayLyricInfo","GetPlayLyricInfo",
                new JSONObject().put("songID",id).put("qrc",0).put("trans",0).put("roma",0));
        }
        JSONObject qqReply(JSONObject batch)throws Exception{
            JSONObject reply=new JSONObject(get("https://u.y.qq.com/cgi-bin/musicu.fcg?data="+enc(batch.toString())));
            if(reply.optInt("code",-1)!=0)throw new IOException();
            return reply;
        }
        String qqText(JSONObject data,long id){
            if(data.optLong("songID",id)!=id||data.optInt("crypt")!=0||data.isNull("lyric"))return "";
            try{return new String(Base64.getDecoder().decode(data.optString("lyric").trim()),StandardCharsets.UTF_8);}
            catch(IllegalArgumentException ignored){return "";}
        }
        void qq()throws Exception{
            JSONObject search=new JSONObject(get("https://c.y.qq.com/splcloud/fcgi-bin/smartbox_new.fcg?format=json&key="+enc(words)));
            if(search.optInt("code",-1)!=0)throw new IOException();
            JSONObject group=search.getJSONObject("data").optJSONObject("song");
            JSONArray rows=group==null?null:group.optJSONArray("itemlist");
            if(rows==null)return;
            JSONObject batch=qqBatch();
            List<Long> ids=new ArrayList<>();
            for(int i=0;i<rows.length()&&ids.size()<3;i++){
                JSONObject o=rows.getJSONObject(i);
                long id=o.optLong("id");
                String mid=o.optString("mid");
                if(id<=0||!mid.matches("[A-Za-z0-9]{1,32}")||ids.contains(id))continue;
                int n=ids.size();ids.add(id);
                batch.put("d"+n,request("music.pf_song_detail_svr","get_song_detail_yqq",
                        new JSONObject().put("song_mid",mid).put("song_type",0)));
                batch.put("l"+n,qqLyrics(id));
            }
            if(ids.isEmpty())return;
            JSONObject reply=qqReply(batch);
            boolean ok=false;
            for(int i=0;i<ids.size();i++){
                JSONObject d=reply.optJSONObject("d"+i),l=reply.optJSONObject("l"+i);
                if(d==null||l==null||d.optInt("code",-1)!=0||l.optInt("code",-1)!=0)continue;
                JSONObject t=d.getJSONObject("data").getJSONObject("track_info"),a=l.getJSONObject("data");
                long id=ids.get(i);
                if(t.optLong("id")!=id||a.optLong("songID",id)!=id)continue;
                ok=true;
                accept(t.getString("title"),credits(t.getJSONArray("singer")),t.getInt("interval"),qqText(a,id));
            }
            if(!ok)throw new IOException();
        }
    }
}
