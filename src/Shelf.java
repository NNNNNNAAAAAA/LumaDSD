package net.lumadsd.tv;

import android.app.*;
import android.content.*;
import android.database.DatabaseUtils;
import android.os.*;
import android.view.*;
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
    final Set<String> obsolete=ConcurrentHashMap.newKeySet();
    long deadline;
    final Runnable alarm;
    Shelf(Main m){
        this.m=m;db=new Index(m);
        downloads=new File(m.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS),"Offline");
        alarm=()->{deadline=0;if(m.song!=null)m.pause(true);m.message("定时播放已暂停");};
    }
    void close(){
        closed=stop=stopCopy=true;
        scanner.shutdownNow();transfer.shutdownNow();serial.shutdown();m.timer.removeCallbacks(alarm);
    }
    void post(Runnable r){m.runOnUiThread(()->{if(!closed)r.run();});}
    void info(String s){post(()->m.message(s));}
    Library source(Entry e)throws Exception{
        Library l=new Library(e.address,e.user,Library.crypt(e.cipher,false),m.local);
        l.resolver=m.getContentResolver();return l;
    }
    Library source(String id){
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
    void remember(){
        if(m.song==null)return;
        long pos=m.song.position();
        m.prefs.edit().putString("last",m.song.item.key()).putLong("resume",pos).apply();
    }
    void select(String title,String[] names,IntConsumer action){
        if(names.length==0){m.message("这里还没有内容");return;}
        new AlertDialog.Builder(m).setTitle(title).setItems(names,(d,i)->action.accept(i)).setNegativeButton("返回",null).show();
    }
    void input(String title,String hint,Consumer<String> action){
        LinearLayout l=m.line(true);l.setPadding(m.px(18),0,m.px(18),0);
        EditText t=m.input(l,hint,"",false);
        new AlertDialog.Builder(m).setTitle(title).setView(l).setNegativeButton("取消",null)
            .setPositiveButton("确定",(d,i)->{String v=t.getText().toString().trim();if(!v.isEmpty())action.accept(v);}).show();
    }
    void menu(){
        String count=Long.toString(DatabaseUtils.longForQuery(db.db(),"SELECT count(*) FROM "+Index.VISIBLE,null));
        String timer=deadline==0?"定时停止":"定时停止  ·  剩余 "+Math.max(1,(deadline-SystemClock.uptimeMillis())/60000)+" 分钟";
        select("曲库  ·  "+count+" 首",new String[]{"搜索歌曲、歌手、专辑","全部歌曲","歌手","专辑","流派","收藏","我的歌单","最近播放",
            saving.isEmpty()?"离线下载":"正在下载  ·  "+saving,scanning.isEmpty()?"扫描音乐库":"正在扫描  ·  "+scanning,"当前歌曲与歌词",timer,"音频输出与链路","在线封面匹配  ·  "+(m.prefs.getBoolean("covers",false)?"开":"关"),"按音乐库查看"},i->{
            switch(i){
                case 0:input("全库搜索","歌名、歌手、专辑、路径",q->{
                    String a="%"+q+"%";
                    show(q,db.query("WHERE title LIKE ? OR artist LIKE ? OR album LIKE ? OR path LIKE ?"+Index.ORDER,a,a,a,a),null);
                });break;
                case 1:show("全部歌曲",db.query(Index.ORDER),null);break;
                case 2:category("歌手","artist");break;
                case 3:category("专辑","album");break;
                case 4:category("流派","genre");break;
                case 5:show("收藏",db.list(Index.FAV),Index.FAV);break;
                case 6:playlists(null);break;
                case 7:show("最近播放",db.list(Index.REC),Index.REC);break;
                case 8:offline();break;
                case 9:scanMenu();break;
                case 10:current();break;
                case 11:timer();break;
                case 12:Route.menu(m);break;
                case 13:Covers.toggle(m);break;
                case 14:byLibrary();break;
            }
        });
    }
    void byLibrary(){
        ArrayList<Entry> groups=new ArrayList<>();
        for(Entry e:m.catalog.entries)if(!e.shortcut())groups.add(e);
        select("按音乐库查看",groups.stream().map(e->e.name).toArray(String[]::new),i->{
            Entry g=groups.get(i);
            ArrayList<Entry> roots=m.catalog.folders(g);roots.add(g);
            String[] ids=roots.stream().map(e->e.id).toArray(String[]::new);
            String args=String.join(",",Collections.nCopies(ids.length,"?"));
            show(g.name,db.query("WHERE lib IN ("+args+")"+Index.ORDER,ids),null);
        });
    }
    void category(String label,String col){
        String[] values=db.words("SELECT DISTINCT "+col+" FROM "+Index.VISIBLE+" ORDER BY "+col+" COLLATE NOCASE");
        String[] display=values.clone();
        if(display.length>0&&display[0].isEmpty())display[0]="未标注";
        select(label,display,i->show(display[i],db.query("WHERE "+col+"=?"+Index.ORDER,values[i]),null));
    }
    void timer(){
        int[] values={15,30,45,60,90,0};
        select("定时暂停",new String[]{"15 分钟","30 分钟","45 分钟","60 分钟","90 分钟","取消定时"},i->{
            m.timer.removeCallbacks(alarm);deadline=0;
            if(values[i]!=0){deadline=SystemClock.uptimeMillis()+values[i]*60000L;m.timer.postAtTime(alarm,deadline);}
            m.message(values[i]==0?"已取消定时":values[i]+" 分钟后暂停");
        });
    }
    void current(){
        if(m.queue.isEmpty()){m.lyrics.settings();return;}
        actions(m.queue.get(m.index),null);
    }
    void show(String title,ArrayList<Song> songs,String list){
        if(songs.isEmpty()){m.message("暂无歌曲，可在曲库中选择扫描音乐库");return;}
        String[] rows=new String[songs.size()];
        for(int i=0;i<rows.length;i++)rows[i]=songs.get(i).label();
        AlertDialog dlg=new AlertDialog.Builder(m).setTitle(title+"  ·  "+rows.length)
            .setItems(rows,(d,i)->m.play(songs,i)).setNegativeButton("返回",null)
            .setNeutralButton("随机播放",(d,i)->{Collections.shuffle(songs);m.play(songs,0);}).create();
        dlg.show();
        dlg.getListView().setOnItemLongClickListener((v,row,i,id)->{dlg.dismiss();actions(songs.get(i),list);return true;});
    }
    void actions(Song s,String list){
        boolean fav=db.has(Index.FAV,s);
        boolean playing=m.song!=null&&m.song.item.key().equals(s.key());
        ArrayList<String> labels=new ArrayList<>(Arrays.asList(fav?"取消收藏":"加入收藏","添加到歌单",playing?"歌词设置与匹配":"播放并查看歌词","定时停止","音频链路",s.id.equals(Index.OFF)?"移除离线副本":"下载到本机"));
        if(list!=null)labels.add("从当前列表移除");
        select(s.title,labels.toArray(new String[0]),i->{
            switch(i){
                case 0:if(fav)db.unlink(Index.FAV,s);else db.add(Index.FAV,s);m.message(fav?"已取消收藏":"已收藏");break;
                case 1:playlists(s);break;
                case 2:if(playing)m.lyrics.settings();else m.play(new ArrayList<>(Collections.singletonList(s)),0);break;
                case 3:timer();break;
                case 4:Route.menu(m);break;
                case 5:if(s.id.equals(Index.OFF))removeCopy(s);else download(s);break;
                case 6:db.unlink(list,s);m.message("已移除");break;
            }
        });
    }
    void playlists(Song song){
        ArrayList<String> names=new ArrayList<>(Arrays.asList(db.words("SELECT DISTINCT name FROM lists WHERE name LIKE 'p:%' ORDER BY name")));
        String[] display=new String[names.size()+(song==null?0:1)];
        for(int i=0;i<names.size();i++)display[i]=names.get(i).substring(2);
        if(song!=null)display[names.size()]="＋ 新建歌单";
        select("我的歌单",display,i->{
            if(song==null)show(display[i],db.list(names.get(i)),names.get(i));
            else if(i==names.size())input("创建歌单","歌单名称",v->{db.add("p:"+v,song);m.message("已添加到 "+v);});
            else {db.add(names.get(i),song);m.message("已添加到 "+display[i]);}
        });
    }
    void scanMenu(){
        if(!scanning.isEmpty()){
            new AlertDialog.Builder(m).setTitle(scanning).setPositiveButton("继续扫描",null)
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
            CheckBox box=new CheckBox(m);box.setText("每次启动自动扫描这些目录");
            box.setChecked(roots.stream().allMatch(e->m.prefs.getBoolean("scan."+e.id,false)));
            new AlertDialog.Builder(m).setTitle(g.name).setMessage("递归读取 "+roots.size()+" 个目录的音乐标签和 CUE。只在本机建立索引，大型音乐库可能耗时较长。")
                .setView(box).setNegativeButton("取消",null).setPositiveButton("开始扫描",(d,n)->{
                    for(Entry e:roots)m.prefs.edit().putBoolean("scan."+e.id,box.isChecked()).apply();
                    scan(roots,true);
                }).show();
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
                        Set<String> split=new HashSet<>();
                        for(String cue:f.cues){
                            if(stop||obsolete.contains(e.id))break;
                            try{
                                for(Song s:lib.cue(e.id,dir,f,cue,m.prefs)){
                                    if(stop||obsolete.contains(e.id))break;
                                    split.add(s.file());db.put(s,stamp);count++;
                                }
                            }catch(Exception ex){errors++;}
                        }
                        for(String name:f.items){
                            if(stop||obsolete.contains(e.id))break;
                            if(name.endsWith("/")){
                                if(dir.length()<2048&&dir.chars().filter(c->c=='/').count()<64)dirs.add(dir+name);
                                continue;
                            }
                            if(!Library.audio(name)||split.contains(name))continue;
                            Song s=f.song(e.id,dir,name);
                            String fingerprint=f.versions.get(name);
                            if(db.unchanged(s,stamp,fingerprint)){count++;continue;}
                            if(!Engine.probe(m,lib,s))fingerprint=null;
                            if(stop||obsolete.contains(e.id))break;
                            db.put(s,stamp,fingerprint);count++;scanning=e.name+"  ·  "+count+" 首";
                        }
                    }
                    if(obsolete.contains(e.id))db.remove(e.id);
                    else if(!stop&&before==errors){
                        db.db().execSQL("UPDATE music SET scan=-1 WHERE lib=? AND scan>0 AND scan<>?",new Object[]{e.id,stamp});
                        db.db().delete("music","lib=? AND scan<0 AND k NOT IN (SELECT k FROM lists)",new String[]{e.id});
                    }
                }
                if(manual||errors>0)info((stop?"已停止":"扫描完成")+"  ·  "+count+" 首"+(errors>0?"  ·  "+errors+" 项无法读取":""));
            }catch(RuntimeException ex){info("扫描中断，请检查设备存储");}
            finally{scanning="";}
        });
    }
    void offline(){
        if(!saving.isEmpty()){
            new AlertDialog.Builder(m).setTitle("正在下载").setMessage(saving)
                .setPositiveButton("查看已下载",(d,i)->copies()).setNegativeButton("取消下载",(d,i)->stopCopy=true).show();
        }else copies();
    }
    void copies(){show("离线下载",db.query("WHERE lib=?"+Index.ORDER,Index.OFF),null);}
    void download(Song s){
        if(!saving.isEmpty()){m.message("请等待当前下载完成");return;}
        Library l=source(s.id);
        if(l==null){m.message("原音乐库不可用");return;}
        if(s.cue){
            new AlertDialog.Builder(m).setTitle("下载整轨文件？").setMessage("保留原始音质，离线条目按此分轨播放。")
                .setNegativeButton("取消",null).setPositiveButton("下载",(d,i)->copy(l,s)).show();
        }else copy(l,s);
    }
    void copy(Library lib,Song s){
        saving=s.title;stopCopy=false;m.message("开始下载，进度可在曲库查看");
        transfer.execute(()->{
            String folder=UUID.nameUUIDFromBytes(s.key().getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
            File dir=new File(downloads,folder);
            File file=new File(dir,"audio."+s.format().toLowerCase(Locale.ROOT)),part=new File(dir,"audio.part");
            try{
                if(!dir.isDirectory()&&!dir.mkdirs())throw new IOException();
                if(!file.isFile()){
                    try(Library.Input in=lib.new Input(s.path);FileOutputStream stream=new FileOutputStream(part)){
                        if(in.size<=0||dir.getUsableSpace()<in.size)throw new IOException();
                        byte[] block=new byte[262144];
                        for(long at=0;at<in.size;){
                            if(stopCopy||obsolete.contains(s.id))throw new InterruptedIOException();
                            int n=in.read(block,at,(int)Math.min(in.size-at,block.length));
                            if(n<=0)throw new EOFException();
                            stream.write(block,0,n);at+=n;saving=s.title+"  "+(int)(100.0*at/in.size)+"%";
                        }
                        stream.getFD().sync();
                    }
                    if(!part.renameTo(file))throw new IOException();
                }
                Song saved=new Song(Index.OFF,folder+"/"+file.getName());
                saved.title=s.title;saved.artist=s.artist;saved.album=s.album;saved.genre=s.genre;
                saved.from=s.from;saved.to=s.to;saved.cue=s.cue;
                if(!s.cue)Engine.probe(m,new Library("local","","",downloads),saved);
                if(copySide(lib,s.dir(),s.art,new File(dir,"cover.jpg")))saved.art="cover.jpg";
                if(copySide(lib,s.dir(),s.lrc,new File(dir,"audio.lrc")))saved.lrc="audio.lrc";
                db.put(saved,1);info("下载完成，已加入离线下载");
            }catch(Exception ex){info(stopCopy?"已取消下载":"下载失败，请检查连接和剩余空间");}
            finally{part.delete();saving="";}
        });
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
        new AlertDialog.Builder(m).setTitle("仅删除本机下载副本？").setNegativeButton("取消",null)
            .setPositiveButton("删除",(d,i)->{
                if(m.queue.stream().anyMatch(t->t.key().equals(s.key())))m.clearQueue();
                if(!s.path.matches("[a-f0-9-]{36}/audio\\.[a-z0-9]+"))return;
                File audio=new File(downloads,s.path),dir=audio.getParentFile();
                if(audio.isFile()&&!audio.delete()){m.message("无法删除副本");return;}
                new File(dir,"cover.jpg").delete();new File(dir,"audio.lrc").delete();dir.delete();
                db.db().delete("music","k=?",new String[]{s.key()});db.db().delete("lists","k=?",new String[]{s.key()});
                m.message("已删除离线副本");
            }).show();
    }
}
