package net.lumadsd.tv;

import java.io.*;
import java.util.*;
import java.nio.charset.StandardCharsets;
import java.util.regex.*;
import org.json.*;

/** Data-only playlists and the subset of LX track metadata needed for URL resolution. */
final class SourceFormat {
    static final int LIMIT=SourceEnvelope.LIMIT;
    static String label(String s){
        s=s.replaceAll("[\\p{Cc}\\p{Cf}]"," ").trim();
        return s.substring(0,Math.min(s.length(),120));
    }
    static String scriptName(String text){
        Matcher m=Pattern.compile("(?m)@name[ \\t]+([^\\r\\n*]{1,70})").matcher(text);
        return m.find()?label(m.group(1)):"自定义音源";
    }
    static JSONObject parse(String s)throws Exception{
        if(s.getBytes(StandardCharsets.UTF_8).length>LIMIT||SourceEnvelope.locked(s))throw new IOException();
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

    static String path(JSONObject item)throws Exception{
        String key=item.optString("id","");
        if(key.isEmpty())key=item.optString("url",item.toString());
        return UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8))+".online";
    }
}
