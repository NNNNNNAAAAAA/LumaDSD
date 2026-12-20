package net.lumadsd.tv;

import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.os.*;
import android.view.View;
import android.widget.LinearLayout;
import java.util.ArrayList;
import net.lumadsd.tv.Catalog.Entry;

final class SettingsPage extends MenuPage {
    private static final String[] SIZES={"小","标准","大","特大"};
    private static final String[] COLORS={"暖橙","薄荷","象牙白"};
    private static final int[] INKS={Main.PEACH,Main.MINT,Main.PAPER};
    private static final String[] SCRIPTS={"原文","简体","繁體"};
    private static final String[] BUFFER={"省内存 · 10 秒","标准 · 30 秒","加长 · 60 秒"};
    private final View lyricsStart;
    private final int base=Main.PHONE?14:19;

    SettingsPage(Main m){
        super(m,"设置","LUMA  ·  "+m.updates.current());
        LinearLayout playback=group(left,"播放与音频");
        link(playback,"输出方式",()->Route.modes[m.route],()->Route.choose(m));
        link(playback,"音频链路",()->m.song==null?"未播放":"查看详情",()->Route.menu(m));
        link(playback,"输出设备能力",()->"HDMI / USB",()->Route.capabilities(m));
        if(!Main.PHONE)link(playback,"电视 PCM 输出",()->Route.pcmModes[Route.pcmMode(m)],this::fixedPcm);
        link(playback,"网络预读 · SMB / 在线",()->BUFFER[m.prefs.getInt("prefetch",1)],()->
            choose("预读目标 · DSD 时长减半",BUFFER,m.prefs.getInt("prefetch",1),i->{
                m.prefs.edit().putInt("prefetch",i).apply();
                m.message("下首生效，实际时长受码率和可用内存限制");
            }));
        link(playback,"定时暂停",this::remaining,m.shelf::timer);
        link(playback,"最近播放故障",()->m.prefs.contains("lastFailure")?"查看记录":"暂无",this::failure);

        LinearLayout lyrics=group(right,"歌词");
        lyricsStart=link(lyrics,"字体大小",()->SIZES[size()],()->choose("字体大小",SIZES,size(),i->{
            m.prefs.edit().putInt("lyricSize",base+3*i).apply();m.lyrics.rows.notifyDataSetChanged();
        }));
        link(lyrics,"高亮颜色",()->COLORS[color()],()->choose("高亮颜色",COLORS,color(),i->{
            m.prefs.edit().putInt("lyricColor",INKS[i]).apply();m.lyrics.rows.notifyDataSetChanged();
        }));
        if(Build.VERSION.SDK_INT>=29){
            link(lyrics,"繁简转换",()->SCRIPTS[script()],()->choose("繁简转换",SCRIPTS,script(),i->{
                m.prefs.edit().putInt("script",i).apply();if(m.song!=null)m.lyrics.load(m.song);
            }));
        }
        link(lyrics,"歌词跟唱",m.lyrics::styleName,m.lyrics::chooseStyle);
        toggle(lyrics,"在线匹配歌词","online",false,m.lyrics::toggleOnline);
        link(lyrics,"歌词来源",m.lyrics::sourceSummary,()->m.lyrics.chooseSources(false,false));

        LinearLayout library=group(left,"音乐库");
        link(library,"启动时自动扫描",this::autoSummary,this::autoScan);
        toggle(library,"在线匹配专辑封面","covers",false,()->Covers.toggle(m));
        toggle(library,"音源免询问访问公网","publicSourceAccess",false,()->{
            boolean value=!m.online.allowAll();
            m.prefs.edit().putBoolean("publicSourceAccess",value).apply();
            m.message(value?"所有音源均可访问公网 HTTPS，可能发送搜索词和选曲信息":"已恢复逐个域名询问，保留单独授权");
        });

        LinearLayout app=group(right,"软件更新");
        link(app,"更新渠道",m.updates::channel,()->choose("更新渠道",
            new String[]{"正式版 · 仅接收正式发布","测试版 · 包含预发布，可能不稳定"},
            m.updates.testing()?1:0,i->m.updates.channel(i==1)));
        toggle(app,"自动检查更新","autoCheck",true,()->{
            boolean enabled=!m.prefs.getBoolean("autoCheck",true);
            m.prefs.edit().putBoolean("autoCheck",enabled).apply();
            m.message(enabled?"启动时每天最多检查一次":"自动检查已关闭");
        });
        link(app,"立即检查更新",()->"GitHub",()->m.updates.check(true));
    }
    void open(boolean lyricsFirst){super.open(lyricsFirst?lyricsStart:null);}
    private int size(){return Math.max(0,Math.min(3,(m.prefs.getInt("lyricSize",base+3)-base)/3));}
    private int color(){
        int ink=m.prefs.getInt("lyricColor",Main.PEACH);
        for(int i=0;i<INKS.length;i++)if(ink==INKS[i])return i;
        return 0;
    }
    private int script(){return Math.max(0,Math.min(2,m.prefs.getInt("script",0)));}
    private void choose(String label,String[] values,int selected,java.util.function.IntConsumer apply){
        new LumaDialog(m).setTitle(label).setSingleChoiceItems(values,selected,(d,i)->{
            apply.accept(i);d.dismiss();
        }).setNegativeButton("取消",null).show();
    }
    private void fixedPcm(){
        choose("电视 PCM 输出",Route.pcmModes,Route.pcmMode(m),mode->{
            Runnable save=()->{
                m.prefs.edit().putInt("tvPcmMode",mode).putBoolean("tvPcm48",mode!=Route.AUTO).apply();
                m.message(m.route>=2?"已保存，USB 输出不受影响":"下次打开音频文件时生效");
            };
            if(mode==Route.AUTO){save.run();return;}
            String description=mode==Route.FIXED_51?
                "兼容的 HDMI 功放将持续接收同一格式。保留 5.1 独立声道，立体声只走前置左右，单声道走中置。7.1 将混为 5.1。功放的立体声扩展可能不可用。":
                mode==Route.FIXED_STEREO?"所有音乐将混为双声道，避免多声道直出。如果切换后其他应用也无声，可试用此模式。":
                "保留音源的声道数，切歌时声道布局可能改变。";
            new LumaDialog(m).setTitle(Route.pcmModes[mode])
                .setMessage(description+"\n\n使用 48 kHz / 16 bit PCM，高采样率音源会重采样。USB 输出模式不受影响。")
                .setNegativeButton("取消",null).setPositiveButton("应用",(d,i)->save.run()).show();
        });
    }
    private void failure(){
        String report=m.prefs.getString("lastFailure",null);
        if(report==null){m.message("暂无播放故障记录");return;}
        String when=java.text.DateFormat.getDateTimeInstance().format(new java.util.Date(m.prefs.getLong("failureTime",0)));
        new LumaDialog(m).setTitle("最近播放故障")
            .setMessage(when+"\n\n"+report+"\n\n仅在本机保留最近一次，不记录曲名、路径和账号。")
            .setNeutralButton("清除记录",(d,i)->m.prefs.edit().remove("lastFailure").remove("failureTime").apply())
            .setPositiveButton("完成",null).show();
    }
    private String remaining(){
        long left=m.shelf.deadline-SystemClock.uptimeMillis();
        return left<=0?"关闭":"剩余 "+((left+59999)/60000)+" 分钟";
    }
    private String autoSummary(){
        int n=0;
        for(Entry e:m.catalog.entries)if(m.prefs.getBoolean("scan."+e.id,false))n++;
        return n==0?"关闭":n+" 个目录";
    }
    private void autoScan(){
        ArrayList<Entry> entries=new ArrayList<>();
        for(Entry e:m.catalog.entries){
            if(e.groupOnly()||(!e.local()&&!e.address.contains("/")))continue;
            if(!e.shortcut()&&!m.catalog.folders(e).isEmpty()&&!m.prefs.getBoolean("scan."+e.id,false))continue;
            entries.add(e);
        }
        if(entries.isEmpty()){m.message("请先在「音乐源」中添加具体的音乐目录");return;}
        String[] names=new String[entries.size()];boolean[] checked=new boolean[entries.size()];
        for(int i=0;i<entries.size();i++){
            Entry e=entries.get(i);
            names[i]=e.shortcut()?m.catalog.owner(e).name+" / "+e.name:e.name;
            checked[i]=m.prefs.getBoolean("scan."+e.id,false);
        }
        new LumaDialog(m).setTitle("启动时自动扫描的目录")
            .setMultiChoiceItems(names,checked,(d,i,on)->checked[i]=on)
            .setNegativeButton("取消",null).setPositiveButton("保存",(d,i)->{
                SharedPreferences.Editor edit=m.prefs.edit();
                for(int j=0;j<entries.size();j++)edit.putBoolean("scan."+entries.get(j).id,checked[j]);
                edit.apply();
            }).show();
    }
}
