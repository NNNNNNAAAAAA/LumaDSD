// A seekable, read-only AVIOContext. Java owns the SMB handle and the AudioTrack.
#include <jni.h>
#include <libavcodec/avcodec.h>
#include <libavformat/avformat.h>
#include <libswresample/swresample.h>
#include <libavutil/opt.h>
#include <libavutil/samplefmt.h>
#include <libavutil/tx.h>
#include <math.h>
#include <limits.h>
#include <errno.h>
#include <string.h>

// Stereo only, after resampling to 48 kHz. Keep the main stage undelayed.
// Each decoder owns its delay line, including during pre-open and handoff.
typedef struct {
    float delay[4096],low,band,midPower,sidePower;
    float center,rear,space;
    unsigned cursor;
    int running;
} Surround;
static int16_t sample16(float x){
    if(x>=32767)return 32767;
    if(x<=-32768)return -32768;
    return (int16_t)(x+(x<0?-.5f:.5f));
}
static void expand_stereo(Surround *s,int16_t *p,int frames,int controls){
    // The disabled path leaves the original samples byte-identical.
    if(!controls&&!s->running)return;
    float center=(controls&255)*.0085f,rear=((controls>>8)&255)*.0065f;
    float space=((controls>>16)&255)*.01f;
    s->running=1;
    for(int i=0;i<frames;i++,p+=6){
        // Smooth changes over ~10 ms. Never change delay lengths while playing.
        s->center+=(center-s->center)*.00208f;
        s->rear+=(rear-s->rear)*.00208f;
        s->space+=(space-s->space)*.00208f;
        if(!controls&&s->center<.00001f&&s->rear<.00001f){
            memset(s,0,sizeof(*s));
            return;
        }
        float mid=(p[0]+p[1])*.5f,side=(p[0]-p[1])*.5f;
        // Estimate positive L/R correlation. A hard-panned or opposite-phase
        // signal should not be steered into the center speaker.
        s->midPower+=(mid*mid-s->midPower)*.0007f;
        s->sidePower+=(side*side-s->sidePower)*.0007f;
        float shared=s->midPower-s->sidePower;
        float c=shared>0?mid*s->center*shared/(s->midPower+s->sidePower+1.f):0;
        p[0]=sample16(p[0]-.70710678f*c);
        p[1]=sample16(p[1]-.70710678f*c);
        p[2]=sample16(c);
        // LFE stays silent. Suppress bass and bright transients in the rear
        // feed, then crossfade between short and diffuse reflection patterns.
        s->low+=(side-s->low)*.016f;
        s->band+=(side-s->low-s->band)*.62f;
        unsigned n=s->cursor++;
        s->delay[n&4095]=s->band;
        float earlyL=s->delay[(n-576)&4095],earlyR=s->delay[(n-769)&4095];
        float lateL=.60f*s->delay[(n-1153)&4095]-.25f*s->delay[(n-1931)&4095]+.15f*s->delay[(n-3023)&4095];
        float lateR=.60f*s->delay[(n-1399)&4095]+.25f*s->delay[(n-2213)&4095]-.15f*s->delay[(n-3263)&4095];
        p[4]=sample16(s->rear*(earlyL+s->space*(lateL-earlyL)));
        p[5]=sample16(-s->rear*(earlyR+s->space*(lateR-earlyR)));
    }
}

