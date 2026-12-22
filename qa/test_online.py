"""Use a deterministic OkHttp transport to verify range handling and offline copies."""
from pathlib import Path
from tempfile import TemporaryDirectory
import os
import subprocess

root = Path(__file__).resolve().parents[1]
src = root / "src"
sdk = Path(os.environ["ANDROID_HOME"]) / "platforms/android-36/android.jar"
test = r'''package net.lumadsd.tv;
import java.io.*;
import java.nio.file.Files;
import java.util.*;
import okhttp3.*;

final class OnlineCheck {
    static final int M=1024*1024;
    static final byte[] song=new byte[3*M+54321];
    static int calls=0, expired, renewals;
    static boolean truncate,wrongOffset,redirect,changed;
    static final String SHARE="https://1drv.ms/u/c/example/file";
    static int downloads;
    static String redirectTo,content,mime;
    static int status;
    static Response source(Request req) {
        downloads++;
        HttpUrl u=req.url();
        assert req.header("Authorization")==null&&req.header("Referer")==null;
        Response.Builder out=new Response.Builder().request(req).protocol(Protocol.HTTP_1_1).message("OK");
        if(u.host().equals("1drv.ms")){
            assert "1".equals(u.queryParameter("download"))&&u.queryParameterValues("download").size()==1;
            assert "keep+".equals(u.queryParameter("e"))&&u.fragment()==null;
            return out.code(301).header("Location",redirectTo).body(ResponseBody.create(null,"")).build();
        }
        if(u.host().equals("onedrive.live.com")&&u.encodedPath().equals("/share")){
            assert "opaque".equals(u.queryParameter("redeem"));
            return out.code(302).header("Location","/personal/file.js?x=1").body(ResponseBody.create(null,"")).build();
        }
        if(u.host().equals("example.org"))assert u.queryParameter("download")==null;
        return out.code(status).header("Content-Type",mime).body(ResponseBody.create(null,content)).build();
    }
    static void denied(String url,int max,int count)throws IOException{
        int start=downloads;
        try{SourceDownload.fetch(url,max);throw new AssertionError("unexpected import");}
        catch(IOException expected){assert downloads-start==count;}
    }
    static void imports()throws Exception{
        String shared=SHARE+"?download=0&e=keep%2B#unused";
        redirectTo="https://onedrive.live.com/share?redeem=opaque";
        content="/** demo */\nmodule.exports={};";mime="application/javascript";status=200;
        assert SourceDownload.fetch(shared,327680).equals(content)&&downloads==3;
        assert SourceDownload.fetch("https://example.org/source.js",327680).equals(content);
        denied(shared,5,3);
        denied("https://1drv.ms/f/c/example/folder",50,0);
        for(int code:new int[]{401,403,404,410,429,500}){status=code;denied(shared,327680,3);}
        status=200;
        mime="text/html; charset=utf-8";denied(shared,327680,3);
        mime="text/plain";
        for(String invalid:new String[]{"\ufeff  <html>login</html>","<Error/>","","a\0b"}){
            content=invalid;denied(shared,327680,3);
        }
        for(String location:new String[]{"http://onedrive.live.com/path","https://login.live.com/enter",
            "https://onedrive.live.com.evil.example/a","https://127.0.0.1/a","https://user@onedrive.live.com/a",
            "https://onedrive.live.com:444/a",SHARE+"?e=keep%2B&download=1"}){
            redirectTo=location;denied(shared,327680,1);
        }
        status=302;denied("https://example.org/source.js",327680,1);
        Class<?> jar=Class.forName("net.lumadsd.tv.SourceDownload$Visit");
        java.lang.reflect.Constructor<?> ctor=jar.getDeclaredConstructor();ctor.setAccessible(true);
        CookieJar visit=(CookieJar)ctor.newInstance();
        HttpUrl drive=HttpUrl.get("https://onedrive.live.com/personal/file");
        visit.saveFromResponse(drive,Collections.singletonList(Cookie.parse(drive,"anon=demo; Domain=live.com; Path=/; Secure")));
        assert visit.loadForRequest(drive).size()==1;
        assert visit.loadForRequest(HttpUrl.get("https://example.storage.live.com/file")).isEmpty();
        assert ((CookieJar)ctor.newInstance()).loadForRequest(drive).isEmpty();
        assert WebAudio.client.cookieJar()==CookieJar.NO_COOKIES;
        System.out.println("PASS: OneDrive, redirect scope, HTML/login/size rejection, per-download cookie isolation");
    }
    static Response respond(Interceptor.Chain chain)throws IOException{
        if(chain.request().header("Range")==null)return source(chain.request());
        calls++;
        Request req=chain.request();
        boolean segment=req.url().host().endsWith(".bilivideo.com");
        assert segment==("https://www.bilibili.com/".equals(req.header("Referer")));
        String header=req.header("Range");
        assert header.startsWith("bytes=");
        String[] parts=header.substring(6).split("-",-1);
        int start=Integer.parseInt(parts[0]);
        int end=segment?Math.min(song.length-1,start+M-1):song.length-1;
        assert parts[1].equals(segment?String.valueOf(end):"");
        Response.Builder b=new Response.Builder().request(req).protocol(Protocol.HTTP_1_1).message("OK");
        if(expired!=0&&start>0&&req.url().encodedPath().equals("/expired.flac"))
            return b.code(expired).body(ResponseBody.create(null,"")).build();
        if(redirect&&segment)return b.code(302).header("Location","https://example.org/song.m4a")
            .body(ResponseBody.create(null,new byte[0])).build();
        if(!segment){
            if(start>0)assert "\"same\"".equals(req.header("If-Match"));
            b.header("ETag",changed?"\"different\"":"\"same\"");
        }
        return b.code(206).header("Content-Range","bytes "+(wrongOffset?start+1:start)+"-"+end+"/"+song.length)
            .body(ResponseBody.create(null,Arrays.copyOfRange(song,start,end+(truncate?0:1)))).build();
    }
    static WebAudio open()throws IOException{
        return new WebAudio("https://cdn.bilivideo.com/audio.m4s",host->{});
    }
    public static void main(String[] args)throws Exception{
        imports();
        new Random(2).nextBytes(song);
        System.arraycopy("ftypisom".getBytes("US-ASCII"),0,song,4,8);
        File part=new File(args[0],"test.part");
        try(WebAudio stream=open()){
            assert stream.size==song.length;
            assert !stream.refreshStream();
            String ext=OfflineFile.write(stream,stream.size,part,()->false,p->{});
            assert ext.equals("m4a")&&calls==4;
            assert Arrays.equals(song,Files.readAllBytes(part.toPath()));
            byte[] buf=new byte[313];
            for(int offset:new int[]{M-1,0,2*M,1547,song.length-313}){
                assert stream.read(buf,offset,313)==313;
                assert Arrays.equals(buf,Arrays.copyOfRange(song,offset,offset+313));
            }
        }
        try(WebAudio stream=new WebAudio("https://example.org/large.flac",host->{})){
            byte[] buf=new byte[5000];
            assert stream.read(buf,0,5000)==5000;
            assert stream.refreshStream();
            assert stream.read(buf,5000,5000)==5000;
            assert Arrays.equals(buf,Arrays.copyOfRange(song,5000,10000));
            changed=true;
            assert stream.refreshStream();
            try{stream.read(buf,10000,5000);throw new AssertionError("accepted changed file");}
            catch(ReadAhead.Permanent expected){}
            changed=false;
        }
        for(int status:new int[]{410,404,401,403,429}){
            renewals=expired=0;changed=false;
            try(WebAudio stream=new WebAudio("https://example.org/expired.flac",host->{})){
                byte[] buf=new byte[5000];
                assert stream.read(buf,0,5000)==5000;
                stream.renewal=()->{renewals++;return "https://example.org/fresh.flac";};
                expired=status;changed=status==410;
                stream.reopen();
                try{
                    int got=stream.read(buf,5000,5000);
                    assert status==404&&got==5000&&Arrays.equals(buf,Arrays.copyOfRange(song,5000,10000));
                }catch(ReadAhead.Permanent e){assert status!=404;}
                assert renewals==((status==410||status==404)?1:0);
                assert stream.renewed==(status==404);
            }
        }
        changed=false;expired=0;
        System.out.println("PASS: expired link, verified byte continuation, changed recording and refusals");
        for(int i=0;i<2;i++){
            truncate=i==0;wrongOffset=i==1;
            try(WebAudio stream=open()){throw new AssertionError("accepted corrupt range");}
            catch(ReadAhead.Permanent expected){}
        }
        truncate=wrongOffset=false;redirect=true;
        try(WebAudio stream=open()){assert stream.size==song.length;}
        System.out.println("PASS: contiguous DASH reads, byte-identical download, seeks, invalid ranges, redirect isolation");
    }
}
'''
with TemporaryDirectory() as tmp:
    folder = Path(tmp)
    original = (src / "WebAudio.java").read_text(encoding="utf-8")
    marker = "new OkHttpClient.Builder()"
    assert original.count(marker) == 1
    (folder / "WebAudio.java").write_text(original.replace(
        marker, marker + ".addInterceptor(OnlineCheck::respond)"), encoding="utf-8")
    (folder / "OnlineCheck.java").write_text(test, encoding="utf-8")
    cp = os.pathsep.join([tmp, str(root / "local/libs/*"), str(sdk)])
    subprocess.run(["javac", "-encoding", "UTF-8", "--release", "11", "-cp", cp, "-d", tmp,
                    folder / "OnlineCheck.java", folder / "WebAudio.java", src / "ReadAhead.java",
                    src / "OfflineFile.java",src / "SourceDownload.java"], check=True)
    subprocess.run(["java", "-ea", "-cp", cp, "net.lumadsd.tv.OnlineCheck", tmp], check=True)
