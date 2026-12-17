package net.lumadsd.tv;

import java.io.*;
import java.util.function.*;

/** Stage a finite stream. The caller publishes it only after validating the result. */
final class OfflineFile {
    static final class Problem extends IOException {
        Problem(String message){super(message);}
    }
    static String extension(byte[] b,int n){
        if(n<12)return "audio";
        String s=new String(b,0,12,java.nio.charset.StandardCharsets.ISO_8859_1);
        if(s.startsWith("fLaC"))return "flac";
        if(s.startsWith("ftyp",4))return "m4a";
        if(s.startsWith("OggS"))return "ogg";
        if(s.startsWith("DSD "))return "dsf";
        if(s.startsWith("FRM8"))return "dff";
        if(s.startsWith("MAC "))return "ape";
        if(s.startsWith("tBaK"))return "tak";
        if(s.startsWith("wvpk"))return "wv";
        if(s.startsWith("RIFF")&&s.endsWith("WAVE"))return "wav";
        if(s.startsWith("FORM"))return "aiff";
        if((b[0]&255)==255&&(b[1]&246)==240)return "aac";
        if(s.startsWith("ID3")||((b[0]&255)==255&&(b[1]&224)==224))return "mp3";
        return "audio";
    }
    static String write(ReadAhead.Source in,long size,File part,BooleanSupplier cancelled,
                        IntConsumer progress)throws IOException{
        if(size<=0)throw new Problem("无法确定文件大小，暂不支持下载直播或未知长度的音频");
        if(part.getParentFile().getUsableSpace()<size)throw new Problem("本机剩余空间不足");
        byte[] block=new byte[262144];
        String ext="audio";
        try(FileOutputStream stream=new FileOutputStream(part)){
            for(long at=0;at<size;){
                if(cancelled.getAsBoolean())throw new InterruptedIOException();
                int want=(int)Math.min(size-at,block.length);
                int n=in.read(block,at,want);
                if(n<=0||n>want)throw new EOFException();
                if(at==0)ext=extension(block,n);
                stream.write(block,0,n);at+=n;
                progress.accept((int)(100.0*at/size));
            }
            stream.getFD().sync();
        }
        if(cancelled.getAsBoolean())throw new InterruptedIOException();
        if(part.length()!=size)throw new EOFException();
        return ext;
    }
}
