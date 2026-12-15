package net.lumadsd.tv;

import android.app.*;
import android.content.*;
import android.content.pm.*;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import java.io.*;
import java.net.*;
import java.security.MessageDigest;
import java.util.*;
import javax.net.ssl.HttpsURLConnection;
import org.json.*;

final class Updates {
    static final String REPO="NNNNNNAAAAAA/LumaDSD";
    static final String PAGE="https://github.com/"+REPO+"/releases";
    final Main ui;
    private boolean busy,waiting;
    private String ready;
    Updates(Main activity){ui=activity;}
    static int compare(String a,String b){
        String[] x=a.split("\\."),y=b.split("\\.");
        for(int i=0;i<3;i++){
            int diff=Integer.compare(Integer.parseInt(x[i]),Integer.parseInt(y[i]));
            if(diff!=0)return diff;
        }
        return 0;
    }
    static String asset(String version){return "LumaDSD-"+Variant.NAME+"-"+version+".apk";}
    static final class Release {
        String version,url,digest;
        long bytes;
        Release(JSONObject json)throws Exception{
            String tag=json.getString("tag_name");
            if(!tag.matches("v[0-9]{1,6}\\.[0-9]{1,6}\\.[0-9]{1,6}")||
                    json.optBoolean("draft")||json.optBoolean("prerelease"))throw new IOException();
            version=tag.substring(1);
            JSONArray assets=json.getJSONArray("assets");
            String expected=asset(version);
            for(int i=0;i<assets.length();i++){
                JSONObject a=assets.getJSONObject(i);
                if(!expected.equals(a.getString("name")))continue;
                url=PAGE+"/download/"+tag+"/"+expected;
                digest=a.getString("digest");
                bytes=a.getLong("size");
                if(url.equals(a.getString("browser_download_url")) && digest.matches("sha256:[0-9a-f]{64}")
                        && bytes>0 && bytes<200000000)return;
                break;
            }
            throw new IOException("Missing verified asset");
        }
    }
    static void fetch(String url,OutputStream output,long limit)throws Exception{
        URL next=new URL(url);
        for(int i=0;i<5;i++){
            String host=next.getHost();
            if(!"https".equals(next.getProtocol())||!(host.equals("api.github.com")||host.equals("github.com")||
                host.endsWith(".githubusercontent.com"))||next.getUserInfo()!=null)throw new IOException();
            HttpsURLConnection c=(HttpsURLConnection)next.openConnection();
            try{
                c.setConnectTimeout(10000);c.setReadTimeout(20000);
                c.setRequestProperty("User-Agent","LumaDSD-Android");
                c.setRequestProperty("Accept-Encoding","identity");
                c.setInstanceFollowRedirects(false);
                int status=c.getResponseCode();
                if(status>=300&&status<400){next=new URL(next,c.getHeaderField("Location"));continue;}
                if(status!=200)throw new IOException("HTTP "+status);
                try(InputStream in=c.getInputStream()){
                    byte[] buf=new byte[65536];int n;long count=0;
                    while((n=in.read(buf))!=-1){
                        if((count+=n)>limit)throw new IOException();
                        output.write(buf,0,n);
                    }
                }
                return;
            }finally{c.disconnect();}
        }
        throw new IOException();
    }
    String current(){
        try{return ui.getPackageManager().getPackageInfo(ui.getPackageName(),0).versionName;}
        catch(Exception e){throw new IllegalStateException(e);}
    }
    void menu(){
        boolean enabled=ui.prefs.getBoolean("autoCheck",true);
        new AlertDialog.Builder(ui).setTitle("Luma  "+current()+"  ·  "+Variant.NAME)
            .setMessage("启动时每天最多自动检查一次 GitHub Releases。仅请求公开版本信息，不上传曲目或共享账号。下载前会先询问你。")
            .setNegativeButton("返回",null)
            .setNeutralButton(enabled?"关闭自动检查":"开启自动检查",(d,i)->{
                ui.prefs.edit().putBoolean("autoCheck",!enabled).apply();
                ui.message(enabled?"自动检查已关闭":"自动检查已开启");
            }).setPositiveButton("立即检查",(d,i)->check(true)).show();
    }
    void check(boolean manual){
        long now=System.currentTimeMillis();
        if(busy){if(manual)ui.message("正在检查或下载更新");return;}
        if(!manual&&(!ui.prefs.getBoolean("autoCheck",true)||now-ui.prefs.getLong("lastCheck",0)<86400000L))return;
        if(!manual)ui.prefs.edit().putLong("lastCheck",now).apply();
        busy=true;
        if(manual)ui.message("正在检查 GitHub 更新");
        new Thread(()->{
            try{
                ByteArrayOutputStream body=new ByteArrayOutputStream();
                fetch("https://api.github.com/repos/"+REPO+"/releases/latest",body,2000000);
                Release r=new Release(new JSONObject(body.toString("UTF-8")));
                ui.runOnUiThread(()->{
                    busy=false;
                    if(!visible())return;
                    if(compare(r.version,current())<=0){if(manual)ui.message("已是最新版本 "+current());return;}
                    new AlertDialog.Builder(ui).setTitle("发现新版本 "+r.version)
                        .setMessage(Variant.NAME+"  ·  "+String.format(Locale.ROOT,"%.1f MB",r.bytes/1e6)+"\n下载后将验证文件和签名，由系统确认安装。")
                        .setNegativeButton("稍后",null).setPositiveButton("下载",(d,i)->download(r)).show();
                });
            }catch(Exception e){failed(manual,"无法获取对应版本，请检查 GitHub 连接");}
        },"release-check").start();
    }
    boolean visible(){return !ui.isFinishing()&&!ui.isDestroyed()&&ui.resumed;}
    void failed(boolean manual,String message){
        ui.runOnUiThread(()->{busy=false;if(manual&&visible())ui.message(message);});
    }
    @SuppressWarnings("deprecation")
    private void verify(File apk,String version)throws Exception{
        PackageManager pm=ui.getPackageManager();
        int flags=Build.VERSION.SDK_INT>=28?PackageManager.GET_SIGNING_CERTIFICATES:PackageManager.GET_SIGNATURES;
        PackageInfo own=pm.getPackageInfo(ui.getPackageName(),flags);
        PackageInfo next=pm.getPackageArchiveInfo(apk.getPath(),flags);
        if(next==null||!own.packageName.equals(next.packageName)||!version.equals(next.versionName)
            ||next.versionCode<=own.versionCode)throw new IOException();
        Signature[] a=Build.VERSION.SDK_INT>=28?own.signingInfo.getApkContentsSigners():own.signatures;
        Signature[] b=Build.VERSION.SDK_INT>=28?next.signingInfo.getApkContentsSigners():next.signatures;
        if(a==null||a.length!=1||!Arrays.equals(a,b))throw new IOException();
    }
    private void download(Release r){
        if(busy)return;
        busy=true;ui.message("正在下载更新…");
        new Thread(()->{
            File part=new File(ui.getCacheDir(),"download.apk");
            try{
                MessageDigest hash=MessageDigest.getInstance("SHA-256");
                try(OutputStream out=new java.security.DigestOutputStream(new FileOutputStream(part),hash)){
                    fetch(r.url,out,r.bytes);
                }
                StringBuilder hex=new StringBuilder("sha256:");
                for(byte b:hash.digest())hex.append(String.format(Locale.ROOT,"%02x",b&255));
                if(part.length()!=r.bytes||!r.digest.equals(hex.toString()))throw new IOException();
                verify(part,r.version);
                if(!part.renameTo(ApkProvider.file(ui)))throw new IOException();
                ui.runOnUiThread(()->{busy=false;ready=r.version;if(visible())install();});
            }catch(Exception e){failed(true,"下载或校验失败，未安装更新");}
            finally{part.delete();}
        },"apk-download").start();
    }
    void resume(){
        if(waiting){waiting=false;if(!ui.getPackageManager().canRequestPackageInstalls()){ready=null;return;}}
        if(ready!=null)install();
    }
    private void install(){
        try{
            if(!ui.getPackageManager().canRequestPackageInstalls()){
                waiting=true;
                ui.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,Uri.parse("package:"+ui.getPackageName())));
                return;
            }
            ready=null;
            ui.startActivity(new Intent(Intent.ACTION_VIEW).setDataAndType(ApkProvider.uri(ui),ApkProvider.APK)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
        }catch(Exception e){ready=null;waiting=false;ui.message("请在系统设置中允许安装应用，或前往 GitHub 下载");}
    }
}
