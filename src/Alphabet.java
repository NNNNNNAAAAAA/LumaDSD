package net.lumadsd.tv;

import android.app.AlertDialog;
import android.graphics.*;
import android.text.TextUtils;
import android.view.*;
import android.widget.*;
import java.util.*;

/** The phone rail and the letter grid both jump into the current sorted result set. */
final class Alphabet extends View implements AbsListView.OnScrollListener {
    static final String LETTERS=Initials.ABC.toUpperCase(Locale.ROOT);
    final CollectionPage page;
    final Main m;
    final Paint ink=new Paint(Paint.ANTI_ALIAS_FLAG);
    final TextView preview;
    final int[] starts=new int[LETTERS.length()];
    int active=-1;
    boolean dragging,descending;

    Alphabet(CollectionPage page,FrameLayout area){
        super(page.m);this.page=page;m=page.m;
        setContentDescription("上下滑动按首字母定位");
        ink.setTextAlign(Paint.Align.CENTER);ink.setTypeface(Typeface.DEFAULT_BOLD);
        preview=m.text("",36,Main.INK);preview.setGravity(Gravity.CENTER);preview.setBackground(m.bg(Main.PEACH,0));
        preview.setVisibility(GONE);setVisibility(GONE);
        area.addView(this,new FrameLayout.LayoutParams(m.px(26),-1,Gravity.RIGHT));
        area.addView(preview,new FrameLayout.LayoutParams(m.px(68),m.px(68),Gravity.CENTER));
        page.list.setOnScrollListener(this);
    }
    void reset(boolean enabled,boolean music,int mode,boolean reverse){
        dragging=false;preview.setVisibility(GONE);descending=reverse;
        Arrays.fill(starts,-1);
        boolean show=enabled&&!page.rows.isEmpty();
        if(show)for(int i=0;i<page.rows.size();i++){
            CollectionPage.Row r=page.rows.get(i);
            int k=page.keys.get(music?page.field(r.cover,mode):r.label).section;
            if(starts[k]<0)starts[k]=i;
        }
        active=-1;
        setVisibility(show?VISIBLE:GONE);page.az.setVisibility(show?VISIBLE:GONE);
        page.list.setVerticalScrollBarEnabled(!show);
        page.list.setPadding(0,0,show?m.px(26):0,0);
        invalidate();
    }
    int at(int slot){return descending?starts.length-1-slot:slot;}
    public void onScrollStateChanged(AbsListView v,int state){}
    public void onScroll(AbsListView v,int first,int visible,int total){
        if(dragging||getVisibility()!=VISIBLE)return;
        int pos=-1,letter=-1;
        for(int i=0;i<starts.length;i++)if(starts[i]<=first&&starts[i]>pos){pos=starts[i];letter=i;}
        if(active!=letter){active=letter;invalidate();}
    }
    protected void onDraw(Canvas c){
        float step=getHeight()/(float)starts.length,x=getWidth()/2f;
        ink.setTextSize(Math.min(m.px(12),step*.82f));
        float off=(ink.ascent()+ink.descent())/2;
        for(int i=0;i<starts.length;i++){
            int k=at(i);
            float y=step*(i+.5f);
            if(k==active){
                ink.setColor(Main.PEACH);
                c.drawCircle(x,y,Math.min(x,step*.5f),ink);
            }
            ink.setColor(k==active?Main.INK:starts[k]<0?0xff52616d:Main.MINT);
            c.drawText(LETTERS,k,k+1,x,y-off,ink);
        }
    }
    void jump(int k){
        if(starts[k]<0)return;
        active=k;invalidate();
        preview.setText(LETTERS.substring(k,k+1));preview.setVisibility(VISIBLE);
        preview.removeCallbacks(hidePreview);
        if(!dragging)preview.postDelayed(hidePreview,550);
        page.list.setSelectionFromTop(starts[k],0);
    }
    final Runnable hidePreview=()->hide();
    void hide(){preview.setVisibility(GONE);}
    public boolean onTouchEvent(MotionEvent event){
        switch(event.getActionMasked()){
            case MotionEvent.ACTION_DOWN:
                getParent().requestDisallowInterceptTouchEvent(true);dragging=true;
                page.hideSearch();
                break;
            case MotionEvent.ACTION_MOVE:break;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                dragging=false;preview.postDelayed(hidePreview,350);
                getParent().requestDisallowInterceptTouchEvent(false);return true;
            default:return true;
        }
        int i=Math.max(0,Math.min(starts.length-1,(int)(event.getY()*starts.length/getHeight())));
        int k=at(i);
        if(k!=active||event.getActionMasked()==MotionEvent.ACTION_DOWN)jump(k);
        return true;
    }

    /** Phone selects a section. TV edits the same search field without invoking the IME. */
    static void panel(CollectionPage page){
        page.hideSearch();
        boolean phone=Main.PHONE;
        Main m=page.m;
        LinearLayout body=m.line(true);
        int p=m.px(16);body.setPadding(p,p,p,p);body.setBackground(m.bg(Main.INK,0));
        ScrollView scroll=new ScrollView(m);scroll.addView(body);
        AlertDialog dialog=new AlertDialog.Builder(m).setView(scroll).create();
        TextView header=m.text(phone?"按首字母跳转":"",18,Main.MINT);
        header.setEllipsize(TextUtils.TruncateAt.START);m.add(body,header,-1,36,0);
        String keys=phone?LETTERS:"ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789";
        int columns=6;
        LinearLayout line=null;
        TextView first=null;
        Runnable update=()->header.setText(page.state.query.isEmpty()?"输入首字母，如 ZJL":page.state.query+"    ·    "+page.rows.size()+" 首");
        if(!phone)update.run();
        for(int i=0;i<keys.length();i++){
            int k=i;
            if(i%columns==0){
                m.gap(body,6);line=m.line(false);m.add(body,line,-1,phone?45:39,0);
            }else m.gap(line,6);
            String letter=keys.substring(i,i+1);
            TextView key=m.button(letter,()->{
                if(phone){dialog.dismiss();page.rail.jump(k);}
                else{page.search.append(letter);update.run();}
            });
            key.setTextSize(0,m.px(18));m.add(line,key,0,-1,1);
            if(i==0)first=key;
            if(phone){
                if(page.rail.starts[k]<0){key.setEnabled(false);key.setAlpha(.27f);}
                else key.setTextColor(Main.MINT);
            }
        }
        if(phone){
            m.gap(line,6);m.add(line,m.button("返回",dialog::dismiss),0,-1,3);
        }else{
            m.gap(body,12);LinearLayout actions=m.line(false);m.add(body,actions,-1,40,0);
            m.add(actions,m.button("删除",()->{
                String q=page.search.getText().toString();
                if(!q.isEmpty()){
                    page.search.setText(q.substring(0,q.offsetByCodePoints(q.length(),-1)));
                    page.search.setSelection(page.search.length());update.run();
                }
            }),0,-1,1);m.gap(actions,7);
            m.add(actions,m.button("清空",()->{page.search.setText("");update.run();}),0,-1,1);m.gap(actions,7);
            m.add(actions,m.button("查看结果",()->{dialog.dismiss();page.list.post(page::focusList);}),0,-1,2);
        }
        dialog.show();
        if(!phone){
            dialog.getWindow().setLayout(m.px(464),-2);
            first.requestFocus();
        }
    }
}
