package net.lumadsd.tv;

import java.nio.ByteBuffer;

/** Pack 16 successive MSB-first DSD samples into each little-endian 24-bit DoP word. */
final class Dop {
    final int channels;
    final byte[] pending;
    int marker=5;
    boolean half;
    Dop(int channels){this.channels=channels;pending=new byte[channels];}
    ByteBuffer pack(ByteBuffer data,int skip,boolean planar,boolean lsb){
        int count=data.remaining()/channels;
        ByteBuffer out=ByteBuffer.allocateDirect((count+(half?1:0))/2*channels*3);
        for(int i=skip*2;i<count;i++){
            for(int c=0;c<channels;c++){
                byte b=data.get(planar?c*count+i:i*channels+c);
                if(lsb)b=(byte)(Integer.reverse(b&255)>>>24);
                if(!half)pending[c]=b;
                else out.put(b).put(pending[c]).put((byte)marker);
            }
            if(half)marker^=255;
            half=!half;
        }
        out.flip();return out;
    }
}
