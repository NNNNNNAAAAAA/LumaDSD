package net.lumadsd.tv;

import okhttp3.*;
import java.io.*;
import java.util.Map;
import java.util.TreeMap;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

/** Only contact the configured HTTPS server. No redirects, listings or DELETE. */
final class TimingDav {
    private static final MediaType BINARY=MediaType.parse("application/octet-stream");
    private final HttpUrl folder;
    private final String auth;
    private final OkHttpClient http;
    private volatile Call active;
    private volatile boolean closed;

    TimingDav(OkHttpClient client,HttpUrl base,String user,String password)throws IOException{
        if(!base.isHttps()||!base.username().isEmpty()||!base.password().isEmpty()||
                base.query()!=null||base.fragment()!=null||user.isEmpty()||user.contains(":")||password.isEmpty())
            throw new IOException();
        folder=base.newBuilder().addPathSegment("LumaTiming").addPathSegment("").build();
        auth=Credentials.basic(user,password,StandardCharsets.UTF_8);
        http=client.newBuilder().followRedirects(false).followSslRedirects(false)
            .callTimeout(15,TimeUnit.SECONDS).retryOnConnectionFailure(false).build();
    }
    void close(){
        closed=true;Call c=active;if(c!=null)c.cancel();
    }
    private Request.Builder request(String file){
        return new Request.Builder().url(file.isEmpty()?folder:folder.newBuilder().addPathSegment(file).build())
            .header("Authorization",auth).header("Cache-Control","no-store");
    }
    private Response send(Request.Builder req)throws IOException{
        Call c=http.newCall(req.build());active=c;
        if(closed)throw new IOException();
        return c.execute();
    }
    void check()throws IOException{
        try(Response r=send(request("").method("MKCOL",null))){
            if(r.code()!=201&&r.code()!=405)throw new IOException();
        }
        try(Response r=send(request("").header("Depth","0").method("PROPFIND",null))){
            if(r.code()!=207)throw new IOException();
        }
    }
    private String etag;
    byte[] get(String file)throws IOException{
        etag=null;
        try(Response r=send(request(file))){
            if(r.code()==404)return null;
            if(r.code()!=200||r.body()==null||r.body().contentLength()>TimingMap.LIMIT)throw new IOException();
            ByteArrayOutputStream out=new ByteArrayOutputStream();
            InputStream in=r.body().byteStream();
            byte[] buf=new byte[4096];int n;
            while((n=in.read(buf))!=-1){
                if(out.size()+n>TimingMap.LIMIT)throw new IOException();
                out.write(buf,0,n);
            }
            etag=r.header("ETag");
            return out.toByteArray();
        }
    }
    boolean create(String file,byte[] bytes)throws IOException{
        return put(file,bytes,null);
    }
    // Preserve rows from other devices. Never overwrite an unversioned object.
    void merge(TimingMap map,Map<Integer,TreeMap<Long,Integer>> rows)throws IOException{
        for(int attempt=0;attempt<2;attempt++){
            byte[] data=get(map.name);
            if(data!=null){
                Map<Integer,TreeMap<Long,Integer>> other=map.decode(data);
                rows.putAll(other);
                if(rows.size()==other.size())return;
                if(etag==null||!etag.startsWith("\"")||!etag.endsWith("\""))throw new IOException();
            }
            if(rows.isEmpty())return;
            byte[] combined=map.encode(rows);
            if(combined==null)throw new IOException();
            if(put(map.name,combined,etag))return;
        }
        throw new IOException();
    }
    private boolean put(String file,byte[] bytes,String match)throws IOException{
        if(bytes.length>TimingMap.LIMIT)throw new IOException();
        try(Response r=send(request(file).header(match==null?"If-None-Match":"If-Match",match==null?"*":match).put(RequestBody.create(BINARY,bytes)))){
            if(r.code()==412)return false;
            if(r.code()!=201&&r.code()!=204&&r.code()!=200)throw new IOException();
            return true;
        }
    }
}
