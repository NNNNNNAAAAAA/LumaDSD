// Only linked into the isolated service. No quickjs-libc, modules, file or OS bindings.
#include <jni.h>
#include <time.h>
#include <stdlib.h>
#include "quickjs.h"

typedef struct { JNIEnv *env; jobject peer; jmethodID fetch; int64_t until; } Sandbox;
static int64_t cpu(void){
    struct timespec t;
    clock_gettime(CLOCK_THREAD_CPUTIME_ID,&t);
    return t.tv_sec*1000LL+t.tv_nsec/1000000;
}
static int stop(JSRuntime *rt,void *opaque){return cpu()>((Sandbox*)opaque)->until;}
static jbyteArray bytes(JNIEnv *e,JSContext *c,JSValueConst str,size_t limit){
    if(!JS_IsString(str))return NULL;
    size_t n;
    const char *s=JS_ToCStringLen(c,&n,str);
    if(!s)return NULL;
    jbyteArray b=n<=limit?(*e)->NewByteArray(e,(jsize)n):NULL;
    if(b)(*e)->SetByteArrayRegion(e,b,0,n,(const jbyte*)s);
    JS_FreeCString(c,s);
    return b;
}
static JSValue fetch(JSContext *c,JSValueConst self,int argc,JSValueConst *args){
    Sandbox *s=JS_GetContextOpaque(c);
    JNIEnv *e=s->env;
    if(argc!=1)return JS_NULL;
    jbyteArray p=bytes(e,c,args[0],32768);
    if(!p)return JS_NULL;
    jbyteArray b=(*e)->CallObjectMethod(e,s->peer,s->fetch,p);
    (*e)->DeleteLocalRef(e,p);
    if((*e)->ExceptionCheck(e)){(*e)->ExceptionClear(e);return JS_NULL;}
    if(!b)return JS_NULL;
    jsize n=(*e)->GetArrayLength(e,b);
    jbyte *data=(*e)->GetByteArrayElements(e,b,NULL);
    JSValue v=data?JS_NewStringLen(c,(const char*)data,n):JS_NULL;
    if(data)(*e)->ReleaseByteArrayElements(e,b,data,JNI_ABORT);
    (*e)->DeleteLocalRef(e,b);
    return v;
}
JNIEXPORT jbyteArray JNICALL Java_net_lumadsd_tv_PluginService_evaluate(JNIEnv *e,jobject peer,jbyteArray code){
    jbyteArray result=NULL;
    jsize len=(*e)->GetArrayLength(e,code);
    if(len>480*1024)return NULL;
    Sandbox s={e,peer,(*e)->GetMethodID(e,(*e)->GetObjectClass(e,peer),"fetch","([B)[B"),cpu()+1500};
    if(!s.fetch)return NULL;
    JSRuntime *rt=JS_NewRuntime();
    if(!rt)return NULL;
    JS_SetMemoryLimit(rt,20*1024*1024);
    JS_SetMaxStackSize(rt,256*1024);
    JS_SetInterruptHandler(rt,stop,&s);
    JSContext *c=JS_NewContext(rt);
    if(c){
        JS_SetContextOpaque(c,&s);
        JSValue g=JS_GetGlobalObject(c);
        JS_SetPropertyStr(c,g,"__http",JS_NewCFunction(c,fetch,"__http",1));
        JS_FreeValue(c,g);
        char *input=calloc(1,len+1);
        if(input){
            (*e)->GetByteArrayRegion(e,code,0,len,(jbyte*)input);
            JSValue p=JS_Eval(c,input,len,"source.js",JS_EVAL_TYPE_GLOBAL);
            free(input);
            if(!JS_IsException(p)){
                JSContext *job;
                for(int i=0;i<8192&&!stop(rt,&s)&&JS_PromiseState(c,p)==JS_PROMISE_PENDING;i++)
                    if(JS_ExecutePendingJob(rt,&job)<=0)break;
                if(JS_PromiseState(c,p)==JS_PROMISE_FULFILLED){
                    JSValue output=JS_PromiseResult(c,p);
                    result=bytes(e,c,output,256*1024);
                    JS_FreeValue(c,output);
                }
            }
            JS_FreeValue(c,p);
        }
        JS_FreeContext(c);
    }
    JS_FreeRuntime(rt);
    return result;
}
