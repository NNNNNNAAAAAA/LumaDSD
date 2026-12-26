package net.lumadsd.tv;

import java.io.IOException;
import java.util.*;
import org.json.*;

/** Album and singer IDs are provider-local. Never use a song ID as an artist/album ID. */
final class RelatedCatalog {
    private static final int PAGE=PlatformCatalog.PAGE;
    static String id(JSONObject row,String artist){
        if(row==null)return "";
        String key=row.optString("source");
        Object value=null;
        if(artist==null){
            value=row.opt("_albumId");
            if(value==null&&"wy".equals(key)&&row.optJSONObject("musicInfo")!=null)
                value=row.optJSONObject("musicInfo").opt("albumId");
        }else{
            JSONObject ids=row.optJSONObject("_artistIds");
            if(ids!=null)for(Iterator<String> it=ids.keys();it.hasNext();){
                String name=it.next();
                Map<String,String> credits=Artists.credits(name);
                if(credits.size()==1&&credits.containsKey(artist)){value=ids.opt(name);break;}
            }
        }
        String id=PlatformCatalog.identifier(value);
        return valid(key,id)?id:"";
    }
    private static boolean valid(String key,String id){
        return "tx".equals(key)?id.matches("[A-Za-z0-9]{1,32}"):id.matches("[1-9][0-9]{0,18}");
    }
    static String url(String key,boolean album,String id,int page)throws Exception{
        if(!valid(key,id)||page<1||page>100)throw new IOException();
        switch(key){
            case "tx":return QqCatalog.relatedUrl(album,id,(page-1)*PAGE);
            case "wy":return "https://music.163.com/api/"+(album?"album/":"artist/")+id;
            case "kg":return "https://mobileservice.kugou.com/api/v3/"+(album?"album/song?albumid=":"singer/song?singerid=")
                +id+(album?"":"&orderby=2")+"&page="+page+"&pagesize="+PAGE+"&format=json";
            case "kw":return "https://search.kuwo.cn/r.s?stype="+(album?"albuminfo&albumid=":"artist2music&artistid=")
                +id+"&pn="+(page-1)+"&rn="+PAGE+"&encoding=utf8&rformat=json&pcjson=1";
            default:throw new IOException();
        }
    }
    static PlatformCatalog parse(String key,boolean album,String id,String name,int page,JSONObject data)throws Exception{
        PlatformCatalog out=new PlatformCatalog();
        JSONArray rows;
        int total,start=0;
        switch(key){
            case "tx":
                data=QqCatalog.payload(data);
                if(!id.equals(data.optString(album?"albumMid":"singerMid"))||
                        data.optInt("curBegin",(page-1)*PAGE)!=(page-1)*PAGE)throw new IOException();
                rows=data.getJSONArray("songList");total=data.optInt("totalNum",-1);break;
            case "wy":
                if(data.optInt("code")!=200||!id.equals(data.getJSONObject(album?"album":"artist").optString("id")))throw new IOException();
                rows=album?data.getJSONObject("album").getJSONArray("songs"):data.getJSONArray("hotSongs");
                if(!album)out.note="热门歌曲";
                start=(page-1)*PAGE;total=rows.length();break;
            case "kg":
                data=data.getJSONObject("data");rows=data.getJSONArray("info");total=data.optInt("total",-1);break;
            case "kw":
                if(album&&!id.equals(data.optString("albumid"))||data.optInt("pn",page-1)!=page-1)throw new IOException();
                rows=data.getJSONArray("musiclist");total=data.optInt(album?"songnum":"total",-1);break;
            default:throw new IOException();
        }
        out.append(key,key.equals("tx"),rows,start,PAGE);
        out.more=page<100&&rows.length()-start>=PAGE&&(total<0||total>PAGE*page);
        for(int i=0;i<out.tracks.length();i++){
            JSONObject row=out.tracks.getJSONObject(i);
            if(album){
                if(row.has("_albumId")&&!id.equals(row.getString("_albumId")))throw new IOException();
                row.put("_albumId",id);
                if(row.optString("album").isEmpty()&&!name.isEmpty()){
                    row.put("album",name);
                    row.getJSONObject("musicInfo").put("albumName",name);
                }
            }else if(!name.isEmpty()&&Artists.credits(row.optString("artist")).containsValue(name)){
                JSONObject ids=row.optJSONObject("_artistIds");
                if(ids==null)row.put("_artistIds",ids=new JSONObject());
                if(!ids.has(name))ids.put(name,id);
            }
        }
        return out;
    }
}
