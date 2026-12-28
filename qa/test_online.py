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
    static final String NUT="https://www.jianguoyun.com/p/demo-share";
    static String landing,temporary,downloadBody;
    static final String TEST_PAGE="var PageInfo = {\n hash:'demo-share',\n name: 'demo + 1.js',\n"+
        "size:'4',\n isdir:false,\nisrevoked:false,\nisdeleted:false,\nisuploading:false,\nneedsPassword:false,\n"+
        "needVerifyPhone:false,\ncanNotAccess:false,\npublisherDisabled:false,\ndownload_need_signin:false,\n"+
        "download_is_disabled:false,\nwatermark_is_enabled:false,\n};</script>";
    static final String DOWNLOAD="https://www.jianguoyun.com/example/file?temporary=1";
    static Response source(Request req) {
        downloads++;
        HttpUrl u=req.url();
        assert req.header("Authorization")==null&&req.header("Referer")==null;
        Response.Builder out=new Response.Builder().request(req).protocol(Protocol.HTTP_1_1).message("OK");
        if(u.host().equals("www.jianguoyun.com")){
            String body;
            if(u.encodedPath().startsWith("/p/")){
                assert u.toString().equals(NUT);
                body=landing;
            }else if(u.encodedPath().equals("/d/ajax/fileops/pubFileLink")){
                assert "demo-share".equals(u.queryParameter("k"))&&"demo + 1.js".equals(u.queryParameter("name"));
                assert "false".equals(u.queryParameter("wm"))&&u.querySize()==3;
                body=temporary;
            }else{
                assert u.toString().equals(DOWNLOAD);
                body=downloadBody;
            }
            return out.code(status).header("Content-Type","application/octet-stream").body(ResponseBody.create(null,body)).build();
        }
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
        nutstore();
        envelopes();
        linkMessages();
    }
    static void nutstore()throws Exception{
        status=200;
        landing=TEST_PAGE;
        temporary="{\"url\":\""+DOWNLOAD+"\"}";
        downloadBody="test";
        assert SourceDownload.fetch(NUT+"?tracking=removed#fragment",327680).equals("test");
        assert SourceDownload.fetch(NUT.replace("www.","")+"/",327680).equals("test");
        for(String flag:new String[]{"isdir","isrevoked","isdeleted","isuploading","needsPassword","needVerifyPhone",
            "canNotAccess","publisherDisabled","download_need_signin","download_is_disabled","watermark_is_enabled"}){
            landing=TEST_PAGE.replace(flag+":false",flag+":true");
            denied(NUT,327680,1);
        }
        for(String html:new String[]{"<html>login</html>",TEST_PAGE.replace("isdir:false","unknown:false"),
            TEST_PAGE.replace("demo-share","wrong-id"),TEST_PAGE.replace("demo + 1.js","../x.js"),
            TEST_PAGE.replace("'4'","'12345678'"),TEST_PAGE.replace("isdir:false","isdir:false,\nisdir:true") }){
            landing=html;denied(NUT,327680,1);
        }
        landing=TEST_PAGE;
        for(int code:new int[]{302,401,403,404,410,429,500}){status=code;denied(NUT,327680,1);}
        status=200;
        for(String target:new String[]{"http://www.jianguoyun.com/file","https://www.jianguoyun.com.example.org/file",
            "https://127.0.0.1/file","https://www.jianguoyun.com:444/file","https://user@www.jianguoyun.com/file"}){
            temporary="{\"url\":\""+target+"\"}";denied(NUT,327680,2);
        }
        temporary="{\"error\":\"access denied\"}";denied(NUT,327680,2);
        temporary="{\"url\":\""+DOWNLOAD+"\"}";
        downloadBody="bad";denied(NUT,327680,3);
        downloadBody="<ht>";denied(NUT,327680,3);
        downloadBody="next";
        assert SourceDownload.fetch(NUT,327680).equals("next");
        System.out.println("PASS: Nutstore anonymous single-file download, refresh, permissions, bounds and host checks");
    }
    static String seal(byte[] plain,char[] password,byte[] salt)throws Exception{
        byte[] iv=new byte[12];new java.security.SecureRandom().nextBytes(iv);
        byte[] key=javax.crypto.SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            .generateSecret(new javax.crypto.spec.PBEKeySpec(password,salt,600000,256)).getEncoded();
        javax.crypto.Cipher gcm=javax.crypto.Cipher.getInstance("AES/GCM/NoPadding");
        gcm.init(1,new javax.crypto.spec.SecretKeySpec(key,"AES"),new javax.crypto.spec.GCMParameterSpec(128,iv));
        gcm.updateAAD("LUMA-ENC/1:".getBytes("US-ASCII"));gcm.updateAAD(salt);
        ByteArrayOutputStream buf=new ByteArrayOutputStream();buf.write(salt);buf.write(iv);buf.write(gcm.doFinal(plain));
        return "LUMA-ENC/1:"+Base64.getEncoder().encodeToString(buf.toByteArray());
    }
    static void linkMessages()throws Exception{
        String other="https://example.org/music.js?token=sample&part=1";
        for(boolean paste:new boolean[]{false,true}){
            SourceLinks group=SourceLinks.extract("分类一："+NUT+"，分类二："+SHARE+"。\n"+
                "[第三个]("+other+")  jianguoyun.com/p/demo-share/?tracking=1",paste);
            assert group.items.size()==3&&group.duplicates==1;
            assert SourceLinks.extract("A:"+SHARE+"\nB:"+NUT+"。",paste).items.size()==2;
            assert SourceLinks.extract("fetch('"+NUT+"')",paste).items.isEmpty();
            assert SourceLinks.extract(other+"!",paste).items.get(0).address.equals(other+"!");
            assert group.items.get(0).address.equals(NUT);
            assert group.items.get(1).address.equals(SHARE);
            assert group.items.get(2).address.equals(other);
            assert !group.summary().contains("token")&&!group.summary().contains("demo-share");
            assert SourceLinks.extract("1drv.ms/u/c/example/file,"+NUT+";"+other,paste).items.size()==3;
            assert SourceLinks.extract(NUT+"#fragment "+NUT+"?mobile=1",paste).items.size()==1;
            assert SourceLinks.extract("http://"+NUT.substring(8)+" http://example.org/a.js https://user@example.org/q.js https://example.org:8080/a.js",paste).items.isEmpty();
            assert SourceLinks.extract("const x='"+NUT+"';",paste).items.isEmpty();
            assert SourceLinks.extract("// @name Example\nfetch('"+other+"')",paste).items.isEmpty();
            assert SourceLinks.extract("#EXTM3U\n"+NUT,paste).items.isEmpty();
            assert SourceLinks.extract("[{\"url\":\""+NUT+"\"}]",paste).items.isEmpty();
            assert SourceLinks.extract("LUMA-ENC/1:abc123",paste).items.isEmpty();
        }
        assert SourceLinks.extract("https://example.org/foo.mp3\nhttps://example.org/bar.flac",true).items.isEmpty();
        assert SourceLinks.extract("https://example.org/endpoint?name=song",false).items.size()==1;
        StringBuilder many=new StringBuilder();
        for(int i=1;i<=SourceLinks.MAX_LINKS;i++)many.append("https://example.org/").append(i).append(".json\n");
        assert SourceLinks.extract(many.toString(),false).items.size()==SourceLinks.MAX_LINKS;
        try{SourceLinks.extract(many+NUT,false);throw new AssertionError();}catch(IOException ok){}
        System.out.println("PASS: mixed messages, deduplication, signed queries, limits, scripts and playlist isolation");
    }
    static void envelopes()throws Exception{
        char[] pass="  示例口令🌿 A  ".toCharArray();
        byte[] salt=new byte[16];new java.security.SecureRandom().nextBytes(salt);
        String demo="// @name Demo\nmodule.exports={};";
        String wire=seal(demo.getBytes("UTF-8"),pass,salt);
        assert !wire.contains("Demo")&&SourceEnvelope.locked(wire)&&!SourceEnvelope.locked(demo);
        SourceEnvelope box=new SourceEnvelope("\ufeff"+wire+"\r\n");
        SourceEnvelope.Opened opened=box.unlock(pass);
        assert opened.text.equals(demo);
        try{box.unlock("not right".toCharArray());throw new AssertionError();}catch(SourceEnvelope.Problem ok){}
        byte[] large=new byte[327680];Arrays.fill(large,(byte)'z');
        content=seal(large,pass,salt);mime="text/plain";
        assert new SourceEnvelope(SourceDownload.fetch("https://example.org/source.js",large.length))
            .reopen(opened.key).length()==large.length;
        content="x".repeat(327681);denied("https://example.org/source.js",327680,1);
        for(String bad:new String[]{"LUMA-ENC/1:?","LUMA-ENC/2:abc",wire.substring(0,wire.length()-10),
            wire.substring(0,20)+(wire.charAt(20)=='a'?"b":"a")+wire.substring(21)}){
            try{new SourceEnvelope(bad).reopen(opened.key);throw new AssertionError();}catch(IOException ok){}
        }
        System.out.println("PASS: encrypted imports, Unicode, wrong password, damaged payload, re-use and size limits");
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
    static void timings()throws Exception{
        String raw="[00:01.00]第一行\n[00:04.00]第二句";
        Lrc words=Lrc.parse("[00:01.00]<00:01.00>第<00:01.30>一行<00:03.00>\n[00:04.00]<00:04.00>第二<00:04.30>句<00:04.60>");
        TimingMap src=new TimingMap("测试","歌手",8100,0,words);
        byte[] file=src.encode();
        assert src.name.matches("[0-9a-f]{64}\\.ltm")&&file.length==112;
        assert !new String(file,"UTF-8").contains("第一行");
        Lrc target=Lrc.parse(raw);
        TimingMap dest=new TimingMap("测试","歌手",8100,0,target);
        assert dest.name.equals(src.name)&&dest.encode()==null;
        assert TimingMap.apply(target,dest.decode(file),0);
        assert !target.lines.get(0).words&&target.lines.get(1).spans.equals(words.lines.get(1).spans);
        assert !TimingMap.apply(words,dest.decode(file),-1);
        for(TimingMap other:Arrays.asList(new TimingMap("测试","其他",8100,0,target),
                new TimingMap("测试","歌手",12000,0,target),new TimingMap("测试","歌手",8100,4,target),
                new TimingMap("测试","歌手",8100,0,Lrc.parse(raw+"改")))){
            try{other.decode(file);throw new AssertionError("mismatch");}catch(IOException ok){}
        }
        byte[] corrupt=file.clone();corrupt[45]=127;
        byte[] broken=corrupt.clone();
        System.arraycopy(java.security.MessageDigest.getInstance("SHA-256").digest(Arrays.copyOf(broken,80)),0,broken,80,32);
        for(byte[] b:new byte[][]{corrupt,broken,Arrays.copyOf(file,90),new byte[65537]}){
            try{dest.decode(b);throw new AssertionError("invalid file");}catch(IOException ok){}
        }
        int[] step={0};
        OkHttpClient client=new OkHttpClient.Builder().addInterceptor(chain->{
            Request req=chain.request();int i=step[0]++;
            assert req.header("Authorization").equals(Credentials.basic("test","app"));
            assert req.url().encodedPath().equals("/dav/LumaTiming/"+(i<2?"":src.name));
            assert req.method().equals(new String[]{"MKCOL","PROPFIND","GET","PUT","PUT","GET","GET","GET","GET"}[i]);
            int code=new int[]{405,207,404,201,412,200,302,200,401}[i];
            if(i==1)assert "0".equals(req.header("Depth"));
            if(i==3||i==4){
                assert "*".equals(req.header("If-None-Match"));
                okio.Buffer payload=new okio.Buffer();req.body().writeTo(payload);
                assert Arrays.equals(file,payload.readByteArray());
            }
            return new Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(code).message("mock")
                .header("Location","https://elsewhere.invalid").body(ResponseBody.create(null,i==7?new byte[65537]:file)).build();
        }).build();
        TimingDav dav=new TimingDav(client,HttpUrl.parse("https://example.invalid/dav/"),"test","app");
        dav.check();assert dav.get(src.name)==null;
        assert dav.create(src.name,file)&&!dav.create(src.name,file);
        assert Arrays.equals(file,dav.get(src.name));
        for(int i=0;i<3;i++)try{dav.get(src.name);throw new AssertionError("unsafe response");}catch(IOException ok){}
        dav.close();
        try{dav.get(src.name);throw new AssertionError("closed");}catch(IOException ok){}
        assert step[0]==9;
        TimingMap ai=new TimingMap("测试","歌手",8100,0,target,true);
        assert !ai.name.equals(src.name);
        try{ai.decode(file);throw new AssertionError("wrong domain");}catch(IOException ok){}
        Map<Integer,TreeMap<Long,Integer>> local=new TreeMap<>(),cloud=new TreeMap<>();
        local.put(0,words.lines.get(0).spans);cloud.put(1,words.lines.get(1).spans);
        int[] retries={0};
        OkHttpClient shared=new OkHttpClient.Builder().addInterceptor(chain->{
            Request req=chain.request();int i=retries[0]++;
            assert req.url().encodedPath().endsWith("/"+ai.name);
            if(i%2==1){
                assert req.method().equals("PUT");
                if(i==1)assert "*".equals(req.header("If-None-Match"));
                else {
                    assert "\"v2\"".equals(req.header("If-Match"));
                    okio.Buffer payload=new okio.Buffer();req.body().writeTo(payload);
                    assert ai.decode(payload.readByteArray()).size()==2;
                }
            }
            return new Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(new int[]{404,412,200,204}[i])
                .header("ETag","\"v2\"").message("test").body(ResponseBody.create(null,ai.encode(cloud))).build();
        }).build();
        new TimingDav(shared,HttpUrl.parse("https://example.invalid/"),"test","app").merge(ai,local);
        assert retries[0]==4&&local.size()==2;
        System.out.println("PASS: AI cache separation and conditional cloud merge");

        StringBuilder text=new StringBuilder();
        for(int i=0;i<50;i++){
            int t=i*5000;
            text.append("[").append(t).append(",5000]");
            for(int j=0;j<10;j++)text.append("(").append(t+j*500).append(",400,0)字");
            text.append("\n");
        }
        Lrc yrc=Lrc.parse(Lrc.enhanced(text.toString()));
        int size=new TimingMap("x","y",250000,0,yrc).encode().length;
        assert size==6268:size;
        System.out.println("PASS: WebDAV, timing cache, 500 characters with gaps = "+size+" bytes");
    }
    public static void main(String[] args)throws Exception{
        timings();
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
                    src / "TimingDav.java",src / "TimingMap.java",src / "Lrc.java",
                    src / "OfflineFile.java",src / "SourceDownload.java",src / "SourceEnvelope.java",src / "SourceLinks.java"], check=True)
    subprocess.run(["java", "-ea", "-cp", cp, "net.lumadsd.tv.OnlineCheck", tmp], check=True)
