package net.lumadsd.tv;

import android.media.*;
import android.os.Build;
import java.util.*;

final class Route {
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
    static String device(AudioDeviceInfo d){
        return d==null?"等待系统确认":(usb(d)?"USB  ":hdmi(d)?"HDMI  ":"")+d.getProductName();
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
        return details+"\n\n输出偏好    "+modes[m.route]+"\n实际功放输入请在接收端确认。切换偏好对下一次选曲生效。";
    }
    static void menu(Main m){
        android.app.AlertDialog dialog=new android.app.AlertDialog.Builder(m).setTitle("音频链路").setMessage(content(m))
            .setPositiveButton("完成",null).setNeutralButton("选择输出",(d,i)->choose(m)).show();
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
        new android.app.AlertDialog.Builder(m).setTitle("输出方式").setSingleChoiceItems(modes,m.route,(dlg,i)->{
            dlg.dismiss();
            if(i>=3&&(Build.VERSION.SDK_INT<34||find(m.audio,i)==null)){
                m.message("需要 Android 14 以上和已连接的兼容 USB DAC");return;
            }
            if(i>=3)new android.app.AlertDialog.Builder(m).setTitle("确认 USB 设备")
                .setMessage("请先调低 DAC 硬件音量。此模式可能绕过系统音量。"+(i==4?"仅连接支持 DoP 的 DAC，错误解码会产生噪声。限未压缩 DSF / DFF。":"")+
                "系统未提供匹配的位完美通路时停止播放，不回退到扬声器。此选择仅本次运行有效。")
                .setNegativeButton("取消",null).setPositiveButton("已确认",(d,n)->m.route=i).show();
            else {m.route=i;m.prefs.edit().putInt("route",i).apply();}
        }).show();
    }
}
