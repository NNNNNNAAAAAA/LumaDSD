package net.lumadsd.tv;

import android.app.AlertDialog;
import android.os.SystemClock;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.json.*;

final class Covers {
    private static long last;
    private static byte[] read(String address,int limit)throws IOException{
        URL url=new URL(address);
        for(int hops=0;hops<6;hops++){
            String host=url.getHost();
            if(!url.getProtocol().equals("https")||!(host.equals("musicbrainz.org")||host.equals("coverartarchive.org")||
                host.equals("archive.org")||host.endsWith(".archive.org")))throw new IOException();
            HttpURLConnection c=(HttpURLConnection)url.openConnection();
            c.setInstanceFollowRedirects(false);c.setConnectTimeout(5000);c.setReadTimeout(7000);
            c.setRequestProperty("User-Agent","LumaDSD/0.7 (https://github.com/NNNNNNAAAAAA/LumaDSD)");
            try{
                int code=c.getResponseCode();
                if(code>=300&&code<400){url=new URL(url,c.getHeaderField("Location"));continue;}
                if(code!=200)throw new IOException();
                try(InputStream in=c.getInputStream();ByteArrayOutputStream out=new ByteArrayOutputStream()){
                    byte[] buf=new byte[16384];int n;
                    while((n=in.read(buf))!=-1){
                        if(out.size()+n>limit)throw new IOException();
                        out.write(buf,0,n);
                    }
                    return out.toByteArray();
                }
            }finally{c.disconnect();}
        }
        throw new IOException();
    }
    private static String quote(String s){return "\""+s.replace("\\"," ").replace("\""," ")+"\"";}
    private static synchronized byte[] lookup(Song s)throws Exception{
        long wait=1100-(SystemClock.elapsedRealtime()-last);
        if(wait>0)Thread.sleep(wait);
        last=SystemClock.elapsedRealtime();
        String query="releasegroup:"+quote(s.album)+" AND artist:"+quote(s.artist);
        String url="https://musicbrainz.org/ws/2/release-group/?fmt=json&limit=3&query="+java.net.URLEncoder.encode(query,"UTF-8");
        JSONArray groups=new JSONObject(new String(read(url,524288),StandardCharsets.UTF_8)).getJSONArray("release-groups");
        for(int i=0;i<groups.length();i++){
            JSONObject g=groups.getJSONObject(i);
            if(!g.optString("title").equalsIgnoreCase(s.album))continue;
            String id=UUID.fromString(g.getString("id")).toString();
            return read("https://coverartarchive.org/release-group/"+id+"/front-500",4194304);
        }
        return null;
    }
    static File cache(Main m,Song s){
        return new File(m.getCacheDir(),UUID.nameUUIDFromBytes((s.album+"\n"+s.artist).getBytes(StandardCharsets.UTF_8))+".cover");
    }
    static void load(Main m,Engine job){
        Song s=job.item;
        m.extras.execute(()->{
            byte[] data=null;
            if(!s.art.isEmpty())try{data=job.library.cover(s.dir()+s.art);}catch(Exception ignored){}
            if(data==null&&!s.album.isEmpty()&&!s.artist.isEmpty()&&!job.cancelled){
                File file=cache(m,s);
                try{
                    if(file.isFile())data=java.nio.file.Files.readAllBytes(file.toPath());
                    else if(m.prefs.getBoolean("covers",false)){
                        data=lookup(s);
                        if(data!=null)java.nio.file.Files.write(file.toPath(),data);
                    }
                }catch(Exception ignored){}
            }
            byte[] art=data;
            if(art!=null){
                m.shelf.thumbs.save(s,!s.art.isEmpty(),art);
                m.post(job,()->{
                    if(job.item!=s)return;
                    m.sleeve.cover(art);
                    if(Main.PHONE&&m.sleeve.bitmap!=null)m.miniCover.setImageBitmap(m.sleeve.bitmap);
                });
            }
        });
    }
    static void toggle(Main m){
        if(m.prefs.getBoolean("covers",false)){
            m.prefs.edit().putBoolean("covers",false).apply();m.message("已关闭封面联网匹配");return;
        }
        new AlertDialog.Builder(m).setTitle("允许在线查找专辑封面？")
            .setMessage("缺少本地封面时，向 MusicBrainz 查询专辑和歌手，再从 Cover Art Archive 下载封面。服务会看到网络地址。")
            .setNegativeButton("取消",null).setPositiveButton("允许",(d,i)->{
                m.prefs.edit().putBoolean("covers",true).apply();
                if(m.song!=null&&m.sleeve.bitmap==null)load(m,m.song);
            }).show();
    }
}
