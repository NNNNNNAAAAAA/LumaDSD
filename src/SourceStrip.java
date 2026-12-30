package net.lumadsd.tv;

import android.graphics.drawable.ColorDrawable;
import android.view.*;
import android.widget.*;
import java.util.*;
import java.util.function.IntConsumer;

/** File and online browsing share a strip. Neither owns the playback queue. */
final class SourceStrip extends HorizontalScrollView {
    private final Main m;
    private final LinearLayout tabs,files,web;
    private final TextView heading,back;
    private final LinearLayout toolbar;
    final ListView actions;
    private TextView selected;
    private Page page;
    LxHome home;

    SourceStrip(Main main,LinearLayout parent,LinearLayout filePanel){
        super(main);
        m=main;files=filePanel;
        setHorizontalScrollBarEnabled(false);setFocusable(false);
        tabs=m.line(false);addView(tabs,new FrameLayout.LayoutParams(-2,-1));
        m.add(parent,this,-1,Main.PHONE?41:35,0);m.gap(parent,7);
        m.add(parent,files,-1,0,1);
        web=m.line(true);web.setVisibility(GONE);m.add(parent,web,-1,0,1);
        toolbar=m.line(false);m.add(web,toolbar,-1,46,0);
        back=m.button("‹ 返回",this::up);m.add(toolbar,back,68,35,0);back.setVisibility(GONE);
        heading=m.text("",18,Main.PAPER);heading.setPadding(m.px(9),0,0,0);m.add(toolbar,heading,0,-1,1);
        actions=newList();
    }
    private ListView newList(){
        ListView list=new ListView(m);
        list.setDivider(new ColorDrawable(0));list.setDividerHeight(m.px(4));
        list.setDrawSelectorOnTop(true);
        list.setSelector(m.bg(0x244ebaa8,Main.MINT));
        m.add(web,list,-1,0,1);
        return list;
    }
    boolean online(){return page!=null;}
    boolean showingHome(){return home!=null&&home.getVisibility()==VISIBLE;}
    ListView list(){return showingHome()?home.list:online()?actions:m.servers.open()?m.servers.list:m.list;}
    private void showHome(boolean visible){
        if(home!=null){
            home.setVisibility(visible?VISIBLE:GONE);home.list.setVisibility(visible?VISIBLE:GONE);
        }
        toolbar.setVisibility(visible?GONE:VISIBLE);actions.setVisibility(visible?GONE:VISIBLE);
    }
    boolean focusTab(){return (selected!=null?selected:tabs.getChildAt(0)).requestFocus();}
    void files(){
        clearHome();
        m.prefs.edit().remove("onlineHome").apply();
        page=null;actions.setAdapter(null);
        web.setVisibility(GONE);files.setVisibility(VISIBLE);
        refresh();
    }
    final class Page {
        final String id;
        Page(String id){this.id=id;}
        void home(String[] keys,String initial){
            if(page!=this||!m.online.isLx(id))return;
            clearHome();
            // Keep the search input, scroll and pending response separate from detail rows.
            home=new LxHome(m,id,keys,initial,newList());
            web.addView(home,0,new LinearLayout.LayoutParams(-1,-2));
            showHome(true);home.start();
        }
        Page parent;
        boolean fromLibrary,returnShelf,returnPlayer,returnFiles;
        String title,subtitle="";
        String[] names;
        IntConsumer select,options;
        int tracks;
        int position,offset;
        final WebAudio.Session network=new WebAudio.Session();
        boolean current(){return page==this&&(id.isEmpty()||m.online.enabled(id));}
        Page child(String label){return child(id,label);}
        Page child(String source,String label){
            ListView list=list();
            int pos=list.getSelectedItemPosition();
            if(Main.PHONE||pos<list.getFirstVisiblePosition()||pos>list.getLastVisiblePosition())
                pos=list.getFirstVisiblePosition();
            View row=list.getChildAt(pos-list.getFirstVisiblePosition());
            position=Math.max(0,pos);offset=row==null?0:row.getTop();
            Page next=new Page(source);
            next.parent=this;next.title=label;
            page=next;next.loading();
            return next;
        }
        void loading(){
            showHome(false);
            actions.setAdapter(null);actions.setOnItemClickListener(null);actions.setOnItemLongClickListener(null);
            heading.setText(title+"  ·  正在读取…");
            back.setVisibility(parent==null&&!fromLibrary&&!returnFiles?GONE:VISIBLE);
            if(m.tv!=null)m.tv.reset();
        }
        void show(String[] names,IntConsumer select){
            show(names,select,0,null);
        }
        void show(String[] names,IntConsumer select,int tracks,IntConsumer options){
            if(!current())return;
            this.tracks=tracks;this.options=options;
            this.names=names;this.select=select;
            if(title==null)title=m.online.name(id);
            render();
        }
        void render(){
            if(m.tv!=null)m.tv.clearMore();
            if(parent==null&&home!=null){
                showHome(true);
                home.list.setSelectionFromTop(position,offset);
                return;
            }
            boolean nested=parent!=null||fromLibrary||returnFiles;
            back.setVisibility(nested?VISIBLE:GONE);
            heading.setText(title+(names.length==0?"  ·  暂无内容":subtitle.isEmpty()?"":"  ·  "+subtitle));
            actions.setAdapter(new ArrayAdapter<String>(m,android.R.layout.simple_list_item_1,names){
                public View getView(int pos,View recycled,ViewGroup parent){
                    LinearLayout row=(LinearLayout)recycled;
                    if(row==null){
                        row=m.line(false);row.setPadding(m.px(14),m.px(5),m.px(5),m.px(5));
                        row.setMinimumHeight(m.px(49));row.setBackground(m.bg(0xff20303d,0));
                        TextView name=m.text("",16,Main.PAPER);name.setSingleLine(false);name.setMaxLines(2);
                        TextView sub=m.text("",13,Main.MUTED);sub.setPadding(0,m.px(2),0,0);
                        LinearLayout info=m.line(true);m.add(row,info,0,-2,1);
                        m.add(info,name,-1,-2,0);m.add(info,sub,-1,-2,0);
                        m.add(row,moreButton(m),44,44,0);
                    }
                    String[] parts=getItem(pos).split("\n",2);
                    LinearLayout info=(LinearLayout)row.getChildAt(0);
                    TextView name=(TextView)info.getChildAt(0),sub=(TextView)info.getChildAt(1);
                    TextView more=(TextView)row.getChildAt(1);
                    more.setVisibility(pos<tracks?VISIBLE:GONE);
                    if(pos<tracks)bindMore(more,parts[0],()->{if(current())options.accept(pos);});
                    name.setText(parts[0]);
                    sub.setText(parts.length>1?parts[1]:"");
                    sub.setVisibility(sub.length()==0?GONE:VISIBLE);
                    return row;
                }
            });
            actions.setOnItemClickListener((v,row,n,key)->{
                if(current()&&n>=0&&n<names.length)select.accept(n);
            });
            actions.setOnItemLongClickListener((v,row,n,key)->{
                if(!current()||n<0||n>=tracks)return false;
                options.accept(n);return true;
            });
            if(!Main.PHONE&&nested&&actions.isShown()&&!m.playerPanel.hasFocus())actions.requestFocus();
            if(names.length>0)actions.setSelectionFromTop(position,offset);
            if(m.tv!=null)m.tv.update();
        }
    }
    boolean nested(){return page!=null&&(page.parent!=null||page.returnFiles);}
    static TextView moreButton(Main m){
        TextView more=m.text("⋯",22,Main.MINT);
        more.setTag(TvNavigation.MORE);
        more.setGravity(Gravity.CENTER);more.setFocusable(false);
        return more;
    }
    static void bindMore(TextView more,String title,Runnable action){
        more.setContentDescription(title+" 的歌曲选项");
        more.setOnClickListener(v->action.run());
    }
    boolean up(){
        if(page!=null&&page.fromLibrary){
            files();m.shelf.menu();return true;
        }
        if(!nested())return false;
        Page previous=page;
        previous.network.cancel();
        if(m.tv!=null)m.tv.reset();
        if(previous.returnFiles)files();
        else{
            page=previous.parent;
            if(page.names!=null||page.parent==null&&home!=null)page.render();
            else if(!page.id.isEmpty())open(page.id);
            else files();
        }
        if(previous.returnShelf)m.shelf.resumePage();
        else if(m.tv!=null)list().requestFocus();
        if(previous.returnPlayer)m.expand(true);
        return true;
    }
    Page detail(String id,String title){
        boolean shelf=m.shelf.browsing(),player=m.libraryPanel.getVisibility()!=VISIBLE;
        if(shelf)m.shelf.suspendPage();
        if(player)m.expand(false);
        if(page==null){
            page=new Page(id);page.title=title;page.returnFiles=true;
            files.setVisibility(GONE);web.setVisibility(VISIBLE);
            page.loading();refresh();
        }else page.child(id,title);
        page.returnShelf=shelf;page.returnPlayer=player;
        if(!Main.PHONE)back.requestFocus();
        return page;
    }
    Page results(String title){
        m.shelf.dismissMenu();
        if(m.libraryPanel.getVisibility()!=VISIBLE)m.expand(false);
        clearHome();
        m.prefs.edit().remove("onlineHome").apply();
        page=new Page("");page.title=title;
        files.setVisibility(GONE);web.setVisibility(VISIBLE);
        page.loading();refresh();return page;
    }
    void clearHome(){
        for(Page p=page;p!=null;p=p.parent)p.network.cancel();
        if(home!=null){
            home.cancel();home.hideKeyboard();web.removeView(home);web.removeView(home.list);home=null;
        }
        actions.setVisibility(VISIBLE);
        actions.setOnItemClickListener(null);
        actions.setOnItemLongClickListener(null);
        toolbar.setVisibility(VISIBLE);back.setVisibility(GONE);
    }
    void open(String id){
        if(!m.online.enabled(id)){refresh();return;}
        m.shelf.dismissMenu();
        if(m.libraryPanel.getVisibility()!=VISIBLE)m.expand(false);
        clearHome();
        m.prefs.edit().putString("onlineHome",m.online.isLx(id)?id:null).apply();
        if(m.tv!=null)m.tv.reset();
        page=new Page(id);
        files.setVisibility(GONE);web.setVisibility(VISIBLE);
        actions.setAdapter(null);
        heading.setText(m.online.name(id)+"  ·  正在读取…");
        refresh();
        if(m.tv!=null){focusTab();m.tv.update();}
        m.online.browse(id,page);
    }
    private void color(TextView v,boolean focus){
        boolean active=v==selected;
        v.setTextColor(focus?Main.INK:active?Main.MINT:Main.PAPER);
        v.setBackground(m.bg(focus?Main.PEACH:active?0xff234842:0xff243441,active&&!focus?Main.MINT:0));
    }
    private TextView tab(String name,boolean active,Runnable click){
        if(tabs.getChildCount()>0)m.gap(tabs,7);
        TextView v=m.button(name,click);
        if(active)selected=v;
        v.setSelected(active);
        v.setMinWidth(m.px(62));v.setMaxWidth(m.px(Main.PHONE?150:192));
        v.setPadding(m.px(13),0,m.px(13),0);
        v.setOnFocusChangeListener((view,f)->color(v,f));color(v,false);
        m.add(tabs,v,-2,-1,0);return v;
    }
    void refresh(){
        if(m.catalog==null)return;
        if(page!=null&&!page.current()){files();return;}
        Map<String,List<Catalog.Entry>> groups=m.catalog.smbFolders();
        if(!m.servers.refresh(groups)){m.clearBrowser();return;}
        boolean focus=hasFocus();
        tabs.removeAllViews();selected=null;
        for(boolean local:new boolean[]{true,false}){
            boolean found=false;
            for(Catalog.Entry e:m.catalog.entries){
                if(e.groupOnly()||e.local()!=local)continue;
                found=true;
                List<Catalog.Entry> group=groups.get(e.smbHost);
                if(group!=null&&group.size()>1){
                    if(group.get(0)==e)tab("SMB · "+e.smbHost,page==null&&m.servers.selected(e.smbHost),
                        ()->m.servers.show(e.smbHost)).setMaxWidth(m.px(192));
                    continue;
                }
                String name=e.shortcut()?m.catalog.owner(e).name+" / "+e.name:e.name;
                String prefix=local?"本地":"SMB";
                tab(name.startsWith(prefix)?name:prefix+" · "+name,page==null&&!m.servers.open()&&e==m.catalog.active,()->{
                    if(e==m.catalog.active&&m.lib!=null&&m.current!=null){files();return;}
                    m.activate(e);
                });
            }
            if(!found)tab(local?"＋ 本地":"＋ SMB",false,local?m::openLocal:m.libraries::addSmb);
        }
        Map<String,String> labels=new TreeMap<>();
        m.online.labels(labels);
        labels.keySet().stream().filter(m.online::enabled).sorted(Comparator.comparing(labels::get)).forEach(id->
            tab(labels.get(id),page!=null&&page.id.equals(id),()->open(id)));
        tab("在线音乐",false,m.online::open);
        if(focus&&!Main.PHONE)focusTab();
        TextView active=selected;
        if(active!=null)post(()->{
            if(active==selected&&(!hasFocus()||active.hasFocus()))
                scrollTo(Math.max(0,active.getLeft()-(getWidth()-active.getWidth())/2),0);
        });
    }
}
