package net.lumadsd.tv;

import java.nio.*;
import java.util.Base64;

/** Streaming 8 kHz, 20 ms hop. The model sees 100 ms of context on each side. */
final class VoiceNet {
    interface Listener {void frame(long ms,float attack,float voice);}
    private static final int[] BANDS={3,5,7,9,11,13,15,17,19,21,24,27,30,34,38,43,48,54,61,69,78,88,99,112,128};
    private static final float[] WINDOW=new float[256],COS=new float[128],SIN=new float[128];
    private static final float[][] W1,W2,W3;
    static {
        ByteBuffer b=ByteBuffer.wrap(Base64.getDecoder().decode(VoiceWeights.DATA)).order(ByteOrder.LITTLE_ENDIAN);
        W1=weights(b,288,32);W2=weights(b,32,16);W3=weights(b,16,2);
        for(int i=0;i<256;i++)WINDOW[i]=(float)(.5-.5*Math.cos(2*Math.PI*i/255));
        for(int i=0;i<128;i++){
            COS[i]=(float)Math.cos(-2*Math.PI*i/256);
            SIN[i]=(float)Math.sin(-2*Math.PI*i/256);
        }
    }
    private static float[][] weights(ByteBuffer b,int inputs,int rows){
        float[][] matrix=new float[rows][inputs+1];
        float[] scale=new float[rows];
        for(int i=0;i<rows;i++){scale[i]=b.getFloat();matrix[i][inputs]=b.getFloat();}
        for(int i=0;i<rows;i++)for(int j=0;j<inputs;j++)matrix[i][j]=scale[i]*b.get();
        return matrix;
    }
    private static void layer(float[] input,float[][] w,float[] out,boolean last){
        for(int i=0;i<w.length;i++){
            float[] row=w[i];float sum=row[input.length];
            for(int j=0;j<input.length;j++)sum+=input[j]*row[j];
            out[i]=last?(float)(1/(1+Math.exp(-sum))):Math.max(0,sum);
        }
    }
    private final float[] samples=new float[256],real=new float[256],imag=new float[256];
    private final float[][] history=new float[11][24];
    private final float[] input=new float[288],h1=new float[32],h2=new float[16],output=new float[2];
    private final Listener listener;
    private int count,phase,averaged,frames;
    private float sum;
    private long start;
    VoiceNet(Listener listener){this.listener=listener;}
    void reset(long ms){start=ms;count=phase=averaged=frames=0;sum=0;}
    void accept(ByteBuffer pcm,int rate,int stride,int bits){
        int width=bits==0?4:bits/8;
        int channels=stride/width;
        int end=pcm.limit()-stride;
        for(int p=pcm.position();p<=end;p+=stride){
            float v=read(pcm,p,bits);
            if(channels>1)v=(v+read(pcm,p+width,bits))*.5f;
            if(channels>=6)v=v*.4f+read(pcm,p+2*width,bits)*.6f;
            sum+=v;averaged++;
            phase+=8000;
            if(phase<rate)continue;
            phase-=rate;
            samples[count++]=Float.isFinite(sum)?Math.max(-1,Math.min(1,sum/averaged)):0;
            averaged=0;sum=0;
            if(count==256){
                analyze();
                System.arraycopy(samples,160,samples,0,96);count=96;
            }
        }
    }
    private static float read(ByteBuffer b,int p,int bits){
        switch(bits){
            case 16:return b.getShort(p)/32768f;
            case 24:return b.getShort(p+1)/32768f;
            case 32:return b.getInt(p)/2147483648f;
            default:return b.getFloat(p);
        }
    }
    private void analyze(){
        for(int i=0;i<256;i++){
            real[Integer.reverse(i)>>>24]=samples[i]*WINDOW[i];imag[i]=0;
        }
        for(int half=1;half<256;half*=2){
            for(int p=0;p<256;p+=half*2)for(int j=0;j<half;j++){
                int k=j*128/half,a=p+j,b=a+half;
                float r=real[b]*COS[k]-imag[b]*SIN[k],im=real[b]*SIN[k]+imag[b]*COS[k];
                real[b]=real[a]-r;imag[b]=imag[a]-im;
                real[a]+=r;imag[a]+=im;
            }
        }
        float[] row=history[frames%11];
        for(int i=0;i<24;i++){
            float energy=0;
            for(int j=BANDS[i];j<BANDS[i+1];j++)energy+=real[j]*real[j]+imag[j]*imag[j];
            row[i]=(float)Math.log(energy/(BANDS[i+1]-BANDS[i])+1e-8);
        }
        if(++frames<11)return;
        float[] middle=history[(frames+5)%11];
        float mean=0;
        for(float v:middle)mean+=v/24;
        for(int i=0;i<24;i++){
            float avg=0;
            for(float[] h:history)avg+=h[i]/11;
            for(int j=0;j<11;j++)input[j*24+i]=clip((history[(frames+j)%11][i]-avg)*.35f);
            input[264+i]=clip((middle[i]-mean)*.2f);
        }
        layer(input,W1,h1,false);layer(h1,W2,h2,false);layer(h2,W3,output,true);
        listener.frame(start+16+(frames-6)*20L,output[0],output[1]);
    }
    private static float clip(float x){return Math.max(-4,Math.min(4,x));}
}