// Analyze mid and side in one complex FFT. A bin present on just one side
// has equal mid/side energy and passes unchanged. Keep bass below 70 Hz.
typedef struct {
    AVTXContext *forward,*inverse;
    av_tx_fn fft,ifft;
    AVComplexFloat *ring,*output,*time,*freq;
    float *window;
    int length,pos,filled;
    float bin;
} VocalBands;
static void bands_free(VocalBands *s){
    if(!s)return;
    av_tx_uninit(&s->forward);
    av_tx_uninit(&s->inverse);
    av_free(s->ring);av_free(s);
}
static VocalBands *bands_open(int rate){
    int n=1024;
    while(rate>n*48)n*=2;
    VocalBands *s=av_mallocz(sizeof(*s));
    if(!s)return NULL;
    s->length=n;s->bin=(float)rate/n;
    s->ring=av_calloc(n,4*sizeof(AVComplexFloat)+sizeof(float));
    if(!s->ring||av_tx_init(&s->forward,&s->fft,AV_TX_FLOAT_FFT,0,n,NULL,0)<0||
       av_tx_init(&s->inverse,&s->ifft,AV_TX_FLOAT_FFT,1,n,NULL,0)<0){
        bands_free(s);return NULL;
    }
    s->output=s->ring+n;s->time=s->output+n;s->freq=s->time+n;
    s->window=(float*)(s->freq+n);
    for(int i=0;i<n;i++)s->window[i]=.5f-.5f*cosf(6.28318530718f*i/n);
    return s;
}
static void bands_frame(VocalBands *s){
    int n=s->length;
    for(int i=0;i<n;i++){
        AVComplexFloat x=s->ring[(i+s->pos)&(n-1)];
        s->time[i]=(AVComplexFloat){x.re*s->window[i],x.im*s->window[i]};
    }
    s->fft(s->forward,s->freq,s->time,sizeof(AVComplexFloat));
    for(int k=1;k<=n/2;k++){
        AVComplexFloat a=s->freq[k],b=s->freq[n-k];
        float mr=(a.re+b.re)*.5f,mi=(a.im-b.im)*.5f;
        float sr=(a.im+b.im)*.5f,si=(b.re-a.re)*.5f;
        float m=mr*mr+mi*mi,d=sr*sr+si*si;
        float spread=FFMIN(1.f,2.f*d/(m+d+1e-14f));
        float band=av_clipf((k*s->bin-70.f)/65.f,0.f,1.f);
        // Attenuate side spill as well when the center dominates. A soft
        // mask and 75% overlap avoid a hard gate on individual syllables.
        float center=1.f-band*.995f*(1.f-spread*spread*spread);
        float side=1.f-band*.90f*(1.f-spread);
        mr*=center;mi*=center;sr*=side;si*=side;
        s->freq[k]=(AVComplexFloat){mr-si,mi+sr};
        s->freq[n-k]=(AVComplexFloat){mr+si,sr-mi};
    }
    s->ifft(s->inverse,s->time,s->freq,sizeof(AVComplexFloat));
    for(int i=0;i<n;i++){
        AVComplexFloat *z=&s->output[(s->pos+i)&(n-1)];
        float w=s->window[i]*(2.f/(3*n));
        z->re+=s->time[i].re*w;z->im+=s->time[i].im*w;
    }
}
// Keep the low-cost RC6 path as a fallback if FFT allocation fails.
typedef struct {
    float low,high,wet,bass,treble,ramp;
    int bits,rate,tried;
    VocalBands *bands;
} VocalCut;
static void reset_vocal(VocalCut *v){
    v->low=v->high=v->wet=0;
    if(v->bands){
        v->bands->pos=v->bands->filled=0;
        memset(v->bands->ring,0,2*v->bands->length*sizeof(AVComplexFloat));
    }
}
static void reduce_vocal(VocalCut *v,void *data,int frames,int enabled){
    if(!enabled&&!v->wet){
        if(v->bands&&v->bands->filled)reset_vocal(v);
        return;
    }
    if(!v->tried){v->tried=1;v->bands=bands_open(v->rate);}
    VocalBands *s=v->bands;
    for(int i=0;i<frames;i++,data=(uint8_t*)data+(v->bits==16?4:8)){
        float l,r;
        if(!v->bits){l=((float*)data)[0];r=((float*)data)[1];}
        else if(v->bits==16){l=((int16_t*)data)[0]/32768.f;r=((int16_t*)data)[1]/32768.f;}
        else {l=((int32_t*)data)[0]/2147483648.f;r=((int32_t*)data)[1]/2147483648.f;}
        float mid=(l+r)*.5f;
        float targetL,targetR;
        if(s){
            int i=s->pos;
            AVComplexFloat y=s->output[i];
            s->output[i]=(AVComplexFloat){0,0};
            s->ring[i]=(AVComplexFloat){mid,(l-r)*.5f};
            s->pos=(i+1)&(s->length-1);
            if(!(s->pos%(s->length/4)))bands_frame(s);
            if(s->filled<s->length){s->filled++;continue;}
            targetL=y.re+y.im;targetR=y.re-y.im;
        }else{
            v->low+=v->bass*(mid-v->low);
            v->high+=v->treble*(mid-v->high);
            float shared=(v->high-v->low)*.94f;
            targetL=l-shared;targetR=r-shared;
        }
        v->wet+=enabled?v->ramp:-v->ramp;
        if(v->wet>1)v->wet=1;
        if(v->wet<=0){reset_vocal(v);return;}
        l=av_clipf(l+v->wet*(targetL-l),-1.f,1.f);
        r=av_clipf(r+v->wet*(targetR-r),-1.f,1.f);
        if(!v->bits){((float*)data)[0]=l;((float*)data)[1]=r;}
        else if(v->bits==16){
            ((int16_t*)data)[0]=sample16(l*32768.f);
            ((int16_t*)data)[1]=sample16(r*32768.f);
        }else{
            ((int32_t*)data)[0]=l>=1?INT32_MAX:(int32_t)(l*2147483648.f);
            ((int32_t*)data)[1]=r>=1?INT32_MAX:(int32_t)(r*2147483648.f);
        }
    }
}

