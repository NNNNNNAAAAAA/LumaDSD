package net.lumadsd.tv;

import android.app.AlertDialog;
import java.util.*;

final class CueMenu {
    final Main ui;
    final Library origin;
    final Library.Folder folder;
    final String id,dir,name,key;
    byte[] raw;
    CueMenu(Main m,String cue){
        ui=m;origin=m.lib;folder=m.current;
        id=m.catalog.active.id;dir=m.dir;name=cue;
        key=CueText.key(id,dir+name);
    }
    boolean valid(){return !ui.isDestroyed()&&folder==ui.current;}
    void open(boolean manual){
        ui.browser.execute(()->{
            try{raw=origin.small(dir+name,1024*1024);}catch(Exception ignored){}
            ui.runOnUiThread(()->{
                if(!valid())return;
                if(raw==null){ui.message("无法读取 CUE，文件为空或超过 1 MB");return;}
                if(manual)choose();else decode(ui.prefs.getString(key,""),false);
            });
        });
    }
    void choose(){
        ui.shelf.select("CUE 编码 · 仅此文件",CueText.CHOICES,i->decode(i==0?"":CueText.CHOICES[i],true));
    }
    void decode(String choice,boolean preview){
        ui.browser.execute(()->{
            try{
                CueText text=CueText.read(raw,folder.audioFiles(),choice);
                ArrayList<Song> tracks=origin.split(id,dir,folder,text);
                ui.runOnUiThread(()->{if(valid())show(text,tracks,choice,preview);});
            }catch(RuntimeException ex){
                ui.runOnUiThread(()->{if(valid()){ui.message("无法按此编码解读，请选择其他编码");choose();}});
            }
        });
    }
    void show(CueText text,ArrayList<Song> songs,String choice,boolean preview){
        String tag=(choice.isEmpty()?"自动 · ":"")+text.encoding+(text.repaired?" · 已修复":"");
        if(songs.isEmpty()){
            new AlertDialog.Builder(ui).setTitle(tag).setMessage("没有找到可播放的分轨。请检查同目录的音频文件名、INDEX 01 和编码。")
                .setNegativeButton("返回",null).setPositiveButton("切换编码",(d,i)->choose()).show();return;
        }
        if(preview){
            StringBuilder sample=new StringBuilder();
            if(!songs.get(0).album.isEmpty())sample.append(songs.get(0).album).append("\n\n");
            for(int i=0;i<Math.min(4,songs.size());i++)sample.append(songs.get(i).label()).append('\n');
            new AlertDialog.Builder(ui).setTitle(tag).setMessage(sample.toString())
                .setNegativeButton("取消",null).setNeutralButton("换一种",(d,i)->choose())
                .setPositiveButton("应用并记住",(d,i)->{
                    if(!valid())return;
                    ui.prefs.edit().putString(key,choice).apply();
                    ui.shelf.serial.execute(()->{for(Song s:songs)ui.shelf.db.put(s,0);});
                    show(text,songs,choice,false);
                }).show();
            return;
        }
        String[] names=songs.stream().map(Song::label).toArray(String[]::new);
        AlertDialog dlg=new AlertDialog.Builder(ui).setTitle(Song.stem(name)+"  ·  "+songs.size()+" 首\n"+tag)
            .setItems(names,(d,i)->ui.play(songs,i)).setNegativeButton("返回",null)
            .setNeutralButton("切换编码",(d,i)->choose())
            .setPositiveButton("随机播放",(d,i)->{Collections.shuffle(songs);ui.play(songs,0);}).create();
        dlg.show();
        dlg.getListView().setOnItemLongClickListener((v,row,i,id)->{dlg.dismiss();ui.shelf.actions(songs.get(i),null);return true;});
    }
}
