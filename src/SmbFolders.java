package net.lumadsd.tv;

import android.graphics.*;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.StateListDrawable;
import android.text.TextUtils;
import android.view.*;
import android.widget.*;
import java.util.*;
import net.lumadsd.tv.Catalog.Entry;

/** The server level contains saved locations only. A row is still a real Catalog entry. */
final class SmbFolders {
    private static final String HOME="smbFolderHome";
    private final Main m;
    private final View files;
    private final LinearLayout panel;
    private final TextView heading;
    final ListView list;
    private String host="";
    private List<Entry> items=Collections.emptyList();

    SmbFolders(Main main,LinearLayout body,View physical){
        m=main;files=physical;
        m.add(body,files,-1,0,1);
        panel=m.line(true);panel.setVisibility(View.GONE);
        m.add(body,panel,-1,0,1);
        heading=m.text("",14,Main.MUTED);
        m.add(panel,heading,-1,38,0);
        list=new ListView(m);
        list.setDivider(new ColorDrawable(0));list.setDividerHeight(m.px(5));
        StateListDrawable focus=new StateListDrawable();
        focus.addState(new int[]{android.R.attr.state_focused},m.bg(0x20ffb589,Main.PEACH));
        focus.addState(new int[]{android.R.attr.state_pressed},m.bg(0x20ffb589,Main.PEACH));
        focus.addState(new int[0],new ColorDrawable(Color.TRANSPARENT));
        list.setSelector(focus);list.setDrawSelectorOnTop(true);
        list.setAdapter(rows);
        list.setOnItemClickListener((v,row,pos,id)->{
            Entry e=(Entry)row.getTag();
            if(items.contains(e))m.activate(e,e.root);
        });
        list.setOnItemLongClickListener((v,row,pos,id)->{
            manage((Entry)row.getTag());return true;
        });
        m.add(panel,list,-1,0,1);
    }
    boolean open(){return !host.isEmpty();}
    boolean selected(String key){return open()?host.equals(key):m.catalog.active!=null&&m.catalog.active.smbHost.equals(key);}
    boolean hasParent(){
        if(open()||m.catalog==null||m.catalog.active==null)return false;
        String key=m.catalog.active.smbHost;
        if(!key.isEmpty())for(Entry e:m.catalog.entries)
            if(e!=m.catalog.active&&key.equals(e.smbHost))return true;
        return false;
    }
    boolean up(){
        if(!hasParent())return false;
        show(m.catalog.active.smbHost);return true;
    }
    boolean restore(){
        String id=m.prefs.getString(HOME,"");
        if(id.isEmpty())return false;
        for(Entry e:m.catalog.entries)if(e.id.equals(id)){
            List<Entry> group=m.catalog.smbFolders().get(e.smbHost);
            if(group!=null&&group.size()>1){show(e.smbHost);return true;}
        }
        m.prefs.edit().remove(HOME).apply();
        return false;
    }
    void show(String key){
        m.shelf.dismissMenu();
        if(m.tv!=null)m.tv.reset();
        m.resetFiles();
        host=key;
        files.setVisibility(View.GONE);panel.setVisibility(View.VISIBLE);
        m.sources.files();
        m.expand(false);
        list.setSelection(Math.max(0,items.indexOf(m.catalog.active)));
        if(m.tv!=null)m.tv.update();
    }
    void leave(){
        if(!open())return;
        host="";items=Collections.emptyList();rows.notifyDataSetChanged();
        panel.setVisibility(View.GONE);files.setVisibility(View.VISIBLE);
        m.prefs.edit().remove(HOME).apply();
    }
    boolean refresh(Map<String,List<Entry>> groups){
        if(!open())return true;
        List<Entry> group=groups.get(host);
        if(group==null||group.size()<2)return false;
        items=group;
        String id=items.get(0).id;
        if(!id.equals(m.prefs.getString(HOME,"")))m.prefs.edit().putString(HOME,id).apply();
        m.stamp.setText("SMB · "+host);
        heading.setText("已保存的目录  ·  "+items.size()+" 个");
        rows.notifyDataSetChanged();
        return true;
    }
    private void manage(Entry e){
        if(items.contains(e))m.libraries.manageFolder(e);
    }
    private final class Row extends LinearLayout {
        final TextView title,detail,edit;
        Row(){
            super(m);setGravity(Gravity.CENTER_VERTICAL);
            setPadding(m.px(14),0,m.px(7),0);
            setLayoutParams(new AbsListView.LayoutParams(-1,m.px(Main.PHONE?68:58)));
            m.add(this,new View(m){
                final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
                protected void onDraw(Canvas c){
                    float w=getWidth(),h=getHeight(),r=w*.11f;
                    paint.setColor(0xff579d94);
                    c.drawRoundRect(0,0,w*.48f,h*.65f,r,r,paint);
                    c.drawRoundRect(0,h*.15f,w,h,r,r,paint);
                    paint.setColor(Main.MINT);
                    c.drawRoundRect(0,h*.30f,w,h,r,r,paint);
                }
            },23,19,0);
            m.gap(this,12);
            LinearLayout info=m.line(true);m.add(this,info,0,-1,1);
            title=m.text("",16,Main.PAPER);detail=m.text("",12,Main.MUTED);
            detail.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            m.add(info,title,-1,26,0);m.add(info,detail,-1,20,0);
            m.gap(this,6);
            edit=m.text(Main.PHONE?"管理":"›",Main.PHONE?14:24,Main.PHONE?Main.MINT:Main.MUTED);
            edit.setGravity(Gravity.CENTER);
            if(Main.PHONE){
                edit.setOnClickListener(v->manage((Entry)getTag()));edit.setFocusable(false);
            }
            m.add(this,edit,Main.PHONE?54:24,48,0);
        }
        void bind(Entry e){
            setTag(e);
            String address=Library.normalize(e.address),server=Library.server(address);
            boolean shares=address.equals(server);
            String path=shares?"全部共享":address.substring(server.length()+1);
            String name=e.name.equals(e.address)?path.substring(path.lastIndexOf('/')+1):e.name;
            String context=e.shortcut()?m.catalog.owner(e).name+"  ·  ":"";
            if(server.contains(":"))context+="端口 "+server.substring(server.indexOf(':')+1)+"  ·  ";
            title.setText(name);
            detail.setText(context+(shares?"列出可访问的共享目录":path.equals(name)?"共享目录":path));
            if(Main.PHONE)edit.setContentDescription("管理 "+name);
            setBackground(m.bg(e==m.catalog.active?0xff23443f:0xff20303d,0));
        }
    }
    private final BaseAdapter rows=new BaseAdapter(){
        public int getCount(){return items.size();}
        public Entry getItem(int i){return items.get(i);}
        public long getItemId(int i){return i;}
        public View getView(int i,View old,ViewGroup parent){
            Row row=old==null?new Row():(Row)old;
            row.bind(getItem(i));return row;
        }
    };
}
