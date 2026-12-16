package net.lumadsd.tv;

import android.content.*;
import android.database.sqlite.SQLiteDatabase;
import android.media.AudioTrack;
import android.os.SystemClock;
import java.io.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.BooleanSupplier;

/** Runs only inside the isolated test package. The samples are never played. */
final class DeviceStress {
    private static long now(){return SystemClock.elapsedRealtime();}
    private static void require(boolean value,String reason){
        if(!value)throw new AssertionError(reason);
    }
    private static long heap(){
        Runtime rt=Runtime.getRuntime();
        return (rt.totalMemory()-rt.freeMemory())/1024;
    }
    private static int fds(){
        File[] entries=new File("/proc/self/fd").listFiles();
        return entries==null?-1:entries.length;
    }
    static void library(Main host)throws Exception{
        // Equal paths in two libraries must retain distinct metadata preferences.
        require("net.lumadsd.check".equals(host.getPackageName()),"package");
        SharedPreferences prefs=host.getSharedPreferences("library",Context.MODE_PRIVATE);
        String raw=new String("测试歌曲".getBytes("GB18030"),StandardCharsets.ISO_8859_1);
        String[] names={"月光之曲","静かな森","Été","Rock Piano","杭州音乐会"};
        int n=10000;
        long start=now();
        String key=new Song("a","音乐/0.mp3").tagKey();
        try(Index index=new Index(host)){
            SQLiteDatabase db=index.db();
            db.beginTransaction();
            try{
                index.remove("a");index.remove("b");
                for(String id:new String[]{"a","b"})for(int i=0;i<n;i++){
                    Song s=new Song(id,"音乐/"+i+(i%2==0?".mp3":".flac"));
                    s.setTag(0,i==0?raw:names[i%names.length]+" "+i);
                    s.artist=i%2==0?"歌手":"Björk";
                    s.album="专辑 "+(i/12);
                    s.art="封面.jpg";s.lrc=i+".lrc";
                    index.put(s,1,"f"+i);
                    if(i==0){index.link(Index.FAV,s);index.link(Index.REC,s);}
                }
                db.setTransactionSuccessful();
            }finally{db.endTransaction();}
            prefs.edit().putBoolean(key,true).commit();
            long inserted=now();
            ArrayList<Song> tracks=index.query("WHERE lib=?"+Index.ORDER,"b");
            require(tracks.size()==n,"count");
            Initials keys=new Initials();
            for(Song s:tracks)keys.prepare(s);
            tracks.sort(Comparator.comparing(s->keys.get(s.title).sort));
            long sorted=now();
            for(String query:new String[]{"ygzq","yueguangzhiqu","月光之曲","hz yyh","été","静かな森"}){
                Initials.Query q=new Initials.Query(query);
                int hits=0;
                for(Song s:tracks)if(keys.matches(s,q))hits++;
                require(hits==n/names.length-(query.startsWith("y")||query.startsWith("月")?1:0),"query "+query+" "+hits);
            }
            long searched=now();
            index.queue(tracks);
            List<Song> fav=index.list(Index.FAV);
            require(fav.size()==2&&fav.get(0).original()&&fav.get(0).title.equals(raw)
                &&!fav.get(1).original()&&fav.get(1).title.equals("测试歌曲"),"original");
            require(fav.get(1).rawTag(0).equals(raw)&&index.list(Index.REC).size()==2,"round trip");
            index.remove("a");
            require(index.list(Index.FAV).size()==1&&index.list(Index.REC).size()==1,"library isolation");
            ArrayList<Song> queued=index.list(Index.QUEUE);
            require(queued.size()==n,"queue count");
            for(int i=0;i<n;i++){
                Song s=queued.get(i);
                require(s.key().equals(tracks.get(i).key())&&s.lrc.endsWith(".lrc")&&s.art.equals("封面.jpg"),"queue order");
            }
            host.check.log("library="+(2*n)+" sort="+n+" insertMs="+(inserted-start)+" sortMs="+(sorted-inserted)
                +" search6Ms="+(searched-sorted)+" queueAndReloadMs="+(now()-searched)+" heapKiB="+heap());
        }finally{prefs.edit().remove(key).commit();}
        try(Index again=new Index(host)){
            require(again.list(Index.QUEUE).size()==n,"persist");
            again.remove("b");
        }
    }

