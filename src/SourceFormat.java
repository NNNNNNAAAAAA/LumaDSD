package net.lumadsd.tv;

import java.io.*;
import java.util.*;
import java.nio.charset.StandardCharsets;
import java.util.regex.*;
import org.json.*;

/** Data-only playlists and the subset of LX track metadata needed for URL resolution. */
final class SourceFormat {
    static final int LIMIT=320*1024;
    static String label(String s){
        s=s.replaceAll("[\\p{Cc}\\p{Cf}]"," ").trim();
        return s.substring(0,Math.min(s.length(),120));
    }
    static String scriptName(String text){
        Matcher m=Pattern.compile("(?m)@name[ \\t]+([^\\r\\n*]{1,70})").matcher(text);
        return m.find()?label(m.group(1)):"自定义音源";
    }
    static JSONObject parse(String s)throws Exception{
        if(s.getBytes(StandardCharsets.UTF_8).length>LIMIT)throw new IOException();
        String text=s.replaceFirst("^\\ufeff","").trim();
        if(text.isEmpty())throw new IOException();
        JSONObject data=new JSONObject();
        JSONArray rows=new JSONArray();
        if(text.startsWith("#EXTM3U")||text.startsWith("#EXTINF")||text.startsWith("https://")){
            String title="";
            for(String line:text.split("\\r?\\n")){
                line=line.trim();
                if(line.startsWith("#EXT-X-"))throw new IOException();
                if(line.startsWith("#EXTINF:"))title=line.substring(line.indexOf(',')+1).trim();
                else if(!line.isEmpty()&&!line.startsWith("#")){
                    String host=WebAudio.url(line).host();
                    rows.put(new JSONObject().put("title",title.isEmpty()?host:title).put("url",line));
                    title="";
                }
            }
        }else if(text.startsWith("{")||text.startsWith("[")){
            if(text.startsWith("["))rows=new JSONArray(text);
            else{
                data=new JSONObject(text);
                if(data.has("tracks"))rows=data.getJSONArray("tracks");
                else if(data.has("url")){rows.put(data);data=new JSONObject();}
                else throw new IOException();
            }
        }else return new JSONObject().put("kind","JS").put("script",text).put("name",scriptName(text));
        if(rows.length()==0||rows.length()>1000)throw new IOException();
        for(int i=0;i<rows.length();i++){
            JSONObject row=rows.getJSONObject(i);
            WebAudio.url(row.getString("url"));
            if(row.optString("title").trim().isEmpty())throw new IOException();
        }
        String name=label(data.optString("name",rows.length()==1?rows.getJSONObject(0).getString("title"):"在线歌单"));
        return new JSONObject().put("name",name).put("kind","歌单").put("tracks",rows);
    }
    static JSONObject lx(String source,JSONObject info)throws Exception{
        Object id=info.get("songmid");
        return new JSONObject().put("source",source).put("musicInfo",info)
            .put("id",source+":"+id).put("artist",info.optString("singer"))
            .put("title",info.optString("name",source+" · "+id));
    }
    static JSONObject lookup(String platform,String q,WebAudio.Access allow)throws Exception{
        String words=java.net.URLEncoder.encode(q,"UTF-8").replace("+","%20");
        boolean qq="tx".equals(platform);
        String url=qq?"https://c.y.qq.com/splcloud/fcgi-bin/smartbox_new.fcg?format=json&key="+words:
            "https://music.163.com/api/search/get/?type=1&limit=20&offset=0&s="+words;
        JSONObject raw=new JSONObject(WebAudio.request(new JSONObject().put("url",url),allow,512*1024));
        JSONArray songs=qq?raw.getJSONObject("data").optJSONObject("song")!=null?
            raw.getJSONObject("data").getJSONObject("song").optJSONArray("itemlist"):null:
            raw.getJSONObject("result").optJSONArray("songs");
        JSONArray tracks=new JSONArray();
        if(songs!=null)for(int i=0;i<Math.min(20,songs.length());i++){
            JSONObject s=songs.getJSONObject(i);
            JSONObject info=new JSONObject().put("name",s.getString("name")).put("source",platform);
            if(qq)info.put("songmid",s.getString("mid")).put("songId",s.get("id")).put("singer",s.optString("singer"));
            else{
                JSONArray artists=s.getJSONArray("artists");
                List<String> names=new ArrayList<>();
                for(int j=0;j<artists.length();j++)names.add(artists.getJSONObject(j).getString("name"));
                info.put("songmid",s.get("id")).put("singer",String.join("/",names));
                JSONObject album=s.optJSONObject("album");
                if(album!=null)info.put("albumName",album.optString("name")).put("albumId",album.opt("id"));
            }
            tracks.put(lx(platform,info));
        }
        return new JSONObject().put("tracks",tracks);
    }
    static String path(JSONObject item)throws Exception{
        String key=item.optString("id","");
        if(key.isEmpty())key=item.optString("url",item.toString());
        return UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8))+".online";
    }
}
