package net.lumadsd.tv;

import android.content.Context;
import android.graphics.*;
import android.view.View;

class Sleeve extends View {
    private final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
    Bitmap bitmap;
    Sleeve(Context c){super(c);}
    void cover(byte[] bytes){
        bitmap=null;
        if(bytes!=null){
            BitmapFactory.Options opts=new BitmapFactory.Options();
            opts.inJustDecodeBounds=true;BitmapFactory.decodeByteArray(bytes,0,bytes.length,opts);
            opts.inJustDecodeBounds=false;opts.inSampleSize=1;
            while(Math.max(opts.outWidth,opts.outHeight)/opts.inSampleSize>900)opts.inSampleSize*=2;
            bitmap=BitmapFactory.decodeByteArray(bytes,0,bytes.length,opts);
        }
        Main m=(Main)getContext();
        android.graphics.drawable.GradientDrawable tint=new android.graphics.drawable.GradientDrawable(
            android.graphics.drawable.GradientDrawable.Orientation.TL_BR,new int[]{0xff223540,0xff121e29,0xff0d151e});
        if(bitmap!=null){
            Bitmap tiny=Bitmap.createScaledBitmap(bitmap,7,7,true);
            android.graphics.drawable.BitmapDrawable glow=new android.graphics.drawable.BitmapDrawable(getResources(),tiny);
            glow.setFilterBitmap(true);
            tint.setColors(new int[]{0xaa101d27,0xd3101822,0xf00d151e});
            m.background.setBackground(new android.graphics.drawable.LayerDrawable(new android.graphics.drawable.Drawable[]{glow,tint}));
        }else m.background.setBackground(tint);
        invalidate();
    }
    protected void onDraw(Canvas c){
        float factor=Math.min(getWidth()/320f,getHeight()/210f);
        c.translate((getWidth()-320*factor)/2,(getHeight()-210*factor)/2);
        c.scale(factor,factor);
        p.setColor(0xff080c13);c.drawCircle(215,105,104,p);
        p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(1);
        for(int r=43;r<103;r+=3){p.setColor(r%2==0?0xff29323a:0xff1d242f);c.drawCircle(215,105,r,p);}
        p.setStyle(Paint.Style.FILL);p.setColor(0xffed996b);c.drawCircle(215,105,41,p);
        p.setColor(0xff0c151f);c.drawCircle(215,105,6,p);
        Path clip=new Path();RectF box=new RectF(0,0,210,210);
        clip.addRoundRect(box,9,9,Path.Direction.CW);c.clipPath(clip);
        if(bitmap!=null){
            int w=bitmap.getWidth(),h=bitmap.getHeight(),s=Math.min(w,h);
            p.setFilterBitmap(true);
            c.drawBitmap(bitmap,new Rect((w-s)/2,(h-s)/2,(w+s)/2,(h+s)/2),box,p);return;
        }
        p.setShader(new LinearGradient(22,0,110,210,0xff264755,0xfff69d70,Shader.TileMode.CLAMP));
        c.drawRect(box,p);p.setShader(null);p.setColor(0xffffdfaa);c.drawCircle(139,80,40,p);
        for(int i=0;i<5;i++){
            Path hill=new Path();hill.moveTo(0,210);
            for(int x=0;x<=211;x++)hill.lineTo(x,(float)(101+i*18+13*Math.sin(x*.027+i*1.1)+8*Math.cos(x*.043-i*1.4)));
            hill.lineTo(211,210);hill.close();p.setColor(new int[]{0xffbc7861,0xff824f4d,0xff4c3f4a,0xff283743,0xff132331}[i]);c.drawPath(hill,p);
        }
        p.setColor(0xfff7f0dc);p.setTextSize(10);p.setLetterSpacing(0.25f);c.drawText("LUMA",17,26,p);
    }
}
