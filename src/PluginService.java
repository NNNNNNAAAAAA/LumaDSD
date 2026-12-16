package net.lumadsd.tv;

import android.app.Service;
import android.content.*;
import android.os.*;
import java.util.concurrent.*;
import java.util.function.Function;
import java.nio.charset.StandardCharsets;
import org.json.JSONObject;

/** Only this unprivileged process loads the script engine. One fresh VM per call. */
public final class PluginService extends Service {
    private native byte[] evaluate(byte[] program);
    private final ThreadLocal<IBinder> host=new ThreadLocal<>();
    private byte[] fetch(byte[] bytes)throws Exception{
        Parcel in=Parcel.obtain(),out=Parcel.obtain();
        try{
            in.writeByteArray(bytes);
            return host.get().transact(1,in,out,0)?out.createByteArray():null;
        }finally{in.recycle();out.recycle();}
    }
    public IBinder onBind(Intent intent){
        if(checkSelfPermission("android.permission.INTERNET")==android.content.pm.PackageManager.PERMISSION_GRANTED)
            return null;
        System.loadLibrary("source");
        return new Binder(){
            protected boolean onTransact(int n,Parcel in,Parcel out,int flags)throws RemoteException{
                if(n!=1)return super.onTransact(n,in,out,flags);
                host.set(in.readStrongBinder());
                Handler h=new Handler(Looper.getMainLooper());
                Runnable kill=()->android.os.Process.killProcess(android.os.Process.myPid());
                h.postDelayed(kill,75000);
                try{out.writeByteArray(evaluate(in.createByteArray()));}
                finally{host.remove();h.removeCallbacks(kill);}
                return true;
            }
        };
    }
    static JSONObject run(Context context,String js,JSONObject args,Function<String,String> http)throws Exception{
        Context app=context.getApplicationContext();
        byte[] code;
        try(java.io.InputStream in=app.getAssets().open("bridge.js")){
            String adapter=new String(WebAudio.read(in,65536),StandardCharsets.UTF_8);
            code=(adapter+"\n("+JSONObject.quote(js)+","+args+")").getBytes(StandardCharsets.UTF_8);
        }
        if(code.length>480*1024)throw new java.io.IOException();
        ArrayBlockingQueue<IBinder> pipe=new ArrayBlockingQueue<>(1);
        ServiceConnection link=new ServiceConnection(){
            public void onServiceConnected(ComponentName name,IBinder service){pipe.offer(service);}
            public void onServiceDisconnected(ComponentName name){}
        };
        if(!app.bindService(new Intent(app,PluginService.class),link,Context.BIND_AUTO_CREATE))throw new java.io.IOException();
        Parcel in=Parcel.obtain(),out=Parcel.obtain();
        java.util.concurrent.atomic.AtomicBoolean live=new java.util.concurrent.atomic.AtomicBoolean(true);
        try{
            IBinder service=pipe.poll(6,TimeUnit.SECONDS);
            if(service==null)throw new java.io.IOException();
            in.writeStrongBinder(new Binder(){
                final java.util.concurrent.atomic.AtomicInteger calls=new java.util.concurrent.atomic.AtomicInteger();
                protected boolean onTransact(int n,Parcel req,Parcel res,int flags)throws RemoteException{
                    if(n!=1||!live.get()||calls.incrementAndGet()>8||req.dataSize()>33000)return false;
                    byte[] data=req.createByteArray();
                    long caller=Binder.clearCallingIdentity();
                    try{
                        String s=http.apply(new String(data,StandardCharsets.UTF_8));
                        res.writeByteArray(s==null?null:s.getBytes(StandardCharsets.UTF_8));
                    }finally{Binder.restoreCallingIdentity(caller);}
                    return true;
                }
            });
            in.writeByteArray(code);
            if(!service.transact(1,in,out,0))throw new java.io.IOException();
            byte[] result=out.createByteArray();
            if(result==null)throw new java.io.IOException();
            return new JSONObject(new String(result,StandardCharsets.UTF_8));
        }finally{live.set(false);app.unbindService(link);in.recycle();out.recycle();}
    }
}
