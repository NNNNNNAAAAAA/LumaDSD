package net.lumadsd.tv;

import android.media.*;
import android.os.SystemClock;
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
    volatile Song item;
    final String path;
    final Library backing;
    volatile boolean vocalCut,stereoSource;
    boolean returning;
    final int route;
    private volatile Library.Input src;
    private volatile ReadAhead ahead;
    private long nextByte;
    private boolean prime,held,highRate;
    private int prefill,emptyWrites;
    private long pausedAt;
    volatile boolean seeking,buffering=true;
    private long stalledSince,stallNanos;
    private int stalls;
    private volatile long stalledAt=-1;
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
    private volatile long drainUntil;
    private int stride;
    int pcmBits,pcmChannels;
    boolean stereo51;
    volatile long lanePeaks;
    private String levels(){
        long values=lanePeaks;
        if(values==0)return "";
        String[] channels={"左","右","中置","低频","左环绕","右环绕"};
        StringBuilder text=new StringBuilder("\n应用送出峰值 · 最近 0.5 秒");
        for(int i=0;i<(values>>>48);i++)
            text.append(i%3==0?"\n":"    ").append(channels[i]).append(' ').append((values>>>(8*i))&255).append('%');
        return text.toString();
    }
    int surroundControls(){
        int mix=ui.hdmiSlot.surround;
        return stereo51&&(mix&Route.ENHANCE)!=0?mix:0;
    }
    String outputLabel(){
        return surroundControls()!=0?"PCM  48 kHz / 16 bit  ·  5.1 环绕增强":output;
    }
    private int lockedDevice;
    private long outputToken;
    private volatile boolean switching;
    private String mapping="";
    private AudioDeviceInfo preferred;
    private boolean mixer;
    private Dop dop;
    boolean rawOutput(){return dop!=null;}
    interface PcmObserver {
        void accept(Song current,ByteBuffer data,int bytes,long ms,int rate,int stride,int bits);
    }
    volatile PcmObserver observer;
    volatile long offset,duration;
    volatile int rate;
    String embedded="",input="",output="",transition="";
    private String error;
    WebAudio.NoLossless standardRetry;
    private long startPosition;
    private long fileMs;
    private boolean restart;
    Engine(Main m,Library lib,Song s){
        this(m,lib,s,null,s.path);
    }
    Engine(Main m,Library lib,Song s,Library backing,String path){
        ui=m;library=lib;item=s;this.path=path;this.backing=backing;route=m.route;
        if(item.mp3())item.original(m.prefs.getBoolean(item.tagKey(),false));
    }
    void begin(Engine prior,long resume){
        previous=prior;
        startPosition=resume;
        if(resume>0||item.from>0)request.set(item.from+resume);
        gate.countDown();
    }
    private final WebAudio.Session network=new WebAudio.Session();
    void cancelForSwitch(){
        switching=true;
        cancel();
    }
    void cancel(){
        cancelled=true;gate.countDown();
        network.cancel();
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
        if(backing!=null||pick!=null)return;
        String value=new String(raw,java.nio.charset.StandardCharsets.UTF_8).trim();
        if(value.isEmpty())return;
        if(key==4){embedded=value;return;}
        if(key==3&&(!item.cue||item.genre.isEmpty()))item.genre=value;
        else if(!item.cue&&key>=0&&key<=2)item.setTag(key,value);
    }
    void audioInfo(int channels,int hz,int bits){
        if(backing!=null||pick!=null)return;
        if(channels>0)item.channels=channels;
        if(hz>0)item.sampleRate=hz;
        if(bits>0)item.bitDepth=bits;
    }
    private volatile boolean userSeek;
    void seek(long value){
        if(duration>0){
            userSeek=true;
            request.set(media().from+Math.max(0,Math.min(duration-1,value)));
        }
    }
    boolean listenSignal(boolean completed){
        if(userSeek||startPosition>0||cancelled||shortFile||error!=null||duration<30000||rate<=0||stride<=0)return false;
        if(completed)return written/stride*1000L/rate>=duration*4/5;
        if(paused||buffering||seeking||stalledAt>=0||track==null)return false;
        long at=position();
        return at>=3000&&at<=Math.min(30000,duration/4);
    }
    long jump(){
        if(cancelled)return -2;
        long ms=request.getAndSet(-1);
        if(ms<0)return ms;
        // A demuxer without a seek table can spend seconds locating the packet.
        // Stop the old clock before that work, preserving the tail of a prior track.
        endStall();
        seeking=true;
        if(written!=0||base==0)hold();
        return media().seekTicks(ms);
    }
    long head(){
        // AudioTrack.stop() resets the public playback head while queued frames
        // finish playing. Keep the final fraction of a second monotonic for the UI.
        long end=drainUntil;
        if(end!=0)return base+written/stride-Math.max(0,end-System.nanoTime())*rate/1_000_000_000L;
        AudioTrack t=track;
        return t==null?0:Integer.toUnsignedLong(t.getPlaybackHeadPosition());
    }
    long position(){
        long frozen=stalledAt;
        if(frozen>=0)return frozen;
        try{return track==null||rate==0?offset:offset+Math.max(0,head()-base)*1000/rate;}
        catch(Exception ignored){return offset;}
    }
    void moved(long ticks){
        if(ticks<0){
            seeking=false;
            if(media().from>0){error="无法定位此 CUE 分轨";boundary=true;}
            else ui.post(this,()->ui.message("此曲目暂不支持定位"));
            return;
        }
        if(written!=0||base==0){
            // A fast seek can flush while the mixer is still processing pause().
            // Leave a mix cycle when needed. The seek itself usually covers it.
            if(route<3&&pausedAt!=0){
                long remaining=pausedAt+25-SystemClock.elapsedRealtime();
                if(remaining>0)SystemClock.sleep(remaining);
                pausedAt=0;
            }
            track.flush();base=0;written=0;
            if(dop!=null)dop=new Dop(dop.channels);
            prepareOutput();
            prime=ahead!=null;
        }
        offset=(ticks+1)/3-media().from;
        ui.post(this,ui::syncPlayer);
    }
    int read(byte[] b,long at,int n){
        if(cancelled)return -1;
        try{
            ReadAhead a=ahead;
            int count;
            if(a==null)count=src.read(b,at,n);
            else{
                long wait=0;
                if(!seeking&&!buffering&&written>0&&a.available()==0){
                    long lead=(base+written/stride-head())*1000/rate;
                    wait=Math.max(1,Math.min(450,lead-80));
                }
                count=a.read(b,at,n,wait);
                if(count==ReadAhead.PENDING){
                    hold();prepareOutput();beginStall();buffering=prime=true;
                    if(inputLibrary().online!=null)a.stalled(stalls);
                    ui.post(this,ui::syncPlayer);
                    count=a.read(b,at,n);
                }
            }
            if(count>0)nextByte=at+count;
        if(at==0&&count>=20&&src.size>0){
                ByteBuffer header=ByteBuffer.wrap(b);
                if(header.getInt(0)==0x46524d38)shortFile=header.getLong(4)>src.size-12;
                if(header.getInt(0)==0x44534420)shortFile=Long.reverseBytes(header.getLong(12))>src.size;
            }
            return Math.max(0,count);
        }catch(ReadAhead.Permanent e){
            restart=e.reset;error=e.getMessage();return -1;
        }catch(Exception e){
            error=inputLibrary().online!=null?WebAudio.failure(e,true):inputLibrary().local()?"本地读取失败，请检查文件或目录授权":
                SmbIssue.of(e).message(false,ahead!=null&&ahead.retryCount()>0);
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
        if(pick!=null){
            Song copy=pick.track;
            long end=copy.to>0?copy.to:ms;
            if(error!=null||shortFile||ms<=0||end>ms+100||!Recording.time(pick.expected,end-copy.from)||
                    !Recording.lossless(codec)||mask(ch)==0||route==4&&!codec.startsWith("dsd"))return 0;
            accepted=true;
            origin=pick.library.local()?"本机":"SMB";
            sourceNote="曲库同名、同歌手、同专辑且时长相符，优先使用无损文件";
            if(copy.from>0)request.set(copy.from+startPosition);
        }
        if(!waitTurn())return 0;
        audioInfo(ch,hz,bits);
        stereoSource=ch==2;
        if(backing!=null&&(!stereoSource||route>=3||!"flac".equals(codec)||hz!=44100)){
            error="AI 伴奏格式不匹配，请重新生成";return 0;
        }
        fileMs=ms;
        duration=Math.max(0,(media().to>0?media().to:ms)-media().from);
        if(ms>0&&media().from>=ms){error="分轨时间超出文件";return 0;}
        if(duration>0&&request.get()>=duration+media().from)request.set(media().from);
        boolean dsd=codec.startsWith("dsd")||codec.equals("dst");
        if(src.size<0)duration=0;
        if(!inputLibrary().local()&&src.size>0){
            // Use full-file duration for CUE sheets. Probing and local files never start a producer.
            prime=previous==null;
            Runtime heap=Runtime.getRuntime();
            long budget=ReadAhead.budget(heap.maxMemory(),heap.totalMemory()-heap.freeMemory(),ui.lowRam);
            ahead=new ReadAhead(src,src.size,ms,dsd,Route.prefetch(ui),
                    budget,request.get()>=0?-1:nextByte);
            highRate=ahead.bytesPerSecond>=ReadAhead.MIB||
                (inputLibrary().online!=null&&(hz>=96000||ahead.bytesPerSecond>=384*1024));
            if(cancelled){ahead.close();return 0;}
        }
        String format=dsd?("DSD"+Math.round(hz*8/44100.0)+(codec.equals("dst")?" · DST":"")):
                codec.toUpperCase(Locale.ROOT).replaceFirst("PCM_.*","PCM")+"  "+khz(hz)+(bits>0?" / "+bits+" bit":"");
        input=format+"  ·  "+channels(ch)+(shortFile?"  ·  文件不完整":"");
        int mask=mask(ch);
        if(mask==0){error="不支持的声道布局 · "+ch;return 0;}
        boolean raw=route==4&&codec.startsWith("dsd");
        if(route==4&&!raw){error="DoP 需要未压缩 DSD，请切回 PCM";return 0;}
        // Check after waitTurn(), including when this file was opened ahead of time.
        int mode=Route.fixedPcm(ui,route)?Route.pcmMode(ui):Route.AUTO;
        preferred=Route.find(ui.audio,route);
        AudioDeviceInfo hdmi=ch>2||mode==Route.FIXED_51?Route.surround(ui.audio,route,preferred):null;
        if(mode==Route.FIXED_51){
            if(Route.supports51(hdmi)){
                preferred=hdmi;
                lockedDevice=hdmi.getId();
                stereo51=ch==2;
                mapping=ch==2?"立体声 · 仅前置左右":ch==1?"单声道 · 仅中置":
                    ch==6?"保留原始 5.1 声道":channels(ch)+" → 5.1";
                ch=6;
            }else{
                mode=Route.AUTO;
                mapping="当前输出未确认支持 HDMI 5.1，已跟随音源";
            }
        }else if(mode==Route.FIXED_STEREO){
            if(ch!=2)mapping=channels(ch)+" → 立体声";
            ch=2;
        }
        if(cancelled)return 0;
        outputToken=ui.hdmiSlot.claim(lockedDevice);
        boolean fixed=mode!=Route.AUTO;
        int desired=fixed?48000:hz;
        while(desired>192000)desired/=2;
        if(raw)desired=hz/2;
        boolean strict=route>=3;
        if(strict&&preferred==null){error="USB DAC 不可用，请检查连接";return 0;}
        AudioDeviceInfo sink=hdmi!=null?hdmi:preferred;
        pcmChannels=ch;
        mask=mask(ch);
        if(ch==6&&sink!=null){
            for(int m:sink.getChannelMasks())if(m==Route.SIDE_51||m==mask){mask=m;break;}
        }
        Set<Integer> rates=new LinkedHashSet<>();rates.add(desired);
        if(!strict&&!fixed){
            if(sink!=null){
                TreeSet<Integer> divisors=new TreeSet<>(Collections.reverseOrder());
                for(int sr:sink.getSampleRates())if(sr>=32000&&sr<=desired&&desired%sr==0)divisors.add(sr);
                rates.addAll(divisors);
            }
            rates.add(48000);rates.add(44100);
            if(desired/2>=32000)rates.add(desired/2);
        }
        int[] choices={AudioFormat.ENCODING_PCM_FLOAT,AudioFormat.ENCODING_PCM_16BIT};
        if(android.os.Build.VERSION.SDK_INT>=31&&sink!=null){
            choices=new int[]{AudioFormat.ENCODING_PCM_32BIT,AudioFormat.ENCODING_PCM_24BIT_PACKED,
                AudioFormat.ENCODING_PCM_FLOAT,AudioFormat.ENCODING_PCM_16BIT};
        }
        if(fixed)choices=new int[]{AudioFormat.ENCODING_PCM_16BIT};
        if(raw)choices=new int[]{AudioFormat.ENCODING_PCM_24BIT_PACKED};
        for(AudioFormat f:Route.formats(hdmi,mask,rates,choices)){
            if(lockedDevice!=0&&android.os.Build.VERSION.SDK_INT>=31&&!Route.listed(hdmi,f))continue;
            int sr=f.getSampleRate(),encoding=f.getEncoding();
            mask=f.getChannelMask();
            boolean fp=encoding==AudioFormat.ENCODING_PCM_FLOAT;
            pcmBits=fp?0:encoding==AudioFormat.ENCODING_PCM_24BIT_PACKED?24:
                encoding==AudioFormat.ENCODING_PCM_32BIT?32:16;
            if(strict&&!raw&&pcmBits==16&&(dsd||bits>16))continue;
            try{
                int min=AudioTrack.getMinBufferSize(sr,mask,encoding);
                if(min<=0)continue;
                stride=ch*(fp?4:pcmBits/8);
                if(previous!=null&&previous.route==route&&previous.lockedDevice==lockedDevice&&
                        previous.track!=null&&previous.track.getFormat().equals(f)&&!strict){
                    base=previous.base+previous.written/previous.stride;
                    track=previous.track;previous.track=null;
                    mixer=previous.mixer;preferred=previous.preferred;previous=null;
                    transition="复用输出 · 连续播放";
                }else if(lockedDevice!=0&&(track=ui.hdmiSlot.take(outputToken,f))!=null){
                    releasePrior(true);
                    held=true;
                    transition="复用 HDMI 输出 · 固定 5.1";
                }else{
                    releasePrior(true);
                    if(cancelled)return 0;
                    mixer=Route.request(ui.audio,preferred,f,strict);
                    if(strict&&!mixer)continue;
                    track=new AudioTrack.Builder().setAudioAttributes(Main.ATTR).setAudioFormat(f)
                        .setBufferSizeInBytes(Math.max(min*2,sr*stride/2)).setTransferMode(AudioTrack.MODE_STREAM).build();
                    if(track.getState()!=AudioTrack.STATE_INITIALIZED)throw new IllegalStateException();
                    if(preferred!=null&&!track.setPreferredDevice(preferred)&&(strict||lockedDevice!=0))throw new IllegalStateException();
                    if(strict){
                        track.play();
                        for(int n=0;n<20&&!secureRoute()&&!cancelled;n++)Thread.sleep(10);
                        if(!secureRoute())throw new IllegalStateException();
                    }else held=true;
                    transition="新建输出";
                }
                if(raw)dop=new Dop(ch);
                rate=track.getSampleRate();
                if(held)prepareOutput();
                initialUnderruns=track.getUnderrunCount();
                output=(raw?"DoP  ":"PCM  ")+khz(rate)+(fp?" / Float":" / "+pcmBits+" bit")+"  ·  "+(ch==6?Route.layout(mask):channels(ch));
                ui.post(this,()->ui.playing(input,outputLabel(),image));
                return raw?Integer.MAX_VALUE:pcmBits==16?-rate:rate;
            }catch(Exception ex){release();}
        }
        error=lockedDevice!=0?"无法建立 HDMI 5.1，请检查功放或切换电视 PCM 输出":
            strict?"没有匹配的 USB 位完美通路，已停止":fixed?"无法创建 48 kHz PCM，请关闭固定输出":
            "系统无法创建 "+channels(ch)+" PCM 输出";return 0;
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
        long pending=request.get();
        if(paused&&pending>=media().from)return pending-media().from;
        return written==0&&offset==0?startPosition:position();
    }
    long bufferedMs(){
        ReadAhead a=ahead;
        return a==null?0:a.bufferedMs();
    }
    private synchronized void beginStall(){
        stalledAt=position();
        stalls++;stalledSince=System.nanoTime();
    }
    private synchronized void endStall(){
        if(stalledSince==0)return;
        stallNanos+=System.nanoTime()-stalledSince;
        stalledSince=0;stalledAt=-1;
    }
    private synchronized String stalls(){
        long ns=stallNanos+(stalledSince==0?0:System.nanoTime()-stalledSince);
        return "\n播放中重新缓冲    "+stalls+" 次 · "+TimeUnit.NANOSECONDS.toMillis(ns)+" ms";
    }
    String details(){
        AudioTrack t=track;
        ReadAhead a=ahead;
        String routeName="等待路由";
        try{
            if(t!=null){
                AudioDeviceInfo d=t.getRoutedDevice();
                routeName=Route.device(d);
                if(d!=null&&Route.hdmi(d)&&t.getChannelCount()>2&&android.os.Build.VERSION.SDK_INT>=31){
                    routeName+=Route.listed(d,t.getFormat())?"\nHDMI 已列出此多声道 PCM 组合":
                        "\nHDMI 未列出此组合，系统可能合并声道";
                }
            }
        }catch(RuntimeException ignored){}
        String stats=a==null?"":"\n"+(inputLibrary().online!=null?a.onlineStats():a.stats())+stalls();
        try{if(t!=null)stats+="\n本曲输出欠载    "+Math.max(0,t.getUnderrunCount()-initialUnderruns)+" 次";}catch(RuntimeException ignored){}
        int mix=surroundControls();
        String lanes=mix==0?mapping:"立体声 → 环绕增强 · LFE 静音\n"+Route.levels(mix);
        String actual=origin.isEmpty()?"":origin+" · ";
        Library.Input current=src;
        if(current!=null&&current.web!=null&&current.web.renewed)stats+="\n地址已刷新 · 续播文件校验通过";
        return "音源    "+actual+input+(sourceNote.isEmpty()?"":"\n选源    "+sourceNote)+(backing!=null?" · NAS AI 伴奏":vocalCut?" · 本机减弱人声":"")+"\n解码    "+(dop==null?"FFmpeg → PCM":"DSD 原始数据 → DoP")+
            "\n应用输出    "+output+"\n设备    "+routeName+"\n"+transition+
            (lanes.isEmpty()?"":"\n"+lanes)+levels()+stats+
            (mixer?"\nUSB 混音器偏好已应用":"")+(route>=3?"\n位完美通路检查已开启":"");
    }
    private void hold(){
        if(!held){track.pause();pausedAt=SystemClock.elapsedRealtime();held=true;}
    }
    // Prime the sink itself as well as the network reader. A just-flushed track
    // can start draining before the first full packet is written on some devices.
    private void prepareOutput(){
        emptyWrites=0;
        // After a flush, fill the stream buffer before restarting the mixer.
        // A new track only needs a small initial block before its first play().
        if(route<3){
            int capacity=track.getBufferSizeInFrames();
            prefill=(seeking?capacity:Math.min(rate/10,capacity/2))*stride;
        }
    }
    private void resumeOutput(){
        if(held&&prefill==0&&!paused&&!cancelled&&request.get()<0){track.play();held=false;}
    }
    private boolean ready()throws InterruptedException{
        if(paused&&!cancelled){
            hold();
            while(paused&&!cancelled&&request.get()<0)Thread.sleep(35);
        }
        resumeOutput();
        return !cancelled;
    }
    int dsd(ByteBuffer bytes,int skip,boolean planar,boolean lsb){
        return write(dop.pack(bytes,skip,planar,lsb));
    }
    // Called on the UI thread after confirming that the queue still follows this file.
    boolean continueCue(Song next){
        if(cancelled||paused||request.get()>=0||!item.followedBy(next)||
            (fileMs>0&&next.from>=fileMs))return false;
        base+=written/stride;
        written=offset=startPosition=0;
        userSeek=false;
        duration=Math.max(0,(next.to>0?next.to:fileMs)-next.from);
        vocalCut=false;
        next.copyAudio(item);
        item=next;
        transition="同文件连续分轨";
        try{initialUnderruns=track.getUnderrunCount();}catch(RuntimeException ignored){}
        return true;
    }
    private boolean crossBoundary()throws InterruptedException{
        Song old=item;
        CountDownLatch processed=new CountDownLatch(1);
        ui.runOnUiThread(()->{
            try{if(!cancelled&&ui.song==this&&!ui.isDestroyed())ui.advanceCue(this);}
            finally{processed.countDown();}
        });
        while(!cancelled&&!processed.await(100,TimeUnit.MILLISECONDS)){}
        return item!=old;
    }
    int write(ByteBuffer data){
        try{
            if(boundary)return 0;
            if(prime&&ahead!=null&&request.get()<0){
                prime=false;
                if(inputLibrary().online!=null)ahead.primeOnline(stalledSince==0?0:stalls,highRate,()->request.get()>=0||cancelled);
                else ahead.prime(highRate?2500:1200,()->request.get()>=0);
                endStall();
            }
            while(data.hasRemaining()&&ready()){
                if(request.get()>=0)return 1;
                if(route>=3&&!secureRoute()){error="USB 通路已改变，已停止";return 0;}
                int limit=data.limit();
                if(media().to>0){
                    long left=media().frameLimit(offset,rate)*stride-written;
                    if(left<=0){
                        // Preserve the tail of this PCM/DoP buffer at adjacent CUE boundaries.
                        if((pick==null&&crossBoundary())||paused||request.get()>=0)continue;
                        boundary=true;return 0;
                    }
                    if(left<data.remaining())data.limit(data.position()+(int)left);
                }
                int mode=prefill>0?AudioTrack.WRITE_NON_BLOCKING:AudioTrack.WRITE_BLOCKING;
                int n=track.write(data,data.remaining(),mode);
                data.limit(limit);
                if(n<0){error="音频输出中断 "+n;return 0;}
                if(prefill>0){
                    // A flush need not make all of the old buffer writable at once.
                    // Retry short-lived backpressure before playing a tiny fragment.
                    // Bound this wait for devices that free space only after play().
                    prefill=Math.max(0,prefill-n);
                    if(n==0&&++emptyWrites>=12)prefill=0;
                    resumeOutput();
                }
                if(n==0)Thread.sleep(5);
                PcmObserver tap=observer;
                if(tap!=null&&n>0&&dop==null&&!vocalCut&&backing==null){
                    try{tap.accept(item,data,n,offset+written/stride*1000L/rate,rate,stride,pcmBits);}
                    catch(RuntimeException ignored){observer=null;}
                }
                written+=n;
                if(n>0&&!held&&(buffering||seeking)){
                    buffering=seeking=false;
                    ui.post(this,ui::syncPlayer);
                }
            }
            return cancelled?0:1;
        }catch(Exception e){error="音频输出失败";return 0;}
    }
    private void drain(){
        try{
            if(track==null||rate<=0||stride<=0)return;
            long last=base+written/stride;
            int capacity=track.getBufferSizeInFrames();
            // Remain pausable until the final 200 ms. For MODE_STREAM, stop signals
            // the mixer to play the queued tail without asking for more data at EOF.
            int waits=0;
            while(ready()&&!held){
                long played=head(),left=Math.max(0,last-played);
                // A short clip can end below the streaming start threshold. The
                // mixer then needs the end signal before the head can advance.
                boolean shortClip=played==0&&last<capacity;
                if(!shortClip&&left>rate/5&&waits++<230){Thread.sleep(10);continue;}
                long end=System.nanoTime()+Math.min(capacity,left)*1_000_000_000L/rate;
                drainUntil=end;
                track.stop();
                // stop() is asynchronous. At the estimated end the mixer may still
                // have a partial block queued, especially when it resamples. Leave
                // a few mixer cycles before release. Reused tracks never enter here.
                long releaseAt=end+TimeUnit.MILLISECONDS.toNanos(80);
                while(!cancelled&&System.nanoTime()<releaseAt)Thread.sleep(5);
                break;
            }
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
            boolean reusable=lockedDevice!=0&&error==null&&(switching||(!cancelled&&drainUntil!=0));
            try{
                if(drainUntil==0||cancelled){t.pause();t.flush();}
                if(reusable){
                    t.stop();t.flush();
                    reusable=t.getPlaybackHeadPosition()==0;
                }
            }catch(RuntimeException ignored){reusable=false;}
            if(!reusable||!ui.hdmiSlot.park(outputToken,t,ui.timer))t.release();
        }
        if(mixer){Route.clear(ui.audio,preferred);mixer=false;}
    }
    void handoff(Engine next){
        transferred=true;next.begin(this,0);
    }
    // The logical item stays in the online queue. Only the decoder uses physical CUE offsets.
    private volatile Library.Pick pick;
    private volatile boolean accepted;
    private Song media(){Library.Pick p=pick;return p==null?item:p.track;}
    private Library inputLibrary(){Library.Pick p=pick;return p==null?library:p.library;}
    String origin="",sourceNote="";
    private static final ExecutorService copies=new ThreadPoolExecutor(0,2,20,TimeUnit.SECONDS,new SynchronousQueue<>());
    private Library.Input openCopy(Library.Pick copy)throws Exception{
        if(copy.library.local())return copy.library.new Input(copy.track.path,true,network);
        // A sleeping NAS must not tie up the player or accumulate queued SMB requests.
        CompletableFuture<Library.Input> result=new CompletableFuture<>();
        copies.execute(()->{
            try{
                Library.Input file=copy.library.new Input(copy.track.path,true,network);
                if(!result.complete(file))file.close();
            }catch(Exception e){result.completeExceptionally(e);}
        });
        try{return result.get(3000,TimeUnit.MILLISECONDS);}
        catch(Exception e){
            if(!result.cancel(false)&&!result.isCompletedExceptionally())result.join().close();
            throw e;
        }
    }
    private String playStream()throws Exception{
        if(backing==null&&library.preferred!=null){
            try{
                pick=library.preferred.find(path,network);
                if(pick!=null&&!cancelled){
                    src=openCopy(pick);
                    String result=stream(src.size,false);
                    if(accepted||cancelled)return result;
                    sourceNote="曲库文件格式或时长不符，改用在线版本";
                }
            }catch(Exception e){
                if(accepted||cancelled)throw e;
                sourceNote="曲库文件无法读取，改用在线版本";
            }
            if(pick!=null){
                if(src!=null)try{src.close();}catch(IOException ignored){}
                src=null;pick=null;nextByte=0;error=null;restart=shortFile=false;
            }
        }
        network.check();
        Library playback=backing==null?library:backing;
        src=playback.new Input(path,true,network);
        if(src.web!=null){
            origin=src.web.origin;
            if(!src.web.reason.isEmpty())sourceNote+= (sourceNote.isEmpty()?"":" · ")+src.web.reason;
        }
        if(src.size<0){request.set(-1);startPosition=0;}
        return stream(src.size,false);
    }
    public void run(){
        if(cancelled){releasePrior(false);return;}
        String diagnostics="";
        try{
            String result=playStream();
            if(error==null&&!boundary){
                if(shortFile)error="文件可能已截断，请核对原文件";
                else if(result!=null)error="解码失败，请检查文件完整性与格式";
            }
            if(error==null&&written==0)error="没有可解码的音频";
        }catch(LinkageError e){error="无法加载解码器，请核对安装包";}
        catch(Exception e){
            if(e instanceof WebAudio.NoLossless)standardRetry=(WebAudio.NoLossless)e;
            error=inputLibrary().online!=null?WebAudio.failure(e,false):inputLibrary().local()?"无法打开音轨，请检查文件与目录授权":SmbIssue.of(e).message(true,false);
        }
        finally{
            // The producer closes the handle after any in-flight read. Never block the UI on SMB.
            if(ahead!=null){
                if(error!=null&&!cancelled)diagnostics="\n"+(inputLibrary().online!=null?
                        ahead.onlineStats():ahead.stats())+stalls();
                ahead.close();
            }
            else if(src!=null)try{src.close();}catch(Exception ignored){}
        }
        if(!waitTurn()){releasePrior(false);release();return;}
        long retryAt=error==null?0:checkpoint();
        String report=error==null?null:(inputLibrary().online!=null?"在线":inputLibrary().local()?"本地":"SMB")+"  ·  "+error+
                "\n断点    "+ui.time(retryAt)+diagnostics;
        try{
            if(error==null){
                // A very short track may end before reaching the prefill target.
                prefill=0;resumeOutput();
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
