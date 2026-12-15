package net.lumadsd.tv;

import android.app.Dialog;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.*;
import android.widget.*;
import java.util.ArrayList;
import java.util.function.Supplier;

/** A full-window page above the player. Child dialogs return to the same scroll and focus position. */
class MenuPage extends Dialog {
    final Main m;
    final LinearLayout left,right;
    final TextView subtitle;
    private final ScrollView scroll;
    private final ArrayList<Runnable> bindings=new ArrayList<>();
    private View first;
    private final Runnable tick=new Runnable(){
        public void run(){
            if(!isShowing())return;
            refresh();m.timer.postDelayed(this,1000);
        }
    };
    MenuPage(Main m,String title,String detail){
        super(m,Main.PHONE?android.R.style.Theme_Material_NoActionBar:android.R.style.Theme_Material_NoActionBar_Fullscreen);
        this.m=m;
        Window window=getWindow();
        if(!Main.PHONE)window.getDecorView().setSystemUiVisibility(5894);
        LinearLayout root=m.line(true);
        root.setBackground(new GradientDrawable(GradientDrawable.Orientation.TL_BR,
            new int[]{0xff1e323f,0xff121e29,0xff0d151e}));
        if(Main.PHONE)root.setOnApplyWindowInsetsListener((v,insets)->{
            v.setPadding(m.px(18),insets.getSystemWindowInsetTop()+m.px(10),m.px(18),insets.getSystemWindowInsetBottom());
            return insets;
        });
        else root.setPadding(m.px(38),m.px(18),m.px(38),m.px(18));
        LinearLayout bar=m.line(false);m.add(root,bar,-1,46,0);
        m.add(bar,m.button("‹  返回",this::dismiss),72,38,0);m.gap(bar,15);
        TextView heading=m.text(title,23,Main.PAPER);heading.setTypeface(Typeface.DEFAULT_BOLD);
        m.add(bar,heading,0,-1,1);
        subtitle=m.text(detail,14,Main.MUTED);m.add(bar,subtitle,-2,-1,0);
        scroll=new ScrollView(m);scroll.setVerticalScrollBarEnabled(false);
        m.add(root,scroll,-1,0,1);
        LinearLayout body=m.line(true);scroll.addView(body);
        if(Main.PHONE)left=right=body;
        else{
            LinearLayout cols=m.line(false);cols.setGravity(Gravity.TOP);m.add(body,cols,-1,-2,0);
            left=m.line(true);right=m.line(true);
            m.add(cols,left,0,-2,1);m.gap(cols,24);m.add(cols,right,0,-2,1);
        }
        m.gap(left,5);if(left!=right)m.gap(right,5);
        setContentView(root);
        window.setLayout(-1,-1);
        setTitle(title);
    }
    void open(View target){
        if(Main.PHONE)m.gap(left,22);
        show();
        getWindow().setLayout(-1,-1);
        refresh();
        scroll.post(()->{
            if(!isShowing())return;
            View initial=target==null?first:target;
            if(initial==null)return;
            if(!Main.PHONE)initial.requestFocus();
            else if(target!=null)scroll.scrollTo(0,initial.getTop()+((View)initial.getParent()).getTop()-m.px(44));
        });
        m.timer.postDelayed(tick,1000);
    }
    @Override public void onWindowFocusChanged(boolean focused){
        super.onWindowFocusChanged(focused);
        if(focused)refresh();
    }
    @Override protected void onStop(){m.timer.removeCallbacks(tick);super.onStop();}
    private void refresh(){for(Runnable b:bindings)b.run();}
    void bind(TextView text,Supplier<String> value){
        bindings.add(()->{
            String next=value.get();
            if(!next.contentEquals(text.getText()))text.setText(next);
        });
    }
    LinearLayout group(LinearLayout column,String label){
        m.gap(column,10);
        TextView heading=m.text(label,14,Main.MINT);heading.setTypeface(Typeface.DEFAULT_BOLD);
        m.add(column,heading,-1,31,0);
        LinearLayout panel=m.line(true);
        panel.setBackground(m.bg(0xff20313e,0));
        m.add(column,panel,-1,-2,0);
        return panel;
    }
    private LinearLayout item(LinearLayout panel,String label,Runnable action){
        if(panel.getChildCount()>0){
            View rule=new View(m);rule.setBackgroundColor(0x203f6576);
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,1);
            lp.setMargins(m.px(14),0,m.px(14),0);panel.addView(rule,lp);
        }
        LinearLayout row=m.line(false);
        row.setPadding(m.px(14),0,m.px(13),0);
        TextView name=m.text(label,16,Main.PAPER);
        m.add(row,name,0,-1,1);
        row.setFocusable(true);row.setClickable(true);
        row.setOnClickListener(v->{action.run();refresh();});
        row.setOnFocusChangeListener((v,on)->v.setBackground(on?m.bg(0xff36414b,Main.PEACH):null));
        row.setOnTouchListener((v,e)->{
            if(e.getActionMasked()==MotionEvent.ACTION_DOWN)v.setAlpha(.68f);
            else if(e.getActionMasked()==MotionEvent.ACTION_UP||e.getActionMasked()==MotionEvent.ACTION_CANCEL)v.setAlpha(1);
            return false;
        });
        m.add(panel,row,-1,Main.PHONE?56:53,0);
        if(first==null)first=row;
        return row;
    }
    View link(LinearLayout panel,String label,Supplier<String> value,Runnable action){
        LinearLayout row=item(panel,label,action);
        if(value!=null){
            TextView desc=m.text("",14,Main.MUTED);desc.setMaxWidth(m.px(Main.PHONE?173:230));
            m.add(row,desc,-2,-1,0);bind(desc,value);
        }
        m.gap(row,10);m.add(row,m.text("›",22,Main.MUTED),12,-1,0);
        return row;
    }
    void toggle(LinearLayout panel,String label,String key,boolean fallback,Runnable action){
        LinearLayout row=item(panel,label,action);
        Switch sw=new Switch(m);sw.setClickable(false);sw.setFocusable(false);sw.setEnabled(false);
        sw.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        sw.setSwitchMinWidth(m.px(39));sw.setShowText(false);
        int[][] states={{android.R.attr.state_checked},{}};
        sw.setThumbTintList(new ColorStateList(states,new int[]{Main.MINT,Main.MUTED}));
        sw.setTrackTintList(new ColorStateList(states,new int[]{0xff397469,0xff516471}));
        m.add(row,sw,-2,-1,0);
        bindings.add(()->{
            boolean on=m.prefs.getBoolean(key,fallback);
            sw.setChecked(on);
            String desc=label+(on?"，开启":"，关闭");
            if(!desc.contentEquals(row.getContentDescription()==null?"":row.getContentDescription()))row.setContentDescription(desc);
        });
    }
}
