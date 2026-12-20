package net.lumadsd.tv;

import android.widget.TextView;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.UUID;
import java.util.concurrent.*;
import jcifs.smb.SmbFile;

/** Per-song choice. The original Song, library and lyric clock stay authoritative. */
final class Karaoke {
    private final Main m;
    private TextView button;
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private Future<?> pending;
    private Engine owner;
    private int token;

    Karaoke(Main m){this.m=m;}
    TextView button(){return button=m.button("伴奏",this::menu);}
    void refresh(){
        Engine job=m.song;
        if(owner!=null&&owner!=job)cancel();
        if(button==null)return;
        String text=owner!=null?"等待中":job==null?"伴奏":job.backing!=null?"AI 伴奏":job.vocalCut?"实时伴奏":"伴奏";
        if(!text.contentEquals(button.getText()))button.setText(text);
    }
    private void cancel(){
        token++;
        if(pending!=null)pending.cancel(true);
        pending=null;owner=null;
    }
    void close(){cancel();worker.shutdownNow();}
    private boolean current(Engine job,Song item){
        return job==m.song&&job.item==item&&!job.cancelled&&!m.isDestroyed();
    }
    void menu(){
        Engine job=m.song;
        if(job==null||job.output.isEmpty()){m.message("请先播放一首歌");return;}
        Song item=job.item;
        int mode=job.backing!=null?2:job.vocalCut?1:0;
        String[] choices={"原唱","本机实时 · 减弱居中人声",owner==job?"取消等待 · NAS 继续生成":"NAS AI · 使用或生成伴奏"};
        new LumaDialog(m).setTitle("切换伴奏 · 仅本曲").setSingleChoiceItems(choices,mode,(d,i)->{
            d.dismiss();
            if(!current(job,item))return;
            boolean waiting=owner==job;
            cancel();refresh();
            if(i==2&&waiting){m.message("已取消等待");return;}
            if(i==mode)return;
            if(job.route>=3||job.route!=m.route){m.message("请使用普通 PCM 输出并重新打开歌曲");return;}
            if(!job.stereoSource){m.message("仅支持立体声音源，保留原始声道");return;}
            if(i!=2){
                if(job.backing!=null)switchFile(job,null,item.path,i==1);
                else {job.vocalCut=i==1;refresh();}
                if(i==1)m.message("实时减弱居中人声，部分乐器也会变弱");
                return;
            }
            if(job.library.local()||job.library.online!=null||item.cue||job.duration<=0||job.duration>900000){
                m.message("NAS AI 支持共享目录内 15 分钟以内的立体声单曲。此曲可用本机实时伴奏");return;
            }
            new LumaDialog(m).setTitle("使用 NAS AI 伴奏？")
                .setMessage("在当前 SMB 共享中查找伴奏。未命中时向已启用的任务目录写入歌曲相对路径，生成后按当前进度切换。原文件保持不变。")
                .setPositiveButton("继续",(dialog,n)->{if(current(job,item))request(job,item);})
                .setNegativeButton("取消",null).show();
        }).setNegativeButton("返回",null).show();
    }
    void switchFile(Engine old,Library backing,String path,boolean cut){
        // A paused seek remains flagged until the first write on resume.
        if(old.route!=m.route||(old.seeking&&!old.paused)){m.message("请等待定位完成或重新打开歌曲");return;}
        long position=old.checkpoint();
        if(old.duration<=position+200){m.message("曲目即将结束");return;}
        Engine next=new Engine(m,old.library,old.item,backing,path);
        next.returning=backing==null;next.vocalCut=cut;
        next.embedded=old.embedded;next.paused=old.paused;
        m.cancelWarm();old.cancelForSwitch();
        m.song=next;next.offset=position;next.begin(null,position);
        m.status.setText("切换中…");m.bar.setSecondaryProgress(0);m.syncPlayer();
        m.player.execute(next);
    }
    private void request(Engine job,Song item){
        cancel();owner=job;refresh();
        int id=token;
        pending=worker.submit(()->{
            String error="无法访问 NAS 伴奏目录，请检查 SMB 权限和服务";
            try{
                Ticket ticket=new Ticket(job.library,item.path);
                if(!ticket.ready()){
                    if(Thread.currentThread().isInterrupted())return;
                    ticket.submit();
                    m.post(job,()->{if(id==token)m.message("已提交 NAS，生成后自动切换。点「等待中」可取消等待");});
                    for(int i=0;i<300;i++){
                        Thread.sleep(3000);
                        if(ticket.ready())break;
                        if(ticket.failed())throw new Problem("NAS 生成失败，请检查原曲、空间和模型");
                    }
                    if(!ticket.ready())throw new Problem("等待超时，请检查 NAS 服务，稍后可重试");
                }
                ticket.validate(job.duration);
                m.post(job,()->{
                    if(id!=token||!current(job,item))return;
                    pending=null;owner=null;refresh();
                    switchFile(job,ticket.share,ticket.output,false);
                });
                return;
            }catch(InterruptedException ignored){return;}
            catch(Problem e){error=e.getMessage();}
            catch(Exception ignored){}
            String message=error;
            m.post(job,()->{
                if(id!=token)return;
                pending=null;owner=null;refresh();m.message(message);
            });
        });
    }
    static final class Problem extends IOException {Problem(String message){super(message);}}
    static String key(String relative,Library.Input source)throws Exception{
        if(source.size<=0)throw new Problem("无法读取原曲长度");
        MessageDigest hash=MessageDigest.getInstance("SHA-256");
        hash.update((relative+"\n"+source.size+"\n").getBytes(StandardCharsets.UTF_8));
        byte[] buf=new byte[(int)Math.min(16384,source.size)];
        for(long at:new long[]{0,source.size-buf.length}){
            for(int i=0;i<buf.length;){
                int n=source.read(buf,at+i,buf.length-i);
                if(n<=0)throw new EOFException();
                hash.update(buf,0,n);i+=n;
            }
        }
        StringBuilder text=new StringBuilder();
        for(byte b:hash.digest())text.append(Integer.toHexString((b&255)+256).substring(1));
        return text.toString();
    }
    static final class Ticket {
        final Library share;
        final String output,inbox,relative,request;
        Ticket(Library lib,String path)throws Exception{
            String full=(lib.address+"/"+path).substring(Library.server(lib.address).length()+1);
            if(full.matches("(?s).*[?#%\\\\:\\p{Cntrl}].*"))throw new Problem("此路径包含不支持的字符");
            for(String part:full.split("/",-1))if(part.isEmpty()||part.equals(".")||part.equals(".."))
                throw new Problem("无效的共享路径");
            int slash=full.indexOf('/');
            share=lib.share(full.substring(0,slash));
            String song=full.substring(slash+1);
            int base=0;
            while(base>=0){
                if(Thread.currentThread().isInterrupted())throw new InterruptedException();
                try(SmbFile marker=share.smb(song.substring(0,base)+".luma-karaoke/v1")){
                    if(marker.exists()&&marker.isFile())break;
                }
                int end=song.indexOf('/',base);
                base=end<0?-1:end+1;
            }
            if(base<0)throw new Problem("此共享还未启用 Luma NAS 伴奏服务");
            relative=song.substring(base);
            String root=song.substring(0,base)+".luma-karaoke/";
            String key;
            try(Library.Input source=lib.new Input(path)){key=key(relative,source);}
            output=root+"audio/"+key+".flac";
            inbox=root+"requests/";
            request=inbox+key+"-"+UUID.randomUUID();
        }
        boolean ready()throws Exception{
            try(SmbFile f=share.smb(output)){return f.exists()&&f.length()>42;}
        }
        boolean failed()throws Exception{
            try(SmbFile f=share.smb(request+".failed")){return f.exists();}
        }
        void submit()throws Exception{
            try(SmbFile temp=share.smb(request+".part");SmbFile target=share.smb(request+".job")){
                temp.createNewFile();
                try(OutputStream out=temp.getOutputStream()){out.write(relative.getBytes(StandardCharsets.UTF_8));}
                temp.renameTo(target);
            }
        }
        void validate(long duration)throws Exception{
            try(Library.Input in=share.new Input(output)){
                byte[] h=new byte[42];
                if(in.read(h,0,h.length)!=h.length||h[0]!='f'||h[1]!='L'||h[2]!='a'||h[3]!='C'||(h[4]&127)!=0)
                    throw new Problem("NAS 缓存格式错误");
                long info=java.nio.ByteBuffer.wrap(h).getLong(18);
                long ms=(info&0xfffffffffL)*1000/44100;
                if((info>>>44)!=44100||((info>>>41)&7)!=1||Math.abs(ms-duration)>1000)
                    throw new Problem("NAS 伴奏与原曲的声道或时长不符");
            }
        }
    }
}
