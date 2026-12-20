package net.lumadsd.tv;

import android.app.*;
import android.content.*;
import android.media.*;
import android.os.*;
import java.io.*;
import java.nio.*;
import java.util.*;
import java.util.concurrent.TimeUnit;

/** Isolated instrumentation. No Activity, media session, audio focus, or system volume changes. */
public final class DeviceCheck extends Instrumentation {
    private Bundle args;
    private long started;
    private Main host;
    @Override public void onCreate(Bundle extras){super.onCreate(extras);args=extras;start();}
    void log(String s){
        Bundle info=new Bundle();
        info.putString("stream",s+"\n");
        sendStatus(0,info);
    }
    private int number(String key,int fallback,int max){
        int value=Integer.parseInt(args.getString(key,String.valueOf(fallback)));
        if(value<0||value>max)throw new IllegalArgumentException(key);
        return value;
    }
    void powerCheck(){
        Intent b=host.registerReceiver(null,new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if(b==null)return;
        if(b.getIntExtra(BatteryManager.EXTRA_PLUGGED,0)==0&&
           b.getIntExtra(BatteryManager.EXTRA_LEVEL,100)<30)throw new AssertionError("battery");
        if(b.getIntExtra(BatteryManager.EXTRA_TEMPERATURE,0)>=410)throw new AssertionError("temperature");
    }
    private void play(Library library,Song song,int number,int stopSec,int jumpSec,int resume)throws Exception{
        if(host.audio.isMusicActive())throw new AssertionError("busy");
        powerCheck();
        host.reset();
        Engine e=host.song=new Engine(host,library,song);
        e.begin(null,resume);
        Thread decoder=new Thread(e,"QA-decode");
        long start=SystemClock.elapsedRealtime();
        decoder.start();
        int last=-1,under=0;
        boolean jumped=false,cut=false,longRun=song.path.equals("Long/Endurance.wav");
        try{
            while(decoder.isAlive()){
                decoder.join(150);
                long elapsed=SystemClock.elapsedRealtime()-start;
                if(elapsed>Math.max(120000,e.duration+90000))throw new AssertionError("deadline");
                int sec=(int)(elapsed/1000);
                if(last==sec)continue;
                last=sec;
                if(longRun&&host.audio.getActivePlaybackConfigurations().size()>1)
                    throw new AssertionError("another playback started");
                AudioTrack track=e.track;
                if(track!=null)try{
                    under=Math.max(under,track.getUnderrunCount());
                }catch(IllegalStateException ignored){}
                if(stopSec>0&&sec>=stopSec&&e.rate>0){
                    cut=true;
                    e.cancel();
                    break;
                }
                if(sec>=4&&!jumped&&jumpSec>0&&e.duration>0){
                    e.seek(jumpSec*1000L);
                    jumped=true;
                }
                if(sec%10==0)powerCheck();
                if(sec%30==0||number==1&&sec%4==0&&(!longRun||sec<12)){
                    Runtime rt=Runtime.getRuntime();
                    ReadAhead a=e.ahead;
                    File[] descriptors=new File("/proc/self/fd").listFiles();
                    log("tick="+number+" t="+sec+" pos="+e.position()+" buffered="+e.bufferedMs()+
                        " wait="+(a==null?0:a.waitedMs())+" recover="+(a==null?0:a.recoveryCount())+
                        " tries="+(a==null?0:a.retryCount())+" underrun="+under+
                        " heapKiB="+((rt.totalMemory()-rt.freeMemory())/1024)+
                        " nativeKiB="+Debug.getNativeHeapAllocatedSize()/1024+
                        " fd="+(descriptors==null?-1:descriptors.length));
                }
            }
        }finally{
            if(decoder.isAlive())e.cancel();
            decoder.join(15000);
            if(decoder.isAlive())throw new AssertionError("cancel");
        }
        long rendered=host.frames*1000/Math.max(1,e.rate);
        log("end="+number+" positionMs="+host.position+" renderedMs="+rendered+
            " durationMs="+e.duration+" wallMs="+(SystemClock.elapsedRealtime()-start)+
            " under="+under+" resume="+host.retry+" route="+host.routeInfo+" markers="+host.markers()+
            " frames="+host.frames+" crc="+Long.toHexString(host.crc.getValue()));
        if(host.fault.equals("timeout")){
            if(host.failure==null||!host.failure.equals(SmbIssue.TIMEOUT.message(false,true))||
                host.retry<500||host.report==null||host.report.contains("private-fixture")||host.report.contains(song.path))
                throw new AssertionError("timeout or checkpoint");
            log("timeout classified, sanitized checkpoint="+host.retry);
            return;
        }
        if(host.failure!=null)throw new AssertionError("playback: "+host.failure);
        if(host.fault.equals("stall")&&!host.rebuffered)throw new AssertionError("missing rebuffer");
        if(host.notice!=null)throw new AssertionError("notice: "+host.notice);
        if(host.frames==0||(!cut&&!host.done))throw new AssertionError("no completion");
        if(!cut&&!host.adjacent.isEmpty())throw new AssertionError("unfinished chapters");
        long length=host.crossings>0?96000:e.duration;
        if(!cut&&length>0&&!jumped&&Math.abs(rendered-(length-resume))>120)
            throw new AssertionError("duration");
        if(!cut&&rendered<=500&&SystemClock.elapsedRealtime()-host.lastWrite>rendered+1500)
            throw new AssertionError("short clip stalled after its last write");
        if(longRun&&!cut&&(rendered!=7320000||host.position<7318000))
            throw new AssertionError("incomplete endurance run");
        if(jumped&&host.position<jumpSec*1000L)throw new AssertionError("seek");
        if(song.path.startsWith("Surround.")&&!host.markers().equals("123456"))
            throw new AssertionError("channel order");
        if(under>0)throw new AssertionError("output underrun");
    }
    // A sparse file avoids sending any personal files over ADB for endurance runs.
    void makeSilent(File dir)throws IOException{
        int data=180*44100*4;
        ByteBuffer w=ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN);
        w.putInt(0x46464952).putInt(data+36).putInt(0x45564157).putInt(0x20746d66);
        w.putInt(16).putShort((short)1).putShort((short)2).putInt(44100).putInt(176400);
        w.putShort((short)4).putShort((short)16).putInt(0x61746164).putInt(data);
        try(RandomAccessFile f=new RandomAccessFile(new File(dir,"Silence.wav"),"rw")){
            f.setLength(0);f.write(w.array());f.setLength(data+44L);
        }
    }
    private void hdmiSwitch()throws Exception{
        host.route=1;
        host.prefs.edit().putInt("tvPcmMode",Route.FIXED_51).apply();
        File dir=host.getFilesDir();
        Library lib=new Library("local","","",dir);
        int i=0;
        try{
            // Optional third and fourth fields are the input L/R gains on a common tone.
            for(int[] spec:new int[][]{{6,96000},{6,44100},{2,192000},{1,48000},{6,48000},
                    {2,48000,1,1},{2,48000,1,-1},{6,48000},{2,44100,1,0},{2,44100,0,1},
                    {2,44100,1,0},{2,44100,0,1},{2,44100}}){
                host.hdmiSlot.surround=i>=5&&i<10?Route.ENHANCE|Route.DEFAULT_MIX:0;
                int ch=spec[0],rate=spec[1],data=ch*rate*2;
                ByteBuffer w=ByteBuffer.allocate(44+data).order(ByteOrder.LITTLE_ENDIAN);
                w.putInt(0x46464952).putInt(data+36).putInt(0x45564157).putInt(0x20746d66);
                w.putInt(16).putShort((short)1).putShort((short)ch).putInt(rate).putInt(data);
                w.putShort((short)(2*ch)).putShort((short)16).putInt(0x61746164).putInt(data);
                for(int n=0;n<rate;n++)for(int c=1;c<=ch;c++){
                    int gain=spec.length==2?1:spec[c+1];
                    int tone=spec.length==2?c:1;
                    w.putShort((short)(gain*5000*Math.sin(2*Math.PI*100*tone*n/rate)));
                }
                String path="Matrix"+(++i)+".wav";
                try(FileOutputStream file=new FileOutputStream(new File(dir,path))){file.write(w.array());}
                // isMusicActive can outlive the just-stopped track by several mixer cycles.
                for(int wait=0;i>1&&wait<50&&host.audio.isMusicActive();wait++)Thread.sleep(100);
                play(lib,new Song("test",path),i,0,0,0);
                String expected=ch==6?"123456":ch==2?"120000":"001000";
                if(spec.length==4){
                    if(spec[2]==0)expected=i>10?"010000":"010011";
                    else if(spec[3]==0)expected=i>10?"100000":"100011";
                    else expected=spec[3]==1?"111000":"110011";
                }
                if(!expected.equals(host.markers()))throw new AssertionError("matrix "+i);
                long peaks=host.song.lanePeaks;
                if((peaks>>>48)!=6)throw new AssertionError("missing peaks");
                for(int lane=0;lane<6;lane++)
                    if((((peaks>>>(8*lane))&255)>0)!=(expected.charAt(lane)!='0'))
                        throw new AssertionError("meter "+i+" lane "+lane);
                if(i==5)host.nativeCrc=host.crc.getValue();
                if(i==8&&host.nativeCrc!=host.crc.getValue())throw new AssertionError("native 5.1 changed");
            }
            log("Shared 48 kHz PCM16 track, center, difference, left, right and native 5.1 bypass OK");
        }finally{host.hdmiSlot.surround=0;host.hdmiSlot.clear();host.prefs.edit().remove("tvPcmMode").apply();}
    }
    private void runCases()throws Exception{
        String mode=args.getString("mode","local");
        int loops=number("loops",1,48),stop=number("stop",0,200),jump=number("jump",0,170);
        int resume=number("resume",0,175000);
        host=new Main(getTargetContext(),this);
        if(mode.equals("hdmiswitch")){hdmiSwitch();return;}
        boolean fixed=number("pcm48",0,1)==1;
        host.prefs.edit().putBoolean("tvPcm48",fixed).apply();
        for(int route=0;route<=4;route++)
            if(Route.fixedPcm(host,route)!=(fixed&&route<2))throw new AssertionError("PCM preference scope");
        if(mode.equals("profiles")){checkOutputs();return;}
        if(mode.equals("library")){DeviceStress.library(host);return;}
        if(mode.equals("stress")||mode.equals("stressnet")){
            host.trace=number("trace",0,1)==1;
            DeviceStress.stress(host,mode.equals("stressnet"),number("seeks",60,1200),number("switches",50,200));
            return;
        }
        host.route=number("hdmi",0,1);
        host.prefs.edit().putInt("prefetch",number("prefetch",1,2)).apply();
        boolean local=mode.equals("local")||mode.equals("localdsf");
        File dir=host.getFilesDir();
        if(mode.equals("local"))makeSilent(dir);
        Library lib=new Library(local?"local":"127.0.0.1:14458/Fixture","","",dir);
        Song track;
        switch(mode){
            case "local":case "wav":track=new Song("test","Silence.wav");break;
            case "endurance":
                if(loops!=1||resume!=0||jump!=0)throw new IllegalArgumentException("single full track only");
                track=new Song("test","Long/Endurance.wav");break;
            case "stall":case "timeout":host.fault=mode;track=new Song("test","Silence.wav");break;
            case "localdsf":
                if(dir.getUsableSpace()<128L*ReadAhead.MIB)throw new AssertionError("low space");
                try(InputStream in=host.getAssets().open("Probe.dsf");
                        OutputStream out=new FileOutputStream(new File(dir,"Surround.dsf"))){
                    byte[] data=new byte[65536];int count;
                    while((count=in.read(data))>0)out.write(data,0,count);
                }
                track=new Song("test","Surround.dsf");
                break;
            case "flac":track=new Song("test","Chapters.flac");break;
            case "tak":track=new Song("test","Stereo.tak");break;
            case "dsf":track=new Song("test","Surround.dsf");break;
            case "dff":track=new Song("test","Surround.dff");break;
            case "continuous":case "cue":
                Library.Folder f=lib.list("");
                ArrayList<Song> tracks=lib.cue("test","",f,"Chapters.cue",host.prefs);
                if(tracks.size()!=3||!tracks.get(1).artist.equals("测试"))throw new AssertionError("cue");
                if(mode.equals("continuous")){
                    if(loops!=1)throw new IllegalArgumentException("single pass only");
                    track=tracks.get(0);host.adjacent.addAll(tracks.subList(1,tracks.size()));
                }else track=tracks.get(1);
                break;
            default:throw new AssertionError("mode");
        }
        log("mode="+mode+" version="+Build.VERSION.SDK_INT+" bits="+(android.os.Process.is64Bit()?64:32)+
            " loops="+loops+" start="+track.from+" end="+track.to+" pid="+android.os.Process.myPid());
        for(int i=1;i<=loops;i++){
            play(lib,track,i,stop,jump,resume);
            if(i<loops)Thread.sleep(400);
        }
    }
    /** Isolate routing from disk and decoder performance. Submit only zero-valued PCM. */
    private void checkOutputs()throws Exception{
        AudioDeviceInfo hdmi=Route.find(host.audio,1);
        if(hdmi==null)throw new AssertionError("no HDMI");
        log("HDMI "+Route.capabilities(hdmi).replace('\n',' '));
        int[] encodings={AudioFormat.ENCODING_PCM_16BIT,AudioFormat.ENCODING_PCM_24BIT_PACKED,
            AudioFormat.ENCODING_PCM_32BIT,AudioFormat.ENCODING_PCM_FLOAT};
        for(int sr:new int[]{176400,88200,96000,48000,44100}){
            for(int enc:encodings){
                if(host.audio.isMusicActive())throw new AssertionError("busy");
                if(sr!=48000&&enc!=AudioFormat.ENCODING_PCM_16BIT)continue;
                int stride=6*(enc==AudioFormat.ENCODING_PCM_16BIT?2:enc==AudioFormat.ENCODING_PCM_24BIT_PACKED?3:4);
                AudioFormat format=new AudioFormat.Builder().setChannelMask(AudioFormat.CHANNEL_OUT_5POINT1)
                    .setEncoding(enc).setSampleRate(sr).build();
                int support=Build.VERSION.SDK_INT>=33?AudioManager.getDirectPlaybackSupport(format,Main.ATTR):-1;
                AudioTrack track=null;
                try{
                    track=new AudioTrack.Builder().setAudioAttributes(Main.ATTR).setAudioFormat(format)
                        .setBufferSizeInBytes(sr*stride/2).setTransferMode(AudioTrack.MODE_STREAM).build();
                    if(!track.setPreferredDevice(hdmi))throw new IllegalStateException("preference");
                    host.mutedStart(track);
                    ByteBuffer silence=ByteBuffer.allocateDirect(sr*stride/10);
                    long start=SystemClock.elapsedRealtime();
                    for(int i=0;i<42;i++){
                        silence.clear();
                        while(silence.hasRemaining()){
                            if(track.write(silence,silence.remaining(),AudioTrack.WRITE_BLOCKING)<=0)
                                throw new IllegalStateException("write");
                        }
                        if(i==10)log("MEASURE rate="+sr+" encoding="+enc+" direct="+support);
                    }
                    log("finished rate="+sr+" frames="+track.getPlaybackHeadPosition()+" ms="+
                        (SystemClock.elapsedRealtime()-start)+" under="+track.getUnderrunCount());
                }catch(RuntimeException ex){log("unavailable rate="+sr+" enc="+enc+" "+ex.getClass().getSimpleName());}
                finally{if(track!=null)track.release();}
                Thread.sleep(650);
            }
        }
    }
    @Override public void onStart(){
        started=SystemClock.elapsedRealtime();
        int code=Activity.RESULT_OK;
        try{
            runCases();log("PASS elapsed="+TimeUnit.MILLISECONDS.toSeconds(SystemClock.elapsedRealtime()-started));
        }catch(Throwable failure){
            code=Activity.RESULT_CANCELED;
            log("FAIL "+failure.getClass().getSimpleName()+(failure instanceof AssertionError?" "+failure.getMessage():""));
            for(StackTraceElement line:failure.getStackTrace()){
                if(line.getClassName().startsWith("net.lumadsd."))log(line.toString());
            }
        }finally{finish(code,new Bundle());}
    }
}

