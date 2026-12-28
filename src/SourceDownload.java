package net.lumadsd.tv;

import okhttp3.*;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.regex.*;

/** Import-time HTTPS only. Share links and anonymous cookies never enter a plugin. */
final class SourceDownload {
    private static final String SHORT="1drv.ms", DRIVE="onedrive.live.com";
    private static final String NUT="www.jianguoyun.com";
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
            if(!share(url.host())&&!NUT.equals(url.host()))return;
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
        if((NUT.equals(target.host())||"jianguoyun.com".equals(target.host()))&&target.encodedPath().startsWith("/p/"))
            return nutstore(target,limit);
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
                return file(response,limit,drive?"OneDrive":null,-1);
            }
        }
        throw new IOException();
    }
    private static String file(Response r,int limit,String provider,int expected)throws IOException{
        ResponseBody body=r.body();
        int max=SourceEnvelope.wireLimit(limit);
        if(r.code()!=200||body==null||body.contentLength()>max)throw new IOException();
        String mime=r.header("Content-Type","").toLowerCase(Locale.ROOT);
        if(mime.contains("text/html")||mime.contains("application/xhtml"))throw page(provider);
        byte[] bytes=WebAudio.read(body.byteStream(),max);
        String text=SourceEnvelope.decode(bytes,limit);
        String first=text.replaceFirst("^\\ufeff","").trim();
        if(first.startsWith("<"))throw page(provider);
        if(first.isEmpty()||text.indexOf('\0')>=0)throw new IOException();
        if(expected>=0&&bytes.length!=expected)throw new ShareProblem("共享文件已变化或下载不完整，请稍后重试。");
        return text;
    }
    private static IOException page(String provider){
        return provider!=null?new ShareProblem(provider+" 返回了网页，请使用允许匿名下载的单文件共享链接。"):new IOException();
    }

    // Read only literal metadata from the public share page. Never evaluate page scripts.
    private static final Pattern NUT_FIELD=Pattern.compile(
        "(?m)^[ \\t]*(\\w{1,40})\\s*:\\s*(true|false|'[^'\\\\\\r\\n]{0,255}'|\\d{1,18})[ \\t]*,?[ \\t]*$");
    private static final Pattern NUT_URL=Pattern.compile("\\{\\s*\"url\"\\s*:\\s*\"([^\"\\\\\\s]{1,8192})\"\\s*\\}");
    private static final String NUT_DENIED="坚果云未允许匿名下载，请检查分享权限，或手动下载后导入。";
    private static String nutstore(HttpUrl link,int limit)throws IOException{
        Matcher m=Pattern.compile("/p/([a-zA-Z0-9_-]{8,128})/?").matcher(link.encodedPath());
        if(!m.matches())throw new ShareProblem("请使用坚果云的单文件分享链接。");
        String token=m.group(1);
        HttpUrl page=new HttpUrl.Builder().scheme("https").host(NUT).addPathSegment("p").addPathSegment(token).build();
        OkHttpClient client=WebAudio.client.newBuilder().cookieJar(new Visit()).build();
        long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(35);
        String html=nutText(client,page,end,65536);
        int start=html.indexOf("var PageInfo");
        int stop=html.indexOf("</script>",Math.max(start,0));
        if(start<0||stop<start)throw page("坚果云");
        Map<String,String> fields=new HashMap<>();
        Matcher field=NUT_FIELD.matcher(html.substring(start,stop));
        while(field.find()){
            String value=field.group(2);
            if(value.startsWith("'"))value=value.substring(1,value.length()-1);
            if(fields.put(field.group(1),value)!=null)throw page("坚果云");
        }
        if("true".equals(fields.get("isdir")))throw new ShareProblem("请选择坚果云中的单个文件，不能导入文件夹。");
        if("true".equals(fields.get("isrevoked"))||"true".equals(fields.get("isdeleted")))
            throw new ShareProblem("坚果云分享已取消或文件已删除。");
        if("true".equals(fields.get("needsPassword")))throw new ShareProblem("坚果云分享页需要提取码，请手动下载后导入。");
        for(String key:new String[]{"isdir","isrevoked","isdeleted","isuploading","needsPassword","needVerifyPhone",
                "canNotAccess","publisherDisabled","download_need_signin","download_is_disabled","watermark_is_enabled"})
            if(!"false".equals(fields.get(key)))throw new ShareProblem(NUT_DENIED);
        String name=fields.get("name"),sizeText=fields.get("size");
        if(!token.equals(fields.get("hash"))||name==null||name.isEmpty()||name.matches(".*[/\\\\\\p{Cntrl}].*")||
                sizeText==null||!sizeText.matches("[1-9]\\d{0,8}"))throw page("坚果云");
        int size=Integer.parseInt(sizeText);
        if(size>SourceEnvelope.wireLimit(limit))throw new ShareProblem("音源文件太大，请选择解密后不超过 320 KiB 的文件。");
        HttpUrl api=page.newBuilder().encodedPath("/d/ajax/fileops/pubFileLink")
            .addQueryParameter("k",token).addQueryParameter("name",name).addQueryParameter("wm","false").build();
        // The anonymous single-file response contains just one URL, valid only for this visit.
        Matcher url=NUT_URL.matcher(nutText(client,api,end,16384).trim().replace("\\/","/"));
        if(!url.matches())throw new ShareProblem(NUT_DENIED);
        HttpUrl download=WebAudio.url(url.group(1));
        try(Response r=nutRequest(client,download,end)){return file(r,limit,"坚果云",size);}
    }
    private static String nutText(OkHttpClient client,HttpUrl url,long end,int max)throws IOException{
        try(Response r=nutRequest(client,url,end)){
            ResponseBody body=r.body();
            if(body==null||body.contentLength()>max)throw new IOException();
            return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(WebAudio.read(body.byteStream(),max))).toString();
        }
    }
    private static Response nutRequest(OkHttpClient client,HttpUrl url,long end)throws IOException{
        if(!NUT.equals(url.host()))throw new ShareProblem("坚果云返回了未支持的下载站点。");
        long left=end-System.nanoTime();
        if(left<=0||Thread.currentThread().isInterrupted())throw new InterruptedIOException();
        Call call=client.newCall(new Request.Builder().url(url).header("User-Agent","LumaDSD/1.0 (Android; audio player)").build());
        call.timeout().timeout(Math.min(left,TimeUnit.SECONDS.toNanos(12)),TimeUnit.NANOSECONDS);
        Response r=call.execute();
        if(r.code()==200)return r;
        r.close();
        if(r.code()==404||r.code()==410)throw new ShareProblem("坚果云文件不存在或分享已失效。");
        if(r.code()==429)throw new ShareProblem("坚果云请求过于频繁，请稍后再试。");
        if(r.isRedirect()||r.code()==403||r.code()==401)throw new ShareProblem(NUT_DENIED);
        throw new ShareProblem("坚果云暂时无法下载，请稍后再试。");
    }
}
