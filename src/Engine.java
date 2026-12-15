package net.lumadsd.tv;

import android.media.*;
import android.util.Log;
import java.nio.ByteBuffer;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import java.io.*;

final class Engine implements Runnable {
    static { System.loadLibrary("ffmpeg");System.loadLibrary("luma"); }
    private native String stream(long size);
    final Main ui;
    final Library library;
    final String path;
    private Library.Input src;
    private volatile AudioTrack track;
    private volatile boolean cancelled;
    volatile boolean paused;
    private final AtomicLong request=new AtomicLong(-1);
    volatile int rate;
    private int stride;
    private long written;
    volatile long offset, duration;
    private String error;
    private boolean shortFile;
    Engine(Main m,Library lib,String path){ui=m;library=lib;this.path=path;}
    void cancel(){cancelled=true;}
    void seek(long value){if(duration>0)request.set(Math.max(0,Math.min(duration-1,value)));}
    long jump(){return cancelled?-2:request.getAndSet(-1);}
    long position(){
        AudioTrack t=track;
        try{return t==null?offset:offset+Integer.toUnsignedLong(t.getPlaybackHeadPosition())*1000/rate;}
        catch(Exception ignored){return offset;}
    }
    void moved(long ms){
        if(ms<0){ui.post(this,()->ui.message("此曲目暂不支持定位"));return;}
        track.pause();track.flush();written=0;offset=ms;
        if(!paused)track.play();ui.post(this,ui::syncPlayer);
    }
    int read(byte[] b,long at,int n){
        if(cancelled)return -1;
        try{
            int count=src.read(b,at,n);
            if(at==0&&count>=20){
                ByteBuffer header=ByteBuffer.wrap(b);
                if(header.getInt(0)==0x46524d38)shortFile=header.getLong(4)>src.size-12;
                if(header.getInt(0)==0x44534420)shortFile=Long.reverseBytes(header.getLong(12))>src.size;
            }
            return Math.max(0,count);
        }
        catch(Exception e){error="读取中断 · "+e.getMessage();return -1;}
    }
    static String channels(int n){return n==6?"5.1":n==8?"7.1":n==2?"2.0":n==1?"单声道":n+" 声道";}
    static String khz(int hz){return (hz%1000==0?""+hz/1000:Float.toString(hz/1000f))+" kHz";}
    int output(String codec,int ch,int hz,int bits,long ms,byte[] image){
        if(cancelled)return 0;
        duration=ms;
        int mask;
        switch(ch){
            case 1:mask=AudioFormat.CHANNEL_OUT_MONO;break;
            case 2:mask=AudioFormat.CHANNEL_OUT_STEREO;break;
            case 3:mask=AudioFormat.CHANNEL_OUT_STEREO|AudioFormat.CHANNEL_OUT_FRONT_CENTER;break;
            case 4:mask=AudioFormat.CHANNEL_OUT_QUAD;break;
            case 5:mask=AudioFormat.CHANNEL_OUT_QUAD|AudioFormat.CHANNEL_OUT_FRONT_CENTER;break;
            case 6:mask=AudioFormat.CHANNEL_OUT_5POINT1;break;
            case 8:mask=AudioFormat.CHANNEL_OUT_7POINT1_SURROUND;break;
            default:error="不支持的声道布局 · "+ch;return 0;
        }
        boolean dsd=codec.startsWith("dsd")||codec.equals("dst");
        String format=dsd?("DSD"+Math.round(hz*8/44100.0)+(codec.equals("dst")?" · DST":"")):
                codec.toUpperCase(Locale.ROOT).replaceFirst("PCM_.*","PCM")+"  "+khz(hz)+(bits>0?" / "+bits+" bit":"");
        String source=format+"  ·  "+channels(ch)+(shortFile?"  ·  文件不完整":"");
        int desired=hz;
        while(desired>192000)desired/=2;
        for(int sr:new LinkedHashSet<>(Arrays.asList(desired,desired/2,48000,44100))){
            if(sr<32000&&sr!=desired)continue;
            for(int encoding:new int[]{AudioFormat.ENCODING_PCM_FLOAT,AudioFormat.ENCODING_PCM_16BIT}){
                boolean fp=encoding==AudioFormat.ENCODING_PCM_FLOAT;
                int min=AudioTrack.getMinBufferSize(sr,mask,encoding);
                if(min<=0)continue;
                AudioTrack test=null;
                try{
                    stride=ch*(fp?4:2);
                    test=new AudioTrack.Builder().setAudioAttributes(Main.ATTR)
                        .setAudioFormat(new AudioFormat.Builder().setChannelMask(mask).setSampleRate(sr).setEncoding(encoding).build())
                        .setBufferSizeInBytes(Math.max(min*2,sr*stride/2)).setTransferMode(AudioTrack.MODE_STREAM).build();
                    if(test.getState()!=AudioTrack.STATE_INITIALIZED){test.release();continue;}
                    test.play();
                    rate=test.getSampleRate();track=test;
                    String out="PCM  "+khz(rate)+(fp?" / Float":" / 16 bit")+"  ·  "+channels(ch);
                    Log.i("LumaAudio",source+" -> "+out);
                    ui.post(this,()->ui.playing(source,out,image));
                    return fp?rate:-rate;
                }catch(RuntimeException ex){if(test!=null)test.release();}
            }
        }
        error="系统无法创建 "+channels(ch)+" PCM 输出";return 0;
    }
    private boolean ready()throws InterruptedException{
        if(paused&&!cancelled){
            track.pause();
            while(paused&&!cancelled&&request.get()<0)Thread.sleep(35);
            if(!paused&&!cancelled)track.play();
        }
        return !cancelled;
    }
    int write(ByteBuffer data){
        try{
            while(data.hasRemaining()&&ready()){
                if(request.get()>=0)return 1;
                int n=track.write(data,data.remaining(),AudioTrack.WRITE_BLOCKING);
                if(n<0){error="音频输出中断 "+n;return 0;}
                if(n==0)Thread.sleep(5);
                written+=n;
            }
            return cancelled?0:1;
        }catch(Exception e){error="音频输出失败";return 0;}
    }
    public void run(){
        if(cancelled)return;
        try(Library.Input input=library.new Input(path)){
            src=input;
            String result=stream(input.size);
            if(error==null)error=shortFile?"文件可能已截断，请核对原文件":result;
            if(error==null&&written==0)error="没有可解码的音频";
            if(error==null){
                int waits=0;
                while(ready()&&Integer.toUnsignedLong(track.getPlaybackHeadPosition())<written/stride&&waits++<180)Thread.sleep(10);
            }
        }catch(Exception|LinkageError e){error=e.getMessage()==null?"无法打开音轨":e.getMessage();}
        finally{
            AudioTrack t=track;track=null;
            if(t!=null){try{t.pause();t.flush();}finally{t.release();}}
        }
        if(!cancelled){
            if(error!=null)Log.w("LumaAudio","Playback failed");
            ui.post(this,()->ui.finished(error));
        }
    }
}