// Audio checks never open a menu. Route references the themed builder in the app.
final class LumaDialog extends android.app.AlertDialog.Builder {
    LumaDialog(Main m){super(m);}
}

/** Minimal non-UI host for the production engine. Never forwards decoded samples to the speaker. */
final class Main extends ContextWrapper {
    final Route.HdmiSlot hdmiSlot=new Route.HdmiSlot();
    static final AudioAttributes ATTR=new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build();
    final DeviceCheck check;
    final SharedPreferences prefs;
    final AudioManager audio;
    final Handler timer=new Handler(Looper.getMainLooper());
    final boolean lowRam;
    boolean television;
    final Main shelf=this,thumbs=this;
    int route;
    Engine song;
    String failure,notice,routeInfo,report,fault="";
    volatile boolean rebuffered;
    long retry,frames,position,lastWrite,nativeCrc;
    volatile long verified;
    final java.util.zip.CRC32 crc=new java.util.zip.CRC32();
    int crossings;
    final ArrayDeque<Song> adjacent=new ArrayDeque<>();
    boolean done;
    boolean trace;
    private long traceTime,traceBytes,traceHead;
    private int traceUnder;
    private String previousStage;
    void sampleSink(AudioTrack t,String stage){
        if(!trace)return;
        long now=SystemClock.elapsedRealtimeNanos()/1000;
        int count=t.getUnderrunCount();
        long head=Integer.toUnsignedLong(t.getPlaybackHeadPosition());
        if(count>traceUnder)check.log("sink "+previousStage+" -> "+stage+" inUs="+(now-traceTime)+
            " state="+t.getPlayState()+" head="+traceHead+"/"+head+" bytes="+traceBytes+"/"+song.written+
            " paused="+song.paused+" offset="+song.offset+" under="+count);
        previousStage=stage;traceHead=head;traceBytes=song.written;traceUnder=count;traceTime=now;
    }
    private ByteBuffer silence=ByteBuffer.allocateDirect(65536);
    private float[][] lanes;
    private int sampled;
    Main(Context c,DeviceCheck check){
        super(c);this.check=check;prefs=c.getSharedPreferences("qa",0);audio=c.getSystemService(AudioManager.class);
        lowRam=c.getSystemService(ActivityManager.class).isLowRamDevice()||Runtime.getRuntime().maxMemory()<=96L*ReadAhead.MIB;
    }
    void reset(){verified=-1;frames=position=retry=sampled=crossings=0;crc.reset();failure=notice=routeInfo=null;done=false;lanes=null;}
    void save(Song song,boolean album,byte[] image){}
    void post(Engine e,Runnable task){task.run();}
    void message(String msg){notice=msg;}
    void syncPlayer(){
        if(song.buffering&&frames>0){
            rebuffered=true;
            check.log("buffering at="+song.position());
        }
    }
    ReadAhead.Source source(ReadAhead.Source input){
        if(fault.isEmpty())return input;
        return new ReadAhead.Source(){
            int calls;
            public int read(byte[] b,long at,int n)throws IOException{
                calls++;
                if(calls==3&&fault.equals("stall"))SystemClock.sleep(11000);
                if(calls>=3&&fault.equals("timeout"))throw new java.net.SocketTimeoutException("private-fixture");
                return input.read(b,at,n);
            }
            public void reopen()throws IOException{input.reopen();}
            public void close()throws IOException{input.close();}
        };
    }
    void runOnUiThread(Runnable task){task.run();}
    boolean isDestroyed(){return false;}
    void advance(Engine previous){}
    void advanceCue(Engine e){
        if(!adjacent.isEmpty()&&e.continueCue(adjacent.peek())){
            adjacent.remove();crossings++;
            check.log("boundary="+crossings+" frames="+frames);
        }
    }
    String time(long ms){return ""+ms;}
    private AudioTrack shared;
    void playing(String in,String out,byte[] image){
        boolean matrix=song.path.startsWith("Matrix");
        if(matrix){
            if(shared!=null&&shared!=song.track)throw new IllegalStateException("HDMI track reopened");
            shared=song.track;
        }
        if(Route.fixedPcm(this,route)){
            if(song.rate!=48000||song.pcmBits!=16||
                song.track.getChannelCount()!=(matrix||song.path.startsWith("Surround.")?6:2))
                throw new IllegalStateException("PCM format or channel count");
        }
        if(!song.path.startsWith("Position"))check.log("format="+in+" => "+out);
        if(matrix||song.item.path.startsWith("Surround."))lanes=new float[6][song.rate/10];
    }
    void finished(String error,long at,String report){failure=error;retry=at;this.report=report;done=true;}
    void mutedStart(AudioTrack t){
        if(t.setVolume(0f)!=AudioTrack.SUCCESS)throw new IllegalStateException();
        sampleSink(t,"beforePlay");
        t.play();
        sampleSink(t,"play");
    }
    int silentWrite(AudioTrack t,ByteBuffer data,int mode){
        int bytes=data.remaining();
        if(bytes>silence.capacity())silence=ByteBuffer.allocateDirect(bytes);
        silence.clear();silence.limit(bytes);
        sampleSink(t,"beforeWrite");
        int n=t.write(silence,bytes,mode);
        sampleSink(t,"write");
        if(n<=0)return n;
        lastWrite=SystemClock.elapsedRealtime();
        DeviceStress.validate(this,data,n);
        ByteBuffer copy=data.duplicate();copy.limit(copy.position()+n);crc.update(copy);
        int stride=t.getChannelCount()*(song.pcmBits==0?4:song.pcmBits/8);
        if(lanes!=null&&sampled<lanes[0].length&&t.getChannelCount()==6){
            ByteBuffer b=data.duplicate().order(ByteOrder.LITTLE_ENDIAN);
            for(int i=0;i<n/stride&&sampled<lanes[0].length;i++){
                for(float[] lane:lanes){
                    switch(song.pcmBits){
                        case 16:lane[sampled]=b.getShort()/32768f;break;
                        case 24:lane[sampled]=((b.get()&255)|((b.get()&255)<<8)|(b.get()<<16))/8388608f;break;
                        case 32:lane[sampled]=b.getInt()/2147483648f;break;
                        default:lane[sampled]=b.getFloat();
                    }
                }
                sampled++;
            }
        }
        data.position(data.position()+n);frames+=n/stride;
        position=song.position();
        if(routeInfo==null||frames<n/stride+song.rate){
            AudioDeviceInfo d=t.getRoutedDevice();
            if(d!=null)routeInfo=d.getType()+" mask="+Integer.toHexString(t.getChannelConfiguration())
                +" supported="+Arrays.toString(d.getChannelCounts());
        }
        return n;
    }
    String markers(){
        if(lanes==null)return "-";
        StringBuilder ids=new StringBuilder();
        for(float[] lane:lanes){
            double best=1e-8;int index=0;
            for(int bin=1;bin<=6;bin++){
                double a=2*Math.cos(2*Math.PI*100*bin/song.rate),x=0,y=0;
                for(int i=0;i<sampled;i++){double z=lane[i]+a*x-y;y=x;x=z;}
                double power=x*x+y*y-a*x*y;
                if(power>best){best=power;index=bin;}
            }
            ids.append(index);
        }
        return ids.toString();
    }
}
