package net.lumadsd.tv;

import android.app.job.*;
import android.content.*;
import java.util.concurrent.FutureTask;

/** Network-constrained subscription maintenance. The system can defer it during sleep. */
public final class FeedJob extends JobService {
    private static final int ID=0x4c554d41;
    static void schedule(Context context,SharedPreferences prefs){
        try{
            JobScheduler scheduler=context.getSystemService(JobScheduler.class);
            if(scheduler==null)return;
            boolean active=false;
            for(String key:prefs.getAll().keySet()){
                if(key.startsWith("feed.")&&SourceStore.enabled(prefs,key.substring(5))){active=true;break;}
            }
            JobInfo previous=scheduler.getPendingJob(ID);
            if(!active){if(previous!=null)scheduler.cancel(ID);return;}
            if(previous==null)scheduler.schedule(new JobInfo.Builder(ID,new ComponentName(context,FeedJob.class))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPersisted(true)
                .setPeriodic(6*3600000L).build());
        }catch(RuntimeException unavailable){/* The foreground scan also handles overdue subscriptions. */}
    }
    private FutureTask<Void> task;
    private JobParameters current;
    public boolean onStartJob(JobParameters params){
        current=params;
        Context app=getApplicationContext();
        task=new FutureTask<>(()->{
            try(SourceStore store=new SourceStore(app)){
                for(String id:store.due()){
                    if(Thread.currentThread().isInterrupted())break;
                    store.update(id,false,url->SourceDownload.fetch(url,SourceFormat.LIMIT),null);
                }
            }finally{
                new android.os.Handler(getMainLooper()).post(()->{
                    if(current==params){current=null;task=null;jobFinished(params,false);}
                });
            }
            return null;
        });
        new Thread(task,"subscription-check").start();
        return true;
    }
    public boolean onStopJob(JobParameters params){
        if(current==params){
            current=null;
            if(task!=null)task.cancel(true);
            task=null;
        }
        return true;
    }
}
