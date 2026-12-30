package net.lumadsd.tv;

import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ListView;
import android.widget.TextView;

/** TV only. Moving between the two panes never changes the playback queue. */
final class TvNavigation {
    static final Object MORE=new Object();
    // Keep ListView's selection and scroll anchor while the row action is highlighted.
    private TextView more;
    private Object moreItem;
    private int moreColor;
    private final Main m;
    private final ViewGroup header;
    private final TextView libraryButton,queueButton;
    private final GradientDrawable outline;
    private ListView savedList;
    private int row=-1,top,consumed=KeyEvent.KEYCODE_UNKNOWN;
    private Object savedItem;
    private ViewGroup shortcut;
    private boolean outlined;

    TvNavigation(Main main,ViewGroup header,TextView library,TextView queue){
        m=main;this.header=header;libraryButton=library;queueButton=queue;
        outline=m.bg(0x0affb589,Main.PEACH);
        outline.setStroke(m.px(3),Main.PEACH);
        outline.setCornerRadius(m.px(13));
        // These touch targets duplicate labeled buttons and have no D-pad indicator.
        for(View v:new View[]{m.sleeve,m.title,m.format,m.stamp})v.setFocusable(false);
        m.background.getViewTreeObserver().addOnGlobalFocusChangeListener((old,next)->{
            clearMore();
            if(shortcut!=null&&!shortcut.hasFocus())shortcut=null;
            update();
        });
        m.playerPanel.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->{if(outlined)placeOutline();});
        update();
    }
    private void placeOutline(){
        Rect bounds=new Rect();
        m.playerPanel.getDrawingRect(bounds);
        m.background.offsetDescendantRectToMyCoords(m.playerPanel,bounds);
        bounds.inset(-m.px(9),-m.px(6));
        bounds.bottom=Math.min(bounds.bottom,m.hint.getTop());
        outline.setBounds(bounds);
    }
    private boolean lyrics(){return m.lyrics.panel.getVisibility()==View.VISIBLE;}
    private CollectionPage collection(){return !lyrics()&&m.shelf.browsing()?m.shelf.page:null;}
    private ListView rightList(){
        CollectionPage p=collection();
        return lyrics()?m.lyrics.list:p==null?m.sources.list():p.list;
    }
    // A background index refresh rebuilds the rows. Keep a key, not an album's action and track list.
    private Object item(ListView list,int pos){
        Object value=list.getItemAtPosition(pos);
        if(!(value instanceof CollectionPage.Row))return value;
        CollectionPage.Row r=(CollectionPage.Row)value;
        return r.action==null?r.cover.key():r.label+"\n"+r.caption;
    }
    void reset(){
        clearMore();
        shortcut=null;savedList=null;savedItem=null;
    }
    private TextView rowMore(ListView list){
        View row=list.getSelectedView();
        TextView button=row==null?null:row.findViewWithTag(MORE);
        return button!=null&&button.isShown()&&button.isClickable()?button:null;
    }
    private boolean focusMore(ListView list){
        more=rowMore(list);
        if(more==null)return false;
        moreItem=list.getSelectedItem();
        moreColor=more.getCurrentTextColor();
        more.setBackground(m.bg(Main.PEACH,0));
        more.setTextColor(Main.INK);
        update();
        return true;
    }
    void clearMore(){
        if(more==null)return;
        more.setBackground(null);
        more.setTextColor(moreColor);
        more=null;moreItem=null;
    }
    boolean canFocusFiles(){
        return !lyrics()&&!m.shelf.browsing()&&!m.playerPanel.hasFocus()&&!m.sources.hasFocus()&&shortcut==null;
    }
    private void remember(){
        ListView list=rightList();
        if(!list.hasFocus())return;
        int pos=list.getSelectedItemPosition();
        View selected=list.getSelectedView();
        if(pos<0||pos>=list.getCount()||selected==null){reset();return;}
        savedList=list;row=pos;top=selected.getTop();savedItem=item(list,pos);
    }
    private boolean restore(){
        ListView list=rightList();
        shortcut=null;
        CollectionPage current=collection();
        if(current!=null&&current.discovering()){
            reset();current.discovery.focusGrid();return true;
        }
        if(list.isShown()&&list.getCount()>0&&list.requestFocus()){
            if(list==savedList&&row>=0&&row<list.getCount()&&
                java.util.Objects.equals(savedItem,item(list,row))){
                list.setSelectionFromTop(row,top);
            }
            reset();
            return true;
        }
        reset();
        if(lyrics())return m.lyrics.panel.requestFocus();
        CollectionPage p=collection();
        if(p!=null)return (p.inQueue()?p.back:p.activeTab()).requestFocus();
        return m.setting.requestFocus();
    }
    private boolean jumpTo(View target){
        remember();
        shortcut=(ViewGroup)target.getParent();
        if(!target.requestFocus()){shortcut=null;return false;}
        update();
        return true;
    }
    private boolean menu(CollectionPage p){
        return jumpTo(p==null?m.setting:p.inQueue()?queueButton:p.discovering()?m.discoverButton:libraryButton);
    }
    boolean back(){
        if(more!=null){clearMore();update();return true;}
        if(m.playerPanel.hasFocus())return restore();
        if(m.sources.hasFocus()&&!m.sources.online())return restore();
        CollectionPage p=collection();
        if(p==null)return !lyrics()&&!m.sources.online()&&rightList().hasFocus()&&
            (m.servers.open()||m.atRoot()&&!m.servers.hasParent())&&menu(null);
        if(p.discovering()){
            DiscoverPage d=p.discovery;
            if(d.cards.hasFocus()||d.action.hasFocus())return jumpTo(d.tabs[d.section]);
            if(d.hasFocus())return menu(p);
            return false;
        }
        if(!p.atRoot())return false;
        if(p.list.hasFocus())return jumpTo(p.activeTab());
        return p.strip.hasFocus()&&menu(p);
    }
    boolean key(KeyEvent event){
        int key=event.getKeyCode();
        if(key==KeyEvent.KEYCODE_UNKNOWN)return false;
        if(event.getAction()==KeyEvent.ACTION_UP){
            if(key!=consumed)return false;
            consumed=KeyEvent.KEYCODE_UNKNOWN;return true;
        }
        if(event.getAction()!=KeyEvent.ACTION_DOWN)return false;
        if(event.getRepeatCount()>0)return key==consumed;
        consumed=KeyEvent.KEYCODE_UNKNOWN;
        View focus=m.getCurrentFocus();
        CollectionPage p=collection();
        boolean moved=false;
        if(more!=null){
            TextView target=more;
            boolean current=rightList().hasFocus()&&rowMore(rightList())==target&&rightList().getSelectedItem()==moreItem;
            clearMore();update();
            if(key==KeyEvent.KEYCODE_DPAD_CENTER||key==KeyEvent.KEYCODE_ENTER||key==KeyEvent.KEYCODE_NUMPAD_ENTER){
                consumed=key;
                if(current)target.performClick();
                return true;
            }
            if(key==KeyEvent.KEYCODE_DPAD_LEFT){consumed=key;return true;}
            if(key==KeyEvent.KEYCODE_DPAD_RIGHT&&current){
                if(p!=null)moved=jumpTo(p.strip.isShown()?p.activeTab():p.back);
                else {remember();moved=m.sources.focusTab();}
            }
        }
        if(!moved&&key==KeyEvent.KEYCODE_DPAD_RIGHT&&!lyrics()&&rightList().hasFocus()){
            moved=focusMore(rightList());
            if(!moved&&p==null){remember();moved=m.sources.focusTab();}
        }else if(key==KeyEvent.KEYCODE_DPAD_UP&&p!=null&&shortcut!=null&&shortcut!=header&&shortcut.hasFocus()){
            moved=menu(p);
        }else if(m.sources.hasFocus()&&key==KeyEvent.KEYCODE_DPAD_UP){
            moved=m.setting.requestFocus();
        }else if(m.sources.hasFocus()&&key==KeyEvent.KEYCODE_DPAD_DOWN&&(m.sources.online()||m.servers.open())){
            moved=m.sources.showingHome()?m.sources.home.platform.requestFocus():restore();
        }else if(m.sources.showingHome()&&m.sources.home.platform.hasFocus()&&key==KeyEvent.KEYCODE_DPAD_UP){
            moved=m.sources.focusTab();
        }else if(key==KeyEvent.KEYCODE_DPAD_LEFT&&rightList().hasFocus()){
            remember();
            moved=m.play.requestFocus();
        }else if(key==KeyEvent.KEYCODE_DPAD_UP&&focus==m.play){
            moved=(m.standardButton.isShown()?m.standardButton:m.bar).requestFocus();
        }else if(key==KeyEvent.KEYCODE_DPAD_UP&&(focus==m.bar||focus==m.standardButton)){
            moved=menu(p);
        }else if(key==KeyEvent.KEYCODE_DPAD_DOWN&&(focus==m.bar||focus==m.standardButton)){
            moved=m.play.requestFocus();
        }else if(key==KeyEvent.KEYCODE_DPAD_RIGHT&&m.playerPanel.hasFocus()&&focus!=null&&focus!=m.bar){
            View next=focus.focusSearch(View.FOCUS_RIGHT);
            if(!insidePlayer(next))moved=restore();
        }else if(shortcut!=null&&shortcut.hasFocus()&&key==KeyEvent.KEYCODE_DPAD_DOWN){
            moved=restore();
        }
        if(moved)consumed=key;
        return moved;
    }
    private boolean insidePlayer(View v){
        while(v!=null){
            if(v==m.playerPanel)return true;
            v=v.getParent() instanceof View?(View)v.getParent():null;
        }
        return false;
    }
    void update(){
        boolean player=m.playerPanel.hasFocus();
        if(player!=outlined){
            outlined=player;
            if(player){placeOutline();m.background.getOverlay().add(outline);}
            else m.background.getOverlay().remove(outline);
        }
        CollectionPage p=collection();
        String destination=lyrics()?"歌词":p==null?"文件列表":p.inQueue()?"队列":p.discovering()?"发现":"曲库";
        String text;
        if(more!=null)text="确认键打开歌曲选项    ← 回到歌曲    → "+(p==null?"音源栏":p.strip.isShown()?"分类栏":"工具栏")+"    再按 ↑ 到顶部菜单";
        else if(player)text=m.bar.hasFocus()?"播放进度    ← → 调整    ↑ 顶部菜单    ↓ 播放按钮    返回键回到"+destination:
            m.standardButton.hasFocus()?"确认仅本曲用普通音质    ↑ 顶部菜单    ↓ 重试    返回键回到"+destination:
            m.play.hasFocus()&&m.standardButton.isShown()?"确认按原音质重试    ↑ 仅这首用普通音质    返回键回到"+destination:
            m.play.hasFocus()?"播放控制    ↑ 进度条    再按 ↑ 到顶部菜单    返回键回到"+destination:
            "播放控制    方向键选择    确认键操作    返回键回到"+destination;
        else if(header.hasFocus())text="顶部菜单    ← → 选择    确认键打开"+(shortcut!=null?"    ↓ 回到原位置":"");
        else if(shortcut!=null&&shortcut.hasFocus()&&p!=null&&!p.discovering())text="← → 选择    确认键打开    ↑ 顶部菜单    ↓ 回到原位置";
        else if(lyrics())text=m.lyrics.list.hasFocus()?"歌词    ← 播放控制    确认键跳转    返回键回到列表":
            "歌词    ← → 选择    返回键回到列表";
        else if(m.sources.hasFocus())text="← → 选择音源    确认键切换    ↓ 浏览    ↑ 顶部菜单";
        else if(p==null&&m.servers.open()&&!m.sources.online())text="← 播放控制    → 切换音源    确认打开目录    长按确认管理    返回键到顶部菜单";
        else if(p==null)text="← 播放控制    "+(m.sources.online()&&rightList().hasFocus()&&rowMore(rightList())!=null?"→ 选中 ⋯    再按 → 到音源栏    ":"→ 切换音源    ")+
            (m.sources.nested()?"返回键上一级":m.sources.online()?"返回键回到目录":!m.atRoot()?"返回键上一级    ← ↑ ↑ 顶部菜单":
                m.servers.hasParent()?"返回键回到服务器目录":"返回键到顶部菜单");
        else if(p.discovering())text=p.discovery.cards.hasFocus()?"方向键选分类    确认查看歌曲    返回键回到分类栏":
            "← → 选择    确认键切换    ↓ 浏览    返回键到顶部菜单";
        else if(p.strip.hasFocus()&&p.atRoot())text="曲库分类    ← → 选择    确认键切换    "+
            (shortcut!=null?"↓ 回到原位置    ":"")+"返回键到顶部菜单";
        else if(p.search.hasFocus())text="搜索    确认键输入    返回键关闭输入";
        else if(!p.list.hasFocus())text="方向键选择    确认键打开    返回键上一级";
        else if(p.state.exclusions)text="确认键排除或恢复歌手    仅影响发现    返回键上一级";
        else text="← 播放控制    "+(p.artistList()?"→ 收藏或取消收藏    ":p.shown.isEmpty()?"确认键打开    ":"→ 选中 ⋯    ")+(p.atRoot()?"返回键到分类    再按返回到顶部菜单":
            "返回键上一级    ← ↑ ↑ 顶部菜单");
        m.hint.setText(text);m.hint.setTextColor(player?Main.PEACH:Main.MUTED);
    }
}
