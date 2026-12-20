package net.lumadsd.tv;

import android.content.Context;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.media.*;
import android.os.Build;
import java.util.*;

final class Route {
    // Detect hardware independently of the APK layout. Keep defaults out of
    // preferences so a saved zero/false is distinguishable from no selection.
    static boolean television(Context context,boolean phoneBuild){
        PackageManager pm=context.getPackageManager();
        return television(context.getResources().getConfiguration().uiMode,
            pm.hasSystemFeature(PackageManager.FEATURE_LEANBACK)||
            pm.hasSystemFeature(PackageManager.FEATURE_TELEVISION),
            pm.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN)||
            pm.hasSystemFeature(PackageManager.FEATURE_TELEPHONY),phoneBuild);
    }
    static boolean television(int uiMode,boolean tvFeatures,boolean mobileFeatures,boolean phoneBuild){
        return (uiMode&Configuration.UI_MODE_TYPE_MASK)==Configuration.UI_MODE_TYPE_TELEVISION||
            tvFeatures||(!mobileFeatures&&!phoneBuild);
    }
    static int preferredRoute(Main m){return m.prefs.getInt("route",m.television?1:0);}
    static int prefetch(Main m){return m.prefs.getInt("prefetch",m.television?2:1);}
    static void resetPlayback(Main m){
        m.prefs.edit().remove("route").remove("tvPcmMode").remove("tvPcm48")
            .remove("stereoSurround").remove("prefetch").apply();
        m.route=preferredRoute(m);
        m.hdmiSlot.surround=DEFAULT_MIX;
    }
    // Per player, never shared across activities. A decoder may return a stopped
    // track only until another decoder claims the output or the UI closes it.
    static final class HdmiSlot {
        volatile int surround;
        private AudioTrack idle;
        private int deviceId;
        private long generation;
        synchronized long claim(int device){
            if(idle!=null&&(device==0||device!=deviceId))clear();
            deviceId=device;
            return ++generation;
        }
        synchronized AudioTrack take(long token,AudioFormat format){
            if(token!=generation||idle==null)return null;
            AudioTrack t=idle;idle=null;
            if(t.getState()==AudioTrack.STATE_INITIALIZED&&format.equals(t.getFormat()))return t;
            t.release();return null;
        }
        synchronized boolean park(long token,AudioTrack t,android.os.Handler timer){
            if(token!=generation||deviceId==0||idle!=null)return false;
            idle=t;
            if(timer.postDelayed(()->expire(token),8000))return true;
            idle=null;return false;
        }
        private synchronized void expire(long token){
            if(token==generation&&idle!=null)clear();
        }
        synchronized void clear(){
            generation++;
            if(idle!=null){idle.release();idle=null;}
        }
    }
    static final int AUTO=0,FIXED_RATE=1,FIXED_51=2,FIXED_STEREO=3;
    // Atomic snapshot for audio callbacks: center, rear, space and enable bit.
    static final int ENHANCE=1<<24,DEFAULT_MIX=40|(35<<8)|(45<<16);
    static int level(int mix,int i){return Math.min(100,(mix>>(8*i))&255);}
    static String levels(int mix){
        return "中置 "+level(mix,0)+"% · 环绕 "+level(mix,1)+"% · 空间 "+level(mix,2)+"%";
    }
    static final String[] pcmModes={"跟随音源","48 kHz · 原声道","48 kHz · 固定 5.1","48 kHz · 固定立体声"};
    static int pcmMode(Main m){
        int mode=m.prefs.getInt("tvPcmMode",m.prefs.getBoolean("tvPcm48",m.television)?FIXED_RATE:AUTO);
        return mode>=0&&mode<pcmModes.length?mode:AUTO;
    }
    static boolean fixedPcm(Main m,int route){
        return (route==0||route==1)&&pcmMode(m)!=AUTO;
    }
    static boolean supports51(AudioDeviceInfo d){
        if(d==null||!hdmi(d))return false;
        if(Build.VERSION.SDK_INT<31)return (has(d.getChannelMasks(),AudioFormat.CHANNEL_OUT_5POINT1)||
            has(d.getChannelMasks(),SIDE_51))&&has(d.getSampleRates(),48000)&&has(d.getEncodings(),AudioFormat.ENCODING_PCM_16BIT);
        for(int mask:new int[]{AudioFormat.CHANNEL_OUT_5POINT1,SIDE_51}){
            if(listed(d,new AudioFormat.Builder().setChannelMask(mask).setSampleRate(48000)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build()))return true;
        }
        return false;
    }
    static boolean usb(AudioDeviceInfo d){
        return d.getType()==AudioDeviceInfo.TYPE_USB_DEVICE||d.getType()==AudioDeviceInfo.TYPE_USB_HEADSET;
    }
    static boolean hdmi(AudioDeviceInfo d){
        return d.getType()==AudioDeviceInfo.TYPE_HDMI||d.getType()==AudioDeviceInfo.TYPE_HDMI_ARC||d.getType()==AudioDeviceInfo.TYPE_HDMI_EARC;
    }
    static AudioDeviceInfo find(AudioManager audio,int pref){
        for(AudioDeviceInfo d:audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS))
            if((pref==1&&hdmi(d))||(pref>=2&&usb(d)))return d;
        return null;
    }
    // Predict the media route only. In automatic mode Android keeps control of routing.
    static AudioDeviceInfo surround(AudioManager audio,int pref,AudioDeviceInfo preferred){
        if(preferred!=null)return hdmi(preferred)?preferred:null;
        if(pref!=0||Build.VERSION.SDK_INT<33)return null;
        try{
            List<AudioDeviceInfo> devices=audio.getAudioDevicesForAttributes(Main.ATTR);
            if(devices.size()==1&&hdmi(devices.get(0)))return devices.get(0);
        }catch(RuntimeException ignored){}
        return null;
    }
    static String device(AudioDeviceInfo d){
        return d==null?"等待系统确认":(usb(d)?"USB  ":hdmi(d)?"HDMI  ":"")+d.getProductName();
    }
    static final int SIDE_51=AudioFormat.CHANNEL_OUT_STEREO|AudioFormat.CHANNEL_OUT_FRONT_CENTER|
        AudioFormat.CHANNEL_OUT_LOW_FREQUENCY|AudioFormat.CHANNEL_OUT_SIDE_LEFT|AudioFormat.CHANNEL_OUT_SIDE_RIGHT;
    static String layout(int mask){
        if(mask==AudioFormat.CHANNEL_OUT_5POINT1)return "5.1 后环绕";
        if(mask==SIDE_51)return "5.1 侧环绕";
        if(mask==AudioFormat.CHANNEL_OUT_7POINT1_SURROUND)return "7.1";
        if(mask==AudioFormat.CHANNEL_OUT_STEREO)return "立体声";
        if(mask==AudioFormat.CHANNEL_OUT_MONO)return "单声道";
        return mask==0?"未列出布局":Integer.bitCount(mask)+" 声道";
    }
    private static String rates(int[] values){
        if(values.length==0)return "采样率未限定";
        TreeSet<Integer> set=new TreeSet<>();
        for(int sr:values)if(sr>0)set.add(sr);
        ArrayList<String> names=new ArrayList<>();
        for(int sr:set)names.add(sr%1000==0?String.valueOf(sr/1000):String.valueOf(sr/1000f));
        return String.join(" / ",names)+" kHz";
    }
    private static String pcm(int encoding){
        switch(encoding){
            case AudioFormat.ENCODING_PCM_8BIT:return "8 bit";
            case AudioFormat.ENCODING_PCM_16BIT:return "16 bit";
            case AudioFormat.ENCODING_PCM_24BIT_PACKED:return "24 bit";
            case AudioFormat.ENCODING_PCM_32BIT:return "32 bit";
            case AudioFormat.ENCODING_PCM_FLOAT:return "Float";
            default:return null;
        }
    }
    private static class Profiles {
        static boolean matches(AudioDeviceInfo d,AudioFormat f){
            for(AudioProfile p:d.getAudioProfiles()){
                if(p.getFormat()!=f.getEncoding()||!has(p.getChannelMasks(),f.getChannelMask()))continue;
                int[] rates=p.getSampleRates();
                if(rates.length==0||has(rates,f.getSampleRate()))return true;
            }
            return false;
        }
        static String describe(AudioDeviceInfo d){
            // A compressed surround profile alone does not establish support for six-channel PCM.
            LinkedHashMap<String,TreeSet<Integer>> byLayout=new LinkedHashMap<>();
            for(AudioProfile p:d.getAudioProfiles()){
                String bits=pcm(p.getFormat());
                if(bits==null)continue;
                LinkedHashSet<String> names=new LinkedHashSet<>();
                for(int mask:p.getChannelMasks())names.add(layout(mask));
                if(names.isEmpty())for(int mask:p.getChannelIndexMasks())names.add(Integer.bitCount(mask)+" 声道");
                if(names.isEmpty())names.add("未列出布局");
                String key="PCM "+bits+"    "+String.join("、",names);
                TreeSet<Integer> values=byLayout.computeIfAbsent(key,k->new TreeSet<>());
                int[] rates=p.getSampleRates();
                if(rates.length==0)values.add(0);
                for(int rate:rates)values.add(rate);
            }
            StringBuilder out=new StringBuilder();
            for(Map.Entry<String,TreeSet<Integer>> e:byLayout.entrySet()){
                out.append("\n").append(e.getKey()).append("\n");
                if(e.getValue().contains(0))out.append("采样率未限定");
                else out.append(rates(e.getValue().stream().mapToInt(i->i).toArray()));
            }
            return out.toString();
        }
    }
    static boolean has(int[] values,int desired){
        for(int v:values)if(v==desired)return true;
        return false;
    }
    static boolean listed(AudioDeviceInfo d,AudioFormat f){
        if(d==null||Build.VERSION.SDK_INT<31)return false;
        try{return Profiles.matches(d,f);}catch(RuntimeException ignored){return false;}
    }
    // Prefer a complete PCM profile over a track accepted only by the system mixer.
    static List<AudioFormat> formats(AudioDeviceInfo hdmi,int mask,Set<Integer> rates,int[] encodings){
        ArrayList<AudioFormat> exact=new ArrayList<>(),fallback=new ArrayList<>();
        int[] masks=hdmi!=null&&Integer.bitCount(mask)==6?
            new int[]{mask,mask==SIDE_51?AudioFormat.CHANNEL_OUT_5POINT1:SIDE_51}:new int[]{mask};
        for(int sr:rates)for(int enc:encodings)for(int m:masks){
            try{
                AudioFormat f=new AudioFormat.Builder().setChannelMask(m).setSampleRate(sr).setEncoding(enc).build();
                if(listed(hdmi,f))exact.add(f);
                else if(m==mask)fallback.add(f);
            }catch(IllegalArgumentException ignored){}
        }
        exact.addAll(fallback);
        return exact;
    }
    static String capabilities(AudioDeviceInfo d){
        if(Build.VERSION.SDK_INT>=31){
            String profiles=Profiles.describe(d);
            if(!profiles.isEmpty())return profiles;
        }
        TreeSet<Integer> counts=new TreeSet<>();
        for(int n:d.getChannelCounts())if(n>0)counts.add(n);
        return "\n设备声道数    "+(counts.isEmpty()?"未限定":counts.toString())+
            "\n"+rates(d.getSampleRates())+"\n系统未列出各 PCM 格式对应的声道和采样率。";
    }
    static void capabilities(Main m){
        StringBuilder text=new StringBuilder();
        AudioTrack t=m.song==null?null:m.song.track;
        AudioDeviceInfo current=null;
        try{if(t!=null)current=t.getRoutedDevice();}catch(RuntimeException ignored){}
        if(current!=null)text.append("当前路由    ").append(device(current)).append("\n");
        try{
            for(AudioDeviceInfo d:m.audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS)){
                if(!hdmi(d)&&!usb(d)&&(current==null||d.getId()!=current.getId()))continue;
                text.append("\n").append(device(d)).append(capabilities(d)).append("\n");
            }
        }catch(RuntimeException e){text.append("\n无法读取部分输出参数。\n");}
        if(text.length()==0)text.append("未检测到 HDMI 或 USB 音频输出。可在播放时查看当前设备。\n");
        text.append("\n以上为 Android 报告的能力。系统可能混音或重采样，最终输入格式请在功放或 DAC 上确认。");
        new LumaDialog(m).setTitle("输出设备能力").setMessage(text.toString().trim())
            .setPositiveButton("完成",null).show();
    }
    static boolean request(AudioManager m,AudioDeviceInfo d,AudioFormat f,boolean strict){
        if(Build.VERSION.SDK_INT<34||d==null||!usb(d))return false;
        return Usb.set(m,d,f,strict);
    }
    static void clear(AudioManager m,AudioDeviceInfo d){
        if(Build.VERSION.SDK_INT>=34&&d!=null&&usb(d))Usb.clear(m,d);
    }
    static boolean confirmed(AudioManager m,AudioDeviceInfo d,AudioFormat f){
        return Build.VERSION.SDK_INT>=34&&d!=null&&Usb.check(m,d,f);
    }
    private static class Usb {
        static boolean set(AudioManager m,AudioDeviceInfo d,AudioFormat f,boolean strict){
            try{
                for(AudioMixerAttributes a:m.getSupportedMixerAttributes(d)){
                    AudioFormat b=a.getFormat();
                    if(b.getSampleRate()!=f.getSampleRate()||b.getChannelMask()!=f.getChannelMask()||b.getEncoding()!=f.getEncoding())continue;
                    if(strict&&a.getMixerBehavior()!=AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT)continue;
                    if(m.setPreferredMixerAttributes(Main.ATTR,d,a))return true;
                }
            }catch(RuntimeException ignored){}
            return false;
        }
        static boolean check(AudioManager m,AudioDeviceInfo d,AudioFormat f){
            try{
                AudioMixerAttributes a=m.getPreferredMixerAttributes(Main.ATTR,d);
                return a!=null&&a.getMixerBehavior()==AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT&&a.getFormat().equals(f);
            }catch(RuntimeException ignored){return false;}
        }
        static void clear(AudioManager m,AudioDeviceInfo d){
            try{m.clearPreferredMixerAttributes(Main.ATTR,d);}catch(RuntimeException ignored){}
        }
    }
    static String[] modes={"系统自动","优先 HDMI 多声道","优先 USB DAC · PCM","USB 位完美模式 · PCM","USB DoP · 仅限兼容 DAC"};
    private static String content(Main m){
        String details=m.song==null?"尚未播放":m.song.details();
        String pref=modes[m.route]+(fixedPcm(m,m.route)?" · "+pcmModes[pcmMode(m)]:"");
        return details+"\n\n输出偏好    "+pref+"\n实际功放输入请在接收端确认。切换偏好对下一次选曲生效。";
    }
    static void menu(Main m){
        android.app.AlertDialog dialog=new LumaDialog(m).setTitle("音频链路").setMessage(content(m))
            .setPositiveButton("完成",null).setNeutralButton("选择输出",(d,i)->choose(m))
            .setNegativeButton("设备能力",(d,i)->capabilities(m)).show();
        Runnable refresh=new Runnable(){
            public void run(){
                if(!dialog.isShowing()||m.isDestroyed())return;
                dialog.setMessage(content(m));
                m.timer.postDelayed(this,750);
            }
        };
        dialog.setOnDismissListener(d->m.timer.removeCallbacks(refresh));
        m.timer.postDelayed(refresh,750);
    }
    static void choose(Main m){
        new LumaDialog(m).setTitle("输出方式").setSingleChoiceItems(modes,m.route,(dlg,i)->{
            dlg.dismiss();
            if(i>=3&&(Build.VERSION.SDK_INT<34||find(m.audio,i)==null)){
                m.message("需要 Android 14 以上和已连接的兼容 USB DAC");return;
            }
            if(i>=3)new LumaDialog(m).setTitle("确认 USB 设备")
                .setMessage("请先调低 DAC 硬件音量。此模式可能绕过系统音量。"+(i==4?"仅连接支持 DoP 的 DAC，错误解码会产生噪声。限未压缩 DSF / DFF。":"")+
                "系统未提供匹配的位完美通路时停止播放，不回退到扬声器。此选择仅本次运行有效。")
                .setNegativeButton("取消",null).setPositiveButton("已确认",(d,n)->m.route=i).show();
            else {m.route=i;m.prefs.edit().putInt("route",i).apply();}
        }).show();
    }
}
