package net.lumadsd.tv;

import okhttp3.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import org.json.*;

/** Native user-configured HTTPS servers. Credentials are scoped to one origin and never sent to JS. */
final class MediaServer {
    static final String JF="Jellyfin",ND="Navidrome";
    static boolean supports(String kind){return JF.equals(kind)||ND.equals(kind);}
    static final OkHttpClient client=WebAudio.client.newBuilder().dns(Dns.SYSTEM)
        .connectionPool(new ConnectionPool()).build();
    private final OkHttpClient http;
    private final JSONObject account;
    private final boolean jf;
    private final HttpUrl base;
    static HttpUrl endpoint(String url)throws IOException{
        HttpUrl u=HttpUrl.parse(url.trim());
        if(u==null||!u.isHttps()||!u.username().isEmpty()||!u.password().isEmpty()||
                u.query()!=null||u.fragment()!=null)throw new IOException();
        return u.encodedPath().endsWith("/")?u:u.newBuilder().addPathSegment("").build();
    }
    MediaServer(OkHttpClient http,JSONObject config)throws Exception{
        this.http=http;account=config;
        base=endpoint(config.getString("base"));
        String kind=config.getString("kind");
        if(!supports(kind))throw new IOException();
        jf=JF.equals(kind);
    }
    static MediaServer load(JSONObject data)throws Exception{
        return new MediaServer(client,new JSONObject(Library.crypt(data.getString("account"),false)));
    }
    JSONObject save()throws Exception{
        return new JSONObject().put("kind",account.getString("kind")).put("name",base.host())
            .put("account",Library.crypt(account.toString(),true));
    }
    static JSONObject config(String kind,String address,String user)throws Exception{
        return new JSONObject().put("kind",kind).put("base",endpoint(address).toString())
                .put("user",user).put("device",UUID.randomUUID().toString());
    }
    void login(String password)throws Exception{
        if(jf){
            String json=new JSONObject().put("Username",account.getString("user")).put("Pw",password).toString();
            JSONObject r=send(request(url("Users/AuthenticateByName"))
                .post(RequestBody.create(MediaType.parse("application/json"),json)).build());
            String token=r.getString("AccessToken");
            if(!token.matches("[a-zA-Z0-9._-]{8,512}"))throw new IOException();
            account.put("token",token).put("uid",r.getJSONObject("User").getString("Id"));
        }else{
            account.put("pass",password);
            send(request(url("ping")).build());
        }
    }
    private HttpUrl.Builder url(String path)throws Exception{
        if(jf)return base.newBuilder().addPathSegments(path);
        String salt=UUID.randomUUID().toString().replace("-","");
        byte[] digest=MessageDigest.getInstance("MD5").digest(
            (account.getString("pass")+salt).getBytes(StandardCharsets.UTF_8));
        StringBuilder token=new StringBuilder();
        for(byte b:digest)token.append(String.format(Locale.ROOT,"%02x",b&255));
        return base.newBuilder().addPathSegment("rest").addPathSegment(path)
            .addQueryParameter("v","1.16.1").addQueryParameter("c","LumaDSD").addQueryParameter("f","json")
            .addQueryParameter("u",account.getString("user")).addQueryParameter("t",token.toString())
            .addQueryParameter("s",salt);
    }
    private Request.Builder request(HttpUrl.Builder url)throws Exception{
        Request.Builder b=new Request.Builder().url(url.build());
        if(jf){
            String auth="MediaBrowser Client=\"LumaDSD\", Device=\"Android\", DeviceId=\""+
                account.getString("device")+"\", Version=\"1.0.0-rc.2\"";
            if(account.has("token"))auth+=", Token=\""+account.getString("token")+"\"";
            b.header("Authorization",auth);
        }
        return b;
    }
    private JSONObject send(Request req)throws Exception{
        Call call=http.newCall(req);
        call.timeout().timeout(15,TimeUnit.SECONDS);
        try(Response r=call.execute()){
            if(r.code()!=200||r.body()==null)throw new IOException();
            JSONObject obj=new JSONObject(new String(WebAudio.read(r.body().byteStream(),3*1024*1024),StandardCharsets.UTF_8));
            if(jf)return obj;
            JSONObject value=obj.getJSONObject("subsonic-response");
            if(!"ok".equals(value.optString("status")))throw new IOException();
            return value;
        }
    }
    private String checked(String id)throws IOException{
        if(!id.matches("[A-Za-z0-9_-]{1,160}"))throw new IOException();
        return id;
    }
    Request audio(String id)throws Exception{
        checked(id);
        HttpUrl.Builder u=jf?url("Audio/"+id+"/stream").addQueryParameter("static","true"):
                url("stream").addQueryParameter("id",id).addQueryParameter("format","raw");
        return request(u).build();
    }
    // null list searches songs, empty string lists playlists, otherwise fetch the playlist.
    JSONObject browse(String query,String list,int page)throws Exception{
        boolean lists="".equals(list);
        int start=(page-1)*50;
        JSONArray rows;
        boolean more;
        if(jf){
            HttpUrl.Builder u=url(list==null||lists?"Items":"Playlists/"+checked(list)+"/Items")
                .addQueryParameter("userId",account.getString("uid"))
                .addQueryParameter("startIndex",""+start).addQueryParameter("limit","50");
            if(list==null||lists){
                u.addQueryParameter("recursive","true").addQueryParameter("includeItemTypes",lists?"Playlist":"Audio")
                    .addQueryParameter("sortBy","SortName").addQueryParameter("sortOrder","Ascending");
                if(!query.isEmpty())u.addQueryParameter("searchTerm",query);
            }
            JSONObject r=send(request(u).build());
            rows=r.getJSONArray("Items");
            more=rows.length()>0&&start+rows.length()<r.optInt("TotalRecordCount");
        }else{
            HttpUrl.Builder u;
            if(list==null){
                u=url("search3").addQueryParameter("query",query).addQueryParameter("artistCount","0")
                    .addQueryParameter("albumCount","0").addQueryParameter("songCount","51").addQueryParameter("songOffset",""+start);
            }else u=lists?url("getPlaylists"):url("getPlaylist").addQueryParameter("id",checked(list));
            JSONObject r=send(request(u).build());
            JSONObject box=r.optJSONObject(list==null?"searchResult3":lists?"playlists":"playlist");
            rows=box==null?null:box.optJSONArray(list==null?"song":lists?"playlist":"entry");
            if(rows==null)rows=new JSONArray();
            if(list==null)start=0;
            more=rows.length()>start+50;
        }
        int first=jf?0:start;
        JSONArray tracks=new JSONArray();
        for(int i=first;i<Math.min(rows.length(),first+50);i++){
            JSONObject row=rows.getJSONObject(i);
            if(!lists&&(jf?!"Audio".equals(row.optString("Type","Audio")):row.optBoolean("isVideo")))continue;
            String id=row.optString(jf?"Id":"id");
            if(!id.matches("[A-Za-z0-9_-]{1,160}"))continue;
            String title=row.optString(jf?"Name":lists?"name":"title");
            String artist=row.optString("artist","");
            JSONArray artists=row.optJSONArray("Artists");
            if(artists!=null){
                List<String> names=new ArrayList<>();
                for(int j=0;j<artists.length();j++)names.add(artists.getString(j));
                artist=String.join("/",names);
            }
            tracks.put(new JSONObject().put("id",id).put("title",title).put("artist",artist)
                .put("album",row.optString(jf?"Album":"album","")));
        }
        return new JSONObject().put("tracks",tracks).put("more",more);
    }
}
