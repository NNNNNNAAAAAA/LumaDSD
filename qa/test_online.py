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
    static int calls=0;
    static boolean truncate,wrongOffset,redirect,changed;
    static Response respond(Interceptor.Chain chain)throws IOException{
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
                    src / "OfflineFile.java"], check=True)
    subprocess.run(["java", "-ea", "-cp", cp, "net.lumadsd.tv.OnlineCheck", tmp], check=True)
