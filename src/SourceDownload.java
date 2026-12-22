package net.lumadsd.tv;

import okhttp3.*;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.TimeUnit;

/** Import-time HTTPS only. Share links and anonymous cookies never enter a plugin. */
final class SourceDownload {
    private static final String SHORT="1drv.ms", DRIVE="onedrive.live.com";
    private static final int MAX_REDIRECTS=6;
    static final class ShareProblem extends IOException {
        ShareProblem(String message){super(message);}
    }
    private static boolean share(String host){
        return SHORT.equals(host)||DRIVE.equals(host);
    }
    private static boolean destination(String host){
        return share(host)||host.endsWith(".files.1drv.com")||host.endsWith(".storage.live.com")||
            host.equals("my.microsoftpersonalcontent.com");
    }
    // A jar exists only on this download's client. Even a Domain cookie stays on its issuing host.
    private static final class Visit implements CookieJar {
        final Map<String,List<Cookie>> hosts=new HashMap<>();
        public void saveFromResponse(HttpUrl url,List<Cookie> values){
            if(!share(url.host()))return;
            List<Cookie> saved=hosts.computeIfAbsent(url.host(),key->new ArrayList<>());
            for(Cookie c:values){
                saved.removeIf(old->old.name().equals(c.name())&&old.path().equals(c.path()));
                if(saved.size()<24&&c.expiresAt()>System.currentTimeMillis())saved.add(c);
            }
        }
        public List<Cookie> loadForRequest(HttpUrl url){
            List<Cookie> result=new ArrayList<>();
            for(Cookie c:hosts.getOrDefault(url.host(),Collections.emptyList()))
                if(c.expiresAt()>System.currentTimeMillis()&&c.matches(url))result.add(c);
            return result;
        }
    }
    static String fetch(String address,int limit)throws IOException{
        HttpUrl target=WebAudio.url(address.trim());
        boolean drive=share(target.host());
        OkHttpClient client=WebAudio.client;
        if(drive){
            if(target.encodedPath().startsWith("/f/")||target.encodedPath().startsWith("/:f:/"))
                throw new ShareProblem("请选择单个音源文件的共享链接，文件夹无法导入。");
            target=WebAudio.url(target.newBuilder().setQueryParameter("download","1").fragment(null).build().toString());
            client=client.newBuilder().cookieJar(new Visit()).build();
        }
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(drive?35:12);
        Set<HttpUrl> visited=new HashSet<>();
        for(int hops=0;hops<=MAX_REDIRECTS;hops++){
            if(!visited.add(target))throw new IOException();
            Request.Builder request=new Request.Builder().url(target);
            if(drive)request.header("User-Agent","LumaDSD/1.0 (Android; audio player)");
            Call call=client.newCall(request.build());
            long remaining=deadline-System.nanoTime();
            if(remaining<=0||Thread.currentThread().isInterrupted())throw new InterruptedIOException();
            call.timeout().timeout(Math.min(remaining,TimeUnit.SECONDS.toNanos(12)),TimeUnit.NANOSECONDS);
            try(Response response=call.execute()){
                if(drive&&response.isRedirect()){
                    String location=response.header("Location");
                    HttpUrl next=location==null?null:target.resolve(location);
                    if(next==null)throw new IOException();
                    if(next.host().equals("login.live.com")||next.host().equals("login.microsoftonline.com"))
                        throw new ShareProblem("OneDrive 要求登录。请先下载文件，再选择文件导入。");
                    if(!destination(next.host()))throw new ShareProblem("OneDrive 跳转到了未支持的站点，已停止下载。");
                    target=WebAudio.url(next.toString());
                    continue;
                }
                if(drive&&(response.code()==401||response.code()==403))
                    throw new ShareProblem("OneDrive 拒绝匿名下载，请检查共享权限，或下载后选择文件。");
                if(drive&&(response.code()==404||response.code()==410))
                    throw new ShareProblem("共享文件不存在或链接已失效。");
                if(drive&&response.code()==429)throw new ShareProblem("OneDrive 请求过于频繁，请稍后再试。");
                ResponseBody body=response.body();
                if(response.code()!=200||body==null||body.contentLength()>limit)throw new IOException();
                String mime=response.header("Content-Type","").toLowerCase(Locale.ROOT);
                if(mime.contains("text/html")||mime.contains("application/xhtml"))throw page(drive);
                byte[] bytes=WebAudio.read(body.byteStream(),limit);
                String text=StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
                String first=text.replaceFirst("^\\ufeff","").trim();
                if(first.startsWith("<"))throw page(drive);
                if(first.isEmpty()||text.indexOf('\0')>=0)throw new IOException();
                return text;
            }
        }
        throw new IOException();
    }
    private static IOException page(boolean drive){
        return drive?new ShareProblem("OneDrive 返回了网页，请使用允许下载的单文件共享链接。"):new IOException();
    }
}
