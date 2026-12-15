package net.lumadsd.tv;

import android.app.*;
import android.content.*;
import android.media.*;
import android.media.session.*;
import android.os.*;
import java.lang.ref.WeakReference;

public final class MusicService extends Service {
    private static WeakReference<Main> owner=new WeakReference<>(null);
    private static MusicService live;
    private static final String CHANNEL="music";
    private MediaSession session;
    private PowerManager.WakeLock cpu;
    private final BroadcastReceiver unplug=new BroadcastReceiver(){
        public void onReceive(Context c,Intent i){Main m=owner.get();if(m!=null)m.pause(true);}
    };
    static void refresh(Main m){
        if(!Variant.PHONE)return;
        if(m.song==null){
            if(owner.get()==m){owner.clear();m.stopService(new Intent(m,MusicService.class));}
            return;
        }
        owner=new WeakReference<>(m);
        if(live!=null)live.publish();
        else if(!m.song.paused)m.startForegroundService(new Intent(m,MusicService.class));
    }
    public void onCreate(){
        super.onCreate();
        live=this;
        cpu=getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"Luma:audio");
        getSystemService(NotificationManager.class).createNotificationChannel(
            new NotificationChannel(CHANNEL,"音乐播放",NotificationManager.IMPORTANCE_LOW));
        session=new MediaSession(this,"Luma");
        session.setCallback(new MediaSession.Callback(){
            public void onPlay(){Main m=owner.get();if(m!=null)m.pause(false);}
            public void onPause(){Main m=owner.get();if(m!=null)m.pause(true);}
            public void onSkipToPrevious(){Main m=owner.get();if(m!=null)m.step(-1);}
            public void onSkipToNext(){Main m=owner.get();if(m!=null)m.step(1);}
            public void onSeekTo(long ms){Main m=owner.get();if(m!=null&&m.song!=null)m.song.seek(ms);}
            public void onStop(){Main m=owner.get();if(m!=null)m.pause(true);}
        });
        session.setActive(true);
        IntentFilter filter=new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
        if(Build.VERSION.SDK_INT>=33)registerReceiver(unplug,filter,RECEIVER_NOT_EXPORTED);
        else registerReceiver(unplug,filter);
    }
    public int onStartCommand(Intent i,int flags,int id){publish();return START_NOT_STICKY;}
    private Notification.Action action(int icon,String text,int id){
        Intent i=new Intent(this,Controls.class).putExtra("command",id);
        return new Notification.Action.Builder(icon,text,PendingIntent.getBroadcast(this,id,i,PendingIntent.FLAG_IMMUTABLE)).build();
    }
    private void publish(){
        Main m=owner.get();
        if(m==null||m.song==null){stopSelf();return;}
        Engine job=m.song;
        if(job.paused&&cpu.isHeld())cpu.release();
        if(!job.paused&&!cpu.isHeld())cpu.acquire();
        String name=m.title.getText().toString();
        session.setMetadata(new MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE,name)
            .putLong(MediaMetadata.METADATA_KEY_DURATION,job.duration).build());
        int state=job.paused?PlaybackState.STATE_PAUSED:job.buffering||job.seeking?
            PlaybackState.STATE_BUFFERING:PlaybackState.STATE_PLAYING;
        session.setPlaybackState(new PlaybackState.Builder().setActions(PlaybackState.ACTION_PLAY_PAUSE|
            PlaybackState.ACTION_PLAY|PlaybackState.ACTION_PAUSE|PlaybackState.ACTION_SKIP_TO_NEXT|
            PlaybackState.ACTION_SKIP_TO_PREVIOUS|PlaybackState.ACTION_SEEK_TO)
            .setState(state,job.position(),state==PlaybackState.STATE_PLAYING?1:0).build());
        PendingIntent open=PendingIntent.getActivity(this,0,new Intent(this,Main.class).setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP|Intent.FLAG_ACTIVITY_CLEAR_TOP),PendingIntent.FLAG_IMMUTABLE);
        startForeground(21,new Notification.Builder(this,CHANNEL).setContentTitle(name)
            .setContentText("Luma 音乐").setSmallIcon(android.R.drawable.ic_media_play).setContentIntent(open)
            .setOngoing(!job.paused).setVisibility(Notification.VISIBILITY_PRIVATE)
            .setStyle(new Notification.MediaStyle().setMediaSession(session.getSessionToken()).setShowActionsInCompactView(0,1,2))
            .addAction(action(android.R.drawable.ic_media_previous,"上一首",-1))
            .addAction(action(job.paused?android.R.drawable.ic_media_play:android.R.drawable.ic_media_pause,job.paused?"播放":"暂停",0))
            .addAction(action(android.R.drawable.ic_media_next,"下一首",1)).build());
    }
    public static final class Controls extends BroadcastReceiver{
        public void onReceive(Context c,Intent intent){
            Main m=owner.get();if(m==null)return;
            int n=intent.getIntExtra("command",0);
            if(n==0)m.toggle();else m.step(n);
        }
    }
    public IBinder onBind(Intent intent){return null;}
    public void onDestroy(){
        live=null;
        if(cpu.isHeld())cpu.release();
        session.release();unregisterReceiver(unplug);super.onDestroy();
    }
}
