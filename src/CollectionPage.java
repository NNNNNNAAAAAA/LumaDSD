package net.lumadsd.tv;

import android.graphics.*;
import android.graphics.drawable.ColorDrawable;
import android.text.*;
import android.view.*;
import android.view.inputmethod.*;
import android.widget.*;
import java.util.*;
import net.lumadsd.tv.Catalog.Entry;

/** Indexed music browser in the main content area, alongside the persistent playback controls. */
final class CollectionPage extends LinearLayout {
    static final int SONGS=0,FOLDERS=1,ALBUMS=2,ARTISTS=3,MORE=4,GENRES=5,SOURCES=6,PLAYLISTS=7,TRACKS=8,QUEUE=9,DISCOVER=10;
    static final String[] TABS={"歌曲","文件夹","专辑","艺术家","更多"};
    static final String[] SORT={"歌名","艺术家","专辑","文件名"};
    final Main m;
    final Shelf shelf;
    final TextView[] tabs=new TextView[TABS.length];
    final TextView shuffle,count,sort,back,scan,empty,findArtist;
    Artists artists=new Artists(Collections.emptyList(),new LinkedHashMap<>());
    Set<String> favorites=Collections.emptySet();
    Map<String,String> excluded=Collections.emptyMap();
    final ListView list;
    final Alphabet rail;
    final TextView az;
    Initials keys=new Initials();
    final EditText search;
    final LinearLayout toolbar,strip,actions;
    final FrameLayout area;
    final DiscoverPage discovery;
    final ArrayDeque<State> history=new ArrayDeque<>();
    final HashMap<String,String> labels=new HashMap<>(),owners=new HashMap<>();
    final ArrayList<Row> rows=new ArrayList<>();
    final ArrayList<Song> shown=new ArrayList<>();
    ArrayList<Song> all=new ArrayList<>();
    final Songs adapter=new Songs();
    State state=new State(SONGS,"");
    int version;
    boolean loading,returnToPlayer,returnToLibrary;
    String active="";
    static final class State {
        final int type;
        final String title;
        ArrayList<Song> tracks;
        String playlist,artist,query="";
        boolean savedOnly,returnFiles,returnPlayer,exclusions;
        Song anchor;
        Discovery.Tile tile;
        Discovery.Mix mix;
        int scope;
        int first,y,selection,selectionY,height;
        boolean orderChosen;
        State(int type,String title){this.type=type;this.title=title;}
    }
    static final class Row {
        final String label,caption;
        final Song cover;
        final Runnable action;
        String artist;
        Row(String name,String details,Song song,Runnable open){label=name;caption=details;cover=song;action=open;}
    }
    CollectionPage(Main m){
        super(m);this.m=m;shelf=m.shelf;setOrientation(VERTICAL);
        toolbar=m.line(false);m.add(this,toolbar,-1,40,0);
        back=m.button("‹ 文件",this::back);m.add(toolbar,back,61,36,0);m.gap(toolbar,7);
        search=new EditText(m);search.setSingleLine();search.setTextSize(0,m.px(14));
        search.setPadding(m.px(10),0,m.px(8),0);search.setTextColor(Main.PAPER);search.setHintTextColor(Main.MUTED);
        search.setImeOptions(EditorInfo.IME_ACTION_SEARCH);search.setHint("歌名 / 歌手 / 拼音首字母");
        search.setBackground(m.bg(0xff243441,0));m.add(toolbar,search,0,36,1);m.gap(toolbar,7);
        search.setOnFocusChangeListener((v,f)->v.setBackground(m.bg(0xff243441,f?Main.PEACH:0)));
        search.setOnEditorActionListener((v,id,e)->{hideSearch();focusList();return true;});
        search.addTextChangedListener(new TextWatcher(){
            public void beforeTextChanged(CharSequence s,int start,int count,int after){}
            public void onTextChanged(CharSequence s,int start,int before,int count){}
            public void afterTextChanged(Editable s){
                String q=s.toString().trim();
                if(!q.equals(state.query)){state.query=q;render(false);}
            }
        });
        if(!Main.PHONE){
            m.add(toolbar,m.button("首字母",()->Alphabet.panel(this)),67,36,0);m.gap(toolbar,7);
        }
        scan=m.button("扫描",()->{hideSearch();if(state.exclusions)addExcluded();else shelf.scanMenu();});
        m.add(toolbar,scan,53,36,0);
        findArtist=m.button("在线搜索",()->{hideSearch();m.online.findArtist(state.title);});
        m.add(toolbar,findArtist,78,36,0);findArtist.setVisibility(GONE);
        strip=m.line(false);m.add(this,strip,-1,47,0);
        for(int i=0;i<tabs.length;i++){
            int tab=i;
            TextView t=tabs[i]=m.button(TABS[i],()->tab(tab));
            t.setTextSize(0,m.px(15));t.setOnFocusChangeListener((v,f)->styleTabs());
            m.add(strip,t,0,39,1);
        }
        actions=m.line(false);m.add(this,actions,-1,42,0);
        shuffle=m.button("▷ 随机播放",()->{
            if(artistList()){
                state.savedOnly=!state.savedOnly;render(false);return;
            }
            if(shown.isEmpty())return;
            ArrayList<Song> copy=new ArrayList<>(shown);
            if(state.mix==null)Collections.shuffle(copy);
            hideSearch();m.play(copy,0);
        });
        shuffle.setOnFocusChangeListener((v,f)->{
            v.setBackground(m.bg(f?Main.PEACH:0xff352e2b,0));shuffle.setTextColor(f?Main.INK:Main.PEACH);
        });
        shuffle.setTextColor(Main.PEACH);shuffle.setBackground(m.bg(0xff352e2b,0));
        m.add(actions,shuffle,99,34,0);m.gap(actions,10);
        count=m.text("",13,Main.MUTED);m.add(actions,count,0,-1,1);
        az=m.button("A–Z",()->Alphabet.panel(this));az.setVisibility(GONE);
        if(Main.PHONE){m.add(actions,az,45,34,0);m.gap(actions,7);}
        sort=m.button("排序",this::sort);m.add(actions,sort,79,34,0);
        actions.setPadding(0,0,0,m.px(2));
        list=new ListView(m);list.setAdapter(adapter);
        list.setSelector(new ColorDrawable(Color.TRANSPARENT));list.setDivider(new ColorDrawable(0x1fffffff));list.setDividerHeight(1);
        list.setOnItemClickListener((v,row,i,id)->{
            hideSearch();
            if(i<0||i>=rows.size())return;
            Row r=rows.get(i);
            if(r.action!=null)r.action.run();
            else if(m.song!=null&&r.cover.key().equals(m.song.item.key()))m.expand(true);
            else if(inQueue()){
                int idx=m.queue.indexOf(r.cover);
                if(idx>=0)m.start(idx);
            }else m.play(shown,i);
        });
        list.setOnItemLongClickListener((v,row,i,id)->options(i));
        list.setOnKeyListener((v,key,e)->artistList()&&key==KeyEvent.KEYCODE_DPAD_RIGHT&&e.getAction()==KeyEvent.ACTION_DOWN&&options(list.getSelectedItemPosition()));
        list.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener(){
            public void onItemSelected(AdapterView<?> v,View row,int pos,long id){paint();}
            public void onNothingSelected(AdapterView<?> v){paint();}
        });
        list.setOnFocusChangeListener((v,f)->paint());
        area=new FrameLayout(m);m.add(this,area,-1,0,1);area.addView(list,-1,-1);
        empty=m.text("",15,Main.MUTED);empty.setSingleLine(false);empty.setGravity(Gravity.CENTER);
        area.addView(empty,-1,-1);list.setEmptyView(empty);
        rail=Main.PHONE?new Alphabet(this,area):null;
        discovery=new DiscoverPage(this);
        discovery.setVisibility(GONE);m.add(this,discovery,-1,0,1);
    }
    boolean atRoot(){return history.isEmpty()&&state.query.isEmpty()&&!inQueue();}
    TextView activeTab(){
        int i=!state.query.isEmpty()&&!scoped()?SONGS:history.isEmpty()?state.type:history.peekLast().type;
        return tabs[i>=0&&i<tabs.length?i:SONGS];
    }
    void styleTabs(){
        TextView selected=activeTab();
        for(int i=0;i<tabs.length;i++){
            TextView t=tabs[i];boolean on=selected==t,focus=t.hasFocus()&&!Main.PHONE;
            t.setBackground(m.bg(focus?Main.PEACH:on?0xff23443f:0,0));
            t.setTextColor(focus?Main.INK:on?Main.MINT:Main.PAPER);t.setTypeface(null,on||focus?Typeface.BOLD:Typeface.NORMAL);
        }
    }
    void hideSearch(){
        m.getSystemService(InputMethodManager.class).hideSoftInputFromWindow(search.getWindowToken(),0);
        search.clearFocus();
    }
    void focusList(){
        if(discovering())discovery.focusGrid();
        else if(!rows.isEmpty()){
            if(!list.requestFocus()&&!Main.PHONE&&(state.tile!=null||state.exclusions))list.requestFocusFromTouch();
        }
        else if(inQueue()||state.tile!=null||state.exclusions)back.requestFocus();
        else activeTab().requestFocus();
    }
    void remember(){
        if(discovering()||list.getChildCount()==0)return;
        state.first=list.getFirstVisiblePosition();state.y=list.getChildAt(0).getTop();
        state.selection=list.getSelectedItemPosition();
        state.selectionY=list.getSelectedView()==null?0:list.getSelectedView().getTop();
        state.height=list.getHeight();
    }
    private void restoreSelection(){
        State saved=state;
        int pos=Math.min(rows.size()-1,saved.selection),top=saved.selectionY;
        list.setSelectionFromTop(pos,top);
        // Showing the tabs after leaving the queue resizes the ListView. Android recenters
        // its selection during that layout, so restore the offset before the first frame.
        if(saved.height==0||saved.height==list.getHeight())return;
        list.getViewTreeObserver().addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener(){
            public boolean onPreDraw(){
                list.getViewTreeObserver().removeOnPreDrawListener(this);
                View row=list.getSelectedView();
                if(state!=saved||list.getSelectedItemPosition()!=pos||row==null||row.getTop()==top)return true;
                list.setSelectionFromTop(pos,top);
                return false;
            }
        });
    }
    void tab(int i){
        hideSearch();history.clear();state=new State(i,TABS[i]);search.setText("");render(false);
    }
    boolean discovering(){return state.type==DISCOVER;}
    boolean hasDiscovery(){
        if(discovering())return true;
        for(State s:history)if(s.type==DISCOVER)return true;
        return false;
    }
    void showDiscovery(boolean files,int section){
        hideSearch();
        if(section>=0)discovery.section=section;
        if(!hasDiscovery()){
            State next=new State(DISCOVER,"发现");
            next.returnFiles=files;
            push(next);return;
        }
        while(!discovering())state=history.pop();
        state.returnFiles=files||state.returnFiles;
        search.setText("");render(true);if(!Main.PHONE)focusList();
    }
    void exitDiscovery(){
        if(!hasDiscovery())return;
        while(!discovering())state=history.pop();
        state=history.pop();search.setText(state.query);render(true);
    }
    void manageExclusions(){
        State manager=new State(ARTISTS,"排除歌手");
        manager.exclusions=true;manager.savedOnly=!excluded.isEmpty();
        push(manager);
    }
    private void addExcluded(){
        shelf.input("排除歌手","输入完整歌手名",raw->{
            Map<String,String> names=Artists.credits(raw);
            if(names.isEmpty()){m.message("请填写歌手名");return;}
            for(Map.Entry<String,String> artist:names.entrySet())shelf.db.exclude(artist.getKey(),artist.getValue(),true);
            state.savedOnly=true;search.setText("");exclusionsChanged();
            m.message("已添加到排除歌手");
        });
    }
    void exclusionsChanged(){
        remember();excluded=shelf.db.excludedArtists();
        discovery.invalidateLibrary();
        filterExcluded(state);
        for(State saved:history)filterExcluded(saved);
        if(loading){refresh(false);return;}
        if(shelf.browsing()){
            render(true);
            if(!Main.PHONE&&(state.tile!=null||state.exclusions)&&rows.isEmpty())back.requestFocus();
        }
    }
    private void filterExcluded(State saved){
        if(saved.tile==null)return;
        // Never mutate the live playback queue or the backing library snapshot.
        if(saved.mix!=null)saved.tracks=new ArrayList<>(saved.tracks);
        saved.tracks.removeIf(s->Discovery.excluded(artists.identities.get(s.artist),excluded.keySet()));
    }
    void push(State target){
        remember();history.push(state);state=target;search.setText("");render(false);if(!Main.PHONE)focusList();
    }
    void back(){
        hideSearch();
        if(!state.query.isEmpty()){search.setText("");return;}
        if(inQueue()){
            backFromQueue();
            if(!returnToLibrary)shelf.dismissMenu();
            if(returnToPlayer)m.expand(true);
            return;
        }
        if(history.isEmpty()){shelf.dismissMenu();return;}
        State previous=state;
        state=history.pop();search.setText(state.query);render(true);
        if(previous.returnFiles)shelf.dismissMenu();
        else if(!Main.PHONE)focusList();
        if(previous.returnPlayer)m.expand(true);
    }
    void related(Song anchor,String artist,String name,boolean fromLibrary,boolean fromPlayer){
        State target=new State(TRACKS,name);
        target.anchor=anchor;target.artist=artist;
        target.returnFiles=!fromLibrary;target.returnPlayer=fromPlayer;
        hideSearch();push(target);
    }
    boolean inQueue(){return state.type==QUEUE;}
    void showQueue(boolean fromLibrary,boolean fromPlayer){
        if(!inQueue()){
            returnToLibrary=fromLibrary;returnToPlayer=fromPlayer;
            push(new State(QUEUE,"播放队列"));
        }
        locate();
    }
    void locate(){
        search.setText("");
        int i=Math.min(m.index,Math.max(0,shown.size()-1));
        list.setSelection(i);state.selection=state.first=i;
        if(!Main.PHONE)focusList();
    }
    void backFromQueue(){
        if(!inQueue())return;
        state=history.pop();search.setText(state.query);render(true);
    }
    void refresh(boolean focus){
        remember();
        View initial=m.getCurrentFocus();
        int request=++version;
        labels.clear();owners.clear();
        for(Entry e:m.catalog.entries){
            labels.put(e.id,e.name);owners.put(e.id,m.catalog.owner(e).id);
        }
        labels.put(Index.OFF,"离线下载");owners.put(Index.OFF,Index.OFF);
        m.online.labels(labels);
        if(all.isEmpty())empty.setText("正在读取曲库…");
        loading=true;
        shelf.serial.execute(()->{
            ArrayList<Song> data=shelf.db.query(Index.ORDER);
            Initials prepared=new Initials();
            for(Song song:data)prepared.prepare(song);
            Artists grouped=new Artists(data,shelf.db.artists());
            Set<String> liked=shelf.db.favoriteKeys();
            Map<String,String> blocked=shelf.db.excludedArtists();
            shelf.post(()->{
                if(request!=version)return;
                artists=grouped;favorites=liked;excluded=blocked;
                keys=prepared;all=data;loading=false;discovery.invalidateLibrary();highlight();render(true);
                if(focus&&isShown()&&!Main.PHONE&&initial==activeTab()&&initial.hasFocus())focusList();
            });
        });
    }
    void sort(){
        if(inQueue()){locate();return;}
        if(state.mix!=null){discovery.open(state.tile,true);return;}
        if(artistList()||state.query.isEmpty()&&state.type!=SONGS&&state.type!=TRACKS){
            m.prefs.edit().putBoolean("reverseGroups",!m.prefs.getBoolean("reverseGroups",false)).apply();render(false);return;
        }
        shelf.select("排序方式",SORT,i->{state.orderChosen=true;m.prefs.edit().putInt("songSort",i).apply();render(false);});
    }
    void openTracks(String label,ArrayList<Song> songs,String playlist){
        State detail=new State(TRACKS,label);detail.tracks=songs;detail.playlist=playlist;push(detail);
    }
    void downloads(){openTracks("离线下载",null,Index.OFF);}
    void playlist(String title,String key){openTracks(title,null,key);}
    void option(String title,String detail,Runnable action){rows.add(new Row(title,detail,null,action));}
    void more(){
        option("收藏的歌曲",favorites.size()+" 首",()->playlist("收藏的歌曲",Index.FAV));
        option("收藏的艺术家",artists.saved.size()+" 位",()->{
            State target=new State(ARTISTS,"艺术家");target.savedOnly=true;push(target);
        });
        option("我的歌单","自定义列表",()->push(new State(PLAYLISTS,"我的歌单")));
        option("最近播放","最近 100 首",()->playlist("最近播放",Index.REC));
        option("离线下载",shelf.saving.isEmpty()?"本机副本":shelf.saving,()->{if(shelf.saving.isEmpty())downloads();else shelf.offline();});
        option("流派","按音乐类型浏览",()->showDiscovery(false,Discovery.GENRES));
        option("原始流派标签","查看文件中保存的标签",()->push(new State(GENRES,"原始流派标签")));
        option("音乐库","按来源浏览",()->push(new State(SOURCES,"音乐库")));
    }
    ArrayList<Song> tracks(){
        if(state.type!=TRACKS)return all;
        if(state.anchor!=null){
            Song anchor=state.anchor;
            ArrayList<Song> result=new ArrayList<>();
            if(state.artist!=null)result.addAll(artists.groups.getOrDefault(state.artist,new ArrayList<>()));
            else for(Song s:all){
                if(s.id.equals(anchor.id)&&s.album.trim().equalsIgnoreCase(state.title))result.add(s);
            }
            if(result.stream().noneMatch(s->s.key().equals(anchor.key())))result.add(anchor);
            return result;
        }
        if(state.artist!=null)return artists.groups.getOrDefault(state.artist,new ArrayList<>());
        if(Index.OFF.equals(state.playlist)){
            ArrayList<Song> local=new ArrayList<>();for(Song s:all)if(s.id.equals(Index.OFF))local.add(s);return local;
        }
        if(state.playlist!=null)return shelf.db.list(state.playlist);
        return state.tracks;
    }
    String field(Song s,int mode){
        switch(mode){
            case 1:return s.artist;
            case 2:return s.album;
            case 3:return s.file();
            default:return s.title;
        }
    }
    boolean artistList(){return state.type==ARTISTS;}
    boolean scoped(){return state.tile!=null||artistList()||state.artist!=null||state.anchor!=null||Index.FAV.equals(state.playlist);}
    void render(boolean restore){
        if(m.tv!=null)m.tv.clearMore();
        m.styleDiscovery();
        styleTabs();rows.clear();shown.clear();
        if(!restore&&m.tv!=null)m.tv.reset();
        boolean discover=discovering();
        toolbar.setVisibility(discover?GONE:VISIBLE);
        strip.setVisibility(discover||state.tile!=null||state.exclusions||inQueue()?GONE:VISIBLE);
        area.setVisibility(discover?GONE:VISIBLE);
        actions.setVisibility(discover?GONE:VISIBLE);
        discovery.setVisibility(discover?VISIBLE:GONE);
        if(discover){
            adapter.notifyDataSetChanged();
            discovery.show(restore);
            if(m.tv!=null)m.tv.update();
            return;
        }
        boolean artistPage=state.artist!=null&&!state.artist.isEmpty();
        scan.setText(state.exclusions?"添加":"扫描");
        scan.setVisibility(inQueue()||artistPage?GONE:VISIBLE);
        findArtist.setVisibility(artistPage?VISIBLE:GONE);
        search.setHint(inQueue()?"队列 / 拼音首字母":state.exclusions?"歌手 / 拼音首字母":artistList()?"艺术家 / 拼音首字母":"歌名 / 歌手 / 拼音首字母");
        back.setText(history.isEmpty()&&state.query.isEmpty()?"‹ 文件":"‹ 返回");
        boolean find=!state.query.isEmpty();
        boolean music=!artistList()&&(find||state.type==SONGS||state.type==TRACKS||inQueue());
        shuffle.setVisibility(artistList()||music&&!inQueue()?VISIBLE:GONE);
        shuffle.setText(artistList()?(state.savedOnly?"全部艺术家":"★ 只看收藏"):state.mix!=null?"▷ 播放全部":"▷ 随机播放");
        if(state.exclusions)shuffle.setText(state.savedOnly?"全部歌手":"只看已排除");
        sort.setVisibility(state.type==MORE&&!find||state.type==PLAYLISTS&&!find?GONE:VISIBLE);
        int mode=m.prefs.getInt("songSort",0);
        sort.setText(music?SORT[mode]+" ↕":"名称 ↕");
        if(music){
            Initials.Query needle=find?new Initials.Query(state.query):null;
            for(Song s:inQueue()?m.queue:find&&!scoped()?all:tracks()){
                if(find&&!keys.matches(s,needle))continue;
                shown.add(s);
            }
            if(inQueue())sort.setText("定位当前");
            else if(state.mix!=null)sort.setText("换一批");
            else if(find||state.type==SONGS||state.orderChosen){
                shown.sort(Comparator.comparing(s->keys.get(field(s,mode)).sort));
            }else sort.setText("排序 ↕");
            for(Song s:shown){
                String artist=s.artist.isEmpty()?"未知艺术家":s.artist;
                String origin=scoped()&&state.tile==null?labels.getOrDefault(s.id,""):"";
                String why=state.mix==null?"":state.mix.reason.getOrDefault(s.key(),"");
                String sub=(why.isEmpty()?"":why+"  ·  ")+artist+(origin.isEmpty()?"":"  ·  "+origin);
                rows.add(new Row(s.title,sub+(s.album.isEmpty()?"":"  ·  "+s.album),s,null));
            }
        }else if(artistList())artistRows();
        else if(state.type==MORE)more();
        else if(state.type==PLAYLISTS){
            for(String key:shelf.db.words("SELECT DISTINCT name FROM lists WHERE name LIKE 'p:%' ORDER BY name")){
                String title=key.substring(2);
                option(title,"歌单",()->playlist(title,key));
            }
        }else groups();
        String prefix=inQueue()?"播放队列  ·  ":artistList()&&state.savedOnly?"已收藏  ·  ":history.isEmpty()||find?"":state.title+"  ·  ";
        count.setText(state.tile!=null?state.title+" · "+rows.size()+" 首":prefix+(music?"共 "+rows.size()+" 首":rows.size()+" 项"));
        if(state.exclusions)count.setText("已排除 "+excluded.size()+" 位");
        shuffle.setEnabled(artistList()||!shown.isEmpty());shuffle.setAlpha(shuffle.isEnabled()?1f:.45f);
        empty.setText(loading?"正在读取曲库…":find?artistList()?"没有匹配的艺术家":"没有匹配的歌曲":
            state.exclusions?"这里还没有歌手\n\n可切换到「全部歌手」或点「添加」":
            state.tile!=null?"这里暂时没有歌曲\n\n返回发现页可切换分类或调整排除歌手":
            artistList()&&state.savedOnly?"还没有收藏艺术家\n\n"+(Main.PHONE?"在艺术家列表点 ☆":"在艺术家列表按右键收藏"):
            artistPage?"曲库暂无此人的歌曲，点「在线搜索」查找":
            Index.FAV.equals(state.playlist)?"在歌曲选项中选择「收藏歌曲」":state.type==PLAYLISTS?"在歌曲右侧点「⋯」添加到新歌单":
            all.isEmpty()?"曲库还没有歌曲\n\n点右上角「扫描」选择音乐库":"这里还没有歌曲");
        if(rail!=null){
            boolean indexed=music?state.mix==null&&!inQueue()&&(find||state.type==SONGS||state.orderChosen):state.type!=MORE&&state.type!=PLAYLISTS;
            rail.reset(indexed,music,mode,!music&&m.prefs.getBoolean("reverseGroups",false));
        }
        adapter.notifyDataSetChanged();
        if(!rows.isEmpty()){
            if(!restore)list.setSelection(0);
            else if(!Main.PHONE&&state.selection>=0)restoreSelection();
            else list.setSelectionFromTop(Math.min(rows.size()-1,state.first),state.y);
        }
        if(m.tv!=null)m.tv.update();
    }
    void artistRows(){
        Initials.Query needle=state.query.isEmpty()?null:new Initials.Query(state.query);
        Map<String,String> names=state.savedOnly?state.exclusions?excluded:artists.saved:artists.names;
        for(Map.Entry<String,String> e:names.entrySet()){
            String key=e.getKey(),name=e.getValue();
            if(state.exclusions&&key.isEmpty())continue;
            if(needle!=null&&!keys.get(name).matches(needle)&&!keys.get(key).matches(needle))continue;
            List<Song> group=artists.groups.get(key);
            if(state.exclusions){
                String caption=group==null?"手动添加":group.size()+" 首";
                if(excluded.containsKey(key))caption+="  ·  发现已排除";
                Row choice=new Row(name,caption,group==null?null:group.get(0),()->shelf.toggleExclusion(key,name));
                choice.artist=key;rows.add(choice);continue;
            }
            Row row=new Row(name,group==null?"在线搜索":group.size()+" 首",group==null?null:group.get(0),()->{
                State detail=new State(TRACKS,name);detail.artist=key;push(detail);
            });
            if(!key.isEmpty())row.artist=key;
            rows.add(row);
        }
        sortGroups();
    }
    void groups(){
        Map<String,ArrayList<Song>> by=new LinkedHashMap<>();
        for(Song s:all){
            String key;
            switch(state.type){
                case FOLDERS:key=s.id+"|"+s.dir();break;
                case ALBUMS:key=s.album;break;
                case GENRES:key=s.genre;break;
                default:key=owners.getOrDefault(s.id,s.id);
            }
            by.computeIfAbsent(key,k->new ArrayList<>()).add(s);
        }
        for(Map.Entry<String,ArrayList<Song>> pair:by.entrySet()){
            ArrayList<Song> group=pair.getValue();Song first=group.get(0);
            String name=pair.getKey(),description=group.size()+" 首";
            if(state.type==FOLDERS){
                String parent=first.dir();
                if(!parent.isEmpty())parent=parent.substring(0,parent.length()-1);
                String root=labels.getOrDefault(first.id,"本地音乐");
                name=parent.isEmpty()?root:parent.substring(parent.lastIndexOf('/')+1);
                if(!parent.isEmpty())description+="  ·  "+root+" / "+parent;
            }else if(state.type==SOURCES)name=labels.getOrDefault(name,"其他");
            else if(name.isEmpty())name="未标注";
            else if(state.type==ALBUMS&&!first.artist.isEmpty())description+="  ·  "+first.artist;
            String title=name;
            rows.add(new Row(name,description,first,()->openTracks(title,group,null)));
        }
        sortGroups();
    }
    void sortGroups(){
        rows.sort(Comparator.comparing(r->keys.get(r.label).sort));
        if(m.prefs.getBoolean("reverseGroups",false))Collections.reverse(rows);
    }
    boolean options(int i){
        if(i<0||i>=rows.size())return false;
        Row row=rows.get(i);
        if(row.artist!=null){
            if(state.exclusions)row.action.run();else shelf.toggleArtist(row.artist,row.label);
            return true;
        }
        if(row.action!=null)return false;
        String listName=state.query.isEmpty()&&!Index.OFF.equals(state.playlist)&&!Index.FAV.equals(state.playlist)?state.playlist:null;
        shelf.actions(rows.get(i).cover,listName);return true;
    }
    void highlight(){
        active=m.song==null?"":m.song.item.key();paint();
    }
    void paint(){
        for(int i=0;i<list.getChildCount();i++){
            int pos=i+list.getFirstVisiblePosition();
            if(pos>=0&&pos<rows.size())((Holder)list.getChildAt(i).getTag()).style(pos);
        }
    }
    final class Holder {
        final LinearLayout row=m.line(false),info=m.line(true);
        final TextView title=m.text("",16,Main.PAPER),sub=m.text("",13,Main.MUTED),badge=m.text("",10,Main.MINT);
        final TextView more=m.text("",21,Main.MUTED);
        final ImageView image=new ImageView(m);
        Holder(){
            row.setLayoutParams(new AbsListView.LayoutParams(-1,m.px(Main.PHONE?71:61)));
            row.setPadding(m.px(3),0,m.px(2),0);
            image.setScaleType(ImageView.ScaleType.CENTER_CROP);image.setBackground(m.bg(Main.INK,0));image.setClipToOutline(true);
            int size=Main.PHONE?55:48;m.add(row,image,size,size,0);m.gap(row,10);
            m.add(info,title,-1,26,0);
            LinearLayout notes=m.line(false);
            badge.setGravity(Gravity.CENTER);badge.setPadding(m.px(4),0,m.px(4),0);
            badge.setBackground(m.bg(0xff22413f,0));m.add(notes,badge,-2,16,0);
            m.add(notes,sub,0,22,1);m.add(info,notes,-1,23,0);
            m.add(row,info,0,-1,1);
            more.setGravity(Gravity.CENTER);m.add(row,more,39,-1,0);
            more.setOnClickListener(v->options(list.getPositionForView(row)));
            more.setFocusable(false);
            row.setTag(this);
        }
        void bind(int pos){
            Row r=rows.get(pos);Song s=r.cover;
            title.setText(r.label);sub.setText(r.caption);
            boolean track=r.action==null;
            boolean performer=r.artist!=null,star=performer&&artists.saved.containsKey(r.artist);
            more.setText(performer?star?"★":"☆":track?"⋯":"›");more.setClickable(track||performer);
            more.setTag(track?TvNavigation.MORE:null);
            more.setTextColor(star?Main.PEACH:Main.MUTED);
            more.setContentDescription(performer?(star?"取消收藏":"收藏")+r.label:track?r.label+" 的歌曲选项":null);
            more.setTextSize(0,m.px(state.exclusions?14:21));
            if(state.exclusions){
                boolean blocked=excluded.containsKey(r.artist);
                more.setText(blocked?"恢复":"排除");more.setTextColor(blocked?Main.MINT:Main.PEACH);
                more.setContentDescription((blocked?"恢复推荐":"排除")+r.label);
            }
            badge.setVisibility(track?VISIBLE:GONE);
            if(track)badge.setText((favorites.contains(s.key())?"★ ":"")+(s.cue?"CUE · ":"")+(Online.is(s.id)?"在线":s.format()));
            sub.setPadding(track?m.px(6):0,0,0,0);
            shelf.thumbs.bind(image,s,s==null?r.label:s.album.isEmpty()?s.title:s.album);
            style(pos);
        }
        void style(int pos){
            Row r=rows.get(pos);
            boolean now=r.action==null&&r.cover.key().equals(active);
            boolean focus=list.hasFocus()&&list.getSelectedItemPosition()==pos;
            row.setBackground(focus?m.bg(0xff344957,Main.PEACH):now?m.bg(0xff203f3e,0):null);
            title.setTextColor(now?Main.MINT:Main.PAPER);
        }
    }
    final class Songs extends BaseAdapter {
        public int getCount(){return rows.size();}
        public Object getItem(int i){return rows.get(i);}
        public long getItemId(int i){return i;}
        public View getView(int i,View old,ViewGroup parent){
            Holder h=old==null?new Holder():(Holder)old.getTag();
            h.bind(i);return h.row;
        }
    }
}
