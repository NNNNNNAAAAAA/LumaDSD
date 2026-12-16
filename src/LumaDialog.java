package net.lumadsd.tv;

import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.res.ColorStateList;
import android.graphics.*;
import android.graphics.drawable.*;
import android.view.*;
import android.widget.*;

/** Shared appearance for in-app dialogs. Framework retains IME, accessibility and back handling. */
final class LumaDialog extends AlertDialog.Builder {
    private final Main m;
    private static final int PANEL=0xff162632, ROW=0xff213542;
    private static final int[][] STATES={{android.R.attr.state_pressed},{android.R.attr.state_focused},
        {android.R.attr.state_selected},{android.R.attr.state_checked},{}};

    LumaDialog(Main main){super(main,android.R.style.Theme_Material_Dialog_Alert);m=main;}
    private ColorStateList colors(int normal){
        return new ColorStateList(STATES,new int[]{Main.INK,Main.INK,Main.INK,Main.MINT,normal});
    }
    private Drawable surface(int normal){
        StateListDrawable d=new StateListDrawable();
        for(int i=0;i<STATES.length;i++)d.addState(STATES[i],m.bg(i<3?Main.PEACH:i==3?0xff24483f:normal,0));
        return d;
    }
    @Override public LumaDialog setTitle(CharSequence title){
        super.setTitle(title);
        LinearLayout bar=m.line(false);
        bar.setPadding(m.px(18),m.px(17),m.px(18),m.px(13));
        View stripe=new View(m);stripe.setBackground(m.bg(Main.MINT,0));m.add(bar,stripe,4,19,0);m.gap(bar,10);
        TextView t=m.text(title.toString(),19,Main.PAPER);
        t.setSingleLine(false);t.setMaxLines(3);t.setTypeface(Typeface.DEFAULT_BOLD);
        if(android.os.Build.VERSION.SDK_INT>=28)t.setAccessibilityHeading(true);
        m.add(bar,t,0,-2,1);setCustomTitle(bar);
        return this;
    }
    @Override public LumaDialog setItems(CharSequence[] labels,DialogInterface.OnClickListener click){
        return choices(labels,null,click);
    }
    LumaDialog choices(CharSequence[] labels,String[] details,DialogInterface.OnClickListener click){
        setAdapter(new BaseAdapter(){
            public int getCount(){return labels.length;}
            public Object getItem(int i){return labels[i];}
            public long getItemId(int i){return i;}
            public View getView(int i,View old,ViewGroup parent){
                LinearLayout row=(LinearLayout)old;
                if(row==null){
                    row=m.line(false);
                    row.setPadding(m.px(14),m.px(10),m.px(12),m.px(10));
                    row.setMinimumHeight(m.px(details==null?50:67));row.setBackground(surface(ROW));
                    LinearLayout stack=m.line(true);stack.setDuplicateParentStateEnabled(true);
                    m.add(row,stack,0,-2,1);
                    TextView name=m.text("",16,Main.PAPER),note=m.text("",13,Main.MUTED);
                    name.setSingleLine(false);name.setMaxLines(3);name.setDuplicateParentStateEnabled(true);
                    name.setTextColor(colors(Main.PAPER));
                    note.setSingleLine(false);note.setMaxLines(2);note.setDuplicateParentStateEnabled(true);
                    note.setTextColor(colors(Main.MUTED));note.setPadding(0,m.px(3),0,0);
                    m.add(stack,name,-1,-2,0);m.add(stack,note,-1,-2,0);
                    TextView arrow=m.text("›",22,Main.MINT);arrow.setGravity(Gravity.END|Gravity.CENTER_VERTICAL);
                    arrow.setDuplicateParentStateEnabled(true);arrow.setTextColor(colors(Main.MINT));
                    arrow.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                    m.add(row,arrow,20,-2,0);
                }
                LinearLayout stack=(LinearLayout)row.getChildAt(0);
                TextView name=(TextView)stack.getChildAt(0),note=(TextView)stack.getChildAt(1);
                String[] parts=labels[i].toString().split("\n",2);
                String sub=details!=null?details[i]:parts.length==2?parts[1]:"";
                name.setText(parts[0]);note.setText(sub);note.setVisibility(sub.isEmpty()?View.GONE:View.VISIBLE);
                if(details!=null){
                    name.setTypeface(Typeface.DEFAULT_BOLD);
                    row.setPadding(m.px(56),m.px(11),m.px(12),m.px(11));
                    row.setForeground(new ImportIcon(i,m.scale));
                }
                return row;
            }
        },click);
        return this;
    }
    @Override public AlertDialog create(){
        AlertDialog d=super.create();
        Window w=d.getWindow();
        GradientDrawable bg=new GradientDrawable(GradientDrawable.Orientation.TL_BR,new int[]{0xff1a2e3b,PANEL,0xff14232f});
        bg.setCornerRadius(m.px(18));bg.setStroke(1,0xff405768);
        w.setBackgroundDrawable(bg);w.setDimAmount(.62f);

        d.setOnShowListener(ignored->{
            if(!d.isShowing())return;
            w.getDecorView().setClipToOutline(true);
            if(w.getAttributes().width<0)w.setLayout(m.px(Main.PHONE?348:520),ViewGroup.LayoutParams.WRAP_CONTENT);
            ListView list=d.getListView();
            if(list!=null){
                list.setPadding(m.px(14),m.px(3),m.px(14),m.px(4));
                list.setDivider(new ColorDrawable(0));list.setDividerHeight(m.px(6));
                list.setVerticalScrollBarEnabled(false);
                boolean choice=list.getChoiceMode()!=ListView.CHOICE_MODE_NONE;
                list.setSelector(choice?m.bg(0x26ffb589,Main.PEACH):new ColorDrawable(0));
                list.setDrawSelectorOnTop(choice);
                if(choice)list.getViewTreeObserver().addOnGlobalLayoutListener(()->{
                    for(int i=0;i<list.getChildCount();i++){
                        View v=list.getChildAt(i);
                        if(v instanceof CheckedTextView&&v.getTag()==null){
                            CheckedTextView t=(CheckedTextView)v;t.setTag(Boolean.TRUE);
                            t.setTextColor(colors(Main.PAPER));t.setTextSize(0,m.px(16));
                            t.setCheckMarkTintList(ColorStateList.valueOf(Main.MINT));t.setBackground(surface(ROW));
                        }
                    }
                });
            }
            TextView message=d.findViewById(android.R.id.message);
            if(message!=null){
                message.setTextColor(0xffd0dce2);message.setTextSize(0,m.px(15));message.setLineSpacing(m.px(3),1);
            }
            for(int which:new int[]{-1,-2,-3}){
                Button b=d.getButton(which);
                if(b==null||b.getVisibility()!=View.VISIBLE)continue;
                b.setAllCaps(false);b.setTextSize(0,m.px(14));b.setTypeface(Typeface.DEFAULT_BOLD);
                b.setMinWidth(m.px(60));b.setMinimumWidth(m.px(60));b.setMinHeight(m.px(40));
                b.setPadding(m.px(10),m.px(4),m.px(10),m.px(4));
                b.setBackgroundTintList(null);b.setBackground(surface(which==-1?0xff25473f:0));
                b.setTextColor(colors(which==-2?Main.MUTED:Main.MINT));
            }
        });
        return d;
    }
    /** File, chain and clipboard outlines for the three import methods. */
    private static final class ImportIcon extends Drawable {
        final int index;final float unit;
        final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
        ImportIcon(int i,float scale){index=i;unit=scale;p.setStrokeJoin(Paint.Join.ROUND);p.setStrokeCap(Paint.Cap.ROUND);}
        public boolean isStateful(){return true;}
        protected boolean onStateChange(int[] states){invalidateSelf();return true;}
        public void draw(Canvas c){
            boolean active=false;
            for(int s:getState())if(s==android.R.attr.state_selected||s==android.R.attr.state_pressed)active=true;
            c.save();c.translate(unit*30,getBounds().exactCenterY());c.scale(unit,unit);
            p.setStyle(Paint.Style.FILL);p.setColor(active?0x22111a23:0x2294d7c6);c.drawRoundRect(-18,-18,18,18,10,10,p);
            p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(1.7f);p.setColor(active?Main.INK:Main.MINT);
            if(index==0){
                Path path=new Path();path.moveTo(-7,-9);path.lineTo(2,-9);path.lineTo(7,-4);path.lineTo(7,9);path.lineTo(-7,9);path.close();
                c.drawPath(path,p);c.drawLine(2,-9,2,-4,p);c.drawLine(2,-4,7,-4,p);
                c.drawLine(-3,1,3,1,p);c.drawLine(-3,5,1,5,p);
            }else if(index==1){
                c.rotate(-45);c.drawRoundRect(-11,-4,-1,4,4,4,p);c.drawRoundRect(1,-4,11,4,4,4,p);c.drawLine(-5,0,5,0,p);
            }else{
                c.drawRoundRect(-7,-7,7,9,2,2,p);c.drawRoundRect(-3,-10,3,-5,1,1,p);
                c.drawLine(-3,0,3,0,p);c.drawLine(-3,4,1,4,p);
            }
            c.restore();
        }
        public void setAlpha(int a){p.setAlpha(a);}
        public void setColorFilter(ColorFilter f){p.setColorFilter(f);}
        public int getOpacity(){return PixelFormat.TRANSLUCENT;}
    }
}
