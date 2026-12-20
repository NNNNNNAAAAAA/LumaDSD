package net.lumadsd.tv;

import java.io.*;
import java.util.ArrayDeque;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/** One SMB reader owns all I/O after probing. Only the decoder consumes queued source bytes. */
final class ReadAhead implements Closeable {
    interface Source extends Closeable {
        int read(byte[] dst,long position,int length) throws IOException;
        void reopen() throws IOException;
        default boolean refreshStream(){return false;}
    }
    static final class Permanent extends IOException {
        final boolean reset;
        Permanent(String reason){this(reason,true);}
        Permanent(String reason,boolean reset){super(reason);this.reset=reset;}
    }
    private static final int[] DELAYS={250,1000,2500,3000,3500,4000,4000,4000,4000};
    // jcifs-ng reserves protocol overhead under the 64 KiB limit. Four
    // 63 KiB payloads avoid a fifth tiny request on the common SMB2 path.
    static final int BLOCK=4*63*1024;
    static final int MIB=1024*1024;
    private static final class Block {
        final byte[] bytes=new byte[BLOCK];
        int start,end;
    }
    private final Source source;
    private final long size;
    private final ArrayDeque<Block> queue=new ArrayDeque<>(),spare=new ArrayDeque<>();
    private int capacity;
    final long bytesPerSecond;
    private long position=-1,generation;
    private int buffered;
    private boolean closed;
    private IOException error;
    private long since,lastMs,peakMs,waitingSince,waitNanos;
    private int retries,recoveries;
    private boolean reconnecting;
    private boolean refreshRequested,refreshed;
    private long transferBytes,transferNanos;

