package net.lumadsd.tv;

import java.io.*;
import java.util.ArrayDeque;
import java.util.concurrent.TimeUnit;

/** One SMB reader owns all I/O after probing. Only the decoder consumes queued source bytes. */
final class ReadAhead implements Closeable {
    interface Source extends Closeable {
        int read(byte[] dst,long position,int length) throws IOException;
    }
    static final int BLOCK=256*1024;
    static final int MIB=1024*1024;
    private static final class Block {
        final byte[] bytes=new byte[BLOCK];
        int start,end;
    }
    private final Source source;
    private final long size;
    private final ArrayDeque<Block> queue=new ArrayDeque<>(),spare=new ArrayDeque<>();
    final int capacity;
    final long bytesPerSecond;
    private long position=-1,generation;
    private int buffered;
    private boolean closed;
    private IOException error;
    private long since,lastMs,peakMs,waitingSince,waitNanos;
    private int retries;

    static int limit(long bps,boolean dsd,int mode,long heap){
        int seconds=mode==0?10:mode==2?60:30;
        if(dsd)seconds/=2;
        long ceiling=Math.min(mode==0?8L*MIB:48L*MIB,heap/5);
        long target=Math.min(ceiling,Math.max(2L*BLOCK,bps*seconds));
        return Math.max(2,(int)Math.min(ceiling/BLOCK,(target+BLOCK-1)/BLOCK))*BLOCK;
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
                    block=spare.pollFirst();
                    if(block==null)block=new Block();
                    since=System.nanoTime();
                }
                int want=(int)Math.min(BLOCK,size-at);
                IOException failure=null;
                int count=0;
                for(int attempt=0;attempt<2;attempt++){
                    try{
                        count=source.read(block.bytes,at,want);
                        if(count<=0||count>want)throw new EOFException("Incomplete SMB read");
                        failure=null;break;
                    }catch(IOException ex){
                        failure=ex;
                        if(attempt==0)synchronized(this){
                            if(closed||epoch!=generation)break;
                            retries++;
                        }
                    }
                }
                synchronized(this){
                    lastMs=TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-since);
                    peakMs=Math.max(peakMs,lastMs);since=0;
                    if(closed)return;
                    if(epoch!=generation){spare.addLast(block);continue;}
                    if(failure!=null){error=failure;spare.addLast(block);}
                    else{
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
    synchronized int read(byte[] dst,long at,int length) throws IOException{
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
                while(!closed&&buffered==0&&error==null)wait();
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
    synchronized void prime(long waitMs) throws InterruptedException{
        long deadline=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(waitMs);
        long wanted=Math.min(capacity,bytesPerSecond>0?3*bytesPerSecond:BLOCK);
        while(!closed&&position>=0&&error==null&&position+buffered<size&&buffered<wanted&&queue.size()<capacity/BLOCK){
            long left=deadline-System.nanoTime();
            if(left<=0)return;
            TimeUnit.NANOSECONDS.timedWait(this,left);
        }
    }
    synchronized int available(){return buffered;}
    synchronized long bufferedMs(){return bytesPerSecond==0?0:buffered*1000L/bytesPerSecond;}
    synchronized int retryCount(){return retries;}
    synchronized long waitedMs(){
        return TimeUnit.NANOSECONDS.toMillis(waitNanos+(waitingSince==0?0:System.nanoTime()-waitingSince));
    }
    synchronized String stats(){
        long current=since==0?lastMs:TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-since);
        return String.format(java.util.Locale.ROOT,"SMB 预读    %.1f / %.1f MiB%s\n%s %d ms    峰值 %d ms    重试 %d\n解码等数据累计    %d ms",
                buffered/(double)MIB,capacity/(double)MIB,
                bytesPerSecond>0?"  ·  约 "+bufferedMs()/1000+" 秒":"",
                since==0?"上次读取":"正在读取",current,Math.max(current,peakMs),retries,waitedMs());
    }
    public synchronized void close(){
        closed=true;queue.clear();spare.clear();buffered=0;notifyAll();
    }
}
