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
                "https://c.y.qq.com/soso/fcgi-bin/client_search_cp?format=json&n="+PAGE+"&p="+page+"&w="+q:
                "https://c.y.qq.com/v8/fcg-bin/fcg_v8_toplist_cp.fcg?format=json&topid="+(fresh?27:26)+"&song_begin=0&song_num=50";
            case "kg":return find?
                "https://mobileservice.kugou.com/api/v3/search/song?format=json&keyword="+q+"&page="+page+"&pagesize="+PAGE:
                "https://mobileservice.kugou.com/api/v3/rank/song?rankid=8888&page=1&pagesize=50&version=9108";
            default:throw new IOException();
        }
    }
    static PlatformCatalog fetch(String key,boolean fresh,String q,int page,WebAudio.Access allow,WebAudio.Session session)throws Exception{
        String raw=WebAudio.request(new JSONObject().put("url",url(key,fresh,q,page)),allow,1536*1024,session);
        session.check();
        return new PlatformCatalog(key,!q.isEmpty(),page,new JSONObject(raw));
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
                    JSONObject song=data.getJSONObject("data").getJSONObject("song");
                    rows=song.optJSONArray("list");total=song.optInt("totalnum",-1);
                }else{rows=data.optJSONArray("songlist");total=-1;}
                break;
            case "kg":{
                JSONObject result=data.getJSONObject("data");
                rows=result.optJSONArray("info");total=result.optInt("total",-1);break;
            }
            default:throw new IOException();
        }
        if(rows==null){if(find&&total==0)return;throw new IOException();}
        Set<String> seen=new HashSet<>();
        for(int i=0;i<Math.min(rows.length(),find?PAGE:200);i++){
            JSONObject row=rows.optJSONObject(i);
            if(row==null)continue;
            try{
                JSONObject t=track(key,find,row);
                if(t!=null&&seen.add(t.getString("id")))tracks.put(t);
            }catch(JSONException ignored){}
        }
        if(tracks.length()==0&&(!find||rows.length()>0))throw new IOException();
        more=find&&page<100&&rows.length()>=PAGE&&(total<0||total>PAGE*page);
    }
    static String clean(String s){
        return SourceFormat.label(s.replace("\\\\u0026","&").replace("\\u0026","&")
            .replace("&nbsp;"," ").replace("&amp;","&").replace("&#39;","'").replace("&quot;","\""));
    }
    static String names(JSONArray artists){
        ArrayList<String> names=new ArrayList<>();
        if(artists!=null)for(int i=0;i<artists.length();i++){
            JSONObject artist=artists.optJSONObject(i);
            if(artist!=null&&!artist.optString("name").isEmpty())names.add(artist.optString("name"));
        }
        return String.join(" / ",names);
    }
    private static JSONObject track(String key,boolean find,JSONObject s)throws Exception{
        JSONObject info=new JSONObject().put("source",key);
        String title,artist,album="";
        Object mid;
        switch(key){
            case "wy":
                title=s.getString("name");mid=s.get("id");artist=names(s.optJSONArray("artists"));
                if(s.optLong("duration")>0)info.put("duration",Math.round(s.optLong("duration")/1000.0));
                JSONObject a=s.optJSONObject("album");
                if(a!=null){album=a.optString("name");info.put("albumId",a.opt("id"));}
                break;
            case "kw":
                title=find?s.optString("SONGNAME",s.optString("NAME")):s.getString("name");
                mid=find?s.getString("MUSICRID").replaceFirst("^MUSIC_",""):s.get("id");
                if(s.optInt(find?"DURATION":"duration")>0)info.put("duration",s.optInt(find?"DURATION":"duration"));
                artist=s.optString(find?"ARTIST":"artist");album=s.optString(find?"ALBUM":"album");break;
            case "tx":
                if(!find)s=s.getJSONObject("data");
                if(s.optInt("interval")>0)info.put("duration",s.optInt("interval"));
                mid=s.get("songmid");title=s.getString("songname");artist=names(s.optJSONArray("singer"));
                info.put("songId",s.opt("songid"));album=s.optString("albumname");break;
            case "kg":
                String hash=s.getString("hash");
                mid=s.opt("audio_id");if(mid==null||"0".equals(mid.toString()))mid=hash;
                title=s.getString("songname");artist=s.optString("singername");
                String filename=s.optString("filename");
                if(artist.isEmpty()&&filename.contains(" - "))artist=filename.substring(0,filename.indexOf(" - "));
                if(s.optInt("duration")>0)info.put("duration",s.optInt("duration"));
                info.put("hash",hash);album=s.optString("album_name");break;
            default:throw new IOException();
        }
        title=clean(title);album=clean(album);
        if(title.isEmpty()||mid==JSONObject.NULL||!mid.toString().matches("[A-Za-z0-9_-]{1,100}"))return null;
        info.put("songmid",mid).put("name",title).put("singer",clean(artist)).put("albumName",album);
        return SourceFormat.lx(key,info).put("album",album);
    }
}