typedef struct {
    JNIEnv *env;
    VocalCut cut;
    jfieldID vocal;
    jobject job;
    jmethodID read,write;
    jbyteArray array;
    int64_t size, offset;
    int channels, rendered, bytes, packed;
    int64_t skip;
    uint8_t *pcm;
    unsigned allocated;
    SwrContext *swr;
    Surround *surround;
    jmethodID controls;
    jfieldID peaks;
    int peak[6],measured;
} Audio;
static int pull(void *data,uint8_t *buf,int n) {
    Audio *a=data;
    JNIEnv *e=a->env;
    n=FFMIN(n,262144);
    if(a->size>=0&&a->offset>=a->size)return AVERROR_EOF;
    int count=(*e)->CallIntMethod(e,a->job,a->read,a->array,a->offset,n);
    if((*e)->ExceptionCheck(e)){(*e)->ExceptionClear(e);return AVERROR(EIO);}
    if(count<0)return AVERROR_EXIT;
    if(count==0)return AVERROR_EOF;
    (*e)->GetByteArrayRegion(e,a->array,0,count,(jbyte*)buf);
    a->offset+=count;
    return count;
}
static int64_t move(void *data,int64_t p,int whence){
    Audio *a=data;
    whence &= ~AVSEEK_FORCE;
    if(whence==AVSEEK_SIZE)return a->size;
    int64_t base=whence==SEEK_SET?0:whence==SEEK_CUR?a->offset:whence==SEEK_END?a->size:-1;
    if(base<0 || p < -base || p>INT64_MAX-base)return AVERROR(EINVAL);
    return a->offset=base+p;
}
static int send_pcm(Audio *a,AVFrame *f){
    int in=f?f->nb_samples:0;
    int count=swr_get_out_samples(a->swr,in);
    if(count<0 || count>4194304)return AVERROR_INVALIDDATA;
    if(!count)return 0;
    av_fast_malloc(&a->pcm,&a->allocated,(size_t)count*a->rendered*a->bytes);
    if(!a->pcm)return AVERROR(ENOMEM);
    int got=swr_convert(a->swr,&a->pcm,count,f?(const uint8_t**)f->extended_data:NULL,in);
    if(got<=0)return got;
    JNIEnv *e=a->env;
    int drop=(int)FFMIN(a->skip,got);
    a->skip-=drop;
    if(drop==got)return got;
    if(a->vocal){
        int enabled=(*e)->GetBooleanField(e,a->job,a->vocal);
        reduce_vocal(&a->cut,a->pcm+drop*2*a->bytes,got-drop,enabled);
    }
    // Keep stereo exactly on FL/FR and mono on C. Pad after resampling and
    // dithering so the other lanes remain digital silence, including after seek.
    if(a->rendered==6 && a->channels<=2){
        int16_t *src=(int16_t*)a->pcm;
        for(int i=got-1;i>=drop;--i){
            int16_t left=src[i*a->channels],right=a->channels==2?src[i*2+1]:0;
            int16_t *dst=src+i*6;
            dst[0]=a->channels==2?left:0;
            dst[1]=right;
            dst[2]=a->channels==1?left:0;
            dst[3]=dst[4]=dst[5]=0;
        }
    }
    uint8_t *start=a->pcm+drop*a->rendered*a->bytes;
    if(a->surround){
        int controls=(*e)->CallIntMethod(e,a->job,a->controls);
        if((*e)->ExceptionCheck(e))return AVERROR_EXIT;
        expand_stereo(a->surround,(int16_t*)start,got-drop,controls);
    }
    int samples=(got-drop)*a->rendered;
    // Measure the actual PCM submitted by Luma, not microphone or HDMI data.
    // Publish a single snapshot every half second, without retaining any audio.
    if(a->peaks){
        int16_t *p=(int16_t*)start;
        for(int i=0;i<samples;i+=a->rendered){
            for(int j=0;j<a->rendered;j++){
                int v=p[i+j];if(v<0)v=-v;
                if(v>a->peak[j])a->peak[j]=v;
            }
            if(++a->measured==24000){
                jlong levels=(jlong)a->rendered<<48;
                for(int j=0;j<a->rendered;j++){
                    levels|=(jlong)((a->peak[j]*100+32767)/32768)<<(8*j);
                    a->peak[j]=0;
                }
                (*e)->SetLongField(e,a->job,a->peaks,levels);
                a->measured=0;
            }
        }
    }
    // swr emits native little-endian S32. Android packed 24-bit takes the top three bytes.
    if(a->packed){
        for(int i=0;i<samples;i++){
            start[i*3]=start[i*4+1];
            start[i*3+1]=start[i*4+2];
            start[i*3+2]=start[i*4+3];
        }
    }
    jobject buffer=(*e)->NewDirectByteBuffer(e,start,samples*(a->packed?3:a->bytes));
    if(!buffer)return AVERROR(ENOMEM);
    int result=(*e)->CallIntMethod(e,a->job,a->write,buffer);
    (*e)->DeleteLocalRef(e,buffer);
    if((*e)->ExceptionCheck(e)){(*e)->ExceptionClear(e);return AVERROR(EIO);}
    return result?got:AVERROR_EXIT;
}
static void tags(JNIEnv *e,jobject job,jclass cls,AVDictionary *dict,int probe){
    const AVDictionaryEntry *tag=NULL;
    jmethodID put=(*e)->GetMethodID(e,cls,"tag","(I[B)V");
    while((tag=av_dict_iterate(dict,tag))){
        int k=!strcasecmp(tag->key,"title")?0:!strcasecmp(tag->key,"artist")?1:
            !strcasecmp(tag->key,"album")?2:!strcasecmp(tag->key,"genre")?3:
            (!strncasecmp(tag->key,"lyrics",6)||!strcasecmp(tag->key,"unsyncedlyrics"))?4:-1;
        if(k<0||(probe&&k==4))continue;
        size_t n=strlen(tag->value);
        if(!n||n>(k==4?1048576:4096))continue;
        jbyteArray bytes=(*e)->NewByteArray(e,(jsize)n);
        if(!bytes)return;
        (*e)->SetByteArrayRegion(e,bytes,0,(jsize)n,(const jbyte*)tag->value);
        (*e)->CallVoidMethod(e,job,put,k,bytes);
        (*e)->DeleteLocalRef(e,bytes);
        if((*e)->ExceptionCheck(e))return;
    }
}
JNIEXPORT jstring JNICALL Java_net_lumadsd_tv_Engine_stream(JNIEnv *e,jobject job,jlong size,jboolean probe){
    Audio a={.env=e,.job=job,.size=size};
    jclass cls=(*e)->GetObjectClass(e,job);
    a.read=(*e)->GetMethodID(e,cls,"read","([BJI)I");
    a.write=(*e)->GetMethodID(e,cls,"write","(Ljava/nio/ByteBuffer;)I");
    jmethodID open=(*e)->GetMethodID(e,cls,"output","(Ljava/lang/String;IIIJ[B)I");
    jmethodID jump=(*e)->GetMethodID(e,cls,"jump","()J");
    jmethodID moved=(*e)->GetMethodID(e,cls,"moved","(J)V");
    a.array=(*e)->NewByteArray(e,262144);
    int err=AVERROR(ENOMEM);
    AVFormatContext *fmt=avformat_alloc_context();
    AVCodecContext *dec=NULL;
    AVPacket *pkt=av_packet_alloc();
    AVFrame *frame=av_frame_alloc();
    AVChannelLayout layout={0};
    uint8_t *buffer=av_malloc(262144);
    AVIOContext *io=buffer?avio_alloc_context(buffer,262144,0,&a,pull,NULL,size<0?NULL:move):NULL;
    if(!io)av_free(buffer);
    if(!io||!fmt||!pkt||!frame||!a.array)goto done;
    fmt->pb=io;
    fmt->flags|=AVFMT_FLAG_CUSTOM_IO;
    fmt->probesize=2*1024*1024;
    fmt->max_analyze_duration=1500000;
    AVDictionary *opts=NULL;
    av_dict_set(&opts,"protocol_whitelist","",0);
    av_dict_set(&opts,"format_whitelist","dsf,iff,tak,flac,ape,wv,wav,aiff,mov,mp3,ogg,tta,aac,asf",0);
    err=avformat_open_input(&fmt,NULL,NULL,&opts);
    av_dict_free(&opts);
    if(err<0)goto done;
    tags(e,job,cls,fmt->metadata,probe);
    if(probe){
        for(unsigned i=0;i<fmt->nb_streams;i++){
            AVPacket *p=&fmt->streams[i]->attached_pic;
            if(p->size<=0||p->size>6*1024*1024)continue;
            jbyteArray image=(*e)->NewByteArray(e,p->size);
            if(image){
                (*e)->SetByteArrayRegion(e,image,0,p->size,(const jbyte*)p->data);
                (*e)->SetObjectField(e,job,(*e)->GetFieldID(e,cls,"picture","[B"),image);
            }
            break;
        }
        // Use the header already in memory. Do not fetch extra packets during a library scan.
        int audio=av_find_best_stream(fmt,AVMEDIA_TYPE_AUDIO,-1,-1,NULL,0);
        // Some demuxers leave rate and layout unset until decoding. The normal best-stream
        // selection may skip those streams even when they have complete header metadata.
        if(audio<0)for(unsigned i=0;i<fmt->nb_streams;i++){
            if(fmt->streams[i]->codecpar->codec_type==AVMEDIA_TYPE_AUDIO){audio=(int)i;break;}
        }
        if(audio>=0){
            AVStream *stream=fmt->streams[audio];
            AVCodecParameters *p=stream->codecpar;
            tags(e,job,cls,stream->metadata,1);
            int channels=p->ch_layout.nb_channels,hz=p->sample_rate;
            int bits=p->bits_per_raw_sample>0?p->bits_per_raw_sample:p->bits_per_coded_sample;
            // FLAC STREAMINFO has a 20-bit rate, 3-bit channel count and 5-bit depth at byte 10.
            if(p->codec_id==AV_CODEC_ID_FLAC&&p->extradata&&p->extradata_size==34){
                const uint8_t *b=p->extradata+10;
                hz=(b[0]<<12)|(b[1]<<4)|(b[2]>>4);
                channels=1+((b[2]>>1)&7);
                bits=1+(((b[2]&1)<<4)|(b[3]>>4));
            }
            jmethodID info=(*e)->GetMethodID(e,cls,"audioInfo","(III)V");
            if(info)(*e)->CallVoidMethod(e,job,info,channels,hz,bits);
        }
        err=0;goto done;
    }
    if((err=avformat_find_stream_info(fmt,NULL))<0)goto done;
    const AVCodec *codec=NULL;
    int idx=av_find_best_stream(fmt,AVMEDIA_TYPE_AUDIO,-1,-1,&codec,0);
    if(idx<0){err=idx;goto done;}
    AVStream *st=fmt->streams[idx];
    tags(e,job,cls,st->metadata,0);
    dec=avcodec_alloc_context3(codec);
    if(!dec){err=AVERROR(ENOMEM);goto done;}
    if((err=avcodec_parameters_to_context(dec,st->codecpar))<0)goto done;
    if((err=avcodec_open2(dec,codec,NULL))<0)goto done;
    a.channels=dec->ch_layout.nb_channels;
    if(a.channels<1||a.channels>8||dec->sample_rate<=0){err=AVERROR_INVALIDDATA;goto done;}
    if(dec->ch_layout.order==AV_CHANNEL_ORDER_UNSPEC){
        av_channel_layout_uninit(&dec->ch_layout);
        av_channel_layout_default(&dec->ch_layout,a.channels);
    }
    av_channel_layout_default(&layout,a.channels);
    // Keep side/back surround pairs in their existing slots on Android.
    if(a.channels==6 && dec->ch_layout.order==AV_CHANNEL_ORDER_NATIVE &&
        (dec->ch_layout.u.mask==AV_CH_LAYOUT_5POINT1 || dec->ch_layout.u.mask==AV_CH_LAYOUT_5POINT1_BACK))
        layout.u.mask=dec->ch_layout.u.mask;
    jbyteArray art=NULL;
    for(unsigned i=0;i<fmt->nb_streams;i++){
        AVPacket *p=&fmt->streams[i]->attached_pic;
        if(p->size>0&&p->size<=6*1024*1024){
            art=(*e)->NewByteArray(e,p->size);
            if(art)(*e)->SetByteArrayRegion(e,art,0,p->size,(const jbyte*)p->data);
            break;
        }
    }
    int64_t ms=fmt->duration>0?fmt->duration/1000:0;
    if(!ms && st->duration>0)ms=av_rescale_q(st->duration,st->time_base,(AVRational){1,1000});
    jstring name=(*e)->NewStringUTF(e,codec->name);
    int rate=(*e)->CallIntMethod(e,job,open,name,a.channels,dec->sample_rate,dec->bits_per_raw_sample,(jlong)ms,art);
    if((*e)->ExceptionCheck(e)||!rate){err=AVERROR_EXIT;goto done;}
    int dop=rate==INT_MAX;
    int pcm=(*e)->GetIntField(e,job,(*e)->GetFieldID(e,cls,"pcmBits","I"));
    // Source channel count stays unchanged for DSD byte offsets and DoP.
    a.rendered=(*e)->GetIntField(e,job,(*e)->GetFieldID(e,cls,"pcmChannels","I"));
    if(a.rendered!=a.channels){
        if(dop || rate!=-48000 || pcm!=16 || (a.rendered!=2 && a.rendered!=6)){
            err=AVERROR_INVALIDDATA;goto done;
        }
        if(a.rendered==6 && a.channels==2){
            a.controls=(*e)->GetMethodID(e,cls,"surroundControls","()I");
            if(!a.controls){err=AVERROR_EXIT;goto done;}
            a.surround=av_mallocz(sizeof(Surround));
            if(!a.surround){err=AVERROR(ENOMEM);goto done;}
        }else if(a.rendered!=6 || a.channels>2){
            av_channel_layout_uninit(&layout);
            av_channel_layout_default(&layout,a.rendered);
        }
    }
    a.packed=pcm==24&&!dop;
    if(!dop&&a.channels==2&&(*e)->GetIntField(e,job,(*e)->GetFieldID(e,cls,"route","I"))<3){
        a.vocal=(*e)->GetFieldID(e,cls,"vocalCut","Z");
        if(!a.vocal){err=AVERROR_EXIT;goto done;}
        float hz=abs(rate);
        a.cut.bits=pcm;
        a.cut.rate=abs(rate);
        a.cut.ramp=1.f/(hz*.025f);
        a.cut.bass=650.f/(hz+325.f);
        a.cut.treble=42000.f/(hz+42000.f);
    }
    if(rate==-48000&&pcm==16&&(a.rendered==2||a.rendered==6)){
        a.peaks=(*e)->GetFieldID(e,cls,"lanePeaks","J");
        if(!a.peaks){err=AVERROR_EXIT;goto done;}
    }
    jmethodID dsd=(*e)->GetMethodID(e,cls,"dsd","(Ljava/nio/ByteBuffer;IZZ)I");
    if(dop)rate=dec->sample_rate/2;
    a.bytes=rate>0?4:2;
    enum AVSampleFormat out_fmt=pcm>=24?AV_SAMPLE_FMT_S32:(rate>0?AV_SAMPLE_FMT_FLT:AV_SAMPLE_FMT_S16);
    err=swr_alloc_set_opts2(&a.swr,&layout,out_fmt,abs(rate),
               &dec->ch_layout,dec->sample_fmt,dec->sample_rate,0,NULL);
    if(err<0)goto done;
    if(dec->sample_rate>abs(rate))av_opt_set_int(a.swr,"filter_size",64,0);
    if(rate<0 && (dec->bits_per_raw_sample>16 || dec->sample_rate>192000))
        av_opt_set_int(a.swr,"dither_method",SWR_DITHER_TRIANGULAR_HIGHPASS,0);
    if((err=swr_init(a.swr))<0)goto done;
    int64_t until=-1, audio_start=-1;
    int raw_dsd=dec->codec_id==AV_CODEC_ID_DSD_MSBF || dec->codec_id==AV_CODEC_ID_DSD_LSBF ||
        dec->codec_id==AV_CODEC_ID_DSD_MSBF_PLANAR || dec->codec_id==AV_CODEC_ID_DSD_LSBF_PLANAR;
    for(;;){
        jlong pos=(*e)->CallLongMethod(e,job,jump);
        if(pos==-2){err=AVERROR_EXIT;break;}
        if(pos>=0){
            // 1/3000 s represents both millisecond seeks and 1/75 s CUE offsets exactly.
            int64_t ts=av_rescale_q(pos,(AVRational){1,3000},st->time_base);
            // Uncompressed DFF is byte-interleaved. DSF uses one planar block per channel.
            // Seek to a whole block instead of building a packet index over SMB.
            if(raw_dsd && audio_start<0){
                while((err=av_read_frame(fmt,pkt))>=0){
                    if(pkt->stream_index==idx)audio_start=pkt->pos;
                    av_packet_unref(pkt);
                    if(audio_start>=0)break;
                }
                if(err<0)break;
            }
            int direct=raw_dsd && audio_start>=0;
            int success;
            if(direct){
                int block=FFMAX(a.channels,st->codecpar->block_align);
                int64_t bytes=av_rescale(pos,(int64_t)a.channels*dec->sample_rate,3000);
                bytes-=bytes%block;
                success=bytes>=0 && bytes<size-audio_start && avio_seek(io,audio_start+bytes,SEEK_SET)>=0;
                if(success)avformat_flush(fmt);
            }else success=av_seek_frame(fmt,idx,ts,AVSEEK_FLAG_BACKWARD)>=0;
            if(success){
                if(a.surround)memset(a.surround,0,sizeof(Surround));
                reset_vocal(&a.cut);
                memset(a.peak,0,sizeof(a.peak));a.measured=0;
                if(a.peaks)(*e)->SetLongField(e,job,a.peaks,0);
                avcodec_flush_buffers(dec);
                swr_close(a.swr);
                if((err=swr_init(a.swr))<0)goto done;
                until=direct?-1:ts;
                a.skip=0;
                if(direct){
                    int block=FFMAX(a.channels,st->codecpar->block_align);
                    int64_t bytes=av_rescale(pos,(int64_t)a.channels*dec->sample_rate,3000);
                    a.skip=av_rescale(bytes%block,abs(rate),(int64_t)a.channels*dec->sample_rate);
                }
            }else pos=-1;
            (*e)->CallVoidMethod(e,job,moved,pos);
            if((*e)->ExceptionCheck(e)){err=AVERROR_EXIT;break;}
        }
        err=av_read_frame(fmt,pkt);
        int end=err==AVERROR_EOF;
        if(err<0&&!end)break;
        if(!end&&pkt->stream_index!=idx){av_packet_unref(pkt);continue;}
        if(!end&&audio_start<0)audio_start=pkt->pos;
        if(dop){
            if(end){err=0;break;}
            int planar=dec->codec_id==AV_CODEC_ID_DSD_MSBF_PLANAR||dec->codec_id==AV_CODEC_ID_DSD_LSBF_PLANAR;
            int lsb=dec->codec_id==AV_CODEC_ID_DSD_LSBF_PLANAR||dec->codec_id==AV_CODEC_ID_DSD_LSBF;
            if(!raw_dsd||pkt->size<=0||pkt->size%a.channels){err=AVERROR_INVALIDDATA;break;}
            jobject bytes=(*e)->NewDirectByteBuffer(e,pkt->data,pkt->size);
            if(!bytes){err=AVERROR(ENOMEM);break;}
            int more=(*e)->CallIntMethod(e,job,dsd,bytes,(jint)a.skip,(jboolean)planar,(jboolean)lsb);
            (*e)->DeleteLocalRef(e,bytes);
            a.skip=0;
            av_packet_unref(pkt);
            if((*e)->ExceptionCheck(e)||!more){err=AVERROR_EXIT;break;}
            continue;
        }
        err=avcodec_send_packet(dec,end?NULL:pkt);
        av_packet_unref(pkt);
        if(err<0)break;
        for(;;){
            err=avcodec_receive_frame(dec,frame);
            if(err==AVERROR(EAGAIN)||err==AVERROR_EOF)break;
            if(err<0)goto done;
            if(until>=0 && frame->pts!=AV_NOPTS_VALUE && until>frame->pts){
                int64_t skip=av_rescale_q(until-frame->pts,st->time_base,(AVRational){1,dec->sample_rate});
                if(skip>=frame->nb_samples){av_frame_unref(frame);continue;}
                a.skip=av_rescale(skip,abs(rate),dec->sample_rate);
            }
            until=-1;
            err=send_pcm(&a,frame);
            av_frame_unref(frame);
            if(err<0)goto done;
        }
        if(end){
            do{err=send_pcm(&a,NULL);}while(err>0);
            break;
        }
    }
done:
    bands_free(a.cut.bands);
    av_free(a.surround);
    av_free(a.pcm);
    swr_free(&a.swr);
    av_channel_layout_uninit(&layout);
    av_packet_free(&pkt);
    av_frame_free(&frame);
    avcodec_free_context(&dec);
    avformat_close_input(&fmt);
    if(io){av_freep(&io->buffer);avio_context_free(&io);}
    if((*e)->ExceptionCheck(e))return NULL;
    if(err<0){
        char message[AV_ERROR_MAX_STRING_SIZE];
        av_strerror(err,message,sizeof(message));
        return (*e)->NewStringUTF(e,message);
    }
    return NULL;
}
