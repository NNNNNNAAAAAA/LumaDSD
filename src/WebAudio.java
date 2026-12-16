package net.lumadsd.tv;

import okhttp3.*;
import java.util.concurrent.TimeUnit;
import java.io.*;
import java.net.*;
import java.util.*;
import org.json.JSONObject;
import java.nio.charset.StandardCharsets;

/** Public HTTPS only. DNS is checked on the actual connection, including each redirect. */
final class WebAudio implements ReadAhead.Source {
    static final class Problem extends IOException{
        Problem(String description){super(description);}
    }
    // Keep exception text, URLs, query strings and credentials out of diagnostics.
    static String failure(Exception e,boolean reading){
        if(e instanceof Problem||e instanceof ReadAhead.Permanent)return e.getMessage();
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
    interface Provider { WebAudio open(String path)throws Exception; }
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
    static String request(JSONObject o,Access access,int max)throws Exception{
        HttpUrl target=url(o.getString("url"));
        access.allow(target.host());
        Request.Builder b=new Request.Builder().url(target);
        String method=o.optString("method","GET");
        if(method.equals("POST")){
            String type=o.optBoolean("form")?"application/x-www-form-urlencoded":"application/json";
            b.post(RequestBody.create(MediaType.parse(type),o.optString("body","")));
        }else if(!method.equals("GET"))throw new IOException();
        Call call=client.newCall(b.build());
        call.timeout().timeout(12,TimeUnit.SECONDS);
        try(Response r=call.execute()){
            if(r.code()!=200||r.body()==null)throw new IOException();
            return new String(read(r.body().byteStream(),max),StandardCharsets.UTF_8);
        }
    }
    private final Access access;
    private final OkHttpClient http;
    private final Request fixed;
    private HttpUrl target;
    private Response response;
    private InputStream in;
    private long position;
    private String etag;
    private volatile Call pending;
    private volatile boolean cancelled;
    long size=-1;
    static String unsupported(String link){
        HttpUrl u;
        try{u=url(link);}catch(IOException e){return link.regionMatches(true,0,"http://",0,7)?"不支持 HTTP":"非公网 HTTPS 直链";}
        return u.encodedPath().toLowerCase(Locale.ROOT).endsWith(".m3u8")?"暂不支持 HLS":"";
    }
    WebAudio(String address,Access allow)throws IOException{
        fixed=null;http=client;
        String reason=unsupported(address);
        if(!reason.isEmpty())throw new Problem(reason+"，请换用 HTTPS 音频直链");
        target=url(address);
        access=allow;connect(0,true);
    }
    WebAudio(OkHttpClient http,Request req,Access allow)throws IOException{
        this.http=http;fixed=req;target=req.url();access=allow;
        if(!target.isHttps()||http.followRedirects())throw new IOException();
        connect(0,true);
    }
    private void connect(long at,boolean first)throws IOException{
        close();
        for(int hops=0;hops<=3;hops++){
            if(cancelled)throw new InterruptedIOException();
            access.allow(target.host());
            Request.Builder b=(fixed==null?new Request.Builder().url(target):fixed.newBuilder()).header("Accept-Encoding","identity");
            if(at>0)b.header("Range","bytes="+at+"-");
            if(etag!=null)b.header("If-Match",etag);
            pending=http.newCall(b.build());
            if(cancelled)throw new InterruptedIOException();
            Response r=pending.execute();
            try{
                if(r.isRedirect()){
                    if(fixed!=null)throw new IOException();
                    HttpUrl next=target.resolve(r.header("Location",""));
                    if(next==null)throw new IOException();
                    target=url(next.toString());continue;
                }
                if(!r.isSuccessful()){
                    if(r.code()>=400&&r.code()<500)throw new ReadAhead.Permanent(status(r.code()),r.code()==416);
                    throw new Problem(status(r.code()));
                }
                if(r.body()==null)throw new IOException();
                long length=r.body().contentLength();
                if(at==0&&r.code()==200){
                    if(!first&&length!=size)throw new IOException();
                    if(first){
                        if(length>0&&"bytes".equalsIgnoreCase(r.header("Accept-Ranges")))size=length;
                        String value=r.header("ETag");
                        if(value!=null&&value.startsWith("\""))etag=value;
                    }
                }else if(r.code()!=206||!r.header("Content-Range","").equals("bytes "+at+"-"+(size-1)+"/"+size))
                    throw new IOException();
                in=r.body().byteStream();position=at;response=r;return;
            }finally{if(r!=response)r.close();}
        }
        throw new IOException();
    }
    public int read(byte[] b,long at,int n)throws IOException{
        if(cancelled)throw new InterruptedIOException();
        if(position!=at||response==null)connect(at,false);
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
    void cancel(){cancelled=true;Call c=pending;if(c!=null)c.cancel();}
    public void close(){if(response!=null)response.close();response=null;}
}