    static int limit(long bps,boolean dsd,int mode,long heap){
        int seconds=mode==0?10:mode==2?60:30;
        if(dsd)seconds/=2;
        long ceiling=Math.min(mode==0?8L*MIB:48L*MIB,heap/5);
        long target=Math.min(ceiling,Math.max(2L*BLOCK,bps*seconds));
        return Math.max(2,(int)Math.min(ceiling/BLOCK,(target+BLOCK-1)/BLOCK))*BLOCK;
    }
    // Keep at least two blocks and leave room for decoding, artwork and UI allocations.
    static long budget(long max,long used,boolean lowRam){
        long headroom=Math.max(0,max-used);
        return Math.min(lowRam?40L*MIB:max,headroom);
    }
    synchronized void trim(){
        capacity=Math.min(capacity,2*MIB/BLOCK*BLOCK);
        spare.clear();
        if(queue.size()>capacity/BLOCK){
            generation++;
            while(queue.size()>capacity/BLOCK){
                Block tail=queue.removeLast();
                buffered-=tail.end-tail.start;
            }
        }
        notifyAll();
    }
    private synchronized boolean retry(long epoch,int attempt)throws InterruptedException{
        // A server restart can outlast the first retries. Use queued audio for extra attempts.
        if(attempt>3&&(buffered==0||System.nanoTime()-since>=TimeUnit.SECONDS.toNanos(30)))return false;
        int delay=DELAYS[attempt-1];
        if(attempt>3&&bytesPerSecond>0)delay=(int)Math.min(delay,Math.max(250,bufferedMs()/2));
        reconnecting=true;
        long end=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(delay);
        while(!closed&&epoch==generation){
            long left=end-System.nanoTime();
            if(left<=0){retries++;return true;}
            TimeUnit.NANOSECONDS.timedWait(this,left);
        }
        return false;
    }
    ReadAhead(Source source,long size,long durationMs,boolean dsd,int mode,long heap,long first){
        this.source=source;
        this.size=size;
        bytesPerSecond=durationMs>0?Math.max(1,(long)(size*1000.0/durationMs)):0;
        capacity=limit(bytesPerSecond==0?256*1024:bytesPerSecond,dsd,mode,heap);
        position=first;
        Thread worker=new Thread(this::produce,"Luma-SMB");
        worker.setDaemon(true);
        worker.start();
    }
    private void produce(){
        try{
            while(true){
                long at,epoch;
                Block block;
                synchronized(this){
                    while(!closed&&(position<0||error!=null||queue.size()>=capacity/BLOCK||position+buffered>=size))wait();
                    if(closed)return;
                    at=position+buffered;epoch=generation;
                    if(refreshRequested){
                        refreshRequested=false;
                        if(!refreshed)refreshed=source.refreshStream();
                    }
                    block=spare.pollFirst();
                    if(block==null)block=new Block();
                    since=System.nanoTime();
                }
                int want=(int)Math.min(BLOCK,size-at);
                IOException failure=null;
                int count=0;
                for(int attempt=0;attempt<=DELAYS.length;attempt++){
                    try{
                        if(attempt>0){
                            if(!retry(epoch,attempt))break;
                            source.reopen();
                            synchronized(this){if(closed||epoch!=generation)break;}
                        }
                        count=source.read(block.bytes,at,want);
                        if(count<=0||count>want)throw new EOFException("Incomplete SMB read");
                        failure=null;break;
                    }catch(IOException ex){
                        failure=ex;
                        if(ex instanceof Permanent)break;
                    }
                }
                synchronized(this){
                    long elapsed=System.nanoTime()-since;
                    lastMs=TimeUnit.NANOSECONDS.toMillis(elapsed);
                    peakMs=Math.max(peakMs,lastMs);since=0;
                    if(reconnecting&&failure==null)recoveries++;
                    reconnecting=false;
                    if(closed)return;
                    if(epoch!=generation||queue.size()>=capacity/BLOCK)continue;
                    if(failure!=null){error=failure;spare.addLast(block);}
                    else{
                        transferBytes+=count;transferNanos+=elapsed;
                        block.start=0;block.end=count;
                        queue.addLast(block);buffered+=count;
                    }
                    notifyAll();
                }
            }
        }catch(InterruptedException|RuntimeException ex){
            synchronized(this){closed=true;error=new IOException(ex);notifyAll();}
        }finally{
            try{source.close();}catch(IOException ignored){}
        }
    }
    private void discard(){
        while(!queue.isEmpty())spare.addLast(queue.removeFirst());
        buffered=0;generation++;error=null;
    }
    static final int PENDING=-1;
    int read(byte[] dst,long at,int length) throws IOException{
        return read(dst,at,length,0);
    }
    // Let the decoder pause a nearly empty output before a long network stall.
    // PENDING never consumes data. The caller resumes the same read without a timeout.
    synchronized int read(byte[] dst,long at,int length,long waitMs) throws IOException{
        if(closed)throw new IOException("SMB reader closed");
        if(at<0||length<0||length>dst.length)throw new IOException("Invalid read");
        if(length==0||at>=size)return 0;
        if(at!=position){
            if(at>position&&at-position<=buffered)consume(null,(int)(at-position));
            else{discard();position=at;}
            notifyAll();
        }
        if(!closed&&buffered==0&&error==null){
            waitingSince=System.nanoTime();
            try{
                while(!closed&&buffered==0&&error==null){
                    if(waitMs<=0)wait();
                    else{
                        long left=TimeUnit.MILLISECONDS.toNanos(waitMs)-(System.nanoTime()-waitingSince);
                        if(left<=0)return PENDING;
                        TimeUnit.NANOSECONDS.timedWait(this,left);
                    }
                }
            }catch(InterruptedException ex){throw new InterruptedIOException();}
            finally{waitNanos+=System.nanoTime()-waitingSince;waitingSince=0;}
        }
        if(closed)throw new IOException("SMB reader closed");
        if(buffered==0)throw error;
        int n=Math.min(length,buffered);
        consume(dst,n);
        notifyAll();
        return n;
    }
    private void consume(byte[] dst,int n){
        for(int i=0;i<n;){
            Block b=queue.getFirst();
            int amount=Math.min(n-i,b.end-b.start);
            if(dst!=null)System.arraycopy(b.bytes,b.start,dst,i,amount);
            i+=amount;b.start+=amount;
            if(b.start==b.end)spare.addLast(queue.removeFirst());
        }
        position+=n;buffered-=n;
    }
    // Start promptly on a slow share. Short songs and the end of a file need no extra wait.
    synchronized void prime(long waitMs,BooleanSupplier superseded) throws InterruptedException{
        prime(3,waitMs,superseded);
    }
    // Online files can be well below 1 MiB/s even at 192 kHz. A short
    // fixed timeout would repeatedly restart after only a second of audio.
    void primeOnline(int stalls,boolean high,BooleanSupplier superseded) throws InterruptedException{
        int seconds=stalls==0?(high?6:3):stalls==1?8:stalls==2?15:25;
        long timeout=stalls==0?(high?4000:1500):stalls==1?6500:stalls==2?12000:18000;
        prime(seconds,timeout,superseded);
    }
    synchronized void stalled(int count){
        if(count==2&&!refreshed)refreshRequested=true;
    }
    private synchronized void prime(int seconds,long waitMs,BooleanSupplier superseded) throws InterruptedException{
        long deadline=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(waitMs);
        long wanted=Math.min(capacity,bytesPerSecond>0?seconds*bytesPerSecond:BLOCK);
        while(!closed&&position>=0&&error==null&&position+buffered<size&&buffered<wanted&&queue.size()<capacity/BLOCK){
            long left=deadline-System.nanoTime();
            if(left<=0||superseded.getAsBoolean())return;
            TimeUnit.NANOSECONDS.timedWait(this,Math.min(left,TimeUnit.MILLISECONDS.toNanos(40)));
        }
    }
    synchronized int available(){return buffered;}
    synchronized long bufferedMs(){return bytesPerSecond==0?0:buffered*1000L/bytesPerSecond;}
    synchronized int retryCount(){return retries;}
    synchronized int recoveryCount(){return recoveries;}
    synchronized boolean reconnecting(){return reconnecting&&!closed;}
    synchronized int maxBytes(){return capacity;}
    synchronized long waitedMs(){
        return TimeUnit.NANOSECONDS.toMillis(waitNanos+(waitingSince==0?0:System.nanoTime()-waitingSince));
    }
    synchronized String onlineStats(){
        long elapsed=transferNanos+(since==0?0:System.nanoTime()-since);
        long speed=elapsed==0?0:(long)(transferBytes*1e9/elapsed);
        return stats().replace("SMB","在线")+"\n平均读取 / 曲目均需    "+speed/1024+" / "+bytesPerSecond/1024+
            " KiB/s"+(refreshed?" · 已重建请求":"");
    }
    synchronized String stats(){
        long current=since==0?lastMs:TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-since);
        return String.format(java.util.Locale.ROOT,"SMB 预读    %.1f / %.1f MiB%s\n%s %d ms    峰值 %d ms\n解码等数据累计    %d ms    重连 %d / %d",
                buffered/(double)MIB,capacity/(double)MIB,
                bytesPerSecond>0?"  ·  约 "+bufferedMs()/1000+" 秒":"",
                reconnecting()?"正在重连":since==0?"上次读取":"正在读取",current,Math.max(current,peakMs),waitedMs(),recoveries,retries);
    }
    public synchronized void close(){
        closed=true;queue.clear();spare.clear();buffered=0;notifyAll();
    }
}
