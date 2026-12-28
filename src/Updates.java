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
    private static final String API="https://api.github.com/repos/"+REPO+"/releases";
    // Public mirror of signed release assets. No credentials are required.
    static final String GITEE_REPO="lieben/LumaDSD";
    static String mirror(String repo){
        return repo.matches("[a-zA-Z0-9_-]+/[a-zA-Z0-9_-]+")?"https://gitee.com/"+repo:"";
    }
    String source(){return mirror(GITEE_REPO).isEmpty()?"GitHub":"GitHub → Gitee";}
    final Main ui;
    private boolean checking,downloading,waiting,manualCheck;
    private int generation;
    private String ready;
    private Release pending;
    private final Reader reader;
    private final boolean previewBuild;
    Updates(Main activity){this(activity,Updates::read);}
    Updates(Main activity,Reader reader){ui=activity;this.reader=reader;previewBuild=current().contains("-");}
    boolean testing(){return ui.prefs.getBoolean("testUpdates",previewBuild);}
    String channel(){return testing()?"测试版":"正式版";}
    void channel(boolean test){
        if(test==testing()){
            // Explicitly selecting the build default should also survive a channel change.
            if(!ui.prefs.contains("testUpdates"))ui.prefs.edit().putBoolean("testUpdates",test).apply();
            return;
        }
        if(downloading){ui.message("下载完成后再切换更新渠道");return;}
        generation++;
        checking=false;pending=null;ready=null;waiting=false;
        ui.prefs.edit().putBoolean("testUpdates",test).remove("lastCheck").apply();
        ui.message(test?"已切换到测试版，可能包含不稳定功能":
            current().contains("-")?"已切回正式版，将等待更新的正式版，不会降级":"已切换到正式版");
        check(false);
    }
    static int compare(String a,String b){
        String[] x=a.split("[-.]"),y=b.split("[-.]");
        for(int i=0;i<3;i++){
            int diff=Integer.compare(Integer.parseInt(x[i]),Integer.parseInt(y[i]));
            if(diff!=0)return diff;
        }
        if(x.length!=5||y.length!=5)return Integer.compare(y.length,x.length);
        if(!x[3].equals(y[3]))return x[3].equals("rc")?1:-1;
        return Integer.compare(Integer.parseInt(x[4]),Integer.parseInt(y[4]));
    }
    static String asset(String version){return "LumaDSD-"+Variant.NAME+"-"+version+".apk";}
    static final class Release {
        String version,url,digest,backup;
        long bytes;
        Release(JSONObject json)throws IOException,JSONException{this(json,false);}
        Release(JSONObject json,boolean test)throws IOException,JSONException{this(json,test,"",false);}
        Release(JSONObject json,boolean test,String mirror,boolean fallback)throws IOException,JSONException{
            if(fallback&&mirror.isEmpty())throw new IOException();
            String tag=json.getString("tag_name");
            boolean preview=tag.contains("-");
            if(!tag.matches("v[0-9]{1,6}\\.[0-9]{1,6}\\.[0-9]{1,6}(?:-(?:beta|rc)\\.[0-9]{1,6})?")||
                    json.optBoolean("draft",true)||preview!=json.getBoolean("prerelease")||preview&&!test)throw new IOException();
            version=tag.substring(1);
            JSONArray assets=json.getJSONArray("assets");
            String expected=asset(version);
            for(int i=0;i<assets.length();i++){
                JSONObject a=assets.getJSONObject(i);
                if(!expected.equals(a.getString("name")))continue;
                String path="/releases/download/"+tag+"/"+expected;
                url=fallback?mirror+path:PAGE+"/download/"+tag+"/"+expected;
                if(!fallback&&!mirror.isEmpty())backup=mirror+path;
                digest=a.getString("digest");
                bytes=a.getLong("size");
                if((fallback||url.equals(a.getString("browser_download_url"))) && digest.matches("sha256:[0-9a-f]{64}")
                        && bytes>0 && bytes<200000000)return;
                break;
            }
            throw new IOException("Missing verified asset");
        }
    }
    // GitHub lists releases by date. A later maintenance build may be older than a candidate.
    static Release newest(JSONArray rows,boolean test)throws IOException{
        return newest(rows,test,"");
    }
    static Release newest(JSONArray rows,boolean test,String base)throws IOException{
        Release best=null;
        for(int i=0;i<rows.length();i++){
            JSONObject row=rows.optJSONObject(i);
            if(row==null)continue;
            try{
                Release r=new Release(row,test,base,false);
                if(best==null||compare(r.version,best.version)>0)best=r;
            }catch(IOException|JSONException ignored){/* Unrelated tag or missing variant. */}
        }
        if(best==null)throw new IOException("No verified release for this channel");
        return best;
    }
    interface Reader { String read(String url)throws Exception; }
    static Release latest(boolean test,String repo,Reader reader)throws Exception{
        String base=mirror(repo);
        try{
            String text=reader.read(API+(test?"?per_page=30":"/latest"));
            return test?newest(new JSONArray(text),true,base):new Release(new JSONObject(text),false,base,false);
        }catch(Exception first){
            if(base.isEmpty())throw first;
            String path=test?"/raw/master/testing.json":"/raw/master/latest.json";
            return new Release(new JSONObject(reader.read(base+path)),test,base,true);
        }
    }
    static String read(String url)throws Exception{
        ByteArrayOutputStream body=new ByteArrayOutputStream();
        fetch(url,body,2000000);
        return body.toString("UTF-8");
    }
    static void fetch(String url,OutputStream output,long limit)throws Exception{
        URL next=new URL(url);
        boolean gitee="gitee.com".equals(next.getHost());
        for(int i=0;i<5;i++){
            String host=next.getHost();
            boolean allowed=gitee?host.equals("gitee.com")||host.endsWith(".gitee.com")||host.endsWith(".giteeusercontent.com"):
                host.equals("api.github.com")||host.equals("github.com")||host.endsWith(".githubusercontent.com");
            if(!"https".equals(next.getProtocol())||!allowed||next.getUserInfo()!=null||
                (next.getPort()!=-1&&next.getPort()!=443))throw new IOException();
            HttpsURLConnection c=(HttpsURLConnection)next.openConnection();
            try{
                c.setConnectTimeout(7000);c.setReadTimeout(output instanceof ByteArrayOutputStream?9000:20000);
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
    void autoChanged(boolean enabled){
        if(enabled)check(false);
        else if(!manualCheck){
            generation++;checking=false;pending=null;
            prompt();
        }
    }
    private final Runnable automatic=new Runnable(){
        public void run(){
            if(!visible())return;
            check(false);
            ui.timer.postDelayed(this,3600000L);
        }
    };
    // Let the previous window finish closing before presenting the next automatic notice.
    private final Runnable deliver=this::deliver;
    void prompt(){
        ui.timer.removeCallbacks(deliver);
        if(visible())ui.timer.postDelayed(deliver,350);
    }
    private void deliver(){
        if(!visible()||!ui.hasWindowFocus()||downloading||waiting||ready!=null||
            ui.online!=null&&ui.online.applyingUpdate())return;
        if(pending!=null)showRelease();
        else if(ui.online!=null)ui.online.showPending();
    }
    private void showRelease(){
        Release r=pending;
        pending=null;
        int request=generation;
        new LumaDialog(ui).setTitle("发现"+(r.version.contains("-")?"测试版 ":"正式版 ")+r.version)
            .setMessage("LumaDSD "+current()+" → "+r.version+"\n"+Variant.NAME+"  ·  "+
                String.format(Locale.ROOT,"%.1f MB",r.bytes/1e6)+"\n下载后将验证文件和签名，由系统确认安装。")
            .setNegativeButton("稍后",null).setPositiveButton("立即更新",(d,i)->{if(request==generation)download(r);}).show();
        checked(System.currentTimeMillis());
    }
    private void checked(long time){ui.prefs.edit().putLong("lastCheck",time).apply();}
    void check(boolean manual){
        if(downloading||waiting||ready!=null){if(manual)ui.message("正在下载或安装更新");return;}
        if(checking){if(manual){manualCheck=true;ui.message("正在检查更新");}return;}
        if(pending!=null){if(manual&&visible())showRelease();else prompt();return;}
        if(!manual&&(!ui.prefs.getBoolean("autoCheck",true)||
            !SourceFeed.due(System.currentTimeMillis(),ui.prefs.getLong("lastCheck",0))))return;
        checking=true;manualCheck=manual;
        int request=++generation;
        boolean test=testing();
        if(manual)ui.message("正在检查更新 · "+channel());
        new Thread(()->{
            try{
                Release r=latest(test,GITEE_REPO,reader);
                ui.runOnUiThread(()->{
                    if(request!=generation||ui.isFinishing()||ui.isDestroyed())return;
                    checking=false;
                    if(compare(r.version,current())<=0){
                        checked(System.currentTimeMillis());
                        if(manualCheck&&visible())ui.message(!test&&current().contains("-")?"正式版暂未追上当前测试版，不会降级":channel()+"渠道暂无更新 · "+current());
                        return;
                    }
                    pending=r;
                    if(manualCheck&&visible())showRelease();else prompt();
                });
            }catch(Exception e){ui.runOnUiThread(()->{
                if(request!=generation||ui.isFinishing()||ui.isDestroyed())return;
                checking=false;
                if(!manualCheck)checked(System.currentTimeMillis()-SourceFeed.DAY+3600000L);
                if(manualCheck&&visible())ui.message("无法获取"+channel()+"更新，请检查网络连接");
            });}
        },"release-check").start();
    }
    boolean visible(){return !ui.isFinishing()&&!ui.isDestroyed()&&ui.resumed;}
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
    static void receive(Release r,File part,String url)throws Exception{
        MessageDigest hash=MessageDigest.getInstance("SHA-256");
        try(OutputStream out=new java.security.DigestOutputStream(new FileOutputStream(part),hash)){
            fetch(url,out,r.bytes);
        }
        StringBuilder hex=new StringBuilder("sha256:");
        for(byte b:hash.digest())hex.append(String.format(Locale.ROOT,"%02x",b&255));
        if(part.length()!=r.bytes||!r.digest.equals(hex.toString()))throw new IOException();
    }
    private void download(Release r){
        if(checking||downloading)return;
        downloading=true;ui.message("正在下载更新…");
        new Thread(()->{
            File part=new File(ui.getCacheDir(),"download.apk");
            try{
                try{receive(r,part,r.url);}
                catch(IOException failed){
                    if(r.backup==null)throw failed;
                    ui.runOnUiThread(()->{if(visible())ui.message("GitHub 下载失败，正在从 Gitee 重试");});
                    // Same version, size and GitHub digest. Never reuse partial bytes.
                    receive(r,part,r.backup);
                }
                verify(part,r.version);
                if(!part.renameTo(ApkProvider.file(ui)))throw new IOException();
                ui.runOnUiThread(()->{downloading=false;ready=r.version;if(visible())install();});
            }catch(Exception e){ui.runOnUiThread(()->{
                downloading=false;if(visible())ui.message("下载或校验失败，未安装更新");prompt();
            });}
            finally{part.delete();}
        },"apk-download").start();
    }
    void resume(){
        ui.timer.removeCallbacks(automatic);
        ui.timer.postDelayed(automatic,2600);
        prompt();
        if(waiting){waiting=false;if(!ui.getPackageManager().canRequestPackageInstalls()){ready=null;return;}}
        if(ready!=null)install();
    }
    void pause(){
        ui.timer.removeCallbacks(automatic);
        ui.timer.removeCallbacks(deliver);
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
        }catch(Exception e){ready=null;waiting=false;ui.message("请在系统设置中允许安装应用，或前往 GitHub 下载");prompt();}
    }
}
