package net.lumadsd.tv;

import android.media.*;
import java.nio.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import java.io.*;

final class Engine implements Runnable {
    static { System.loadLibrary("ffmpeg");System.loadLibrary("luma"); }
    private native String stream(long size,boolean probe);
    final Main ui;
    final Library library;
    final Song item;
    final String path;
    final int route;
    private Library.Input src;
    private volatile ReadAhead ahead;
    private long nextByte;
    private boolean prime;
    private int initialUnderruns;
    private byte[] picture;
    volatile AudioTrack track;
    volatile boolean cancelled,paused;
    private final AtomicLong request=new AtomicLong(-1);
    private final CountDownLatch gate=new CountDownLatch(1);
    private Engine previous;
    private volatile boolean transferred;
    private boolean boundary,shortFile;
    private volatile long base;
    private volatile long written;
    private int stride;
    int pcmBits;
    private AudioDeviceInfo preferred;
    private boolean mixer;
    private Dop dop;
    volatile long offset,duration;
    volatile int rate;
    String embedded="",input="",output="",transition="";
    private String error;
    private long startPosition;
    private boolean restart;
    Engine(Main m,Library lib,Song s){
        ui=m;library=lib;item=s;path=s.path;route=m.route;
    }
    void begin(Engine prior,long resume){
        previous=prior;
        startPosition=resume;
        if(resume>0||item.from>0)request.set(item.from+resume);
        gate.countDown();
    }
    void cancel(){
        cancelled=true;gate.countDown();
        ReadAhead a=ahead;
        if(a!=null)a.close();
    }
    boolean waitTurn(){
        try{gate.await();}catch(InterruptedException ex){cancelled=true;}
        return !cancelled;
    }
    static boolean probe(Main m,Library lib,Song s){
        Engine job=new Engine(m,lib,s);
        try(Library.Input input=lib.new Input(s.path)){
            job.src=input;
            boolean ok=job.stream(input.size,true)==null&&job.error==null;
            if(ok&&job.picture!=null)m.shelf.thumbs.save(s,false,job.picture);
            return ok;
        }catch(Exception|LinkageError ignored){return false;}
    }
    void tag(int key,byte[] raw){
        String value=new String(raw,java.nio.charset.StandardCharsets.UTF_8).trim();
        if(value.isEmpty())return;
        if(key==4){embedded=value;return;}
        if(key==3)item.genre=value;
        else if(!item.cue){
            if(item.format().equals("MP3"))value=TagText.repair(value,item.path);
            if(key==0)item.title=value;
            if(key==1)item.artist=value;
            if(key==2)item.album=value;
        }
    }
    void seek(long value){
        if(duration>0)request.set(item.from+Math.max(0,Math.min(duration-1,value)));
    }
    long jump(){return cancelled?-2:request.getAndSet(-1);}
    long head(){return track==null?0:Integer.toUnsignedLong(track.getPlaybackHeadPosition());}
    long position(){
        try{return track==null||rate==0?offset:offset+Math.max(0,head()-base)*1000/rate;}
        catch(Exception ignored){return offset;}
    }
    void moved(long ms){
        if(ms<0){
            if(item.from>0){error="无法定位此 CUE 分轨";boundary=true;}
            else ui.post(this,()->ui.message("此曲目暂不支持定位"));
            return;
        }
        if(written!=0||base==0){
            track.pause();track.flush();base=0;written=0;
            if(dop!=null)dop=new Dop(dop.channels);
            if(!paused)track.play();
        }
        offset=ms-item.from;
        ui.post(this,ui::syncPlayer);
    }
    int read(byte[] b,long at,int n){
        if(cancelled)return -1;
        try{
            ReadAhead a=ahead;
            int count=a==null?src.read(b,at,n):a.read(b,at,n);
            if(count>0)nextByte=at+count;
            if(at==0&&count>=20){
                ByteBuffer header=ByteBuffer.wrap(b);
                if(header.getInt(0)==0x46524d38)shortFile=header.getLong(4)>src.size-12;
                if(header.getInt(0)==0x44534420)shortFile=Long.reverseBytes(header.getLong(12))>src.size;
            }
            return Math.max(0,count);
        }catch(ReadAhead.Permanent e){
            restart=true;error=e.getMessage();return -1;
        }catch(Exception e){
            error=library.local()?"本地读取失败，请检查文件或目录授权":
                ahead==null?"无法读取 SMB 音轨，请检查连接":"SMB 读取中断，自动重连未成功";
            return -1;
        }
    }
    static String channels(int n){return n==6?"5.1":n==8?"7.1":n==2?"2.0":n==1?"单声道":n+" 声道";}
    static String khz(int hz){return (hz%1000==0?""+hz/1000:Float.toString(hz/1000f))+" kHz";}
    static int mask(int ch){
        switch(ch){
            case 1:return AudioFormat.CHANNEL_OUT_MONO;
            case 2:return AudioFormat.CHANNEL_OUT_STEREO;
            case 3:return AudioFormat.CHANNEL_OUT_STEREO|AudioFormat.CHANNEL_OUT_FRONT_CENTER;
            case 4:return AudioFormat.CHANNEL_OUT_QUAD;
            case 5:return AudioFormat.CHANNEL_OUT_QUAD|AudioFormat.CHANNEL_OUT_FRONT_CENTER;
            case 6:return AudioFormat.CHANNEL_OUT_5POINT1;
            case 8:return AudioFormat.CHANNEL_OUT_7POINT1_SURROUND;
            default:return 0;
        }
    }
    int output(String codec,int ch,int hz,int bits,long ms,byte[] image){
        if(!waitTurn())return 0;
        duration=Math.max(0,(item.to>0?item.to:ms)-item.from);
        if(ms>0&&item.from>=ms){error="分轨时间超出文件";return 0;}
        if(duration>0&&request.get()>=duration+item.from)request.set(item.from);
        boolean dsd=codec.startsWith("dsd")||codec.equals("dst");
        if(!library.local()){
            // Use full-file duration for CUE sheets. Probing and local files never start a producer.
            prime=previous==null;
            Runtime heap=Runtime.getRuntime();
            long budget=ReadAhead.budget(heap.maxMemory(),heap.totalMemory()-heap.freeMemory(),ui.lowRam);
            ahead=new ReadAhead(src,src.size,ms,dsd,ui.prefs.getInt("prefetch",1),
                    budget,request.get()>=0?-1:nextByte);
            if(cancelled){ahead.close();return 0;}
        }
        String format=dsd?("DSD"+Math.round(hz*8/44100.0)+(codec.equals("dst")?" · DST":"")):
                codec.toUpperCase(Locale.ROOT).replaceFirst("PCM_.*","PCM")+"  "+khz(hz)+(bits>0?" / "+bits+" bit":"");
        input=format+"  ·  "+channels(ch)+(shortFile?"  ·  文件不完整":"");
        int mask=mask(ch);
        if(mask==0){error="不支持的声道布局 · "+ch;return 0;}
        boolean raw=route==4&&codec.startsWith("dsd");
        if(route==4&&!raw){error="DoP 需要未压缩 DSD，请切回 PCM";return 0;}
        int desired=hz;
        while(desired>192000)desired/=2;
        if(raw)desired=hz/2;
        preferred=Route.find(ui.audio,route);
        boolean strict=route>=3;
        if(strict&&preferred==null){error="USB DAC 不可用，请检查连接";return 0;}
        if(ch==6&&preferred!=null){
            int sides=AudioFormat.CHANNEL_OUT_STEREO|AudioFormat.CHANNEL_OUT_FRONT_CENTER|AudioFormat.CHANNEL_OUT_LOW_FREQUENCY|
                AudioFormat.CHANNEL_OUT_SIDE_LEFT|AudioFormat.CHANNEL_OUT_SIDE_RIGHT;
            for(int m:preferred.getChannelMasks())if(m==sides||m==mask){mask=m;break;}
        }
        Set<Integer> rates=new LinkedHashSet<>();rates.add(desired);
        if(!strict){
            if(preferred!=null)for(int sr:preferred.getSampleRates())if(sr>0&&sr<=192000&&sr<=desired&&desired%sr==0)rates.add(sr);
            rates.add(48000);rates.add(44100);rates.add(desired/2);
        }
        for(int sr:rates){
            if(sr<32000&&sr!=desired)continue;
            int[] choices={AudioFormat.ENCODING_PCM_FLOAT,AudioFormat.ENCODING_PCM_16BIT};
            if(android.os.Build.VERSION.SDK_INT>=31&&preferred!=null){
                choices=new int[]{AudioFormat.ENCODING_PCM_32BIT,AudioFormat.ENCODING_PCM_24BIT_PACKED,
                    AudioFormat.ENCODING_PCM_FLOAT,AudioFormat.ENCODING_PCM_16BIT};
            }
            if(raw)choices=new int[]{AudioFormat.ENCODING_PCM_24BIT_PACKED};
            for(int encoding:choices){
                boolean fp=encoding==AudioFormat.ENCODING_PCM_FLOAT;
                pcmBits=fp?0:encoding==AudioFormat.ENCODING_PCM_24BIT_PACKED?24:
                    encoding==AudioFormat.ENCODING_PCM_32BIT?32:16;
                if(strict&&!raw&&pcmBits==16&&(dsd||bits>16))continue;
                try{
                    int min=AudioTrack.getMinBufferSize(sr,mask,encoding);
                    if(min<=0)continue;
                    stride=ch*(fp?4:pcmBits/8);
                    AudioFormat f=new AudioFormat.Builder().setChannelMask(mask).setSampleRate(sr).setEncoding(encoding).build();
                    if(previous!=null&&previous.route==route&&previous.track!=null&&previous.track.getFormat().equals(f)&&!strict){
                        base=previous.base+previous.written/previous.stride;
                        track=previous.track;previous.track=null;
                        mixer=previous.mixer;preferred=previous.preferred;previous=null;
                        transition="复用输出 · 连续播放";
                    }else{
                        releasePrior(true);
                        if(cancelled)return 0;
                        mixer=Route.request(ui.audio,preferred,f,strict);
                        if(strict&&!mixer)continue;
                        track=new AudioTrack.Builder().setAudioAttributes(Main.ATTR).setAudioFormat(f)
                            .setBufferSizeInBytes(Math.max(min*2,sr*stride/2)).setTransferMode(AudioTrack.MODE_STREAM).build();
                        if(track.getState()!=AudioTrack.STATE_INITIALIZED)throw new IllegalStateException();
                        if(preferred!=null&&!track.setPreferredDevice(preferred)&&strict)throw new IllegalStateException();
                        track.play();
                        if(strict){
                            for(int n=0;n<20&&!secureRoute()&&!cancelled;n++)Thread.sleep(10);
                            if(!secureRoute())throw new IllegalStateException();
                        }
                        transition="新建输出";
                    }
                    if(raw)dop=new Dop(ch);
                    rate=track.getSampleRate();
                    initialUnderruns=track.getUnderrunCount();
                    output=(raw?"DoP  ":"PCM  ")+khz(rate)+(fp?" / Float":" / "+pcmBits+" bit")+"  ·  "+channels(ch);
                    ui.post(this,()->ui.playing(input,output,image));
                    return raw?Integer.MAX_VALUE:pcmBits==16?-rate:rate;
                }catch(Exception ex){release();}
            }
        }
        error=strict?"没有匹配的 USB 位完美通路，已停止":"系统无法创建 "+channels(ch)+" PCM 输出";return 0;
    }
    boolean secureRoute(){
        AudioDeviceInfo d=track.getRoutedDevice();
        return d!=null&&preferred!=null&&d.getId()==preferred.getId()&&Route.confirmed(ui.audio,d,track.getFormat());
    }
    void trim(){
        ReadAhead a=ahead;
        if(a!=null)a.trim();
    }
    boolean reconnecting(){
        ReadAhead a=ahead;
        return a!=null&&a.reconnecting();
    }
    long checkpoint(){
        if(restart)return 0;
        return written==0&&offset==0?startPosition:position();
    }
    long bufferedMs(){
        ReadAhead a=ahead;
        return a==null?0:a.bufferedMs();
    }
    String details(){
        AudioTrack t=track;
        ReadAhead a=ahead;
        String routeName="等待路由";
        try{if(t!=null)routeName=Route.device(t.getRoutedDevice());}catch(RuntimeException ignored){}
        String stats=a==null?"":"\n"+a.stats();
        try{if(t!=null)stats+="\n本曲输出欠载    "+Math.max(0,t.getUnderrunCount()-initialUnderruns)+" 次";}catch(RuntimeException ignored){}
        return "音源    "+input+"\n解码    "+(dop==null?"FFmpeg → PCM":"DSD 原始数据 → DoP")+
            "\n应用输出    "+output+"\n设备    "+routeName+"\n"+transition+stats+
            (mixer?"\nUSB 混音器偏好已应用":"")+(route>=3?"\n位完美通路检查已开启":"");
    }
    private boolean ready()throws InterruptedException{
        if(paused&&!cancelled){
            track.pause();
            while(paused&&!cancelled&&request.get()<0)Thread.sleep(35);
            if(!paused&&!cancelled)track.play();
        }
        return !cancelled;
    }
    int dsd(ByteBuffer bytes,int skip,boolean planar,boolean lsb){
        return write(dop.pack(bytes,skip,planar,lsb));
    }
    int write(ByteBuffer data){
        try{
            if(boundary)return 0;
            if(prime&&ahead!=null&&request.get()<0){
                prime=false;
                ahead.prime(1200);
            }
            if(item.to>0){
                long left=Math.round((duration-offset)*rate/1000.0)*stride-written;
                if(left<=0){boundary=true;return 0;}
                if(left<data.remaining())data.limit(data.position()+(int)left);
            }
            while(data.hasRemaining()&&ready()){
                if(request.get()>=0)return 1;
                if(route>=3&&!secureRoute()){error="USB 通路已改变，已停止";return 0;}
                int n=track.write(data,data.remaining(),AudioTrack.WRITE_BLOCKING);
                if(n<0){error="音频输出中断 "+n;return 0;}
                if(n==0)Thread.sleep(5);
                written+=n;
            }
            return cancelled?0:1;
        }catch(Exception e){error="音频输出失败";return 0;}
    }
    private void drain(){
        try{
            int waits=0;
            while(track!=null&&ready()&&head()<base+written/stride&&waits++<250)Thread.sleep(10);
        }catch(Exception ignored){}
    }
    private void releasePrior(boolean drain){
        if(previous==null)return;
        if(drain&&!cancelled)previous.drain();
        previous.release();previous=null;
    }
    private void release(){
        AudioTrack t=track;track=null;
        if(t!=null){
            try{t.pause();t.flush();}catch(RuntimeException ignored){}
            t.release();
        }
        if(mixer){Route.clear(ui.audio,preferred);mixer=false;}
    }
    void handoff(Engine next){
        transferred=true;next.begin(this,0);
    }
    public void run(){
        if(cancelled){releasePrior(false);return;}
        try{
            src=library.new Input(path,true);
            String result=stream(src.size,false);
            if(error==null&&!boundary){
                if(shortFile)error="文件可能已截断，请核对原文件";
                else if(result!=null)error="解码失败，请检查文件完整性与格式";
            }
            if(error==null&&written==0)error="没有可解码的音频";
        }catch(jcifs.smb.SmbAuthException e){error="共享访问被拒绝，请检查权限";}
        catch(Exception|LinkageError e){
            error=library.local()?"无法打开音轨，请检查文件与目录授权":"打开 SMB 音轨失败，请检查共享和连接";
        }
        finally{
            // The producer closes the handle after any in-flight read. Never block the UI on SMB.
            if(ahead!=null)ahead.close();
            else if(src!=null)try{src.close();}catch(Exception ignored){}
        }
        if(!waitTurn()){releasePrior(false);release();return;}
        long retryAt=error==null?0:checkpoint();
        String report=error==null?null:(library.local()?"本地":"SMB")+"  ·  "+error+
                "\n断点    "+ui.time(retryAt)+(ahead==null?"":"\n"+ahead.stats());
        try{
            if(error==null){
                CountDownLatch done=new CountDownLatch(1);
                ui.runOnUiThread(()->{
                    try{if(!cancelled&&ui.song==this&&!ui.isDestroyed())ui.advance(this);}
                    finally{done.countDown();}
                });
                while(!cancelled&&!done.await(100,TimeUnit.MILLISECONDS)){}
                if(!transferred)drain();
            }
        }catch(InterruptedException ex){cancelled=true;}
        finally{
            releasePrior(true);
            if(!transferred)release();
        }
        if(!cancelled&&!transferred)ui.post(this,()->ui.finished(error,retryAt,report));
    }
}
