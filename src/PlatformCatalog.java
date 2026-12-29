package net.lumadsd.tv;

import java.io.IOException;
import java.net.URLEncoder;
import java.util.*;
import org.json.*;

/** Anonymous track metadata only. The imported source resolves audio on playback. */
final class PlatformCatalog {
    static final int PAGE=30;
    static final List<String> PLATFORMS=Arrays.asList("wy","kw","tx","kg");
    final JSONArray tracks=new JSONArray();
    boolean more;
    String note="";

    PlatformCatalog(){}

    static String url(String key,boolean fresh,String query,int page)throws Exception{
        if(!PLATFORMS.contains(key)||query.length()>120||page<1||page>100)throw new IOException();
        String q=URLEncoder.encode(query,"UTF-8").replace("+","%20");
        boolean find=!q.isEmpty();
        switch(key){
            case "wy":return find?
                "https://music.163.com/api/search/get/?type=1&limit="+PAGE+"&offset="+((page-1)*PAGE)+"&s="+q:
                "https://music.163.com/api/playlist/detail?id="+(fresh?"3779629":"3778678");
            case "kw":return find?
                "https://search.kuwo.cn/r.s?all="+q+"&ft=music&pn="+(page-1)+"&rn="+PAGE+"&client=kt&cluster=0&strategy=2012&encoding=utf8&rformat=json&ver=mbox&show_copyright_off=1":
                "https://kbangserver.kuwo.cn/ksong.s?from=pc&fmt=json&type=bang&data=content&id="+(fresh?17:16)+"&pn=0&rn=50";
            case "tx":return find?
                QqCatalog.searchUrl(query,page):
                "https://c.y.qq.com/v8/fcg-bin/fcg_v8_toplist_cp.fcg?format=json&topid="+(fresh?27:26)+"&song_begin=0&song_num=50";
            case "kg":return find?
                "https://mobileservice.kugou.com/api/v3/search/song?format=json&keyword="+q+"&page="+page+"&pagesize="+PAGE:
                "https://mobileservice.kugou.com/api/v3/rank/song?rankid=8888&page=1&pagesize=50&version=9108";
            default:throw new IOException();
        }
    }
    static PlatformCatalog fetch(String key,boolean fresh,String q,int page,WebAudio.Access allow,WebAudio.Session session)throws Exception{
        String url=url(key,fresh,q,page);
        if("tx".equals(key)&&!q.isEmpty())return QqCatalog.search(url,q,page,allow,session);
        return new PlatformCatalog(key,!q.isEmpty(),page,request(url,allow,session));
    }
    static JSONObject request(String url,WebAudio.Access allow,WebAudio.Session session)throws Exception{
        String raw=WebAudio.request(new JSONObject().put("url",url),allow,1536*1024,session);
        session.check();
        return new JSONObject(raw);
    }
    PlatformCatalog(String key,boolean find,int page,JSONObject data)throws Exception{
        JSONArray rows;
        int total;
        switch(key){
            case "wy":{
                JSONObject result=data.getJSONObject("result");
                rows=result.optJSONArray(find?"songs":"tracks");
                total=find?result.optInt("songCount"):-1;break;
            }
            case "kw":
                rows=data.optJSONArray(find?"abslist":"musiclist");total=data.optInt("TOTAL",-1);break;
            case "tx":
                if(find){
                    JSONObject result=QqCatalog.payload(data);
                    JSONObject meta=result.optJSONObject("meta");
                    if(meta!=null&&meta.optInt("curpage",page)!=page)throw new IOException();
                    rows=result.getJSONObject("body").getJSONObject("song").getJSONArray("list");
                    total=meta==null?-1:meta.optInt("sum",-1);
                }else{rows=data.optJSONArray("songlist");total=-1;}
                break;
            case "kg":{
                JSONObject result=data.getJSONObject("data");
                rows=result.optJSONArray("info");total=result.optInt("total",-1);break;
            }
            default:throw new IOException();
        }
        if(rows==null){if(find&&total==0)return;throw new IOException();}
        append(key,find,rows,0,find?PAGE:200,!find);
        if(!find&&tracks.length()==0)throw new IOException();
        more=find&&page<100&&rows.length()>=PAGE&&(total<0||total>PAGE*page);
    }
    void append(String key,boolean find,JSONArray rows,int start,int limit)throws Exception{
        append(key,find,rows,start,limit,false);
    }
    private void append(String key,boolean find,JSONArray rows,int start,int limit,boolean chart)throws Exception{
        Set<String> seen=new HashSet<>();
        for(int i=start;i<Math.min(rows.length(),start+limit);i++){
            JSONObject row=rows.optJSONObject(i);
            if(row==null)continue;
            try{
                JSONObject t=track(key,find,row,chart);
                if(t!=null&&seen.add(t.getString("id")))tracks.put(t);
            }catch(JSONException ignored){}
        }
        if(tracks.length()==0&&rows.length()>start)throw new IOException();
    }
    static String clean(String s){
        return SourceFormat.label(s.replace("\\\\u0026","&").replace("\\u0026","&")
            .replace("&nbsp;"," ").replace("&amp;","&").replace("&#39;","'").replace("&quot;","\""));
    }
    static String identifier(Object raw){
        if(raw==null||raw==JSONObject.NULL)return "";
        String id=raw.toString();
        return id.matches("[a-zA-Z0-9_-]{1,100}")&&!id.equals("0")&&!id.equals("null")?id:"";
    }
    private static String names(JSONArray artists,JSONObject ids,String provider)throws JSONException{
        ArrayList<String> names=new ArrayList<>();
        if(artists!=null)for(int i=0;i<artists.length();i++){
            JSONObject artist=artists.optJSONObject(i);
            if(artist==null)continue;
            String name=clean(artist.optString(provider.equals("kg")?"author_name":"name",""));
            if(name.isEmpty())continue;
            names.add(name);
            String id=identifier(artist.opt(provider.equals("tx")?"mid":provider.equals("kg")?"author_id":"id"));
            if(!id.isEmpty())ids.put(name,id);
        }
        return String.join(" / ",names);
    }
    private static JSONObject track(String key,boolean find,JSONObject s,boolean chart)throws Exception{
        JSONObject info=new JSONObject().put("source",key),ids=new JSONObject();
        String title,artist,album="",albumId="";
        Object mid;
        switch(key){
            case "wy":
                title=s.getString("name");mid=s.get("id");artist=names(s.optJSONArray("artists"),ids,key);
                if(s.optLong("duration")>0)info.put("duration",Math.round(s.optLong("duration")/1000.0));
                JSONObject a=s.optJSONObject("album");
                if(a!=null){
                    album=a.optString("name","");albumId=identifier(a.opt("id"));info.put("albumId",a.opt("id"));
                }
                break;
            case "kw":
                title=find?s.optString("SONGNAME",s.optString("NAME")):s.optString("name",s.optString("songname"));
                mid=s.optString(find?"MUSICRID":"musicrid",s.optString("id")).replaceFirst("^MUSIC_","");
                // Chart duration counts time on the chart, not audio seconds.
                int seconds=s.optInt(find?"DURATION":"song_duration");
                if(!find&&!chart&&seconds<=0)seconds=s.optInt("duration");
                if(seconds>0)info.put("duration",seconds);
                artist=clean(s.optString(find?"ARTIST":"artist",""));album=s.optString(find?"ALBUM":"album","");
                albumId=identifier(s.optString(find?"ALBUMID":"albumid",s.optString("albumId")));
                String[] parts=artist.split("&");
                String[] keys=clean(s.optString("allartistid",s.optString(find?"ARTISTID":"artistid"))).split("&");
                for(int i=0;i<Math.min(parts.length,keys.length);i++){
                    String value=identifier(keys[i]);
                    if(!value.isEmpty()&&!parts[i].trim().isEmpty())ids.put(parts[i].trim(),value);
                }
                artist=String.join(" / ",parts);
                break;
            case "tx":
                if(!find)s=s.getJSONObject("data");
                if(s.has("songInfo"))s=s.getJSONObject("songInfo");
                if(s.optInt("interval")>0)info.put("duration",s.optInt("interval"));
                boolean old=s.has("songmid");
                mid=s.get(old?"songmid":"mid");
                title=old?s.getString("songname"):s.optString("name",s.optString("title"));
                artist=names(s.optJSONArray("singer"),ids,key);
                info.put("songId",s.opt(old?"songid":"id"));
                JSONObject disc=s.optJSONObject("album");
                album=disc==null?s.optString("albumname",""):disc.optString("name",disc.optString("title"));
                albumId=identifier(disc==null?s.opt("albummid"):disc.opt("mid"));
                break;
            case "kg":
                String hash=s.getString("hash");
                mid=s.opt("audio_id");if(identifier(mid).isEmpty())mid=hash;
                title=s.optString("songname","");artist=names(s.optJSONArray("authors"),ids,key);
                if(artist.isEmpty())artist=s.optString("singername","");
                String filename=s.optString("filename","");
                int dash=filename.indexOf(" - ");
                if(artist.isEmpty()&&dash>=0)artist=filename.substring(0,dash);
                if(title.isEmpty())title=dash<0?filename:filename.substring(dash+3);
                if(s.optInt("duration")>0)info.put("duration",s.optInt("duration"));
                info.put("hash",hash);album=s.optString("album_name","");albumId=identifier(s.opt("album_id"));break;
            default:throw new IOException();
        }
        title=clean(title);album=clean(album);
        if(title.isEmpty()||identifier(mid).isEmpty())return null;
        info.put("songmid",mid).put("name",title).put("singer",clean(artist)).put("albumName",album);
        JSONObject row=SourceFormat.lx(key,info).put("album",album);
        if(!albumId.isEmpty())row.put("_albumId",albumId);
        if(ids.length()>0)row.put("_artistIds",ids);
        return row;
    }
}
