package net.lumadsd.tv;

import android.text.*;
import android.view.*;
import android.view.inputmethod.*;
import android.widget.*;
import java.util.*;
import java.util.function.IntConsumer;

/** A single source's chart and search view. Searches stay in memory only. */
final class LxHome extends LinearLayout {
    final Main m;
    final String id;
    final ListView list;
    final TextView platform,hot,newest,summary,submitButton;
    final EditText search;
    private final String[] keys;
    private WebAudio.Session pending;
    private String key,query="";
    private boolean fresh;
    private int page=1;

    LxHome(Main m,String id,String[] keys,String initial,ListView list){
        super(m);this.m=m;this.id=id;this.list=list;this.keys=keys;
        setOrientation(VERTICAL);
        LinearLayout row=m.line(false);m.add(this,row,-1,42,0);
        platform=m.button("",()->m.shelf.select("选择音乐平台",
            Arrays.stream(keys).map(Online::platformName).toArray(String[]::new),i->choose(keys[i])));
        m.add(row,platform,110,39,0);m.gap(row,7);
        search=new EditText(m);
        search.setSingleLine();search.setTextSize(0,15*m.scale);search.setTextColor(Main.PAPER);
        search.setHint("歌名或艺术家");search.setHintTextColor(Main.MUTED);
        search.setImeOptions(EditorInfo.IME_ACTION_SEARCH|EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        search.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        search.setFilters(new InputFilter[]{new InputFilter.LengthFilter(120)});
        search.setSaveEnabled(false);search.setBackground(m.bg(0xff14212c,0));
        search.setPadding(m.px(10),0,m.px(8),0);
        search.setOnFocusChangeListener((v,f)->v.setBackground(m.bg(0xff14212c,f?Main.PEACH:0)));
        search.setOnEditorActionListener((v,action,e)->{
            if(e!=null&&e.getAction()!=KeyEvent.ACTION_DOWN)return true;
            submit();return true;
        });
        m.add(row,search,0,39,1);m.gap(row,7);
        submitButton=m.button("搜索",this::submit);m.add(row,submitButton,54,39,0);
        LinearLayout filters=m.line(false);m.add(this,filters,-1,46,0);
        hot=m.button("热歌榜",()->chart(false));newest=m.button("新歌榜",()->chart(true));
        m.add(filters,hot,70,35,0);m.gap(filters,6);m.add(filters,newest,70,35,0);
        summary=m.text("",13,Main.MUTED);summary.setGravity(Gravity.CENTER);
        m.add(filters,summary,0,38,1);
        m.add(filters,m.button("更多",this::more),54,35,0);
        key=initial;
    }
    void start(){choose(key);}
    private void choose(String value){
        key=value;
        m.online.platform(id,key);
        platform.setText(Online.platformName(value)+" ▾");
        boolean supported=PlatformCatalog.PLATFORMS.contains(value);
        search.setVisibility(supported?VISIBLE:GONE);
        submitButton.setVisibility(supported?VISIBLE:GONE);
        hot.setVisibility(supported?VISIBLE:GONE);
        newest.setVisibility(supported&&!key.equals("kg")?VISIBLE:GONE);
        hot.setText(key.equals("kg")?"热门榜":"热歌榜");
        chart(false);
    }
    private void more(){
        m.shelf.select(Online.platformName(key),new String[]{"刷新列表","填写曲目 ID 或 musicInfo"},n->{
            if(n==0)load();else m.online.manual(id,key);
        });
    }
    void cancel(){
        if(pending!=null)pending.cancel();
        pending=null;
    }
    void hideKeyboard(){
        m.getSystemService(InputMethodManager.class).hideSoftInputFromWindow(search.getWindowToken(),0);
        search.clearFocus();
    }
    boolean back(){
        if(!query.isEmpty()||search.length()>0){chart(fresh);return true;}
        return false;
    }
    private void submit(){
        String q=search.getText().toString().trim();
        if(q.isEmpty()){chart(fresh);return;}
        query=q;page=1;load();
    }
    private void chart(boolean latest){
        fresh=latest;query="";page=1;search.setText("");load();
    }
    private void tint(TextView b,boolean selected){
        b.setSelected(selected);
        b.setOnFocusChangeListener((v,f)->{
            b.setTextColor(f?Main.INK:selected?Main.MINT:Main.MUTED);
            b.setBackground(m.bg(f?Main.PEACH:selected?0xff234842:0,0));
        });
        b.getOnFocusChangeListener().onFocusChange(b,b.hasFocus());
    }
    private void load(){
        if(m.tv!=null)m.tv.clearMore();
        hideKeyboard();cancel();
        tint(hot,query.isEmpty()&&!fresh);tint(newest,query.isEmpty()&&fresh);
        list.setAdapter(null);list.setOnItemClickListener(null);list.setOnItemLongClickListener(null);
        if(!PlatformCatalog.PLATFORMS.contains(key)){
            summary.setText("仅支持曲目 ID");
            notice("填写曲目 ID 或 musicInfo",()->m.online.manual(id,key));return;
        }
        summary.setText(query.isEmpty()?"正在加载…":"正在搜索…");
        pending=new WebAudio.Session();
        m.online.loadHome(this,pending,key,fresh,query,page);
    }
    private void notice(String label,Runnable click){
        list.setAdapter(new ArrayAdapter<String>(m,android.R.layout.simple_list_item_1,new String[]{label}){
            public View getView(int i,View old,ViewGroup parent){
                TextView t=m.text(label,15,Main.MINT);t.setGravity(Gravity.CENTER);
                t.setSingleLine(false);t.setMinHeight(m.px(68));return t;
            }
        });
        list.setOnItemClickListener((v,r,n,k)->click.run());
    }
    void failed(WebAudio.Session session,String why){
        if(pending!=session)return;
        summary.setText("加载失败");
        notice(why+" · 点此重试",this::load);
    }
    void result(WebAudio.Session session,List<Song> tracks,boolean more,String note,IntConsumer select,IntConsumer options){
        if(pending!=session)return;
        boolean find=!query.isEmpty();
        summary.setText((!note.isEmpty()?note+" · ":find?"第 "+page+" 页 · ":"")+tracks.size()+" 首");
        if(tracks.isEmpty()){
            notice("没有匹配歌曲，点此返回榜单",()->chart(fresh));return;
        }
        int before=page>1?1:0;
        list.setAdapter(new BaseAdapter(){
            public int getCount(){return tracks.size()+before+(more?1:0);}
            public Object getItem(int i){int n=i-before;return n<0?"上一页":n>=tracks.size()?"下一页":tracks.get(n);}
            public long getItemId(int i){return i;}
            public int getViewTypeCount(){return 2;}
            public int getItemViewType(int i){return getItem(i) instanceof Song?0:1;}
            public View getView(int i,View old,ViewGroup parent){
                if(getItemViewType(i)==1){
                    TextView b=m.text((String)getItem(i),15,Main.MINT);
                    b.setGravity(Gravity.CENTER);b.setMinHeight(m.px(50));return b;
                }
                LinearLayout row=(LinearLayout)old;
                if(row==null){
                    row=m.line(false);row.setBackground(m.bg(0xff1c2b38,0));
                    row.setPadding(0,m.px(6),m.px(3),m.px(6));
                    TextView rank=m.text("",15,Main.MINT);rank.setGravity(Gravity.CENTER);m.add(row,rank,44,-1,0);
                    LinearLayout info=m.line(true);m.add(row,info,0,-2,1);
                    m.add(info,m.text("",16,Main.PAPER),-1,25,0);
                    m.add(info,m.text("",13,Main.MUTED),-1,21,0);
                    m.add(row,SourceStrip.moreButton(m),44,44,0);
                }
                int number=(page-1)*PlatformCatalog.PAGE+i-before+1;
                Song s=tracks.get(i-before);
                SourceStrip.bindMore((TextView)row.getChildAt(2),s.title,()->{
                    if(pending==session)options.accept(i-before);
                });
                TextView rank=(TextView)row.getChildAt(0);
                rank.setText(String.valueOf(number));rank.setTextColor(!find&&number<=3?Main.PEACH:Main.MINT);
                LinearLayout info=(LinearLayout)row.getChildAt(1);
                ((TextView)info.getChildAt(0)).setText(s.title);
                ((TextView)info.getChildAt(1)).setText(s.artist+(s.album.isEmpty()?"":"  ·  "+s.album));
                return row;
            }
        });
        list.setOnItemClickListener((v,r,i,k)->{
            if(i<before||i-before==tracks.size()){page+=i<before?-1:1;load();}
            else select.accept(i-before);
        });
        list.setOnItemLongClickListener((v,r,i,k)->{
            if(pending!=session||i<before||i-before>=tracks.size())return false;
            options.accept(i-before);return true;
        });
        if(!Main.PHONE&&isShown()&&hasWindowFocus()&&(hasFocus()||m.getCurrentFocus()==null))list.requestFocus();
    }
}