    private static final int RATE=48000;
    private static int sample(int file,int frame){
        return ((frame*73+(frame>>>12)*137+file*331)&32767)-16384;
    }
    private static void make(File dir,int file)throws IOException{
        int data=20*RATE*4;
        ByteBuffer w=ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN);
        w.putInt(0x46464952).putInt(data+36).putInt(0x45564157).putInt(0x20746d66);
        w.putInt(16).putShort((short)1).putShort((short)2).putInt(RATE).putInt(RATE*4);
        w.putShort((short)4).putShort((short)16).putInt(0x61746164).putInt(data);
        try(FileOutputStream f=new FileOutputStream(new File(dir,"Position"+file+".wav"))){
            f.write(w.array());
            ByteBuffer block=ByteBuffer.allocate(RATE*4).order(ByteOrder.LITTLE_ENDIAN);
            for(int sec=0;sec<20;sec++){
                block.clear();
                for(int i=0;i<RATE;i++){
                    int value=sample(file,sec*RATE+i);
                    block.putShort((short)value).putShort((short)-value);
                }
                f.write(block.array());
            }
        }
    }
    static void validate(Main host,ByteBuffer data,int bytes){
        Engine song=host.song;
        if(!song.path.startsWith("Position"))return;
        int file=song.path.charAt(8)-'0';
        int stride=song.pcmBits==0?8:4;
        require(song.rate==RATE&&(song.pcmBits==0||song.pcmBits==16)&&bytes%stride==0,"format");
        ByteBuffer b=data.duplicate().order(ByteOrder.LITTLE_ENDIAN);
        int start=(int)(song.offset*RATE/1000+song.written/stride);
        for(int i:new int[]{0,bytes/stride-1}){
            b.position(data.position()+stride*i);
            int l=song.pcmBits==0?Math.round(b.getFloat()*32768):b.getShort();
            int r=song.pcmBits==0?Math.round(b.getFloat()*32768):b.getShort();
            int expected=sample(file,start+i);
            require(l==expected&&r==-expected,"stale PCM "+(start+i)+" got "+l+" expected "+expected);
        }
        host.verified=song.offset;
    }
    private static void until(Thread worker,BooleanSupplier condition,String label)throws Exception{
        long end=now()+5000;
        while(!condition.getAsBoolean()){
            require(worker.isAlive()&&now()<end,label);Thread.sleep(10);
        }
    }
    static void stress(Main host,boolean network,int seeks,int switches)throws Exception{
        File dir=host.getFilesDir();
        if(!network)for(int i=0;i<2;i++)make(dir,i);
        Library lib=new Library(network?"127.0.0.1:14458/Fixture":"local","","",dir);
        host.check.log("stress source="+(network?"SMB":"local"));
        int maxFd=0,minFd=Integer.MAX_VALUE,under=0;
        long worst=0;
        for(int count=0;count<=switches;count++){
            if(count%5==0)host.check.powerCheck();
            require(!host.audio.isMusicActive(),"busy");
            host.reset();
            Engine e=host.song=new Engine(host,lib,new Song("test","Position"+count%2+".wav"));
            e.begin(null,0);
            Thread decoder=new Thread(e,"QA-seek");
            decoder.setUncaughtExceptionHandler((t,ex)->host.failure=ex.getMessage());
            decoder.start();
            try{
                until(decoder,()->host.verified==0,"start");
                int lastUnder=0;
                if(count==0)for(int i=0;i<seeks;i++){
                    if(i>0&&i%60==0)host.check.powerCheck();
                    int target=(i%2==0?13000:1000)+(i*100)%5000;
                    long start=now();
                    if(i%6==0)e.paused=true;
                    e.seek(target);
                    if(e.paused){
                        until(decoder,()->e.offset==target,"paused seek");
                        Thread.sleep(45);
                        require(host.verified!=target,"wrote while paused");
                        e.paused=false;
                    }
                    until(decoder,()->host.verified==target,"seek");
                    if(i%3==0)until(decoder,()->e.position()>=target+40,"head after seek");
                    long delay=now()-start;
                    int current=e.track.getUnderrunCount();
                    if(current>lastUnder)host.check.log("underrun at seek="+(i+1)+" latencyMs="+delay+
                        " pausedSeek="+(i%6==0)+" head="+e.head()+" added="+(current-lastUnder));
                    lastUnder=current;
                    worst=Math.max(worst,delay);
                }
                Thread.sleep(120);
                AudioTrack track=e.track;
                require(track!=null&&decoder.isAlive(),"track");
                int events=track.getUnderrunCount();
                if(events>lastUnder)host.check.log("underrun at switch="+count+" added="+(events-lastUnder));
                under+=events;
                int fd=fds();
                maxFd=Math.max(fd,maxFd);minFd=Math.min(fd,minFd);
                if(count%10==0||count==switches)host.check.log("switches="+count+" seeks="+seeks+" maxMs="+worst+" under="+under+
                    " heapKiB="+heap()+" fd="+fd+" minFd="+minFd+" maxFd="+maxFd);
            }finally{
                e.cancel();decoder.join(4000);
                if(host.failure!=null)throw new AssertionError(host.failure);
                require(!decoder.isAlive(),"stop");
            }
            Thread.sleep(350);
        }
        require(under==0,"underrun");
        require(maxFd-minFd<12,"descriptors");
    }
}
