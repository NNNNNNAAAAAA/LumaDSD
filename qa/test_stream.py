"""Exercise the Android-independent production reader with deterministic fake SMB faults."""
import subprocess
from pathlib import Path
from tempfile import TemporaryDirectory

root = Path(__file__).resolve().parents[1]
test = r'''package net.lumadsd.tv;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import java.nio.charset.StandardCharsets;

class StreamTest {
    static final int B=ReadAhead.BLOCK;
    static final byte[] data=new byte[29*B+321];
    static class Remote implements ReadAhead.Source {
        final CountDownLatch blocked=new CountDownLatch(1),resume=new CountDownLatch(1),done=new CountDownLatch(1);
        int stall=-1,failures,closes,reads,chunk=B,reopens,refreshes;
        public boolean refreshStream(){refreshes++;return true;}
        boolean replaced;
        public void reopen()throws IOException{
            reopens++;
            if(replaced)throw new ReadAhead.Permanent("changed");
        }
        public int read(byte[] dst,long at,int n)throws IOException{
            if(reads++==stall){
                blocked.countDown();
                try{if(!resume.await(5,TimeUnit.SECONDS))throw new IOException("timeout");}
                catch(InterruptedException e){throw new IOException(e);}
            }
            if(failures-->0)throw new IOException("offline");
            n=Math.min(n,chunk);
            System.arraycopy(data,(int)at,dst,0,n);
            return n;
        }
        public void close(){closes++;done.countDown();}
        ReadAhead open(long start){return new ReadAhead(this,data.length,58000,false,1,128L<<20,start);}
        void check()throws Exception{assert done.await(2,TimeUnit.SECONDS)&&closes==1;}
    }
    static void exact(ReadAhead a,int at,int len)throws Exception{
        byte[] bytes=new byte[len];
        while(len>0){
            int n=a.read(bytes,at,len);
            assert n>0&&n<=len;
            for(int j=0;j<n;j++)assert bytes[j]==data[at+j]:"bad bytes at "+(at+j);
            at+=n;len-=n;
        }
    }
    static void offline()throws Exception{
        File part=File.createTempFile("luma-offline",".part");
        try{
            int[] percent={0};
            byte[] flac="fLaC12345678".getBytes(StandardCharsets.US_ASCII);
            assert OfflineFile.extension(flac,flac.length).equals("flac");
            assert OfflineFile.extension("0000ftypisom".getBytes(StandardCharsets.US_ASCII),12).equals("m4a");
            Remote src=new Remote();src.chunk=16384;
            OfflineFile.write(src,data.length,part,()->false,p->percent[0]=p);
            assert percent[0]==100&&Arrays.equals(data,java.nio.file.Files.readAllBytes(part.toPath()));
            try{
                OfflineFile.write(src,-1,part,()->false,p->{});
                throw new AssertionError("unbounded stream accepted");
            }catch(OfflineFile.Problem expected){}
            percent[0]=0;
            try{
                OfflineFile.write(src,data.length,part,()->percent[0]>=3,p->percent[0]=p);
                throw new AssertionError("cancelled copy succeeded");
            }catch(InterruptedIOException expected){assert part.length()<data.length;}
            try{
                OfflineFile.write(new Remote(){
                    public int read(byte[] b,long at,int n){return 0;}
                },1024,part,()->false,p->{});
                throw new AssertionError("truncation accepted");
            }catch(EOFException expected){}
        }finally{java.nio.file.Files.deleteIfExists(part.toPath());}
        System.out.println("PASS: offline exact bytes, file headers, cancellation, unknown size, early EOF");
    }
    public static void main(String[] args)throws Exception{
        new Random(41).nextBytes(data);
        offline();
        Remote web=new Remote();
        web.stall=4;
        try(ReadAhead a=web.open(0)){
            assert web.blocked.await(2,TimeUnit.SECONDS);
            a.stalled(1);
            a.primeOnline(0,true,()->false);
            assert web.refreshes==0;
            a.stalled(2);
            web.resume.countDown();
            a.primeOnline(2,true,()->false);
            assert a.bufferedMs()>=15000&&web.refreshes==1;
            exact(a,0,B);
            a.stalled(3);
            a.primeOnline(3,true,()->false);
            assert a.bufferedMs()>=25000&&web.refreshes==1;
            exact(a,B,3*B);
            assert a.onlineStats().contains("KiB/s");
        }
        web.check();
        System.out.println("PASS: progressive online refill, single refresh and byte continuity");
        assert ReadAhead.limit(B,true,1,128L<<20)==15*B;
        assert ReadAhead.limit(B,false,1,128L<<20)==30*B;
        assert ReadAhead.limit(B,false,0,128L<<20)==10*B;
        assert ReadAhead.limit(B,false,2,128L<<20)==60*B;
        assert ReadAhead.limit(8*B,true,2,32L<<20)<=32L*1024*1024/5;
        int capped=ReadAhead.limit(8*B,false,2,512L<<20);
        assert capped<=48*1024*1024&&capped+B>48*1024*1024&&capped%B==0;
        Remote r=new Remote();r.stall=3;
        try(ReadAhead a=r.open(0)){
            assert r.blocked.await(2,TimeUnit.SECONDS);
            assert a.bufferedMs()>=5900;
            for(int k=0;k<8;k++){exact(a,k*32768,32768);Thread.sleep(250);}
            assert a.bufferedMs()>=3900&&r.reads==4&&a.waitedMs()==0;
            System.out.println("2 s stall, no decoder wait: "+a.stats());
            r.resume.countDown();
            a.prime(1000,()->false);
            assert a.available()>=3*B/2;
            exact(a,B,3*B+8);
        }
        r.check();
        r=new Remote();r.stall=1;
        ExecutorService pool=Executors.newSingleThreadExecutor();
        try(ReadAhead a=r.open(6*B)){
            assert r.blocked.await(2,TimeUnit.SECONDS);
            Future<?> backwards=pool.submit(()->{exact(a,2,2*B);return null;});
            for(int i=0;i<200&&a.available()!=0;i++)Thread.sleep(5);
            assert a.available()==0;
            Thread.sleep(25);
            assert a.waitedMs()>=20;
            r.resume.countDown();backwards.get(2,TimeUnit.SECONDS);
            exact(a,2*B+55,123);
            exact(a,data.length-407,407);
            assert a.read(new byte[8],data.length,8)==0;
        }
        r.check();
        r=new Remote();r.stall=0;
        try(ReadAhead slow=r.open(0)){
            assert r.blocked.await(2,TimeUnit.SECONDS);
            assert slow.read(new byte[8],0,8,35)==ReadAhead.PENDING;
            assert slow.waitedMs()>=30&&slow.available()==0;
            r.resume.countDown();
            exact(slow,0,B+28);
        }
        r.check();
        r=new Remote();r.stall=0;
        ReadAhead stop=r.open(0);
        assert r.blocked.await(2,TimeUnit.SECONDS);
        Future<Boolean> cancelled=pool.submit(()->{
            try{stop.read(new byte[8],0,8);return false;}catch(IOException expected){return true;}
        });
        stop.prime(20,()->false);
        java.util.concurrent.atomic.AtomicBoolean seek=new java.util.concurrent.atomic.AtomicBoolean();
        Thread supersede=new Thread(()->{
            try{Thread.sleep(30);}catch(InterruptedException ignored){}
            seek.set(true);
        });
        supersede.start();
        long startNanos=System.nanoTime();
        stop.prime(2500,seek::get);
        assert seek.get()&&System.nanoTime()-startNanos<TimeUnit.SECONDS.toNanos(1);
        stop.close();stop.close();
        assert cancelled.get(1,TimeUnit.SECONDS)&&r.closes==0;
        r.resume.countDown();r.check();pool.shutdown();
        r=new Remote();r.chunk=33003;r.failures=1;
        try(ReadAhead a=r.open(-1)){
            Random rng=new Random(7);
            for(int i=0;i<80;i++){
                int start=rng.nextInt(data.length);
                exact(a,start,Math.min(data.length-start,1+rng.nextInt(B*2)));
            }
            assert a.retryCount()==1&&a.recoveryCount()==1&&r.reopens==1;
        }
        r.check();
        r=new Remote();r.failures=4;
        try(ReadAhead a=r.open(0)){
            try{exact(a,0,1);throw new AssertionError();}catch(IOException expected){}
            assert a.retryCount()==3&&a.recoveryCount()==0&&r.reopens==3;
            exact(a,100,33);
        }
        r.check();
        r=new Remote();r.stall=3;
        try(ReadAhead a=r.open(0)){
            assert r.blocked.await(2,TimeUnit.SECONDS);
            r.failures=4;r.resume.countDown();
            for(int i=0;i<1200&&a.recoveryCount()==0;i++)Thread.sleep(10);
            assert a.recoveryCount()==1&&a.retryCount()==4;
            exact(a,0,B*4);
        }
        r.check();
        r=new Remote();r.failures=1;r.replaced=true;
        try(ReadAhead a=r.open(0)){
            try{exact(a,0,1);throw new AssertionError();}catch(ReadAhead.Permanent expected){}
            assert a.retryCount()==1&&a.recoveryCount()==0&&r.reads==1;
        }
        r.check();
        r=new Remote();r.failures=4;
        ReadAhead cancel=r.open(0);
        for(int i=0;i<100&&!cancel.reconnecting();i++)Thread.sleep(2);
        assert cancel.reconnecting();
        cancel.close();r.check();assert r.reopens==0;
        assert ReadAhead.budget(256L<<20,40L<<20,true)==40L<<20;
        assert ReadAhead.budget(128L<<20,108L<<20,false)==20L<<20;
        r=new Remote();r.stall=12;
        try(ReadAhead a=r.open(0)){
            assert r.blocked.await(2,TimeUnit.SECONDS);
            assert a.available()==12*B;
            exact(a,0,39);
            a.trim();
            assert a.available()==8*B-39&&a.maxBytes()==8*B;
            r.resume.countDown();
            exact(a,39,data.length-39);
        }
        r.check();
        long total=0;
        for(int i=0;i<120;i++){
            r=new Remote();
            try(ReadAhead a=r.open(0)){
                if(i%2==0)a.trim();
                for(int j=0;j<20;j++){
                    int span=256*1024; // Exercise reads that straddle producer blocks.
                    int at=(i*4567+j*375113)%(data.length-span);
                    exact(a,at,span);total+=span;
                }
            }
            r.check();
        }
        System.out.println("PASS: reconnect limits, replacement, cancellation, trim, 120 tracks / 2400 seeks / "+(total>>20)+" MiB");
        for(String text:new String[]{"美しき音楽","月光之曲","静かな森"}){
            for(String enc:new String[]{"GB18030","UTF-8"}){
                String broken=new String(text.getBytes(enc),StandardCharsets.ISO_8859_1);
                assert TagText.repair(broken,"track.mp3").equals(text):text;
            }
        }
        for(String text:new String[]{"Björk","Été à Noël","Mötley Crüe","夏天","café","日本語","Sigur Rós"})
            assert text.equals(TagText.repair(text,"song.mp3"));
        System.out.println("PASS: buffering, caps, seek during I/O, EOF, cancel, retry, partial reads, MP3 tags");
    }
}
'''
with TemporaryDirectory() as tmp:
    source = Path(tmp)/'StreamTest.java'
    source.write_text(test, encoding='utf-8')
    subprocess.run(['javac','-encoding','UTF-8','-d',tmp,source,root/'src/ReadAhead.java',
                    root/'src/TagText.java',root/'src/OfflineFile.java'], check=True)
    subprocess.run(['java','-Xmx48m','-ea','-cp',tmp,'net.lumadsd.tv.StreamTest'], check=True, timeout=90)
