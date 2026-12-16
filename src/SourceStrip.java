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
    private final TextView heading;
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
        heading=m.text("",19,Main.PAPER);m.add(web,heading,-1,43,0);
        actions=new ListView(m);
        actions.setDivider(new ColorDrawable(0));actions.setDividerHeight(m.px(4));
        actions.setDrawSelectorOnTop(true);
        actions.setSelector(m.bg(0x244ebaa8,Main.MINT));
        m.add(web,actions,-1,0,1);
    }
    boolean online(){return page!=null;}
    ListView list(){return online()?actions:m.list;}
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
            heading.setVisibility(GONE);
            home=new LxHome(m,id,keys,initial,actions);
            web.addView(home,0,new LinearLayout.LayoutParams(-1,-2));
            home.start();
        }
        void show(String[] names,IntConsumer select){
            if(page!=this||!m.online.enabled(id))return;
            heading.setText(m.online.name(id)+(names.length==0?"  ·  暂无内容":""));
            actions.setAdapter(new ArrayAdapter<String>(m,android.R.layout.simple_list_item_1,names){
                public View getView(int pos,View recycled,ViewGroup parent){
                    TextView t=recycled==null?m.text("",16,Main.PAPER):(TextView)recycled;
                    t.setText(getItem(pos));t.setSingleLine(false);t.setMaxLines(2);
                    t.setPadding(m.px(14),m.px(8),m.px(14),m.px(8));
                    t.setMinHeight(m.px(50));t.setBackground(m.bg(0xff20303d,0));
                    return t;
                }
            });
            actions.setOnItemClickListener((v,row,n,key)->{
                if(page==this&&m.online.enabled(id))select.accept(n);
            });
        }
    }
    void clearHome(){
        if(home!=null){home.cancel();home.hideKeyboard();web.removeView(home);home=null;}
        actions.setOnItemClickListener(null);
        heading.setVisibility(VISIBLE);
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
    private void tab(String name,boolean active,Runnable click){
        if(tabs.getChildCount()>0)m.gap(tabs,7);
        TextView v=m.button(name,click);
        if(active)selected=v;
        v.setSelected(active);
        v.setMinWidth(m.px(62));v.setMaxWidth(m.px(Main.PHONE?150:192));
        v.setPadding(m.px(13),0,m.px(13),0);
        v.setOnFocusChangeListener((view,f)->color(v,f));color(v,false);
        m.add(tabs,v,-2,-1,0);
    }
    void refresh(){
        if(m.catalog==null)return;
        if(page!=null&&!m.online.enabled(page.id)){files();return;}
        boolean focus=hasFocus();
        tabs.removeAllViews();selected=null;
        for(boolean local:new boolean[]{true,false}){
            boolean found=false;
            for(Catalog.Entry e:m.catalog.entries){
                if(e.groupOnly()||e.local()!=local)continue;
                found=true;
                String name=e.shortcut()?m.catalog.owner(e).name+" / "+e.name:e.name;
                String prefix=local?"本地":"SMB";
                tab(name.startsWith(prefix)?name:prefix+" · "+name,page==null&&e==m.catalog.active,()->{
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
