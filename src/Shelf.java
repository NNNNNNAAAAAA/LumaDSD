package net.lumadsd.tv;

import android.app.*;
import android.content.*;
import android.os.*;
import android.view.View;
import android.widget.*;
import java.util.*;
import java.io.*;
import java.util.concurrent.*;
import java.util.function.*;
import net.lumadsd.tv.Catalog.Entry;

final class Shelf {
    final Main m;
    final Index db;
    final File downloads;
    final ExecutorService serial=Executors.newSingleThreadExecutor();
    final ExecutorService scanner=Executors.newSingleThreadExecutor();
    final ExecutorService transfer=Executors.newSingleThreadExecutor();
    volatile String scanning="",saving="";
    volatile boolean stop,stopCopy,closed;
    private volatile WebAudio.Session copySession;
    final Set<String> obsolete=ConcurrentHashMap.newKeySet();
    long deadline;
    final Runnable alarm;
    Shelf(Main m){
        this.m=m;db=new Index(m);thumbs=new Thumbnails(m);
        downloads=new File(m.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS),"Offline");
        alarm=()->{deadline=0;if(m.song!=null)m.pause(true);m.message("定时播放已暂停");};
    }
    void close(){
        closed=stop=true;cancelCopy();thumbs.close();
        scanner.shutdownNow();transfer.shutdownNow();serial.shutdown();m.timer.removeCallbacks(alarm);
    }
    void post(Runnable r){m.runOnUiThread(()->{if(!closed)r.run();});}
    void info(String s){post(()->m.message(s));}
    Library source(Entry e)throws Exception{
        Library l=new Library(e.address,e.user,Library.crypt(e.cipher,false),m.local);
        l.resolver=m.getContentResolver();return l;
    }
    Library source(String id){
        if(Online.is(id))return m.online.library(id);
        if(id.equals(Index.OFF))return new Library("local","","",downloads);
        if(m.catalog.active!=null&&m.catalog.active.id.equals(id)&&m.lib!=null)return m.lib;
        for(Entry e:m.catalog.entries)if(e.id.equals(id))try{return source(e);}catch(Exception ignored){}
        return null;
    }
    void forget(Entry e){
        obsolete.add(e.id);
        m.prefs.edit().remove("scan."+e.id).apply();
        serial.execute(()->db.remove(e.id));
        if(m.queued(e))m.clearQueue();
        else{
            m.cancelWarm();
            Song now=m.queue.isEmpty()?null:m.queue.get(m.index);
            m.queue.removeIf(s->s.id.equals(e.id));
            m.index=Math.max(0,m.queue.indexOf(now));
        }
    }
    void restore(){
        serial.execute(()->{
            ArrayList<Song> q=db.list(Index.QUEUE);
            post(()->{
                if(!m.queue.isEmpty()||q.isEmpty())return;
                m.queue.addAll(q);
                String key=m.prefs.getString("last","");
                for(int i=0;i<q.size();i++)if(q.get(i).key().equals(key))m.index=i;
                Song s=q.get(m.index);
                m.resumeMs=s.key().equals(key)?m.prefs.getLong("resume",0):0;
                m.title.setText(s.title);m.status.setText("继续播放  ·  "+m.time(m.resumeMs));
                m.syncPlayer();
            });
        });
        ArrayList<Entry> auto=new ArrayList<>();
        for(Entry e:m.catalog.entries)if(m.prefs.getBoolean("scan."+e.id,false))auto.add(e);
        if(!auto.isEmpty())scan(auto,false);
    }
    long remember(){
        if(m.song==null)return m.resumeMs;
        long pos=m.song.checkpoint();
        m.prefs.edit().putString("last",m.song.item.key()).putLong("resume",pos).apply();
        return pos;
    }
    void select(String title,String[] names,IntConsumer action){
        if(names.length==0){m.message("这里还没有内容");return;}
        new LumaDialog(m).setTitle(title).setItems(names,(d,i)->action.accept(i)).setNegativeButton("返回",null).show();
    }
    void input(String title,String hint,Consumer<String> action){
        input(title,hint,"",action);
    }
    void input(String title,String hint,String value,Consumer<String> action){
        LinearLayout l=m.line(true);l.setPadding(m.px(18),0,m.px(18),0);
        EditText t=m.input(l,hint,value,false);
        if(t.length()>0)t.setSelection(t.length());
        new LumaDialog(m).setTitle(title).setView(l).setNegativeButton("取消",null)
            .setPositiveButton("确定",(d,i)->{String v=t.getText().toString().trim();if(!v.isEmpty())action.accept(v);}).show();
    }
    final Thumbnails thumbs;
    CollectionPage page;
    void menu(){
        if(browsing()&&page.inQueue())page.backFromQueue();
        if(page!=null)page.exitDiscovery();
        openPage();
    }
    void discover(){
        boolean files=!browsing();
        if(!files&&page.inQueue())page.backFromQueue();
        openPage();
        page.showDiscovery(files,-1);
    }
    void queuePage(){
        boolean fromLibrary=browsing();
        boolean fromPlayer=(Main.PHONE?m.playerPanel:m.lyrics.panel).getVisibility()==View.VISIBLE;
        openPage();
        page.showQueue(fromLibrary,fromPlayer);
    }
    private void openPage(){
        if(page==null){
            page=new CollectionPage(m);
            m.libraryPanel.addView(page,0,new LinearLayout.LayoutParams(-1,0,1));
        }
        m.filesPanel.setVisibility(View.GONE);
        page.setVisibility(View.VISIBLE);
        m.expand(false);
        page.refresh(true);
    }
    boolean browsing(){return page!=null&&page.getVisibility()==View.VISIBLE;}
    void dismissMenu(){
        if(!browsing())return;
        if(page.inQueue())page.backFromQueue();
        suspendPage();
        if(!Main.PHONE)m.sources.list().requestFocus();
    }
    void suspendPage(){
        page.remember();page.hideSearch();page.setVisibility(View.GONE);m.filesPanel.setVisibility(View.VISIBLE);
        m.styleDiscovery();
    }
    void resumePage(){
        m.filesPanel.setVisibility(View.GONE);page.setVisibility(View.VISIBLE);
        page.render(true);
        if(!Main.PHONE)page.focusList();
    }
    void changed(){if(browsing())page.refresh(false);}
    void timer(){
        int[] values={15,30,45,60,90,0};
        select("定时暂停",new String[]{"15 分钟","30 分钟","45 分钟","60 分钟","90 分钟","取消定时"},i->{
            m.timer.removeCallbacks(alarm);deadline=0;
            if(values[i]!=0){deadline=SystemClock.uptimeMillis()+values[i]*60000L;m.timer.postAtTime(alarm,deadline);}
            m.message(values[i]==0?"已取消定时":values[i]+" 分钟后暂停");
        });
    }
    void current(){
        if(m.queue.isEmpty()){m.message("请先选择一首歌曲");return;}
        actions(m.queue.get(m.index),null);
    }
    void actions(Song s,String list){
        actions(s,list,null,null);
    }
    // Unplayed web results must retain their playback descriptor only when saved.
    void actions(Song s,String list,Online.Selection row,Consumer<Runnable> prepare){
        boolean fav=db.has(Index.FAV,s);
        boolean playing=m.song!=null&&m.song.item.key().equals(s.key());
        Map<String,String> credits=Artists.credits(s.artist);
        Map<String,String> saved=db.artists();
        ArrayList<String> labels=new ArrayList<>();
        labels.add(fav?"取消收藏歌曲":"收藏歌曲");
        if(credits.size()==1){
            String key=credits.keySet().iterator().next();
            labels.add((saved.containsKey(key)?"取消收藏艺术家":"收藏艺术家")+" · "+credits.get(key));
        }else if(!credits.isEmpty())labels.add("收藏艺术家 · 选择歌手");
        else if(!Online.is(s.id)&&!s.cue)labels.add("读取标签并收藏艺术家");
        boolean probe=!Online.is(s.id)&&!s.cue;
        int viewAlbum=labels.size();
        String album=s.album.trim();
        labels.add("查看专辑"+(!album.isEmpty()?"\n"+album:probe||row==null||row.hasAlbum()?"":"\n音源未提供专辑"));
        int viewArtist=labels.size();
        labels.add("查看歌手"+(credits.size()==1?"\n"+credits.values().iterator().next():
            credits.size()>1?"\n选择歌手":probe?"":"\n未标注歌手"));
        boolean correct=prepare==null&&browsing()&&page.state.tile!=null&&page.state.tile.genre()&&page.shown.contains(s);
        int editGenre=correct?labels.size():-1;
        if(correct)labels.add("调整流派\n仅修改本机分类");
        if(credits.size()==1){
            String key=credits.keySet().iterator().next();
            labels.add((db.excludedArtists().containsKey(key)?"恢复推荐歌手":"排除歌手")+"\n"+credits.get(key));
        }else if(!credits.isEmpty())labels.add("排除或恢复歌手\n选择合唱中的一位歌手");
        else if(probe)labels.add("读取标签并排除歌手");
        int excludeAction=!credits.isEmpty()||probe?labels.size()-1:-1;
        int extra=labels.size();
        if(prepare==null)Collections.addAll(labels,"添加到歌单",playing?"歌词设置与匹配":"播放并查看歌词",
            Online.is(s.id)?"在线音源设置":s.id.equals(Index.OFF)?"移除离线副本":"下载到本机");
        int onlineDownload=labels.size();
        if(Online.is(s.id))labels.add(saving.isEmpty()?"下载到本机":"查看下载进度");
        int tags=labels.size();
        if(s.mp3())labels.add("标签与乱码修复");
        if(list!=null)labels.add("从当前列表移除");
        select(s.title,labels.toArray(new String[0]),i->{
            if(Online.is(s.id)&&i==onlineDownload){
                if(!saving.isEmpty()){offline();return;}
                new LumaDialog(m).setTitle("下载到本机？")
                    .setMessage(s.title+"\n按当前音质保存到「曲库 → 更多 → 离线下载」。请仅保存你有权下载的音频。")
                    .setNegativeButton("取消",null).setPositiveButton("下载",(d,n)->{
                        if(prepare==null)download(s);else prepare.accept(()->download(s));
                    }).show();
                return;
            }
            if(s.mp3()&&i==tags){inspectTags(s);return;}
            if(i==0){
                if(fav){db.unlink(Index.FAV,s);m.message("已取消收藏歌曲");favoritesChanged();}
                else saveFavorite(s,prepare,null,null);
                return;
            }
            if(i==viewArtist||i==viewAlbum){
                viewRelated(s,row,i==viewAlbum,credits,probe);return;
            }
            if(i==editGenre){page.discovery.correctGenre(s);return;}
            if(i==excludeAction){
                if(credits.isEmpty())readTags(s,copy->pickExclusion(Artists.credits(copy.artist)));
                else pickExclusion(credits);
                return;
            }
            if(i<extra){chooseArtist(s,credits,prepare,false);return;}
            switch(i-extra){
                case 0:playlists(s);break;
                case 1:
                    if(!playing){m.play(new ArrayList<>(Collections.singletonList(s)),0);m.expand(true);}
                    else if(m.song!=null&&m.song.item.key().equals(s.key()))m.lyrics.settings();
                    else m.message("曲目已切换，请重新打开");
                    break;
                case 2:if(Online.is(s.id))m.online.open();else if(s.id.equals(Index.OFF))removeCopy(s);else download(s);break;
                default:if(list!=null){db.unlink(list,s);m.message("已移除");changed();}break;
            }
        });
    }
    private void viewRelated(Song s,Online.Selection row,boolean album,Map<String,String> credits,boolean probe){
        if(probe&&(album?s.album.trim().isEmpty():credits.isEmpty())){
            readTags(s,copy->viewRelated(copy,null,album,Artists.credits(copy.artist),false));
            return;
        }
        if(album){
            if(s.album.trim().isEmpty()&&(row==null?!Online.is(s.id):!row.hasAlbum())){
                m.message("这首歌没有专辑信息");return;
            }
            related(s,row,null,s.album.trim());return;
        }
        if(credits.isEmpty()){m.message("这首歌没有歌手信息");return;}
        String[] keys=credits.keySet().toArray(new String[0]);
        IntConsumer open=i->related(s,row,keys[i],credits.get(keys[i]));
        if(keys.length==1)open.accept(0);
        else select("选择歌手",credits.values().toArray(new String[0]),open);
    }
    private void related(Song s,Online.Selection row,String artist,String name){
        if(Online.is(s.id)){m.online.related(s,row,artist,name);return;}
        boolean fromLibrary=browsing(),fromPlayer=m.libraryPanel.getVisibility()!=View.VISIBLE;
        if(!fromLibrary)openPage();
        else if(fromPlayer)m.expand(false);
        page.related(s,artist,name,fromLibrary,fromPlayer);
    }
    private void readTags(Song s,Consumer<Song> done){
        Library lib=source(s.id);
        if(lib==null){m.message("音乐源不可用");return;}
        m.message("正在读取歌曲标签…");
        m.extras.execute(()->{
            Song copy=new Song(s.id,s.path);copy.art=s.art;copy.lrc=s.lrc;
            Engine.probe(m,lib,copy);
            post(()->done.accept(copy));
        });
    }
    private void saveFavorite(Song s,Consumer<Runnable> prepare,String key,String name){
        Runnable task=()->{
            if(obsolete.contains(s.id)||Online.is(s.id)&&!m.online.enabled(s.id)){
                m.message("音乐源不可用");return;
            }
            if(key==null)db.add(Index.FAV,s);
            else{db.put(s,0);db.artist(key,name,true);}
            m.message(key==null?"已收藏歌曲":"已收藏艺术家 · "+name);
            if(prepare!=null||browsing()&&page.inQueue())changed();else favoritesChanged();
        };
        if(prepare==null)task.run();else prepare.accept(task);
    }
    void toggleArtist(String key,String name){
        boolean add=!db.artists().containsKey(key);
        db.artist(key,name,add);
        m.message((add?"已收藏艺术家 · ":"已取消收藏艺术家 · ")+name);favoritesChanged();
    }
    void pickExclusion(Map<String,String> credits){
        if(credits.isEmpty()){m.message("这首歌没有歌手信息");return;}
        String[] keys=credits.keySet().toArray(new String[0]);
        if(keys.length==1){toggleExclusion(keys[0],credits.get(keys[0]));return;}
        Map<String,String> excluded=db.excludedArtists();
        String[] labels=new String[keys.length];
        for(int i=0;i<keys.length;i++)labels[i]=(excluded.containsKey(keys[i])?"恢复推荐 · ":"排除 · ")+credits.get(keys[i]);
        select("选择歌手",labels,i->toggleExclusion(keys[i],credits.get(keys[i])));
    }
    void toggleExclusion(String key,String name){
        if(key.isEmpty())return;
        boolean add=!db.excludedArtists().containsKey(key);
        db.exclude(key,name,add);
        m.message((add?"发现已排除 · ":"已恢复推荐 · ")+name);
        if(page!=null)page.exclusionsChanged();
    }
    private void favoritesChanged(){
        if(!browsing())return;
        if(page.loading){changed();return;}
        page.remember();
        page.artists.saved.clear();page.artists.saved.putAll(db.artists());
        page.favorites=db.favoriteKeys();
        page.render(true);
    }
    private void chooseArtist(Song s,Map<String,String> credits,Consumer<Runnable> prepare,boolean showNames){
        if(credits.isEmpty()){
            readTags(s,copy->{
                Map<String,String> names=Artists.credits(copy.artist);
                if(names.isEmpty()){m.message("未读取到艺术家标签");return;}
                chooseArtist(copy,names,null,true);
            });
            return;
        }
        Map<String,String> saved=db.artists();
        String[] keys=credits.keySet().toArray(new String[0]);
        String[] choices=Arrays.stream(keys).map(k->(saved.containsKey(k)?"取消收藏 · ":"收藏 · ")+credits.get(k)).toArray(String[]::new);
        IntConsumer choose=i->{
            String key=keys[i],name=credits.get(key);
            if(saved.containsKey(key))toggleArtist(key,name);else saveFavorite(s,prepare,key,name);
        };
        if(keys.length==1&&!showNames)choose.accept(0);
        else select("选择艺术家",choices,choose);
    }
    private void inspectTags(Song selected){
        if(selected.repaired()){tagDialog(selected,selected,true);return;}
        // Versions 0.9.0 and 0.9.1 may have saved corrected labels instead of the original bytes.
        Library lib=source(selected.id);
        if(lib==null){tagDialog(selected,selected,false);return;}
        Song probe=new Song(selected.id,selected.path);
        m.message("正在读取原始标签…");
        m.extras.execute(()->{
            boolean ok=Engine.probe(m,lib,probe);
            post(()->{
                if(!m.isFinishing()&&!obsolete.contains(selected.id))
                    tagDialog(selected,ok?probe:selected,ok);
            });
        });
    }
    private void tagDialog(Song selected,Song data,boolean verified){
        StringBuilder text=new StringBuilder();
        String[] names={"歌名","歌手","专辑"};
        for(int i=0;i<3;i++){
            String raw=data.rawTag(i),fixed=TagText.repair(raw,data.path);
            text.append(names[i]).append("    ").append(raw.isEmpty()?"未填写":raw).append("\n");
            if(!raw.equals(fixed))text.append("修复后    ").append(fixed).append("\n");
            text.append("\n");
        }
        text.append(!verified?"无法读取文件，仅显示索引内容。":
            !data.repaired()?"未发现可自动修复的乱码。":
            "当前显示"+(data.original()?"原文":"修复结果")+"。仅影响本机这首歌，不修改音乐文件。");
        AlertDialog.Builder d=new LumaDialog(m).setTitle("MP3 标签").setMessage(text)
            .setNegativeButton("关闭",null);
        if(verified&&data.repaired())d.setPositiveButton(data.original()?"使用修复结果":"显示原文",
            (dlg,i)->applyTags(selected,data,!data.original()));
        d.show();
    }
    private void applyTags(Song selected,Song data,boolean useRaw){
        SharedPreferences.Editor edit=m.prefs.edit();
        if(useRaw)edit.putBoolean(data.tagKey(),true);else edit.remove(data.tagKey());
        edit.apply();
        data.original(useRaw);
        if(selected!=data)selected.copyTags(data);
        for(Song inQueue:m.queue)if(inQueue.key().equals(selected.key())&&inQueue!=selected)
            inQueue.copyTags(data);
        if(!m.queue.isEmpty()&&m.queue.get(m.index).key().equals(selected.key())){
            m.title.setText(data.title);
            if(m.song!=null)m.playingStatus();
            m.syncPlayer();
        }
        serial.execute(()->{db.updateTags(selected);post(this::changed);});
        m.message(useRaw?"已显示原始标签":"已使用修复结果");
    }
    void playlists(Song song){
        ArrayList<String> names=new ArrayList<>(Arrays.asList(db.words("SELECT DISTINCT name FROM lists WHERE name LIKE 'p:%' ORDER BY name")));
        String[] display=new String[names.size()+1];
        for(int i=0;i<names.size();i++)display[i]=names.get(i).substring(2);
        display[names.size()]="＋ 新建歌单";
        select("我的歌单",display,i->{
            if(i==names.size())input("创建歌单","歌单名称",v->{db.add("p:"+v,song);m.message("已添加到 "+v);changed();});
            else {db.add(names.get(i),song);m.message("已添加到 "+display[i]);changed();}
        });
    }
    void scanMenu(){
        if(!scanning.isEmpty()){
            new LumaDialog(m).setTitle(scanning).setPositiveButton("继续扫描",null)
                .setNegativeButton("停止",(d,i)->stop=true).show();return;
        }
        ArrayList<Entry> groups=new ArrayList<>();
        for(Entry e:m.catalog.entries)if(!e.shortcut())groups.add(e);
        select("选择要扫描的音乐库",groups.stream().map(e->e.name).toArray(String[]::new),i->{
            Entry g=groups.get(i);
            ArrayList<Entry> roots=m.catalog.folders(g);
            if(roots.isEmpty()&&!g.groupOnly())roots.add(g);
            if(roots.isEmpty()){m.message("请先添加目录");return;}
            if(roots.stream().anyMatch(e->!e.local()&&!e.address.contains("/"))){
                m.message("请进入共享文件夹，先将音乐目录添加到库中");return;
            }
            new LumaDialog(m).setTitle(g.name).setMessage("递归读取 "+roots.size()+" 个目录的音乐标签和 CUE。只在本机建立索引，大型音乐库可能耗时较长。")
                .setNegativeButton("取消",null).setPositiveButton("开始扫描",(d,n)->scan(roots,true)).show();
        });
    }
    void scan(ArrayList<Entry> roots,boolean manual){
        if(!scanning.isEmpty())return;
        scanning="准备中";stop=false;
        if(manual)m.message("已开始扫描，进度可在曲库查看");
        for(Entry e:roots)obsolete.remove(e.id);
        scanner.execute(()->{
            int count=0,errors=0;
            try{
                for(Entry e:roots){
                    if(stop)break;
                    if(obsolete.contains(e.id))continue;
                    long stamp=System.currentTimeMillis();
                    Library lib;
                    try{lib=source(e);}catch(Exception ex){errors++;continue;}
                    ArrayDeque<String> dirs=new ArrayDeque<>();dirs.add(e.root);
                    int before=errors;
                    while(!dirs.isEmpty()&&!stop&&!obsolete.contains(e.id)){
                        String dir=dirs.removeFirst();
                        scanning=e.name+"  ·  "+count+" 首";
                        Library.Folder f;
                        try{f=lib.list(dir,true);}catch(Exception ex){errors++;continue;}
                        if(f.art!=null)thumbs.directory(lib,f.song(e.id,dir,"folder"));
                        Map<String,Song> split=new HashMap<>();
                        for(String cue:f.cues){
                            if(stop||obsolete.contains(e.id))break;
                            try{
                                for(Song s:lib.cue(e.id,dir,f,cue,m.prefs)){
                                    if(stop||obsolete.contains(e.id))break;
                                    Song disc=split.get(s.file());
                                    if(disc==null){
                                        disc=new Song(s.id,s.path);
                                        if(manual||s.art.isEmpty())Engine.probe(m,lib,disc);
                                        split.put(s.file(),disc);
                                    }
                                    s.copyAudio(disc);
                                    if(s.genre.isEmpty())s.genre=disc.genre;
                                    db.put(s,stamp);count++;
                                }
                            }catch(Exception ex){errors++;}
                        }
                        for(String name:f.items){
                            if(stop||obsolete.contains(e.id))break;
                            if(name.endsWith("/")){
                                if(dir.length()<2048&&dir.chars().filter(c->c=='/').count()<64)dirs.add(dir+name);
                                continue;
                            }
                            if(!Library.audio(name)||split.containsKey(name))continue;
                            Song s=f.song(e.id,dir,name);
                            String fingerprint=f.versions.get(name);
                            // Upgrade old audio headers only on a user-initiated scan.
                            if(fingerprint!=null){
                                String previous="art1/"+fingerprint;
                                fingerprint="audio2/"+fingerprint;
                                if(db.unchanged(s,stamp,fingerprint,manual?fingerprint:previous)){count++;continue;}
                            }
                            if(!Engine.probe(m,lib,s))fingerprint=null;
                            if(stop||obsolete.contains(e.id))break;
                            db.put(s,stamp,fingerprint);count++;scanning=e.name+"  ·  "+count+" 首";
                        }
                    }
                    if(obsolete.contains(e.id))db.remove(e.id);
                    else if(!stop&&before==errors){
                        db.db().execSQL("UPDATE music SET scan=-1 WHERE lib=? AND scan>0 AND scan<>?",new Object[]{e.id,stamp});
                        db.db().delete("music","lib=? AND scan<0 AND k NOT IN (SELECT k FROM lists)",new String[]{e.id});
                        db.removeOrphans();
                    }
                }
                if(manual||errors>0)info((stop?"已停止":"扫描完成")+"  ·  "+count+" 首"+(errors>0?"  ·  "+errors+" 项无法读取":""));
            }catch(RuntimeException ex){info("扫描中断，请检查设备存储");}
            finally{scanning="";post(this::changed);}
        });
    }
    private void cancelCopy(){
        stopCopy=true;
        WebAudio.Session current=copySession;
        if(current!=null)current.cancel();
    }
    void offline(){
        if(!saving.isEmpty()){
            WebAudio.Session current=copySession;
            AlertDialog dialog=new LumaDialog(m).setTitle("正在下载").setMessage(saving)
                .setPositiveButton("查看已下载",(d,i)->copies())
                .setNegativeButton("取消下载",(d,i)->{if(current==copySession)cancelCopy();}).show();
            Runnable tick=new Runnable(){
                public void run(){
                    if(!dialog.isShowing()||closed)return;
                    if(current!=copySession||saving.isEmpty()){dialog.dismiss();return;}
                    dialog.setMessage(saving);m.timer.postDelayed(this,400);
                }
            };
            m.timer.post(tick);
        }else copies();
    }
    void copies(){menu();page.downloads();}
    void download(Song s){
        if(!saving.isEmpty()){m.message("请等待当前下载完成");return;}
        Library l=source(s.id);
        if(l==null){m.message("原音乐库不可用");return;}
        if(s.cue){
            new LumaDialog(m).setTitle("下载整轨文件？").setMessage("保留原始音质，离线条目按此分轨播放。")
                .setNegativeButton("取消",null).setPositiveButton("下载",(d,i)->copy(l,s)).show();
        }else copy(l,s);
    }
    void copy(Library lib,Song s){
        if(closed||!saving.isEmpty())return;
        WebAudio.Session session=new WebAudio.Session();
        copySession=session;stopCopy=false;
        saving=s.title+"  ·  连接中";m.message("开始下载，进度可在曲库查看");
        transfer.execute(()->{
            String folder=UUID.nameUUIDFromBytes(s.key().getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
            File dir=new File(downloads,folder);
            File file=new File(dir,"audio."+s.format().toLowerCase(Locale.ROOT)),part=new File(dir,"audio.part");
            boolean online=lib.online!=null,created=false;
            BooleanSupplier cancelled=()->stopCopy||obsolete.contains(s.id)||online&&!m.online.enabled(s.id);
            try{
                if(!dir.isDirectory()&&!dir.mkdirs())throw new IOException();
                if(online){
                    File[] prior=dir.listFiles(f->f.isFile()&&f.getName().matches("audio\\.[a-z0-9]+")
                        &&!f.equals(part)&&!f.getName().endsWith(".lrc"));
                    if(prior!=null&&prior.length>0){info("已下载，请在「离线下载」查看或移除后重新下载");return;}
                }
                if(!file.isFile()){
                    try(Library.Input in=lib.new Input(s.path,online,session)){
                        String ext=OfflineFile.write(in,in.size,part,cancelled,p->saving=s.title+"  ·  "+p+"%");
                        if(online)file=new File(dir,"audio."+ext);
                    }
                    if(cancelled.getAsBoolean())throw new InterruptedIOException();
                    if(!part.renameTo(file))throw new IOException();
                    created=true;
                }
                Song saved=new Song(Index.OFF,folder+"/"+file.getName());
                saved.title=s.title;saved.artist=s.artist;saved.album=s.album;saved.genre=s.genre;
                if(!online)saved.copyAudio(s);
                saved.from=s.from;saved.to=s.to;saved.cue=s.cue;
                if(!s.cue&&!Engine.probe(m,new Library("local","","",downloads),saved)&&online)
                    throw new OfflineFile.Problem("未能识别有效音频，未保存");
                if(cancelled.getAsBoolean())throw new InterruptedIOException();
                File cover=new File(dir,"cover.jpg");
                if((!online&&copySide(lib,s.dir(),s.art,cover))||copyCache(Covers.cache(m,s),cover)){
                    saved.art="cover.jpg";thumbs.directory(new Library("local","","",downloads),saved);
                }
                if(!online&&copySide(lib,s.dir(),s.lrc,new File(dir,"audio.lrc")))saved.lrc="audio.lrc";
                File before=m.lyrics.cache(s),after=m.lyrics.cache(saved);
                if(copyCache(before,after)){
                    String from=before.getName(),to=after.getName();
                    m.prefs.edit().putBoolean("manual."+to,m.prefs.getBoolean("manual."+from,false))
                        .putString("lyricBy."+to,m.prefs.getString("lyricBy."+from,""))
                        .putLong("offset."+to,m.prefs.getLong("offset."+from,0)).apply();
                }
                if(cancelled.getAsBoolean())throw new InterruptedIOException();
                db.put(saved,1);created=false;info("下载完成，已加入离线下载");
            }catch(Exception ex){
                info(stopCopy?"已取消下载":ex instanceof OfflineFile.Problem||ex instanceof WebAudio.Problem?
                    ex.getMessage():"下载失败，请检查连接和剩余空间");
            }finally{
                if(created)file.delete();
                part.delete();copySession=null;saving="";post(this::changed);
            }
        });
    }
    boolean copyCache(File from,File to){
        if(!from.isFile()||from.equals(to))return false;
        try{
            java.nio.file.Files.copy(from.toPath(),to.toPath(),java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            return true;
        }catch(IOException ignored){return false;}
    }
    boolean copySide(Library lib,String path,String name,File dest){
        if(name.isEmpty())return false;
        try{
            byte[] data=lib.cover(path+name);
            if(data!=null)try(FileOutputStream out=new FileOutputStream(dest)){out.write(data);return true;}
        }catch(Exception ignored){}
        return false;
    }
    void removeCopy(Song s){
        new LumaDialog(m).setTitle("仅删除本机下载副本？").setNegativeButton("取消",null)
            .setPositiveButton("删除",(d,i)->{
                if(m.queue.stream().anyMatch(t->t.key().equals(s.key())))m.clearQueue();
                if(!s.path.matches("[a-f0-9-]{36}/audio\\.[a-z0-9]+"))return;
                File audio=new File(downloads,s.path),dir=audio.getParentFile();
                if(audio.isFile()&&!audio.delete()){m.message("无法删除副本");return;}
                new File(dir,"cover.jpg").delete();new File(dir,"audio.lrc").delete();dir.delete();
                File cached=m.lyrics.cache(s);cached.delete();
                Lyrics.forget(m.prefs.edit(),cached.getName()).remove("offset."+cached.getName()).apply();
                db.db().delete("music","k=?",new String[]{s.key()});db.db().delete("lists","k=?",new String[]{s.key()});
                db.removeOrphans();
                m.message("已删除离线副本");changed();
            }).show();
    }
}
