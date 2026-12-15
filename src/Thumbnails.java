package net.lumadsd.tv;

import android.graphics.*;
import android.graphics.drawable.*;
import android.util.LruCache;
import android.widget.ImageView;
import java.io.*;
import java.util.UUID;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.*;

final class Thumbnails {
    final Main m;
    private final File cache;
    private final LruCache<String,Bitmap> images;
    private final ExecutorService reads=Executors.newSingleThreadExecutor();
    Thumbnails(Main main){
        m=main;cache=new File(m.getCacheDir(),"thumbnails");
        images=new LruCache<>(main.lowRam?24:96);
    }
    void trim(){images.evictAll();}
    void close(){reads.shutdownNow();images.evictAll();}
    private File path(Song s,boolean folder){
        String key=s.id+"|"+(folder?s.dir()+s.art:s.path);
        return new File(cache,UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8))+".jpg");
    }
    void directory(Library lib,Song s){
        if(s.art.isEmpty()||path(s,true).isFile())return;
        try{save(s,true,lib.cover(s.dir()+s.art));}catch(Exception ignored){}
    }
    void save(Song s,boolean folder,byte[] data){
        if(data==null||data.length==0)return;
        try{
            File f=path(s,folder);
            BitmapFactory.Options opts=new BitmapFactory.Options();
            opts.inJustDecodeBounds=true;BitmapFactory.decodeByteArray(data,0,data.length,opts);
            opts.inJustDecodeBounds=false;opts.inSampleSize=1;
            while(Math.max(opts.outWidth,opts.outHeight)/opts.inSampleSize>360)opts.inSampleSize*=2;
            Bitmap original=BitmapFactory.decodeByteArray(data,0,data.length,opts);
            if(original==null)return;
            Bitmap thumb=android.media.ThumbnailUtils.extractThumbnail(original,160,160);
            cache.mkdirs();
            try(FileOutputStream stream=new FileOutputStream(f)){thumb.compress(Bitmap.CompressFormat.JPEG,85,stream);}
            images.put(f.getName(),thumb);
        }catch(IOException|RuntimeException ignored){}
    }
    void bind(ImageView view,Song s,String fallback){
        view.setTag(null);
        File first=s==null?null:path(s,false),second=s==null||s.art.isEmpty()?null:path(s,true);
        Bitmap hit=first==null?null:images.get(first.getName());
        if(hit==null&&second!=null)hit=images.get(second.getName());
        if(hit!=null){view.setImageBitmap(hit);return;}
        view.setImageDrawable(new Record(fallback));
        if(first==null||reads.isShutdown())return;
        Object token=new Object();view.setTag(token);
        reads.execute(()->{
            File f=first.isFile()?first:second;
            if(f==null||!f.isFile())return;
            Bitmap bitmap=images.get(f.getName());
            if(bitmap==null)bitmap=BitmapFactory.decodeFile(f.getPath());
            if(bitmap==null)return;
            images.put(f.getName(),bitmap);
            Bitmap result=bitmap;
            m.shelf.post(()->{if(view.getTag()==token)view.setImageBitmap(result);});
        });
    }
    static final class Record extends Drawable {
        final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
        final int top,bottom;
        Record(String seed){
            float hue=Math.floorMod(seed.hashCode()*47,360);
            top=Color.HSVToColor(new float[]{hue,.49f,.86f});
            bottom=Color.HSVToColor(new float[]{(hue+45)%360,.59f,.38f});
        }
        public void draw(Canvas c){
            Rect r=getBounds();c.save();c.translate(r.left,r.top);c.scale(r.width()/100f,r.height()/100f);
            paint.setShader(new LinearGradient(0,0,85,95,top,bottom,Shader.TileMode.CLAMP));
            c.drawRect(0,0,100,100,paint);paint.setShader(null);
            paint.setColor(0xe5101b28);c.drawCircle(62,54,46,paint);
            paint.setStyle(Paint.Style.STROKE);paint.setStrokeWidth(1);
            paint.setColor(0x33ffffff);
            for(int i=23;i<45;i+=5)c.drawCircle(62,54,i,paint);
            paint.setStyle(Paint.Style.FILL);paint.setColor(top);c.drawCircle(62,54,17,paint);
            paint.setColor(Main.INK);c.drawCircle(62,54,4,paint);c.restore();
        }
        public void setAlpha(int a){paint.setAlpha(a);}
        public void setColorFilter(ColorFilter f){paint.setColorFilter(f);}
        public int getOpacity(){return PixelFormat.OPAQUE;}
        public int getIntrinsicWidth(){return 100;}
        public int getIntrinsicHeight(){return 100;}
    }
}
