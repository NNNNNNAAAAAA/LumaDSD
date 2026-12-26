package net.lumadsd.tv;

import okhttp3.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.CompletableFuture;
import java.io.*;
import java.net.*;
import java.util.*;
import org.json.JSONObject;
import java.nio.charset.StandardCharsets;

/** Public HTTPS only. DNS is checked on the actual connection, including each redirect. */
final class WebAudio implements ReadAhead.Source {
    static class Problem extends IOException{
        final int httpStatus;
        Problem(String description){this(description,0);}
        Problem(String description,int status){super(description);httpStatus=status;}
    }
    // Returned only after a lossless lookup fails. Nothing is written to the source preferences.
    static final class NoLossless extends Problem {
        final String id,path,revision,level;
        NoLossless(String message,String id,String path,String revision,String level){
            super(message);this.id=id;this.path=path;this.revision=revision;this.level=level;
        }
        String bitrate(){return level.equals("320k")?"320 kbps":"128 kbps";}
    }
    // Keep exception text, URLs, query strings and credentials out of diagnostics.
    static String failure(Exception e,boolean reading){
        if(e instanceof Expired||e instanceof Problem||e instanceof ReadAhead.Permanent)return e.getMessage();
        if(e instanceof SocketTimeoutException)return reading?"在线音频读取超时，请重试":"连接在线音源超时，请稍后重试";
        if(e instanceof UnknownHostException)return "域名无法解析或不在允许范围";
        if(e instanceof javax.net.ssl.SSLException)return "HTTPS 连接失败，请检查服务器证书";
        return reading?"在线音频读取中断":"在线音源不可用，请检查音质、域名授权和网络";
    }
    static String status(int code){
        switch(code){
            case 401:case 403:return "服务器拒绝访问 ("+code+")，请检查授权";
            case 404:case 410:return "音频地址已失效或不存在 ("+code+")";
            case 429:return "请求过于频繁 (429)，请稍后再试";
            case 416:return "服务器不支持此定位，请从头播放";
            default:return "音频服务响应异常 ("+code+")";
        }
    }
    interface Access { void allow(String host)throws IOException; }
    interface Provider { WebAudio open(String path,Session session)throws Exception; }
    // Exists before the first script call, including while Input is still opening.
    static final class Session {
        private volatile boolean cancelled;
        private volatile Call pending;
        private volatile CompletableFuture<Boolean> prompt;
        void check()throws InterruptedIOException{
            if(cancelled)throw new InterruptedIOException();
        }
        void waiting(CompletableFuture<Boolean> answer){
            prompt=answer;
            if(cancelled)answer.complete(false);
        }
        Response execute(Call call)throws IOException{
            pending=call;
            check();
            return call.execute();
        }
        void cancel(){
            cancelled=true;
            CompletableFuture<Boolean> answer=prompt;
            if(answer!=null)answer.complete(false);
            Call c=pending;
            if(c!=null)c.cancel();
        }
    }
    static boolean external(InetAddress addr){
        if(addr.isLoopbackAddress()||addr.isSiteLocalAddress()||addr.isLinkLocalAddress()||
                addr.isAnyLocalAddress()||addr.isMulticastAddress())return false;
        byte[] raw=addr.getAddress();
        int a=raw[0]&255,b=raw[1]&255;
        if(raw.length==16)return (a&224)==32&&!(a==32&&b==2)&&!(a==32&&b==1&&raw[2]==0&&raw[3]==0);
        return a!=0&&a<224&&!(a==100&&b>=64&&b<=127)&&!(a==198&&(b==18||b==19))&&!(a==192&&b==0);
    }
    static final OkHttpClient client=new OkHttpClient.Builder()
        .proxy(Proxy.NO_PROXY).followRedirects(false).followSslRedirects(false)
        .connectTimeout(6,TimeUnit.SECONDS).readTimeout(10,TimeUnit.SECONDS)
        .dns(host->{
            List<InetAddress> all=Dns.SYSTEM.lookup(host);
            for(InetAddress a:all)if(!external(a))throw new UnknownHostException();
            return all;
        }).build();
    static HttpUrl url(String text)throws IOException{
        if(text==null||text.length()>8192)throw new IOException();
        HttpUrl u=HttpUrl.parse(text);
        if(u==null||!u.isHttps()||u.port()!=443||!u.username().isEmpty()||!u.password().isEmpty()
            ||u.host().length()>253||!u.host().matches("[a-z0-9._-]+\\.[a-z][a-z0-9-]*"))throw new IOException();
        return u;
    }
    static byte[] read(InputStream in,int max)throws IOException{
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        byte[] buf=new byte[8192];
        int n;
        while((n=in.read(buf))!=-1){
            if(out.size()+n>max)throw new IOException();
            out.write(buf,0,n);
        }
        return out.toByteArray();
    }
    static void requestHeaders(Request.Builder b,JSONObject headers){
        if(headers==null)return;
        // Never forward cookies, authorization, proxy, origin or routing headers.
        for(Iterator<String> it=headers.keys();it.hasNext();){
            String key=it.next();
            if(!key.equalsIgnoreCase("Accept")&&!key.equalsIgnoreCase("Content-Type")&&
                    !key.equalsIgnoreCase("X-Request-Key"))continue;
            Object value=headers.opt(key);
            if(value instanceof String&&((String)value).matches("[ -~]{1,512}"))b.header(key,(String)value);
        }
    }
    static String request(JSONObject o,Access access,int max)throws Exception{
        return request(o,access,max,new Session());
    }
    static String request(JSONObject o,Access access,int max,Session network)throws Exception{
        network.check();
        HttpUrl target=url(o.getString("url"));
        access.allow(target.host());
        Request.Builder b=new Request.Builder().url(target);
        if(target.host().equals("api.bilibili.com"))b.header("User-Agent",PLAYER);
        requestHeaders(b,o.optJSONObject("headers"));
        String method=o.optString("method","GET");
        if(method.equals("POST")){
            String type=o.optBoolean("form")?"application/x-www-form-urlencoded":"application/json";
            b.post(RequestBody.create(MediaType.parse(type),o.optString("body","")));
        }else if(!method.equals("GET"))throw new IOException();
        Call call=client.newCall(b.build());
        call.timeout().timeout(12,TimeUnit.SECONDS);
        try(Response r=network.execute(call)){
            if(r.code()!=200||r.body()==null)throw new Problem("音源接口响应异常 ("+r.code()+")",r.code());
            return new String(read(r.body().byteStream(),max),StandardCharsets.UTF_8);
        }
    }
    interface Renewal { String resolve()throws Exception; }
    static final class Expired extends IOException{
        Expired(int status){super(WebAudio.status(status));}
    }
    Renewal renewal;
    String origin="",reason="";
    private boolean triedRenewal;
    volatile boolean renewed;
    private final Access access;
    private final OkHttpClient http;
    private final Request fixed;
    private HttpUrl target;
    private Response response;
    private InputStream in;
    private long position,responseEnd;
    private static final String PLAYER="LumaDSD/1.0 (Android; audio player)";
    private static final long SEGMENT=1024L*1024;
    private String etag;
    private boolean rangeSupported,refresh;
    // Called only by the reader thread. Defer closing the old response until
    // read() runs outside the queue lock. Only resume a verified byte range.
    public boolean refreshStream(){
        return refresh=fixed==null&&rangeSupported&&etag!=null&&size>0&&position>0&&position<size;
    }
    private final Session network;
    long size=-1;
    static String unsupported(String link){
        HttpUrl u;
        try{u=url(link);}catch(IOException e){return link.regionMatches(true,0,"http://",0,7)?"不支持 HTTP":"非公网 HTTPS 直链";}
        return u.encodedPath().toLowerCase(Locale.ROOT).endsWith(".m3u8")?"暂不支持 HLS":"";
    }
    // Fixed public origin for Bilibili audio. Never forward a script-supplied referrer
    // or carry this header over to another host on redirect.
    static boolean audioHeaders(Request.Builder b,HttpUrl u){
        if((u.host().endsWith(".bilivideo.com")||u.host().endsWith(".bilivideo.cn")||
                u.host().equals("upos-hz-mirrorakam.akamaized.net"))&&
                u.encodedPath().matches("(?i).*\\.(m4s|m4a)")){
            b.header("Referer","https://www.bilibili.com/").header("User-Agent",PLAYER);
            return true;
        }
        return false;
    }
    WebAudio(String address,Access allow)throws IOException{
        this(address,allow,new Session());
    }
    WebAudio(String address,Access allow,Session network)throws IOException{
        this.network=network;
        fixed=null;http=client;
        String reason=unsupported(address);
        if(!reason.isEmpty())throw new Problem(reason+"，请换用 HTTPS 音频直链");
        target=url(address);
        access=allow;connect(0,true);
    }
    WebAudio(OkHttpClient http,Request req,Access allow)throws IOException{
        this(http,req,allow,new Session());
    }
    WebAudio(OkHttpClient http,Request req,Access allow,Session network)throws IOException{
        this.network=network;
        this.http=http;fixed=req;target=req.url();access=allow;
        if(!target.isHttps()||http.followRedirects())throw new IOException();
        connect(0,true);
    }
    private void connect(long at,boolean first)throws IOException{
        try{openRange(at,first);}
        catch(Expired expired){
            if(first)throw expired;
            // Do not splice a second encode, a different recording or an unverified range.
            if(renewal==null||triedRenewal||etag==null||size<=0||!rangeSupported)
                throw new ReadAhead.Permanent(expired.getMessage(),false);
            triedRenewal=true;
            try{
                network.check();
                String address=renewal.resolve();
                network.check();
                target=url(address);
                openRange(at,false);renewed=true;
            }catch(ReadAhead.Permanent e){throw e;}
            catch(Exception e){throw new ReadAhead.Permanent("地址已失效，未能验证同一音轨，请重试",false);}
        }
    }
    private void openRange(long at,boolean first)throws IOException{
        close();
        boolean probe=first;
        for(int hops=0;hops<=3;hops++){
            network.check();
            access.allow(target.host());
            Request.Builder b=(fixed==null?new Request.Builder().url(target):fixed.newBuilder()).header("Accept-Encoding","identity");
            boolean segmented=fixed==null&&audioHeaders(b,target);
            boolean range=at>0||(!first&&segmented&&size>0)||probe&&target.encodedPath().toLowerCase(Locale.ROOT)
                .matches(".*\\.(mp3|flac|mp4|m4a|m4s|aac|ogg|opus|wav|dsf|dff|tak|ape)");
            // Some DASH audio hosts require an explicit upper bound on every byte range.
            long end=segmented&&range?at+Math.min(SEGMENT,size<0?SEGMENT:size-at):-1;
            if(range)b.header("Range","bytes="+at+"-"+(end<0?"":Long.toString(end-1)));
            if(etag!=null)b.header("If-Match",etag);
            Response r=network.execute(http.newCall(b.build()));
            try{
                if(r.isRedirect()){
                    if(fixed!=null)throw new IOException();
                    HttpUrl next=target.resolve(r.header("Location",""));
                    if(next==null)throw new IOException();
                    target=url(next.toString());continue;
                }
                if(probe&&range&&r.code()==416){probe=false;hops--;continue;}
                if(r.code()==412)throw new ReadAhead.Permanent("在线音频已更改，请重新播放");
                if(fixed==null&&(r.code()==404||r.code()==410))throw new Expired(r.code());
                if(!r.isSuccessful()){
                    if(r.code()>=400&&r.code()<500)throw new ReadAhead.Permanent(status(r.code()),r.code()==416);
                    throw new Problem(status(r.code()));
                }
                if(r.body()==null)throw new IOException();
                long length=r.body().contentLength();
                String value=r.header("ETag");
                if(first&&value!=null&&value.startsWith("\""))etag=value;
                if(etag!=null&&(triedRenewal||value!=null)&&!etag.equals(value))
                    throw new ReadAhead.Permanent("在线音频已更改，请重新播放");
                if(at==0&&r.code()==200){
                    if(!first&&length!=size)throw new ReadAhead.Permanent("在线音频长度已更改，请重新播放");
                    if(first&&length>0&&"bytes".equalsIgnoreCase(r.header("Accept-Ranges")))size=length;
                    responseEnd=size;
                }else{
                    String span=r.header("Content-Range","");
                    if(first&&range&&r.code()==206){
                        try{size=Long.parseLong(span.substring(span.lastIndexOf('/')+1));}
                        catch(NumberFormatException ignored){}
                    }
                    responseEnd=end<0?size:Math.min(size,end);
                    if(r.code()!=206||size<=at||!span.equals("bytes "+at+"-"+(responseEnd-1)+"/"+size)
                            ||length>=0&&length!=responseEnd-at)
                        throw new ReadAhead.Permanent("服务器返回的音频范围不一致，请重新播放");
                }
                rangeSupported=r.code()==206;
                in=r.body().byteStream();position=at;response=r;return;
            }finally{if(r!=response)r.close();}
        }
        throw new IOException();
    }
    public int read(byte[] b,long at,int n)throws IOException{
        network.check();
        if(size>0&&at>=size)return -1;
        if(refresh){refresh=false;close();}
        if(position!=at||response==null||position==responseEnd)connect(at,false);
        if(responseEnd>0)n=(int)Math.min(n,responseEnd-at);
        int count=in.read(b,0,n);
        // Fill read-ahead blocks for files. Never wait for a whole block on live streams.
        if(size>0&&count>0)while(count<n&&position+count<size){
            int more=in.read(b,count,n-count);
            if(more<=0)break;
            count+=more;
        }
        if(count>0)position+=count;
        if(count<0&&position<size)throw new EOFException();
        return count;
    }
    public void reopen(){close();}
    void cancel(){network.cancel();}
    public void close(){if(response!=null)response.close();response=null;}
}
