package net.lumadsd.tv;

import java.io.IOException;
import java.net.URLEncoder;
import java.util.*;
import org.json.*;

/** Public QQ metadata. An unavailable search service must not look like zero matches. */
final class QqCatalog {
    private static JSONObject command(String module,String method,JSONObject param)throws JSONException{
        return new JSONObject().put("module",module).put("method",method).put("param",param);
    }
    private static JSONObject batch()throws JSONException{
        return new JSONObject().put("comm",new JSONObject().put("ct",19).put("cv",0));
    }
    private static String url(JSONObject requests)throws IOException{
        return "https://u.y.qq.com/cgi-bin/musicu.fcg?data="+URLEncoder.encode(requests.toString(),"UTF-8");
    }
    static String searchUrl(String q,int page)throws Exception{
        return url(batch().put("req",command("music.search.SearchCgiService","DoSearchForQQMusicDesktop",
            new JSONObject().put("query",q).put("search_type",0).put("num_per_page",PlatformCatalog.PAGE).put("page_num",page))));
    }
    static String relatedUrl(boolean album,String id,int start)throws Exception{
        JSONObject p=new JSONObject().put(album?"albumMid":"singerMid",id)
            .put("begin",start).put("num",PlatformCatalog.PAGE).put("order",album?2:1);
        return url(batch().put("req",album?command("music.musichallAlbum.AlbumSongList","GetAlbumSongList",p):
            command("musichall.song_list_server","GetSingerSongList",p)));
    }
    private static int status(JSONObject reply){
        int code=reply.optInt("code",-1);
        if(code!=0)return code;
        JSONObject req=reply.optJSONObject("req");
        if(req==null)return -1;
        code=req.optInt("code",-1);
        if(code!=0)return code;
        JSONObject data=req.optJSONObject("data");
        if(data==null)return -1;
        code=data.optInt("code",0);
        JSONObject meta=data.optJSONObject("meta");
        return code!=0||meta==null?code:meta.optInt("ret",0);
    }
    static JSONObject payload(JSONObject reply)throws Exception{
        int code=status(reply);
        if(code!=0)throw new WebAudio.Problem("QQ 音乐暂时无法返回曲目 ("+code+")");
        return reply.getJSONObject("req").getJSONObject("data");
    }
    static PlatformCatalog search(String url,String q,int page,WebAudio.Access allow,WebAudio.Session session)throws Exception{
        try{
            JSONObject response=PlatformCatalog.request(url,allow,session);
            if(page!=1||status(response)!=2001)return new PlatformCatalog("tx",true,page,response);
        }catch(WebAudio.Problem e){
            if(page!=1||e.httpStatus<500||e.httpStatus>=600)throw e;
        }
        // Suggestions are a separate, short, unpaged list. Never repeat them on page two.
        JSONObject suggestions=PlatformCatalog.request(
            "https://c.y.qq.com/splcloud/fcgi-bin/smartbox_new.fcg?format=json&key="+URLEncoder.encode(q,"UTF-8"),allow,session);
        if(suggestions.optInt("code",-1)!=0)throw new WebAudio.Problem("QQ 音乐搜索暂不可用，请稍后重试");
        JSONObject group=suggestions.getJSONObject("data").optJSONObject("song");
        JSONArray items=group==null?null:group.optJSONArray("itemlist");
        JSONObject requests=batch();
        ArrayList<JSONObject> songs=new ArrayList<>();
        Set<Long> seen=new HashSet<>();
        for(int i=0;items!=null&&i<items.length()&&songs.size()<5;i++){
            JSONObject row=items.optJSONObject(i);
            if(row==null||row.optLong("id")<=0||!row.optString("mid").matches("[a-zA-Z0-9]{1,32}")||
                    row.optString("name").trim().isEmpty()||!seen.add(row.optLong("id")))continue;
            requests.put("d"+songs.size(),command("music.pf_song_detail_svr","get_song_detail_yqq",
                new JSONObject().put("song_mid",row.getString("mid")).put("song_type",0)));
            songs.add(row);
        }
        if(songs.isEmpty())throw new WebAudio.Problem("QQ 搜索暂不可用，请试完整歌名或稍后重试");
        JSONObject details=new JSONObject();
        try{details=PlatformCatalog.request(url(requests),allow,session);}
        catch(IOException|JSONException e){session.check();} // The suggestions still have stable song IDs.
        return suggestions(songs,details);
    }
    static PlatformCatalog suggestions(List<JSONObject> songs,JSONObject details)throws Exception{
        JSONArray rows=new JSONArray();
        for(int i=0;i<songs.size();i++){
            JSONObject row=songs.get(i),entry=details.optJSONObject("d"+i);
            JSONObject data=entry!=null&&entry.optInt("code",-1)==0?entry.optJSONObject("data"):null;
            JSONObject track=data==null?null:data.optJSONObject("track_info");
            if(track!=null&&row.getLong("id")==track.optLong("id")&&row.getString("mid").equals(track.optString("mid"))){
                rows.put(track);
            }else{
                JSONObject singer=new JSONObject().put("name",row.optString("singer"));
                rows.put(new JSONObject().put("id",row.getLong("id")).put("mid",row.getString("mid"))
                    .put("name",row.getString("name")).put("singer",new JSONArray().put(singer)));
            }
        }
        PlatformCatalog out=new PlatformCatalog();
        out.note="QQ 搜索建议";
        out.append("tx",true,rows,0,5);
        return out;
    }
}
